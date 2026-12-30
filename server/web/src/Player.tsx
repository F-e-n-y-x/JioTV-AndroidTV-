import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import shaka from "shaka-player/dist/shaka-player.compiled";
import Hls from "hls.js";
import { api } from "./api";
import { readQuality } from "./prefs";

/** Keys typed into a field, or held with Ctrl / Alt, are not for the player. */
export const typing = (e: KeyboardEvent) => e.ctrlKey || e.metaKey || e.altKey || /^(INPUT|SELECT|TEXTAREA)$/.test((e.target as HTMLElement)?.tagName ?? "") || !!document.querySelector("[role=dialog]");

function langName(code: string): string {
  try { return new Intl.DisplayNames([navigator.language], { type: "language" }).of(code) ?? code; } catch { return code; }
}

/* ── embedded 16:9 player with custom controls ─────────────────────────── */
interface QualityOpt { label: string; height: number | "auto"; }

/**
 * The picture and its controls. [cid] is a channel id, or a key for a video with an end: `cu.…` (a replay) or
 * `ott.…`. [startAt] = seconds to begin at; [onTime] hears the position every few seconds, for such a video.
 */
export function PlayerBox({ cid, title, badge, startAt, onTime, onRetry }: {
  cid: string; title: string; badge?: string; startAt?: number; onTime?: (pos: number, dur: number) => void; onRetry?: () => void;
}) {
  const [tries, setTries] = useState(0);
  const startRef = useRef(startAt); startRef.current = startAt;
  const timeRef = useRef(onTime); timeRef.current = onTime;
  const boxRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const engineRef = useRef<{ kind: "shaka" | "hls" | "native"; inst: any } | null>(null);
  const hideTimer = useRef<number | undefined>(undefined);

  const [error, setError] = useState<string | null>(null);
  const [notEntitled, setNotEntitled] = useState(false);
  const [loading, setLoading] = useState(true);
  const [paused, setPaused] = useState(false);
  const [muted, setMuted] = useState(false);
  const [volume, setVolume] = useState(1);
  const [controls, setControls] = useState(true);
  const [menu, setMenu] = useState(false);
  const [audioLangs, setAudioLangs] = useState<string[]>([]);
  const [curLang, setCurLang] = useState("");
  const [qualities, setQualities] = useState<QualityOpt[]>([]);
  const [curQuality, setCurQuality] = useState<number | "auto">("auto");
  const [duration, setDuration] = useState(0);   // >0 only for catch-up VOD (seekable)
  const [position, setPosition] = useState(0);
  const [behind, setBehind] = useState(0);       // live: seconds behind the live edge (Jio keeps ~60 s)
  // How far behind the edge the player sits on its own (hls.js keeps ~3 segments back); only time
  // beyond this counts as "behind live". Learned while playing, reset per stream.
  const edgeGap = useRef(Infinity);
  const lag = Math.max(0, behind - (Number.isFinite(edgeGap.current) ? edgeGap.current : behind));
  const atLive = lag < 8;
  const ott = cid.startsWith("ott."), video = ott || cid.startsWith("cu.");
  // Live channels try Jio's Widevine version first where the browser can decrypt it: the plain stream
  // of many HD channels stops at 360p. If it fails, this channel drops back to the plain stream.
  const [hdFailed, setHdFailed] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    setError(null); setNotEntitled(false); setLoading(true);
    setAudioLangs([]); setCurLang(""); setQualities([]); setCurQuality("auto");
    setDuration(0); setPosition(0); setBehind(0); edgeGap.current = Infinity;

    let key = cid;
    const proxied = (u: string) => `/api/proxy?cid=${encodeURIComponent(key)}&u=${encodeURIComponent(u)}`;

    // Where it was left last time (Shaka is told when it loads).
    const resume = (el: HTMLVideoElement) => { if (video && startRef.current) el.currentTime = startRef.current; };
    async function start() {
      const el = videoRef.current; if (!el) return;
      let info;
      if (/^\d+$/.test(cid) && hdFailed !== cid && (await widevineOk())) key = `hd.${cid}`;
      if (cancelled) return;
      const hdTry = key !== cid;
      const dropHd = () => { if (!cancelled) setHdFailed(cid); };
      try { info = await api.playInfo(key); } catch (e: any) { if (!cancelled) { setError(e?.message ?? OTHER); setLoading(false); } return; }
      if (cancelled) return;
      // Jio handed back a paywall fallback — the account isn't subscribed to this channel.
      if (!info.entitled) { setNotEntitled(true); setError("This channel isn't in your Jio plan."); setLoading(false); return; }

      // Non-DRM HLS → hls.js (or native HLS on Safari). This is the important path: it plays over plain
      // HTTP, whereas Shaka needs the Web Crypto API (secure-context only) and fails with error 4042
      // (NO_WEB_CRYPTO_API) on a http:// LAN address. Most JioTV channels resolve to this non-DRM HLS.
      if (!info.isMpd && !info.hasDrm) {
        // Prefer hls.js even where the browser also has native HLS, so our quality + audio-track menu
        // works consistently (native HLS gives us no track controls).
        if (Hls.isSupported()) {
          const hls = new Hls({ enableWorker: true, enableSoftwareAES: true, lowLatencyMode: false });
          engineRef.current = { kind: "hls", inst: hls };
          let recovered = false;
          const syncTracks = () => {
            if (cancelled) return;
            // Quality menu from the video levels (dedupe by height, highest first).
            const heights = Array.from(new Set((hls.levels ?? []).map((l) => l.height).filter(Boolean))).sort((a, b) => b - a) as number[];
            setQualities(heights.length ? [{ label: "Auto", height: "auto" }, ...heights.map((h) => ({ label: `${h}p`, height: h }))] : []);
            // Audio menu (dedupe by language/name so a channel isn't listed twice for bitrate variants).
            const seen = new Set<string>(); const alist: string[] = [];
            for (const t of hls.audioTracks ?? []) { const l = t.lang || t.name; if (l && !seen.has(l)) { seen.add(l); alist.push(l); } }
            setAudioLangs(alist);
            const cur = (hls.audioTracks ?? [])[hls.audioTrack];
            setCurLang(cur ? cur.lang || cur.name : "");
          };
          hls.on(Hls.Events.ERROR, (_e, data) => {
            console.error("[hls.js]", data.type, data.details, data.reason ?? "", data.error ?? "", data);
            if (!data.fatal || cancelled) return;
            // A picture that broke can often go on; asked once, not in a loop.
            if (data.type === "mediaError" && !recovered) { recovered = true; hls.recoverMediaError(); return; }
            setLoading(false); setError(video && !ott ? "Jio has no recording of this show. Most other shows work." : hlsMessage(data));
          });
          hls.on(Hls.Events.MANIFEST_PARSED, () => {
            if (cancelled) return;
            setLoading(false); syncTracks(); resume(el);
            // The quality chosen in Settings.
            const heights = Array.from(new Set((hls.levels ?? []).map((l) => l.height).filter(Boolean))) as number[];
            const target = prefTargetHeight(heights, readQuality());
            if (target != null) { const i = hls.levels.findIndex((l) => l.height === target); if (i >= 0) { hls.currentLevel = i; setCurQuality(target); } }
          });
          hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, syncTracks);
          hls.on(Hls.Events.AUDIO_TRACK_SWITCHED, syncTracks);
          hls.loadSource(proxied(info.manifestUrl));
          hls.attachMedia(el);
          return;
        }
        // Fallback for browsers with native HLS but no MSE (older Safari / iOS).
        if (el.canPlayType("application/vnd.apple.mpegurl")) {
          engineRef.current = { kind: "native", inst: null };
          el.src = proxied(info.manifestUrl);
          el.addEventListener("loadedmetadata", () => !cancelled && (setLoading(false), resume(el)), { once: true });
          el.onerror = () => !cancelled && setError(OTHER);
          return;
        }
        setError("This browser can't play this video."); setLoading(false); return;
      }

      // DRM DASH → Shaka (Widevine needs a secure context, i.e. the server's https:// URL).
      shaka.polyfill.installAll();
      if (!shaka.Player.isBrowserSupported()) { setError("This browser can't play protected video."); setLoading(false); return; }
      try {
        const player: any = new shaka.Player();
        engineRef.current = { kind: "shaka", inst: player };
        await player.attach(el);
        if (info.hasDrm) player.configure({ drm: { servers: { "com.widevine.alpha": `/api/play/${encodeURIComponent(key)}/license` } } });
        player.getNetworkingEngine().registerRequestFilter((type: any, request: any) => {
          if (type === shaka.net.NetworkingEngine.RequestType.LICENSE) return;
          request.uris = request.uris.map((u: string) =>
            u.startsWith("/api/proxy") || !/^https?:\/\//i.test(u) ? u : proxied(u));
        });
        player.addEventListener("error", (e: any) => {
          if (e?.detail?.severity !== shaka.util.Error.Severity.CRITICAL) return; // Shaka retries the rest itself
          hdTry ? dropHd() : (setLoading(false), setError(drmMessage(e?.detail)));
        });
        await player.load(info.manifestUrl, video && startRef.current ? startRef.current : undefined);
        if (cancelled) return;
        setLoading(false);
        try {
          setAudioLangs(player.getAudioLanguages());
          setCurLang(player.getVariantTracks().find((t: any) => t.active)?.language ?? "");
          const heights = Array.from(new Set(player.getVariantTracks().map((t: any) => t.height).filter(Boolean))).sort((a: any, b: any) => b - a) as number[];
          setQualities([{ label: "Auto", height: "auto" }, ...heights.map((h) => ({ label: `${h}p`, height: h }))]);
          // The quality chosen in Settings.
          const target = prefTargetHeight(heights, readQuality());
          if (target != null) { player.configure({ abr: { enabled: false } }); const t = player.getVariantTracks().find((v: any) => v.height === target); if (t) { player.selectVariantTrack(t, true); setCurQuality(target); } }
        } catch {}
      } catch (e: any) { if (hdTry) dropHd(); else if (!cancelled) { setError(drmMessage(e) || OTHER); setLoading(false); } }
    }
    start();
    return () => {
      cancelled = true;
      const eng = engineRef.current;
      if (eng?.kind === "shaka" || eng?.kind === "hls") eng.inst?.destroy();
      else if (eng?.kind === "native" && videoRef.current) { videoRef.current.removeAttribute("src"); videoRef.current.load(); }
      engineRef.current = null;
    };
  }, [cid, hdFailed, tries]);

  const told = useRef(0);
  useEffect(() => {
    const v = videoRef.current; if (!v) return;
    const onPlay = () => setPaused(false), onPause = () => setPaused(true);
    const onVol = () => { setMuted(v.muted); setVolume(v.volume); };
    // Only expose a finite duration for VOD (catch-up); live streams report Infinity.
    const onDur = () => setDuration(Number.isFinite(v.duration) ? v.duration : 0);
    const onTime = () => {
      setPosition(v.currentTime);
      if (Math.abs(v.currentTime - told.current) >= 5) { told.current = v.currentTime; if (Number.isFinite(v.duration)) timeRef.current?.(v.currentTime, v.duration); }
      const s = v.seekable;
      // hls.js reports a finite, growing duration for live, so don't key on duration here.
      const b = s.length ? Math.max(0, s.end(s.length - 1) - v.currentTime) : 0;
      if (!v.paused && v.readyState >= 3) edgeGap.current = Math.min(edgeGap.current, b);
      setBehind(b);
    };
    v.addEventListener("play", onPlay); v.addEventListener("pause", onPause); v.addEventListener("volumechange", onVol);
    v.addEventListener("durationchange", onDur); v.addEventListener("timeupdate", onTime);
    return () => {
      v.removeEventListener("play", onPlay); v.removeEventListener("pause", onPause); v.removeEventListener("volumechange", onVol);
      v.removeEventListener("durationchange", onDur); v.removeEventListener("timeupdate", onTime);
    };
  }, []);

  const nudge = useCallback(() => {
    setControls(true); window.clearTimeout(hideTimer.current);
    hideTimer.current = window.setTimeout(() => { setControls(false); setMenu(false); }, 3000);
  }, []);
  useEffect(() => () => window.clearTimeout(hideTimer.current), []);

  const togglePlay = () => { const v = videoRef.current; if (!v) return; v.paused ? v.play() : v.pause(); nudge(); };
  const onVolInput = (val: number) => { const v = videoRef.current; if (!v) return; v.volume = val; v.muted = val === 0; };
  const toggleMute = () => { const v = videoRef.current; if (v) v.muted = !v.muted; nudge(); };
  const togglePip = () => { const v = videoRef.current; if (!v) return; document.pictureInPictureElement ? document.exitPictureInPicture() : v.requestPictureInPicture?.().catch(() => {}); };
  // ←/→: 10 s inside what the stream keeps (the whole show for catch-up, ~60 s for live).
  const seekBy = (d: number) => {
    const v = videoRef.current; if (!v || !v.seekable.length) return;
    // Live: never past the player's own gap behind the edge, or it stalls waiting for segments.
    const end = v.seekable.end(v.seekable.length - 1) - (video ? 0 : liveGap());
    v.currentTime = Math.min(end, Math.max(v.seekable.start(0), v.currentTime + d)); nudge();
  };
  const liveGap = () => (Number.isFinite(edgeGap.current) ? edgeGap.current : 3);
  const goLiveEdge = () => { const v = videoRef.current; if (v?.seekable.length) { v.currentTime = v.seekable.end(v.seekable.length - 1) - liveGap(); v.play().catch(() => {}); } };
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // Space on a focused button presses that button instead.
      if (typing(e) || (e.key === " " && (e.target as HTMLElement)?.tagName === "BUTTON")) return;
      const k = e.key.toLowerCase();
      const act: Record<string, () => void> = { " ": togglePlay, k: togglePlay, f: toggleFull, m: toggleMute, p: togglePip, arrowleft: () => seekBy(-10), arrowright: () => seekBy(10) };
      if (act[k]) { e.preventDefault(); act[k](); }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  });
  const toggleFull = () => { const el = boxRef.current; if (!el) return; document.fullscreenElement ? document.exitFullscreen() : el.requestFullscreen?.(); };
  const pickLang = (l: string) => {
    const eng = engineRef.current; if (!eng) return;
    if (eng.kind === "shaka") eng.inst.selectAudioLanguage(l);
    else if (eng.kind === "hls") { const i = (eng.inst.audioTracks ?? []).findIndex((t: any) => (t.lang || t.name) === l); if (i >= 0) eng.inst.audioTrack = i; }
    setCurLang(l);
  };
  const pickQuality = (q: QualityOpt) => {
    const eng = engineRef.current; if (!eng) return;
    if (eng.kind === "shaka") {
      if (q.height === "auto") eng.inst.configure({ abr: { enabled: true } });
      else { eng.inst.configure({ abr: { enabled: false } }); const t = eng.inst.getVariantTracks().find((v: any) => v.height === q.height); if (t) eng.inst.selectVariantTrack(t, true); }
    } else if (eng.kind === "hls") {
      if (q.height === "auto") eng.inst.currentLevel = -1;
      else { const i = eng.inst.levels.findIndex((l: any) => l.height === q.height); if (i >= 0) eng.inst.currentLevel = i; }
    }
    setCurQuality(q.height); setMenu(false);
  };

  const retry = () => { setHdFailed(null); onRetry ? onRetry() : setTries(tries + 1); };
  const shown = !error && (controls || paused);
  const secure = location.protocol === "https:" || location.hostname === "localhost";
  return (
    <div ref={boxRef} className="player-box relative w-full aspect-video bg-black text-white md:rounded-pic overflow-hidden"
      onMouseMove={nudge} onMouseLeave={() => setControls(false)} onFocus={nudge} style={{ cursor: shown ? "default" : "none" }}>
      {/* A touch first shows the controls; a click on a computer pauses. */}
      <video ref={videoRef} className="absolute inset-0 h-full w-full" autoPlay playsInline onPointerUp={(e) => (e.pointerType === "mouse" ? togglePlay() : shown && !paused ? setControls(false) : nudge())} onDoubleClick={toggleFull} />

      <div className={`absolute inset-x-0 top-0 px-4 pt-3 pb-8 bg-gradient-to-b from-black/80 to-transparent font-medium truncate pointer-events-none transition-opacity ${shown ? "" : "opacity-0"}`}>{title}</div>
      {badge && <div className="absolute top-3 right-4 px-4 py-1.5 rounded-row bg-black/80 text-3xl font-semibold ltr-nums" role="status">{badge}</div>}

      <div className="absolute inset-0 grid place-items-center pointer-events-none">
        {loading && !error && <div className="h-10 w-10 rounded-full border-2 border-white/30 border-t-white animate-spin" role="status" aria-label="Starting" />}
        {error && (
          <div className="max-w-md px-5 py-3 text-center pointer-events-auto text-[15px] sm:text-base" role="alert">
            <p>{error}</p>
            {!notEntitled && !secure && !/https|Settings/.test(error) && <p className="mt-2 text-sm text-white/75">Protected channels need this page's https:// address. Settings, Security shows it.</p>}
            {!notEntitled && <button className="btn mt-4 !bg-white !text-black" onClick={retry}>Try again</button>}
          </div>
        )}
      </div>

      <div className={`absolute inset-x-0 bottom-0 px-2 sm:px-3 pb-2 pt-10 bg-gradient-to-t from-black/85 to-transparent transition-opacity ${shown ? "" : "opacity-0 pointer-events-none"}`}>
        {/* Only a video with an end can be moved through: live keeps about a minute. */}
        {video && duration > 0 && (
          <div className="flex items-center gap-3 px-2 text-sm ltr-nums">
            <span>{fmtDur(position)}</span>
            <input type="range" min={0} max={Math.max(1, duration)} step={1} value={Math.min(position, duration)} aria-label="Position"
              onChange={(e) => { const v = videoRef.current; const t = Number(e.target.value); if (v) { v.currentTime = t; setPosition(t); } nudge(); }}
              className="flex-1 min-w-0 h-8 accent-white" />
            <span>{fmtDur(duration)}</span>
          </div>
        )}
        <div className="flex items-center gap-1">
          <Key name={paused ? "Play" : "Pause"} onClick={togglePlay}>{paused ? <path d="M8 5v14l11-7z" /> : <path d="M6 5h4v14H6zM14 5h4v14h-4z" />}</Key>
          {video && <Key name="Back 10 seconds" line onClick={() => seekBy(-10)}><path d="M4 12a8 8 0 1 0 2.5-5.8L4 8.5M4 4v4.5h4.5" /></Key>}
          {video && <Key name="Forward 10 seconds" line onClick={() => seekBy(10)}><path d="M20 12a8 8 0 1 1-2.5-5.8L20 8.5M20 4v4.5h-4.5" /></Key>}
          <Key name={muted || volume === 0 ? "Sound on" : "Sound off"} onClick={toggleMute}>{muted || volume === 0
            ? <path d="M3 9v6h4l5 5V4L7 9H3zm18.5.9L20 8.4l-2 2-2-2-1.5 1.5 2 2.1-2 2 1.5 1.5 2-2 2 2 1.5-1.5-2-2z" />
            : <path d="M3 9v6h4l5 5V4L7 9H3zm13 3a4 4 0 0 0-2-3.5v7a4 4 0 0 0 2-3.5zm-2-8v2.1a6 6 0 0 1 0 11.8V20a8 8 0 0 0 0-16z" />}</Key>
          <input type="range" min={0} max={1} step={0.05} value={muted ? 0 : volume} onChange={(e) => onVolInput(Number(e.target.value))} className="hidden sm:block w-24 h-8 accent-white" aria-label="Volume" />
          {!video && !loading && !error && !atLive && <button onClick={goLiveEdge} className="ml-1 min-h-[36px] px-3 rounded-full bg-white/20 hover:bg-white/30 text-sm font-medium whitespace-nowrap">{Math.round(lag)} s behind, go to live</button>}
          <span className="flex-1" />
          {(audioLangs.length > 1 || qualities.length > 1) && <Key name="Sound and quality" line onClick={() => setMenu(!menu)} pressed={menu}><path d="M4 6h9M17 6h3M4 12h3M11 12h9M4 18h11M19 18h1M15 4v4M9 10v4M17 16v4" /></Key>}
          {document.pictureInPictureEnabled && <span className="hidden sm:block"><Key name="Small window (P)" line onClick={togglePip}><path d="M3 5h18v14H3zM12 12h6v4h-6z" /></Key></span>}
          <Key name="Full screen (F)" line onClick={toggleFull}><path d="M8 4H5a1 1 0 0 0-1 1v3M16 4h3a1 1 0 0 1 1 1v3M8 20H5a1 1 0 0 1-1-1v-3M16 20h3a1 1 0 0 0 1-1v-3" /></Key>
        </div>
      </div>
      {menu && (
        <div className="absolute right-3 bottom-16 max-h-[calc(100%-76px)] overflow-y-auto w-56 p-2 rounded-panel bg-[#161616]" onMouseMove={(e) => { e.stopPropagation(); window.clearTimeout(hideTimer.current); }}>
          {audioLangs.length > 1 && <Choices title="Sound" items={audioLangs.map((l) => ({ id: l, name: langName(l) }))} value={curLang} onPick={pickLang} />}
          {qualities.length > 1 && <Choices title="Quality" items={qualities.map((q) => ({ id: String(q.height), name: q.label }))} value={String(curQuality)} onPick={(h) => { const q = qualities.find((x) => String(x.height) === h); if (q) pickQuality(q); }} />}
        </div>
      )}
    </div>
  );
}

