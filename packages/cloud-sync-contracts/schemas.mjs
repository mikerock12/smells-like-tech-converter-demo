/**
 * Contratos compartilhados, enums, namespaces Drive, validação de schemas e registro de módulos
 * para o SLT Cloud Sync (Web, Windows, Android e Worker coordenador).
 */

import { isValidRfc3339Utc, isValidSha256, isValidUuid } from "./canonical.mjs";

export const CLOUD_SYNC_PROTOCOL_VERSION = 1;
export const CLOUD_SYNC_MIN_SUPPORTED_PROTOCOL = 1;
export const DRIVE_NAMESPACE_PROD = "slt-converter-v1";
export const DRIVE_NAMESPACE_STAGING = "slt-converter-staging-v1";
export const DRIVE_OBJECT_PREFIX = "SLTC1";

export const TRASH_RETENTION_DAYS = 90;
export const TRASH_RETENTION_MS = TRASH_RETENTION_DAYS * 24 * 60 * 60 * 1000;
export const DEFAULT_VERSION_HISTORY_DAYS = 30;
export const DEFAULT_ORPHAN_RESERVATION_DAYS = 7;
export const DEFAULT_ORPHAN_RESERVATION_MS = DEFAULT_ORPHAN_RESERVATION_DAYS * 24 * 60 * 60 * 1000;
export const DEFAULT_CHUNK_SIZE_BYTES = 16 * 1024 * 1024; // 16 MiB (múltiplo de 256 KiB)
export const RESUMABLE_CHUNK_GRANULARITY_BYTES = 256 * 1024; // 256 KiB exigido pelo Drive API

export const SYNC_STATES = Object.freeze([
  "localOnly",
  "dirty",
  "queued",
  "uploading",
  "committing",
  "synced",
  "downloading",
  "conflict",
  "offline",
  "authRequired",
  "quotaExceeded",
  "failedRetryable",
  "failedPermanent",
  "trashed",
  "purged",
]);

export const LIFECYCLE_STATES = Object.freeze({
  ACTIVE: "ACTIVE",
  TRASHED: "TRASHED",
  PURGE_PENDING: "PURGE_PENDING",
  PURGED: "PURGED",
});

export const DRIVE_OBJECT_KINDS = Object.freeze({
  ROOT: "root",
  CHECKPOINT: "checkpoint",
  COMMIT: "commit",
  REVISION: "revision",
  STATE: "state",
  BLOB: "blob",
  SETTINGS: "settings",
  TRASH: "trash",
  TOMBSTONE: "tombstone",
});

export const PLATFORMS = Object.freeze(["web", "windows", "android"]);

export const ERROR_CODES = Object.freeze({
  UNAUTHORIZED: "AUTH_UNAUTHORIZED",
  SCOPE_DENIED: "AUTH_SCOPE_DENIED",
  TOKEN_REVOKED: "AUTH_TOKEN_REVOKED",
  MAINTENANCE_UNAVAILABLE: "AUTH_MAINTENANCE_UNAVAILABLE",
  CONFLICT_REVISION: "SYNC_CONFLICT_REVISION",
  CONFLICT_GENERATION: "SYNC_CONFLICT_GENERATION",
  CONFLICT_IDEMPOTENCY: "SYNC_CONFLICT_IDEMPOTENCY",
  ENTITY_PURGED: "SYNC_ENTITY_PURGED",
  BLOB_DELETING: "SYNC_BLOB_DELETING",
  BLOB_MISSING: "SYNC_BLOB_MISSING",
  INTEGRITY_MISMATCH: "SYNC_INTEGRITY_MISMATCH",
  QUOTA_EXCEEDED: "DRIVE_QUOTA_EXCEEDED",
  RATE_LIMITED: "RATE_LIMITED",
  COORDINATOR_UNAVAILABLE: "COORDINATOR_UNAVAILABLE",
  DRIVE_UNAVAILABLE: "DRIVE_UNAVAILABLE",
  SCHEMA_UNSUPPORTED: "SCHEMA_UNSUPPORTED",
  CAPABILITY_UNSUPPORTED: "CAPABILITY_UNSUPPORTED",
  VALIDATION_ERROR: "VALIDATION_ERROR",
  GC_BLOCKED_INCONSISTENT: "GC_BLOCKED_INCONSISTENT",
  EXPORT_PIN_ACTIVE: "EXPORT_PIN_ACTIVE",
  BACKUP_INVALID: "BACKUP_INVALID",
  BACKUP_WRONG_PASSWORD: "BACKUP_WRONG_PASSWORD",
  BACKUP_MISSING_BASE: "BACKUP_MISSING_BASE",
  ACCOUNT_DELETION_PENDING: "ACCOUNT_DELETION_PENDING",
  DELETION_CODE_INVALID: "DELETION_CODE_INVALID",
  DELETION_CODE_EXPIRED: "DELETION_CODE_EXPIRED",
  DELETION_CODE_EXHAUSTED: "DELETION_CODE_EXHAUSTED",
});

