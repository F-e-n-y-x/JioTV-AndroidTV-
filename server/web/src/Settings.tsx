import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from "react";
import { Navigate, NavLink, useNavigate, useParams } from "react-router-dom";
import { api, type AccessCode, type Channel, type OttLogin, type OttService, type OttState, type ProblemReport } from "./api";
import { loadChannels } from "./channels";
import { loadOtt } from "./Ott";
import { QUALITIES, readQuality, saveQuality } from "./prefs";
import { Confirm, Copy, Field, Line, Loading, Panel, Pic, Picker, Problem, type Icon } from "./ui";
import { IconAlert, IconBack, IconCheck, IconGuide, IconLanguage, IconLink, IconList, IconLock, IconLogOut, IconPalette, IconPhone, IconPlayCircle, IconPlus, IconQuality, IconRefresh, IconSun, IconTrash, IconTv, IconUser } from "./Icons";

type Section = { id: string; name: string; note: string; icon: Icon; page: () => JSX.Element };
const SECTIONS: Section[] = [
  { id: "account", name: "Jio account", note: "The number this server signs in with", icon: IconUser, page: Account },
  { id: "ott", name: "OTT logins", note: "More Jio numbers, and which service uses which", icon: IconPlayCircle, page: Ott },
  { id: "tvs", name: "TVs and access codes", note: "One code for each TV", icon: IconTv, page: Codes },
  { id: "playlist", name: "Playlist link", note: "For VLC, TiviMate, Kodi and others", icon: IconLink, page: PlaylistLink },
  { id: "guide", name: "Programme guide", note: "Jio's own, or an XMLTV file", icon: IconGuide, page: Guide },
  { id: "look", name: "Look and quality", note: "Saved in this browser", icon: IconPalette, page: Look },
  { id: "security", name: "Security", note: "Password and secure address", icon: IconLock, page: Security },
  { id: "reports", name: "Problem reports", note: "Crashes your TVs sent", icon: IconAlert, page: Reports },
];

export function SettingsPage({ onLogout }: { onLogout: () => void }) {
  const { section } = useParams();
  const nav = useNavigate();
  const [locked, setLocked] = useState(false);
  useEffect(() => { api.setupState().then((s) => setLocked(s.authEnabled)).catch(() => {}); }, [section]);
  const here = SECTIONS.find((s) => s.id === section);
  if (section && !here) return <Navigate to="/settings" replace />;
  const Page = (here ?? SECTIONS[0]).page;
  const logout = async () => { try { await api.logout(); } catch {} onLogout(); };
  return (
    <div className="gutter pt-4 md:pt-2 pb-12 lg:grid lg:grid-cols-[320px_minmax(0,680px)] lg:gap-14 items-start">
      <nav aria-label="Settings" className={`-mx-4 lg:sticky lg:top-4 ${here ? "hidden lg:block" : ""}`}>
        <h1 className="px-4 mb-3 lg:hidden">Settings</h1>
        {SECTIONS.map((s) => {
          const on = (here ?? SECTIONS[0]) === s;
          return (
            <NavLink key={s.id} to={`/settings/${s.id}`} aria-current={on ? "page" : undefined} className={`line-row ${on ? "lg:bg-s1" : ""}`}>
              <s.icon size={22} className="shrink-0 text-muted" />
              <span className="min-w-0"><span className={`block ${on ? "lg:font-semibold" : ""}`}>{s.name}</span><span className="block text-sm text-subtle">{s.note}</span></span>
            </NavLink>
          );
        })}
        {locked && <Line icon={IconLogOut} title="Log out" note="Of this page, on this device" onClick={logout} />}
      </nav>
      {/* A phone shows the list first; a wide screen opens the first page beside it. */}
      <section className={here ? "" : "hidden lg:block"}>
        <button className="word gap-2 mb-1 lg:hidden" onClick={() => nav("/settings")}><IconBack size={20} /> Settings</button>
        <h1 className="mb-5">{(here ?? SECTIONS[0]).name}</h1>
        <Page />
      </section>
    </div>
  );
}