function Key({ name, onClick, line, pressed, children }: { name: string; onClick: () => void; line?: boolean; pressed?: boolean; children: ReactNode }) {
  return (
    <button className="w-11 h-11 shrink-0 grid place-items-center rounded-full hover:bg-white/20 focus-visible:!outline-white" title={name} aria-label={name} aria-pressed={pressed} onClick={onClick}>
      <svg width="22" height="22" viewBox="0 0 24 24" aria-hidden="true" {...(line ? { fill: "none", stroke: "currentColor", strokeWidth: 2, strokeLinecap: "round", strokeLinejoin: "round" } : { fill: "currentColor" })}>{children}</svg>
    </button>
  );
}

function Choices({ title, items, value, onPick }: { title: string; items: { id: string; name: string }[]; value: string; onPick: (id: string) => void }) {
  return (
    <div role="group" aria-label={title}>
      <p className="px-3 pt-2 pb-1 text-sm text-white/70">{title}</p>
      {items.map((i) => <button key={i.id} aria-pressed={value === i.id} onClick={() => onPick(i.id)} className={`block w-full min-h-[44px] px-3 text-left rounded-row hover:bg-white/10 ${value === i.id ? "font-semibold" : "text-white/75"}`}>{i.name}{value === i.id && <span className="float-right">✓</span>}</button>)}
    </div>
  );
}

