import assert from "node:assert/strict";
import test from "node:test";
import {
  initExtraChannels,
  getExtraChannels,
  isExtraChannel,
  getExtraChannelSync,
  isTokenExpired,
  normalizeClearKey,
  parseM3u,
} from "../src/jio/extraChannels";
import { getChannels } from "../src/jio/channels";
import { isJioUpstream } from "../src/proxy/streamProxy";

test("extra channels initialization and lookup", async () => {
  initExtraChannels();
  const channels = await getExtraChannels();
  assert.ok(channels.length > 20, "Should have more than 20 extra channels loaded");

  // Verify Sony Ten 1 HD
  assert.equal(isExtraChannel("162"), true);
  const sony162 = getExtraChannelSync("162");
  assert.ok(sony162);
  assert.equal(sony162.channelNumber, 162);
  assert.equal(sony162.group, "Sports");
  assert.ok(sony162.streamUrl.includes(".m3u8"));

  // Verify Zee TV HD
  assert.equal(isExtraChannel("167"), true);
  const zee167 = getExtraChannelSync("167");
  assert.ok(zee167);
  assert.equal(zee167.channelNumber, 167);
  assert.equal(zee167.isMpd, true);

  // Verify Star Sports 1 HD
  assert.equal(isExtraChannel("1106"), true);
  const star1106 = getExtraChannelSync("1106");
  assert.ok(star1106);
  assert.equal(star1106.channelNumber, 1106);
  assert.equal(star1106.group, "Sports");

  // Verify SET HD
  assert.equal(isExtraChannel("291"), true);
  const set291 = getExtraChannelSync("291");
  assert.ok(set291);
  assert.equal(set291.channelNumber, 291);
  assert.equal(set291.group, "Entertainment");
});

test("isTokenExpired logic", () => {
  const expiredUrl = "https://example.com/index.mpd?__hdnea__=st=1000~exp=1500~acl=/*";
  assert.equal(isTokenExpired(expiredUrl), true);

  const futureEpoch = Math.floor(Date.now() / 1000) + 10000;
  const freshUrl = `https://example.com/index.mpd?__hdnea__=st=1000~exp=${futureEpoch}~acl=/*`;
  assert.equal(isTokenExpired(freshUrl), false);

  assert.equal(isTokenExpired("https://example.com/plain.m3u8"), false);
});

test("normalizeClearKey handles hex pairs and JWK JSON", () => {
  const hex = "5cffe00d95d35ec1960cf440cd9bff82:d08778d36a258f3c806c7cc205c3d8fd";
  assert.equal(normalizeClearKey(hex), hex);

  const jwk = JSON.stringify({
    keys: [{ kty: "oct", kid: "5c_eDZXTXsGWDPRAzZv_gg", k: "0Id402oljzyAbHzCBcPY_Q" }],
    type: "temporary",
  });
  assert.equal(
    normalizeClearKey(jwk),
    "e5cfde0d95d35ec1960cf440cd9bff82:d08778d36a258f3c806c7cc205c3d8fd",
  );

  assert.equal(normalizeClearKey("{not-json"), "");
});

test("parseM3u parses #EXTHTTP cookie, ClearKey JWK, and filters with knownOnly", () => {
  const sample = [
    "#EXTM3U",
    "#KODIPROP:inputstream.adaptive.license_type=com.clearkey.alpha",
    '#KODIPROP:inputstream.adaptive.license_key={"keys":[{"kty":"oct","kid":"5c_eDZXTXsGWDPRAzZv_gg","k":"0Id402oljzyAbHzCBcPY_Q"}],"type":"temporary"}',
    "#EXTVLCOPT:http-user-agent=plaYtv/7.1.4 (Linux;Android 10) 1.0",
    '#EXTHTTP:{"cookie":"__hdnea__=st=100~exp=9999999999~acl=/*~hmac=abc"}',
    '#EXTINF:-1 tvg-id="Star Sports 1 HD" tvg-name="Star Sports 1 HD" group-title="Sports" tvg-language="English",Star Sports 1 HD',
    "https://jiotvbpkmob.cdn.jio.com/bpk-tv/Star_Sports_HD1_MOB/WDVLive/index.mpd?__hdnea__=st=100~exp=9999999999~acl=/*~hmac=abc",
    '#EXTINF:-1 tvg-id="Unknown Random Channel" tvg-name="Unknown Random Channel" group-title="Other",Unknown Random Channel',
    "https://sxcce.dpdns.org/jpf/m/Unknown_MOB.m3u8",
  ].join("\n");

  const known = parseM3u(sample, { knownOnly: true });
  assert.equal(known.length, 1);
  assert.equal(known[0].channelNumber, 1106);
  assert.equal(known[0].isMpd, true);
  assert.equal(known[0].userAgent, "plaYtv/7.1.4 (Linux;Android 10) 1.0");
  assert.equal(known[0].cookie, "__hdnea__=st=100~exp=9999999999~acl=/*~hmac=abc");
  assert.equal(
    known[0].licenseKey,
    "e5cfde0d95d35ec1960cf440cd9bff82:d08778d36a258f3c806c7cc205c3d8fd",
  );
  assert.equal(parseM3u(sample).length, 2);
});

test("the proxy reaches the JiotvPlus host over plain https only", () => {
  assert.equal(isJioUpstream("https://sxcce.dpdns.org/jpf/m/X.m3u8"), true);
  assert.equal(isJioUpstream("http://sxcce.dpdns.org/jpf/m/X.m3u8"), false);
  assert.equal(isJioUpstream("https://sxcce.dpdns.org:8443/x"), false);
  assert.equal(isJioUpstream("https://a.sxcce.dpdns.org/x"), false);
});
