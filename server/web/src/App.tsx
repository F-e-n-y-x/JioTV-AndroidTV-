import { useEffect, useState } from "react";
import { Routes, Route, Navigate, NavLink, Outlet, useLocation } from "react-router-dom";
import { api } from "./api";
import { LivePage } from "./Live";
import { GuidePage } from "./Guide";
import { OttPage, OttWatchPage } from "./Ott";
import { SearchPage } from "./Search";
import { SettingsPage } from "./Settings";
import { WatchPage } from "./Watch";
import { Field, Loading, type Icon } from "./ui";
import { IconGuide, IconPlayCircle, IconSearch, IconSettings, IconTv } from "./Icons";
import { time, useNow } from "./epg";

export default function App() {
  const [authed, setAuthed] = useState<boolean | null>(null);
  const [state, setState] = useState<{ needsSetup: boolean; authEnabled: boolean } | null>(null);
  useEffect(() => {
    api.setupState().then(setState).catch(() => setState({ needsSetup: false, authEnabled: false }));
    api.adminStatus().then(() => setAuthed(true)).catch(() => setAuthed(false));
  }, []);

  if (authed === null || state === null) return <Loading />;
  if (state.needsSetup && !authed) return <Setup onDone={() => { setState({ needsSetup: false, authEnabled: true }); setAuthed(true); }} />;
  if (state.authEnabled && !authed) return <Login onLogin={() => setAuthed(true)} />;
  return (
    <Routes>
      <Route element={<Shell />}>
        <Route index element={<Navigate to="/live" replace />} />
        <Route path="live" element={<LivePage />} />
        <Route path="guide" element={<GuidePage />} />
        <Route path="watch/:id" element={<WatchPage />} />
        <Route path="ott" element={<OttPage />} />
        <Route path="ott/:service" element={<OttPage />} />
        <Route path="ott/:service/watch/:item" element={<OttWatchPage />} />
        <Route path="search" element={<SearchPage />} />
        <Route path="settings/:section?" element={<SettingsPage onLogout={() => setAuthed(false)} />} />
        {/* Addresses of the older dashboard. */}
        <Route path="account" element={<Navigate to="/settings/account" replace />} />
        <Route path="*" element={<Navigate to="/live" replace />} />
      </Route>
    </Routes>
  );
}

const PAGES: { to: string; name: string; icon: Icon; also?: string }[] = [
  { to: "/live", name: "Live TV", icon: IconTv, also: "/watch" },
  { to: "/guide", name: "Guide", icon: IconGuide },
  { to: "/ott", name: "OTT", icon: IconPlayCircle },
  { to: "/search", name: "Search", icon: IconSearch },
  { to: "/settings", name: "Settings", icon: IconSettings },
];

/** Words at the top on a wide screen, labelled icons at the bottom on a phone, like the app. */
function Shell() {
  const { pathname } = useLocation();
  const now = useNow();
  useEffect(() => { window.scrollTo(0, 0); }, [pathname]);
  const here = (p: (typeof PAGES)[number]) => pathname.startsWith(p.to) || (!!p.also && pathname.startsWith(p.also));
  return (
    <div className="min-h-[100dvh] pb-[72px] md:pb-0">
      <header className="hidden md:flex relative z-20 h-[72px] items-center gap-8 gutter">
        <nav className="flex gap-7 lg:gap-9 text-lg" aria-label="Pages">
          {PAGES.map((p) => <NavLink key={p.to} to={p.to} aria-current={here(p) ? "page" : undefined} className={`word ${here(p) ? "on" : ""}`}>{p.name}</NavLink>)}
        </nav>
        <time className="ml-auto text-xl font-semibold">{time(now).replace(/\s?[ap]m$/i, "")}</time>
      </header>
      <main><Outlet /></main>
      <nav aria-label="Pages" className="md:hidden fixed inset-x-0 bottom-0 z-40 bg-bg border-t border-line grid grid-cols-5 pb-[env(safe-area-inset-bottom)]">
        {PAGES.map((p) => {
          const on = here(p);
          return (
            <NavLink key={p.to} to={p.to} aria-current={on ? "page" : undefined} className={`h-[64px] flex flex-col items-center justify-center gap-1 text-[13px] ${on ? "text-fg font-semibold" : "text-muted"}`}>
              <p.icon size={23} />{p.name}
            </NavLink>
          );
        })}
      </nav>
    </div>
  );
}

function Door({ title, text, children }: { title: string; text: string; children: React.ReactNode }) {
  return (
    <div className="min-h-[100dvh] grid place-items-center p-6">
      <div className="w-full max-w-sm">
        <img src="/favicon.svg" alt="" className="w-14 h-14 mb-6 -ml-1" />
        <h1>{title}</h1>
        <p className="text-muted mt-2 mb-7">{text}</p>
        {children}
      </div>
    </div>
  );
}

function Setup({ onDone }: { onDone: () => void }) {
  const [pw, setPw] = useState(""); const [again, setAgain] = useState("");
  const [err, setErr] = useState(""); const [busy, setBusy] = useState(false);
  const go = async (body: { password?: string; disableAuth?: boolean }) => { setErr(""); setBusy(true); try { await api.setup(body); onDone(); } catch (e: any) { setErr(e.message); setBusy(false); } };
  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    pw.length < 4 ? setErr("Use at least 4 characters.") : pw !== again ? setErr("The passwords are not the same.") : go({ password: pw });
  };
  return (
    <Door title="Welcome to JTV" text="Choose a password for this page. Each TV then connects with its own access code.">
      <form className="grid gap-4" onSubmit={submit}>
        <Field label="Password" type="password" autoComplete="new-password" value={pw} onChange={(e) => setPw(e.target.value)} />
        <Field label="Password again" type="password" autoComplete="new-password" value={again} onChange={(e) => setAgain(e.target.value)} />
        {err && <p className="text-error" role="alert">{err}</p>}
        <button className="btn btn-main" disabled={busy}>Continue</button>
        <button type="button" className="btn" disabled={busy} onClick={() => go({ disableAuth: true })}>Use without a password</button>
        <p className="text-sm text-subtle">Without a password, anyone on your network can open this page. Don't do that on a server you can reach from the internet.</p>
      </form>
    </Door>
  );
}

function Login({ onLogin }: { onLogin: () => void }) {
  const [pw, setPw] = useState(""); const [err, setErr] = useState(""); const [busy, setBusy] = useState(false);
  const submit = async (e: React.FormEvent) => { e.preventDefault(); setErr(""); setBusy(true); try { await api.login(pw); onLogin(); } catch (x: any) { setErr(x.message); setBusy(false); } };
  return (
    <Door title="JTV" text="Sign in to this server.">
      <form className="grid gap-4" onSubmit={submit}>
        <Field label="Password or master key" type="password" autoComplete="current-password" autoFocus value={pw} onChange={(e) => setPw(e.target.value)} />
        {err && <p className="text-error" role="alert">{err}</p>}
        <button className="btn btn-main" disabled={busy}>{busy ? "Signing in…" : "Sign in"}</button>
      </form>
    </Door>
  );
}
