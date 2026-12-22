import { MAX_SUBTITLE_BYTES, readSubtitles, type Cue, type SubtitleParser } from "./subtitles.ts";
import { textTools } from "./text-tools.ts";

/**
 * Legendas de texto dentro do próprio vídeo, lidas no navegador sem enviar o arquivo a lugar nenhum.
 * Aqui fica só a parte de contêiner (Matroska/WebM e MP4/MOV): localizar a trilha e copiar os blocos
 * de texto com os tempos. O texto montado (SRT, WebVTT ou ASS) é interpretado pelo núcleo Rust,
 * o mesmo que lê os arquivos externos nos três aplicativos.
 */
export interface EmbeddedSubtitle {
  /** Posição entre as legendas do arquivo, a partir de 0. */
  order: number;
  codec: string;
  language?: string;
  name?: string;
  /** Falso para legendas em imagem (PGS, VobSub, DVB), que precisariam de OCR. */
  text: boolean;
  container: "matroska" | "mp4";
  /** Número da trilha no Matroska ou índice do `trak` no MP4. */
  id: number;
}

const CHUNK = 1 << 20;
const MAX_CUES = 12_000;
const MAX_MOOV = 64 << 20;

class Reader {
  private buffer = new Uint8Array(0);
  private start = 0;
  private readonly blob: Blob;
  private readonly signal?: AbortSignal;
  constructor(blob: Blob, signal?: AbortSignal) { this.blob = blob; this.signal = signal; }

  get size() { return this.blob.size; }

  /** Devolve `length` bytes a partir de `position`, lendo o arquivo em blocos de 1 MiB. */
  async bytes(position: number, length: number): Promise<Uint8Array> {
    this.signal?.throwIfAborted();
    if (position < 0 || length < 0 || position + length > this.blob.size) throw new Error("Arquivo de vídeo incompleto.");
    if (position >= this.start && position + length <= this.start + this.buffer.length) {
      return this.buffer.subarray(position - this.start, position - this.start + length);
    }
    const end = Math.min(this.blob.size, position + Math.max(length, CHUNK));
    this.buffer = new Uint8Array(await this.blob.slice(position, end).arrayBuffer());
    this.start = position;
    return this.buffer.subarray(0, length);
  }
}

// ---------- Matroska / WebM ----------

const EBML = 0x1a45dfa3, SEGMENT = 0x18538067, INFO = 0x1549a966, TIMESCALE = 0x2ad7b1, TRACKS = 0x1654ae6b,
  ENTRY = 0xae, NUMBER = 0xd7, TYPE = 0x83, CODEC = 0x86, PRIVATE = 0x63a2, LANGUAGE = 0x22b59c, BCP47 = 0x22b59d,
  NAME = 0x536e, CLUSTER = 0x1f43b675, TIMECODE = 0xe7, SIMPLE = 0xa3, GROUP = 0xa0, BLOCK = 0xa1, DURATION = 0x9b;
const UNKNOWN = -1;

interface Element { id: number; size: number; data: number }

async function element(reader: Reader, position: number): Promise<Element | null> {
  if (position >= reader.size) return null;
  const head = await reader.bytes(position, Math.min(12, reader.size - position));
  const idLength = Math.clz32(head[0]) - 23;
  if (idLength < 1 || idLength > 4 || idLength >= head.length) throw new Error("Matroska inválido.");
  let id = 0;
  for (let i = 0; i < idLength; i++) id = id * 256 + head[i];
  const first = head[idLength];
  const sizeLength = Math.clz32(first) - 23;
  if (sizeLength < 1 || sizeLength > 8 || idLength + sizeLength > head.length) throw new Error("Matroska inválido.");
  let size = first & (0xff >> sizeLength);
  let allOnes = size === (0xff >> sizeLength);
  for (let i = 1; i < sizeLength; i++) {
    const byte = head[idLength + i];
    allOnes &&= byte === 0xff;
    size = size * 256 + byte;
  }
  return { id, size: allOnes ? UNKNOWN : size, data: position + idLength + sizeLength };
}

