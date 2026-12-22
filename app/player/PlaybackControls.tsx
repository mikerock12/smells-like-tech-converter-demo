"use client";

import { useEffect, useState } from "react";
import { readChapters } from "@/lib/player/chapters";
import { playbackMemory, savePlayback } from "@/lib/player/playback";
import { Texto, useTexto } from "../IdiomaDoSite";

export function SkipInterval({ value, change }: { value: number; change: (value: number) => void }) {
  const t = useTexto();
  return <label><Texto mensagem="Intervalo de avanço e retrocesso" />
    <select aria-label={t("Intervalo de avanço e retrocesso")} value={value} onChange={(event) => change(Number(event.target.value))}>
      {[5, 10, 30].map((seconds) => <option key={seconds} value={seconds}>{seconds} s</option>)}
    </select>
  </label>;
}

export function Chapters({ file, seek }: { file: File; seek: (value: number) => void }) {
  const t = useTexto();
  const [chapters, setChapters] = useState<Awaited<ReturnType<typeof readChapters>>>([]);
  useEffect(() => {
    const controller = new AbortController();
    void readChapters(file, controller.signal).then((list) => {
      if (!controller.signal.aborted) setChapters(list);
    }).catch(() => undefined);
    return () => controller.abort();
  }, [file]);
  if (!chapters.length) return null;
  return <label><Texto mensagem="Capítulos" />
    <select aria-label={t("Capítulos")} value="" onChange={(event) => {
      if (event.target.value !== "") seek(Number(event.target.value));
    }}>
      <option value="" disabled>—</option>
      {chapters.map(({ time, title }) => <option value={time} key={time}>{Math.floor(time / 60)}:{String(Math.floor(time % 60)).padStart(2, "0")} · {title}</option>)}
    </select>
  </label>;
}

export function Bookmarks({ file, now, seek, clock, ready }: {
  file: File; now: () => number; seek: (value: number) => void; clock: (value: number) => string; ready: boolean;
}) {
  const t = useTexto();
  const [marks, setMarks] = useState<number[]>([]);
  useEffect(() => {
    let active = true;
    queueMicrotask(() => { if (active) setMarks(playbackMemory(file).marks); });
    return () => { active = false; };
  }, [file]);

  function update(next: number[]) {
    setMarks(next);
    savePlayback(file, { marks: next });
  }

  return <div className="slt-player-toolbar">
    <button disabled={!ready || marks.length >= 32} onClick={() => {
      const point = Math.round(now() * 1000) / 1000;
      if (!marks.includes(point)) update([...marks, point].sort((a, b) => a - b));
    }}><Texto mensagem="Adicionar marcador" /></button>
    {marks.map((point) => <span key={point}>
      <button disabled={!ready} onClick={() => seek(point)} aria-label={`${t("Ir ao marcador")} ${clock(point)}`}>{clock(point)}</button>
      <button onClick={() => update(marks.filter((mark) => mark !== point))} aria-label={`${t("Remover marcador")} ${clock(point)}`}>×</button>
    </span>)}
  </div>;
}
