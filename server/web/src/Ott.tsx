import { useCallback, useEffect, useMemo, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, type OttFilter, type OttItem, type OttPlay, type OttService, type OttState } from "./api";
import { PlayerBox } from "./Player";
import { dropWatched, readWatched, saveWatched, type Watched } from "./prefs";
import { Loading, Pic, Picker, Problem, Words } from "./ui";
import { IconBack, IconChevronRight, IconX } from "./Icons";

let state: { at: number; p: Promise<OttState> } | null = null;
/** The services and logins, shared by the OTT pages for five minutes. */
export function loadOtt(fresh = false): Promise<OttState> {
  if (!fresh && state && Date.now() - state.at < 300_000) return state.p;
  const p = api.ott(fresh); state = { at: Date.now(), p };
  p.then((s) => { if (s.error) state = null; }, () => { state = null; });
  return p;
}

type Shown = { service: OttService; item: OttItem };
const HOME = "", LOGINS = "/logins";
const facts = (i: OttItem) => [i.subtitle, i.year, i.duration, i.language, i.rating].filter(Boolean).join(", ");
const watchUrl = (service: string, id: string) => `/ott/${encodeURIComponent(service)}/watch/${encodeURIComponent(id)}`;
/** Kept so the watch page can show the title and picture without asking again. */
const known = new Map<string, OttItem>();
const know = (service: string, items: OttItem[]) => items.forEach((i) => known.set(`${service}|${i.id}`, i));

export function OttPage() {
  const { service = HOME } = useParams();
  const nav = useNavigate();
  const [ott, setOtt] = useState<OttState | null>(null);
  const [err, setErr] = useState("");
  const [top, setTop] = useState<Shown | null>(null);
  const load = useCallback((fresh = false) => { setErr(""); setOtt(null); loadOtt(fresh).then(setOtt).catch((e) => setErr(e.message)); }, []);
  useEffect(() => load(), [load]);
  useEffect(() => setTop(null), [service]);

  if (err) return <Problem text={`OTT didn't load. ${err}`} action="Try again" onAction={() => load(true)} />;
  if (!ott) return <Loading what="Loading OTT" />;
  if (!ott.signedIn && !ott.services.length) return <Problem text="Sign in with your Jio number to see the services in your plan." action="Sign in" onAction={() => nav("/settings/account")} />;
  const here = ott.services.find((s) => s.id === service);
  const point = (s: Shown) => setTop((t) => t ?? s);
  return (
    <>
      {top && <OttStage {...top} />}
      <div className="sticky top-0 z-10 bg-bg gutter py-2">
        <Words value={here ? here.id : HOME} onPick={(id) => nav(id === LOGINS ? "/settings/ott" : id ? `/ott/${encodeURIComponent(id)}` : "/ott")}
          items={[{ id: HOME, name: "Home" }, ...ott.services.map((s) => ({ id: s.id, name: s.name })), { id: LOGINS, name: "OTT logins", pill: true }]} />
      </div>
      {ott.error && <p className="gutter pt-2 text-warning" role="alert">{ott.error} <button className="underline" onClick={() => load(true)}>Try again</button></p>}
      <div className="gutter pt-3 pb-12">
        {here ? <Service key={here.id} service={here} onFirst={point} />
          : <>
              <Continue services={ott.services} />
              {ott.services.map((s) => <Shelf key={s.id} service={s} onFirst={point} />)}
              {!ott.services.length && <Problem text="Your Jio plan has no OTT service that plays here. Another Jio number may have some." action="Add a Jio number" onAction={() => nav("/settings/ott")} />}
            </>}
      </div>
    </>
  );
}

function OttStage({ service, item }: Shown) {
  return (
    <section className="hidden lg:block relative h-[400px] -mt-[72px] pt-[84px] gutter overflow-hidden">
      <div className="absolute right-0 top-0 h-[400px] w-[711px] max-w-[62vw] stage-pic"><Pic eager src={item.wide ?? item.image} className="w-full h-full object-cover object-top" /></div>
      <div className="relative w-[min(38vw,560px)]">
        <p className="text-muted">{service.name}</p>
        <h1 className="mt-1 text-[34px] line-clamp-2">{item.title}</h1>
        <p className="mt-2 truncate">{facts(item)}</p>
        {item.description && <p className="mt-2 text-muted line-clamp-2">{item.description}</p>}
        <Link to={watchUrl(service.id, item.id)} className="btn btn-main mt-5">Play</Link>
      </div>
    </section>
  );
}

