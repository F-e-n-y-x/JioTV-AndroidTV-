import type { AuthData } from "../jio/types";
import { getOttLogin, getStoredCredentials, listOttLogins, type OttService } from "../store/db";
import { isFree } from "./free";
import { isTrustedJio, mayFetch } from "./hosts";
import { forgetLastGood, MAIN, orderNow, setLastGood } from "./logins";
import { decodeItemId, isPlayable, type ItemRef } from "./parse";
import { licenseHeadersFor, mayCarryToken, OttError, parsePlayback, playbackBody, streamHeadersFor, withToken, type OttStream } from "./playback";
import { call, currentAuth, findService, hasId, HttpError, once, playHeaders } from "./service";

/** Plays a video: which login gets it from Jio, and the proxy's side of it. */

const GETURL = "https://jiotvapi.media.jio.com/playback/apis/v1.1/geturl?langId=6";
const ATTEMPT_MS = 12_000;
const FETCH_MS = 20_000;
const RENEW_BEFORE_MS = 15_000;
const MAX_STREAMS = 50;

// ── Keys ──

/** Used like a channel id by the player. Says itself what to play, so it survives a restart. The length fits Fastify's path limit. */
const KEY = /^ott\.([A-Za-z0-9_-]{8,1900})$/;
export const isOttKey = (key: string): boolean => key.startsWith("ott.");
export const keyOf = (itemId: string): string => `ott.${itemId}`;
export function parseOttKey(key: string): ItemRef | null {
  const ref = decodeItemId(KEY.exec(key)?.[1]);
  return ref && isPlayable(ref) ? ref : null;
}

/** The item, when [id] is one of this service that can play. */
export function itemOf(service: OttService, id: unknown): ItemRef | null {
  const ref = decodeItemId(id);
  return ref && KEY.test(keyOf(id as string)) && hasId(service, ref.provider) ? ref : null;
}

// ── Streams ──

interface Playing {
  stream: OttStream;
  login: string;
  service: string;
  /** Key files named by the playlists fetched for this video, see jioKeyId. */
  keys: Set<string>;
}
const streams = new Map<string, Playing>();
export const forgetStreams = (): void => streams.clear();

async function ask(login: string, ref: ItemRef, until: number): Promise<OttStream> {
  try {
    const headers = (a: AuthData) => ({ ...playHeaders(a), subscriberId: a.crmid, channel_id: ref.channel || ref.content, "Content-Type": "application/x-www-form-urlencoded" });
    return parsePlayback((await call(login, GETURL, headers, { body: playbackBody(ref, new Date()), until })).text, Date.now());
  } catch (e) {
    if (e instanceof HttpError && e.status === 403) throw new OttError("plan", "This Jio number's plan doesn't include it.");
    if (e instanceof HttpError && (e.status === 404 || e.status === 410)) throw new OttError("unavailable", "This video isn't available any more.");
    throw e;
  }
}

/** Tries the logins in turn. Only "not on this plan" or an ended sign-in moves on to the next. */
export async function playWith<T>(logins: string[], play: (login: string) => Promise<T>): Promise<{ login: string; got: T }> {
  let first: unknown;
  for (const login of logins) {
    try { return { login, got: await play(login) }; } catch (e) {
      first ??= e;
      if (!(e instanceof OttError) || (e.reason !== "plan" && e.reason !== "signin")) break;
    }
  }
  throw first ?? new OttError("signin", "Sign in to Jio first.");
}

/** Free videos play with any sign-in: the main one, or another when that one has ended. */
function loginsFor(service: OttService & { onMain: boolean }): string[] {
  if (!isFree(service.ids[0])) return orderNow(service.ids[0], service.onMain);
  return [...(getStoredCredentials() ? [MAIN] : []), ...listOttLogins().filter((l) => !l.expired).map((l) => l.id)];
}

/** The video behind a key; asks Jio again shortly before its link ends. */
export function streamOf(key: string, afresh = false): Promise<Playing> {
  const ref = parseOttKey(key);
  if (!ref) return Promise.reject(new Error("Invalid video id"));
  const c = afresh ? undefined : streams.get(key);
  if (c && Date.now() < c.stream.expiresAtMs - RENEW_BEFORE_MS && (c.login === MAIN || getOttLogin(c.login))) return Promise.resolve(c);
  return once(key, async () => {
    const service = await findService(ref.provider);
    if (!service) throw new OttError("plan", "None of your Jio numbers has this service.");
    const id = service.ids[0];
    const until = Date.now() + ATTEMPT_MS;
    try {
      const { login, got } = await playWith(loginsFor(service), (l) => ask(l, ref, until));
      setLastGood(id, login);
      const playing = { stream: got, login, service: id, keys: streams.get(key)?.keys ?? new Set<string>() };
      streams.delete(key);
      streams.set(key, playing);
      if (streams.size > MAX_STREAMS) streams.delete(streams.keys().next().value!);
      return playing;
    } catch (e) {
      if (e instanceof OttError && (e.reason === "plan" || e.reason === "signin")) forgetLastGood(id);
      throw e;
    }
  });
}

