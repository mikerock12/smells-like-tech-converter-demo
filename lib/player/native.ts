export const MAX_PROBE = 65536;
export const MAX_PROTOCOL_BYTES = 64 * 1024;
export const MAX_REMOTE_BYTES = 64 * 1024 * 1024;
export const WASM = "/motores/player/slt_player.wasm";

export interface PlayerWasm extends WebAssembly.Exports {
  memory: WebAssembly.Memory;
  slt_player_abi(): number;
  slt_player_alloc(bytes: number): number;
  slt_player_free(address: number, bytes: number): void;
  slt_player_probe(address: number, length: number, complete: number): number;
  slt_player_session_new(): number;
  slt_player_session_command(handle: number, operation: number, generation: number, value: bigint): bigint;
  slt_player_session_drop(handle: number): void;
  slt_player_dsp_tag_gain(buffer: number, length: number): number;
  slt_player_dsp_fade(buffer: number, frames: number, channels: number, position: number, step: number,
    duration: number, fadeIn: number, fadeOut: number): void;
  slt_player_dsp_mixdown(buffer: number, frames: number, channels: number, center: number, lfe: number): number;
  slt_player_dsp_pcm_new(inputRate: number, outputRate: number, channels: number, speed: number, mode: number, semitones: number): number;
  slt_player_proto_new(): number;
  slt_player_proto_request(handle: number, address: number, length: number): number;
  slt_player_proto_response_bytes(response: number): number;
  slt_player_proto_response_length(response: number): number;
  slt_player_proto_response_drop(response: number): void;
  slt_player_proto_capabilities(platform: number, backend: number): number;
  slt_player_proto_drop(handle: number): void;
  slt_player_handoff_validate(address: number, length: number, nowMs: bigint): number;
  slt_player_tempo_new(rate: number, channels: number, speed: number, mode: number, semitones: number): number;
  slt_player_tempo_input(handle: number): number;
  slt_player_tempo_output(handle: number): number;
  slt_player_tempo_push(handle: number, frames: number): number;
  slt_player_tempo_finish(handle: number): void;
  slt_player_tempo_read(handle: number): number;
  slt_player_tempo_drop(handle: number): void;
  slt_player_av_chapters(input: number, matroska: number): number;
  slt_player_text_new(bytes: number): number;
  slt_player_text_bytes(handle: number): number;
  slt_player_text_length(handle: number): number;
  slt_player_text_drop(handle: number): void;
  slt_player_legacy_decode(encoding: number, input: number): number;
  slt_player_legacy_encode(encoding: number, input: number): number;
}

let loading: Promise<WebAssembly.Module> | undefined;
export function playerModule() {
  return loading ??= (async () => {
    let response: Response | undefined;
    try { response = await fetch(WASM); }
    catch { /* a página instalada pode ter o binário mesmo sem transporte */ }
    if (!response?.ok && typeof caches !== "undefined") {
      response = await caches.match(WASM).catch(() => undefined);
    }
    if (!response?.ok) throw new Error("O núcleo do SLT Player não está disponível.");
    return WebAssembly.compile(await response.arrayBuffer());
  })().catch((error: unknown) => {
    loading = undefined;
    throw error;
  });
}

let instance: Promise<PlayerWasm> | undefined;
export function playerEngine() {
  return instance ??= playerModule().then(async (module) => {
    const { exports } = await WebAssembly.instantiate(module);
    const engine = exports as PlayerWasm;
    if (engine.slt_player_abi() !== 1) throw new Error("Versão incompatível do núcleo do SLT Player.");
    return engine;
  }).catch((error: unknown) => { instance = undefined; throw error; });
}

export async function readAudioTagGain(file: Blob) {
  const bytes = new Uint8Array(await file.slice(0, 1024 * 1024).arrayBuffer());
  if (!bytes.length) return 0;
  const engine = await playerEngine();
  const address = engine.slt_player_alloc(bytes.length);
  if (!address) return 0;
  try {
    new Uint8Array(engine.memory.buffer, address, bytes.length).set(bytes);
    const db = engine.slt_player_dsp_tag_gain(address, bytes.length);
    return Number.isFinite(db) ? db : 0;
  } finally { engine.slt_player_free(address, bytes.length); }
}

