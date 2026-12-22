import { escreverSrt, escreverVtt } from "../../packages/converter-core/legendas.mjs";
import { STATUS, SUBTITLE, textTools, type SubtitleResult } from "./text-tools.ts";

export interface Cue { start: number; end: number; text: string }
export interface SubtitleTiming { offsetUs: number; scale: number }
export const MAX_SUBTITLE_BYTES = 4 * 1024 * 1024;
export const MAX_CUE_TEXT = 16_384;
const MAX_CUES = 12_000;
const MAX_CUE_TIME = 3_600_000_000_000 - 1000;

/** Lê os bytes de uma trilha. Em testes, `parse` substitui o worker do núcleo. */
export type SubtitleParser = (bytes: Uint8Array, encoding: number) => Promise<SubtitleResult>;

/**
 * Lê SRT, WebVTT, ASS/SSA ou TTML pelo núcleo Rust. `encoding` 0 aceita UTF-8 e
 * UTF-16 com BOM; os demais valores são as codificações legadas do editor.
 */
export async function readSubtitles(file: Blob, encoding = 0, parse: SubtitleParser = textTools.subtitles): Promise<Cue[]> {
  if (file.size > MAX_SUBTITLE_BYTES) throw new Error("Legendas externas têm limite de 4 MiB por trilha.");
  const result = await parse(new Uint8Array(await file.arrayBuffer()), encoding);
  if (result.status === STATUS.limit) throw new Error("A trilha ultrapassa 12.000 legendas.");
  if (result.status !== STATUS.ok || !result.cues.length) {
    throw new Error("Nenhuma legenda SRT, WebVTT, ASS ou TTML válida nesta codificação.");
  }
  return result.cues;
}

export function activeCues(cues: readonly Cue[], time: number): Cue[] {
  const visible: Cue[] = [];
  for (const cue of cues) {
    if (cue.start > time || visible.length === 6) break;
    if (cue.end > time) visible.push(cue);
  }
  return visible;
}

export function subtitleTime(sourceUs: number, { offsetUs, scale }: SubtitleTiming) {
  return Math.round(sourceUs * scale) + offsetUs;
}

export function adjustedCues(cues: readonly Cue[], timing: SubtitleTiming): Cue[] {
  return cues.map((cue) => ({ ...cue, start: subtitleTime(cue.start, timing), end: subtitleTime(cue.end, timing) }));
}

function checkCue(cue: Cue): Cue {
  const { start, end } = cue;
  if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end <= start || end > MAX_CUE_TIME) {
    throw new Error("Informe um início não negativo e um fim depois do início.");
  }
  const text = cue.text.replace(/\r\n?/g, "\n").trim();
  if (!text || text.length > MAX_CUE_TEXT || /\n[\t ]*\n/u.test(text)) {
    throw new Error("Informe texto para o trecho, sem linhas em branco entre as falas.");
  }
  return { start, end, text };
}

export function changeSubtitle(cues: readonly Cue[], index: number, cue: Cue, split?: { at: number; cursor: number }) {
  if (!cues[index]) throw new Error("Selecione um trecho da legenda.");
  if (split && (!cue.text.slice(0, split.cursor).trim() || !cue.text.slice(split.cursor).trim())) {
    throw new Error("Posicione o cursor entre as duas partes do texto antes de dividir.");
  }
  const parts = split ? [
    checkCue({ ...cue, end: split.at, text: cue.text.slice(0, split.cursor) }),
    checkCue({ ...cue, start: split.at, text: cue.text.slice(split.cursor) }),
  ] : [checkCue(cue)];
  const next = [...cues];
  next.splice(index, 1, ...parts);
  if (next.length > MAX_CUES) throw new Error("A trilha ultrapassa 12.000 legendas.");
  next.sort((a, b) => a.start - b.start);
  return { cues: next, selected: next.indexOf(parts[0]) };
}

export function mergeSubtitle(cues: readonly Cue[], index: number) {
  const first = cues[index];
  const second = cues[index + 1];
  if (!first || !second) throw new Error("Selecione um trecho com uma legenda seguinte.");
  const merged = checkCue({ start: first.start, end: Math.max(first.end, second.end), text: `${first.text}\n${second.text}` });
  const next = [...cues];
  next.splice(index, 2, merged);
  return { cues: next, selected: index };
}

/** ASS pelo núcleo: o texto com chaves não é representável e devolve erro. */
export async function exportAss(cues: readonly Cue[], timing: SubtitleTiming) {
  const shifted = adjustedCues(cues, timing).filter(({ end }) => end > 0).map((cue) => ({ ...cue, start: Math.max(0, cue.start) }));
  if (!shifted.length) throw new Error("O ajuste de tempo deixou a trilha sem trechos exportáveis.");
  const text = await textTools.writeSubtitles(shifted, SUBTITLE.ass);
  if (text === null) throw new Error("O ASS não representa este texto: retire as chaves { } ou exporte em SRT ou VTT.");
  return text;
}

export function exportSubtitles(cues: readonly Cue[], timing: SubtitleTiming, format: "srt" | "vtt") {
  const result = adjustedCues(cues, timing).filter(({ end }) => end > 0).map(({ start, end, text }) => {
    const inicio = Math.max(0, Math.round(start / 1000));
    const fim = Math.max(inicio + 1, Math.round(end / 1000));
    return { inicio, fim, texto: format === "vtt" ? text.replaceAll("-->", "--&gt;") : text };
  });
  if (!result.length) throw new Error("O ajuste de tempo deixou a trilha sem trechos exportáveis.");
  return format === "vtt" ? escreverVtt(result) : escreverSrt(result);
}