/**
 * Chaves de configuração estritamente locais que JAMAIS podem ser sincronizadas
 * ou incluídas em backups portáveis.
 */
export const LOCAL_ONLY_SETTING_PREFIXES = Object.freeze([
  "local.",
  "device.",
  "license.",
  "entitlement.",
  "store.",
  "auth.",
  "token.",
  "secret.",
  "cache.",
  "model.path.",
  "model.installed.",
  "hardware.",
  "audio.device.",
  "window.bounds.",
  "path.",
]);

export const SYNCABLE_SETTING_SCOPES = Object.freeze(["global", "module", "project"]);

export function isSettingSyncable(key) {
  if (typeof key !== "string" || !key.trim() || key.length > 128) return false;
  const lower = key.toLowerCase();
  for (const prefix of LOCAL_ONLY_SETTING_PREFIXES) {
    if (lower.startsWith(prefix)) return false;
  }
  if (/(password|secret|token|apikey|api_key|privatekey|licensekey|cookie|credential)/i.test(lower)) {
    return false;
  }
  return /^[a-z0-9][a-z0-9._-]{0,127}$/i.test(key);
}

/**
 * Monta nome canônico de objeto no Drive (`SLTC1.<kind>.<opaqueId>`).
 * Jamais inclui título de projeto, nome de arquivo do usuário ou e-mail.
 */
export function buildDriveObjectName(kind, opaqueId) {
  if (!Object.values(DRIVE_OBJECT_KINDS).includes(kind)) {
    throw new Error(`Tipo de objeto Drive inválido: ${kind}`);
  }
  if (typeof opaqueId !== "string" || !/^[a-zA-Z0-9_-]{8,96}$/.test(opaqueId)) {
    throw new Error(`opaqueId inválido para objeto Drive: ${opaqueId}`);
  }
  return `${DRIVE_OBJECT_PREFIX}.${kind}.${opaqueId}`;
}

export function buildDriveAppProperties({ namespace, kind, schemaVersion = 1, opaqueId, sha256 = null, generation = 1 }) {
  const props = {
    sltNamespace: String(namespace),
    kind: String(kind),
    schema: String(schemaVersion),
    opaqueId: String(opaqueId),
    gen: String(generation),
  };
  if (sha256) props.hash = String(sha256);
  return props;
}

/**
 * Registro oficial de módulos persistíveis do Converter.
 * Usado pelo gate de CI e pelos três clientes para verificar capacidades e cobertura.
 */
