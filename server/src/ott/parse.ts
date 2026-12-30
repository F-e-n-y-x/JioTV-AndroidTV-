/**
 * Reading Jio's OTT answers (plans, provider directory, catalogue pages). Pure functions, no network.
 * Port of the app's OttRepository.kt; keep the matching rules the same on both sides.
 */
export type Obj = Record<string, unknown>;

/** How sure we are that the account has a service; a higher number wins when it is listed twice. */
export enum Status { UNKNOWN, LEGACY, TOKEN, PLAN, ACTIVE }

/** A service as a Jio plan names it, matched to Jio's catalogue by [resolveProviders]. */
export interface Provider {
  /** Id inside the plan ("Z0012"), not the catalogue's. */
  entitlementId: string;
  name: string;
  image: string | null;
  matchNames: string[];
  status: Status;
  explicitId?: string;
  liveTv: boolean;
  /** Catalogue ids; the first one is the service's id. Empty = no catalogue to show. */
  ids: string[];
}

export interface DirectoryEntry { id: string; names: string[]; displayName: string; image: string | null; active?: boolean; hasFilters: boolean }
export interface FilterGroup { name: string; values: { key: string; label: string }[] }

export interface Item {
  id: string;
  /** What Jio needs to play it. */
  ref: ItemRef;
  title: string;
  subtitle: string | null;
  description: string | null;
  image: string | null;
  wide: string | null;
  year: string | null;
  duration: string | null;
  language: string | null;
  genres: string[];
  rating: string | null;
  type: string | null;
  playable: boolean;
}
export interface ItemRef { provider: string; kind: "provider" | "vod"; id: string; channel: string; content: string; sub: string }
export interface Page { items: Item[]; hasMore: boolean; unsupported: number }

// ── JSON helpers: Jio spells the same field several ways ──

export function parseObject(text: string): Obj | null {
  try {
    const v = JSON.parse(text) as unknown;
    return isObj(v) ? v : null;
  } catch { return null; }
}
export const isObj = (v: unknown): v is Obj => !!v && typeof v === "object" && !Array.isArray(v);
const own = (o: Obj, k: string): unknown => (Object.prototype.hasOwnProperty.call(o, k) ? o[k] : undefined);
export function obj(o: Obj | undefined, ...keys: string[]): Obj | undefined {
  for (const k of keys) { const v = o && own(o, k); if (isObj(v)) return v; }
  return undefined;
}
function arr(o: Obj | undefined, ...keys: string[]): unknown[] | undefined {
  for (const k of keys) { const v = o && own(o, k); if (Array.isArray(v)) return v; }
  return undefined;
}
export function str(o: Obj | undefined, ...keys: string[]): string | undefined {
  for (const k of keys) {
    const v = o && own(o, k);
    if (typeof v === "string" && v.trim()) return v;
    if (typeof v === "number" || typeof v === "boolean") return String(v);
  }
  return undefined;
}
function bool(o: Obj | undefined, ...keys: string[]): boolean | undefined {
  for (const k of keys) {
    const v = o && own(o, k);
    if (typeof v === "boolean") return v;
    if (typeof v === "number") return v !== 0;
    if (typeof v === "string") {
      if (/^(true|1|yes|y|active)$/i.test(v.trim())) return true;
      if (/^(false|0|no|n|inactive)$/i.test(v.trim())) return false;
    }
  }
  return undefined;
}
export function int(o: Obj, fallback: number, ...keys: string[]): number {
  for (const k of keys) { const n = Number(own(o, k) ?? NaN); if (Number.isFinite(n)) return Math.trunc(n); }
  return fallback;
}
const objects = (a: unknown[] | undefined): Obj[] => (a ?? []).filter(isObj);
const uniq = <T>(a: T[]): T[] => [...new Set(a)];

// ── Names ──

export const normName = (s: string): string => s.toLowerCase().replace(/\+/g, "plus").replace(/[^a-z0-9]/g, "");
/** "SonyLIV (Premium)" is looked up both with and without the part in brackets. */
const nameKeys = (s: string): string[] => uniq([normName(s), normName(s.replace(/\([^)]*\)/g, " "))]).filter(Boolean);

