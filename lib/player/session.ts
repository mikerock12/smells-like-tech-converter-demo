export type PlayerCloudSettingRecord = {
  key: string;
  scope: "global" | "module" | "project";
  moduleId?: string | null;
  projectId?: string | null;
  value: unknown;
  tombstone: boolean;
};

export const PLAYER_SESSION_SCHEMA = "slt.player.session.v1";
export const PLAYER_SESSION_STORAGE_KEY = "slt.player.session.v1";
export const PLAYER_CLOUD_MODULE_ID = "player";
export const PLAYER_CLOUD_KEYS = {
  preferences: "player.preferences",
  playlists: "player.playlists",
  session: "player.session",
} as const;

export type PlayerMediaKind = "audio" | "video" | "image" | "document" | "text" | "unknown";

export type PlayerPreferences = {
  volume: number;
  tempo: number;
  pitchSemitones: number;
  pitchMode: "preserve" | "follow" | "independent";
  repeat: boolean;
  shuffle: boolean;
};

export type PlayerQueueDescriptor = {
  label: string;
  mediaKind: PlayerMediaKind;
  durationUs?: number;
};

export type PlayerPlaylist = {
  id: string;
  name: string;
  items: PlayerQueueDescriptor[];
  updatedAtMs: number;
};

export type PlayerSessionTracks = Partial<Record<"audio" | "video" | "subtitle", string>>;

export type PlayerSessionDescriptor = {
  activeIndex: number;
  positionUs: number;
  tracks: PlayerSessionTracks;
  selection?: { startUs: number; endUs: number } | null;
  queue: PlayerQueueDescriptor[];
  updatedAtMs: number;
};

export type PlayerLocalState = {
  schema: typeof PLAYER_SESSION_SCHEMA;
  cloudBackupEnabled: boolean;
  preferences: PlayerPreferences;
  playlists: PlayerPlaylist[];
  session: PlayerSessionDescriptor;
};

export interface PlayerCloudSettingsPort {
  setSyncableSetting(
    key: string,
    value: unknown,
    options?: { scope?: "global" | "module" | "project"; moduleId?: string | null; projectId?: string | null; tombstone?: boolean },
  ): Promise<PlayerCloudSettingRecord>;
  getSyncableSetting(
    key: string,
    options?: { scope?: "global" | "module" | "project"; moduleId?: string | null; projectId?: string | null },
  ): Promise<PlayerCloudSettingRecord | undefined>;
}

const VALID_ID = /^[A-Za-z0-9_-]{1,96}$/;
const VALID_MEDIA_KINDS = new Set<PlayerMediaKind>(["audio", "video", "image", "document", "text", "unknown"]);
const FORBIDDEN_URI_OR_PATH = /(?:[a-z][a-z0-9+.-]*:\/\/|^[a-zA-Z]:[\\/]|^\\\\|^\/(?:Users|home|storage|data|sdcard|mnt|var|tmp|etc)\/|^data:)/i;
const FORBIDDEN_MODEL_EXT = /\.(?:gguf|onnx|safetensors|bin|ckpt|pt|pth)$/i;

export function defaultPlayerPreferences(): PlayerPreferences {
  return { volume: 1, tempo: 1, pitchSemitones: 0, pitchMode: "preserve", repeat: false, shuffle: false };
}

export function defaultPlayerSession(): PlayerSessionDescriptor {
  return { activeIndex: 0, positionUs: 0, tracks: {}, selection: null, queue: [], updatedAtMs: 0 };
}

export function defaultPlayerState(): PlayerLocalState {
  return {
    schema: PLAYER_SESSION_SCHEMA,
    cloudBackupEnabled: false,
    preferences: defaultPlayerPreferences(),
    playlists: [],
    session: defaultPlayerSession(),
  };
}

/** Mantém apenas um rótulo seguro de exibição, sem diretórios, URIs ou modelos. */
export function sanitizeDescriptorLabel(raw: unknown): string {
  if (typeof raw !== "string") return "item";
  const trimmed = raw.trim();
  if (!trimmed) return "item";
  const withoutScheme = trimmed.replace(/^[a-z][a-z0-9+.-]*:\/\/[^/]*\/?/i, "");
  const base = withoutScheme.split(/[\\/]/).filter(Boolean).pop() ?? "item";
  const clean = Array.from(base)
    .filter((ch) => {
      const code = ch.charCodeAt(0);
      return code >= 32 && code !== 127;
    })
    .join("")
    .slice(0, 120)
    .trim();
  if (!clean || FORBIDDEN_URI_OR_PATH.test(clean) || FORBIDDEN_MODEL_EXT.test(clean)) return "item";
  return clean;
}