export const REGISTERED_MODULES = Object.freeze({
  "music-studio": Object.freeze({
    moduleId: "music-studio",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltmusic",
    capabilities: [
      "audio.multitrack.v1",
      "audio.stems.6track.v1",
      "audio.stems.8track.v1",
      "audio.stems.rock-precision.v1",
      "audio.timeline.region-edit.v1",
      "audio.creation.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "image-editor": Object.freeze({
    moduleId: "image-editor",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltimg",
    capabilities: [
      "image.layers.v1",
      "image.masks.v1",
      "image.curves.v1",
      "image.collage.v1",
      "image.jxl.v1",
      "image.ai-upscale.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "video-studio": Object.freeze({
    moduleId: "video-studio",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltvideo",
    capabilities: [
      "video.timeline.v1",
      "video.layers.v1",
      "video.subtitles.v1",
      "video.keyframes.v1",
      "video.openverse.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "stickers": Object.freeze({
    moduleId: "stickers",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltsticker",
    capabilities: [
      "stickers.pack.v1",
      "stickers.animated.v1",
      "stickers.audio.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "audio-restorer": Object.freeze({
    moduleId: "audio-restorer",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltrestore",
    capabilities: [
      "audio.restore.v1",
      "audio.denoise.v1",
      "audio.dereverb.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "transcription": Object.freeze({
    moduleId: "transcription",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".slttranscript",
    capabilities: [
      "speech.transcribe.v1",
      "subtitles.timed.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "narration-tts": Object.freeze({
    moduleId: "narration-tts",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".slttts",
    capabilities: [
      "speech.tts.kokoro.v1",
      "speech.tts.script.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "subtitles": Object.freeze({
    moduleId: "subtitles",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltsubs",
    capabilities: [
      "subtitles.srt-vtt.v1",
      "subtitles.sync.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "pdf-ocr": Object.freeze({
    moduleId: "pdf-ocr",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltpdf",
    capabilities: [
      "pdf.recipe.v1",
      "ocr.document.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
  "converter-recipes": Object.freeze({
    moduleId: "converter-recipes",
    schemaVersion: 1,
    platforms: ["web", "windows", "android"],
    nativeExtension: ".sltrecipe",
    capabilities: [
      "converter.preset.v1",
      "converter.batch-recipe.v1",
    ],
    supportsTrash: true,
    supportsVersioning: true,
  }),
});

export function validateProjectManifest(manifest) {
  const errors = [];
  if (!manifest || typeof manifest !== "object") {
    return { valid: false, errors: ["Manifesto deve ser um objeto JSON."] };
  }
  if (manifest.format !== "slt.project") errors.push("format deve ser 'slt.project'.");
  if (!Number.isInteger(manifest.schemaVersion) || manifest.schemaVersion < 1) {
    errors.push("schemaVersion deve ser inteiro >= 1.");
  }
  if (!isValidUuid(manifest.projectId)) errors.push("projectId deve ser UUID válido.");
  if (typeof manifest.moduleId !== "string" || !manifest.moduleId.trim()) {
    errors.push("moduleId obrigatório.");
  }
  if (!Number.isInteger(manifest.moduleSchemaVersion) || manifest.moduleSchemaVersion < 1) {
    errors.push("moduleSchemaVersion deve ser inteiro >= 1.");
  }
  if (typeof manifest.title !== "string" || manifest.title.length > 256) {
    errors.push("title deve ser string com até 256 caracteres.");
  }
  if (!isValidRfc3339Utc(manifest.createdAt)) errors.push("createdAt deve ser RFC3339 UTC.");
  if (!isValidUuid(manifest.revisionId)) errors.push("revisionId deve ser UUID válido.");
  if (!Array.isArray(manifest.parents) || !manifest.parents.every(isValidUuid)) {
    errors.push("parents deve ser array de UUIDs.");
  }
  if (!isValidUuid(manifest.authorDeviceId)) errors.push("authorDeviceId deve ser UUID válido.");
  if (!manifest.stateObject || !isValidSha256(manifest.stateObject.sha256) ||
      !Number.isInteger(manifest.stateObject.bytes) || manifest.stateObject.bytes < 0) {
    errors.push("stateObject deve conter sha256 e bytes válidos.");
  }
  if (!Array.isArray(manifest.assets)) {
    errors.push("assets deve ser um array.");
  } else {
    for (let i = 0; i < manifest.assets.length; i++) {
      const a = manifest.assets[i];
      if (!a || typeof a !== "object") {
        errors.push(`assets[${i}] inválido.`);
        continue;
      }
      if (!isValidUuid(a.assetId)) errors.push(`assets[${i}].assetId deve ser UUID.`);
      if (!isValidSha256(a.sha256)) errors.push(`assets[${i}].sha256 inválido.`);
      if (!Number.isInteger(a.bytes) || a.bytes < 0) errors.push(`assets[${i}].bytes inválido.`);
      if (typeof a.mime !== "string" || !/^[a-z0-9!#$&^_.+-]+\/[a-z0-9!#$&^_.+-]+$/i.test(a.mime)) {
        errors.push(`assets[${i}].mime inválido.`);
      }
      if (typeof a.role !== "string" || !a.role.trim()) errors.push(`assets[${i}].role obrigatório.`);
      if (typeof a.required !== "boolean") errors.push(`assets[${i}].required deve ser booleano.`);
      if (a.chunks !== undefined) {
        if (!Array.isArray(a.chunks) || a.chunks.length === 0) {
          errors.push(`assets[${i}].chunks deve ser array não vazio.`);
        } else {
          let expectedOffset = 0;
          for (let c = 0; c < a.chunks.length; c++) {
            const ch = a.chunks[c];
            if (!isValidSha256(ch.sha256) || !Number.isInteger(ch.bytes) || ch.bytes <= 0 || ch.offset !== expectedOffset) {
              errors.push(`assets[${i}].chunks[${c}] inválido.`);
            }
            expectedOffset += ch.bytes;
          }
          if (expectedOffset !== a.bytes) {
            errors.push(`assets[${i}].chunks soma diferente de assets[${i}].bytes.`);
          }
        }
      }
    }
  }
  if (!Array.isArray(manifest.requiredCapabilities) || !manifest.requiredCapabilities.every((c) => typeof c === "string")) {
    errors.push("requiredCapabilities deve ser array de strings.");
  }
  if (!Array.isArray(manifest.optionalCapabilities) || !manifest.optionalCapabilities.every((c) => typeof c === "string")) {
    errors.push("optionalCapabilities deve ser array de strings.");
  }
  return { valid: errors.length === 0, errors };
}

export function validateSettingRecord(record) {
  const errors = [];
  if (!record || typeof record !== "object") return { valid: false, errors: ["Registro inválido."] };
  if (!isSettingSyncable(record.key)) errors.push(`Chave de configuração não sincronizável ou inválida: ${record.key}`);
  if (!SYNCABLE_SETTING_SCOPES.includes(record.scope)) errors.push(`Escopo inválido: ${record.scope}`);
  if (!Number.isInteger(record.schemaVersion) || record.schemaVersion < 1) errors.push("schemaVersion inválido.");
  if (typeof record.tombstone !== "boolean") errors.push("tombstone deve ser booleano.");
  if (!record.hlc || !Number.isInteger(record.hlc.wallMs) || !Number.isInteger(record.hlc.counter) || typeof record.hlc.deviceId !== "string") {
    errors.push("hlc inválido.");
  }
  return { valid: errors.length === 0, errors };
}

export function checkCapabilities(manifest, supportedCapabilities) {
  const supported = new Set(supportedCapabilities);
  const missingRequired = (manifest.requiredCapabilities ?? []).filter((c) => !supported.has(c));
  const missingOptional = (manifest.optionalCapabilities ?? []).filter((c) => !supported.has(c));
  const schemaTooNew = manifest.schemaVersion > CLOUD_SYNC_PROTOCOL_VERSION;
  return {
    canEdit: !schemaTooNew && missingRequired.length === 0,
    readOnly: schemaTooNew || missingRequired.length > 0,
    schemaTooNew,
    missingRequired,
    missingOptional,
  };
}
