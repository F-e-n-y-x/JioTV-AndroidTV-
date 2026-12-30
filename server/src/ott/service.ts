import { jio } from "../config";
import { jioRequest } from "../jio/http";
import { needsRefresh } from "../jio/tokens";
import type { AuthData } from "../jio/types";
import { mainRejected, refreshNow } from "../refresh";
import { getOttChoices, getStoredCredentials, listOttLogins, retryOttLogin, saveOttServices, type OttService } from "../store/db";
import { FREE, isFree, languageOf } from "./free";
import { isTrustedJio } from "./hosts";
import { choiceOf, loginAuth, loginsWith, MAIN, maskMobile, renewLogin } from "./logins";
import {
  fallbackFilters, mergeProviders, parseDirectory, parseFilters, parsePage, parsePlans, parseTokenPlans, resolveProviders, Status,
  type DirectoryEntry, type FilterGroup, type Item, type Page, type Provider,
} from "./parse";
import { isDenial, OttError } from "./playback";

/** What the OTT pages show: services, their catalogues and search. Port of the app's OttRepository.kt. */

const ACTIVE_PLANS = "https://jiotvapi.media.jio.com/userservice/apis/v1/plans";
const LEGACY_PLANS = "https://tv.media.jio.com/apis/v2.1/plans/get?langId=6";
const DIRECTORY = "https://api-jiotv.media.jio.com/cnf/provider";
const CATALOGUE = "https://content-jiotv.media.jio.com/apis/browse/provider";

const MIN = 60_000;
const LIMIT = 30;
export const MAX_PAGE = 500;
const RECHECK_MS = 6 * 60 * MIN;
const SEARCH_MS = 12_000;
const SEARCH_MAX = 100;

/** Jio calls, replaceable in tests. */
export const net = { request: jioRequest };

// ── Calls with a login ──

const signedOut = () => new OttError("signin", "This Jio sign-in has ended. Sign in again.");
const busy = (m = "Jio isn't answering. Try again in a minute.") => new OttError("busy", m);

async function authOf(id: string): Promise<AuthData | null> {
  if (id !== MAIN) return loginAuth(id);
  const c = getStoredCredentials();
  if (!c || !needsRefresh(c.authToken, c.updatedAt, Date.now())) return c;
  await refreshNow();
  return getStoredCredentials();
}

async function renewed(id: string, failed: string): Promise<AuthData | null> {
  if (id !== MAIN) return renewLogin(id, failed);
  if (getStoredCredentials()?.authToken === failed) await refreshNow({ force: true });
  const c = getStoredCredentials();
  return c && c.authToken !== failed ? c : null;
}

/** The login's tokens as they are now, for a licence request. */
export const currentAuth = authOf;

/** One call to Jio: renews the token once when Jio refuses it, and asks once more when Jio's server fails. */
export async function call(id: string, url: string, headers: (a: AuthData) => Record<string, string>, opts: { body?: string; until?: number } = {}): Promise<{ status: number; text: string }> {
  if (!isTrustedJio(url)) throw new OttError("unavailable", "Not a Jio address.");
  const start = await authOf(id);
  if (!start) throw signedOut();
  let auth: AuthData = start;
  for (let renewedOnce = false, again = false; ;) {
    const left = opts.until ? opts.until - Date.now() : 15_000;
    if (left <= 0) throw busy();
    let r: { status: number; text: string };
    try {
      r = await net.request({ method: opts.body === undefined ? "GET" : "POST", url, headers: headers(auth), body: opts.body, timeoutMs: left });
    } catch (e) {
      console.warn("[ott]", (e as Error).message);
      throw busy();
    }
    if (r.status >= 200 && r.status < 300) return r;
    if (r.status === 401 || r.status === 419) {
      const next: AuthData | null = renewedOnce ? null : await renewed(id, auth.authToken);
      if (!next) throw signedOut();
      renewedOnce = true;
      auth = next;
      continue;
    }
    if (r.status >= 500 && !again) { again = true; continue; }
    if (r.status === 429) throw busy("Jio asks to wait a little. Try again in a minute.");
    if (r.status >= 500) throw busy();
    if (r.status === 403 && isDenial(r.text)) throw new OttError("plan", "This Jio number's plan doesn't include it.");
    throw new HttpError(r.status);
  }
}
/** An answer with no meaning of its own: what it means depends on the call. */
export class HttpError extends OttError {
  constructor(readonly status: number) { super("unavailable", `Jio refused the request (HTTP ${status}).`); }
}

