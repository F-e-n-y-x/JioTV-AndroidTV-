import { jio } from "../config";
import type { AuthData } from "../jio/types";
import { extractTokenExpiryEpochSec } from "../jio/hdnea";
import { hostOf, isTrustedJio } from "./hosts";
import { int, isObj, obj, parseObject, str, type ItemRef, type Obj } from "./parse";

export type Reason = "plan" | "app" | "signin" | "unavailable" | "format" | "busy";

/** Why something didn't work, in words for the dashboard. Never holds a token or a signed link. */
export class OttError extends Error {
  constructor(readonly reason: Reason, message: string, readonly link?: string) { super(message); }
}

export interface OttStream {
  url: string;
  isMpd: boolean;
  licenseUrl: string;
  /** Akamai token and the host whose link it came with. */
  token: string;
  tokenHost: string;
  expiresAtMs: number;
  /** Partner hosts named in Jio's answer. */
  hosts: Set<string>;
  streamHeaders: Record<string, string>;
  licenseHeaders: Record<string, string>;
}

/** Jio ends many tokens in minutes; a link without one is asked for again after this long. */
const NO_EXPIRY_MS = 6 * 60 * 60 * 1000;

export function isDenial(body: string): boolean {
  return /no eligible plans|not subscribed|subscription|"code":\s?3012/i.test(body);
}

/** Form for the geturl call. */
export function playbackBody(r: ItemRef, now: Date): string {
  const utc = now.toISOString().replace(/[-:]/g, "").slice(0, 15);
  const p = new URLSearchParams({ stream_type: r.kind, begin: utc, srno: utc.slice(0, 8) });
  // "provider" videos want channel_id only; Jio refuses them with a provider_id.
  if (r.kind === "provider") p.set("channel_id", r.channel);
  else { p.set("provider_id", r.provider); p.set("sub_category_id", r.sub); p.set("content_id", r.content); }
  return p.toString();
}

