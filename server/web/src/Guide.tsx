import { memo, useEffect, useMemo, useRef, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { type EpgProgram } from "./api";
import { cardLanguages, feedFor, loadChannels, type Card } from "./channels";
import { time, useNow, useProgrammes, useSeen } from "./epg";
import { useFavourites } from "./Live";
import { useLangs } from "./prefs";
import { Loading, Pic, Problem, Words } from "./ui";

const FAV = "Favourites", ALL = "All channels";
const DAY = 86_400_000, STEP = 40;
const midnight = (off: number) => { const d = new Date(); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() + off); return d.getTime(); };
const DAYS = [-2, -1, 0, 1].map((off) => ({ id: String(off), name: off === 0 ? "Today" : off === -1 ? "Yesterday" : off === 1 ? "Tomorrow" : new Date(midnight(off)).toLocaleDateString([], { weekday: "long" }) }));

/** Channels down, time across. A show that is over plays as a replay. */
export function GuidePage() {
  const [cards, setCards] = useState<Card[] | null>(null);
  const [err, setErr] = useState("");
  const [favs] = useFavourites();
  const [langs] = useLangs();
  const [group, setGroup] = useState("");
  const [day, setDay] = useState("0");
  const [count, setCount] = useState(STEP);
  const box = useRef<HTMLDivElement>(null);
  const now = useNow();
  const wide = useWide();
  const perMin = wide ? 5 : 4;

  const load = () => { setErr(""); loadChannels().then((r) => setCards(r.cards)).catch((e) => setErr(e.message)); };
  useEffect(load, []);
  const groups = useMemo(() => [FAV, ALL, ...Array.from(new Set((cards ?? []).map((c) => c.group))).sort()], [cards]);
  const chosen = group || (favs?.size ? FAV : ALL);
  const list = useMemo(() => (cards ?? []).filter((c) => (chosen === FAV ? favs?.has(c.id) : (chosen === ALL || c.group === chosen) && (langs.size === 0 || cardLanguages(c).some((l) => langs.has(l))))), [cards, chosen, favs, langs]);
  useEffect(() => { setCount(STEP); box.current?.scrollTo({ top: 0 }); }, [chosen, langs]);

  const from = midnight(Number(day));
  const ready = !!cards && !!favs;
  useEffect(() => {
    if (ready) box.current?.scrollTo({ left: day === "0" ? Math.max(0, ((Date.now() - from) / 60_000 - 20) * perMin) : 18 * 60 * perMin });
  }, [ready, day, from, perMin]);

  if (err) return <Problem text={`The channels didn't load. ${err}`} action="Try again" onAction={load} />;
  if (!ready) return <Loading what="Loading the guide" />;
  const line = (now - from) / 60_000 * perMin;
  return (
    <div className="flex flex-col h-[calc(100dvh-72px)]">
      <div className="gutter flex flex-col lg:flex-row lg:items-center lg:justify-between lg:gap-10 pb-2">
        <div className="min-w-0"><Words items={groups.map((g) => ({ id: g, name: g }))} value={chosen} onPick={setGroup} /></div>
        <div className="shrink-0"><Words items={DAYS} value={day} onPick={setDay} /></div>
      </div>
      {list.length === 0 ? <Problem text={chosen === FAV ? "No favourites yet." : "No channels in these languages."} action="All channels" onAction={() => setGroup(ALL)} /> : (
        <div ref={box} tabIndex={0} aria-label="Programme guide" className="flex-1 min-h-0 overflow-auto overscroll-contain border-t border-line" onScroll={(e) => { const t = e.currentTarget; if (t.scrollTop + t.clientHeight > t.scrollHeight - 600 && count < list.length) setCount(count + STEP); }}>
          <div className="relative" style={{ width: 1440 * perMin + (wide ? 248 : 84) }}>
            <div className="sticky top-0 z-20 bg-bg h-10 flex text-sm text-muted">
              <span className="sticky left-0 z-10 bg-bg shrink-0 w-[84px] lg:w-[248px]" />
              {Array.from({ length: 48 }, (_, i) => <time key={i} className="shrink-0 pt-2.5 pl-2.5" style={{ width: 30 * perMin }}>{time(from + i * 1_800_000)}</time>)}
            </div>
            {list.slice(0, count).map((c) => <Row key={c.id} card={c} from={from} now={now} perMin={perMin} />)}
            {line > 0 && line < 1440 * perMin && <i className="absolute top-10 bottom-0 w-0.5 bg-fg pointer-events-none" style={{ left: line + (wide ? 248 : 84) }} />}
          </div>
        </div>
      )}
    </div>
  );
}