const signIn = (a: AuthData) => ({ accesstoken: a.authToken, ssotoken: a.ssoToken, crmid: a.crmid, uniqueId: a.uniqueId, deviceId: a.deviceId });
const device = { Accept: "application/json", os: jio.OS, devicetype: jio.DEVICE_TYPE, "User-Agent": jio.USER_AGENT };
export const playHeaders = (a: AuthData) => ({ ...device, ...signIn(a), userId: a.userId, versionCode: "422" });
const directoryHeaders = (a: AuthData) => ({ ...device, ...signIn(a), "X-AccessToken": a.authToken, "X-VersionCode": "4.0", "X-Platform": "android" });
/** The catalogue must not get an X-AccessToken. */
const catalogueHeaders = (a: AuthData) => ({ ...device, ...signIn(a) });

/** Directory and catalogues are the same for every account: the main login reads them, or another when that one has ended. */
async function read(url: string, headers: (a: AuthData) => Record<string, string>): Promise<{ status: number; text: string }> {
  let first: unknown;
  for (const id of [...(getStoredCredentials() ? [MAIN] : []), ...listOttLogins().filter((l) => !l.expired).map((l) => l.id)]) {
    try { return await call(id, url, headers); } catch (e) {
      first ??= e;
      if (!(e instanceof OttError) || e.reason !== "signin") throw e;
    }
  }
  throw first ?? new OttError("signin", "Sign in to Jio first.");
}

// ── Caches ──

/** Keeps the newest [max] answers, each used for [ttl]; an older one is still there when Jio doesn't answer. */
class Cache<T> {
  private readonly m = new Map<string, { at: number; v: T }>();
  constructor(private readonly max: number, private readonly ttl: number) {}
  fresh(k: string): T | undefined { const e = this.m.get(k); return e && Date.now() - e.at < this.ttl ? e.v : undefined; }
  any(k: string): T | undefined { return this.m.get(k)?.v; }
  set(k: string, v: T): T {
    this.m.delete(k);
    this.m.set(k, { at: Date.now(), v });
    if (this.m.size > this.max) this.m.delete(this.m.keys().next().value!);
    return v;
  }
  values(): T[] { return [...this.m.values()].map((e) => e.v); }
  clear(): void { this.m.clear(); }
}
const directories = new Cache<DirectoryEntry[]>(1, 24 * 60 * MIN);
const mainServices = new Cache<OttService[]>(1, 5 * MIN);
const filterCache = new Cache<FilterGroup[]>(16, 60 * MIN);
const pages = new Cache<Page>(60, 30 * MIN);
export function clearCaches(): void {
  for (const c of [directories, mainServices, filterCache, pages]) c.clear();
}

const running = new Map<string, Promise<unknown>>();
/** Callers asking for the same thing at the same time share one request. */
export function once<T>(key: string, work: () => Promise<T>): Promise<T> {
  const r = running.get(key) as Promise<T> | undefined;
  if (r) return r;
  const p = work().finally(() => running.delete(key));
  running.set(key, p);
  return p;
}

// ── Services ──

function directory(refresh = false): Promise<DirectoryEntry[]> {
  const c = refresh ? undefined : directories.fresh("");
  if (c) return Promise.resolve(c);
  return once("directory", async () => {
    try {
      const d = parseDirectory((await read(DIRECTORY, directoryHeaders)).text);
      if (!d.length) throw busy("Jio's list of services couldn't be read. Try again.");
      return directories.set("", d);
    } catch (e) {
      const old = directories.any("");
      if (old) return old;
      throw e;
    }
  });
}

/** What a login's plan has. Throws when the plan couldn't be read, so the last known list stays. */
async function servicesOf(id: string, refresh: boolean): Promise<OttService[]> {
  const active = await call(id, ACTIVE_PLANS, playHeaders);
  const legacy = await call(id, LEGACY_PLANS, (a) => ({ ...playHeaders(a), "X-Platform": "android_mobile" })).catch(() => null);
  let found: Provider[] = mergeProviders([...parsePlans(active.text, Status.ACTIVE), ...(legacy ? parsePlans(legacy.text, Status.LEGACY) : [])]);
  if (!found.length) found = parseTokenPlans((await authOf(id))?.authToken ?? "");
  if (!found.length) return [];
  const resolved = await resolveProviders(found, await directory(refresh), async (entry) => {
    try { return { entry, items: (await page(entry.id, 0, {})).items, failed: false }; } catch (e) {
      return { entry, items: [], failed: !(e instanceof HttpError) };
    }
  });
  return resolved.map((p) => ({ ids: p.ids, name: p.name, image: p.image }));
}

