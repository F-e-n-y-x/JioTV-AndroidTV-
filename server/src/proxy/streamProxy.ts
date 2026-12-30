import { getStreamData, GeturlAuthError, type StreamData, type CatchupParams } from "../jio/stream";
import type { AuthData } from "../jio/types";
import { extractHdneaToken, extractTokenExpiryEpochSec } from "../jio/hdnea";
import { refreshNow } from "../refresh";
import { getStoredCredentials, saveStreamMode } from "../store/db";
import { isExtraChannel, getExtraChannel } from "../jio/extraChannels";
import { isOttKey, licenseOtt, ottPlaybackInfo, proxyOtt } from "../ott/play";

/** OTT videos are for the dashboard only: every caller that doesn't say `allowOtt` is refused, as the access-code routes must be. */
export interface KeyOptions { allowOtt?: boolean }
export class KeyRefused extends Error {
  readonly statusCode = 404;
  constructor() { super("No such channel"); }
}
/** True for an OTT key the caller may use; throws for one it may not. */
function ottAllowed(key: string, opts: KeyOptions): boolean {
  if (!isOttKey(key)) return false;
  if (opts.allowOtt !== true) throw new KeyRefused();
  return true;
}

interface CachedStream {
  key: string;
  data: StreamData;
  hdnea: string;
  expiresAtMs: number;
}

interface DeadCacheEntry {
  error: Error;
  expiresAtMs: number;
}

const HDNEA_MARKER = "__hdnea__=";
const cache = new Map<string, CachedStream>();
const deadCache = new Map<string, DeadCacheEntry>();
const DEAD_CACHE_TTL_MS = 60_000; // 60 seconds cooldown for 404/403/down channels
/** Upstream timeouts: API-ish calls (manifest probe, license) vs. media segments (bigger bodies). */
const API_TIMEOUT_MS = 15_000;
const SEGMENT_TIMEOUT_MS = 20_000;

/**
 * A playback key is "channelId" (live), "hd.channelId" (live, Widevine DASH first: Jio's plain HLS of
 * many HD channels stops at 360p, the DASH goes to 1080p) or "cu.<base64url-json>" (catch-up), where the JSON is
 * `{c:channelId, s:srno, p:programId, b:beginMs, e:endMs, t:showtime}` — everything getStreamData needs
 * to re-resolve a past show's VOD stream on demand (e.g. after a token refresh).
 */
function parseKey(key: string): { channelId: string; catchup?: CatchupParams; hd?: boolean } {
  if (/^hd\.\d{1,7}$/.test(key)) return { channelId: key.slice(3), hd: true };
  if (key.startsWith("cu.")) {
    try {
      const b64 = key.slice(3).replace(/-/g, "+").replace(/_/g, "/");
      const j = JSON.parse(Buffer.from(b64, "base64").toString("utf8"));
      return {
        channelId: String(j.c),
        catchup: { srno: String(j.s), programId: String(j.p ?? ""), beginMs: Number(j.b), endMs: Number(j.e), showtime: String(j.t ?? "") },
      };
    } catch { /* malformed — treat as a live channelId */ }
  }
  return { channelId: key };
}

// Per-channel decision (this process): "hls" = the non-DRM Fallback is alive; "drm" = it's dead (404),
// use the Widevine DASH instead. Decided once (first play) then reused so we skip the extra check.
const streamMode = new Map<string, "hls" | "drm">();

/** Remembers the decision for this process AND persists it (SQLite) for `/playlist.m3u?drm=hide`. */
function learnMode(channelId: string, mode: "hls" | "drm"): void {
  streamMode.set(channelId, mode);
  try { saveStreamMode(channelId, mode, Date.now()); } catch (e) {
    console.warn("[proxy] could not persist stream mode:", (e as Error).message);
  }
}

/** A manifest URL is "alive" if it returns 2xx and looks like a real HLS/DASH manifest (not a 404 page).
 *  Some channels (e.g. Zee TV HD) hand back a token-signed URL whose CDN path doesn't actually exist. */