export async function probe(file: Blob): Promise<number> {
  const bytes = new Uint8Array(await file.slice(0, MAX_PROBE).arrayBuffer());
  if (bytes.length === 0) return 0;
  const engine = await playerEngine();
  const address = engine.slt_player_alloc(bytes.length);
  if (!address) throw new Error("Sem memória para identificar o arquivo.");
  try {
    new Uint8Array(engine.memory.buffer, address, bytes.length).set(bytes);
    return engine.slt_player_probe(address, bytes.length, Number(file.size === bytes.length));
  } finally {
    engine.slt_player_free(address, bytes.length);
  }
}

export const imageMime: Record<number, string> = {
  0x301: "image/jpeg", 0x302: "image/png", 0x303: "image/webp", 0x304: "image/gif", 0x305: "image/jxl",
  0x306: "image/avif", 0x307: "image/heif", 0x308: "image/tiff", 0x309: "image/bmp", 0x30a: "image/x-icon",
  0x30b: "image/svg+xml", 0x30c: "image/vnd.adobe.photoshop", 0x30d: "image/x-exr", 0x30e: "image/vnd.radiance", 0x30f: "image/vnd-ms.dds",
};

/** Codificações legadas escolhidas pelo usuário, com os mesmos IDs do núcleo Rust. */
/** Codificações legadas escolhidas pelo usuário. IDs 1–3 usam o núcleo base; 10 em diante, o worker de texto. */
export const legacyEncodings = [
  { id: 1, label: "Windows-1252" },
  { id: 2, label: "ISO-8859-1" },
  { id: 3, label: "ISO-8859-15" },
  { id: 20, label: "Windows-1250" },
  { id: 19, label: "Windows-1251" },
  { id: 21, label: "Windows-1253" },
  { id: 22, label: "Windows-1254" },
  { id: 23, label: "Windows-1255" },
  { id: 24, label: "Windows-1256" },
  { id: 25, label: "Windows-1257" },
  { id: 26, label: "Windows-1258" },
  { id: 27, label: "Windows-874" },
  { id: 28, label: "ISO-8859-2" },
  { id: 29, label: "ISO-8859-5" },
  { id: 30, label: "ISO-8859-7" },
  { id: 17, label: "KOI8-R" },
  { id: 18, label: "KOI8-U" },
  { id: 31, label: "IBM866" },
  { id: 32, label: "Mac Roman" },
  { id: 10, label: "Shift_JIS" },
  { id: 11, label: "EUC-JP" },
  { id: 12, label: "ISO-2022-JP" },
  { id: 13, label: "GBK" },
  { id: 14, label: "GB18030" },
  { id: 15, label: "Big5" },
  { id: 16, label: "EUC-KR" },
] as const;

/** Passa bytes por uma transformação de texto do núcleo e devolve o resultado, ou null se ela recusar. */
export async function legacyTransform(direction: "decode" | "encode", encoding: number, input: Uint8Array): Promise<Uint8Array | null> {
  if (input.length === 0) return new Uint8Array();
  const engine = await playerEngine();
  const handle = engine.slt_player_text_new(input.length);
  if (!handle) return null;
  try {
    new Uint8Array(engine.memory.buffer, engine.slt_player_text_bytes(handle), input.length).set(input);
    const output = direction === "decode"
      ? engine.slt_player_legacy_decode(encoding, handle)
      : engine.slt_player_legacy_encode(encoding, handle);
    if (!output) return null;
    try {
      return new Uint8Array(engine.memory.buffer, engine.slt_player_text_bytes(output), engine.slt_player_text_length(output)).slice();
    } finally { engine.slt_player_text_drop(output); }
  } finally { engine.slt_player_text_drop(handle); }
}
