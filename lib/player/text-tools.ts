/**
 * Ferramentas do editor de texto do Player (localizar/substituir, contagem,
 * ir à linha, JSON e diff) executadas pelo núcleo Rust em
 * `slt_player_text.wasm`. As expressões regulares têm tempo linear no núcleo;
 * no navegador ainda rodam num worker com prazo, para nunca travar a página.
 * Posições são unidades UTF-16, as mesmas de `HTMLTextAreaElement`.
 */

/** A versão no endereço (gravada por scripts/player/build.mjs) impede que uma cópia antiga guardada pelo navegador atenda o código novo. */
export const TEXT_WASM = "/motores/player/slt_player_text.wasm?v=32f797cf9042afd1";
export const TEXT_OP = { find: 1, replace: 2, stats: 3, json: 4, diff: 5, line: 6, highlight: 7, markdown: 8, csv: 9, csvSet: 10, decode: 13, encode: 14, subtitles: 15, writeSubtitles: 16, translateEncode: 17, translateDecode: 18 } as const;
export const SEARCH = { regex: 1, ignoreCase: 2, wholeWord: 4 } as const;
export const STATUS = { ok: 0, invalidPattern: 1, limit: 2, invalidJson: 3, unmappable: 4, outOfRange: 5, invalid: 6 } as const;
/** Formatos de legenda do núcleo: SRT, WebVTT, ASS/SSA e TTML (só leitura). */
export const SUBTITLE = { srt: 1, vtt: 2, ass: 3, ttml: 4 } as const;
/** Linguagens do realce, iguais às do núcleo. */
export const LANG = { plain: 0, json: 1, markdown: 2, csv: 3, code: 4, hash: 5, markup: 6, config: 7, subtitle: 8 } as const;
export const TOKEN = { keyword: 1, string: 2, number: 3, comment: 4, key: 5, tag: 6, punct: 7, time: 8 } as const;
export const BLOCK = { paragraph: 1, heading: 2, item: 3, quote: 4, code: 5, rule: 6, row: 7 } as const;
export const RUN = { bold: 1, italic: 2, code: 4, link: 8, strike: 16, url: 32, cell: 64 } as const;

const languages: [RegExp, number][] = [
  [/\.(json|geojson|webmanifest|jsonc)$/i, LANG.json],
  [/\.(md|markdown|mdown)$/i, LANG.markdown],
  [/\.(csv|tsv|tab)$/i, LANG.csv],
  [/\.(js|mjs|cjs|jsx|ts|tsx|rs|c|h|cc|cpp|hpp|cs|java|kt|kts|go|swift|css|scss|less|dart|php|scala|groovy|gradle)$/i, LANG.code],
  [/\.(py|sh|bash|zsh|ps1|psm1|rb|r|pl|cmake|mk|dockerfile|conf)$/i, LANG.hash],
  [/\.(xml|html|htm|xhtml|svg|xaml|csproj|plist|xsl|vue)$/i, LANG.markup],
  [/\.(ini|cfg|toml|yaml|yml|properties|env|editorconfig|gitignore)$/i, LANG.config],
  [/\.(srt|vtt|ass|ssa|sub)$/i, LANG.subtitle],
];
/** Escolhe a linguagem do realce pela extensão do nome do arquivo. */
export const languageOf = (name: string) => languages.find(([pattern]) => pattern.test(name))?.[1] ?? LANG.plain;
const ALL = 0xffffffff;

export interface TextToolWasm extends WebAssembly.Exports {
  memory: WebAssembly.Memory;
  slt_player_abi(): number;
  slt_player_text_new(bytes: number): number;
  slt_player_text_bytes(handle: number): number;
  slt_player_text_length(handle: number): number;
  slt_player_text_drop(handle: number): void;
  slt_player_text_tool(op: number, text: number, arg: number): number;
}

