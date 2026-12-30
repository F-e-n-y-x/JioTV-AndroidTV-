import { randomBytes } from "node:crypto";
import { sendOtp, verifyOtp } from "../jio/auth";
import { needsRefresh, recoverSession, refreshTokens } from "../jio/tokens";
import type { AuthData } from "../jio/types";
import {
  clearOttChoicesOf, deleteOttLogin, getOttChoices, getOttLogin, getStoredCredentials, listOttLogins, markOttLoginExpired, replaceOttTokens, saveOttLogin,
  type StoredOttLogin,
} from "../store/db";

/**
 * More Jio numbers, signed in for OTT only (same rules as the app's OttLogins.kt). Live TV and the TVs stay on the
 * server's own login, "main".
 */
export const MAIN = "main";

/** Jio calls, replaceable in tests. */
export const jioLogin = { sendOtp, verifyOtp, refreshTokens, recoverSession };

const digits = (mobile: string): string => mobile.replace(/\D/g, "").slice(-10);
/** The login of a number, or a new id. Not made from the number: ids are in the dashboard's answers and in the request log. */
const loginId = (mobile: string): string => listOttLogins().find((l) => digits(l.mobile) === digits(mobile))?.id ?? "m" + randomBytes(6).toString("hex");
export const maskMobile = (mobile: string): string => "••••••" + mobile.replace(/\D/g, "").slice(-4);

/** The 10 digits of an Indian mobile number, or "" when it isn't one. */
export function cleanMobile(raw: unknown): string {
  const d = typeof raw === "string" ? raw.replace(/[\s()+-]/g, "") : "";
  return /^(91|0)?[5-9]\d{9}$/.test(d) ? d.slice(-10) : "";
}
export function isMainNumber(mobile: string): boolean {
  const main = getStoredCredentials()?.mobile;
  return !!main && digits(main) === digits(mobile);
}

export const keepLogin = (mobile: string, auth: AuthData, nowMs: number): string => {
  const id = loginId(mobile);
  saveOttLogin(id, mobile, auth, nowMs);
  lastGood.clear();
  return id;
};
export function removeLogin(id: string): boolean {
  clearOttChoicesOf(id);
  lastGood.clear();
  return deleteOttLogin(id);
}

// ── Tokens ──

const renewing = new Map<string, Promise<AuthData | null>>();

/** One renewal at a time per login: Jio's old tokens are dead once it has sent new ones. null = it couldn't be renewed. */
export function renewLogin(id: string, failedToken?: string): Promise<AuthData | null> {
  const running = renewing.get(id);
  if (running) return running;
  const p = renewOnce(id, failedToken).finally(() => renewing.delete(id));
  renewing.set(id, p);
  return p;
}

/** Jio said no, as opposed to not answering: only a new code helps. */
const refused = (e: unknown) => {
  const m = (e as Error).message;
  return !/timed out|aborted|HTTP 5\d\d|HTTP 429/i.test(m) && /^(Refresh failed|Session recovery|No (sso|refresh)Token)/i.test(m);
};

async function renewOnce(id: string, failedToken?: string): Promise<AuthData | null> {
  const login = getOttLogin(id);
  if (!login || login.expired) return null;
  if (failedToken !== undefined && login.authToken !== failedToken) return login; // someone else already did
  let fresh: AuthData;
  try {
    fresh = await jioLogin.refreshTokens(login);
  } catch (e) {
    console.warn("[ott] token refresh of an OTT login failed:", (e as Error).message);
    if (!refused(e)) return null;
    try {
      fresh = await jioLogin.recoverSession(login, login.mobile);
    } catch (e2) {
      console.warn("[ott] recovery of an OTT login failed:", (e2 as Error).message);
      if (refused(e2)) markOttLoginExpired(id, login.authToken);
      return null;
    }
  }
  // Only over the tokens we started from: a new sign-in meanwhile, or a removed login, stays as it is.
  return replaceOttTokens(id, login.authToken, fresh, Date.now()) ? fresh : getOttLogin(id);
}

export async function loginAuth(id: string): Promise<AuthData | null> {
  const login = getOttLogin(id);
  if (!login || login.expired) return null;
  return needsRefresh(login.authToken, login.updatedAt, Date.now()) ? (await renewLogin(id, login.authToken)) ?? stillThere(id) : login;
}
const stillThere = (id: string): AuthData | null => { const l = getOttLogin(id); return l && !l.expired ? l : null; };

/** For the refresh scheduler: every extra login whose token is close to its end, one after the other. */
export async function renewDueLogins(): Promise<void> {
  for (const l of listOttLogins()) if (!l.expired && needsRefresh(l.authToken, l.updatedAt, Date.now())) await renewLogin(l.id, l.authToken);
}

// ── Which login plays a service ──

/** Service to the login that last played it, so a token renewed mid-video comes from the same one. */
const lastGood = new Map<string, string>();
export const setLastGood = (service: string, id: string): void => void lastGood.set(service.toLowerCase(), id);
export const forgetLastGood = (service: string): void => void lastGood.delete(service.toLowerCase());

const has = (l: StoredOttLogin, service: string) => l.services.some((s) => s.ids.some((i) => i.toLowerCase() === service.toLowerCase()));

/** The login chosen for a service, or null for automatic. A choice of a login that is gone, signed out or no longer has it doesn't count. */
export function choiceOf(service: string, logins: StoredOttLogin[], choices: Record<string, string>): string | null {
  const c = choices[service.toLowerCase()];
  return c && (c === MAIN || logins.some((l) => l.id === c && !l.expired && has(l, service))) ? c : null;
}
export const loginsWith = (service: string, onMain: boolean, logins: StoredOttLogin[]): string[] =>
  [...(onMain ? [MAIN] : []), ...logins.filter((l) => !l.expired && has(l, service)).map((l) => l.id)];

/** The chosen login only; automatic: the one that last played it, then every login whose plan lists the service. */
export function order(service: string, onMain: boolean, logins: StoredOttLogin[], choices: Record<string, string>, last?: string): string[] {
  const chosen = choiceOf(service, logins, choices);
  if (chosen) return [chosen];
  const having = loginsWith(service, onMain, logins);
  const list = last && having.includes(last) ? [last, ...having.filter((x) => x !== last)] : having;
  return list.length ? list : [MAIN];
}
export const orderNow = (service: string, onMain: boolean): string[] => order(service, onMain, listOttLogins(), getOttChoices(), lastGood.get(service.toLowerCase()));