function uint(bytes: Uint8Array) { let value = 0; for (const byte of bytes) value = value * 256 + byte; return value; }
const utf8 = new TextDecoder("utf-8");

interface MkvTrack { number: number; codec: string; language?: string; name?: string; codecPrivate?: Uint8Array }
interface MkvLayout { scale: number; tracks: MkvTrack[]; clusters: number; end: number }

async function children(reader: Reader, parent: Element, visit: (child: Element) => Promise<void> | void) {
  const end = parent.data + parent.size;
  for (let position = parent.data; position < end;) {
    const child = await element(reader, position);
    if (!child || child.size === UNKNOWN) break;
    await visit(child);
    position = child.data + child.size;
  }
}

async function mkvLayout(reader: Reader): Promise<MkvLayout | null> {
  const header = await element(reader, 0);
  if (!header || header.id !== EBML) return null;
  const segment = await element(reader, header.data + header.size);
  if (!segment || segment.id !== SEGMENT) return null;
  const end = segment.size === UNKNOWN ? reader.size : Math.min(reader.size, segment.data + segment.size);
  const layout: MkvLayout = { scale: 1_000_000, tracks: [], clusters: -1, end };
  for (let position = segment.data; position < end;) {
    const child = await element(reader, position);
    if (!child) break;
    if (child.id === CLUSTER) { if (layout.clusters < 0) layout.clusters = position; if (layout.tracks.length) break; }
    if (child.size === UNKNOWN) break;
    if (child.id === INFO) {
      await children(reader, child, async (item) => { if (item.id === TIMESCALE) layout.scale = uint(await reader.bytes(item.data, item.size)) || 1_000_000; });
    } else if (child.id === TRACKS) {
      await children(reader, child, async (entry) => {
        if (entry.id !== ENTRY) return;
        const track: Partial<MkvTrack> & { type?: number } = {};
        await children(reader, entry, async (item) => {
          if (item.size > MAX_SUBTITLE_BYTES) return;
          const value = await reader.bytes(item.data, item.size);
          if (item.id === NUMBER) track.number = uint(value);
          else if (item.id === TYPE) track.type = uint(value);
          else if (item.id === CODEC) track.codec = utf8.decode(value).replace(/\0+$/, "");
          else if (item.id === LANGUAGE) track.language ??= utf8.decode(value).replace(/\0+$/, "");
          else if (item.id === BCP47) track.language = utf8.decode(value).replace(/\0+$/, "");
          else if (item.id === NAME) track.name = utf8.decode(value).replace(/\0+$/, "");
          else if (item.id === PRIVATE) track.codecPrivate = value.slice();
        });
        if (track.type === 0x11 && track.number && track.codec) layout.tracks.push(track as MkvTrack);
      });
    }
    position = child.data + child.size;
  }
  return layout;
}

const MKV_TEXT = new Set(["S_TEXT/UTF8", "S_TEXT/ASCII", "S_TEXT/WEBVTT", "S_TEXT/ASS", "S_TEXT/SSA", "S_ASS", "S_SSA",
  "D_WEBVTT/SUBTITLES", "D_WEBVTT/CAPTIONS", "D_WEBVTT/DESCRIPTIONS"]);
const CODEC_NAMES: Record<string, string> = {
  "S_TEXT/UTF8": "subrip", "S_TEXT/ASCII": "subrip", "S_TEXT/WEBVTT": "webvtt", "S_TEXT/ASS": "ass", "S_ASS": "ass",
  "S_TEXT/SSA": "ssa", "S_SSA": "ssa", "D_WEBVTT/SUBTITLES": "webvtt", "D_WEBVTT/CAPTIONS": "webvtt", "D_WEBVTT/DESCRIPTIONS": "webvtt", "S_HDMV/PGS": "pgs", "S_VOBSUB": "vobsub", "S_DVBSUB": "dvb",
};

interface RawCue { start: number; end?: number; data: Uint8Array }