// ── The proxy's side, same shape as for a channel ──

/** Host and path of a key: the query holds a token that changes. "" for anything that isn't a key file on Jio's own servers. */
function jioKeyId(url: string): string {
  if (!isTrustedJio(url)) return "";
  const u = new URL(url);
  let path = u.pathname;
  try { path = decodeURIComponent(path); } catch { return ""; }
  return /(\.pkey|\/aes128\.key)$/i.test(path) ? u.hostname + path : "";
}

/** Keys of Jio's own encrypted videos ask for the sign-in, like a licence: only for a key this video's own playlist named. */
const isJioKey = (p: Playing, url: string): boolean => p.keys.has(jioKeyId(url));

const MAX_KEYS = 2000;
/** Remembers the keys an HLS playlist names. */
function recordKeys(p: Playing, playlist: string, base: string): void {
  for (const [, uri] of playlist.matchAll(/^#EXT-X-(?:SESSION-)?KEY:.*?\bURI="([^"]+)"/gm)) {
    let id = "";
    try { id = jioKeyId(new URL(uri, base).toString()); } catch { /* not an address */ }
    if (id && p.keys.size < MAX_KEYS) p.keys.add(id);
  }
}

/** Every hop must be allowed, and gets only what that host may see. */
async function fetchFor(p: Playing, url: string, init: RequestInit, headers: (url: string) => Record<string, string>, hops = 3): Promise<Response> {
  if (!(await mayFetch(url, p.stream.hosts))) throw new Error("Refusing to fetch an untrusted URL through the stream proxy");
  const res = await fetch(url, { ...init, headers: headers(url), redirect: "manual", signal: AbortSignal.timeout(FETCH_MS) });
  const loc = res.headers.get("location");
  if (res.status < 300 || res.status >= 400 || !loc) return res;
  await res.body?.cancel();
  if (hops <= 0) throw new Error("Too many redirects");
  return fetchFor(p, new URL(loc, url).toString(), init, headers, hops - 1);
}

async function authFor(p: Playing): Promise<AuthData> {
  const auth = await currentAuth(p.login);
  if (!auth) throw new OttError("signin", "This Jio sign-in has ended. Sign in again.");
  return auth;
}

export async function proxyOtt(key: string, target: string, range?: string): Promise<Response> {
  const p = await streamOf(key);
  const url = mayCarryToken(target, p.stream) ? withToken(target, p.stream.token) : target;
  const auth = isJioKey(p, url) ? await authFor(p) : null;
  const res = await fetchFor(p, url, {}, (u) => ({
    ...(auth && isJioKey(p, u) ? licenseHeadersFor(u, p.stream, auth) : streamHeadersFor(u, p.stream)),
    ...(range ? { Range: range } : {}),
  }));
  const isPlaylist = /\.m3u8$/i.test(new URL(target).pathname) || /mpegurl/i.test(res.headers.get("content-type") ?? "");
  if (!res.ok || !isPlaylist) return res;
  const text = await res.text();
  recordKeys(p, text, target); // the route resolves the playlist's links against the same address
  return new Response(text, { status: res.status, headers: { "content-type": res.headers.get("content-type") ?? "application/vnd.apple.mpegurl" } });
}

export async function licenseOtt(key: string, challenge: Buffer): Promise<Buffer> {
  const p = await streamOf(key);
  if (!p.stream.licenseUrl) throw new Error("This video has no DRM license URL");
  const auth = await authFor(p);
  const res = await fetchFor(p, p.stream.licenseUrl, { method: "POST", body: new Uint8Array(challenge) }, (u) => licenseHeadersFor(u, p.stream, auth));
  if (!res.ok) throw new Error(`License request failed (HTTP ${res.status})`);
  return Buffer.from(await res.arrayBuffer());
}

export async function ottPlaybackInfo(key: string) {
  const { stream } = await streamOf(key);
  return { channelId: key, isMpd: stream.isMpd, manifestUrl: stream.url, hasDrm: stream.isMpd && !!stream.licenseUrl, entitled: true };
}