const NON_CONTENT = new Set(["mobiledata", "mobiledataentitlement", "wifi", "ott", "ottentitlement", "genericott", "genericottentitlement", "jiodata"]);
const LIVE_EXACT = new Set(["livetv", "livechannels", "tvchannels"]);
const LIVE_SUFFIX = ["livetvchannels", "livetvchannel", "livechannels", "livechannel", "tvchannels", "tvchannel", "channelspack", "channelpack", "livebouquet", "channelbouquet", "livetvpack", "livetvbouquet"];
const LIVE_META = ["livechannel", "livetv", "lineartv", "linear"];
const OTT_META = ["ott", "vod", "combo", "hybrid", "mixed"];

const isNonContent = (p: Provider) => [...p.matchNames, p.name].some((n) => NON_CONTENT.has(normName(n)));
const isLiveBundle = (p: Provider) =>
  p.liveTv || [...p.matchNames, p.name].flatMap(nameKeys).some((n) => LIVE_EXACT.has(n) || LIVE_SUFFIX.some((s) => n.endsWith(s)));

// ── Plans ──

const TYPE_KEYS = ["packageType", "package_type", "packType", "pack_type", "type", "category", "entitlementType", "entitlement_type", "packageCategory", "package_category"];
function isLivePackage(pkg: Obj, detail?: Obj): boolean {
  const kinds = [str(pkg, ...TYPE_KEYS), str(detail, ...TYPE_KEYS)].filter((x): x is string => !!x).map(normName);
  if (kinds.some((k) => OTT_META.some((m) => k.includes(m)))) return false;
  return kinds.some((k) => k === "live" || k === "channels" || LIVE_META.some((m) => k.includes(m)));
}
function isLiveProvider(o: Obj): boolean {
  if (bool(o, "isLiveTv", "is_live_tv", "isLiveOnly", "liveOnly", "isLinear")) return true;
  const k = normName(str(o, "type", "providerType", "provider_type", "category", "contentType", "content_type", "entitlementType", "entitlement_type",
    "businessType", "business_type", "channelType", "channel_type", "mediaType", "media_type") ?? "");
  return k === "channel" || k === "channels" || LIVE_META.some((m) => k.includes(m));
}
/** Plan ids like "Z0012" are never catalogue ids. */
const isPlanId = (s: string) => /^z\d+$/i.test(s);

function planProviders(list: unknown[], status: Status, live: boolean): Provider[] {
  return objects(list).flatMap((o) => {
    const id = str(o, "id", "ID", "providerId", "provider_id");
    if (!id) return [];
    const explicit = str(o, "contentProviderId", "content_provider_id", "catalogProviderId", "catalogueProviderId", "catalogId", "catalogueId")?.trim();
    const alt = str(o, "providerId", "provider_id")?.trim();
    const provider = str(o, "provider", "Provider");
    const name = str(o, "name", "providerName") ?? provider ?? id;
    return [{
      entitlementId: id, name, image: imageUrl(str(o, "image", "logo")), matchNames: uniq([provider ?? name, name]), status,
      explicitId: explicit && !isPlanId(explicit) ? explicit : alt && alt !== id && !isPlanId(alt) ? alt : /^\d+$/.test(id.trim()) ? id.trim() : undefined,
      liveTv: live || isLiveProvider(o), ids: [],
    }];
  });
}

/** Services in a plans answer. [status] is what the endpoint itself promises (ACTIVE or LEGACY). */
export function parsePlans(text: string, status: Status): Provider[] {
  const root = parseObject(text);
  if (!root) return [];
  const result = obj(root, "result", "Result");
  const out: Provider[] = [];
  for (const pkg of objects(arr(root, "PackageInfo", "packageInfo") ?? arr(result, "PackageInfo", "packageInfo"))) {
    const active = bool(pkg, "isactive", "isActive", "IsActive", "status", "planstatus");
    const st = status !== Status.ACTIVE ? status : active === undefined ? Status.PLAN : active ? Status.ACTIVE : Status.LEGACY;
    const detail = obj(pkg, "packageDetail", "PackageDetail", "package_detail");
    out.push(...planProviders(arr(detail, "providers", "Providers") ?? arr(pkg, "Providers", "providers") ?? [], st, isLivePackage(pkg, detail)));
  }
  for (const plan of objects(arr(result, "plans", "Plans")))
    out.push(...planProviders(arr(plan, "providers", "Providers") ?? [], status, isLivePackage(plan)));
  return out;
}

