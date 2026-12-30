import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import Fastify from "fastify";
import cookie from "@fastify/cookie";

// Set before the server code loads: it reads the environment once. "" also keeps a local .env out.
process.env.DATA_DIR = fs.mkdtempSync(path.join(os.tmpdir(), "jtv-first-run-"));
process.env.ADMIN_PASSWORD = "";
process.env.MASTER_KEY = "";

async function start() {
  const { registerRoutes } = await import("../src/api/routes");
  const app = Fastify();
  await app.register(cookie);
  await registerRoutes(app);
  return app;
}

test("first run: the dashboard is locked until setup, TVs are not", async (t) => {
  const app = await start();
  t.after(() => app.close());
  const status = async (url: string, cookies?: Record<string, string>) => (await app.inject({ url, cookies })).statusCode;

  assert.equal((await app.inject("/api/setup/state")).json().needsSetup, true);
  assert.equal(await status("/api/admin/status"), 401);
  assert.equal(await status("/api/admin/codes"), 401);
  const otp = await app.inject({ method: "POST", url: "/api/login/otp/send", payload: { mobile: "" } });
  assert.equal(otp.statusCode, 401);
  assert.notEqual(await status("/api/credentials"), 401); // a server that was never set up keeps serving its TVs

  // "Continue without a password" opens the dashboard for good.
  const setup = await app.inject({ method: "POST", url: "/api/setup", payload: { disableAuth: true } });
  assert.equal(setup.statusCode, 200);
  assert.deepEqual((await app.inject("/api/setup/state")).json(), { needsSetup: false, authEnabled: false, codesNeeded: false });
  assert.equal(await status("/api/admin/status"), 200);

  // A password locks it again, except for the browser that set it.
  const set = await app.inject({ method: "POST", url: "/api/admin/set-password", payload: { password: "test-only" } });
  const session = set.cookies.find((c) => c.name === "admin_session")!;
  assert.equal(await status("/api/admin/status"), 401);
  assert.equal(await status("/api/admin/status", { admin_session: session.value }), 200);
  assert.equal(await status("/api/credentials"), 401);
  assert.equal((await app.inject("/api/setup/state")).json().codesNeeded, true);
});
