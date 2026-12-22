"use client";

import { useEffect, useRef } from "react";
import { Texto, useTexto } from "../IdiomaDoSite";

const profiles = new Map<string, Float32Array>();
const waveBins = 96;

function waveform(file: File) {
  const key = JSON.stringify([file.name, file.size, file.lastModified]);
  const values = profiles.get(key) ?? new Float32Array(waveBins);
  profiles.delete(key);
  profiles.set(key, values);
  const oldest = profiles.keys().next().value;
  if (profiles.size > 24 && oldest !== undefined) profiles.delete(oldest);
  return values;
}

function draw(canvas: HTMLCanvasElement | null, values: ArrayLike<number>, centered: boolean, color: string) {
  const context = canvas?.getContext("2d");
  if (!canvas || !context) return;
  context.clearRect(0, 0, canvas.width, canvas.height);
  context.fillStyle = color;
  const width = canvas.width / values.length;
  for (let i = 0; i < values.length; i++) {
    const height = canvas.height * values[i];
    context.fillRect(i * width, (canvas.height - height) * (centered ? .5 : 1), Math.max(0, width - 2), height);
  }
}

export function AudioVisualizer({ file, duration, playing, position, analyse }: {
  file: File; duration: number; playing: boolean; position: () => number;
  analyse: (bins: Uint8Array<ArrayBuffer>, pcm: Float32Array<ArrayBuffer>) => boolean;
}) {
  const t = useTexto();
  const spectrum = useRef<HTMLCanvasElement>(null);
  const wave = useRef<HTMLCanvasElement>(null);

  useEffect(() => {
    const envelope = waveform(file);
    const bins = new Uint8Array(256);
    const pcm = new Float32Array(512);
    const bars = new Float32Array(32);
    const color = spectrum.current ? getComputedStyle(spectrum.current).color : "#E6EFFF";
    const update = () => {
      bars.fill(0);
      if (playing && duration > 0 && analyse(bins, pcm)) {
        let start = 1;
        for (let band = 0; band < bars.length; band++) {
          const end = band < 4 ? start + 1 : Math.round(5 * 51 ** ((band - 3) / 28));
          for (let bin = start; bin < Math.min(end, bins.length); bin++) bars[band] = Math.max(bars[band], bins[bin] / 255);
          start = end;
        }
        let peak = 0;
        for (const sample of pcm) peak = Math.max(peak, Math.abs(sample));
        const index = Math.min(waveBins - 1, Math.max(0, Math.floor(position() / duration * waveBins)));
        envelope[index] = Math.min(1, Math.max(envelope[index], peak));
      }
      draw(spectrum.current, bars, false, color);
      draw(wave.current, envelope, true, color);
    };
    update();
    if (!playing) return;
    const interval = window.setInterval(update, 100);
    return () => window.clearInterval(interval);
  }, [file, duration, playing, position, analyse]);

  return <div className="slt-sound-visualizers">
    <div><Texto mensagem="Espectro de áudio" /><canvas ref={spectrum} width="384" height="72" role="img" aria-label={t("Espectro de áudio")} /></div>
    <div><Texto mensagem="Forma de onda" /><canvas ref={wave} width="384" height="48" role="img" aria-label={t("Forma de onda")} /></div>
  </div>;
}
