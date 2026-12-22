import { MAX_SUBTITLE_BYTES } from "./subtitles.ts";
import { PlayerHandoffRegistry, type PlayerHandoff, type PlayerHandoffTarget } from "./handoff-contract.ts";

type Target = PlayerHandoffTarget;
export type PlayerRange = { startUs: number; endUs: number };
export type PlayerTransfer = {
  file: File;
  kind?: "audio" | "video" | "image";
  range?: PlayerRange;
  parameters?: Readonly<Record<string, string | number | boolean>>;
  handoff: PlayerHandoff;
};
const leases = new PlayerHandoffRegistry();
let pending: { id: string; target: Target; transfer: PlayerTransfer } | undefined;
type PausedSession = { files: readonly File[]; active: File; position: number; expires: number; awaitingSubtitle: boolean; subtitle?: File; tracks?: Record<string, string> };
let paused: PausedSession | undefined;

/** Same-tab lease: só o File já autorizado pela pessoa, nunca caminho, URL ou base64. */
export function offerPlayerFile(
  target: Target,
  file: File,
  media: Omit<PlayerTransfer, "file" | "handoff"> & {
    returnSessionId?: string;
    tracks?: Partial<Record<"audio" | "video" | "subtitle", string>>;
    positionUs?: number;
    previewSettings?: PlayerHandoff["preview_settings"];
  } = {},
) {
  const { range, kind, parameters, returnSessionId, tracks, positionUs, previewSettings } = media;
  const valid = range && Number.isSafeInteger(range.startUs) && Number.isSafeInteger(range.endUs) &&
    range.startUs >= 0 && range.endUs > range.startUs;
  const now = Date.now();
  const safeTracks: Partial<Record<"audio" | "video" | "subtitle", string>> = {};
  if (tracks) {
    for (const key of ["audio", "video", "subtitle"] as const) {
      const value = tracks[key];
      if (typeof value === "string" && /^[A-Za-z0-9_-]{8,96}$/.test(value)) safeTracks[key] = value;
    }
  }
  const handoff: PlayerHandoff = {
    schema: "slt.player.handoff.v1",
    handoff_id: `handoff-${crypto.randomUUID()}`,
    asset_id: `asset-${crypto.randomUUID()}`,
    source_kind: "browser-file",
    media_kind: kind ?? (/\.(txt|md|json|csv|srt|vtt|ass|ssa|ttml)$/i.test(file.name) ? "text" : "document"),
    target,
    position_us: Math.max(0, Math.round(positionUs ?? (valid ? range.startUs : 0))),
    selection: valid ? { start_us: range.startUs, end_us: range.endUs } : undefined,
    tracks: safeTracks,
    preview_settings: previewSettings ?? { tempo: 1, pitch_semitones: 0, pitch_mode: "preserve" },
    apply_preview_settings: false,
    subtitle_asset_ids: [],
    return_session_id: returnSessionId ?? `session-${crypto.randomUUID()}`,
    expires_at_ms: now + 60_000,
  };
  const response = leases.offer(handoff, now);
  if ("error" in response) throw new Error(response.error.code);
  pending = { id: handoff.handoff_id, target, transfer: { file, kind, range: valid ? { ...range } : undefined, parameters, handoff } };
  const lease = pending;
  if (typeof window !== "undefined") setTimeout(() => { if (pending === lease) pending = undefined; }, 60_000);
  return handoff.handoff_id;
}

export function takePlayerTransfer(target: Target) {
  if (!pending || pending.target !== target) return;
  const response = leases.take(pending.id, target, Date.now());
  if ("error" in response) {
    if (response.error.code !== "PermissionDenied") pending = undefined;
    return;
  }
  const { transfer } = pending;
  pending = undefined;
  return transfer;
}

export function revokePlayerHandoff() {
  if (!pending) return false;
  const response = leases.revoke(pending.id, Date.now());
  pending = undefined;
  return !("error" in response);
}

export function takePlayerFile(target: Target) { return takePlayerTransfer(target)?.file; }

export function rangeWithinMedia(range: PlayerRange | undefined, duration: number, scale = 1_000_000) {
  const last = Math.round(duration * scale);
  if (!range || !Number.isSafeInteger(last) || last <= 0) return;
  const from = Math.round(range.startUs * scale / 1_000_000);
  const to = Math.min(last, Math.round(range.endUs * scale / 1_000_000));
  return from >= 0 && from < to ? { from, to } : undefined;
}
export function rememberPlayerSession(files: readonly File[], active: File, position: number, awaitingSubtitle = false, tracks?: Record<string, string>) {
  const ttl = (awaitingSubtitle ? 60 : 5) * 60_000;
  const session = { files: files.includes(active) ? files : [...files.slice(-199), active], active, position, expires: Date.now() + ttl, awaitingSubtitle, tracks };
  paused = session;
  if (typeof window !== "undefined") setTimeout(() => { if (paused === session) paused = undefined; }, ttl);
}

export function canReturnPlayerSubtitle(original?: File) {
  return paused?.awaitingSubtitle === true && paused.expires > Date.now() && paused.active === original;
}

export function returnPlayerSubtitle(file: File, original?: File) {
  if (!paused || !canReturnPlayerSubtitle(original) ||
      !/\.(srt|vtt|ass|ssa|ttml|dfxp)$/i.test(file.name) || !file.size || file.size > MAX_SUBTITLE_BYTES) return false;
  paused.subtitle = file;
  paused.awaitingSubtitle = false;
  return true;
}

export function resumePlayerSession() {
  const session = paused;
  paused = undefined;
  return session && session.expires > Date.now() ? session : undefined;
}