/** Executa uma ferramenta numa instância do núcleo e devolve `[status][dados]`, ou null se recusada. */
export function runTextTool(engine: TextToolWasm, op: number, text: Uint8Array, arg: Uint8Array): Uint8Array | null {
  const put = (bytes: Uint8Array) => {
    if (!bytes.length) return 0;
    const handle = engine.slt_player_text_new(bytes.length);
    if (!handle) throw new RangeError("Texto grande demais para esta ferramenta.");
    new Uint8Array(engine.memory.buffer, engine.slt_player_text_bytes(handle), bytes.length).set(bytes);
    return handle;
  };
  const textHandle = put(text);
  let argHandle = 0;
  try {
    argHandle = put(arg);
    const output = engine.slt_player_text_tool(op, textHandle, argHandle);
    if (!output) return null;
    try {
      return new Uint8Array(engine.memory.buffer, engine.slt_player_text_bytes(output), engine.slt_player_text_length(output)).slice();
    } finally { engine.slt_player_text_drop(output); }
  } finally {
    if (textHandle) engine.slt_player_text_drop(textHandle);
    if (argHandle) engine.slt_player_text_drop(argHandle);
  }
}

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true });
function u32(value: number) {
  const bytes = new Uint8Array(4);
  new DataView(bytes.buffer).setUint32(0, value, true);
  return bytes;
}
function join(...parts: Uint8Array[]) {
  const out = new Uint8Array(parts.reduce((total, part) => total + part.length, 0));
  let offset = 0;
  for (const part of parts) { out.set(part, offset); offset += part.length; }
  return out;
}
function read(bytes: Uint8Array, index: number) {
  return new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(1 + index * 4, true);
}

export const toolArgs = {
  find: (query: string, flags: number) => join(Uint8Array.of(flags), encoder.encode(query)),
  replace: (query: string, replacement: string, flags: number, only?: number) => {
    const pattern = encoder.encode(query);
    return join(Uint8Array.of(flags), u32(only ?? ALL), u32(pattern.length), pattern, encoder.encode(replacement));
  },
  json: (indent: number) => Uint8Array.of(indent),
  line: (line: number) => u32(Math.max(0, Math.min(ALL, Math.trunc(line)))),
  highlight: (language: number, start: number, end: number) => join(Uint8Array.of(language), u32(start), u32(end)),
  csv: (delimiter: number, first: number, count: number) => join(Uint8Array.of(delimiter), u32(first), u32(count)),
  csvSet: (delimiter: number, row: number, column: number, value: string) => join(Uint8Array.of(delimiter), u32(row), u32(column), encoder.encode(value)),
};

export type FindResult = { status: number; ranges: [number, number][] };
export type ReplaceResult = { status: number; count: number; text?: string };
export type TextStats = { lines: number; words: number; characters: number; bytes: number };
export type JsonResult = { status: number; text?: string; line?: number; column?: number };
export type DiffResult = { status: number; text: string };
export type Token = [start: number, end: number, kind: number];
export type MarkdownRun = { style: number; text: string };
export type MarkdownBlock = { kind: number; level: number; runs: MarkdownRun[] };
export type CsvWindow = { status: number; total: number; columns: number; delimiter: number; rows: string[][] };

/** Lê inteiros e textos de uma resposta `[status][dados]` em sequência. */
class Reader {
  private view: DataView;
  private bytes: Uint8Array;
  offset = 1;
  constructor(bytes: Uint8Array) { this.bytes = bytes; this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength); }
  u8() { return this.bytes[this.offset++]; }
  u32() { const value = this.view.getUint32(this.offset, true); this.offset += 4; return value; }
  text() { const length = this.u32(); const value = decoder.decode(this.bytes.subarray(this.offset, this.offset + length)); this.offset += length; return value; }
}