/** What an action answered, said once under it. */
function useSay(): [ReactNode, (work: () => Promise<unknown>, done?: string) => Promise<boolean>, boolean] {
  const [msg, setMsg] = useState<{ text: string; bad: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  const run = async (work: () => Promise<unknown>, done = "") => {
    setMsg(null); setBusy(true);
    try { await work(); setMsg(done ? { text: done, bad: false } : null); return true; } catch (e: any) { setMsg({ text: e.message, bad: true }); return false; } finally { setBusy(false); }
  };
  return [msg && <p className={`mt-4 ${msg.bad ? "text-error" : "text-success"}`} role={msg.bad ? "alert" : "status"}>{msg.text}</p>, run, busy];
}

const Lines = ({ children }: { children: ReactNode }) => <div className="-mx-4">{children}</div>;
const Text = ({ children }: { children: ReactNode }) => <p className="text-muted mb-5 max-w-xl">{children}</p>;
const Head = ({ children }: { children: ReactNode }) => <h2 className="mt-9 mb-2">{children}</h2>;

/** A Jio number and the code Jio sends to it. */
function JioLogin({ send, verify, onDone, action }: { send: (m: string) => Promise<unknown>; verify: (m: string, otp: string) => Promise<unknown>; onDone: () => void; action: string }) {
  const [mobile, setMobile] = useState(""); const [otp, setOtp] = useState(""); const [sent, setSent] = useState(false);
  const [say, run, busy] = useSay();
  const number = mobile.replace(/\D/g, "").replace(/^(91|0)(?=\d{10}$)/, "");
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!sent) { if (await run(async () => { if (number.length !== 10) throw new Error("Enter the 10-digit Jio number."); await send(number); }, "Jio sent a code by SMS.")) setSent(true); }
    else if (await run(() => verify(number, otp.trim()))) onDone();
  };
  return (
    <form className="grid gap-4 max-w-sm" onSubmit={submit}>
      <Field label="Jio mobile number" type="tel" inputMode="numeric" autoComplete="tel-national" value={mobile} disabled={sent} onChange={(e) => setMobile(e.target.value)} />
      {sent && <Field key="otp" label="Code from the SMS" inputMode="numeric" autoComplete="one-time-code" autoFocus value={otp} onChange={(e) => setOtp(e.target.value)} />}
      <div className="flex gap-3">
        <button className="btn btn-main flex-1" disabled={busy || (sent ? !otp.trim() : !mobile.trim())}>{sent ? action : "Send code"}</button>
        {sent && <button type="button" className="btn" onClick={() => { setSent(false); setOtp(""); }}>Change number</button>}
      </div>
      <div className="-mt-4">{say}</div>
    </form>
  );
}

function Account() {
  const [st, setSt] = useState<Awaited<ReturnType<typeof api.adminStatus>> | null>(null);
  const [err, setErr] = useState(""); const [out, setOut] = useState(false); const [ids, setIds] = useState(false); const [again, setAgain] = useState(false);
  const [say, run, busy] = useSay();
  const load = () => { setErr(""); return api.adminStatus().then(setSt).catch((e) => setErr(e.message)); };
  useEffect(() => { load(); }, []);
  if (err) return <Problem text={err} action="Try again" onAction={load} />;
  if (!st) return <Loading />;
  if (!st.loggedIn) return <><Text>Sign in with the Jio number that has the JioTV plan. Every TV connected to this server then uses it.</Text><JioLogin send={api.sendOtp} verify={api.verifyOtp} action="Sign in" onDone={() => { loadOtt(true); load(); }} /></>;
  return (
    <>
      <Lines>
        <Line icon={IconPhone} title="Signed in" value={st.mobile || "Jio number"} />
        <Line icon={IconRefresh} title="Renew the sign-in now" note={st.hasRefreshToken ? `Renewed by itself. Last: ${st.updatedAt ? new Date(st.updatedAt).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }) : "not yet"}` : "It can't renew itself. Sign in again."}
          disabled={busy} onClick={() => run(async () => { await api.refresh(); await load(); }, "Renewed.")} />
        <Line icon={IconPhone} title="Sign in again" note="When Jio has signed this number out, or to use another one" more onClick={() => setAgain(true)} />
        <Line icon={IconList} title="Account details" note="Ids to give when asking for help" more onClick={() => setIds(true)} />
        <Line icon={IconLogOut} tone="error" title="Sign out" onClick={() => setOut(true)} />
      </Lines>
      {say}
      {ids && <Panel title="Account details" onClose={() => setIds(false)}><Text>Only share these with someone you trust.</Text>{([["Subscriber", st.crmid], ["User", st.userId], ["Unique id", st.uniqueId], ["Device", st.deviceId]] as const).map(([k, v]) => <p key={k} className="mb-4"><span className="block text-sm text-muted">{k}</span><span className="break-all">{v || "None"}</span></p>)}</Panel>}
      {again && <Panel title="Sign in to Jio" onClose={() => setAgain(false)}><Text>Your TVs keep playing until the new sign-in is done.</Text><JioLogin send={api.sendOtp} verify={api.verifyOtp} action="Sign in" onDone={() => { setAgain(false); loadOtt(true); load(); }} /></Panel>}
      {out && <Confirm title="Sign out of Jio?" text="Every TV connected to this server stops playing Jio channels until you sign in again." action="Sign out" onYes={async () => { await api.logoutJio(); loadOtt(true); await load(); }} onClose={() => setOut(false)} />}
    </>
  );
}