function Continue({ services }: { services: OttService[] }) {
  const [list, setList] = useState(readWatched);
  const shown = list.filter((w) => services.some((s) => s.id === w.service));
  if (!shown.length) return null;
  const drop = (w: Watched) => { dropWatched(w.service, w.id); setList(readWatched()); };
  return (
    <section className="mb-9">
      <h2 className="mb-3">Continue watching</h2>
      <Row>{shown.map((w) => (
        <div key={w.service + w.id} className="relative w-[210px] sm:w-[240px] shrink-0">
          <ItemCard service={w.service} item={{ ...w, playable: true }} wide part={w.dur ? w.pos / w.dur : 0} />
          <button className="absolute top-1 right-1 w-9 h-9 grid place-items-center rounded-full bg-black/70 text-white" aria-label={`Remove ${w.title}`} onClick={() => drop(w)}><IconX size={17} /></button>
        </div>
      ))}</Row>
    </section>
  );
}

/** Room around the cards, so the ring of the one pointed at isn't cut off. */
const Row = ({ children }: { children: React.ReactNode }) => <div className="strip gap-4 sm:gap-6 p-2 -m-2">{children}</div>;
const isWide = (items: OttItem[]) => items.filter((i) => i.wide && (!i.image || i.type?.toLowerCase() === "video")).length * 2 > items.length;

function Shelf({ service, onFirst }: { service: OttService; onFirst: (s: Shown) => void }) {
  const [items, setItems] = useState<OttItem[] | null>(null);
  const [err, setErr] = useState("");
  const load = useCallback(() => {
    let live = true; setErr("");
    api.ottItems(service.id).then((r) => { if (!live) return; know(service.id, r.items); setItems(r.items); if (r.items[0]) onFirst({ service, item: r.items[0] }); }).catch((e) => live && setErr(e.message));
    return () => { live = false; };
  }, [service.id]);
  useEffect(load, [load]);
  if (items && !items.length) return null;
  const wide = isWide(items ?? []);
  return (
    <section className="mb-9">
      <Link to={`/ott/${encodeURIComponent(service.id)}`} className="inline-flex items-center gap-1 mb-3 min-h-[32px] hover:underline"><h2>{service.name}</h2><IconChevronRight size={20} /></Link>
      {err ? <p className="text-muted">This service didn't load. <button className="underline text-fg" onClick={load}>Try again</button></p>
        : <Row>{(items ?? Array.from({ length: 8 }, () => null)).map((i, n) => (
            <div key={i?.id ?? n} className={`shrink-0 ${wide ? "w-[210px] sm:w-[240px]" : "w-[132px] sm:w-[160px]"}`}>
              {i ? <ItemCard service={service.id} item={i} wide={wide} /> : <span className={`pic block ${wide ? "aspect-video" : "aspect-[2/3]"}`} />}
            </div>
          ))}</Row>}
    </section>
  );
}

export function ItemCard({ service, item: i, wide, part, note }: { service: string; item: OttItem; wide?: boolean; part?: number; note?: string }) {
  return (
    <Link to={watchUrl(service, i.id)} onClick={() => know(service, [i])} className="tile block">
      <span className={`pic !grid place-items-center ${wide ? "aspect-video" : "aspect-[2/3]"}`}>
        <Pic src={(wide ? i.wide ?? i.image : i.image ?? i.wide)} className="absolute inset-0 w-full h-full object-cover" fallback={<span className="text-white font-medium text-center px-3 line-clamp-3">{i.title}</span>} />
        {!!part && <span className="absolute inset-x-2 bottom-2 h-[3px] rounded-full bg-white/35"><i className="block h-full rounded-full bg-white" style={{ width: `${part * 100}%` }} /></span>}
      </span>
      <span className="block mt-2 truncate font-medium">{i.title}</span>
      <span className="block text-sm text-subtle truncate">{note ?? ([i.subtitle, i.year, i.duration].filter(Boolean).join(", ") || i.language)}</span>
    </Link>
  );
}

