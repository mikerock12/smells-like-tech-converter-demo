"use client";

import { Texto, useTexto } from "../IdiomaDoSite";

export const soundDefaults = { route: 0, width: 1, compression: 0, crossfeed: 0, gain: 0, balance: 0, enabled: true, meters: true, center: 1, lfe: 0, normalize: false, fadeIn: 0, fadeOut: 0 };
export type SoundSettings = typeof soundDefaults;

export const soundBands = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
const presets = [
  ["Plano", [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]],
  ["Realce de voz", [-8, -5, -3, -1, 1, 2, 4, 3, 0, 0]],
  ["Graves", [5, 4, 3, 1, 0, 0, 0, 0, 0, 0]],
  ["Agudos", [0, 0, 0, 0, 0, 0, 0, 1, 3, 4]],
] as const;

export function setWorkletControls(node: AudioWorkletNode, sound: SoundSettings, tagGain: number) {
  const gain = Math.max(-60, Math.min(12, sound.gain + (sound.normalize ? tagGain : 0)));
  node.port.postMessage({ sound: { ...sound, gain } });
}

export function getPcmEffects(sound: SoundSettings) {
  const { center, lfe, fadeIn, fadeOut } = sound;
  return sound.enabled ? { center, lfe, fadeIn, fadeOut } : { center: 1, lfe: 0, fadeIn: 0, fadeOut: 0 };
}

export function AudioPanel({ settings, change, preset, peak, rms, sourceChannels = 0, fades = false }: {
  settings: SoundSettings; change: (value: SoundSettings) => void; preset: (db: readonly number[]) => void; peak: number; rms: number; sourceChannels?: number; fades?: boolean;
}) {
  const t = useTexto();
  const controls: ReadonlyArray<readonly [string, keyof Omit<SoundSettings, "enabled" | "meters" | "normalize">, number, number, number]> = [
    ["Pré-amplificação", "gain", -24, 12, 1], ["Balanço", "balance", -1, 1, .05], ["Largura estéreo", "width", 0, 2, .05],
    ["Compressor", "compression", 0, 1, .05], ["Crossfeed para fones", "crossfeed", 0, .5, .05],
    ...(fades ? [["Fade in (s)", "fadeIn", 0, 8, .25] as const, ["Fade out (s)", "fadeOut", 0, 8, .25] as const] : []),
    ...([3, 5, 6, 8].includes(sourceChannels) ? [["Canal central", "center", 0, 2, .05] as const] : []),
    ...([6, 8].includes(sourceChannels) ? [["Canal LFE", "lfe", 0, 1, .05] as const] : []),
  ];
  return <div className="slt-player-toolbar">
    <label><input type="checkbox" checked={settings.enabled} onChange={(e) => change({ ...settings, enabled: e.target.checked })} />
      <Texto mensagem="Aplicar efeitos de áudio" /></label>
    <label><input type="checkbox" checked={settings.meters} onChange={(e) => change({ ...settings, meters: e.target.checked })} />
      <Texto mensagem="Medidores de áudio" /></label>
    {settings.enabled && <>
      <label><input type="checkbox" checked={settings.normalize} onChange={(e) => change({ ...settings, normalize: e.target.checked })} />
        <Texto mensagem="Normalizar volume por tags" /></label>
      <label><Texto mensagem="Canais de saída" /><select value={settings.route} onChange={(e) => change({ ...settings, route: Number(e.target.value) })}>
        {["Estéreo", "Mono", "Só esquerdo", "Só direito", "Trocar esquerda/direita"].map((label, index) =>
          <option key={label} value={index}>{t(label)}</option>)}
      </select></label>
      <label><Texto mensagem="Predefinição do equalizador" /><select value="" onChange={(e) => {
        const choice = presets[Number(e.target.value)];
        if (choice) preset(choice[1]);
      }}>
        <option value="" disabled>—</option>
        {presets.map(([label], index) => <option key={label} value={index}>{t(label)}</option>)}
      </select></label>
      {controls.map(([label, key, min, max, step]) => <label key={key}><Texto mensagem={label} />
        <input type="range" min={min} max={max} step={step} value={settings[key]}
          onChange={(e) => change({ ...settings, [key]: e.target.valueAsNumber })} />
        <output>{settings[key]}</output>
      </label>)}
    </>}
    {settings.enabled && settings.meters && <>
      <label className="slt-level"><Texto mensagem="Pico de áudio" /><meter min={0} max={1} value={peak} /></label>
      <label className="slt-level"><Texto mensagem="Nível RMS" /><meter min={0} max={1} value={rms} /></label>
    </>}
  </div>;
}

export const tempoPresets = [
  { label: "Estudo musical", speed: .75, pitchMode: "preserve", semitones: 0 },
  { label: "Vocal", speed: 1, pitchMode: "independent", semitones: -2 },
  { label: "Câmera lenta", speed: .5, pitchMode: "preserve", semitones: 0 },
  { label: "Podcast", speed: 1.5, pitchMode: "preserve", semitones: 0 },
  { label: "Fita", speed: 1.25, pitchMode: "follow", semitones: 0 },
] as const;