function Ott() {
  const [ott, setOtt] = useState<OttState | null>(null); const [err, setErr] = useState("");
  const [adding, setAdding] = useState(false); const [drop, setDrop] = useState<OttLogin | null>(null); const [choose, setChoose] = useState<OttService | null>(null);
  const [say, run] = useSay();
  const load = useCallback((fresh = true) => { setErr(""); return loadOtt(fresh).then(setOtt).catch((e) => setErr(e.message)); }, []);
  useEffect(() => { load(false); }, [load]);
  if (err) return <Problem text={err} action="Try again" onAction={() => load()} />;
  if (!ott) return <Loading />;
  const label = (l: OttLogin) => l.mobile || "Jio number";
  const plan = ott.services.filter((s) => !s.free), free = ott.services.length - plan.length;
  const canChoose = (s: OttService) => s.logins.length > 1 || !!s.choice;
  const nameOf = (s: OttService) => { const l = ott.logins.find((x) => x.id === s.choice); return l ? label(l) : "Automatic"; };
  return (
    <>
      <Text>OTT services come with Jio plans. Add another Jio number when it has services this one doesn't; each service can use its own number.</Text>
      <Lines>
        {ott.logins.map((l) => <Line key={l.id} icon={IconPhone} title={label(l)} tone={l.expired ? "error" : undefined}
          note={l.expired ? (l.main ? "Signed out. Sign in again under Jio account." : "Signed out. Add the number again.") : [l.main ? "The server's own number" : null, `${l.services} ${l.services === 1 ? "service" : "services"}`].filter(Boolean).join(", ")}
          end={!l.main && <button className="icon-btn" aria-label={`Remove ${label(l)}`} title="Remove" onClick={() => setDrop(l)}><IconTrash size={20} /></button>} />)}
        <Line icon={IconPlus} title="Add a Jio number" more onClick={() => setAdding(true)} />
      </Lines>
      {ott.error && <p className="mt-4 text-warning" role="alert">{ott.error}</p>}
      {ott.services.length > 0 && <><Head>Number for each service</Head><Lines>
        {plan.map((s) => <Line key={s.id} title={s.name} value={nameOf(s)} icon={({ className }) => <Pic src={s.image} className="w-7 h-7 object-contain rounded shrink-0" fallback={<IconPlayCircle size={22} className={className} />} />}
          more={canChoose(s)} note={s.logins.length === 1 && ott.logins.length > 1 ? "Only one number has it" : undefined} onClick={canChoose(s) ? () => setChoose(s) : undefined} />)}
        {free > 0 && <Line title="Free" icon={IconPlayCircle} note={`${free} services, with any number`} />}
      </Lines></>}
      {say}
      {adding && <Panel title="Add a Jio number" onClose={() => setAdding(false)}><Text>Jio sends a code to this number. It is only used for OTT.</Text><JioLogin send={api.ottSend} verify={api.ottVerify} action="Add" onDone={() => { setAdding(false); load(); }} /></Panel>}
      {drop && <Confirm title={`Remove ${label(drop)}?`} text="Services only this number has go away." action="Remove" onYes={async () => { await api.ottRemove(drop.id); await load(); }} onClose={() => setDrop(null)} />}
      {choose && <Picker title={choose.name} chosen={new Set([choose.choice ?? ""])} onClose={() => setChoose(null)}
        items={[{ id: "", name: "Automatic", note: "The first number that has it" }, ...ott.logins.filter((l) => choose.logins.includes(l.id)).map((l) => ({ id: l.id, name: label(l) }))]}
        onPick={(id) => run(async () => { await api.ottChoose(choose.id, id || null); await load(); })} />}
    </>
  );
}

