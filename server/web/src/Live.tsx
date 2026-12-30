import { useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { api, type EpgProgram } from "./api";
import { cardLanguages, feedFor, loadChannels, readRecent, type Card } from "./channels";
import { nextUp, onAir, part, time, useNow, useProgrammes, useSeen } from "./epg";
import { useLangs } from "./prefs";
import { Loading, Pic, Picker, Problem, Words } from "./ui";
import { IconLanguage, IconStar } from "./Icons";

const FAV = "Favourites", RECENT = "Recent", ALL = "All channels";

/** Favourites kept on the server, shared with the TVs. */
export function useFavourites(): [Set<string> | null, (id: string) => void] {
  const [favs, setFavs] = useState<Set<string> | null>(null);
  useEffect(() => { api.favorites().then((r) => setFavs(new Set(r.ids))).catch(() => setFavs(new Set())); }, []);
  const toggle = (id: string) => {
    const flip = (s: Set<string> | null) => { const n = new Set(s ?? []); n.has(id) ? n.delete(id) : n.add(id); return n; };
    setFavs(flip);
    api.toggleFavorite(id).catch(() => setFavs(flip));
  };
  return [favs, toggle];
}

export function LivePage() {
  const [cards, setCards] = useState<Card[] | null>(null);
  const [err, setErr] = useState("");
  const [group, setGroup] = useState(() => sessionStorage.getItem("group") ?? "");
  const [favs, toggleFav] = useFavourites();
  const [langs, toggleLang, clearLangs] = useLangs();
  const [picking, setPicking] = useState(false);
  const [shown, setShown] = useState<Card | null>(null);
  const recent = useMemo(readRecent, []);

  const load = () => { setErr(""); loadChannels().then((r) => setCards(r.cards)).catch((e) => setErr(e.message)); };
  useEffect(load, []);
  const groups = useMemo(() => [FAV, ...(recent.length ? [RECENT] : []), ALL, ...Array.from(new Set((cards ?? []).map((c) => c.group))).sort()], [cards, recent]);
  const languages = useMemo(() => Array.from(new Set((cards ?? []).flatMap(cardLanguages))).sort(), [cards]);
  // Favourites first when there are any, like the app.
  const chosen = groups.includes(group) ? group : favs?.size ? FAV : ALL;
  const pick = (g: string) => { setGroup(g); setShown(null); try { sessionStorage.setItem("group", g); } catch {} };
  const list = useMemo(() => {
    const all = cards ?? [];
    const inGroup = chosen === RECENT ? recent.map((id) => all.find((c) => c.id === id)).filter((c): c is Card => !!c)
      : all.filter((c) => (chosen === FAV ? !!favs?.has(c.id) : chosen === ALL || c.group === chosen));
    return chosen === FAV || chosen === RECENT ? inGroup : inGroup.filter((c) => langs.size === 0 || cardLanguages(c).some((l) => langs.has(l)));
  }, [cards, chosen, favs, langs, recent]);

  // The big picture follows the pointer, after a short rest so it doesn't flicker on the way.
  const rest = useRef<number>();
  const point = (c: Card) => { window.clearTimeout(rest.current); rest.current = window.setTimeout(() => setShown(c), 220); };
  useEffect(() => () => window.clearTimeout(rest.current), []);

  if (err) return <Problem text={`The channels didn't load. ${err}`} action="Try again" onAction={load} />;
  if (!cards || !favs) return <Loading what="Loading channels" />;
  const top = shown && list.includes(shown) ? shown : list[0];
  return (
    <>
      {top && <Stage card={top} />}
      <div className="sticky top-0 z-10 bg-bg gutter py-2">
        <Words items={groups.map((g) => ({ id: g, name: g }))} value={chosen} onPick={pick}>
          <button className={`word-pill gap-2 ${langs.size ? "on" : ""}`} onClick={() => setPicking(true)}><IconLanguage size={18} />{langs.size ? [...langs].slice(0, 2).join(", ") + (langs.size > 2 ? ` +${langs.size - 2}` : "") : "Languages"}</button>
        </Words>
      </div>
      <div className="gutter pt-3 pb-12">
        {list.length ? <div className="cards">{list.map((c) => <ChannelCard key={c.id} card={c} fav={favs.has(c.id)} onFav={() => toggleFav(c.id)} onPoint={() => point(c)} />)}</div>
          : chosen === FAV ? <Problem text="No favourites yet. Press the star on a channel to keep it here." action="All channels" onAction={() => pick(ALL)} />
          : <Problem text="No channels in these languages." action="Show all languages" onAction={clearLangs} />}
      </div>
      {picking && <Picker several title="Languages" items={languages.map((l) => ({ id: l, name: l }))} chosen={langs} onPick={toggleLang} onClose={() => setPicking(false)} />}
    </>
  );
}

/** The channel pointed at: its show, what's next, and the show's picture. Wide screens only. */
function Stage({ card }: { card: Card }) {
  const list = useProgrammes(card.id, true, true);
  const now = useNow(), p = onAir(list, now), next = nextUp(list, now);
  return (
    <section className="hidden lg:block relative h-[400px] -mt-[72px] pt-[84px] gutter overflow-hidden">
      <div key={p?.poster ?? card.id} className="absolute right-0 top-0 h-[400px] w-[711px] max-w-[62vw] stage-pic">
        <Pic eager src={p?.poster} className="w-full h-full object-cover" />
      </div>
      <div className="relative w-[min(38vw,560px)]">
        <div className="flex items-center gap-4 h-12">
          <Pic eager src={card.logoUrl} className="h-12 max-w-[110px] object-contain" />
          {card.channelNumber > 0 && <span className="text-2xl font-semibold ltr-nums">{card.channelNumber}</span>}
        </div>
        <h1 className="mt-4 text-[34px] line-clamp-2">{p?.title ?? card.name}</h1>
        {p && <Progress p={p} now={now} className="mt-3" />}
        <p className="text-muted mt-3 truncate">{p ? `${card.name}, ${card.group}` : list ? `${card.group}, ${card.language}` : " "}</p>
        {next && <p className="mt-2 truncate"><time className="text-muted mr-3">{time(next.startMs)}</time>{next.title}</p>}
      </div>
    </section>
  );
}

export function Progress({ p, now, className = "" }: { p: EpgProgram; now: number; className?: string }) {
  return (
    <div className={`flex items-center gap-3 ${className}`}>
      <time className="shrink-0">{time(p.startMs)} – {time(p.stopMs)}</time>
      <span className="bar w-28"><i style={{ width: `${part(p, now) * 100}%` }} /></span>
      <span className="shrink-0">{Math.max(1, Math.round((p.stopMs - now) / 60_000))} min left</span>
    </div>
  );
}

export function ChannelCard({ card: c, fav, onFav, onPoint }: { card: Card; fav?: boolean; onFav?: () => void; onPoint?: () => void }) {
  const [ref, seen] = useSeen<HTMLDivElement>();
  const list = useProgrammes(c.id, seen, true);
  const now = useNow(), p = onAir(list, now);
  const name = <span className="font-medium text-center px-3 line-clamp-2">{c.name}</span>;
  return (
    <div ref={ref} className="relative group min-w-0" onMouseEnter={onPoint} onFocus={onPoint}>
      <Link to={`/watch/${feedFor(c)}`} className="tile block">
        <span className="pic aspect-video !grid place-items-center">
          <Pic src={p?.poster} className="absolute inset-0 w-full h-full object-cover"
            fallback={<Pic src={c.logoUrl} className="h-[58%] max-w-[60%] object-contain" fallback={<span className="text-white">{name}</span>} />} />
          {p?.poster && <Pic src={c.logoUrl} className="absolute right-2 bottom-2.5 h-9 w-9 object-contain rounded-md bg-black/80 p-1" />}
          {p && <span className="absolute inset-x-2 bottom-1 h-[3px] rounded-full bg-white/35"><i className="block h-full rounded-full bg-white" style={{ width: `${part(p, now) * 100}%` }} /></span>}
        </span>
        <span className="block mt-2 truncate pr-8"><b className="font-semibold ltr-nums mr-2">{c.channelNumber || ""}</b>{c.name}</span>
        <span className="block text-sm text-subtle truncate">{p?.title ?? (c.variants ? `${c.variants.length} languages` : c.language)}</span>
      </Link>
      {onFav && (
        <button onClick={onFav} aria-pressed={fav} aria-label={fav ? `Remove ${c.name} from favourites` : `Add ${c.name} to favourites`} title="Favourite"
          className={`absolute right-0 bottom-3 w-9 h-9 grid place-items-center rounded-full hover:text-fg focus-visible:opacity-100 ${fav ? "text-fg" : "text-subtle [@media(hover:hover)]:opacity-0 group-hover:opacity-100"}`}>
          <IconStar size={19} filled={fav} />
        </button>
      )}
    </div>
  );
}