const OTHER = "This didn't play. It may be down at the moment.";
let widevine: Promise<boolean> | null = null;
/** Can this page decrypt Widevine? Needs a secure context (https or localhost); asked once per page load. */
function widevineOk(): Promise<boolean> {
  widevine ??= !window.isSecureContext || !navigator.requestMediaKeySystemAccess ? Promise.resolve(false)
    : navigator.requestMediaKeySystemAccess("com.widevine.alpha", [{ initDataTypes: ["cenc"], videoCapabilities: [{ contentType: 'video/mp4; codecs="avc1.42E01E"' }] }])
        .then(() => true, () => false);
  return widevine;
}

function fmtDur(s: number): string {
  const t = Math.max(0, Math.floor(s));
  const h = Math.floor(t / 3600), m = Math.floor((t % 3600) / 60), sec = t % 60;
  const mm = String(m).padStart(2, "0"), ss = String(sec).padStart(2, "0");
  return h > 0 ? `${h}:${mm}:${ss}` : `${m}:${ss}`;
}

/** Maps a High/Medium/Low preference to a concrete height from the available ladder (null = Auto). */
function prefTargetHeight(heights: number[], pref: string): number | null {
  if (pref === "auto" || !heights.length) return null;
  const asc = [...heights].sort((a, b) => a - b);
  if (pref === "low") return asc[0];
  if (pref === "high") return asc[asc.length - 1];
  return asc[Math.floor((asc.length - 1) / 2)]; // mid
}

function drmMessage(detail: any): string {
  const code = detail?.code ?? detail?.detail?.code;
  if (code === 1001) return REFUSED;
  // Keys, licence or the browser's protection level.
  if (code && [6001, 6006, 6007, 6008, 6012].includes(code)) return "This one is protected in a way browsers can't play. It plays in the app on a TV.";
  // Shaka needs Web Crypto, which browsers only give to https pages.
  if (code === 4042) return "Protected channels need this page's https:// address. Settings, Security shows it.";
  return OTHER;
}

const REFUSED = "Jio didn't give this stream. It may not be in your plan.";
const hlsMessage = (data: any) => (data?.type === "networkError" ? REFUSED : OTHER);