export const parseTool = {
  subtitles(out: Uint8Array): SubtitleResult {
    if (out[0] !== STATUS.ok) return { status: out[0], cues: [] };
    const view = new DataView(out.buffer, out.byteOffset, out.byteLength);
    const count = view.getUint32(2, true);
    const cues: SubtitleCue[] = [];
    let at = 6;
    for (let i = 0; i < count; i++) {
      const start = Number(view.getBigUint64(at, true));
      const end = Number(view.getBigUint64(at + 8, true));
      const length = view.getUint32(at + 16, true);
      cues.push({ start, end, text: decoder.decode(out.subarray(at + 20, at + 20 + length)) });
      at += 20 + length;
    }
    return { status: out[0], format: out[1], cues };
  },
  find(out: Uint8Array): FindResult {
    if (out[0] === STATUS.invalidPattern) return { status: out[0], ranges: [] };
    const ranges: [number, number][] = [];
    for (let index = 0; index < read(out, 0); ++index) ranges.push([read(out, 1 + index * 2), read(out, 2 + index * 2)]);
    return { status: out[0], ranges };
  },
  replace(out: Uint8Array): ReplaceResult {
    if (out[0] !== STATUS.ok) return { status: out[0], count: 0 };
    return { status: out[0], count: read(out, 0), text: decoder.decode(out.subarray(5)) };
  },
  stats: (out: Uint8Array): TextStats => ({ lines: read(out, 0), words: read(out, 1), characters: read(out, 2), bytes: read(out, 3) }),
  line: (out: Uint8Array) => ({ offset: read(out, 0), line: read(out, 1) }),
  json(out: Uint8Array): JsonResult {
    if (out[0] === STATUS.invalidJson) return { status: out[0], line: read(out, 0), column: read(out, 1) };
    return out[0] === STATUS.ok ? { status: out[0], text: decoder.decode(out.subarray(1)) } : { status: out[0] };
  },
  diff: (out: Uint8Array): DiffResult => ({ status: out[0], text: decoder.decode(out.subarray(1)) }),
  highlight(out: Uint8Array): Token[] {
    const reader = new Reader(out);
    return Array.from({ length: reader.u32() }, (): Token => [reader.u32(), reader.u32(), reader.u8()]);
  },
  markdown(out: Uint8Array): { status: number; blocks: MarkdownBlock[] } {
    const reader = new Reader(out);
    const blocks = Array.from({ length: reader.u32() }, (): MarkdownBlock => {
      const kind = reader.u8();
      const level = reader.u8();
      return { kind, level, runs: Array.from({ length: reader.u32() }, () => ({ style: reader.u8(), text: reader.text() })) };
    });
    return { status: out[0], blocks };
  },
  csv(out: Uint8Array): CsvWindow {
    if (out[0] !== STATUS.ok) return { status: out[0], total: 0, columns: 0, delimiter: 44, rows: [] };
    const reader = new Reader(out);
    const total = reader.u32();
    const columns = reader.u32();
    const delimiter = reader.u8();
    const rows = Array.from({ length: reader.u32() }, () => Array.from({ length: reader.u32() }, () => reader.text()));
    return { status: out[0], total, columns, delimiter, rows };
  },
  edited: (out: Uint8Array) => out[0] === STATUS.ok ? { status: out[0], text: decoder.decode(out.subarray(1)) } : { status: out[0] },
};

type Pending = { resolve(bytes: Uint8Array): void; reject(error: Error): void; timer: ReturnType<typeof setTimeout> };
let worker: Worker | undefined;
let counter = 0;
const pending = new Map<number, Pending>();

function stop(message: string) {
  worker?.terminate();
  worker = undefined;
  for (const { reject, timer } of pending.values()) { clearTimeout(timer); reject(new Error(message)); }
  pending.clear();
}

/** Executa uma ferramenta no worker. Se passar do prazo, o worker é encerrado e recriado no próximo uso. */
export function textTool(op: number, text: string | Uint8Array, arg: Uint8Array = new Uint8Array(), timeout = 15_000): Promise<Uint8Array> {
  if (!worker) {
    worker = new Worker(new URL("../../workers/player-text.ts", import.meta.url), { type: "module" });
    worker.onmessage = ({ data }: MessageEvent<{ id: number; result?: Uint8Array | null; error?: boolean }>) => {
      const request = pending.get(data.id);
      if (!request) return;
      pending.delete(data.id);
      clearTimeout(request.timer);
      if (data.result) request.resolve(data.result);
      else request.reject(new Error(data.error ? "As ferramentas de texto não estão disponíveis." : "A ferramenta recusou este texto."));
    };
    worker.onerror = () => stop("As ferramentas de texto não estão disponíveis.");
  }
  const id = ++counter;
  const active = worker;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => stop("A operação de texto demorou demais e foi interrompida."), timeout);
    pending.set(id, { resolve, reject, timer });
    active.postMessage({ id, op, text, arg });
  });
}

