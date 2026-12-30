import { test } from "node:test";
import assert from "node:assert/strict";
import {
  decodeItemId, durationText, encodeItemId, fallbackFilters, imageUrl, mergeProviders, parseDirectory, parseFilters, parsePage, parsePlans, parseTokenPlans,
  plainText, resolveProviders, Status, type DirectoryEntry, type Probe,
} from "../src/ott/parse";
import { licenseHeadersFor, OttError, parsePlayback, playbackBody, streamHeadersFor, withToken } from "../src/ott/playback";
import { forgetHosts, isPublicAddress, isTrustedJio, mayFetch, resolver } from "../src/ott/hosts";

const auth = { ssoToken: "SSO", authToken: "ACCESS", refreshToken: "REFRESH", crmid: "CRM", uniqueId: "UNIQUE", deviceId: "DEVICE", userId: "USER" };
const plans = JSON.stringify({ PackageInfo: [
  { isactive: true, packageDetail: { providers: [
    { id: "Z0001", provider: "Sony", name: "SonyLIV (Premium)" }, { id: "Z0002", name: "Mobile Data" }, { id: "Z0003", name: "Sony Live Channels" }, { id: "Z0004", name: "Twin" }] } },
  { isactive: false, packageDetail: { providers: [{ id: "Z0001", provider: "Sony", name: "SonyLIV (Premium)" }] } },
] });
const directory = JSON.stringify({ data: { provider: [
  { providerId: 101, provider: "sonyliv", providerName: "SonyLIV", filters: [{}] },
  { providerId: "102", provider: "twin", providerName: "Twin A" }, { providerId: "103", provider: "twin", providerName: "Twin B" }, { providerId: "../x", provider: "bad" },
] } });
const never = async (entry: DirectoryEntry): Promise<Probe> => { throw new Error(`asked for ${entry.id}`); };

test("plans and directory: the service gets its catalogue, data and live packs are left out", async () => {
  const found = mergeProviders(parsePlans(plans, Status.ACTIVE));
  assert.deepEqual(found.map((p) => [p.entitlementId, p.status]), [["Z0001", Status.ACTIVE], ["Z0002", Status.ACTIVE], ["Z0003", Status.ACTIVE], ["Z0004", Status.ACTIVE]]);
  const dir = parseDirectory(directory);
  assert.deepEqual(dir.map((d) => d.id), ["101", "102", "103"], "an id that can't go into an address is dropped");
  const got = await resolveProviders(found.slice(0, 3), dir, never);
  assert.deepEqual(got.map((p) => [p.name, p.ids]), [["SonyLIV", ["101"]]]);
  assert.deepEqual(parsePlans("not json", Status.ACTIVE), []);
});

test("two catalogues with one name: told apart by their first page", async () => {
  const twin = mergeProviders(parsePlans(plans, Status.ACTIVE)).slice(3);
  const dir = parseDirectory(directory);
  const items = (p: string, n: string[]) => parsePage(JSON.stringify({ data: n.map((id) => ({ id, content_title: id, channel_id: id })) }), p, 30)!.items;
  const probe = (by: Record<string, string[] | null>) => async (entry: DirectoryEntry): Promise<Probe> => ({ entry, items: by[entry.id] ? items(entry.id, by[entry.id]!) : [], failed: by[entry.id] === null });
  assert.deepEqual((await resolveProviders(twin, dir, probe({ 102: [], 103: ["a"] })))[0].ids, ["103"], "the one with videos");
  assert.deepEqual((await resolveProviders(twin, dir, probe({ 102: ["a", "b"], 103: ["a", "b"] })))[0].ids.length, 1, "the same videos twice");
  assert.deepEqual((await resolveProviders(twin, dir, probe({ 102: ["a"], 103: ["b"] })))[0].ids, ["102", "103"], "both when they differ");
  assert.deepEqual(await resolveProviders(twin, dir, probe({ 102: null, 103: ["b"] })), [], "no guess when one didn't answer");
});

test("plans inside the access token", () => {
  const jwt = `h.${Buffer.from(JSON.stringify({ data: { extra: JSON.stringify({ plandetails: { PackageInfo: [{ planid: "P1", planname: "SonyLIV" }] } }) } })).toString("base64url")}.s`;
  assert.deepEqual(parseTokenPlans(jwt).map((p) => [p.entitlementId, p.name, p.status]), [["P1", "SonyLIV", Status.TOKEN]]);
  assert.deepEqual(parseTokenPlans("junk"), []);
});