async function mkvBlocks(reader: Reader, layout: MkvLayout, track: number, progress?: (fraction: number) => void): Promise<RawCue[]> {
  const cues: RawCue[] = [];
  let total = 0;
  const toUs = (ticks: number) => Math.round(ticks * layout.scale / 1000);
  async function block(item: Element, clusterTime: number, duration?: number) {
    const head = await reader.bytes(item.data, Math.min(item.size, 12));
    const length = Math.clz32(head[0]) - 23;
    if (length < 1 || length > 8 || length + 3 > head.length) return;
    let number = head[0] & (0xff >> length);
    for (let i = 1; i < length; i++) number = number * 256 + head[i];
    if (number !== track) return;
    const relative = (head[length] << 24 >> 16) | head[length + 1];
    if (head[length + 2] & 0x06) return; // legendas não usam lacing; blocos assim são ignorados
    const size = item.size - length - 3;
    total += size;
    if (total > MAX_SUBTITLE_BYTES) throw new Error("Legendas externas têm limite de 4 MiB por trilha.");
    if (cues.length >= MAX_CUES) throw new Error("A trilha ultrapassa 12.000 legendas.");
    const start = toUs(clusterTime + relative);
    cues.push({ start, end: duration === undefined ? undefined : start + toUs(duration), data: (await reader.bytes(item.data + length + 3, size)).slice() });
  }
  for (let position = layout.clusters; position >= 0 && position < layout.end;) {
    const cluster = await element(reader, position);
    if (!cluster) break;
    if (cluster.id !== CLUSTER) {
      if (cluster.size === UNKNOWN) break;
      position = cluster.data + cluster.size;
      continue;
    }
    progress?.(position / layout.end);
    const end = cluster.size === UNKNOWN ? layout.end : cluster.data + cluster.size;
    let time = 0;
    let next = cluster.data;
    while (next < end) {
      const item = await element(reader, next);
      if (!item) break;
      if (item.id === CLUSTER || item.size === UNKNOWN) break; // cluster de tamanho desconhecido termina no próximo
      if (item.id === TIMECODE) time = uint(await reader.bytes(item.data, item.size));
      else if (item.id === SIMPLE) await block(item, time);
      else if (item.id === GROUP) {
        let inner: Element | null = null;
        let duration: number | undefined;
        await children(reader, item, async (child) => {
          if (child.id === BLOCK) inner = child;
          else if (child.id === DURATION) duration = uint(await reader.bytes(child.data, child.size));
        });
        if (inner) await block(inner, time, duration);
      }
      next = item.data + item.size;
    }
    position = next;
  }
  return cues;
}

// ---------- MP4 / MOV ----------

interface Box { type: string; start: number; data: number; end: number }

function boxesIn(view: DataView, offset: number, end: number): Box[] {
  const result: Box[] = [];
  for (let position = offset; position + 8 <= end;) {
    let size = view.getUint32(position);
    const type = String.fromCharCode(view.getUint8(position + 4), view.getUint8(position + 5), view.getUint8(position + 6), view.getUint8(position + 7));
    let data = position + 8;
    if (size === 1) {
      if (position + 16 > end) break;
      size = Number(view.getBigUint64(position + 8));
      data += 8;
    } else if (size === 0) size = end - position;
    if (size < data - position || position + size > end) break;
    result.push({ type, start: position, data, end: position + size });
    position += size;
  }
  return result;
}

async function mp4Moov(reader: Reader): Promise<DataView | null> {
  const first = await reader.bytes(0, Math.min(12, reader.size));
  const kind = utf8.decode(first.subarray(4, 8));
  if (!["ftyp", "moov", "mdat", "free", "wide", "skip"].includes(kind)) return null;
  for (let position = 0; position + 8 <= reader.size;) {
    const head = new DataView((await reader.bytes(position, Math.min(16, reader.size - position))).slice().buffer);
    let size = head.getUint32(0);
    const type = String.fromCharCode(head.getUint8(4), head.getUint8(5), head.getUint8(6), head.getUint8(7));
    if (size === 1) size = Number(head.getBigUint64(8));
    else if (size === 0) size = reader.size - position;
    if (size < 8) return null;
    if (type === "moov") {
      if (size > MAX_MOOV) throw new Error("Índice do MP4 grande demais para procurar legendas.");
      return new DataView((await reader.bytes(position, size)).slice().buffer);
    }
    position += size;
  }
  return null;
}

