"use client";

import type { CSSProperties } from "react";
import { Texto, useTexto } from "../IdiomaDoSite";

const ratios = [["Original", ""], ["Conter", "contain"], ["Preencher", "cover"], ["Esticar", "fill"],
  ["4:3", "4/3"], ["16:9", "16/9"], ["16:10", "16/10"], ["21:9", "21/9"], ["1:1", "1/1"], ["9:16", "9/16"],
  ["Proporção personalizada", "custom"]] as const;

export const defaultVideo = {
  format: "", ratio: 16 / 9, zoom: 1, x: 0, y: 0, angle: 0, mirror: false, crop: 0,
  brightness: 1, contrast: 1, saturation: 1, hue: 0, gamma: 1, temperature: 0,
  sharpness: 0, noise: 0, deinterlace: false, bars: "#101015", compare: false, hideCursor: false,
};
export type VideoSettings = typeof defaultVideo;

export function usesVideoShader(value: VideoSettings) {
  return !value.compare && (value.gamma !== 1 || value.temperature !== 0 || value.sharpness !== 0 || value.noise !== 0 || value.deinterlace);
}

export function videoStyles(settings: VideoSettings): { stage: CSSProperties; picture: CSSProperties } {
  const look = settings.compare ? defaultVideo : settings;
  const aspect = look.format === "custom" ? look.ratio : look.format.includes("/") ? look.format : undefined;
  return {
    stage: { backgroundColor: look.bars, cursor: settings.hideCursor ? "none" : undefined, overflow: "hidden" },
    picture: {
      objectFit: look.format === "cover" || look.format === "fill" ? look.format : "contain",
      aspectRatio: aspect,
      height: aspect ? "auto" : undefined,
      transform: `translate(${look.x}%, ${look.y}%) rotate(${look.angle}deg) scale(${look.mirror ? -look.zoom : look.zoom}, ${look.zoom})`,
      clipPath: look.crop ? `inset(${look.crop}%)` : undefined,
      filter: `brightness(${look.brightness}) contrast(${look.contrast}) saturate(${look.saturation}) hue-rotate(${look.hue}deg)`,
    },
  };
}

export function VideoAdjust({ value, change, capture, protectedVideo }: {
  value: VideoSettings; change: (value: VideoSettings) => void; capture: (format: "png" | "jxl") => void; protectedVideo: boolean;
}) {
  const t = useTexto();
  const sliders = [
    ["Zoom", "zoom", 1, 4, .05], ["Deslocamento horizontal", "x", -50, 50, 1], ["Deslocamento vertical", "y", -50, 50, 1],
    ["Recorte visual", "crop", 0, 40, 1], ["Brilho", "brightness", .4, 1.6, .05],
    ["Contraste", "contrast", .5, 2, .05], ["Saturação", "saturation", 0, 2, .05], ["Matiz", "hue", -180, 180, 1],
    ["Gama", "gamma", .4, 2.5, .05], ["Temperatura", "temperature", -1, 1, .05],
    ["Nitidez", "sharpness", 0, 1, .05], ["Redução de ruído", "noise", 0, 1, .05],
  ] as const;
  return <details>
    <summary><Texto mensagem="Ajustes de vídeo" /></summary>
    <div className="slt-player-toolbar">
      <label><Texto mensagem="Enquadramento" /><select value={value.format} onChange={(e) => change({ ...value, format: e.target.value })}>
        {ratios.map(([label, option]) => <option key={label} value={option}>{t(label)}</option>)}
      </select></label>
      {value.format === "custom" && <label><Texto mensagem="Proporção personalizada" />
        <input type="range" min=".25" max="4" step=".01" value={value.ratio} onChange={(e) => change({ ...value, ratio: e.target.valueAsNumber })} />
        <output>{value.ratio.toFixed(2)}:1</output>
      </label>}
      {sliders.map(([label, key, min, max, step]) => <label key={key}><Texto mensagem={label} />
        <input aria-label={t(label)} type="range" min={min} max={max} step={step} value={value[key]}
          onChange={(e) => change({ ...value, [key]: e.target.valueAsNumber })} />
        <output>{value[key]}</output>
      </label>)}
      <label><input type="checkbox" checked={value.deinterlace} onChange={(e) => change({ ...value, deinterlace: e.target.checked })} /><Texto mensagem="Desentrelaçar" /></label>
      <label><Texto mensagem="Cor das barras" /><input type="color" value={value.bars} onChange={(e) => change({ ...value, bars: e.target.value })} /></label>
      <button onClick={() => change({ ...value, angle: (value.angle + 90) % 360 })}><Texto mensagem="Girar 90°" /></button>
      <label><input type="checkbox" checked={value.mirror} onChange={(e) => change({ ...value, mirror: e.target.checked })} /><Texto mensagem="Espelhar" /></label>
      <label><input type="checkbox" checked={value.compare} onChange={(e) => change({ ...value, compare: e.target.checked })} /><Texto mensagem="Comparar com o original" /></label>
      <label><input type="checkbox" checked={value.hideCursor} onChange={(e) => change({ ...value, hideCursor: e.target.checked })} /><Texto mensagem="Ocultar cursor" /></label>
      <button onClick={() => change(defaultVideo)}><Texto mensagem="Restaurar vídeo" /></button>
      <button onClick={() => capture("png")} disabled={protectedVideo}><Texto mensagem="Salvar quadro em PNG" /></button>
      <button onClick={() => capture("jxl")} disabled={protectedVideo}><Texto mensagem="Salvar quadro em JPEG XL" /></button>
    </div>
  </details>;
}

export async function saveVideoFrame(source: HTMLCanvasElement | HTMLVideoElement, format: "png" | "jxl") {
  if (source instanceof HTMLVideoElement && (source.mediaKeys || source.readyState < 2)) throw new Error("Quadro indisponível");
  const width = source instanceof HTMLVideoElement ? source.videoWidth : source.width;
  const height = source instanceof HTMLVideoElement ? source.videoHeight : source.height;
  if (!width || !height) throw new Error("Quadro indisponível");
  const scale = Math.min(1, 4096 / Math.max(width, height));
  const canvas = document.createElement("canvas");
  canvas.width = Math.max(1, Math.round(width * scale));
  canvas.height = Math.max(1, Math.round(height * scale));
  const context = canvas.getContext("2d");
  if (!context) throw new Error("Quadro indisponível");
  context.drawImage(source, 0, 0, canvas.width, canvas.height);
  let blob: Blob;
  if (format === "jxl") {
    const { codificarJxl } = await import("@/lib/converter/motores/jxl");
    const bytes = await codificarJxl(context.getImageData(0, 0, canvas.width, canvas.height), 100);
    blob = new Blob([bytes], { type: "image/jxl" });
  } else {
    blob = await new Promise<Blob>((resolve, reject) => canvas.toBlob((result) =>
      result ? resolve(result) : reject(new Error("Quadro indisponível")), "image/png"));
  }
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.download = `quadro.${format}`;
  link.href = url;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 3000);
}