/** The plan names inside Jio's access token: the last resort when neither plans endpoint lists anything. */
export function parseTokenPlans(jwt: string): Provider[] {
  const claims = parseObject(Buffer.from(jwt.split(".")[1] ?? "", "base64url").toString("utf8"));
  const data = obj(claims ?? undefined, "data", "Data");
  const extra = obj(data, "extra", "Extra") ?? parseObject(str(data, "extra", "Extra") ?? "") ?? undefined;
  return objects(arr(obj(extra, "plandetails"), "PackageInfo")).flatMap((pkg) => {
    const id = str(pkg, "planid", "planId");
    if (!id) return [];
    const name = str(pkg, "planname", "planName") ?? id;
    return [{ entitlementId: id, name, image: null, matchNames: [name], status: Status.TOKEN, liveTv: false, ids: [] }];
  });
}

/** One entry per plan id, the surest one. */
export function mergeProviders(list: Provider[]): Provider[] {
  const by = new Map<string, Provider>();
  for (const p of list) {
    const old = by.get(p.entitlementId);
    if (!old || p.status > old.status) by.set(p.entitlementId, p);
  }
  return [...by.values()];
}

// ── Jio's directory of catalogues ──

export function parseDirectory(text: string): DirectoryEntry[] {
  const root = parseObject(text);
  if (!root) return [];
  return objects(arr(obj(root, "data", "Data") ?? root, "provider", "Provider")).flatMap((o) => {
    const id = str(o, "providerId", "provider_id", "id")?.trim();
    if (!id || !isServiceId(id)) return [];
    const provider = str(o, "provider", "name") ?? "";
    const displayName = str(o, "providerName", "displayName") ?? (provider || id);
    return [{ id, names: uniq([...nameKeys(provider), ...nameKeys(displayName)]), displayName, image: imageUrl(str(o, "image", "logo")),
      active: bool(o, "isactive", "isActive", "is_active", "status", "enabled"), hasFilters: !!arr(o, "filters")?.length }];
  });
}

/** A catalogue id: it goes into a URL path. */
export const isServiceId = (s: string): boolean => /^[A-Za-z0-9_-]{1,80}$/.test(s);

type Match = { entries: DirectoryEntry[]; byId: boolean };

function preferActive(hits: DirectoryEntry[]): DirectoryEntry[] {
  const one = [...new Map(hits.map((h) => [h.id, h])).values()];
  const active = one.filter((h) => h.active === true);
  return one.length > 1 && active.length && one.some((h) => h.active === false) ? active : one;
}

/** The catalogue(s) a plan's service may be: none, one, or several to tell apart. */
export function matchDirectory(p: Provider, dir: DirectoryEntry[]): Match {
  const none = { entries: [], byId: false };
  const ids = [p.explicitId, /^\d+$/.test(p.entitlementId.trim()) ? p.entitlementId.trim() : undefined].filter((x): x is string => !!x);
  const byId = preferActive(dir.filter((d) => ids.includes(d.id)));
  if (byId.length) return { entries: byId, byId: true };

  const main = nameKeys(p.name);
  const all = uniq([p.name, ...p.matchNames].flatMap(nameKeys));
  const exact = all.map((c) => ({ c, hits: preferActive(dir.filter((d) => d.names.includes(c))) })).filter((x) => x.hits.length);
  if (exact.length) {
    const unclear = exact.find((x) => main.includes(x.c) && x.hits.length > 1);
    if (unclear) return { entries: unclear.hits, byId: false };
    const single = uniq(exact.filter((x) => x.hits.length === 1).map((x) => x.hits[0]));
    return { entries: single.length === 1 ? single : uniq(exact.flatMap((x) => x.hits)), byId: false };
  }
  // "Sony Live Channels" must not become "SonyLIV".
  if (isLiveBundle(p)) return none;
  for (const c of all.filter((x) => x.length >= 4)) {
    let best = 0;
    let hits: DirectoryEntry[] = [];
    for (const d of dir) for (const n of d.names) {
      if (n.length < 4 || (!n.includes(c) && !c.includes(n))) continue;
      const overlap = Math.min(c.length, n.length);
      if (overlap > best) { best = overlap; hits = [d]; } else if (overlap === best) hits.push(d);
    }
    if (hits.length) return { entries: preferActive(hits), byId: false };
  }
  return none;
}

/** What opening a catalogue's first page showed, to tell several candidates apart. */
export interface Probe { entry: DirectoryEntry; items: Item[]; failed: boolean }