interface Mp4Track { index: number; format: string; language?: string; name?: string; timescale: number; stbl: Box; view: DataView }

function find(view: DataView, parent: Box, ...path: string[]): Box | undefined {
  let current: Box | undefined = parent;
  for (const type of path) current = current && boxesIn(view, current.data, current.end).find((box) => box.type === type);
  return current;
}

function mp4Tracks(view: DataView): Mp4Track[] {
  const moov: Box = { type: "moov", start: 0, data: 8, end: view.byteLength };
  const tracks: Mp4Track[] = [];
  boxesIn(view, moov.data, moov.end).filter((box) => box.type === "trak").forEach((trak, index) => {
    const hdlr = find(view, trak, "mdia", "hdlr");
    const handler = hdlr && hdlr.data + 12 <= hdlr.end ? String.fromCharCode(...new Uint8Array(view.buffer, hdlr.data + 8, 4)) : "";
    if (!["sbtl", "text", "subt", "clcp"].includes(handler)) return;
    const mdhd = find(view, trak, "mdia", "mdhd");
    const stbl = find(view, trak, "mdia", "minf", "stbl");
    const stsd = stbl && find(view, stbl, "stsd");
    if (!mdhd || !stbl || !stsd || stsd.data + 16 > stsd.end) return;
    const version = view.getUint8(mdhd.data);
    const timescale = view.getUint32(mdhd.data + (version === 1 ? 20 : 12));
    const packed = view.getUint16(mdhd.data + (version === 1 ? 32 : 20));
    const language = packed ? String.fromCharCode(((packed >> 10) & 31) + 0x60, ((packed >> 5) & 31) + 0x60, (packed & 31) + 0x60) : undefined;
    const format = String.fromCharCode(...new Uint8Array(view.buffer, stsd.data + 12, 4));
    tracks.push({ index, format, language: language === "und" ? undefined : language, timescale: timescale || 1000, stbl, view });
  });
  return tracks;
}

function table(view: DataView, box: Box | undefined, width: number): number[][] {
  if (!box) return [];
  const count = view.getUint32(box.data + 4);
  const rows: number[][] = [];
  for (let i = 0, position = box.data + 8; i < count && position + width * 4 <= box.end; i++, position += width * 4) {
    rows.push(Array.from({ length: width }, (_, column) => view.getUint32(position + column * 4)));
  }
  return rows;
}

async function mp4Samples(reader: Reader, track: Mp4Track): Promise<RawCue[]> {
  const { view, stbl } = track;
  const stsz = find(view, stbl, "stsz");
  if (!stsz) return [];
  const fixed = view.getUint32(stsz.data + 4);
  const count = view.getUint32(stsz.data + 8);
  if (count > MAX_CUES * 2) throw new Error("A trilha ultrapassa 12.000 legendas.");
  const sizes = Array.from({ length: count }, (_, i) => fixed || view.getUint32(stsz.data + 12 + i * 4));
  const co64 = find(view, stbl, "co64");
  const stco = find(view, stbl, "stco");
  const chunks: number[] = [];
  if (co64) for (let i = 0, n = view.getUint32(co64.data + 4); i < n; i++) chunks.push(Number(view.getBigUint64(co64.data + 8 + i * 8)));
  else table(view, stco, 1).forEach(([offset]) => chunks.push(offset));
  const runs = table(view, find(view, stbl, "stsc"), 3);
  const offsets: number[] = [];
  let sample = 0;
  for (let chunk = 0; chunk < chunks.length && sample < count; chunk++) {
    let perChunk = 0;
    for (const [first, samples] of runs) if (first - 1 <= chunk) perChunk = samples;
    let position = chunks[chunk];
    for (let i = 0; i < perChunk && sample < count; i++, sample++) { offsets.push(position); position += sizes[sample]; }
  }
  const deltas = table(view, find(view, stbl, "stts"), 2);
  const cues: RawCue[] = [];
  let time = 0, index = 0, total = 0;
  for (const [repeat, delta] of deltas) {
    for (let i = 0; i < repeat && index < offsets.length; i++, index++) {
      const start = Math.round(time * 1_000_000 / track.timescale);
      time += delta;
      const end = Math.round(time * 1_000_000 / track.timescale);
      total += sizes[index];
      if (total > MAX_SUBTITLE_BYTES) throw new Error("Legendas externas têm limite de 4 MiB por trilha.");
      cues.push({ start, end, data: (await reader.bytes(offsets[index], sizes[index])).slice() });
    }
  }
  return cues;
}