function sanitizeTracks(raw: unknown): PlayerSessionTracks {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
  const source = raw as Record<string, unknown>;
  const out: PlayerSessionTracks = {};
  for (const key of ["audio", "video", "subtitle"] as const) {
    const val = source[key];
    if (typeof val === "string" && VALID_ID.test(val) && !FORBIDDEN_URI_OR_PATH.test(val)) out[key] = val;
  }
  return out;
}

function sanitizeSelection(raw: unknown): { startUs: number; endUs: number } | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const startUs = typeof obj.startUs === "number" && Number.isFinite(obj.startUs) ? Math.max(0, Math.round(obj.startUs)) : -1;
  const endUs = typeof obj.endUs === "number" && Number.isFinite(obj.endUs) ? Math.max(0, Math.round(obj.endUs)) : -1;
  return startUs >= 0 && endUs > startUs ? { startUs, endUs } : null;
}

function sanitizeQueueItem(raw: unknown): PlayerQueueDescriptor | undefined {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return undefined;
  const obj = raw as Record<string, unknown>;
  const label = sanitizeDescriptorLabel(obj.label ?? obj.name);
  const rawKind = String(obj.mediaKind ?? "unknown") as PlayerMediaKind;
  const mediaKind: PlayerMediaKind = VALID_MEDIA_KINDS.has(rawKind) ? rawKind : "unknown";
  const durationUs = typeof obj.durationUs === "number" && Number.isFinite(obj.durationUs) && obj.durationUs >= 0
    ? Math.round(obj.durationUs)
    : undefined;
  return durationUs !== undefined ? { label, mediaKind, durationUs } : { label, mediaKind };
}

export function sanitizePreferences(raw: unknown): PlayerPreferences {
  const base = defaultPlayerPreferences();
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return base;
  const obj = raw as Record<string, unknown>;
  const volume = typeof obj.volume === "number" && Number.isFinite(obj.volume) ? Math.min(1, Math.max(0, obj.volume)) : base.volume;
  const tempo = typeof obj.tempo === "number" && Number.isFinite(obj.tempo) ? Math.min(4, Math.max(0.25, obj.tempo)) : base.tempo;
  const pitchSemitones = typeof obj.pitchSemitones === "number" && Number.isFinite(obj.pitchSemitones)
    ? Math.min(12, Math.max(-12, obj.pitchSemitones))
    : base.pitchSemitones;
  const pitchMode = obj.pitchMode === "preserve" || obj.pitchMode === "follow" || obj.pitchMode === "independent"
    ? obj.pitchMode
    : base.pitchMode;
  return {
    volume,
    tempo,
    pitchSemitones,
    pitchMode,
    repeat: Boolean(obj.repeat),
    shuffle: Boolean(obj.shuffle),
  };
}

export function sanitizePlaylists(raw: unknown): PlayerPlaylist[] {
  if (!Array.isArray(raw)) return [];
  const list: PlayerPlaylist[] = [];
  for (const entry of raw.slice(0, 32)) {
    if (!entry || typeof entry !== "object" || Array.isArray(entry)) continue;
    const obj = entry as Record<string, unknown>;
    const id = typeof obj.id === "string" && VALID_ID.test(obj.id) ? obj.id : `pl-${list.length + 1}`;
    const name = sanitizeDescriptorLabel(obj.name).slice(0, 80);
    const items = Array.isArray(obj.items)
      ? obj.items.slice(0, 200).map(sanitizeQueueItem).filter((item): item is PlayerQueueDescriptor => item !== undefined)
      : [];
    const updatedAtMs = typeof obj.updatedAtMs === "number" && Number.isFinite(obj.updatedAtMs) && obj.updatedAtMs >= 0
      ? Math.round(obj.updatedAtMs)
      : 0;
    list.push({ id, name, items, updatedAtMs });
  }
  return list;
}

export function sanitizeSessionDescriptor(raw: unknown): PlayerSessionDescriptor {
  const base = defaultPlayerSession();
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return base;
  const obj = raw as Record<string, unknown>;
  const queue = Array.isArray(obj.queue)
    ? obj.queue.slice(0, 200).map(sanitizeQueueItem).filter((item): item is PlayerQueueDescriptor => item !== undefined)
    : [];
  const activeIndex = typeof obj.activeIndex === "number" && Number.isInteger(obj.activeIndex) && obj.activeIndex >= 0
    ? Math.min(obj.activeIndex, Math.max(0, queue.length - 1))
    : 0;
  const positionUs = typeof obj.positionUs === "number" && Number.isFinite(obj.positionUs) && obj.positionUs >= 0
    ? Math.round(obj.positionUs)
    : 0;
  const updatedAtMs = typeof obj.updatedAtMs === "number" && Number.isFinite(obj.updatedAtMs) && obj.updatedAtMs >= 0
    ? Math.round(obj.updatedAtMs)
    : 0;
  return {
    activeIndex,
    positionUs,
    tracks: sanitizeTracks(obj.tracks),
    selection: sanitizeSelection(obj.selection),
    queue,
    updatedAtMs,
  };
}