/**
 * Gives each service its catalogue. [probe] opens the first page of up to three candidates when the names fit more
 * than one. Services without a catalogue, data packs and live-TV bundles are left out.
 */
export async function resolveProviders(raw: Provider[], dir: DirectoryEntry[], probe: (e: DirectoryEntry) => Promise<Probe>): Promise<Provider[]> {
  const out = new Map<string, Provider>();
  for (const p of raw) {
    const m = matchDirectory(p, dir);
    let entries = m.entries.length === 1 ? m.entries : [];
    if (m.entries.length >= 2 && m.entries.length <= 3 && !isNonContent(p) && !isLiveBundle(p)) {
      const probes = await Promise.all(m.entries.map(probe));
      if (!probes.some((x) => x.failed)) {
        const playable = probes.filter((x) => x.items.some((i) => i.playable));
        const viable = playable.length ? playable : probes.filter((x) => x.items.length);
        const same = viable.slice(1).every((x) => sameCatalogue(viable[0].items, x.items));
        const count = (x: Probe) => x.items.filter((i) => i.playable).length;
        entries = same
          ? [...viable].sort((a, b) => Number(b.entry.hasFilters) - Number(a.entry.hasFilters) || count(b) - count(a) || b.items.length - a.items.length).slice(0, 1).map((x) => x.entry)
          : viable.map((x) => x.entry);
      }
    }
    if (!entries.length) continue;
    const known: Provider = { ...p, name: entries.length === 1 || m.byId ? entries[0].displayName : p.name, image: p.image ?? entries[0].image, ids: entries.map((e) => e.id) };
    const old = out.get(entries[0].id);
    if (!old || known.status > old.status) out.set(entries[0].id, known);
  }
  return [...out.values()];
}

function sameCatalogue(a: Item[], b: Item[]): boolean {
  if (!a.length || !b.length) return false;
  const ids = (l: Item[]) => new Set(l.flatMap((i) => [i.ref.id, i.ref.content, i.ref.channel]).filter(Boolean).map((s) => s.toLowerCase()));
  const titles = (l: Item[]) => new Set(l.map((i) => `${i.ref.kind}:${i.title.trim().toLowerCase()}`));
  const shared = (x: Set<string>, y: Set<string>) => [...x].filter((v) => y.has(v)).length;
  if (shared(ids(a), ids(b)) * 2 >= Math.min(a.length, b.length)) return true;
  const ta = titles(a), tb = titles(b);
  return shared(ta, tb) * 5 >= Math.min(ta.size, tb.size) * 4;
}

export function parseFilters(text: string, providerId: string): FilterGroup[] {
  const root = parseObject(text);
  if (!root) return [];
  for (const p of objects(arr(obj(root, "data", "Data") ?? root, "provider", "Provider"))) {
    const id = str(p, "providerId", "provider_id");
    const groups = arr(p, "filters", "Filters");
    if ((id && id.toLowerCase() !== providerId.toLowerCase()) || !groups) continue;
    return objects(groups).flatMap((f) => {
      const name = str(f, "filterName", "filter_name");
      const values = objects(arr(f, "values", "Values")).flatMap((v) => {
        const key = str(v, "key", "Key");
        return key ? [{ key, label: str(v, "value", "Value") ?? key }] : [];
      });
      return name && values.length ? [{ name, values }] : [];
    });
  }
  return [];
}

/** Some catalogues answer nothing until a filter is set: the first value of each main one. */
export function fallbackFilters(groups: FilterGroup[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const g of groups) {
    const first = g.values.find((v) => v.key.toLowerCase() !== "all");
    if (first && /genre|type|language/i.test(g.name)) out[g.name] = first.key;
  }
  return out;
}

// ── Catalogue pages ──

/** null: not an answer we understand. */
export function parsePage(text: string, provider: string, limit: number): Page | null {
  const root = parseObject(text);
  if (!root) return null;
  if (int(root, 200, "code", "Code") === 204 || /page out of bounds/i.test(str(root, "message", "Message") ?? "")) return { items: [], hasMore: false, unsupported: 0 };
  const data = arr(root, "data", "Data", "result") ?? arr(obj(root, "data", "Data"), "items") ?? [];
  const items = new Map<string, Item>();
  let unsupported = 0;
  for (const o of objects(data)) {
    const it = mapItem(o, provider);
    if (it === "unsupported") unsupported++;
    else if (it && !items.has(it.id)) items.set(it.id, it);
  }
  return { items: [...items.values()], hasMore: data.length >= limit, unsupported };
}