/** The main login's services. Kept per account: another sign-in starts afresh. */
export async function servicesOnMain(refresh = false): Promise<OttService[]> {
  const c = getStoredCredentials();
  if (!c) return [];
  const key = `${c.mobile ?? ""}:${c.crmid}`;
  const known = refresh ? undefined : mainServices.fresh(key);
  if (known) return known;
  return once(`main:${key}`, async () => {
    try { return mainServices.set(key, await servicesOf(MAIN, refresh)); } catch (e) {
      const old = mainServices.any(key);
      if (old && !(e instanceof OttError && e.reason === "signin")) return old;
      throw e;
    }
  });
}

/** Reads what an extra login's plan has. False when it couldn't be read; the last known list stays. */
export const checkServices = (id: string, refresh = false): Promise<boolean> => once(`login:${id}`, async () => {
  if (refresh) retryOttLogin(id); // "ended" may have been Jio's mistake: asking again starts afresh
  try {
    saveOttServices(id, await servicesOf(id, false), Date.now());
    return true;
  } catch (e) {
    console.warn("[ott] services of an OTT login:", (e as Error).message);
    return false;
  }
});

export interface ServiceView { id: string; name: string; image: string | null; free: boolean; language: string | null; logins: string[]; choice: string | null }
interface Known { all: (OttService & { free: boolean })[]; main: OttService[]; error?: OttError }

const same = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();
export const hasId = (s: OttService, id: string): boolean => s.ids.some((i) => same(i, id));

/** Every service any login has, then the free ones. */
export async function known(refresh = false): Promise<Known> {
  const logins = listOttLogins();
  if (!getStoredCredentials() && !logins.length) return { all: [], main: [] };
  const due = logins.filter((l) => refresh || (!l.expired && !l.checkedAt));
  let error: OttError | undefined;
  const [main] = await Promise.all([
    servicesOnMain(refresh).catch((e) => { error = e instanceof OttError ? e : new OttError("unavailable", "Something went wrong. Try again."); return []; }),
    ...due.map((l) => checkServices(l.id, refresh)),
  ]);
  // Looked at some hours ago: read again for the next visit, without waiting.
  for (const l of logins) if (!l.expired && l.checkedAt && !refresh && Date.now() - l.checkedAt > RECHECK_MS) void checkServices(l.id);

  const all: Known["all"] = [];
  const add = (list: OttService[], free: boolean) => {
    for (const s of list) if (s.ids.length && !all.some((k) => s.ids.some((i) => hasId(k, i)))) all.push({ ...s, free });
  };
  add(main.filter((s) => !isFree(s.ids[0])), false);
  for (const l of listOttLogins()) if (!l.expired) add(l.services.filter((s) => !isFree(s.ids[0])), false);
  add(FREE.map((f) => ({ ids: [f.id], name: f.name, image: null })), true);
  return { all, main, error };
}

export async function findService(id: string): Promise<(OttService & { free: boolean; onMain: boolean }) | null> {
  const k = await known();
  const s = k.all.find((x) => hasId(x, id));
  if (!s && k.error) throw k.error;
  return s ? { ...s, onMain: k.main.some((m) => hasId(m, id)) } : null;
}

/** The answer of GET /api/ott. */
export async function overview(refresh = false) {
  const k = await known(refresh);
  const main = getStoredCredentials();
  const logins = listOttLogins();
  const choices = getOttChoices();
  const services: ServiceView[] = k.all.map((s) => {
    const id = s.ids[0];
    const any = main ? [MAIN] : logins.filter((l) => !l.expired).slice(0, 1).map((l) => l.id);
    return { id, name: s.name, image: s.image, free: s.free, language: s.free ? languageOf(id) : null, logins: s.free ? any : loginsWith(id, k.main.some((m) => hasId(m, id)), logins), choice: s.free ? null : choiceOf(id, logins, choices) };
  });
  return {
    signedIn: !!main || logins.length > 0,
    logins: [
      ...(main ? [{ id: MAIN, mobile: maskMobile(main.mobile ?? ""), main: true, expired: mainRejected(), services: k.main.length }] : []),
      ...logins.map((l) => ({ id: l.id, mobile: maskMobile(l.mobile), main: false, expired: l.expired, services: l.services.length })),
    ],
    services,
    ...(k.error ? { error: k.error.message } : {}),
  };
}

// ── Catalogues ──

export async function filtersOf(provider: string): Promise<FilterGroup[]> {
  const c = filterCache.fresh(provider);
  if (c) return c;
  return once(`filters:${provider}`, async () =>
    filterCache.set(provider, parseFilters((await read(`${DIRECTORY}?providerId=${encodeURIComponent(provider)}`, directoryHeaders)).text, provider)));
}

