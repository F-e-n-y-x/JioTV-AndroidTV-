import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router-dom";
import { type Channel, type EpgProgram } from "./api";
import { cardFor, cardLanguages, feedFor, loadChannels, pushRecent, setPrefFeedLang, type Card } from "./channels";
import { nextUp, onAir, part, time, useNow, useProgrammes } from "./epg";
import { Progress, useFavourites } from "./Live";
import { PlayerBox, typing } from "./Player";
import { read, useLangs, write } from "./prefs";
import { Loading, Pic, Words } from "./ui";
import { IconBack, IconStar } from "./Icons";

/** Everything the server needs to ask Jio for a recording, as a playback key. */
function replayKey(id: string, p: EpgProgram, until: number): string {
  const ask = { c: id, s: p.srno ?? "", p: p.showId ?? "", b: p.startMs, e: until, t: p.showtime ?? "" };
  return "cu." + btoa(JSON.stringify(ask)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
const dayOf = (ms: number) => new Date(ms).toDateString();
const dayName = (ms: number) => {
  const off = Math.round((new Date(dayOf(ms)).getTime() - new Date(dayOf(Date.now())).getTime()) / 86_400_000);
  return off === 0 ? "Today" : off === -1 ? "Yesterday" : off === 1 ? "Tomorrow" : new Date(ms).toLocaleDateString([], { weekday: "long" });
};

/** A channel: live, or with `?at=<start>` one of its past shows. */
export function WatchPage() {
  const { id = "" } = useParams();
  const [query, setQuery] = useSearchParams();
  const at = Number(query.get("at")) || null;
  const nav = useNavigate();
  const now = useNow();
  const [chs, setChs] = useState<{ all: Channel[]; cards: Card[] }>({ all: [], cards: [] });
  const [langs] = useLangs();
  const [favs, toggleFav] = useFavourites();
  useEffect(() => { loadChannels().then(setChs).catch(() => {}); }, []);
  const card = useMemo(() => cardFor(chs.cards, id), [chs, id]);
  const name = chs.all.find((c) => c.id === id)?.name ?? card?.name ?? "";
  useEffect(() => { if (card) pushRecent(card.id); }, [card?.id]);
  // Changing channel follows Live TV's language filter; the playing channel always stays in.
  const list = useMemo(() => chs.cards.filter((c) => c === card || langs.size === 0 || cardLanguages(c).some((l) => langs.has(l))), [chs, langs, card]);
  const open = useCallback((channel: string) => nav(`/watch/${channel}`, { replace: true }), [nav]);

  const programmes = useProgrammes(id);
  const live = onAir(programmes, now), next = nextUp(programmes, now);
  const past = at ? programmes?.find((p) => p.startMs === at) : undefined;
  // Fixed once chosen: a show still on is replayed up to a minute behind live, and must not restart as time goes on.
  const cid = useMemo(() => (past ? replayKey(id, past, Math.min(past.stopMs, Date.now() - 60_000)) : at ? null : id), [id, at, past]);
  const missing = at !== null && programmes !== null && !past;
  const show = past ?? live;

  // Like a remote: up and down change the channel, digits go to a number.
  const [digits, setDigits] = useState("");
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (typing(e) || !list.length || (e.target as HTMLElement)?.closest?.("[data-list]")) return;
      const step = e.key === "ArrowUp" || e.key === "PageUp" ? -1 : e.key === "ArrowDown" || e.key === "PageDown" ? 1 : 0;
      if (step) { e.preventDefault(); open(feedFor(list[(list.findIndex((c) => c === card) + step + list.length) % list.length])); }
      else if (/^[0-9]$/.test(e.key)) setDigits((d) => (d + e.key).slice(-4));
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [list, card, open]);
  useEffect(() => {
    if (!digits) return;
    const t = window.setTimeout(() => {
      const n = Number(digits); setDigits("");
      const hit = chs.cards.find((c) => c.channelNumber === n || c.variants?.some((v) => v.channel.channelNumber === n));
      if (hit) open(hit.variants?.find((v) => v.channel.channelNumber === n)?.channel.id ?? feedFor(hit));
    }, 1200);
    return () => window.clearTimeout(t);
  }, [digits, chs, open]);

  const [side, setSide] = useState<"shows" | "channels">(() => (read<string>("watchSide", "shows") === "channels" ? "channels" : "shows"));
  const replay = (p: EpgProgram) => setQuery({ at: String(p.startMs) }, { replace: true });
  const goLive = () => setQuery({}, { replace: true });
  const fav = !!card && !!favs?.has(card.id);

  return (
    <div className="md:gutter pb-10">
      <button className="word gap-2 px-4 md:px-1" onClick={() => (window.history.state?.idx > 0 ? nav(-1) : nav("/live"))}><IconBack size={20} /> Back</button>
      <div className="grid lg:grid-cols-[minmax(0,1fr)_380px] lg:gap-8 items-start">
        <div className="min-w-0">
          {cid ? <PlayerBox cid={cid} title={past ? `${name}, ${past.title}` : name} badge={digits} />
            : <div className="aspect-video bg-plate text-white md:rounded-pic grid place-items-center text-center">
                {missing ? <div className="p-6"><p>This show is no longer in the guide.</p><button className="btn mt-4 !bg-white !text-black" onClick={goLive}>Watch live</button></div> : <Loading what="Starting" />}
              </div>}
          <div className="px-4 md:px-0 mt-5">
            <div className="flex items-start gap-4">
              <Pic src={card?.logoUrl} className="w-14 h-14 object-contain shrink-0 rounded-md [html[data-theme=light]_&]:bg-plate [html[data-theme=light]_&]:p-1" />
              <div className="min-w-0 flex-1">
                <h1 className="break-words">{show?.title ?? name}</h1>
                <p className="text-muted mt-1">{card && card.channelNumber > 0 && <b className="font-semibold ltr-nums mr-2">{card.channelNumber}</b>}{name}{past ? `, ${dayName(past.startMs)} ${time(past.startMs)}` : ""}</p>
              </div>
              {card && <button className="icon-btn" aria-pressed={fav} aria-label={fav ? "Remove from favourites" : "Add to favourites"} title="Favourite" onClick={() => toggleFav(card.id)}><IconStar size={22} filled={fav} /></button>}
            </div>
            {!past && live && <Progress p={live} now={now} className="mt-4 flex-wrap" />}
            {show?.description && <p className="mt-3 max-w-3xl">{show.description}</p>}
            {!past && next && <p className="mt-3 text-muted">Next: {next.title}, {time(next.startMs)}</p>}
            <div className="flex flex-wrap gap-3 mt-4 empty:hidden">
              {past && <button className="btn btn-main" onClick={goLive}>Watch live</button>}
              {/* Jio has a recording of a running show once it has run a little. */}
              {!past && live && now - live.startMs >= 120_000 && <button className="btn" onClick={() => replay(live)}>Watch from the start</button>}
            </div>
            {card?.variants && (
              <div className="mt-5" role="group" aria-label="Language">
                <p className="text-sm text-muted mb-2">Language</p>
                <div className="flex flex-wrap gap-2">{card.variants.map((v) => <button key={v.channel.id} aria-pressed={v.channel.id === id} className={`word-pill ${v.channel.id === id ? "on" : ""}`} onClick={() => { setPrefFeedLang(v.lang); open(v.channel.id); }}>{v.lang}</button>)}</div>
              </div>
            )}
            <p className="hidden lg:block mt-6 text-sm text-subtle">Up and Down change the channel, digits go to a number, Space pauses, F is full screen, M mutes.</p>
          </div>
        </div>
        <aside className="min-w-0 px-4 md:px-0 mt-7 lg:mt-[-52px]">
          <Words items={[{ id: "shows", name: "Programmes" }, { id: "channels", name: "Channels" }]} value={side} onPick={(s) => { setSide(s); write("watchSide", s); }} />
          {side === "shows" ? <Shows key={id} list={programmes} now={now} playing={past?.startMs ?? live?.startMs} onReplay={replay} onLive={goLive} /> : <Channels list={list} active={card} onPick={(c) => open(feedFor(c))} />}
        </aside>
      </div>
    </div>
  );
}

const BOX = "relative mt-2 -mx-3 lg:mx-0 max-h-[70vh] lg:max-h-[calc(100dvh-150px)] overflow-y-auto";
/** Brings the current line into the middle of its own list, without moving the page. */
function useCentred(dep: unknown) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => { const b = box.current, on = b?.querySelector<HTMLElement>("[data-on]"); if (b && on) b.scrollTop = on.offsetTop - (b.clientHeight - on.offsetHeight) / 2; }, [dep]);
  return box;
}

