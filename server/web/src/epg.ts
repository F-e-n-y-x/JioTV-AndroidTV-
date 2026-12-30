// What's on, per channel. Cards ask only once they are on screen, a few at a time, so opening the page
// doesn't send hundreds of guide requests to Jio.
import { useEffect, useRef, useState } from "react";
import { api, type EpgProgram } from "./api";

const KEEP_MS = 20 * 60_000, AT_ONCE = 5;
const cache = new Map<string, { at: number; p: Promise<EpgProgram[]> }>();
const waiting: (() => void)[] = [];
let running = 0;

function slot<T>(work: () => Promise<T>): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const run = () => { running++; work().then(resolve, reject).finally(() => { running--; waiting.shift()?.(); }); };
    running < AT_ONCE ? run() : waiting.push(run);
  });
}

function programmes(id: string, today: boolean): Promise<EpgProgram[]> {
  const key = `${id}|${today}`, hit = cache.get(key);
  if (hit && Date.now() - hit.at < KEEP_MS) return hit.p;
  const p = slot(() => api.epg(id, today).then((r) => r.programs));
  cache.set(key, { at: Date.now(), p });
  p.catch(() => cache.delete(key));
  return p;
}

/** A channel's programmes once [on] is true; null while loading. `today` is quicker (one request to Jio instead of four). */
export function useProgrammes(id: string | undefined, on = true, today = false): EpgProgram[] | null {
  const [state, setState] = useState<{ id: string; list: EpgProgram[] } | null>(null);
  useEffect(() => {
    if (!id || !on) return;
    let live = true;
    programmes(id, today).then((list) => live && setState({ id, list }), () => live && setState({ id, list: [] }));
    return () => { live = false; };
  }, [id, on, today]);
  return state && state.id === id ? state.list : null;
}

/** True from the moment the element first comes near the screen. */
export function useSeen<T extends Element>(): [React.RefObject<T>, boolean] {
  const ref = useRef<T>(null);
  const [seen, setSeen] = useState(false);
  useEffect(() => {
    if (seen || !ref.current) return;
    const o = new IntersectionObserver((e) => { if (e.some((x) => x.isIntersecting)) { setSeen(true); o.disconnect(); } }, { rootMargin: "160px" });
    o.observe(ref.current);
    return () => o.disconnect();
  }, [seen]);
  return [ref, seen];
}

const tickers = new Set<(n: number) => void>();
let timer: number | undefined;
/** The time, renewed every 30 s (one shared timer). */
export function useNow(): number {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    tickers.add(setNow);
    timer ??= window.setInterval(() => tickers.forEach((t) => t(Date.now())), 30_000);
    return () => { tickers.delete(setNow); if (!tickers.size) { window.clearInterval(timer); timer = undefined; } };
  }, []);
  return now;
}

export const onAir = (list: EpgProgram[] | null, now: number) => list?.find((p) => p.startMs <= now && p.stopMs > now);
export const nextUp = (list: EpgProgram[] | null, now: number) => list?.find((p) => p.startMs > now);
export const time = (ms: number) => new Date(ms).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
export const part = (p: EpgProgram, now: number) => Math.min(1, Math.max(0, (now - p.startMs) / (p.stopMs - p.startMs)));
