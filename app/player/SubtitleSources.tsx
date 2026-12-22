"use client";

import { useEffect, useRef, useState, type CSSProperties } from "react";
import { listEmbeddedSubtitles, readEmbeddedSubtitle, type EmbeddedSubtitle } from "@/lib/player/embedded-subtitles";
import type { Cue } from "@/lib/player/subtitles";
import { Texto, useTexto } from "../IdiomaDoSite";

/** Aparência das legendas no vídeo, guardada neste navegador. */
export interface SubtitleStyle { size: number; color: string; background: number; shadow: boolean; lift: number }
const STYLE_KEY = "slt-player-subtitle-style";
export const DEFAULT_STYLE: SubtitleStyle = { size: 100, color: "#ffffff", background: 0.85, shadow: true, lift: 7 };
const COLORS = [["Branco", "#ffffff"], ["Amarelo", "#ffe15a"], ["Ciano", "#7fe7ff"], ["Verde", "#9cff8a"]] as const;

export function loadSubtitleStyle(): SubtitleStyle {
  try {
    const saved = JSON.parse(localStorage.getItem(STYLE_KEY) ?? "null") as Partial<SubtitleStyle> | null;
    if (!saved) return DEFAULT_STYLE;
    const color = COLORS.some(([, value]) => value === saved.color) ? saved.color! : DEFAULT_STYLE.color;
    const number = (value: unknown, min: number, max: number, fallback: number) =>
      typeof value === "number" && Number.isFinite(value) ? Math.min(max, Math.max(min, value)) : fallback;
    return {
      size: number(saved.size, 60, 220, 100), color, background: number(saved.background, 0, 1, 0.85),
      shadow: saved.shadow !== false, lift: number(saved.lift, 0, 40, 7),
    };
  } catch {
    return DEFAULT_STYLE;
  }
}

export function subtitleStyleVars(style: SubtitleStyle): CSSProperties {
  return {
    "--slt-sub-size": `${style.size / 100}`, "--slt-sub-color": style.color,
    "--slt-sub-bg": `rgb(24 24 31 / ${Math.round(style.background * 100)}%)`, "--slt-sub-lift": `${style.lift}%`,
    "--slt-sub-shadow": style.shadow ? "0 0 4px #000, 0 0 2px #000" : "none",
  } as CSSProperties;
}

export function SubtitleAppearance({ style, change }: { style: SubtitleStyle; change: (style: SubtitleStyle) => void }) {
  const t = useTexto();
  const update = (next: SubtitleStyle) => {
    change(next);
    try { localStorage.setItem(STYLE_KEY, JSON.stringify(next)); } catch { /* armazenamento indisponível: vale só nesta sessão */ }
  };
  return <details className="slt-subtitle-style">
    <summary><Texto mensagem="Aparência da legenda" /></summary>
    <label><Texto mensagem="Tamanho" /> {style.size}%<input type="range" min={60} max={220} step={10} value={style.size}
      onChange={(e) => update({ ...style, size: e.target.valueAsNumber })} /></label>
    <label><Texto mensagem="Cor" /> <select value={style.color} onChange={(e) => update({ ...style, color: e.target.value })}>
      {COLORS.map(([name, value]) => <option key={value} value={value}>{t(name)}</option>)}
    </select></label>
    <label><Texto mensagem="Opacidade do fundo" /> {Math.round(style.background * 100)}%<input type="range" min={0} max={1} step={0.05}
      value={style.background} onChange={(e) => update({ ...style, background: e.target.valueAsNumber })} /></label>
    <label><Texto mensagem="Distância da borda" /> {style.lift}%<input type="range" min={0} max={40} step={1} value={style.lift}
      onChange={(e) => update({ ...style, lift: e.target.valueAsNumber })} /></label>
    <label><input type="checkbox" checked={style.shadow} onChange={(e) => update({ ...style, shadow: e.target.checked })} /> <Texto mensagem="Sombra no texto" /></label>
    <button onClick={() => update(DEFAULT_STYLE)}><Texto mensagem="Restaurar aparência" /></button>
  </details>;
}

/**
 * Legendas de texto guardadas dentro do vídeo (MKV, WebM, MP4). A leitura acontece neste
 * navegador; o arquivo não sai do aparelho nem é alterado.
 */
export function EmbeddedSubtitles({ file, load }: { file: File; load: (index: number, name: string, cues: Cue[]) => void }) {
  const t = useTexto();
  const [tracks, setTracks] = useState<EmbeddedSubtitle[] | null>(null);
  const [slot, setSlot] = useState(0);
  const [busy, setBusy] = useState<{ order: number; progress: number; controller: AbortController } | null>(null);
  const [message, setMessage] = useState("");
  const reading = useRef<AbortController>(null);

  useEffect(() => {
    const controller = new AbortController();
    listEmbeddedSubtitles(file, controller.signal).then(setTracks, () => { if (!controller.signal.aborted) setTracks([]); });
    return () => { controller.abort(); reading.current?.abort(); setTracks(null); setBusy(null); setMessage(""); };
  }, [file]);

  async function use(track: EmbeddedSubtitle) {
    const controller = new AbortController();
    reading.current = controller;
    setBusy({ order: track.order, progress: 0, controller });
    setMessage("");
    try {
      const cues = await readEmbeddedSubtitle(file, track, {
        signal: controller.signal,
        progress: (progress) => setBusy((current) => current && current.controller === controller ? { ...current, progress } : current),
      });
      load(slot, `${file.name} · ${label(track)}`, cues);
      setMessage(`${t("Legenda do arquivo carregada")}: ${cues.length} ${t("trechos")}`);
    } catch (failure) {
      if (!controller.signal.aborted) setMessage(failure instanceof Error ? t(failure.message) : t("Não foi possível ler a legenda."));
    } finally {
      setBusy((current) => current?.controller === controller ? null : current);
    }
  }

  const label = (track: EmbeddedSubtitle) => [`#${track.order + 1}`, track.name, track.language, track.codec,
    track.text ? "" : t("imagem, sem OCR")].filter(Boolean).join(" · ");
  if (tracks === null) return <p className="slt-embedded" role="status"><Texto mensagem="Procurando legendas…" /></p>;
  if (!tracks.length) return null;
  return <fieldset className="slt-embedded">
    <legend><Texto mensagem="Legendas do arquivo" /></legend>
    <label><Texto mensagem="Carregar em" /> <select value={slot} onChange={(e) => setSlot(Number(e.target.value))}>
      <option value={0}>{t("Legenda")} 1</option><option value={1}>{t("Legenda")} 2</option>
    </select></label>
    {tracks.map((track) => <button key={track.order} disabled={!track.text || busy !== null} onClick={() => void use(track)}>
      {t("Usar esta legenda")} · {label(track)}
    </button>)}
    {busy && <span role="status"><progress max={1} value={busy.progress} /> <button onClick={() => busy.controller.abort()}><Texto mensagem="Cancelar" /></button></span>}
    {message && <p role="status">{message}</p>}
  </fieldset>;
}