function Codes() {
  const [codes, setCodes] = useState<AccessCode[] | null>(null); const [err, setErr] = useState("");
  const [adding, setAdding] = useState(false); const [drop, setDrop] = useState<AccessCode | null>(null);
  const [name, setName] = useState(""); const [own, setOwn] = useState("");
  const [say, run, busy] = useSay();
  const load = () => { setErr(""); return api.codes().then((r) => setCodes(r.codes)).catch((e) => setErr(e.message)); };
  useEffect(() => { load(); }, []);
  if (err) return <Problem text={err} action="Try again" onAction={load} />;
  if (!codes) return <Loading />;
  const add = async (e: FormEvent) => { e.preventDefault(); if (await run(async () => { await api.addCode({ name: name.trim() || "TV", code: own.trim() || undefined }); await load(); })) { setAdding(false); setName(""); setOwn(""); } };
  return (
    <>
      <Text>In the app choose Connect to a server, enter this address and a code. With a code for each TV you can later remove just one.</Text>
      <div className="flex items-center gap-3 mb-4"><span className="field flex items-center min-w-0 truncate">{location.origin}</span><Copy text={location.origin} /></div>
      <Lines>
        {codes.map((c) => <Line key={c.code} icon={IconTv} title={c.name} note={<span className="text-fg text-base font-semibold tracking-[.12em]">{c.code}</span>}
          end={<><Copy text={c.code} /><button className="icon-btn" aria-label={`Remove ${c.name}`} title="Remove" onClick={() => setDrop(c)}><IconTrash size={20} /></button></>} />)}
        <Line icon={IconPlus} title="Add a TV" more onClick={() => setAdding(true)} />
      </Lines>
      {adding && <Panel title="Add a TV" onClose={() => setAdding(false)}>
        <form className="grid gap-4" onSubmit={add}>
          <Field label="Name" placeholder="Living room" value={name} onChange={(e) => setName(e.target.value)} />
          <Field label="Code (optional)" note="Leave it empty for a random one." autoCapitalize="characters" value={own} onChange={(e) => setOwn(e.target.value)} />
          <button className="btn btn-main" disabled={busy}>Add</button>{say}
        </form>
      </Panel>}
      {drop && <Confirm title={`Remove ${drop.name}?`} text="A TV or player that uses this code stops working until it gets a new one." action="Remove" onYes={async () => { await api.deleteCode(drop.code); await load(); }} onClose={() => setDrop(null)} />}
    </>
  );
}

const SIZES = [{ id: "auto", name: "Automatic" }, { id: "1080", name: "Up to 1080p" }, { id: "720", name: "Up to 720p" }, { id: "480", name: "Up to 480p" }, { id: "360", name: "Up to 360p" }];