async function masterAlive(url: string, headers: Record<string, string>): Promise<boolean> {
  try {
    const res = await fetch(url, { headers, signal: AbortSignal.timeout(API_TIMEOUT_MS) });
    if (res.status < 200 || res.status >= 300) return false;
    const t = (await res.text()).trimStart();
    return t.startsWith("#EXTM3U") || t.startsWith("<?xml") || t.startsWith("<MPD");
  } catch {
    return false;
  }
}

/** In-flight resolves per key: concurrent requests for the same channel / catch-up share one geturl. */
const resolving = new Map<string, Promise<CachedStream>>();

/** Single-flight wrapper: a player opening a channel fires several requests at once (manifest, key,
 *  first segments); without this each would call Jio's geturl separately. */
function resolve(key: string): Promise<CachedStream> {
  const pending = resolving.get(key);
  if (pending) return pending;
  const p = resolveOnce(key).finally(() => {
    if (resolving.get(key) === p) resolving.delete(key);
  });
  resolving.set(key, p);
  return p;
}

async function resolveOnce(key: string): Promise<CachedStream> {
  const dead = deadCache.get(key);
  if (dead && Date.now() < dead.expiresAtMs) {
    throw dead.error;
  }

  const { channelId, catchup, hd } = parseKey(key);
  const creds = getStoredCredentials();
  if (!creds) throw new Error("This server isn't signed in to Jio. Sign in under Settings, Jio account.");
  const cachedMode = catchup ? undefined : streamMode.get(channelId);
  const opts = catchup ? { catchup } : { preferDrm: hd || cachedMode === "drm" };

  const markDead = (err: Error) => {
    deadCache.set(key, { error: err, expiresAtMs: Date.now() + DEAD_CACHE_TTL_MS });
    return err;
  };

  // A 403 from geturl is per-channel: Jio blocks it for this account (delisted / licensing) even though
  // it's still in the channel list. It's NOT a token or plan issue and no refresh fixes it.
  const blocked = () =>
    markDead(new Error("Jio blocked this channel (HTTP 403) — it isn't available on your account right now even though it's listed. A few channels are like this regardless of plan; if there's an HD version of the same channel, try that."));
  let activeCreds: AuthData = creds;
  let data: StreamData;
  try {
    data = await getStreamData(channelId, creds, opts);
  } catch (e) {
    if (e instanceof GeturlAuthError) {
      if (e.status === 403) throw blocked();
      // 401/419 means the access token is stale — refresh once (shared, single-flight) and retry.
      // If another request already refreshed while this one was in flight, just use the new token.
      const latest = getStoredCredentials();
      const r = latest && latest.authToken !== creds.authToken ? { ok: true } : await refreshNow({ force: true });
      const refreshed = getStoredCredentials();
      if (!r.ok || !refreshed || refreshed.authToken === creds.authToken) {
        throw markDead(new Error(r.error ?? "The Jio sign-in on this server has expired — sign in again on the Account page."));
      }
      activeCreds = refreshed;
      try {
        data = await getStreamData(channelId, refreshed, opts);
      } catch (e2) {
        if (e2 instanceof GeturlAuthError && e2.status === 403) throw blocked();
        throw e2;
      }
    } else {
      throw e;
    }
  }

  // First live play of a channel: verify the URL Jio gave us actually resolves. Some channels hand back
  // a token-signed URL whose CDN path 404s. If the non-DRM HLS is dead, try the DRM DASH; if BOTH are
  // dead the channel is simply down on Jio's side, so say so plainly instead of failing to parse a 404.
  if (hd) {
    // HD key: the DASH if it's alive, else whatever the plain key plays. Remembered as mode "hls" under
    // the key "hd.<id>", so the hd=1 playlist lists that channel as a plain entry from the next refresh.
    const dashOk = data.isMpd && (await masterAlive(data.streamUrl, data.streamHeaders));
    try { saveStreamMode(key, dashOk ? "drm" : "hls", Date.now()); } catch { /* best effort */ }
    if (!dashOk) {
      const plain = await getStream(channelId);
      cache.set(key, { ...plain, key });
      return cache.get(key)!;
    }
  } else if (!catchup && cachedMode === undefined && data.streamUrl) {
    const down = () =>
      markDead(new Error("This channel is temporarily unavailable on Jio's servers (its stream URL returns 404). It's a Jio-side outage for this channel, not a login/plan issue — try again later or pick another channel."));
    if (!data.isMpd) {
      if (!(await masterAlive(data.streamUrl, data.streamHeaders))) {
        // HLS Fallback is dead — try the Widevine DASH.
        const drm = await getStreamData(channelId, activeCreds, { preferDrm: true });
        if (drm.isMpd && drm.streamUrl && (await masterAlive(drm.streamUrl, drm.streamHeaders))) {
          data = drm; learnMode(channelId, "drm");
        } else {
          throw down();
        }
      } else {
        learnMode(channelId, "hls");
      }
    } else if (!(await masterAlive(data.streamUrl, data.streamHeaders))) {
      throw down();
    } else {
      learnMode(channelId, "drm");
    }
  } else if (catchup && !data.isMpd && data.streamUrl) {
    if (!(await masterAlive(data.streamUrl, data.streamHeaders))) {
      // Catch-up HLS returned 404/dead (e.g. Sony YAY / Sony channels) — fall back to Widevine DASH
      try {
        const drm = await getStreamData(channelId, activeCreds, { catchup, preferDrm: true });
        if (drm.isMpd && drm.streamUrl && (await masterAlive(drm.streamUrl, drm.streamHeaders))) {
          data = drm;
        }
      } catch {}
    }
  }

  deadCache.delete(key);
  const hdnea = extractHdneaToken(data.streamUrl);
  const expSec = extractTokenExpiryEpochSec(hdnea);
  const expiresAtMs = expSec > 0 ? expSec * 1000 : Date.now() + 90_000;
  const entry: CachedStream = { key, data, hdnea, expiresAtMs };
  cache.set(key, entry);
  return entry;
}