/** One service: its filters and everything in it. */
function Service({ service, onFirst }: { service: OttService; onFirst: (s: Shown) => void }) {
  const [items, setItems] = useState<OttItem[] | null>(null);
  const [filters, setFilters] = useState<OttFilter[]>([]);
  const [picked, setPicked] = useState<Record<string, string>>({});
  const [open, setOpen] = useState<OttFilter | null>(null);
  const [page, setPage] = useState(0); const [more, setMore] = useState(false);
  const [busy, setBusy] = useState(false); const [err, setErr] = useState("");
  const [tries, setTries] = useState(0);

  useEffect(() => {
    let live = true; setBusy(true); setErr("");
    api.ottItems(service.id, page, picked).then((r) => {
      if (!live) return;
      know(service.id, r.items);
      setItems((old) => { const have = page ? old ?? [] : []; const ids = new Set(have.map((i) => i.id)); return [...have, ...r.items.filter((i) => !ids.has(i.id))]; });
      if (r.filters.length) setFilters(r.filters);
      setMore(r.hasMore);
      if (r.items[0]) onFirst({ service, item: r.items[0] });
    }).catch((e) => live && setErr(e.message)).finally(() => live && setBusy(false));
    return () => { live = false; };
  }, [service.id, page, picked, tries]);

  const pick = (f: OttFilter, key: string) => { setItems(null); setPage(0); setPicked((p) => { const n = { ...p }; key ? (n[f.name] = key) : delete n[f.name]; return n; }); };
  const nameOf = (f: OttFilter) => f.values.find((v) => v.key === picked[f.name])?.label;
  const label = (s: string) => s.replace(/[_-]+/g, " ").replace(/([a-z])([A-Z])/g, "$1 $2").toLowerCase().replace(/^./, (c) => c.toUpperCase());
  const wide = useMemo(() => isWide(items ?? []), [items]);
  return (
    <>
      {filters.length > 0 && <div className="strip gap-3 mb-5">{filters.map((f) => <button key={f.name} className={`word-pill ${nameOf(f) ? "on" : ""}`} onClick={() => setOpen(f)}>{nameOf(f) ?? label(f.name)}</button>)}</div>}
      {items && <div className={`cards ${wide ? "" : "tall"}`}>{items.map((i) => <ItemCard key={i.id} service={service.id} item={i} wide={wide} />)}</div>}
      {err ? <Problem text={err} action="Try again" onAction={() => setTries(tries + 1)} />
        : busy ? <Loading />
        : !items?.length ? <Problem text="Nothing here with these filters." action={Object.keys(picked).length ? "Clear filters" : undefined} onAction={() => { setItems(null); setPicked({}); }} />
        : more && <div className="text-center mt-9"><button className="btn" onClick={() => setPage(page + 1)}>Show more</button></div>}
      {open && <Picker title={label(open.name)} items={[{ id: "", name: "All" }, ...open.values.map((v) => ({ id: v.key, name: v.label }))]} chosen={new Set([picked[open.name] ?? ""])} onPick={(k) => pick(open, k)} onClose={() => setOpen(null)} />}
    </>
  );
}

export function OttWatchPage() {
  const { service = "", item = "" } = useParams();
  const nav = useNavigate();
  const [play, setPlay] = useState<OttPlay | null>(null);
  const [tries, setTries] = useState(0);
  const [name, setName] = useState("");
  const before = useMemo(() => readWatched().find((w) => w.id === item && w.service === service), [service, item, tries]);
  const info: Partial<OttItem> = known.get(`${service}|${item}`) ?? before ?? {};
  const title = info.title ?? (play?.ok ? play.title : "");
  useEffect(() => { loadOtt().then((s) => setName(s.services.find((x) => x.id === service)?.name ?? "")).catch(() => {}); }, [service]);
  useEffect(() => {
    let live = true; setPlay(null);
    api.ottPlay(service, item).then((r) => live && setPlay(r)).catch((e) => live && setPlay({ ok: false, reason: "unavailable", message: e.message }));
    return () => { live = false; };
  }, [service, item, tries]);
  const onTime = useCallback((pos: number, dur: number) => {
    if (dur > 0 && pos > 10) saveWatched({ service, id: item, title: title || "Video", subtitle: info.subtitle, image: info.image, wide: info.wide, description: info.description, pos, dur });
  }, [service, item, title]);

  return (
    <div className="md:gutter pb-12 max-w-[1280px] mx-auto">
      <button className="word gap-2 px-4 md:px-1" onClick={() => (window.history.state?.idx > 0 ? nav(-1) : nav("/ott"))}><IconBack size={20} /> {name || "OTT"}</button>
      {play === null ? <div className="aspect-video bg-plate md:rounded-pic grid place-items-center text-white"><Loading what="Starting" /></div>
        : play.ok ? <PlayerBox cid={play.key} title={title} startAt={before?.pos} onTime={onTime} onRetry={() => setTries(tries + 1)} />
        : <div className="aspect-video bg-plate md:rounded-pic grid place-items-center text-white text-center p-6">
            <div className="max-w-md"><p>{play.message}</p>
              {play.reason === "app" && play.link ? <a className="btn btn-main mt-5" href={play.link} target="_blank" rel="noreferrer">Open {name || "its own page"}</a>
                : play.reason === "plan" || play.reason === "signin" ? <Link className="btn btn-main mt-5" to="/settings/ott">OTT logins</Link>
                : <button className="btn btn-main mt-5" onClick={() => setTries(tries + 1)}>Try again</button>}
            </div>
          </div>}
      <div className="px-4 md:px-0 mt-5 max-w-3xl">
        <h1>{title}</h1>
        <p className="text-muted mt-1">{facts(info as OttItem)}</p>
        {!!info.genres?.length && <p className="text-muted mt-1">{info.genres.join(", ")}</p>}
        {info.description && <p className="mt-3">{info.description}</p>}
      </div>
    </div>
  );
}
