import { after, before, beforeEach, test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import Fastify, { type FastifyInstance } from "fastify";
import cookie from "@fastify/cookie";
import rateLimit from "@fastify/rate-limit";

// db.ts opens SQLite in DATA_DIR at import time, so point it at a throwaway dir first.
process.env.DATA_DIR = fs.mkdtempSync(path.join(os.tmpdir(), "jtv-ott-"));

type M<T> = T extends Promise<infer U> ? U : never;
let app: FastifyInstance;
let db: M<ReturnType<typeof loadDb>>, service: M<ReturnType<typeof loadService>>, logins: M<ReturnType<typeof loadLogins>>, play: M<ReturnType<typeof loadPlay>>, hosts: M<ReturnType<typeof loadHosts>>;
const loadDb = () => import("../src/store/db");
const loadService = () => import("../src/ott/service");
const loadLogins = () => import("../src/ott/logins");
const loadPlay = () => import("../src/ott/play");
const loadHosts = () => import("../src/ott/hosts");

const jwt = (who: string, exp = 4_000_000_000) => `h.${Buffer.from(JSON.stringify({ who, exp })).toString("base64url")}.sig`;
const authFor = (who: string, exp?: number) => ({ ssoToken: `SSO-${who}`, authToken: jwt(who, exp), refreshToken: `REFRESH-${who}`, crmid: `CRM-${who}`, uniqueId: `UNIQ-${who}`, deviceId: `DEV-${who}`, userId: `USER-${who}` });
const MAIN_NO = "9000000001", EXTRA_NO = "9000000002";

/** A made-up Jio. */
interface Sent { url: string; headers: Record<string, string>; body?: string }
let sent: Sent[] = [];
let geturl: (who: string, s: Sent) => { status: number; text: string };
let planOf: Record<string, string[]>;
const video = (o: object = {}) => ({ status: 200, text: JSON.stringify({ code: 200, bitrates: { auto: "https://cdn.partner.example/v/a.m3u8?hdnea=exp=1900000000~hmac=TOKEN" }, ...o }) });
const denied = { status: 200, text: JSON.stringify({ code: 403 }) };
const item = (p: string, n: number) => ({ id: `${p}-${n}`, stream_type: "vod", content_id: `c${n}`, sub_category_id: "s", content_title: `Film ${n} of ${p}`, genre: n ? "Drama" : "Comedy" });

async function fakeJio(o: { url: string; headers: Record<string, string>; body?: string }) {
  sent.push(o);
  const u = new URL(o.url);
  const who = o.headers.crmid.slice(4);
  const json = (v: unknown) => ({ status: 200, text: JSON.stringify(v) });
  if (u.pathname.endsWith("/v1/plans")) return json({ PackageInfo: [{ isactive: true, packageDetail: { providers: planOf[who].map((name, i) => ({ id: `Z${i}`, name })) } }] });
  if (u.pathname.includes("/plans/get")) return json({});
  if (u.pathname === "/cnf/provider") {
    if (u.searchParams.has("providerId")) return json({ data: { provider: [{ providerId: u.searchParams.get("providerId"), filters: [{ filterName: "genre", values: [{ key: "dr", value: "Drama" }] }] }] } });
    return json({ data: { provider: [{ providerId: "101", provider: "Alpha" }, { providerId: "102", provider: "Beta" }, { providerId: "310016", provider: "raw" }] } });
  }
  if (u.pathname.includes("/browse/provider/")) { const p = u.pathname.split("/").pop()!; return json({ data: [item(p, 0), item(p, 1)] }); }
  if (u.pathname.endsWith("/geturl")) return geturl(who, o);
  throw new Error(`unexpected ${o.url}`);
}

before(async () => {
  [db, service, logins, play, hosts] = await Promise.all([loadDb(), loadService(), loadLogins(), loadPlay(), loadHosts()]);
  service.net.request = fakeJio as typeof service.net.request;
  hosts.resolver.lookup = async (h) => (h === "home.partner.example" ? ["192.168.1.1"] : ["8.8.8.8"]);
  logins.jioLogin.sendOtp = async () => {};
  logins.jioLogin.verifyOtp = async () => authFor("extra");
  (await import("../src/store/settings")).disableAuth();
  app = Fastify({ routerOptions: { maxParamLength: 2000 } });
  app.addContentTypeParser("*", { parseAs: "buffer" }, (_r, b, done) => done(null, b));
  await app.register(cookie);
  await app.register(rateLimit, { global: false, keyGenerator: (r) => String(r.headers["x-ip"] ?? "1") });
  await (await import("../src/api/ott")).registerOttRoutes(app);
  await (await import("../src/api/play")).registerPlayRoutes(app);
  await (await import("../src/api/playlist")).registerPlaylistRoutes(app);
});
after(() => app.close());

let ip = 0;
const req = async (method: "GET" | "POST" | "PUT" | "DELETE", url: string, payload?: object, headers = {}) => {
  const r = await app.inject({ method, url, payload, headers: { "x-ip": String(ip), ...headers } });
  // Nothing the dashboard gets may hold a sign-in or a full number. Only /api/play names the video's link.
  assert.doesNotMatch(r.body, /SSO-|REFRESH-|CRM-|UNIQ-|DEV-|USER-|h\.ey|\.sig|900000000\d/, url);
  if (!url.startsWith("/api/play/") && !url.startsWith("/api/proxy")) assert.doesNotMatch(r.body, /hmac|TOKEN/, url);
  return { status: r.statusCode, body: r.headers["content-type"]?.toString().includes("json") ? r.json() : r.body };
};
beforeEach(() => {
  ip++;
  for (const l of db.listOttLogins()) logins.removeLogin(l.id);
  db.saveCredentials(authFor("main"), MAIN_NO, Date.now());
  service.clearCaches();
  play.forgetStreams();
  sent = [];
  planOf = { main: ["Alpha"], extra: ["Alpha", "Beta"] };
  geturl = () => video();
});
const addExtra = async () => (await req("POST", "/api/ott/logins/verify", { mobile: EXTRA_NO, otp: "123456" })).body.id as string;
const firstItem = async (s: string) => (await req("GET", `/api/ott/services/${s}/items`)).body.items[0].id as string;
const usedForVideo = () => sent.filter((s) => s.url.includes("geturl")).map((s) => s.headers.crmid.slice(4));

test("signed out", async () => {
  db.clearCredentials();
  assert.deepEqual((await req("GET", "/api/ott")).body, { signedIn: false, logins: [], services: [] });
  assert.equal((await req("GET", "/api/ott/services/101/items")).status, 404);
  assert.deepEqual((await req("GET", "/api/ott/search?q=film")).body, { items: [] });
  assert.equal(sent.length, 0);
});

test("logins: add, list, masked numbers, choose, remove", async () => {
  assert.match((await req("POST", "/api/ott/logins/verify", { mobile: `+91 ${MAIN_NO}`, otp: "123456" })).body.error, /already signed in/);
  assert.equal((await req("POST", "/api/ott/logins/send", { mobile: MAIN_NO })).status, 400);
  for (const mobile of ["123", "1234567890", 9000000002, null, "90000000021"]) assert.equal((await req("POST", "/api/ott/logins/verify", { mobile, otp: "123456" })).status, 400, String(mobile));
  assert.deepEqual((await req("POST", "/api/ott/logins/send", { mobile: EXTRA_NO })).body, { ok: true });
  const id = await addExtra();
  assert.equal(await addExtra(), id, "the same number again replaces the old sign-in");

  const s = (await req("GET", "/api/ott")).body;
  assert.deepEqual(s.logins, [
    { id: "main", mobile: "••••••0001", main: true, expired: false, services: 1 },
    { id, mobile: "••••••0002", main: false, expired: false, services: 2 },
  ]);
  const by = (n: string) => s.services.find((x: { id: string }) => x.id === n);
  assert.deepEqual([by("101").logins, by("102").logins, by("310016").free], [["main", id], [id], true]);
  assert.deepEqual([by("101").language, by("310016").language], [null, "Hindi"], "Free is sorted by language");

  assert.equal((await req("PUT", "/api/ott/services/101/login", { login: "nobody" })).status, 400);
  assert.equal((await req("PUT", "/api/ott/services/999/login", { login: id })).status, 404);
  assert.equal((await req("PUT", "/api/ott/services/310016/login", { login: id })).status, 400);
  assert.equal((await req("PUT", "/api/ott/services/101/login", { login: id })).status, 200);
  assert.equal((await req("GET", "/api/ott")).body.services[0].choice, id);
  const { markOttLoginExpired, getOttLogin } = await import("../src/store/db");
  markOttLoginExpired(id, getOttLogin(id)!.authToken);
  assert.equal((await req("GET", "/api/ott")).body.services[0].choice, null, "a signed-out number isn't used, so automatic takes over");
  assert.equal((await req("DELETE", "/api/ott/logins/main")).status, 400);
  assert.equal((await req("DELETE", `/api/ott/logins/${id}`)).status, 200);
  assert.equal((await req("DELETE", `/api/ott/logins/${id}`)).status, 404);
  const left = (await req("GET", "/api/ott")).body;
  assert.deepEqual([left.logins.length, left.services[0].choice, left.services.some((x: { id: string }) => x.id === "102")], [1, null, false]);
});

test("codes: at most 5 sent and 10 tried a minute", async () => {
  const many = async (n: number, url: string, body: object) => { let last = 0; for (let i = 0; i < n; i++) last = (await req("POST", url, body)).status; return last; };
  assert.equal(await many(5, "/api/ott/logins/send", { mobile: EXTRA_NO }), 200);
  assert.equal(await many(1, "/api/ott/logins/send", { mobile: EXTRA_NO }), 429);
  assert.equal(await many(10, "/api/ott/logins/verify", { mobile: "1", otp: "1" }), 400);
  assert.equal(await many(1, "/api/ott/logins/verify", { mobile: "1", otp: "1" }), 429);
});

test("Jio's own words never carry a secret to the dashboard", async () => {
  const real = logins.jioLogin.verifyOtp;
  try {
    logins.jioLogin.verifyOtp = async () => { throw new Error(`bad otp for ${EXTRA_NO} ssotoken=SSO-extra`); };
    assert.equal((await req("POST", "/api/ott/logins/verify", { mobile: EXTRA_NO, otp: "123456" })).status, 502);
    logins.jioLogin.verifyOtp = async () => JSON.parse('x"SSO-extra"');
    assert.match((await req("POST", "/api/ott/logins/verify", { mobile: EXTRA_NO, otp: "123456" })).body.error, /couldn't be read/);
  } finally { logins.jioLogin.verifyOtp = real; }
});

test("catalogue, filters and search", async () => {
  const p = (await req("GET", "/api/ott/services/101/items?page=0&genre=dr")).body;
  assert.deepEqual([p.items.length, p.page, p.hasMore, p.filters[0].name], [2, 0, false, "genre"]);
  assert.deepEqual(Object.keys(p.items[0]).sort(), ["description", "duration", "genres", "id", "image", "language", "playable", "rating", "subtitle", "title", "type", "wide", "year"]);
  assert.ok(sent.some((s) => s.url.endsWith("/101?page=0&limit=30&genre=dr")));
  assert.ok(sent.filter((s) => s.url.includes("/browse/")).every((s) => !("X-AccessToken" in s.headers)));
  const asked = sent.length;
  await req("GET", "/api/ott/services/101/items?page=0&genre=dr");
  assert.equal(sent.length, asked, "from the cache");
  for (const q of ["page=-1", "page=x", "page=501", "genre=nope", "limit=999", "genre=dr&genre=dr"]) assert.equal((await req("GET", `/api/ott/services/101/items?${q}`)).status, 400, q);
  for (const id of ["102", "..%2Fx", "a%20b"]) assert.equal((await req("GET", `/api/ott/services/${id}/items`)).status, 404, id);

  const found = (await req("GET", "/api/ott/search?q=COMEDY%20%20101")).body.items;
  assert.deepEqual(found.map((f: { title: string; serviceName: string }) => [f.title, f.serviceName]), [["Film 0 of 101", "Alpha"]]);
  assert.ok((await req("GET", "/api/ott/search?q=drama")).body.items.length > 5, "free services too");
});

test("playing: only a missing plan or an ended sign-in moves on to the next login", async () => {
  const id = await addExtra();
  const it = await firstItem("101");
  const go = async () => { sent = []; play.forgetStreams(); return (await req("POST", "/api/ott/services/101/play", { item: it })).body; };

  geturl = (who) => (who === "main" ? denied : video());
  assert.deepEqual(await go(), { ok: true, key: `ott.${it}`, title: "Film 0 of 101" });
  assert.deepEqual(usedForVideo(), ["main", "extra"]);
  await go();
  assert.deepEqual(usedForVideo(), ["extra"], "the one that played it last goes first");

  await req("PUT", "/api/ott/services/101/login", { login: "main" });
  assert.equal((await go()).reason, "plan");
  assert.deepEqual(usedForVideo(), ["main"], "a chosen login is the only one asked");
  await req("PUT", "/api/ott/services/101/login", { login: null });

  geturl = () => ({ status: 503, text: "" });
  assert.equal((await go()).reason, "busy");
  assert.deepEqual(usedForVideo(), ["main", "main"], "asked once more, not another login");
  geturl = () => ({ status: 200, text: JSON.stringify({ deepLinkUrl: "https://www.zee5.com/x", algoNumber: 10 }) });
  assert.deepEqual([(await go()).reason, (await go()).link, usedForVideo().length], ["app", "https://www.zee5.com/x", 1]);

  for (const item of [undefined, "x", it.slice(0, -4), await firstItem("102")]) assert.equal((await req("POST", "/api/ott/services/101/play", { item })).status, 400);
  assert.equal(db.getOttLogin(id)!.expired, false);
});

test("an ended sign-in: renewed once and shared, else marked", async () => {
  const id = await addExtra();
  const it = await firstItem("102");
  const real = { ...logins.jioLogin };
  let renewals = 0;
  try {
    let good = "";
    geturl = (_w, s) => (s.headers.accesstoken === good ? video() : { status: 401, text: "" });
    logins.jioLogin.refreshTokens = async () => { renewals++; await new Promise((r) => setTimeout(r, 20)); good = jwt("extra2"); return { ...authFor("extra"), authToken: good }; };
    const [a, b] = await Promise.all([logins.renewLogin(id, jwt("extra")), logins.renewLogin(id, jwt("extra"))]);
    assert.deepEqual([renewals, a?.authToken, b?.authToken], [1, good, good]);
    assert.equal((await logins.renewLogin(id, jwt("extra")))?.authToken, good, "someone else already renewed that token");
    assert.equal(renewals, 1);
    assert.equal((await req("POST", "/api/ott/services/102/play", { item: it })).body.ok, true);

    good = "none";
    logins.jioLogin.refreshTokens = async () => { throw new Error("Jio request timed out"); };
    assert.equal((await req("POST", "/api/ott/services/102/play", { item: it })).body.reason, "signin");
    assert.equal(db.getOttLogin(id)!.expired, false, "no answer is not a no");
    logins.jioLogin.refreshTokens = async () => { throw new Error("Refresh failed: refresh token not found"); };
    logins.jioLogin.recoverSession = async () => { throw new Error("Session recovery failed: HTTP 400"); };
    assert.equal((await req("POST", "/api/ott/services/102/play", { item: it })).body.reason, "signin");
    assert.equal((await req("GET", "/api/ott")).body.logins[1].expired, true);
  } finally { Object.assign(logins.jioLogin, real); }
});

test("the scheduler renews extra logins close to their end", async () => {
  const id = await addExtra();
  const real = { ...logins.jioLogin };
  let renewals = 0;
  try {
    logins.jioLogin.refreshTokens = async () => { renewals++; return authFor("extra"); };
    await logins.renewDueLogins();
    assert.equal(renewals, 0);
    db.saveOttLogin(id, EXTRA_NO, authFor("extra", Math.floor(Date.now() / 1000) + 600), Date.now());
    await logins.renewDueLogins();
    assert.deepEqual([renewals, db.getOttLogin(id)!.authToken], [1, jwt("extra")]);
  } finally { Object.assign(logins.jioLogin, real); }
});

test("a key plays through the player's routes, each host with its own headers", async () => {
  await addExtra();
  const it = await firstItem("102");
  geturl = () => video({ bitrates: {}, mpd: { bitrates: { auto: "https://cdn.partner.example/v/a.mpd?hdnea=exp=1900000000~hmac=TOKEN" }, key: "https://tv.media.jio.com/wv" } });
  const { key } = (await req("POST", "/api/ott/services/102/play", { item: it })).body;
  const info = (await req("GET", `/api/play/${key}`)).body;
  assert.deepEqual([info.channelId, info.isMpd, info.hasDrm, info.entitled], [key, true, true, true]);

  const calls: { url: string; headers: Record<string, string> }[] = [];
  const real = globalThis.fetch;
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    calls.push({ url, headers: init.headers as Record<string, string> });
    if (url.includes("/away")) return new Response(null, { status: 302, headers: { location: "https://evil.example/x" } });
    if (url.includes(".mpd")) return new Response("<MPD></MPD>", { headers: { "content-type": "application/dash+xml" } });
    return new Response("bytes");
  }) as typeof fetch;
  const proxy = (u: string, k = key) => app.inject({ url: `/api/proxy?cid=${encodeURIComponent(k)}&u=${encodeURIComponent(u)}` });
  try {
    assert.match((await proxy(info.manifestUrl)).body, /<BaseURL>https:\/\/cdn\.partner\.example\/v\/<\/BaseURL>/);
    assert.equal((await proxy("https://cdn.partner.example/v/1.m4s")).body, "bytes");
    await proxy("https://cdn.partner.example/v/2.m4s?sig=a%2Bb%2Fc%3D&p=5%25");
    assert.equal(calls.at(-1)!.url, "https://cdn.partner.example/v/2.m4s?sig=a%2Bb%2Fc%3D&p=5%25", "a signature arrives unchanged");
    assert.doesNotMatch(JSON.stringify(calls), /SSO-|CRM-|\.sig/);
    const before = calls.length;
    for (const u of ["https://evil.example/x", "http://cdn.partner.example/x", "http://127.0.0.1/x", "https://home.partner.example/x"]) assert.equal((await proxy(u)).statusCode, 502, u);
    assert.equal(calls.length, before, "never asked");
    assert.equal((await proxy("https://cdn.partner.example/away")).statusCode, 502);
    assert.equal(calls.at(-1)!.url, "https://cdn.partner.example/away", "a redirect to an unnamed host isn't followed");
    for (const k of ["ott.x", "ott.", "ott.../../x", `ott.${"A".repeat(1901)}`]) assert.equal((await proxy("https://a.jio.com/x", k)).statusCode, 502, k.slice(0, 20));

    const lic = await app.inject({ method: "POST", url: `/api/play/${key}/license`, payload: Buffer.from("c"), headers: { "content-type": "application/octet-stream" } });
    assert.equal(lic.body, "bytes");
    assert.deepEqual([calls.at(-1)!.url, calls.at(-1)!.headers.crmid], ["https://tv.media.jio.com/wv?hdnea=exp=1900000000~hmac=TOKEN", "CRM-extra"], "the licence with the login that plays it");
  } finally { globalThis.fetch = real; }
});

