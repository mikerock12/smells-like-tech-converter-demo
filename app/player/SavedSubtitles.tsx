"use client";

import { useEffect, useState } from "react";
import { findSaved, forgetSubtitles, saveSubtitles, type SavedTracks } from "@/lib/player/saved-subtitles";
import { Texto } from "../IdiomaDoSite";
import type { SubtitleTrack } from "./SubtitleEditor";

/** Salva as trilhas abertas para este arquivo, com a sincronia, e as traz de volta quando ele abrir de novo. */
export default function SavedSubtitles({ file, tracks, load }: {
  file: File; tracks: readonly (SubtitleTrack | null)[]; load: (tracks: SavedTracks) => void;
}) {
  const [saved, setSaved] = useState(false);
  const [message, setMessage] = useState("");

  useEffect(() => {
    let current = true;
    findSaved(file).then((found) => {
      if (!current) return;
      if (found) load(found);
      setSaved(!!found);
      setMessage(found ? "Legenda salva carregada" : "");
    }, () => { /* sem armazenamento neste navegador: o vídeo abre sem a legenda salva */ });
    return () => { current = false; };
  }, [file, load]);

  async function run(action: () => Promise<void>, after: boolean, done: string) {
    try {
      await action();
      setSaved(after);
      setMessage(done);
    } catch (failure) {
      setMessage(failure instanceof Error && !(failure instanceof DOMException) ? failure.message : "Não foi possível salvar a legenda.");
    }
  }

  const open = tracks.some(Boolean);
  if (!open && !saved) return null;
  return <div className="slt-player-toolbar">
    {open && <button onClick={() => void run(() => saveSubtitles(file, tracks.map((track) => track && {
      name: track.name, cues: track.cues, timing: track.timing, translated: track.exportName?.endsWith("-traduzida") === true,
    })), true, "Legenda salva. Ela volta sozinha quando você abrir este vídeo.")}><Texto mensagem="Salvar legenda para este vídeo" /></button>}
    {saved && <button onClick={() => void run(() => forgetSubtitles(file), false, "Legenda salva apagada. A que está aberta continua na tela.")}>
      <Texto mensagem="Apagar legenda salva" /></button>}
    {message && <p role="status"><Texto mensagem={message} /></p>}
  </div>;
}