function PlaylistLink() {
  const nav = useNavigate();
  const [all, setAll] = useState<Channel[]>([]); const [codes, setCodes] = useState<AccessCode[] | null>(null); const [locked, setLocked] = useState(false);
  const [code, setCode] = useState(""); const [langs, setLangs] = useState(new Set<string>()); const [cats, setCats] = useState(new Set<string>());
  const [size, setSize] = useState("auto"); const [fav, setFav] = useState(false); const [epg, setEpg] = useState(true); const [catchup, setCatchup] = useState(true); const [hd, setHd] = useState(true);
  const [open, setOpen] = useState<"code" | "langs" | "cats" | "size" | null>(null);
  useEffect(() => {
    loadChannels().then((r) => setAll(r.all)).catch(() => {});
    api.codes().then((r) => { setCodes(r.codes); setCode(r.codes[0]?.code ?? ""); }).catch(() => setCodes([]));
    api.setupState().then((s) => setLocked(s.codesNeeded)).catch(() => {});
  }, []);
  const names = (of: (c: Channel) => string) => Array.from(new Set(all.map(of))).sort().map((n) => ({ id: n, name: n }));
  const count = all.filter((c) => (!langs.size || langs.has(c.language)) && (!cats.size || cats.has(c.group))).length;
  const url = useMemo(() => {
    const p = new URLSearchParams();
    if (code) p.set("code", code);
    if (langs.size) p.set("lang", [...langs].join(","));
    if (cats.size) p.set("group", [...cats].join(","));
    if (size !== "auto") p.set("quality", size);
    for (const [k, on] of [["fav", fav], ["epg", epg], ["catchup", catchup], ["hd", hd]] as const) if (on) p.set(k, "1");
    return `${location.origin}/playlist.m3u?${p}`;
  }, [code, langs, cats, size, fav, epg, catchup, hd]);
  const flip = (set: (f: (s: Set<string>) => Set<string>) => void) => (v: string) => set((s) => { const n = new Set(s); n.has(v) ? n.delete(v) : n.add(v); return n; });
  const some = (s: Set<string>) => (s.size ? [...s].slice(0, 2).join(", ") + (s.size > 2 ? ` +${s.size - 2}` : "") : "All");
  if (!codes) return <Loading />;
  if (locked && !codes.length) return <Problem text="The link needs an access code, so only your own players can use it." action="Add a code" onAction={() => nav("/settings/tvs")} />;
  return (
    <>
      <Text>Add this link in your player as a playlist. It holds an access code, so keep it to yourself.</Text>
      <input className="field" readOnly aria-label="Playlist link" value={url} onFocus={(e) => e.target.select()} />
      <div className="flex flex-wrap items-center gap-3 mt-3 mb-5"><Copy text={url} label="Copy link" /><a className="btn" href={url} download="jtv-playlist.m3u">Download</a>{!!all.length && <span className="text-muted">{fav ? "Your favourites" : `${count} channels`}</span>}</div>
      <Lines>
        {codes.length > 0 && <Line icon={IconTv} title="Access code" value={codes.find((c) => c.code === code)?.name} more onClick={() => setOpen("code")} />}
        <Line icon={IconLanguage} title="Languages" value={some(langs)} more onClick={() => setOpen("langs")} />
        <Line icon={IconList} title="Categories" value={some(cats)} more onClick={() => setOpen("cats")} />
        <Line icon={IconQuality} title="Quality" value={SIZES.find((s) => s.id === size)?.name} more onClick={() => setOpen("size")} />
        <Line title="Favourites only" on={fav} onClick={() => setFav(!fav)} />
        <Line title="Programme guide" on={epg} onClick={() => setEpg(!epg)} />
        <Line title="Replay past shows" note="For TiviMate and players like it" on={catchup} onClick={() => setCatchup(!catchup)} />
        <Line title="Full HD" note="Protected streams, for Kodi, TiviMate and OTT Navigator. Turn it off for VLC." on={hd} onClick={() => setHd(!hd)} />
      </Lines>
      {open === "code" && <Picker title="Access code" items={codes.map((c) => ({ id: c.code, name: c.name, note: c.code }))} chosen={new Set([code])} onPick={setCode} onClose={() => setOpen(null)} />}
      {open === "size" && <Picker title="Quality" items={SIZES} chosen={new Set([size])} onPick={setSize} onClose={() => setOpen(null)} />}
      {open === "langs" && <Picker several title="Languages" items={names((c) => c.language)} chosen={langs} onPick={flip(setLangs)} onClose={() => setOpen(null)} />}
      {open === "cats" && <Picker several title="Categories" items={names((c) => c.group)} chosen={cats} onPick={flip(setCats)} onClose={() => setOpen(null)} />}
    </>
  );
}

