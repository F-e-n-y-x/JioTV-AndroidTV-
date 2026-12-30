import type { FastifyInstance, FastifyReply } from "fastify";
import { requireAdmin } from "./auth";
import { isServiceId } from "../ott/parse";
import { OttError } from "../ott/playback";
import { cleanMobile, forgetLastGood, isMainNumber, jioLogin, keepLogin, MAIN, removeLogin } from "../ott/logins";
import { BadRequest, browse, checkServices, findService, MAX_PAGE, overview, search, titleOf } from "../ott/service";
import { forgetStreams, itemOf, keyOf, streamOf } from "../ott/play";
import { getOttLogin, setOttChoice } from "../store/db";
import { redactSecrets } from "../util/redact";

/** OTT services and the extra Jio logins for them (dashboard only). No answer holds a token or a full number. */
const VERIFY_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };
const SEND_LIMIT = { config: { rateLimit: { max: 5, timeWindow: "1 minute" } } };
const MAIN_NUMBER = "That's the number this server is already signed in with. Its services are here already.";

export async function registerOttRoutes(app: FastifyInstance): Promise<void> {
  const admin = { preHandler: requireAdmin };

  app.get<{ Querystring: { refresh?: string } }>("/api/ott", admin, (req) => overview(req.query.refresh === "1"));

  // ── Logins ──
  app.post<{ Body: { mobile?: unknown } | null }>("/api/ott/logins/send", { ...SEND_LIMIT, ...admin }, async (req, reply) => {
    const mobile = cleanMobile(req.body?.mobile);
    if (!mobile) return bad(reply, "Enter a 10-digit mobile number.");
    if (isMainNumber(mobile)) return bad(reply, MAIN_NUMBER);
    try {
      await jioLogin.sendOtp(mobile);
      return { ok: true };
    } catch (e) { return failed(reply, e); }
  });

  app.post<{ Body: { mobile?: unknown; otp?: unknown } | null }>("/api/ott/logins/verify", { ...VERIFY_LIMIT, ...admin }, async (req, reply) => {
    const mobile = cleanMobile(req.body?.mobile);
    const otp = String(req.body?.otp ?? "").trim();
    if (!mobile) return bad(reply, "Enter a 10-digit mobile number.");
    if (!/^\d{4,8}$/.test(otp)) return bad(reply, "Enter the code from the SMS.");
    if (isMainNumber(mobile)) return bad(reply, MAIN_NUMBER);
    try {
      const id = keepLogin(mobile, await jioLogin.verifyOtp(mobile, otp), Date.now());
      forgetStreams();
      await checkServices(id);
      return { ok: true, id };
    } catch (e) { return failed(reply, e); }
  });

  app.delete<{ Params: { id: string } }>("/api/ott/logins/:id", admin, async (req, reply) => {
    if (req.params.id === MAIN) return bad(reply, "Sign out of the main Jio login on the Account page.");
    if (!removeLogin(req.params.id)) return reply.code(404).send({ error: "No such login." });
    forgetStreams();
    return { ok: true };
  });

  // ── Services ──
  /** The service, or null after answering why not. */
  const serviceOr404 = async (id: string, reply: FastifyReply) => {
    const s = isServiceId(id) ? await findService(id) : null;
    if (!s) await reply.code(404).send({ error: "No such service on your plans." });
    return s;
  };

  app.put<{ Params: { id: string }; Body: { login?: unknown } | null }>("/api/ott/services/:id/login", admin, async (req, reply) => {
    const login = req.body?.login ?? null;
    if (login !== null && (typeof login !== "string" || (login !== MAIN && !getOttLogin(login)))) return bad(reply, "No such login.");
    try {
      const s = await serviceOr404(req.params.id, reply);
      if (!s) return reply;
      if (s.free) return bad(reply, "Free videos play with any login.");
      setOttChoice(s.ids[0], login);
      forgetLastGood(s.ids[0]);
      forgetStreams();
      return { ok: true };
    } catch (e) { return failed(reply, e); }
  });

  app.get<{ Params: { id: string }; Querystring: Record<string, unknown> }>("/api/ott/services/:id/items", admin, async (req, reply) => {
    const { page = "0", ...rest } = req.query;
    if (typeof page !== "string" || !/^\d{1,4}$/.test(page) || Number(page) > MAX_PAGE) return bad(reply, "No such page.");
    if (!Object.values(rest).every((v) => typeof v === "string")) return bad(reply, "Each filter can be set once.");
    try {
      const s = await serviceOr404(req.params.id, reply);
      return s ? await browse(s, Number(page), rest as Record<string, string>) : reply;
    } catch (e) { return failed(reply, e); }
  });

  app.get<{ Querystring: { q?: unknown } }>("/api/ott/search", admin, async (req, reply) => {
    const q = typeof req.query.q === "string" ? req.query.q.trim() : "";
    if (!q) return { items: [] };
    if (q.length > 100) return bad(reply, "That's too long to search for.");
    try { return { items: await search(q) }; } catch (e) { return failed(reply, e); }
  });

  app.post<{ Params: { id: string }; Body: { item?: unknown } | null }>("/api/ott/services/:id/play", admin, async (req, reply) => {
    try {
      const s = await serviceOr404(req.params.id, reply);
      if (!s) return reply;
      const item = req.body?.item;
      const ref = itemOf(s, item);
      if (!ref) return bad(reply, "No such video in this service.");
      const key = keyOf(item as string);
      await streamOf(key, true);
      return { ok: true, key, title: titleOf(item as string) ?? s.name };
    } catch (e) {
      if (!(e instanceof OttError)) return failed(reply, e);
      return { ok: false, reason: e.reason, message: e.message, ...(e.link ? { link: e.link } : {}) };
    }
  });
}

const bad = (reply: FastifyReply, error: string) => reply.code(400).send({ error });
function failed(reply: FastifyReply, e: unknown) {
  if (e instanceof BadRequest) return bad(reply, e.message);
  // A SyntaxError quotes the answer it couldn't read.
  const error = e instanceof SyntaxError ? "Jio's answer couldn't be read. Try again." : redactSecrets((e as Error).message);
  return reply.code(502).send({ error });
}
