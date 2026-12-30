import { useEffect, useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { api, type OttFound } from "./api";
import { loadChannels, type Card } from "./channels";
import { ChannelCard } from "./Live";
import { ItemCard } from "./Ott";
import { IconSearch } from "./Icons";

export function SearchPage() {
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState(params.get("q") ?? "");
  const [cards, setCards] = useState<Card[]>([]);
  const [videos, setVideos] = useState<OttFound[]>([]);
  const [busy, setBusy] = useState(false);
  const text = q.trim().toLowerCase();
  useEffect(() => { loadChannels().then((r) => setCards(r.cards)).catch(() => {}); }, []);
  useEffect(() => {
    if (text.length < 2) { setVideos([]); setBusy(false); return; }
    let live = true; setBusy(true);
    const t = window.setTimeout(() => {
      setParams(q.trim() ? { q: q.trim() } : {}, { replace: true });
      api.ottSearch(text).then((r) => live && setVideos(r.items)).catch(() => live && setVideos([])).finally(() => live && setBusy(false));
    }, 350);
    return () => { live = false; window.clearTimeout(t); };
  }, [text]);
  const found = useMemo(() => (!text ? [] : cards.filter((c) => c.name.toLowerCase().includes(text) || String(c.channelNumber) === text || c.variants?.some((v) => v.channel.name.toLowerCase().includes(text)))), [cards, text]);

  return (
    <div className="gutter pt-4 md:pt-2 pb-12">
      <label className="relative block max-w-2xl">
        <span className="sr-only">Search</span>
        <IconSearch size={22} className="absolute left-4 top-1/2 -translate-y-1/2 text-subtle" />
        <input className="field !pl-12 !min-h-[56px] text-lg" type="search" autoFocus placeholder="Channel, number, film or match" value={q} onChange={(e) => setQ(e.target.value)} />
      </label>
      {found.length > 0 && <section className="mt-8"><h2 className="mb-3">Channels</h2><div className="cards">{found.slice(0, 24).map((c) => <ChannelCard key={c.id} card={c} />)}</div></section>}
      {videos.length > 0 && <section className="mt-10"><h2 className="mb-3">OTT</h2><div className="cards">{videos.map((v) => <ItemCard key={v.service + v.id} service={v.service} item={v} wide note={v.serviceName} />)}</div></section>}
      {text && !found.length && !videos.length && <p className="empty">{busy ? "Searching…" : `Nothing found for "${q.trim()}".`}</p>}
    </div>
  );
}
