"use client";

import { useEffect, useRef, useState } from "react";
import { downloadTranslation, removeTranslation, translateCues, translationBytes, translationInstalled, translationSteps, TRANSLATION_CATALOG, type TranslationProgress, type TranslationSource } from "@/lib/player/translation";
import { Texto, useTexto } from "../IdiomaDoSite";
import type { SubtitleTrack } from "./SubtitleEditor";

const megabytes = (bytes: number) => `${Math.round(bytes / 1_000_000)} MB`;

/** Tradução local da trilha para português (P08.5); o resultado abre na outra trilha de legenda. */
export default function SubtitleTranslation({ track, done }: { track: SubtitleTrack; done: (track: SubtitleTrack) => void }) {
  const [source, setSource] = useState<TranslationSource>("en");
  const [installed, setInstalled] = useState<boolean | null>(null);
  const [download, setDownload] = useState<number | null>(null);
  const [progress, setProgress] = useState<TranslationProgress | null>(null);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const abort = useRef<AbortController | null>(null);
  const t = useTexto();

  useEffect(() => {
    let current = true;
    void Promise.all(translationSteps(source).map(translationInstalled)).then((all) => { if (current) setInstalled(all.every(Boolean)); });
    return () => { current = false; };
  }, [source, download]);
  useEffect(() => () => abort.current?.abort(), []);

  async function run(action: (signal: AbortSignal) => Promise<void>) {
    abort.current?.abort();
    const controller = new AbortController();
    abort.current = controller;
    setError("");
    setMessage("");
    try {
      await action(controller.signal);
    } catch (failure) {
      setError(controller.signal.aborted ? "Tradução cancelada." : failure instanceof Error ? failure.message : "Não foi possível traduzir a legenda.");
    } finally {
      if (abort.current === controller) abort.current = null;
      setDownload(null);
      setProgress(null);
    }
  }

  const getModels = () => run(async (signal) => {
    setDownload(0);
    await downloadTranslation(source, setDownload, signal);
  });

  const translate = () => run(async (signal) => {
    setProgress({ done: 0, total: 1, step: 0, steps: translationSteps(source).length });
    const cues = await translateCues(track.cues, source, setProgress, signal);
    const base = track.name.replace(/\.[^.]+$/, "");
    const pivot = source !== "en";
    done({ id: crypto.randomUUID(), name: `${base} · português${pivot ? " (via inglês)" : ""}`, cues, timing: track.timing, exportName: `${base}-traduzida` });
    setMessage("A tradução abriu na outra trilha de legenda.");
  });

  const remove = () => run(async () => { await removeTranslation(); setInstalled(false); });
  const busy = download !== null || progress !== null;

  return <div className="slt-subtitle-translation">
    <div className="slt-player-toolbar">
      <label><Texto mensagem="Idioma da legenda" /><select value={source} disabled={busy} onChange={(event) => {
        // Esconde o botão do idioma anterior até conferir os arquivos do novo.
        const next = event.target.value as TranslationSource;
        if (next !== source) { setInstalled(null); setSource(next); }
      }}>
        <option value="en">{t("Inglês")}</option>
        <option value="other">{t("Outro idioma (passa pelo inglês)")}</option>
      </select></label>
      {installed
        ? <button disabled={busy || !track.cues.length} onClick={() => void translate()}><Texto mensagem="Traduzir para português" /></button>
        : <button disabled={busy || installed === null} onClick={() => void getModels()}><Texto mensagem="Baixar tradutor" /> ({megabytes(translationBytes(source))})</button>}
      {busy && <button onClick={() => abort.current?.abort()}><Texto mensagem="Cancelar" /></button>}
      {installed && !busy && <button onClick={() => void remove()}><Texto mensagem="Remover tradutor" /></button>}
    </div>
    {download !== null && <label><Texto mensagem="Baixando tradutor…" /> <progress max={1} value={download} /> {Math.round(download * 100)}%</label>}
    {progress && <label><Texto mensagem="Traduzindo…" /> {progress.steps > 1 && <>{progress.step + 1}/{progress.steps} · </>}
      <progress max={progress.total} value={progress.done} /> {progress.done}/{progress.total}</label>}
    <p className="slt-player-note"><Texto mensagem="Tradução local com OPUS-MT (CC BY 4.0), da Universidade de Helsinque. O texto não sai do aparelho." />{" "}
      <a href={new URL(TRANSLATION_CATALOG.creditos).pathname} target="_blank" rel="noreferrer"><Texto mensagem="Créditos" /></a></p>
    {message && <p role="status"><Texto mensagem={message} /></p>}
    {error && <p role="alert"><Texto mensagem={error} /></p>}
  </div>;
}