function Guide() {
  const [cfg, setCfg] = useState<Awaited<ReturnType<typeof api.epgConfig>> | null>(null); const [url, setUrl] = useState(""); const [err, setErr] = useState("");
  const [say, run, busy] = useSay();
  const load = () => { setErr(""); return api.epgConfig().then((c) => { setCfg(c); setUrl(c.url); }).catch((e) => setErr(e.message)); };
  useEffect(() => { load(); }, []);
  if (err) return <Problem text={err} action="Try again" onAction={load} />;
  if (!cfg) return <Loading />;
  const mode = (m: "native" | "xmltv") => run(async () => { await api.setEpgConfig(m, url); await load(); });
  const pick = (m: "native" | "xmltv", title: string, note: string) => <Line icon={m === "native" ? IconGuide : IconLink} title={title} note={note} disabled={busy} end={cfg.mode === m && <IconCheck size={20} />} onClick={() => cfg.mode !== m && mode(m)} />;
  return (
    <>
      <Lines>{pick("native", "Jio's own guide", "With replays and pictures")}{pick("xmltv", "XMLTV file", "A guide link of your own")}</Lines>
      {cfg.mode === "xmltv" && (
        <form className="grid gap-4 mt-5" onSubmit={(e) => { e.preventDefault(); run(async () => { await api.setEpgConfig("xmltv", url); await api.refreshEpg(); await load(); }, "The guide is loaded."); }}>
          <Field label="Guide link" type="url" placeholder="https://example.com/epg.xml.gz" value={url} onChange={(e) => setUrl(e.target.value)} note={cfg.status.startsWith("error") ? `This guide couldn't be loaded (${cfg.status.replace(/^error: */, "")}).` : cfg.lastSync ? `${cfg.channels} channels, loaded ${new Date(cfg.lastSync).toLocaleString([], { dateStyle: "medium", timeStyle: "short" })}` : undefined} />
          <button className="btn btn-main justify-self-start" disabled={busy}>{busy ? "Loading…" : "Save and load"}</button>
        </form>
      )}
      {say}
    </>
  );
}

const ACCENTS = [["white", "White", "var(--tx)"], ["amber", "Amber", "#f0a12e"], ["purple", "Purple", "#b48cff"], ["blue", "Blue", "#6ca8ff"], ["green", "Green", "#5fcb86"], ["rose", "Rose", "#ff7a90"], ["teal", "Teal", "#3cc8c0"]] as const;
function Look() {
  const root = document.documentElement;
  const keep = (k: string, v: string) => { try { localStorage.setItem(k, v); } catch {} };
  const [light, setLight] = useState(root.dataset.theme === "light"); const [accent, setAccent] = useState(root.dataset.accent ?? "white");
  const [quality, setQuality] = useState(readQuality); const [open, setOpen] = useState(false);
  return (
    <>
      <Lines>
        <Line icon={IconSun} title="Light page" on={light} onClick={() => { const t = light ? "dark" : "light"; root.dataset.theme = t; keep("theme", t); setLight(!light); }} />
        <Line icon={IconQuality} title="Picture quality" note="What a channel starts with here" value={QUALITIES.find((q) => q.id === quality)?.name} more onClick={() => setOpen(true)} />
      </Lines>
      <Head>Colour of progress bars</Head>
      <div className="flex flex-wrap gap-3 mt-3" role="radiogroup" aria-label="Colour">
        {ACCENTS.map(([id, name, hex]) => <button key={id} role="radio" aria-checked={accent === id} aria-label={name} title={name} onClick={() => { root.dataset.accent = id; keep("accent", id); setAccent(id); }} className="w-11 h-11 !rounded-full border border-line" style={{ background: hex, boxShadow: accent === id ? "0 0 0 3px var(--bg), 0 0 0 6px var(--tx)" : undefined }} />)}
      </div>
      {open && <Picker title="Picture quality" items={QUALITIES} chosen={new Set([quality])} onPick={(q) => { saveQuality(q); setQuality(q); }} onClose={() => setOpen(false)} />}
    </>
  );
}