/** Returns cached stream data, re-resolving a fresh __hdnea__ token ~15s before it expires. */
export async function getStream(key: string): Promise<CachedStream> {
  // Arbitrary keys would each trigger a Jio geturl call and a never-evicted cache entry.
  if (!isValidStreamKey(key)) throw new Error("Invalid channel id");
  const c = cache.get(key);
  if (c && Date.now() < c.expiresAtMs - 15_000) return c;
  return resolve(key);
}

/** Rewrites the `__hdnea__` query token in a Jio URL to the freshest one. */
function withFreshToken(url: string, hdnea: string): string {
  if (!hdnea) return url;
  const i = url.indexOf(HDNEA_MARKER);
  return i >= 0 ? url.slice(0, i + HDNEA_MARKER.length) + hdnea : url;
}

/** Lower-cased hostname of an http(s) URL, or "" for anything else. */
function httpHost(raw: string): string {
  try {
    const u = new URL(raw);
    return u.protocol === "https:" || u.protocol === "http:" ? u.hostname.toLowerCase() : "";
  } catch { return ""; }
}

/** Jio's own servers — the only hosts the account's Jio credentials (ssoToken, Accesstoken, __hdnea__…) may go to. */
export function isJioHost(raw: string): boolean {
  const h = httpHost(raw);
  return h === "jio.com" || h.endsWith(".jio.com") || h.endsWith(".jiocdn.com");
}

/**
 * Hosts the proxy may fetch at all: Jio, plus the third-party CDNs extra (non-Jio) channels stream
 * from. Without this, `/seg?u=https://anything` would reach the LAN / cloud metadata and stream the
 * answer back. Third-party hosts only ever get an extra channel's own headers (see proxyUpstream).
 */
export function isJioUpstream(raw: string): boolean {
  const h = httpHost(raw);
  return (
    isJioHost(raw) ||
    h.endsWith(".workers.dev") ||
    h.endsWith(".pages.dev") ||
    h.endsWith(".cloudfront.net") ||
    h.endsWith(".allinonereborn2.online") ||
    isPlusHost(raw) ||
    h === "githubusercontent.com" || h.endsWith(".githubusercontent.com")
  );
}