test("filters, and the first ones to set when a catalogue needs one", () => {
  const f = parseFilters(JSON.stringify({ data: { provider: [{ providerId: "101", filters: [
    { filterName: "genre", values: [{ key: "all", value: "All" }, { key: "dr", value: "Drama" }] }, { filterName: "sort", values: [{ key: "new" }] }, { filterName: "empty", values: [] }] }] } }), "101");
  assert.deepEqual(f.map((g) => g.name), ["genre", "sort"]);
  assert.deepEqual(f[1].values, [{ key: "new", label: "new" }]);
  assert.deepEqual(fallbackFilters(f), { genre: "dr" });
});

test("catalogue page", () => {
  const p = parsePage(JSON.stringify({ data: [
    { id: "v1", stream_type: "vod", content_id: "c1", sub_category_id: "s1", content_title: "Tom &amp; Co", image: { portrait: "a/b.jpg", landscape: "http://x.jio.com/w.jpg" },
      duration: 5400, language: "hi", genre: "Drama, Crime", release_date: "2024-05-01" },
    { id: "v2", business_type: "SVOD", content_id: "c2", content_title: "No way in" },
    { id: "v3", stream_type: "live", channel_id: "9" }, { id: "v4" }, "junk",
    { id: "v1", stream_type: "vod", content_id: "c1", sub_category_id: "s1" },
  ] }), "abc", 6)!;
  assert.equal(p.hasMore, true);
  assert.equal(p.unsupported, 1);
  assert.equal(p.items.length, 2);
  const [a, b] = p.items;
  assert.deepEqual([a.title, a.duration, a.language, a.genres, a.year, a.playable], ["Tom & Co", "1h 30m", "Hindi", ["Drama", "Crime"], "2024", true]);
  assert.equal(a.image, "https://img.media.jio.com/a/b.jpg?width=480&optimize=high");
  assert.match(a.wide!, /^https:\/\/x\.jio\.com\/w\.jpg/);
  assert.deepEqual([b.ref.kind, b.ref.channel, b.playable], ["provider", "c2", true]);
  assert.deepEqual(parsePage('{"code":204}', "abc", 6), { items: [], hasMore: false, unsupported: 0 });
  assert.equal(parsePage("<html>", "abc", 6), null);
});

test("small texts", () => {
  assert.equal(plainText("&#39;a&#x27; &bogus; &#1114112;"), "'a' &bogus; &#1114112;");
  assert.deepEqual([durationText("45"), durationText("7200"), durationText("0"), durationText("1h")], ["45m", "2h", null, "1h"]);
  assert.equal(imageUrl("javascript:alert(1)"), null);
  assert.equal(imageUrl("x/119b60d39e71be3757f102ed93370edd.png"), null);
});

test("item ids: only what we wrote ourselves is accepted", () => {
  const ref = { provider: "ABC", kind: "vod", id: "i", channel: "", content: "c", sub: "s" } as const;
  assert.deepEqual(decodeItemId(encodeItemId(ref)), ref);
  const raw = (v: unknown) => Buffer.from(JSON.stringify(v)).toString("base64url");
  for (const bad of [null, 5, "", "x", "../../etc/passwd", raw({}), raw(["ABC", 2, "i", "", "c", "s"]), raw(["A/B", 1, "i", "", "c", "s"]), raw(["ABC", 1, "i\n", "", "c", "s"]),
    raw(["ABC", 1, "i", "", "c"]), raw(["ABC", 1, 7, "", "c", "s"]), raw(["ABC", 1, "i".repeat(301), "", "c", "s"])]) assert.equal(decodeItemId(bad), null, String(bad));
});

// ── Playback ──

const reasonOf = (body: object) => {
  try { parsePlayback(JSON.stringify(body), 0); } catch (e) { assert.ok(e instanceof OttError); return [e.reason, e.link]; }
  return ["ok", undefined];
};
test("why a video doesn't play", () => {
  assert.equal(reasonOf({ code: 403 })[0], "plan");
  assert.equal(reasonOf({ code: 200, message: "No eligible plans" })[0], "plan");
  assert.equal(reasonOf({ code: 404 })[0], "unavailable");
  assert.equal(reasonOf({ code: 503 })[0], "busy");
  assert.equal(reasonOf({ result: "file:///etc/passwd" })[0], "format");
  assert.deepEqual(reasonOf({ algoNumber: 10, deepLinkUrl: "https://www.zee5.com/movies/x" }), ["app", "https://www.zee5.com/movies/x"]);
  assert.deepEqual(reasonOf({ algoNumber: 10, deepLinkUrl: "https://zee5.com.evil.example/x" }), ["app", undefined]);
  assert.deepEqual(reasonOf({ algoNumber: 3, deepLinkUrl: "https://partner.example/x?token=SECRET" }), ["app", undefined], "a link that can hold a sign-in stays here");
});

