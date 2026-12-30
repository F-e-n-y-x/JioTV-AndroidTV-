// The shared parts every page is built from.
import { useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { IconCheck, IconChevronRight, IconX } from "./Icons";

export type Icon = (p: { className?: string; size?: number }) => JSX.Element;

/** A picture that steps aside for [fallback] when it can't load. */
export function Pic({ src, className = "", fallback = null, eager }: { src?: string | null; className?: string; fallback?: ReactNode; eager?: boolean }) {
  const [bad, setBad] = useState<string | null>(null);
  if (!src || bad === src) return <>{fallback}</>;
  return <img src={src} alt="" loading={eager ? "eager" : "lazy"} decoding="async" referrerPolicy="no-referrer" className={className} onError={() => setBad(src)} />;
}

/** A row of words of which one is chosen. It scrolls sideways when it doesn't fit. */
export function Words<T extends string>({ items, value, onPick, children }: { items: { id: T; name: string; pill?: boolean }[]; value: T; onPick: (id: T) => void; children?: ReactNode }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => { box.current?.querySelector<HTMLElement>(".on")?.scrollIntoView({ block: "nearest", inline: "center" }); }, [value]);
  return (
    <div ref={box} className="strip gap-6 items-center">
      {items.map((i) => (
        <button key={i.id} aria-pressed={value === i.id} onClick={() => onPick(i.id)} className={`${i.pill ? "word-pill" : "word"} ${value === i.id ? "on" : ""}`}>{i.name}</button>
      ))}
      {children}
    </div>
  );
}

/** One line: icon, name, short explanation, and a value, switch or anything else at the end. */
export function Line({ icon: I, title, note, value, on, more, tone, onClick, end, disabled }: {
  icon?: Icon; title: ReactNode; note?: ReactNode; value?: ReactNode; on?: boolean; more?: boolean; tone?: "error"; onClick?: () => void; end?: ReactNode; disabled?: boolean;
}) {
  const body = (
    <>
      {I && <I size={22} className={`shrink-0 ${tone === "error" ? "text-error" : "text-muted"}`} />}
      <span className="flex-1 min-w-0">
        <span className={`block ${tone === "error" ? "text-error" : ""}`}>{title}</span>
        {note && <span className="block text-sm text-subtle break-words">{note}</span>}
      </span>
      {value != null && <span className="text-muted text-right truncate max-w-[45%]">{value}</span>}
      {on != null && <Switch on={on} />}
      {more && <IconChevronRight size={18} className="shrink-0 text-subtle" />}
      {end}
    </>
  );
  return onClick
    ? <button type="button" className="line-row" disabled={disabled} role={on != null ? "switch" : undefined} aria-checked={on} onClick={onClick}>{body}</button>
    : <div className="line-row">{body}</div>;
}

function Switch({ on }: { on: boolean }) {
  return (
    <span className={`shrink-0 w-12 h-7 rounded-full p-1 transition-colors ${on ? "bg-inv" : "bg-s2"}`}>
      <span className={`block w-5 h-5 rounded-full transition-transform ${on ? "translate-x-5 bg-inv-fg" : "bg-fg"}`} />
    </span>
  );
}

/** Every pop-up: at the right side on a wide screen, from the bottom on a phone. */
export function Panel({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null);
  const close = useRef(onClose); close.current = onClose;
  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    (box.current?.querySelector<HTMLElement>("input,select") ?? box.current)?.focus();
    const key = (e: KeyboardEvent) => {
      if (e.key === "Escape") { e.stopPropagation(); close.current(); }
      if (e.key !== "Tab" || !box.current) return;
      const all = [...box.current.querySelectorAll<HTMLElement>("button:not(:disabled),a[href],input,select")];
      const first = all[0], last = all[all.length - 1];
      if (e.shiftKey ? document.activeElement === first || document.activeElement === box.current : document.activeElement === last) { e.preventDefault(); (e.shiftKey ? last : first)?.focus(); }
    };
    document.addEventListener("keydown", key, true);
    document.body.style.overflow = "hidden";
    return () => { document.removeEventListener("keydown", key, true); document.body.style.overflow = ""; before?.focus?.(); };
  }, []);
  return createPortal(
    <div className="fixed inset-0 z-50 bg-black/60 flex items-end md:items-stretch md:justify-end" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div ref={box} tabIndex={-1} role="dialog" aria-modal="true" aria-label={title}
        className="rise outline-none bg-panel w-full md:w-[440px] max-h-[88dvh] md:max-h-none overflow-y-auto rounded-t-panel md:rounded-none p-5 pb-8 md:p-8 flex flex-col">
        <div className="flex items-center gap-3 mb-4">
          <h2 className="flex-1 min-w-0 break-words">{title}</h2>
          <button className="icon-btn -mr-2" aria-label="Close" onClick={onClose}><IconX size={20} /></button>
        </div>
        {children}
      </div>
    </div>, document.body);
}