test("an access code doesn't open OTT videos; the dashboard's player gets its own links", async () => {
  const s = await import("../src/store/settings");
  const it = await firstItem("101");
  const { key } = (await req("POST", "/api/ott/services/101/play", { item: it })).body;
  const real = globalThis.fetch;
  let fetched = 0;
  globalThis.fetch = (async () => { fetched++; return new Response("#EXTM3U\n#EXTINF:4,\n1.ts\n", { headers: { "content-type": "application/vnd.apple.mpegurl" } }); }) as typeof fetch;
  s.setAdminPassword("made-up-password");
  db.addCode("TV", "TESTCODE", Date.now());
  const u = encodeURIComponent("https://cdn.partner.example/v/1.ts");
  try {
    sent = [];
    for (const url of [`/live/${key}?code=TESTCODE`, `/live/${key}.m3u8?code=TESTCODE`, `/live/${key}.mpd?code=TESTCODE`, `/seg?cid=${key}&u=${u}&code=TESTCODE`, `/dash/TESTCODE/${key}/1.m4s`]) {
      const r = await app.inject({ url });
      assert.deepEqual([r.statusCode, /partner|TOKEN/.test(r.body)], [404, false], url);
    }
    const lic = await app.inject({ method: "POST", url: `/license/${key}?code=TESTCODE`, payload: Buffer.from("c"), headers: { "content-type": "application/octet-stream" } });
    assert.equal(lic.statusCode, 404, lic.body);
    for (const url of [`/api/play/${key}?code=TESTCODE`, `/api/proxy?cid=${key}&u=${u}&code=TESTCODE`]) assert.equal((await app.inject({ url })).statusCode, 401, url);
    assert.deepEqual([fetched, sent.length], [0, 0], "nobody was asked");
    const shared = await import("../src/proxy/streamProxy");
    for (const p of [shared.getPlaybackInfo(key), shared.proxyUpstream(key, "https://cdn.partner.example/v/1.ts"), shared.proxyLicense(key, Buffer.from("c"))]) await assert.rejects(p, { statusCode: 404 });

    s.disableAuth();
    const m = await app.inject({ url: `/api/proxy?cid=${key}&u=${encodeURIComponent("https://cdn.partner.example/v/a.m3u8")}` });
    assert.ok(m.body.includes(`\n/api/proxy?cid=${encodeURIComponent(key)}&u=${u}\n`), m.body);
  } finally { globalThis.fetch = real; s.disableAuth(); }
});