test("form of the geturl call", () => {
  const now = new Date("2026-12-31T01:02:03Z");
  const base = { provider: "ABC", id: "i", channel: "ch", content: "c", sub: "s" };
  assert.equal(playbackBody({ ...base, kind: "provider" }, now), "stream_type=provider&begin=20261231T010203&srno=20261231&channel_id=ch");
  assert.match(playbackBody({ ...base, kind: "vod" }, now), /provider_id=ABC&sub_category_id=s&content_id=c$/);
});

test("sign-in and token go only where they belong", () => {
  const s = parsePlayback(JSON.stringify({
    mpd: { bitrates: { auto: "http://cdn.partner.example/v/a.mpd?hdnea=exp=1900000000~hmac=T" }, key: "https://lic.partner.example/wv" },
    headers: { "X-Partner": "p", accesstoken: "bad", Host: "bad" }, drmHeaders: { "X-Lic": "l" }, nvAuthorizations: "NV",
  }), 0);
  assert.equal(s.isMpd, true);
  assert.match(s.url, /^https:/);
  assert.equal(s.expiresAtMs, 1900000000_000);
  assert.deepEqual([...s.hosts], ["cdn.partner.example", "lic.partner.example"]);
  assert.deepEqual(s.streamHeaders, { "X-Partner": "p" });
  const secret = /ACCESS|SSO|CRM|UNIQUE|DEVICE|USER/;
  const lic = licenseHeadersFor("https://lic.partner.example/wv", s, auth);
  assert.deepEqual(lic, { "Content-Type": "application/octet-stream", "X-Lic": "l", "nv-authorizations": "NV" });
  assert.doesNotMatch(JSON.stringify(streamHeadersFor("https://cdn.partner.example/v/1.m4s", s)), secret);
  assert.match(streamHeadersFor("https://cdn.partner.example/v/1.m4s", s).Cookie, /hmac=T/);
  assert.deepEqual([streamHeadersFor("https://lic.partner.example/x", s).Cookie, streamHeadersFor("https://lic.partner.example/x", s)["X-Partner"]], [undefined, undefined]);
  assert.equal(licenseHeadersFor("https://tv.media.jio.com/k", s, auth).accesstoken, "ACCESS");
  assert.equal(withToken("https://a.jio.com/x?__hdnea__=old&b=1", "new"), "https://a.jio.com/x?__hdnea__=new&b=1");
});

test("hosts: Jio, or a named host at a public address", async () => {
  for (const u of ["https://jio.com/x", "https://tv.media.jio.com/x"]) assert.equal(isTrustedJio(u), true, u);
  for (const u of ["http://tv.media.jio.com/", "https://jio.com.evil.example/", "https://eviljio.com/", "https://a@tv.media.jio.com/", "https://tv.media.jio.com:8443/", "x"]) assert.equal(isTrustedJio(u), false, u);
  for (const ip of ["127.0.0.1", "10.1.1.1", "192.168.1.5", "172.20.0.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1", "::ffff:10.0.0.1", "2002:0a00:0001::", "x"]) assert.equal(isPublicAddress(ip), false, ip);
  for (const ip of ["8.8.8.8", "172.32.0.1", "2606:4700::1111"]) assert.equal(isPublicAddress(ip), true, ip);
  const real = resolver.lookup;
  const at: Record<string, string[]> = { "cdn.partner.example": ["8.8.8.8"], "home.partner.example": ["8.8.8.8", "192.168.1.1"] };
  resolver.lookup = async (h) => { if (!at[h]) throw new Error("ENOTFOUND"); return at[h]; };
  try {
    const named = new Set(["cdn.partner.example", "home.partner.example", "gone.example", "8.8.8.8"]);
    const ok = (u: string) => mayFetch(u, named);
    assert.equal(await ok("https://cdn.partner.example/x"), true);
    assert.equal(await ok("https://a.jio.com/x"), true);
    for (const u of ["http://cdn.partner.example/x", "https://cdn.partner.example:8080/x", "https://x.cdn.partner.example/", "https://other.example/", "https://home.partner.example/", "https://gone.example/", "https://8.8.8.8/", "file:///etc/passwd"])
      assert.equal(await ok(u), false, u);
  } finally { resolver.lookup = real; forgetHosts(); }
});