export const textTools = {
  find: async (text: string, query: string, flags: number) => parseTool.find(await textTool(TEXT_OP.find, text, toolArgs.find(query, flags))),
  replace: async (text: string, query: string, replacement: string, flags: number, only?: number) =>
    parseTool.replace(await textTool(TEXT_OP.replace, text, toolArgs.replace(query, replacement, flags, only))),
  stats: async (text: string) => parseTool.stats(await textTool(TEXT_OP.stats, text)),
  line: async (text: string, line: number) => parseTool.line(await textTool(TEXT_OP.line, text, toolArgs.line(line))),
  json: async (text: string, indent: number) => parseTool.json(await textTool(TEXT_OP.json, text, toolArgs.json(indent))),
  diff: async (before: string, after: string) => parseTool.diff(await textTool(TEXT_OP.diff, after, encoder.encode(before))),
  highlight: async (text: string, language: number, start: number, end: number) =>
    parseTool.highlight(await textTool(TEXT_OP.highlight, text, toolArgs.highlight(language, start, end))),
  markdown: async (text: string) => parseTool.markdown(await textTool(TEXT_OP.markdown, text)),
  csv: async (text: string, delimiter: number, first: number, count: number) => parseTool.csv(await textTool(TEXT_OP.csv, text, toolArgs.csv(delimiter, first, count))),
  csvSet: async (text: string, delimiter: number, row: number, column: number, value: string) =>
    parseTool.edited(await textTool(TEXT_OP.csvSet, text, toolArgs.csvSet(delimiter, row, column, value))),
  /** Decodifica bytes numa codificação legada; `exact` diz se salvar devolve os mesmos bytes. */
  async decode(bytes: Uint8Array, encoding: number) {
    const out = await textTool(TEXT_OP.decode, bytes, Uint8Array.of(encoding));
    return out[0] === STATUS.ok ? { status: out[0], exact: out[1] === 1, text: decoder.decode(out.subarray(2)) } : { status: out[0], exact: false };
  },
  async encode(text: string, encoding: number) {
    const out = await textTool(TEXT_OP.encode, text, Uint8Array.of(encoding));
    return out[0] === STATUS.ok ? out.slice(1) : null;
  },
  /** Lê SRT, WebVTT, ASS/SSA ou TTML; `encoding` 0 aceita UTF-8 e UTF-16 com BOM. Tempos em microssegundos. */
  async subtitles(bytes: Uint8Array, encoding = 0) {
    const out = await textTool(TEXT_OP.subtitles, bytes, Uint8Array.of(encoding));
    return parseTool.subtitles(out);
  },
  /** Escreve as legendas em SRT, WebVTT ou ASS; null quando o formato não representa o texto. */
  async writeSubtitles(cues: readonly SubtitleCue[], format: number) {
    const out = await textTool(TEXT_OP.writeSubtitles, subtitleBlob(cues), Uint8Array.of(format));
    return out[0] === STATUS.ok ? decoder.decode(out.subarray(1)) : null;
  },
};

export type SubtitleCue = { start: number; end: number; text: string };
export type SubtitleResult = { status: number; format?: number; cues: SubtitleCue[] };

export function subtitleBlob(cues: readonly SubtitleCue[]) {
  const parts: Uint8Array[] = [u32(cues.length)];
  for (const cue of cues) {
    const times = new DataView(new ArrayBuffer(16));
    times.setBigUint64(0, BigInt(Math.max(0, Math.round(cue.start))), true);
    times.setBigUint64(8, BigInt(Math.max(0, Math.round(cue.end))), true);
    const text = encoder.encode(cue.text);
    parts.push(new Uint8Array(times.buffer), u32(text.length), text);
  }
  return join(...parts);
}
