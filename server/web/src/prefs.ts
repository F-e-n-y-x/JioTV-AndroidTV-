// Choices kept in this browser.
import { useState } from "react";

export function read<T>(key: string, fallback: T): T { try { return JSON.parse(localStorage.getItem(key) ?? "") as T; } catch { return fallback; } }
export function write(key: string, v: unknown) { try { localStorage.setItem(key, JSON.stringify(v)); } catch {} }

/** Language filter, shared by Live TV, Guide and the player (empty = all). */
export function useLangs(): [Set<string>, (l: string) => void, () => void] {
  const [langs, setLangs] = useState(() => new Set(read<string[]>("langs", [])));
  const keep = (s: Set<string>) => { setLangs(s); write("langs", [...s]); };
  return [langs, (l) => { const s = new Set(langs); s.has(l) ? s.delete(l) : s.add(l); keep(s); }, () => keep(new Set())];
}

export const QUALITIES = [{ id: "auto", name: "Automatic" }, { id: "high", name: "High" }, { id: "mid", name: "Medium" }, { id: "low", name: "Low" }];
export const readQuality = (): string => { try { return localStorage.getItem("prefQuality") || "auto"; } catch { return "auto"; } };
export const saveQuality = (q: string) => { try { localStorage.setItem("prefQuality", q); } catch {} };

/** OTT videos started here, newest first, for Continue watching. */
export interface Watched { service: string; id: string; title: string; subtitle?: string | null; image?: string | null; wide?: string | null; description?: string | null; pos: number; dur: number }
export const readWatched = () => read<Watched[]>("ottWatched", []);
export function saveWatched(w: Watched) {
  const rest = readWatched().filter((x) => !(x.id === w.id && x.service === w.service));
  // Nearly at the end counts as watched.
  write("ottWatched", (w.dur > 0 && w.pos > w.dur * 0.95 ? rest : [w, ...rest]).slice(0, 20));
}
export const dropWatched = (service: string, id: string) => write("ottWatched", readWatched().filter((x) => !(x.id === id && x.service === service)));
