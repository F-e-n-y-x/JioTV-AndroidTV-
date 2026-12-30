import dns from "node:dns/promises";
import net from "node:net";

/** Where an OTT request may go, and what it may carry there. */

/** Jio's own servers over TLS: the only place tokens go. */
export function isTrustedJio(url: string): boolean {
  const u = parse(url);
  return !!u && u.protocol === "https:" && u.port === "" && (u.hostname === "jio.com" || u.hostname.endsWith(".jio.com"));
}
export const hostOf = (url: string): string => parse(url)?.hostname ?? "";

function parse(url: string): URL | null {
  try {
    const u = new URL(url);
    if (u.username || u.password) return null;
    u.hostname = u.hostname.replace(/\.$/, "");
    return u;
  } catch { return null; }
}

const LOCAL = new net.BlockList();
for (const [ip, bits] of [["0.0.0.0", 8], ["10.0.0.0", 8], ["100.64.0.0", 10], ["127.0.0.0", 8], ["169.254.0.0", 16], ["172.16.0.0", 12], ["192.0.0.0", 24], ["192.0.2.0", 24],
  ["192.168.0.0", 16], ["198.18.0.0", 15], ["198.51.100.0", 24], ["203.0.113.0", 24], ["224.0.0.0", 3]] as const) LOCAL.addSubnet(ip, bits, "ipv4");

/** True for an address on the internet, false for this machine, the home network and reserved ranges. */
export function isPublicAddress(ip: string): boolean {
  if (net.isIPv4(ip)) return !LOCAL.check(ip, "ipv4");
  // Global IPv6 is 2000::/3. Left out inside it: documentation, 6to4 and Teredo, which can wrap a private IPv4 address.
  return net.isIPv6(ip) && /^[23][0-9a-f]{3}:/i.test(ip) && !/^(2002:|2001:0{0,4}:|2001:0?db8:)/i.test(ip);
}

/** Replaceable in tests. */
export const resolver = { lookup: async (host: string): Promise<string[]> => (await dns.lookup(host, { all: true })).map((a) => a.address) };
const checked = new Map<string, { at: number; ok: boolean }>();

/**
 * May the proxy fetch [url] for a video whose answer from Jio named [allowed] hosts? Jio's own servers, or exactly one
 * of those hosts at a public address. HTTPS on the default port only: a name re-pointed at the home network after this
 * check then fails the certificate check.
 */
export async function mayFetch(url: string, allowed: ReadonlySet<string>): Promise<boolean> {
  if (isTrustedJio(url)) return true;
  const u = parse(url);
  if (!u || u.protocol !== "https:" || u.port !== "" || !allowed.has(u.hostname) || net.isIP(u.hostname.replace(/^\[|\]$/g, ""))) return false;
  const c = checked.get(u.hostname);
  if (c && Date.now() - c.at < 60_000) return c.ok;
  let ok = false;
  try {
    const ips = await resolver.lookup(u.hostname);
    ok = ips.length > 0 && ips.every(isPublicAddress);
  } catch { return false; }
  if (checked.size > 200) checked.clear();
  checked.set(u.hostname, { at: Date.now(), ok });
  return ok;
}
export const forgetHosts = (): void => checked.clear();