function mapItem(raw: Obj, provider: string): Item | "unsupported" | null {
  const meta = obj(raw, "metadata");
  const ch = obj(meta, "channel"), co = obj(meta, "content"), parent = obj(meta, "parent");
  let channel = str(raw, "channel_id", "channelId") ?? str(ch, "channel_id", "channelId");
  const content = str(raw, "content_id", "contentId") ?? str(co, "content_id", "contentId");
  const sub = str(raw, "sub_category_id", "subCategoryId") ?? str(co, "sub_category_id", "subCategoryId");
  if (!channel && !content) return null;
  let kind = (str(raw, "stream_type", "streamType") ?? "").toLowerCase();
  const business = (str(raw, "business_type", "businessType") ?? "").toLowerCase();
  if (content && !sub && (business === "svod" || business === "avod" || channel?.toLowerCase() === provider.toLowerCase())) { channel = content; kind = "provider"; }
  if (!kind) kind = channel ? "provider" : "vod";
  if (kind !== "provider" && kind !== "vod") return "unsupported";

  const id = str(raw, "id", "ID") ?? content ?? channel!;
  const image = obj(raw, "image");
  const genres = str(raw, "genre", "genres", "sub_genre", "category") ?? str(co, "genre", "genres", "category") ?? "";
  const description = str(raw, "content_description", "description", "short_description") ?? str(co, "description");
  const releaseYear = (str(raw, "release_date", "releaseDate") ?? "").slice(0, 4);
  const episode = str(raw, "show_name", "episode_no", "episode_number", "season_no") ?? str(parent, "show_name");
  const ref: ItemRef = { provider: provider.toUpperCase(), kind, id, channel: channel ?? "", content: content ?? "", sub: sub ?? "" };
  return {
    id: encodeItemId(ref), ref,
    title: plainText(str(raw, "content_title", "name", "title", "display_name", "show_name") ?? str(parent, "show_name") ?? str(co, "name", "title")
      ?? str(raw, "channel_name") ?? str(ch, "channel_name") ?? "Video"),
    subtitle: str(raw, "genre", "category", "language", "type") ?? str(co, "genre") ?? str(ch, "language") ?? null,
    description: description ? plainText(description) : null,
    image: imageUrl(str(raw, "logoUrl") ?? str(image, "portrait", "list", "square", "cover") ?? str(raw, "logo", "thumbnail", "poster", "poster_url")
      ?? str(obj(ch, "logo"), "portrait") ?? str(ch, "logoUrl") ?? str(co, "thumbnail", "poster")),
    wide: imageUrl(str(image, "landscape", "cover", "banner", "backdrop") ?? str(raw, "landscape", "backdrop", "cover", "banner")
      ?? str(obj(ch, "logo"), "landscape") ?? str(co, "landscape", "backdrop", "banner")),
    year: str(raw, "release_year", "releaseYear", "year") ?? str(co, "release_year", "releaseYear", "year") ?? (/^\d{4}$/.test(releaseYear) ? releaseYear : null),
    duration: durationText(str(raw, "duration", "duration_min", "runtime") ?? str(co, "duration", "duration_min", "runtime", "content_duration")),
    language: languageName(raw, co, ch),
    genres: uniq(genres.split(/[,|/]/).map((g) => g.trim()).filter(Boolean)).slice(0, 8),
    rating: str(raw, "maturity_rating", "maturityRating", "age_rating", "censor_rating", "certificate", "rating") ?? str(co, "maturity_rating", "age_rating", "rating") ?? null,
    type: str(raw, "content_type", "contentType", "asset_type", "type") ?? str(co, "content_type", "contentType", "type") ?? (episode ? "show" : null),
    playable: isPlayable(ref),
  };
}