/** JiotvPlus' own host. HTTPS on the default port only: its DNS name pointed at a LAN address then fails the certificate check. */
function isPlusHost(raw: string): boolean {
  try {
    const u = new URL(raw);
    return u.protocol === "https:" && u.port === "" && u.hostname.toLowerCase() === "sxcce.dpdns.org";
  } catch { return false; }
}

/** A live channel id ("154") or a catch-up key ("cu.<base64url>"); anything else is rejected. */
export function isValidStreamKey(key: string): boolean {
  return /^(hd\.)?\d{1,7}$/.test(key) || /^cu\.[A-Za-z0-9_-]{1,2048}$/.test(key) || /^zee_[A-Za-z0-9_.-]+$/i.test(key) || isExtraChannel(key);
}

/** fetch() that follows redirects only while they stay on allowed hosts (credentials ride along).
 *  `jioOnly`: the request carries Jio credentials, so every hop must stay on a Jio host. */
export async function fetchJio(url: string, init: RequestInit, jioOnly: boolean, hops = 3): Promise<Response> {
  if (!(jioOnly ? isJioHost(url) : isJioUpstream(url))) throw new Error("Refusing to fetch an untrusted URL through the stream proxy");
  const res = await fetch(url, { ...init, redirect: "manual", signal: AbortSignal.timeout(SEGMENT_TIMEOUT_MS) });
  const loc = res.headers.get("location");
  if (res.status >= 300 && res.status < 400 && loc && hops > 0) {
    return fetchJio(new URL(loc, url).toString(), init, jioOnly, hops - 1);
  }
  return res;
}

/**
 * Proxies one upstream request (manifest or segment) with a fresh token + the stream headers, so the
 * browser never talks to the CDN directly (defeats CORS) and never sees an expired token.
 */
export async function proxyUpstream(
  channelId: string,
  targetUrl: string,
  rangeHeader?: string,
  opts: KeyOptions = {}
): Promise<Response> {
  if (ottAllowed(channelId, opts)) return proxyOtt(channelId, targetUrl, rangeHeader);
  if (!isValidStreamKey(channelId)) throw new Error("Invalid channel id");
  const extra = isExtraChannel(channelId);
  // Third-party hosts are only for extra channels; a Jio channel's request carries the account's tokens.
  if (!(extra ? isJioUpstream(targetUrl) : isJioHost(targetUrl))) throw new Error("Refusing to fetch an untrusted URL through the stream proxy");

  if (extra) {
    const ch = await getExtraChannel(channelId);
    const headers: Record<string, string> = {};
    if (ch?.userAgent) headers["User-Agent"] = ch.userAgent;
    if (ch?.referer) headers["Referer"] = ch.referer;
    if (ch?.origin) headers["Origin"] = ch.origin;
    if (ch?.cookie) headers["Cookie"] = ch.cookie;
    if (rangeHeader) headers["Range"] = rangeHeader;
    return fetchJio(targetUrl, { headers }, false);
  }

  const c = await getStream(channelId);
  const url = withFreshToken(targetUrl, c.hdnea);
  // The AES-128 key for the non-DRM "Fallback" HLS lives on tv.media.jio.com and authenticates like
  // the Widevine license server (ssoToken/Accesstoken/crmid…), NOT like the CDN (which uses the
  // __hdnea__ cookie). Sending stream headers there yields a 403 and playback fails to decrypt, so use
  // the license headers for key requests instead.
  const isKey = /\.pkey(\?|$)/i.test(targetUrl) || /aes128\.key/i.test(targetUrl) || /(^|\/\/)tv\.media\.jio\.com\//i.test(targetUrl);
  const headers: Record<string, string> = { ...(isKey ? c.data.licenseHeaders : c.data.streamHeaders) };
  if (!isKey && c.hdnea) headers["Cookie"] = HDNEA_MARKER + c.hdnea;
  if (rangeHeader) headers["Range"] = rangeHeader;
  return fetchJio(url, { headers }, true);
}

