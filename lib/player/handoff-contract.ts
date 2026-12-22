export const PLAYER_HANDOFF_SCHEMA = "slt.player.handoff.v1";
export const MAX_HANDOFF_BYTES = 32 * 1024;
export const MAX_HANDOFF_TTL_MS = 24 * 60 * 60 * 1000;
const MAX_SAFE = Number.MAX_SAFE_INTEGER;

export type PlayerHandoffTarget = "player" | "converter" | "image-editor" | "video-studio" | "music-studio";
export type PlayerHandoff = {
  schema: typeof PLAYER_HANDOFF_SCHEMA;
  handoff_id: string;
  asset_id: string;
  source_kind: "local-token" | "browser-file" | "content-uri" | "windows-file";
  media_kind: "audio" | "video" | "image" | "document" | "text";
  target: PlayerHandoffTarget;
  position_us: number;
  selection?: { start_us: number; end_us: number } | null;
  tracks: Partial<Record<"audio" | "video" | "subtitle", string>>;
  preview_settings: { tempo: number; pitch_semitones: number; pitch_mode: "preserve" | "follow" | "independent" };
  apply_preview_settings: boolean;
  subtitle_asset_ids: string[];
  return_session_id: string;
  expires_at_ms: number;
};
export type HandoffState = "active" | "consumed" | "revoked";
export type HandoffResponse = { handoff: PlayerHandoff; state: HandoffState } | { error: { code: string } };

export class PlayerHandoffError extends Error {
  public readonly code: string;
  constructor(code: string) { super(code); this.name = "PlayerHandoffError"; this.code = code; }
}

function validId(value: unknown): value is string {
  return typeof value === "string" && /^[A-Za-z0-9_-]{8,96}$/.test(value);
}
function safeInteger(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= MAX_SAFE;
}
function finite(value: unknown): value is number { return typeof value === "number" && Number.isFinite(value); }
function own(value: object, key: string) { return Object.hasOwn(value, key); }
function exactKeys(value: Record<string, unknown>, allowed: readonly string[], required: readonly string[] = allowed) {
  const keys = Object.keys(value);
  return keys.every((key) => allowed.includes(key)) && required.every((key) => own(value, key));
}

export function validatePlayerHandoff(input: unknown, nowMs: number): PlayerHandoff {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new PlayerHandoffError("InvalidHandoff");
  const value = input as Record<string, unknown>;
  const fields = ["schema", "handoff_id", "asset_id", "source_kind", "media_kind", "target", "position_us", "selection", "tracks", "preview_settings", "apply_preview_settings", "subtitle_asset_ids", "return_session_id", "expires_at_ms"] as const;
  if (!exactKeys(value, fields, fields.filter((key) => key !== "selection")) || value.schema !== PLAYER_HANDOFF_SCHEMA ||
      !validId(value.handoff_id) || !validId(value.asset_id) || !validId(value.return_session_id) ||
      !["local-token", "browser-file", "content-uri", "windows-file"].includes(String(value.source_kind)) ||
      !["audio", "video", "image", "document", "text"].includes(String(value.media_kind)) ||
      !["player", "converter", "image-editor", "video-studio", "music-studio"].includes(String(value.target)) ||
      !safeInteger(value.position_us) || typeof value.apply_preview_settings !== "boolean" ||
      !value.tracks || typeof value.tracks !== "object" || Array.isArray(value.tracks) ||
      Object.keys(value.tracks).length > 8 || Object.entries(value.tracks).some(([key, id]) => !["audio", "video", "subtitle"].includes(key) || !validId(id)) ||
      !Array.isArray(value.subtitle_asset_ids) || value.subtitle_asset_ids.length > 8 || value.subtitle_asset_ids.some((id) => !validId(id))) {
    throw new PlayerHandoffError("InvalidHandoff");
  }
  if (value.selection !== undefined && value.selection !== null) {
    if (!value.selection || typeof value.selection !== "object" || Array.isArray(value.selection)) throw new PlayerHandoffError("InvalidHandoff");
    const selection = value.selection as Record<string, unknown>;
    if (!exactKeys(selection, ["start_us", "end_us"]) || !safeInteger(selection.start_us) || !safeInteger(selection.end_us) || selection.start_us >= selection.end_us) {
      throw new PlayerHandoffError("InvalidHandoff");
    }
  }
  if (!value.preview_settings || typeof value.preview_settings !== "object" || Array.isArray(value.preview_settings)) throw new PlayerHandoffError("InvalidHandoff");
  const preview = value.preview_settings as Record<string, unknown>;
  if (!exactKeys(preview, ["tempo", "pitch_semitones", "pitch_mode"]) || !finite(preview.tempo) || preview.tempo < 0.25 || preview.tempo > 4 ||
      !finite(preview.pitch_semitones) || preview.pitch_semitones < -12 || preview.pitch_semitones > 12 || !["preserve", "follow", "independent"].includes(String(preview.pitch_mode))) {
    throw new PlayerHandoffError("InvalidHandoff");
  }
  if (!safeInteger(value.expires_at_ms) || !safeInteger(nowMs) || value.expires_at_ms <= nowMs || value.expires_at_ms > nowMs + MAX_HANDOFF_TTL_MS) {
    throw new PlayerHandoffError("HandoffExpired");
  }
  return structuredClone(value) as unknown as PlayerHandoff;
}