function tx3gText(data: Uint8Array) {
  if (data.length < 2) return "";
  const length = Math.min((data[0] << 8) | data[1], data.length - 2);
  const body = data.subarray(2, 2 + length);
  if (body[0] === 0xfe && body[1] === 0xff) return new TextDecoder("utf-16be").decode(body.subarray(2));
  if (body[0] === 0xff && body[1] === 0xfe) return new TextDecoder("utf-16le").decode(body.subarray(2));
  return utf8.decode(body);
}

function wvttText(data: Uint8Array) {
  const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const lines: string[] = [];
  for (const cue of boxesIn(view, 0, data.length)) {
    if (cue.type !== "vttc") continue;
    const payload = boxesIn(view, cue.data, cue.end).find((box) => box.type === "payl");
    if (payload) lines.push(utf8.decode(data.subarray(payload.data, payload.end)));
  }
  return lines.join("\n");
}

// ---------- montagem do texto para o núcleo ----------

function clock(us: number, separator: "," | ".") {
  const ms = Math.max(0, Math.round(us / 1000));
  const pad = (value: number, size = 2) => String(value).padStart(size, "0");
  return `${pad(Math.floor(ms / 3_600_000))}:${pad(Math.floor(ms / 60_000) % 60)}:${pad(Math.floor(ms / 1000) % 60)}${separator}${pad(ms % 1000, 3)}`;
}

function assClock(us: number) {
  const cs = Math.max(0, Math.round(us / 10_000));
  const pad = (value: number) => String(value).padStart(2, "0");
  return `${Math.floor(cs / 360_000)}:${pad(Math.floor(cs / 6000) % 60)}:${pad(Math.floor(cs / 100) % 60)}.${pad(cs % 100)}`;
}

/** Fecha o fim dos trechos sem duração com o início do próximo, até 5 s. */
function closeEnds(cues: RawCue[]) {
  cues.sort((a, b) => a.start - b.start);
  return cues.map((cue, index) => {
    const next = cues[index + 1]?.start;
    const end = cue.end ?? Math.min(cue.start + 5_000_000, next !== undefined && next > cue.start ? next : cue.start + 3_000_000);
    return { ...cue, end: Math.max(end, cue.start + 1000) };
  });
}

function srt(cues: { start: number; end: number; text: string }[]) {
  return cues.filter((cue) => cue.text.trim())
    .map((cue, index) => `${index + 1}\n${clock(cue.start, ",")} --> ${clock(cue.end, ",")}\n${cue.text.replace(/\r\n?/g, "\n").replace(/\n{2,}/g, "\n").trim()}\n`)
    .join("\n");
}