const Row = memo(function Row({ card: c, from, now, perMin }: { card: Card; from: number; now: number; perMin: number }) {
  const [ref, seen] = useSeen<HTMLDivElement>();
  const all = useProgrammes(c.id, seen);
  const list = useMemo(() => (all ?? []).filter((p) => p.stopMs > from && p.startMs < from + DAY), [all, from]);
  const watch = `/watch/${feedFor(c)}`;
  return (
    <div ref={ref} className="flex h-[68px] border-b border-line">
      <Link to={watch} className="sticky left-0 z-10 bg-bg shrink-0 w-[84px] lg:w-[248px] flex items-center gap-3 pl-4 lg:pl-12 pr-3 hover:underline">
        <Pic src={c.logoUrl} className="w-12 h-12 object-contain shrink-0 rounded-md [html[data-theme=light]_&]:bg-plate [html[data-theme=light]_&]:p-1" fallback={<span className="text-xs line-clamp-3 lg:hidden">{c.name}</span>} />
        <span className="hidden lg:block min-w-0 leading-tight"><b className="font-semibold ltr-nums">{c.channelNumber || ""}</b><span className="block text-sm text-muted truncate">{c.name}</span></span>
      </Link>
      <div className="relative flex-1">
        {list.map((p) => <Show key={p.startMs} p={p} from={from} now={now} perMin={perMin} to={watch} />)}
        {seen && all && !list.length && <span className="sticky left-[96px] lg:left-[260px] inline-block pt-6 text-sm text-subtle">No programme info</span>}
      </div>
    </div>
  );
});

function Show({ p, from, now, perMin, to }: { p: EpgProgram; from: number; now: number; perMin: number; to: string }) {
  const nav = useNavigate();
  const a = Math.max(p.startMs, from), b = Math.min(p.stopMs, from + DAY);
  const over = p.stopMs <= now, live = !over && p.startMs <= now;
  const style = { left: (a - from) / 60_000 * perMin, width: Math.max(4, (b - a) / 60_000 * perMin - 3) };
  return (
    <button style={style} disabled={!over && !live} title={`${p.title}, ${time(p.startMs)} – ${time(p.stopMs)}${over ? " (replay)" : ""}`} onClick={() => nav(over ? `${to}?at=${p.startMs}` : to)}
      className={`absolute top-1 bottom-1 rounded-pic text-left [overflow:clip] focus-visible:z-10 focus-visible:outline-offset-[-3px] ${live ? "bg-s2 text-fg" : over ? "bg-s1 text-muted hover:text-fg" : "bg-s1 text-fg cursor-default"} ${over || live ? "hover:bg-inv hover:text-inv-fg" : ""}`}>
      <span className="sticky left-[84px] lg:left-[248px] inline-block max-w-full px-2.5 align-top">
        <span className="block truncate font-medium text-[15px]">{p.title}</span>
        <time className="block truncate text-[13px] opacity-75">{time(p.startMs)}</time>
      </span>
    </button>
  );
}

function useWide() {
  const q = "(min-width: 1024px)";
  const [on, setOn] = useState(() => matchMedia(q).matches);
  useEffect(() => { const m = matchMedia(q), f = () => setOn(m.matches); m.addEventListener("change", f); return () => m.removeEventListener("change", f); }, []);
  return on;
}