/** A panel with a list to pick from: one (closes on a pick) or several. */
export function Picker({ title, items, chosen, onPick, onClose, several }: {
  title: string; items: { id: string; name: string; note?: string }[]; chosen: Set<string>; onPick: (id: string) => void; onClose: () => void; several?: boolean;
}) {
  return (
    <Panel title={title} onClose={onClose}>
      <div className="-mx-3">
        {items.map((i) => (
          <button key={i.id} className="line-row !min-h-[52px]" aria-pressed={chosen.has(i.id)} onClick={() => { onPick(i.id); if (!several) onClose(); }}>
            <span className="flex-1 min-w-0"><span className={`block truncate ${chosen.has(i.id) ? "font-semibold" : ""}`}>{i.name}</span>{i.note && <span className="block text-sm text-subtle">{i.note}</span>}</span>
            {chosen.has(i.id) && <IconCheck size={20} />}
          </button>
        ))}
      </div>
      {several && <button className="btn btn-main mt-5" onClick={onClose}>Done</button>}
    </Panel>
  );
}

/** Asks before something is removed. */
export function Confirm({ title, text, action, onYes, onClose }: { title: string; text: string; action: string; onYes: () => Promise<unknown> | void; onClose: () => void }) {
  const [busy, setBusy] = useState(false); const [err, setErr] = useState("");
  const yes = async () => { setBusy(true); setErr(""); try { await onYes(); onClose(); } catch (e: any) { setErr(e.message); setBusy(false); } };
  return (
    <Panel title={title} onClose={onClose}>
      <p className="text-muted">{text}</p>
      {err && <p className="text-error mt-3" role="alert">{err}</p>}
      <div className="flex gap-3 mt-6"><button className="btn flex-1 !text-error" disabled={busy} onClick={yes}>{action}</button><button className="btn flex-1" onClick={onClose}>Cancel</button></div>
    </Panel>
  );
}

export function Field({ label, note, ...p }: { label: string; note?: ReactNode } & React.InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="block">
      <span className="block text-sm text-muted mb-1.5">{label}</span>
      <input {...p} className={`field ${p.className ?? ""}`} />
      {note && <span className="block text-sm text-subtle mt-1.5">{note}</span>}
    </label>
  );
}

export function Loading({ what = "Loading" }: { what?: string }) {
  return <div className="empty" role="status"><span className="inline-block w-8 h-8 rounded-full border-2 border-line border-t-fg animate-spin mb-4" /><br />{what}…</div>;
}

/** One sentence and one button. */
export function Problem({ text, action, onAction }: { text: string; action?: string; onAction?: () => void }) {
  return <div className="empty" role="alert"><p className="max-w-md mx-auto text-fg">{text}</p>{action && <button className="btn btn-main mt-5" onClick={onAction}>{action}</button>}</div>;
}

export function Copy({ text, label = "Copy" }: { text: string; label?: string }) {
  const [done, setDone] = useState("");
  const copy = async () => {
    try {
      // The clipboard API needs https; a home server is mostly opened over http.
      if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(text);
      else {
        const t = document.createElement("textarea"); t.value = text; t.style.position = "fixed"; t.style.opacity = "0";
        document.body.appendChild(t); t.select(); const ok = document.execCommand("copy"); t.remove(); if (!ok) throw new Error();
      }
      setDone("Copied");
    } catch { setDone("Couldn't copy"); }
    setTimeout(() => setDone(""), 1500);
  };
  return <button className="btn shrink-0" onClick={copy}>{done || label}</button>;
}