export function sanitizePlayerState(raw: unknown): PlayerLocalState {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return defaultPlayerState();
  const obj = raw as Record<string, unknown>;
  return {
    schema: PLAYER_SESSION_SCHEMA,
    cloudBackupEnabled: Boolean(obj.cloudBackupEnabled),
    preferences: sanitizePreferences(obj.preferences),
    playlists: sanitizePlaylists(obj.playlists),
    session: sanitizeSessionDescriptor(obj.session),
  };
}

export function loadLocalPlayerState(storage?: Pick<Storage, "getItem"> | null): PlayerLocalState {
  const store = storage ?? (typeof localStorage !== "undefined" ? localStorage : null);
  if (!store) return defaultPlayerState();
  try {
    const raw = store.getItem(PLAYER_SESSION_STORAGE_KEY);
    return raw ? sanitizePlayerState(JSON.parse(raw)) : defaultPlayerState();
  } catch {
    return defaultPlayerState();
  }
}

export function saveLocalPlayerState(state: PlayerLocalState, storage?: Pick<Storage, "setItem"> | null): PlayerLocalState {
  const clean = sanitizePlayerState(state);
  const store = storage ?? (typeof localStorage !== "undefined" ? localStorage : null);
  if (store) {
    try { store.setItem(PLAYER_SESSION_STORAGE_KEY, JSON.stringify(clean)); }
    catch { /* Armazenamento indisponível ou cheio: mantém estado só em memória. */ }
  }
  return clean;
}

/** Garante que nenhum dado de backup contenha mídia, bytes, caminhos, URIs ou modelos. */
export function assertCloudPayloadSafe(payload: unknown): void {
  const serialized = JSON.stringify(payload);
  if (serialized.length > 64 * 1024) throw new Error("ResourceLimit");
  if (/(?:file:\/\/|content:\/\/|https?:\/\/|blob:|data:|[a-zA-Z]:\\|\/Users\/|\/storage\/emulated\/|\.gguf\b|\.onnx\b)/i.test(serialized)) {
    throw new Error("PermissionDenied");
  }
}

export async function syncPlayerStateToCloud(
  cloud: PlayerCloudSettingsPort,
  state: PlayerLocalState,
  options: { clearOnDisable?: boolean } = {},
): Promise<{ synced: boolean; tombstoned: boolean }> {
  const clean = sanitizePlayerState(state);
  const scopeOptions = { scope: "module" as const, moduleId: PLAYER_CLOUD_MODULE_ID };
  if (!clean.cloudBackupEnabled) {
    if (!options.clearOnDisable) return { synced: false, tombstoned: false };
    await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.preferences, null, { ...scopeOptions, tombstone: true });
    await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.playlists, null, { ...scopeOptions, tombstone: true });
    await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.session, null, { ...scopeOptions, tombstone: true });
    return { synced: false, tombstoned: true };
  }
  const bundle = {
    preferences: clean.preferences,
    playlists: clean.playlists,
    session: clean.session,
  };
  assertCloudPayloadSafe(bundle);
  await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.preferences, bundle.preferences, scopeOptions);
  await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.playlists, bundle.playlists, scopeOptions);
  await cloud.setSyncableSetting(PLAYER_CLOUD_KEYS.session, bundle.session, scopeOptions);
  return { synced: true, tombstoned: false };
}

export async function restorePlayerStateFromCloud(
  cloud: PlayerCloudSettingsPort,
  fallback: PlayerLocalState = defaultPlayerState(),
): Promise<{ state: PlayerLocalState; restored: boolean }> {
  const scopeOptions = { scope: "module" as const, moduleId: PLAYER_CLOUD_MODULE_ID };
  const [prefRec, listRec, sessRec] = await Promise.all([
    cloud.getSyncableSetting(PLAYER_CLOUD_KEYS.preferences, scopeOptions),
    cloud.getSyncableSetting(PLAYER_CLOUD_KEYS.playlists, scopeOptions),
    cloud.getSyncableSetting(PLAYER_CLOUD_KEYS.session, scopeOptions),
  ]);
  const hasPref = Boolean(prefRec && !prefRec.tombstone && prefRec.value);
  const hasList = Boolean(listRec && !listRec.tombstone && listRec.value);
  const hasSess = Boolean(sessRec && !sessRec.tombstone && sessRec.value);
  if (!hasPref && !hasList && !hasSess) return { state: sanitizePlayerState(fallback), restored: false };
  return {
    restored: true,
    state: sanitizePlayerState({
      ...fallback,
      preferences: hasPref ? prefRec!.value : fallback.preferences,
      playlists: hasList ? listRec!.value : fallback.playlists,
      session: hasSess ? sessRec!.value : fallback.session,
    }),
  };
}