/** Forwards a Widevine license challenge to Jio's license server with the correct headers. */
export async function proxyLicense(channelId: string, challenge: Buffer, opts: KeyOptions = {}): Promise<Buffer> {
  if (ottAllowed(channelId, opts)) return licenseOtt(channelId, challenge);
  const c = await getStream(channelId);
  if (!c.data.licenseUrl) throw new Error("Channel has no DRM license URL");
  // The license headers carry ssoToken/Accesstoken: only ever to a Jio host, every redirect checked.
  const res = await fetchJio(c.data.licenseUrl, {
    method: "POST",
    headers: c.data.licenseHeaders,
    body: new Uint8Array(challenge),
  }, true);
  if (!res.ok) throw new Error(`License request failed (HTTP ${res.status})`);
  return Buffer.from(await res.arrayBuffer());
}

/**
 * Drops HLS master-playlist variants whose vertical resolution exceeds `maxHeight` (e.g. 720),
 * keeping the `#EXT-X-STREAM-INF` tag together with its URI line. If every variant is above the cap
 * we keep the single lowest one so the playlist is never left empty. Non-variant lines pass through.
 */
function capVariants(lines: string[], maxHeight: number): string[] {
  const heightOf = (tag: string) => {
    const m = /RESOLUTION=\d+x(\d+)/i.exec(tag);
    return m ? Number(m[1]) : 0;
  };
  // First pass: is any variant at/below the cap?
  let anyKept = false;
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].trim().startsWith("#EXT-X-STREAM-INF")) {
      const h = heightOf(lines[i]);
      if (!h || h <= maxHeight) { anyKept = true; break; }
    }
  }
  // If all variants are above the cap, find the smallest to keep as a fallback.
  let smallest = Infinity;
  if (!anyKept) {
    for (const l of lines) if (l.trim().startsWith("#EXT-X-STREAM-INF")) smallest = Math.min(smallest, heightOf(l) || Infinity);
  }
  const out: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const t = lines[i].trim();
    if (t.startsWith("#EXT-X-STREAM-INF")) {
      const h = heightOf(lines[i]);
      const keep = anyKept ? (!h || h <= maxHeight) : h === smallest;
      const uri = i + 1 < lines.length ? lines[i + 1] : "";
      if (keep) { out.push(lines[i]); if (uri) out.push(uri); }
      i++; // skip the URI line either way (it belongs to this variant)
      continue;
    }
    if (t.startsWith("#EXT-X-I-FRAME-STREAM-INF")) {
      // Trick-play (keyframe) streams carry their URI inline; drop the ones above the cap too.
      const h = heightOf(lines[i]);
      if (h && h > maxHeight) continue;
      out.push(lines[i]);
      continue;
    }
    out.push(lines[i]);
  }
  return out;
}

/**
 * Rewrites a manifest so the browser player resolves media correctly through the proxy:
 *  - **DASH (.mpd):** inject an absolute top-level `<BaseURL>` (the real manifest directory) when one
 *    isn't already present, so relative SegmentTemplate media resolves to absolute Jio URLs — which
 *    the Shaka request filter then routes back through `/api/proxy`.
 *  - **HLS (.m3u8):** rewrite every segment / key / variant URI to an absolute `/api/proxy?...` link,
 *    resolved against the playlist URL.
 * Returns the rewritten text, or null if this body isn't a manifest we should touch.
 */