export function parsePlayerHandoff(json: string | Uint8Array, nowMs: number): PlayerHandoff {
  const bytes = typeof json === "string" ? new TextEncoder().encode(json) : json;
  if (!bytes.length || bytes.length > MAX_HANDOFF_BYTES) throw new PlayerHandoffError("ResourceLimit");
  try { return validatePlayerHandoff(JSON.parse(typeof json === "string" ? json : new TextDecoder().decode(bytes)), nowMs); }
  catch (error) { if (error instanceof PlayerHandoffError) throw error; throw new PlayerHandoffError("InvalidHandoff"); }
}

function canonical(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(canonical).join(",")}]`;
  if (value && typeof value === "object") return `{${Object.entries(value as Record<string, unknown>).sort(([a], [b]) => a.localeCompare(b)).map(([key, item]) => `${JSON.stringify(key)}:${canonical(item)}`).join(",")}}`;
  return JSON.stringify(value) ?? "null";
}

export class PlayerHandoffRegistry {
  #leases = new Map<string, { handoff: PlayerHandoff; original: string; state: HandoffState; consumedBy?: PlayerHandoffTarget }>();
  static error(code: string): HandoffResponse { return { error: { code } }; }
  #state(lease: { handoff: PlayerHandoff; state: HandoffState }, nowMs: number): HandoffState {
    if (lease.state === "revoked") throw new PlayerHandoffError("HandoffRevoked");
    if (lease.handoff.expires_at_ms <= nowMs) throw new PlayerHandoffError("HandoffExpired");
    return lease.state;
  }
  offer(input: unknown, nowMs: number): HandoffResponse {
    let handoff: PlayerHandoff;
    try { handoff = typeof input === "string" || input instanceof Uint8Array ? parsePlayerHandoff(input, nowMs) : validatePlayerHandoff(input, nowMs); }
    catch (error) { return PlayerHandoffRegistry.error(error instanceof PlayerHandoffError ? error.code : "InvalidHandoff"); }
    const original = canonical(handoff);
    const existing = this.#leases.get(handoff.handoff_id);
    if (existing) {
      if (existing.original !== original) return PlayerHandoffRegistry.error("IdempotencyConflict");
      try { return { handoff: structuredClone(existing.handoff), state: this.#state(existing, nowMs) }; }
      catch (error) { return PlayerHandoffRegistry.error((error as PlayerHandoffError).code); }
    }
    if (this.#leases.size >= 128) {
      for (const [id, lease] of this.#leases) if (lease.handoff.expires_at_ms <= nowMs || lease.state === "revoked") this.#leases.delete(id);
    }
    if (this.#leases.size >= 128) return PlayerHandoffRegistry.error("ResourceLimit");
    this.#leases.set(handoff.handoff_id, { handoff, original, state: "active" });
    return { handoff: structuredClone(handoff), state: "active" };
  }
  take(id: string, target: PlayerHandoffTarget, nowMs: number): HandoffResponse {
    const lease = this.#leases.get(id);
    if (!lease) return PlayerHandoffRegistry.error("InvalidHandoff");
    try { this.#state(lease, nowMs); } catch (error) { return PlayerHandoffRegistry.error((error as PlayerHandoffError).code); }
    if (lease.state === "consumed" && lease.consumedBy !== target) return PlayerHandoffRegistry.error("PermissionDenied");
    if (lease.state === "active" && lease.handoff.target !== target) return PlayerHandoffRegistry.error("PermissionDenied");
    lease.state = "consumed";
    lease.consumedBy = target;
    return { handoff: structuredClone(lease.handoff), state: "consumed" };
  }
  revoke(id: string, nowMs: number): HandoffResponse {
    const lease = this.#leases.get(id);
    if (!lease) return PlayerHandoffRegistry.error("InvalidHandoff");
    if (lease.handoff.expires_at_ms <= nowMs) return PlayerHandoffRegistry.error("HandoffExpired");
    lease.state = "revoked";
    return { handoff: structuredClone(lease.handoff), state: "revoked" };
  }
}
