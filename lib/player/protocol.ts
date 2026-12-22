import { MAX_PROTOCOL_BYTES, MAX_PROBE, playerEngine, type PlayerWasm } from "./native.ts";

export const PLAYER_PROTOCOL = "slt.player.v1";
export type PlayerCommand = {
  schema: typeof PLAYER_PROTOCOL;
  request_id: string;
  session_id: string;
  generation: number;
  command: string;
  payload: Record<string, unknown>;
};
export type PlayerResponse = {
  schema: typeof PLAYER_PROTOCOL;
  request_id: string;
  session_id: string;
  generation: number;
  event: string;
  payload: unknown;
  error?: { code: string; message: string; recovery: string; diagnostic: string };
};
export type Platform = "windows" | "android" | "web" | "plugin";
export type Backend = "system" | "media-foundation" | "media-codec" | "html-media" | "webcodecs" | "native";

const platformIds: Record<Platform, number> = { windows: 1, android: 2, web: 3, plugin: 4 };
const backendIds: Record<Backend, number> = { system: 1, "media-foundation": 2, "media-codec": 3, "html-media": 4, webcodecs: 5, native: 6 };
const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true });

function responseJson<T = unknown>(engine: PlayerWasm, handle: number): T {
  if (!handle) throw new Error("O núcleo recusou o comando do Player.");
  try {
    const bytes = new Uint8Array(engine.memory.buffer, engine.slt_player_proto_response_bytes(handle), engine.slt_player_proto_response_length(handle));
    return JSON.parse(decoder.decode(bytes)) as T;
  } finally { engine.slt_player_proto_response_drop(handle); }
}

export class PlayerProtocol {
  private readonly engine: PlayerWasm;
  private handle: number;

  private constructor(engine: PlayerWasm, handle: number) {
    this.engine = engine;
    this.handle = handle;
  }

  static async create() {
    const engine = await playerEngine();
    const handle = engine.slt_player_proto_new();
    if (!handle) throw new Error("Não foi possível criar a sessão do Player.");
    return new PlayerProtocol(engine, handle);
  }

  execute(request: PlayerCommand): PlayerResponse {
    if (this.handle === 0) throw new Error("A sessão do Player está fechada.");
    const input = encoder.encode(JSON.stringify(request));
    if (input.length > MAX_PROTOCOL_BYTES || input.length > MAX_PROBE) throw new Error("O comando excede 64 KiB.");
    const address = this.engine.slt_player_alloc(input.length);
    if (!address) throw new Error("Sem memória para o comando do Player.");
    try {
      new Uint8Array(this.engine.memory.buffer, address, input.length).set(input);
      return responseJson(this.engine, this.engine.slt_player_proto_request(this.handle, address, input.length));
    } finally { this.engine.slt_player_free(address, input.length); }
  }

  close() {
    if (this.handle) this.engine.slt_player_proto_drop(this.handle);
    this.handle = 0;
  }
}

export async function playerCapabilities<T = unknown>(platform: Platform, backend: Backend): Promise<T> {
  const engine = await playerEngine();
  return responseJson<T>(engine, engine.slt_player_proto_capabilities(platformIds[platform], backendIds[backend]));
}

export async function validateHandoffWasm(input: string | Uint8Array | Record<string, unknown>, nowMs: number) {
  const engine = await playerEngine();
  const bytes = input instanceof Uint8Array
    ? input
    : encoder.encode(typeof input === "string" ? input : JSON.stringify(input));
  if (!bytes.length || bytes.length > 32 * 1024) return { error: { code: "ResourceLimit" } };
  const address = engine.slt_player_alloc(bytes.length);
  if (!address) return { error: { code: "ResourceLimit" } };
  try {
    new Uint8Array(engine.memory.buffer, address, bytes.length).set(bytes);
    return responseJson<Record<string, unknown>>(engine, engine.slt_player_handoff_validate(address, bytes.length, BigInt(nowMs)));
  } finally { engine.slt_player_free(address, bytes.length); }
}

export function protocolRequest(sessionId: string, generation: number, command: string, payload: Record<string, unknown> = {}, requestId = crypto.randomUUID()): PlayerCommand {
  return { schema: PLAYER_PROTOCOL, request_id: requestId, session_id: sessionId, generation, command, payload };
}