function matroskaDocument(track: MkvTrack, raw: RawCue[]): string {
  const cues = closeEnds(raw);
  const codec = CODEC_NAMES[track.codec];
  if (codec === "ass" || codec === "ssa") {
    const header = track.codecPrivate ? utf8.decode(track.codecPrivate).trimEnd() : "[Script Info]\nScriptType: v4.00+\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text";
    const withEvents = /\[Events\]/i.test(header) ? header : `${header}\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text`;
    const lines = cues.map((cue) => {
      // Bloco Matroska: ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text
      const fields = utf8.decode(cue.data).split(",");
      if (fields.length < 9) return "";
      return `Dialogue: ${fields[1]},${assClock(cue.start)},${assClock(cue.end)},${fields.slice(2, 8).join(",")},${fields.slice(8).join(",")}`;
    }).filter(Boolean);
    return `${withEvents}\n${lines.join("\n")}\n`;
  }
  if (codec === "webvtt") {
    return `WEBVTT\n\n${cues.map((cue) => `${clock(cue.start, ".")} --> ${clock(cue.end, ".")}\n${utf8.decode(cue.data).trim()}\n`).join("\n")}`;
  }
  return srt(cues.map((cue) => ({ start: cue.start, end: cue.end, text: utf8.decode(cue.data) })));
}

// ---------- API ----------

/** Lista as legendas guardadas no arquivo. Arquivos que não são Matroska nem MP4 não têm nenhuma. */
export async function listEmbeddedSubtitles(file: Blob, signal?: AbortSignal): Promise<EmbeddedSubtitle[]> {
  const reader = new Reader(file, signal);
  if (file.size < 12) return [];
  const layout = await mkvLayout(reader).catch(() => { signal?.throwIfAborted(); return null; });
  if (layout) {
    return layout.tracks.map((track, order) => ({
      order, id: track.number, container: "matroska" as const, codec: CODEC_NAMES[track.codec] ?? track.codec.toLowerCase(),
      language: track.language && track.language !== "und" ? track.language : undefined, name: track.name, text: MKV_TEXT.has(track.codec),
    }));
  }
  const moov = await mp4Moov(reader).catch((failure: unknown) => { signal?.throwIfAborted(); throw failure; }).catch(() => null);
  if (!moov) return [];
  let tracks: Mp4Track[];
  try { tracks = mp4Tracks(moov); } catch { return []; }
  return tracks.map((track, order) => ({
    order, id: track.index, container: "mp4" as const, language: track.language,
    codec: track.format === "tx3g" ? "mov_text" : track.format === "wvtt" ? "webvtt" : track.format,
    text: track.format === "tx3g" || track.format === "text" || track.format === "wvtt",
  }));
}

/** Copia a trilha escolhida e a entrega lida pelo núcleo, com os tempos do vídeo em microssegundos. */
export async function readEmbeddedSubtitle(file: Blob, subtitle: EmbeddedSubtitle, options: {
  signal?: AbortSignal; progress?: (fraction: number) => void; parse?: SubtitleParser;
} = {}): Promise<Cue[]> {
  if (!subtitle.text) throw new Error("Esta legenda é uma imagem e precisaria de OCR.");
  const reader = new Reader(file, options.signal);
  let document: string;
  if (subtitle.container === "matroska") {
    const layout = await mkvLayout(reader);
    const track = layout?.tracks.find((item) => item.number === subtitle.id);
    if (!layout || !track) throw new Error("A legenda não está mais no arquivo.");
    document = matroskaDocument(track, await mkvBlocks(reader, layout, track.number, options.progress));
  } else {
    const moov = await mp4Moov(reader);
    const track = moov && mp4Tracks(moov).find((item) => item.index === subtitle.id);
    if (!track) throw new Error("A legenda não está mais no arquivo.");
    const raw = await mp4Samples(reader, track);
    const decode = track.format === "wvtt" ? wvttText : tx3gText;
    document = srt(raw.map((cue) => ({ start: cue.start, end: cue.end ?? cue.start, text: decode(cue.data) })).filter((cue) => cue.end > cue.start));
  }
  options.progress?.(1);
  if (!document.trim()) throw new Error("A legenda do arquivo não tem texto.");
  return readSubtitles(new Blob([document]), 0, options.parse ?? textTools.subtitles);
}