const LANGUAGES: Record<string, string> = {
  hi: "Hindi", hin: "Hindi", en: "English", eng: "English", ta: "Tamil", tam: "Tamil", te: "Telugu", tel: "Telugu", bn: "Bengali", ben: "Bengali", bangla: "Bengali",
  mr: "Marathi", mar: "Marathi", kn: "Kannada", kan: "Kannada", ml: "Malayalam", mal: "Malayalam", gu: "Gujarati", guj: "Gujarati", pa: "Punjabi", pan: "Punjabi",
  ur: "Urdu", urd: "Urdu", or: "Odia", ori: "Odia", oriya: "Odia", as: "Assamese", asm: "Assamese", bho: "Bhojpuri",
};
function languageName(...from: (Obj | undefined)[]): string | null {
  for (const o of from) {
    const list = arr(o, "audio_languages", "audioLanguages", "languages", "audio_language", "language")?.map((e) => (isObj(e) ? str(e, "name", "label", "display_name", "language", "code") : e));
    const raw = str(o, "language", "languages", "audio_language") ?? list?.find((e): e is string => typeof e === "string");
    const names = (raw ?? "").split(/[,|/]/).map((s) => s.replace(/\(.*?\)/g, "").trim()).filter(Boolean)
      .map((s) => LANGUAGES[s.toLowerCase().split(/[-_]/)[0]] ?? s[0].toUpperCase() + s.slice(1));
    if (names.length) return uniq(names).slice(0, 4).join(", ");
  }
  return null;
}

export const isPlayable = (r: ItemRef): boolean => (r.kind === "provider" ? !!r.channel : !!r.content && !!r.sub);

// ── Item ids: self-contained, so one still plays after a restart or from a saved list ──

const PART_MAX = 300;
export const encodeItemId = (r: ItemRef): string =>
  Buffer.from(JSON.stringify([r.provider, r.kind === "vod" ? 1 : 0, r.id, r.channel, r.content, r.sub])).toString("base64url");

export function decodeItemId(id: unknown): ItemRef | null {
  if (typeof id !== "string" || !/^[A-Za-z0-9_-]{8,3000}$/.test(id)) return null;
  try {
    const a = JSON.parse(Buffer.from(id, "base64url").toString("utf8")) as unknown;
    if (!Array.isArray(a) || a.length !== 6 || (a[1] !== 0 && a[1] !== 1)) return null;
    const s = [a[0], a[2], a[3], a[4], a[5]] as unknown[];
    if (!s.every((x): x is string => typeof x === "string" && x.length <= PART_MAX && !/[\x00-\x1f\x7f]/.test(x)) || !isServiceId(s[0] as string)) return null;
    const [provider, itemId, channel, content, sub] = s as string[];
    return { provider, kind: a[1] ? "vod" : "provider", id: itemId, channel, content, sub };
  } catch { return null; }
}

// ── Text and pictures ──

const ENTITIES: Record<string, string> = { amp: "&", apos: "'", quot: '"', lt: "<", gt: ">", nbsp: " " };
/** Some services send "&apos;" for an apostrophe. */
export const plainText = (s: string): string =>
  s.replace(/&(amp|apos|quot|lt|gt|nbsp|#x[0-9a-f]{1,6}|#\d{1,7});/gi, (all, e: string) => {
    if (e[0] !== "#") return ENTITIES[e.toLowerCase()];
    const n = /^#x/i.test(e) ? parseInt(e.slice(2), 16) : Number(e.slice(1));
    return n >= 1 && n <= 0x10ffff ? String.fromCodePoint(n) : all;
  });

/** Jio's stand-in for a missing picture (a red JioTV logo). */
const NO_PICTURE = "119b60d39e71be3757f102ed93370edd";
export function imageUrl(raw: string | undefined): string | null {
  const s = (raw ?? "").trim();
  if (!s || s.includes(NO_PICTURE)) return null;
  const abs = /^https?:\/\//i.test(s) ? s.replace(/^http:/i, "https:") : /^[a-z][a-z0-9+.-]*:/i.test(s) ? "" : `https://img.media.jio.com/${s.replace(/^\/+/, "")}`;
  if (!abs) return null;
  return abs.includes("?") ? abs : `${abs}?width=480&optimize=high`;
}

/** Jio gives minutes or seconds without saying which: 600 and more are seconds. */
export function durationText(raw: string | undefined): string | null {
  const s = (raw ?? "").trim();
  if (!s) return null;
  if (!/^\d+$/.test(s)) return s;
  const min = Number(s) >= 600 ? Math.floor(Number(s) / 60) : Number(s);
  if (min <= 0) return null;
  const h = Math.floor(min / 60), m = min % 60;
  return [h ? `${h}h` : "", m || !h ? `${m}m` : ""].filter(Boolean).join(" ");
}