const TOKEN_PARAM = /([?&](?:__hdnea__|hdnea)=)([^&#]*)/;
export const tokenIn = (url: string): string => TOKEN_PARAM.exec(url)?.[2] ?? "";
export const withToken = (url: string, token: string): string => (token ? url.replace(TOKEN_PARAM, (_a, k: string) => k + token) : url);
const addToken = (url: string, token: string): string => (tokenIn(url) ? url : `${url}${url.includes("?") ? "&" : "?"}hdnea=${token}`);

/** Reads geturl's answer; throws an [OttError] when there is nothing to play. */
export function parsePlayback(text: string, nowMs: number): OttStream {
  const root = parseObject(text);
  if (!root) throw new OttError("unavailable", "Jio's answer couldn't be read. Try again.");
  const code = int(root, 200, "code", "Code");
  if (code === 401 || code === 403) throw notOnPlan();

  const mpd = obj(root, "mpd");
  const hls = str(obj(root, "bitrates"), "auto");
  const result = str(root, "result");
  const m3u8 = str(obj(root, "m3u8"), "auto");
  const dash = str(obj(mpd, "bitrates"), "auto") ?? str(mpd, "auto", "result");
  const license = str(root, "keyUrl") ?? str(mpd, "key") ?? "";
  const deep = str(root, "deepLinkUrl"), native = str(root, "nativeDeepLinkUrl");
  const drm = !!dash && !!license;
  const chosen = drm ? dash : hls ?? result ?? m3u8 ?? dash;

  if (!chosen) {
    if (isDenial(text)) throw notOnPlan();
    if (native ?? deep) {
      // Jio's algorithm 10 is ZEE5, whose links open the video; other services' links can carry a sign-in, so they stay here.
      const link = int(root, 0, "algoNumber") === 10 ? [deep, native].map((l) => l?.trim()).find(isZee5Page) : undefined;
      throw new OttError("app", "This one only plays in the service's own app.", link);
    }
    if (code === 404 || code === 410) throw new OttError("unavailable", "This video isn't available any more.");
    if (code >= 500) throw new OttError("busy", "Jio's video service isn't answering. Try again in a minute.");
    if (code === 415) throw noFormat();
    throw new OttError("unavailable", "Jio sent no video for this one.");
  }
  if (chosen === deep || chosen === native || chosen === license) throw noFormat();
  // The proxy fetches over TLS only (see hosts.ts).
  const secure = (u: string) => u.trim().replace(/^http:/i, "https:");
  let url = secure(chosen);
  if (!/^https:\/\//i.test(url) || !hostOf(url)) throw noFormat();
  let licenseUrl = drm ? secure(license) : "";
  if (licenseUrl && (!/^https:\/\//i.test(licenseUrl) || !hostOf(licenseUrl))) throw noFormat();

  const source = [hls, result, m3u8, dash].find((u) => u && tokenIn(u));
  const token = source ? tokenIn(source) : "";
  const tokenHost = source ? hostOf(secure(source)) : "";
  const s = { token, tokenHost };
  if (mayCarryToken(url, s)) url = addToken(url, token);
  if (licenseUrl && token && (isTrustedJio(licenseUrl) || hostOf(licenseUrl) === hostOf(url))) licenseUrl = addToken(licenseUrl, token);

  const nv = str(root, "nvAuthorizations", "nv-authorizations") ?? str(mpd, "nvAuthorizations", "nv-authorizations");
  const licenseFrom = headersIn(root, "drmHeaders", "licenseHeaders", "keyHeaders");
  const exp = extractTokenExpiryEpochSec(token);
  return {
    url, licenseUrl, token, tokenHost,
    isMpd: drm || /\.mpd/i.test(url),
    expiresAtMs: exp > 0 ? exp * 1000 : nowMs + NO_EXPIRY_MS,
    hosts: new Set([url, licenseUrl].filter((u) => u && !isTrustedJio(u)).map(hostOf)),
    streamHeaders: headersIn(root, "streamHeaders", "headers"),
    licenseHeaders: { ...(Object.keys(licenseFrom).length || !mpd ? licenseFrom : headersIn(mpd, "drmHeaders", "licenseHeaders", "keyHeaders")), ...(nv ? { "nv-authorizations": nv } : {}) },
  };
}

const notOnPlan = () => new OttError("plan", "This Jio number's plan doesn't include it.");
const noFormat = () => new OttError("format", "This video comes in a form that can't play here.");

function isZee5Page(url: string | undefined): boolean {
  return !!url && /^https:\/\//i.test(url) && ["www.zee5.com", "zee5.com", "zee5.onelink.me"].includes(hostOf(url));
}

/** Headers Jio says the video or its licence needs, without anything that is a Jio sign-in or steers the connection. */
const NEVER = new Set(["accesstoken", "ssotoken", "crmid", "subscriberid", "uniqueid", "deviceid", "userid", "cookie",
  "host", "connection", "content-length", "transfer-encoding", "upgrade", "te", "expect", "accept-encoding"]);
function headersIn(o: Obj, ...keys: string[]): Record<string, string> {
  for (const k of keys) {
    const h = obj(o, k);
    if (!h) continue;
    const out: Record<string, string> = {};
    for (const [name, v] of Object.entries(h)) {
      const value = v == null || isObj(v) || Array.isArray(v) ? "" : String(v).trim();
      if (/^[A-Za-z0-9-]{1,60}$/.test(name.trim()) && value && /^[\x20-\x7e]{1,4000}$/.test(value) && !NEVER.has(name.trim().toLowerCase())) out[name.trim()] = value;
    }
    if (Object.keys(out).length) return out;
  }
  return {};
}

export function mayCarryToken(url: string, s: Pick<OttStream, "token" | "tokenHost">): boolean {
  return !!s.token && (isTrustedJio(url) || hostOf(url) === s.tokenHost);
}

/** Headers for a manifest or segment at [url]. The video's own headers go only to the server the video is on. */
export function streamHeadersFor(url: string, s: OttStream): Record<string, string> {
  return {
    ...(hostOf(url) === hostOf(s.url) ? s.streamHeaders : {}),
    "User-Agent": "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7", os: "B2G", osversion: "2.5", versioncode: "353",
    ...(mayCarryToken(url, s) ? { Cookie: `__hdnea__=${s.token}` } : {}),
  };
}

/** Headers for a licence or key at [url]: the login's tokens for Jio's servers, only the partner's own headers for the partner's. */
export function licenseHeadersFor(url: string, s: OttStream, auth: AuthData): Record<string, string> {
  const own = hostOf(url) === hostOf(s.licenseUrl) ? s.licenseHeaders : {};
  const cookie: Record<string, string> = s.token && (isTrustedJio(url) || hostOf(url) === hostOf(s.url)) && mayCarryToken(url, s) ? { Cookie: `__hdnea__=${s.token}` } : {};
  if (!isTrustedJio(url)) return { "Content-Type": "application/octet-stream", ...own, ...cookie };
  return {
    "Content-Type": "application/octet-stream", ...own,
    "User-Agent": "PlayTV/1.0", accesstoken: auth.authToken, ssotoken: auth.ssoToken, crmid: auth.crmid, subscriberId: auth.crmid,
    uniqueId: auth.uniqueId, deviceId: auth.deviceId, os: jio.OS, devicetype: jio.DEVICE_TYPE, versioncode: "422", appName: jio.APP_NAME, ...cookie,
  };
}