test("the sign-in goes only to key files the video's own playlist named", async () => {
  await addExtra();
  const it = await firstItem("102");
  geturl = () => video({ bitrates: { auto: "https://jiovod.cdn.jio.com/v/a.m3u8?__hdnea__=exp=1900000000~hmac=TOKEN" } });
  const { key } = (await req("POST", "/api/ott/services/102/play", { item: it })).body;
  const calls: { url: string; headers: Record<string, string> }[] = [];
  const real = globalThis.fetch;
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    calls.push({ url, headers: init.headers as Record<string, string> });
    if (url.includes("moved.pkey")) return new Response(null, { status: 302, headers: { location: "https://tv.media.jio.com/other.pkey" } });
    if (!new URL(url).pathname.endsWith(".m3u8")) return new Response("bytes");
    return new Response(["#EXTM3U", '#EXT-X-KEY:METHOD=AES-128,URI="https://tv.media.jio.com/k/aes128.key?t=1"', '#EXT-X-KEY:METHOD=AES-128,URI="keys/1%202.pkey",IV=0x1',
      '#EXT-X-KEY:METHOD=AES-128,URI="moved.pkey"', '#EXT-X-KEY:METHOD=AES-128,URI="https://tv.media.jio.com/apis/profile"', '#EXT-X-KEY:METHOD=AES-128,URI="https://evil.example/x.pkey"',
      "#EXTINF:4,", "https://tv.media.jio.com/seg.pkey", ""].join("\n"), { headers: { "content-type": "application/vnd.apple.mpegurl" } });
  }) as typeof fetch;
  const ask = async (u: string) => {
    calls.length = 0;
    await app.inject({ url: `/api/proxy?cid=${key}&u=${encodeURIComponent(u)}` });
    return calls.map((x) => "accesstoken" in x.headers || /SSO-|CRM-/.test(JSON.stringify(x.headers)));
  };
  const jioKey = "https://tv.media.jio.com/k/aes128.key";
  try {
    assert.deepEqual(await ask(jioKey), [false], "before any playlist named it");
    assert.deepEqual(await ask("https://jiovod.cdn.jio.com/v/a.m3u8"), [false]);
    for (const u of [`${jioKey}?t=1`, "https://jiovod.cdn.jio.com/v/keys/1%202.pkey"]) assert.deepEqual(await ask(u), [true], u);
    assert.deepEqual(await ask("https://jiovod.cdn.jio.com/v/moved.pkey"), [true, false], "not on to where a redirect leads");
    for (const u of ["https://tv.media.jio.com/apis/profile", "https://tv.media.jio.com/seg.pkey", "https://tv.media.jio.com/other.pkey", "https://tv.media.jio.com/x?u=/k/aes128.key", "https://a.jio.com/x?f=a.pkey",
      "https://a.jio.com/k/aes128.key", "https://a.jio.com/x#a.pkey", "https://tv.media.jio.com/k/aes128.key/x"]) assert.deepEqual(await ask(u), [false], u);
    assert.deepEqual(await ask("https://evil.example/x.pkey"), [], "never asked");
    await play.streamOf(key, true);
    assert.deepEqual(await ask(jioKey), [true], "still known after the link is renewed");
  } finally { globalThis.fetch = real; }
});

test("a video's link is asked for again before it ends", async () => {
  const it = await firstItem("101");
  let n = 0;
  geturl = () => video({ bitrates: { auto: `https://cdn.partner.example/a.m3u8?hdnea=exp=${Math.floor(Date.now() / 1000) + (n++ ? 3600 : 10)}~hmac=TOKEN${n}` } });
  const { key } = (await req("POST", "/api/ott/services/101/play", { item: it })).body;
  assert.match((await req("GET", `/api/play/${key}`)).body.manifestUrl, /TOKEN2/);
  await req("GET", `/api/play/${key}`);
  assert.equal(n, 2);
});

test("a locked dashboard keeps all of it closed", async () => {
  const s = await import("../src/store/settings");
  s.setAdminPassword("made-up-password");
  for (const [m, u] of [["GET", "/api/ott"], ["POST", "/api/ott/logins/send"], ["POST", "/api/ott/logins/verify"], ["DELETE", "/api/ott/logins/x"], ["PUT", "/api/ott/services/1/login"],
    ["GET", "/api/ott/services/1/items"], ["GET", "/api/ott/search?q=a"], ["POST", "/api/ott/services/1/play"]] as const) assert.equal((await req(m, u)).status, 401, `${m} ${u}`);
});