export function rewriteManifest(
  body: string,
  contentType: string,
  requestedUrl: string,
  segPrefix: string,
  maxHeight?: number
): string | null {
  const ct = contentType.toLowerCase();
  const isMpd = ct.includes("dash+xml") || body.trimStart().startsWith("<");
  const isHls = ct.includes("mpegurl") || body.trimStart().startsWith("#EXTM3U");
  const baseDir = requestedUrl.slice(0, requestedUrl.lastIndexOf("/") + 1);
  const proxyPrefix = segPrefix; // caller supplies the full prefix ending in "u="

  if (isMpd) {
    if (/<BaseURL>\s*https?:\/\//i.test(body)) return body; // already absolute
    return body.replace(/(<MPD\b[^>]*>)/i, `$1<BaseURL>${baseDir}</BaseURL>`);
  }

  if (isHls) {
    const abs = (u: string) => {
      try {
        return new URL(u, requestedUrl).toString();
      } catch {
        return u;
      }
    };
    const wrap = (u: string) => proxyPrefix + encodeURIComponent(abs(u));
    const lines = maxHeight && maxHeight > 0 ? capVariants(body.split("\n"), maxHeight) : body.split("\n");
    return lines
      .map((line) => {
        const t = line.trim();
        if (t === "") return line;
        if (t.startsWith("#")) {
          // Rewrite URI="..." attributes (EXT-X-KEY / MAP / MEDIA / I-FRAME-STREAM-INF).
          return line.replace(/URI="([^"]+)"/g, (_m, u) => `URI="${wrap(u)}"`);
        }
        return wrap(t); // a segment or variant-playlist line
      })
      .join("\n");
  }

  return null;
}

/** Directory of a manifest URL without its query: what relative DASH segment paths resolve against. */
export function manifestDir(url: string): string {
  const u = new URL(url);
  u.search = "";
  u.hash = "";
  return u.href.slice(0, u.href.lastIndexOf("/") + 1);
}

/**
 * Rewrites a Jio DASH manifest for an external player (Kodi / TiviMate / OTT Navigator), which can't
 * send the account's `__hdnea__` cookie: every BaseURL under the manifest's directory (or a top-level
 * one when there is none) is pointed at `proxyDir` (the code-authed `/dash/...` route), and `<Location>`
 * is dropped so live manifest refreshes don't go to Jio directly.
 * shortcut: each BaseURL is resolved against the manifest URL, which is right for top-level and single
 * BaseURLs (what Jio sends); a relative BaseURL nested under another one, or an absolute one outside
 * the manifest's directory, would need a real XML walk.
 */
export function rewriteMpdForPlayer(body: string, manifestUrl: string, proxyDir: string): string {
  const dir = manifestDir(manifestUrl);
  const out = body.replace(/<Location>[\s\S]*?<\/Location>\s*/gi, "");
  if (!/<BaseURL\b/i.test(out)) return out.replace(/(<MPD\b[^>]*>)/i, `$1<BaseURL>${proxyDir}</BaseURL>`);
  return out.replace(/<BaseURL>([^<]*)<\/BaseURL>/gi, (m, raw: string) => {
    let abs: string;
    try { abs = new URL(raw.trim().replace(/&amp;/g, "&"), dir).href; } catch { return m; }
    return abs.startsWith(dir) ? `<BaseURL>${(proxyDir + abs.slice(dir.length)).replace(/&/g, "&amp;")}</BaseURL>` : m;
  });
}

/** The real manifest URL + DRM flags the web player needs to configure Shaka. `key` is the cid. */
export async function getPlaybackInfo(key: string, opts: KeyOptions = {}) {
  if (ottAllowed(key, opts)) return ottPlaybackInfo(key);
  if (isExtraChannel(key)) {
    const ch = await getExtraChannel(key);
    if (ch) {
      return {
        channelId: key,
        isMpd: ch.isMpd,
        manifestUrl: ch.streamUrl,
        hasDrm: ch.isMpd && !!ch.licenseKey,
        licenseKey: ch.licenseKey,
        entitled: true,
      };
    }
  }

  const c = await getStream(key);
  // "PayWall" in the URL = not subscribed. (A plain "Fallback" is a real non-DRM stream — entitled.)
  const entitled = !/paywall/i.test(c.data.streamUrl);
  return {
    channelId: key,
    isMpd: c.data.isMpd,
    manifestUrl: c.data.streamUrl,
    hasDrm: c.data.isMpd && c.data.licenseUrl.length > 0,
    entitled,
  };
}