function pageUrl(provider: string, n: number, filters: Record<string, string>): string {
  const q = new URLSearchParams({ page: String(n), limit: String(LIMIT) });
  for (const k of Object.keys(filters).sort()) if (filters[k].trim() && filters[k].toLowerCase() !== "all") q.append(k, filters[k]);
  return `${CATALOGUE}/${encodeURIComponent(provider)}?${q}`;
}

async function page(provider: string, n: number, filters: Record<string, string>): Promise<Page> {
  const url = pageUrl(provider, n, filters);
  const c = pages.fresh(url);
  if (c) return c;
  return once(url, async () => {
    const get = async (u: string): Promise<Page> => {
      const r = await read(u, catalogueHeaders);
      const p = r.status === 204 ? { items: [], hasMore: false, unsupported: 0 } : parsePage(r.text, provider, LIMIT);
      if (!p) throw busy("Jio's answer couldn't be read. Try again.");
      return p;
    };
    let p = await get(url);
    if (url === pageUrl(provider, n, {}) && !p.items.length && !p.unsupported && p.hasMore) {
      const f = fallbackFilters(await filtersOf(provider).catch(() => []));
      if (Object.keys(f).length) p = await get(pageUrl(provider, n, f)).catch(() => p);
    }
    return pages.set(url, p);
  });
}

/** What goes to the browser: without the parts only the server needs. */
export type ItemView = Omit<Item, "ref">;
const view = ({ ref: _ref, ...rest }: Item): ItemView => rest;

/** A page of a service, from each of its catalogues. [wanted] keeps only filters the service has. */
export async function browse(service: OttService, n: number, wanted: Record<string, string>) {
  const asked = Object.entries(wanted).filter(([, v]) => v && v.toLowerCase() !== "all");
  const groups = await filtersOf(service.ids[0]).catch((e) => { if (asked.length) throw e; return [] as FilterGroup[]; });
  const filters: Record<string, string> = {};
  for (const [k, v] of asked) {
    if (!groups.some((g) => g.name === k && g.values.some((x) => x.key === v))) throw new BadRequest("This service has no such filter.");
    filters[k] = v;
  }
  const got = await Promise.allSettled(service.ids.map((id) => page(id, n, filters)));
  const ok = got.flatMap((g) => (g.status === "fulfilled" ? [g.value] : []));
  if (!ok.length) throw (got[0] as PromiseRejectedResult).reason;
  const items = new Map(ok.flatMap((p) => p.items).map((i) => [i.id, view(i)]));
  return { items: [...items.values()], page: n, hasMore: n < MAX_PAGE && ok.some((p) => p.hasMore), filters: groups };
}
export class BadRequest extends Error {}

export const titleOf = (itemId: string): string | undefined => {
  for (const p of pages.values()) { const i = p.items.find((x) => x.id === itemId); if (i) return i.title; }
  return undefined;
};

/** Looks in what was opened lately and the first page of every service: Jio has no search of its own for these. */
export async function search(q: string): Promise<(ItemView & { service: string; serviceName: string })[]> {
  const words = q.toLowerCase().split(/\s+/).filter(Boolean);
  const { all, error } = await known();
  if (!all.length && error) throw error;
  const todo = all.flatMap((s) => s.ids);
  const until = Date.now() + SEARCH_MS;
  const worker = async () => { while (todo.length && Date.now() < until) await page(todo.shift()!, 0, {}).catch(() => null); };
  let timer: NodeJS.Timeout | undefined;
  await Promise.race([Promise.all([worker(), worker(), worker(), worker()]), new Promise((r) => { timer = setTimeout(r, SEARCH_MS); })]);
  clearTimeout(timer);

  const found = new Map<string, { rank: number; item: ItemView & { service: string; serviceName: string } }>();
  for (const i of pages.values().flatMap((p) => p.items)) {
    const title = i.title.toLowerCase();
    const text = [title, i.language, i.type, ...i.genres].join(" ").toLowerCase();
    if (found.has(i.id) || !words.every((w) => text.includes(w))) continue;
    const s = all.find((x) => hasId(x, i.ref.provider));
    if (!s) continue;
    const rank = title.startsWith(words[0]) ? 0 : words.every((w) => title.includes(w)) ? 1 : 2;
    found.set(i.id, { rank, item: { ...view(i), service: s.ids[0], serviceName: s.name } });
  }
  return [...found.values()].sort((a, b) => a.rank - b.rank).slice(0, SEARCH_MAX).map((f) => f.item);
}
