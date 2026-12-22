"use client";

import { useMemo, useRef, useState, type FocusEvent, type FormEvent } from "react";
import { escreverTempo } from "@/packages/converter-core/legendas.mjs";
import { changeSubtitle, exportAss, exportSubtitles, MAX_CUE_TEXT, mergeSubtitle, subtitleTime, type Cue, type SubtitleTiming } from "@/lib/player/subtitles";
import { Texto } from "../IdiomaDoSite";
import SubtitleTranslation from "./SubtitleTranslation";

/** `exportName`: nome dos arquivos exportados, sem extensão (a tradução sai como "-traduzida"). */
export type SubtitleTrack = { id: string; name: string; cues: Cue[]; timing: SubtitleTiming; exportName?: string };
const PAGE_SIZE = 20;

export default function SubtitleEditor({ track, change, translated, remove, seek, position }: {
  track: SubtitleTrack;
  change: (track: SubtitleTrack) => void;
  translated: (track: SubtitleTrack) => void;
  remove: () => void;
  seek: (seconds: number) => void;
  position: () => number;
}) {
  const [selected, setSelected] = useState(0);
  const [query, setQuery] = useState("");
  const [page, setPage] = useState(0);
  const [revision, setRevision] = useState(0);
  const [error, setError] = useState("");
  const text = useRef<HTMLTextAreaElement>(null);
  const matches = useMemo(() => {
    const needle = query.trim().toLocaleLowerCase();
    return track.cues.flatMap((cue, index) => !needle || cue.text.toLocaleLowerCase().includes(needle) ? [{ cue, index }] : []);
  }, [track.cues, query]);
  const shownPage = Math.min(page, Math.max(0, Math.ceil(matches.length / PAGE_SIZE) - 1));
  const cue = track.cues[selected];

  function select(index: number) {
    const next = track.cues[index];
    if (!next) return;
    setSelected(index);
    setError("");
    seek(subtitleTime(next.start, track.timing) / 1_000_000);
  }

  function edit(action: () => { cues: Cue[]; selected: number }) {
    try {
      const result = action();
      change({ ...track, cues: result.cues });
      setSelected(result.selected);
      setRevision(revision + 1);
      setError("");
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : "Não foi possível alterar a legenda.");
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const readTime = (field: string) => Math.round(Number(values.get(field)) * 1_000_000);
    const draft = { start: readTime("inicio"), end: readTime("fim"), text: String(values.get("texto") ?? "") };
    const split = (event.nativeEvent as SubmitEvent).submitter?.getAttribute("value") === "split";
    const at = Math.round((position() * 1_000_000 - track.timing.offsetUs) / track.timing.scale);
    edit(() => changeSubtitle(track.cues, selected, draft, split ? { at, cursor: text.current?.selectionStart ?? 0 } : undefined));
  }

  async function download(format: "srt" | "vtt" | "ass") {
    try {
      const body = format === "ass" ? await exportAss(track.cues, track.timing) : exportSubtitles(track.cues, track.timing, format);
      const uri = URL.createObjectURL(new Blob([body], { type: format === "vtt" ? "text/vtt" : "text/plain;charset=utf-8" }));
      const link = document.createElement("a");
      link.download = `${track.exportName ?? `${track.name.replace(/\.[^.]+$/, "")}-editada`}.${format}`;
      link.href = uri;
      link.click();
      setTimeout(() => URL.revokeObjectURL(uri), 1000);
      setError("");
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : "Não foi possível exportar a legenda.");
    }
  }

  function adjustTiming(event: FocusEvent<HTMLInputElement>, field: "offsetUs" | "scale") {
    const input = event.currentTarget;
    if (!input.validity.valid || !Number.isFinite(input.valueAsNumber)) {
      input.value = String(field === "scale" ? track.timing.scale * 100 : track.timing.offsetUs / 1_000_000);
      return;
    }
    const value = field === "scale" ? input.valueAsNumber / 100 : Math.round(input.valueAsNumber * 1_000_000);
    change({ ...track, timing: { ...track.timing, [field]: value } });
  }

  return <details className="slt-subtitle-editor">
    <summary><Texto mensagem="Editar legenda" /> · {track.name}</summary>
    <div className="slt-player-toolbar">
      <label><Texto mensagem="Atraso da legenda (s)" /><input type="number" min="-60" max="60" step=".1" defaultValue={track.timing.offsetUs / 1_000_000}
        onBlur={(event) => adjustTiming(event, "offsetUs")} onKeyDown={(event) => { if (event.key === "Enter") event.currentTarget.blur(); }} /></label>
      <label><Texto mensagem="Escala dos tempos (%)" /><input type="number" min="90" max="110" step=".1" defaultValue={Math.round(track.timing.scale * 1000) / 10}
        onBlur={(event) => adjustTiming(event, "scale")} onKeyDown={(event) => { if (event.key === "Enter") event.currentTarget.blur(); }} /></label>
      <button onClick={() => void download("srt")}><Texto mensagem="Exportar SRT" /></button>
      <button onClick={() => void download("vtt")}><Texto mensagem="Exportar VTT" /></button>
      <button onClick={() => void download("ass")}><Texto mensagem="Exportar ASS" /></button>
      <button onClick={remove}><Texto mensagem="Remover trilha" /></button>
    </div>
    <SubtitleTranslation track={track} done={translated} />
    <label className="slt-subtitle-search"><Texto mensagem="Buscar na legenda" /><input type="search" value={query} onChange={(event) => { setQuery(event.target.value); setPage(0); }} /></label>
    <ol className="slt-subtitle-list">{matches.slice(shownPage * PAGE_SIZE, (shownPage + 1) * PAGE_SIZE).map(({ cue, index }) => (
      <li key={index}><button aria-current={selected === index ? "true" : undefined} onClick={() => select(index)}>
        <time>{escreverTempo(subtitleTime(cue.start, track.timing) / 1000, ".")}</time> {cue.text.slice(0, 160)}
      </button></li>
    ))}</ol>
    {matches.length > PAGE_SIZE && <div className="slt-player-toolbar">
      <button disabled={shownPage === 0} onClick={() => setPage(shownPage - 1)}><Texto mensagem="Resultados anteriores" /></button>
      <output>{shownPage + 1} / {Math.ceil(matches.length / PAGE_SIZE)}</output>
      <button disabled={(shownPage + 1) * PAGE_SIZE >= matches.length} onClick={() => setPage(shownPage + 1)}><Texto mensagem="Próximos resultados" /></button>
    </div>}
    {cue && <form key={`${selected}-${revision}`} onSubmit={submit}>
      <div className="slt-player-toolbar">
        <button type="button" disabled={selected === 0} onClick={() => select(selected - 1)}><Texto mensagem="Trecho anterior" /></button>
        <button type="button" disabled={selected + 1 >= track.cues.length} onClick={() => select(selected + 1)}><Texto mensagem="Próximo trecho" /></button>
        <label><Texto mensagem="Início (s)" /><input type="number" name="inicio" min="0" step=".000001" required defaultValue={cue.start / 1_000_000} /></label>
        <label><Texto mensagem="Fim (s)" /><input type="number" name="fim" min=".000001" step=".000001" required defaultValue={cue.end / 1_000_000} /></label>
      </div>
      <label><Texto mensagem="Texto do trecho" /><textarea name="texto" rows={3} ref={text} maxLength={Math.max(MAX_CUE_TEXT, cue.text.length)} required defaultValue={cue.text} /></label>
      <div className="slt-player-toolbar">
        <button type="submit"><Texto mensagem="Salvar trecho" /></button>
        <button type="submit" value="split" title="Posicione o cursor dentro do texto e o player no tempo da divisão"><Texto mensagem="Dividir no ponto atual" /></button>
        <button type="button" disabled={selected + 1 >= track.cues.length} onClick={() => edit(() => mergeSubtitle(track.cues, selected))}><Texto mensagem="Unir ao próximo trecho" /></button>
      </div>
    </form>}
    {error && <p role="alert"><Texto mensagem={error} /></p>}
  </details>;
}