function Security() {
  const [locked, setLocked] = useState<boolean | null>(null); const [https, setHttps] = useState<{ httpsPort: number; hasCert: boolean } | null>(null);
  const [setting, setSetting] = useState(false); const [off, setOff] = useState(false); const [renew, setRenew] = useState(false); const [pw, setPw] = useState("");
  const [say, run, busy] = useSay(); const [done, setDone] = useState("");
  useEffect(() => { api.setupState().then((s) => setLocked(s.authEnabled)).catch(() => setLocked(false)); api.https().then(setHttps).catch(() => {}); }, []);
  if (locked === null) return <Loading />;
  const url = https?.hasCert ? `https://${location.hostname}:${https.httpsPort}` : "";
  const save = async (e: FormEvent) => { e.preventDefault(); if (await run(async () => { if (pw.length < 4) throw new Error("Use at least 4 characters."); await api.setPassword(pw); })) { setPw(""); setLocked(true); setSetting(false); setDone("The password is set."); } };
  return (
    <>
      <Lines>
        <Line icon={IconLock} title={locked ? "Change the password" : "Set a password"} note={locked ? "This page asks for a password" : "Anyone on your network can open this page"} more onClick={() => setSetting(true)} />
        {locked && <Line icon={IconLogOut} tone="error" title="Remove the password" onClick={() => setOff(true)} />}
      </Lines>
      {done && <p className="mt-4 text-success" role="status">{done}</p>}
      {url && <><Head>Secure address</Head>
        <Text>Browsers play protected channels only on this address. The first time they warn about the certificate, because this server made it itself: choose Advanced, then Continue.</Text>
        <div className="flex items-center gap-3"><a className="field flex items-center min-w-0 underline" href={url}><span className="truncate">{url}</span></a><Copy text={url} /></div>
        <div className="mt-3"><Lines><Line icon={IconRefresh} title="Make a new certificate" note="When this server's address changed" more onClick={() => setRenew(true)} /></Lines></div></>}
      {setting && <Panel title={locked ? "Change the password" : "Set a password"} onClose={() => setSetting(false)}><form className="grid gap-4" onSubmit={save}><Field label="New password" type="password" autoComplete="new-password" value={pw} onChange={(e) => setPw(e.target.value)} /><button className="btn btn-main" disabled={busy}>Save</button>{say}</form></Panel>}
      {off && <Confirm title="Remove the password?" text="Anyone who can reach this address can then use your Jio account. Keep it on a server you open from the internet." action="Remove" onYes={async () => { await api.disableAuth(); setLocked(false); setDone("The password is removed."); }} onClose={() => setOff(false)} />}
      {renew && <Confirm title="Make a new certificate?" text="Browsers warn once more the next time you open the secure address." action="Make a new one" onYes={async () => { setDone((await api.regenerateHttps()).note); }} onClose={() => setRenew(false)} />}
    </>
  );
}

const KINDS: Record<string, string> = { crash: "Crash", native: "Crash", anr: "Froze" };
function Reports() {
  const [list, setList] = useState<ProblemReport[] | null>(null); const [err, setErr] = useState(""); const [open, setOpen] = useState<ProblemReport | null>(null);
  const load = () => { setErr(""); return api.reports().then((r) => setList(r.reports)).catch((e) => setErr(e.message)); };
  useEffect(() => { load(); }, []);
  if (err) return <Problem text={err} action="Try again" onAction={load} />;
  if (!list) return <Loading />;
  if (!list.length) return <p className="text-muted">No problems reported.</p>;
  return (
    <>
      <Text>The last 50. Sign-in details are taken out before they are saved.</Text>
      <Lines>{list.map((r) => <Line key={r.id} icon={IconAlert} title={`${KINDS[r.kind.toLowerCase()] ?? r.kind}, ${r.device}`} note={`${new Date(r.at).toLocaleString([], { dateStyle: "medium", timeStyle: "short" })}, JTV ${r.appVersion}, Android ${r.android}`} more onClick={() => setOpen(r)} />)}</Lines>
      {open && <Panel title={open.device} onClose={() => setOpen(null)}>
        <div className="flex gap-3 mb-4"><Copy text={open.text} label="Copy report" /><button className="btn !text-error" onClick={async () => { try { await api.deleteReport(open.id); setOpen(null); } catch (e: any) { setErr(e.message); setOpen(null); return; } load(); }}>Delete</button></div>
        <pre className="text-xs whitespace-pre-wrap break-all">{open.text}</pre>
      </Panel>}
    </>
  );
}