function Channels({ list, active, onPick }: { list: Card[]; active?: Card; onPick: (c: Card) => void }) {
  const box = useCentred(active?.id);
  return (
    <div ref={box} data-list className={BOX}>
      {list.map((c) => (
        <button key={c.id} data-on={c === active || undefined} aria-current={c === active || undefined} onClick={() => onPick(c)} className={`line-row !min-h-[56px] !px-3 ${c === active ? "on font-semibold" : ""}`}>
          <span className="w-10 shrink-0 text-muted ltr-nums">{c.channelNumber || ""}</span>
          <Pic src={c.logoUrl} className="h-10 w-10 object-contain shrink-0 rounded-md [html[data-theme=light]_&]:bg-plate [html[data-theme=light]_&]:p-1" />
          <span className="truncate">{c.name}</span>
        </button>
      ))}
    </div>
  );
}

/** The channel's shows by day; one that is over plays as a replay. */
function Shows({ list, now, playing, onReplay, onLive }: { list: EpgProgram[] | null; now: number; playing?: number; onReplay: (p: EpgProgram) => void; onLive: () => void }) {
  const days = useMemo(() => Array.from(new Set((list ?? []).map((p) => dayOf(p.startMs)))), [list]);
  const [picked, setPicked] = useState("");
  const day = days.includes(picked) ? picked : days.includes(dayOf(playing ?? now)) ? dayOf(playing ?? now) : days[days.length - 1] ?? "";
  const box = useCentred(`${day}|${playing}|${!!list}`);
  if (!list) return <Loading />;
  if (!list.length) return <p className="py-8 text-muted">Jio has no programme info for this channel.</p>;
  return (
    <>
      {days.length > 1 && <Words items={days.map((d) => ({ id: d, name: dayName(new Date(d).getTime()) }))} value={day} onPick={setPicked} />}
      <div ref={box} data-list className={BOX}>
        {list.filter((p) => dayOf(p.startMs) === day).map((p) => {
          const over = p.stopMs <= now, on = !over && p.startMs <= now, here = p.startMs === playing;
          return (
            <button key={p.startMs} data-on={here || undefined} aria-current={here || undefined} disabled={!over && !on} onClick={() => (on ? onLive() : onReplay(p))} className={`line-row !min-h-[56px] !px-3 !items-start ${here ? "on" : ""} ${over || on ? "" : "text-muted cursor-default"}`}>
              <time className="w-[70px] shrink-0 text-muted">{time(p.startMs)}</time>
              <span className="min-w-0 flex-1">
                <span className={`block ${here ? "font-semibold" : ""}`}>{p.title}</span>
                {on ? <span className="bar block w-28 mt-2"><i style={{ width: `${part(p, now) * 100}%` }} /></span> : over && <span className="block text-sm text-subtle">Replay</span>}
              </span>
            </button>
          );
        })}
      </div>
    </>
  );
}
