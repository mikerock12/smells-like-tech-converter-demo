export interface HlcTimestamp {
  wallMs: number;
  counter: number;
  deviceId: string;
}

export type SyncState =
  | "localOnly"
  | "dirty"
  | "queued"
  | "uploading"
  | "committing"
  | "synced"
  | "remoteOnly"
  | "downloading"
  | "conflict"
  | "offline"
  | "authRequired"
  | "quotaExceeded"
  | "failedRetryable"
  | "failedPermanent"
  | "trashed"
  | "purged";

export type LifecycleState = "ACTIVE" | "TRASHED" | "PURGE_PENDING" | "PURGED";
export type PlatformKind = "web" | "windows" | "android";
export type BackupKind = "full" | "project" | "custom" | "settings" | "incremental";

export interface AssetChunkRef {
  sha256: string;
  offset: number;
  bytes: number;
}

export interface ProjectAssetRef {
  assetId: string;
  sha256: string;
  bytes: number;
  mime: string;
  role: string;
  required: boolean;
  originalName?: string;
  chunks?: AssetChunkRef[];
}

export interface ProjectManifest {
  format: "slt.project";
  schemaVersion: number;
  projectId: string;
  moduleId: string;
  moduleSchemaVersion: number;
  title: string;
  createdAt: string;
  revisionId: string;
  parents: string[];
  authorDeviceId: string;
  stateObject: { sha256: string; bytes: number };
  assets: ProjectAssetRef[];
  requiredCapabilities: string[];
  optionalCapabilities: string[];
  extensions?: Record<string, unknown>;
}

export interface SettingRecord {
  key: string;
  scope: "global" | "module" | "project";
  moduleId?: string | null;
  projectId?: string | null;
  value: unknown;
  schemaVersion: number;
  hlc: HlcTimestamp;
  tombstone: boolean;
}

export interface TrashEntry {
  projectId: string;
  moduleId: string;
  title?: string;
  lastRevisionId: string;
  deletedAt: string;
  deletedAtMs: number;
  purgeAfter: string;
  purgeAfterMs: number;
  lifecycle: LifecycleState;
  generation: number;
  estimatedBytes?: number;
}

export interface TombstoneRecord {
  entityId: string;
  entityKind: "project" | "setting" | "pack";
  generation: number;
  sequence: number;
  purgedAt: string;
}

export interface ModuleRegistration {
  readonly moduleId: string;
  readonly schemaVersion: number;
  readonly platforms: readonly PlatformKind[];
  readonly nativeExtension: string;
  readonly capabilities: readonly string[];
  readonly supportsTrash: boolean;
  readonly supportsVersioning: boolean;
}

export const CLOUD_SYNC_PROTOCOL_VERSION: number;
export const CLOUD_SYNC_MIN_SUPPORTED_PROTOCOL: number;
export const DRIVE_NAMESPACE_PROD: string;
export const DRIVE_NAMESPACE_STAGING: string;
export const DRIVE_OBJECT_PREFIX: string;
export const TRASH_RETENTION_DAYS: number;
export const TRASH_RETENTION_MS: number;
export const DEFAULT_VERSION_HISTORY_DAYS: number;
export const DEFAULT_ORPHAN_RESERVATION_DAYS: number;
export const DEFAULT_ORPHAN_RESERVATION_MS: number;
export const DEFAULT_CHUNK_SIZE_BYTES: number;
export const RESUMABLE_CHUNK_GRANULARITY_BYTES: number;
export const SYNC_STATES: readonly SyncState[];
export const LIFECYCLE_STATES: Readonly<Record<LifecycleState, LifecycleState>>;
export const DRIVE_OBJECT_KINDS: Readonly<Record<string, string>>;
export const PLATFORMS: readonly PlatformKind[];
export const ERROR_CODES: Readonly<Record<string, string>>;
export const LOCAL_ONLY_SETTING_PREFIXES: readonly string[];
export const SYNCABLE_SETTING_SCOPES: readonly ("global" | "module" | "project")[];
export const REGISTERED_MODULES: Readonly<Record<string, ModuleRegistration>>;

export function canonicalizeJson(value: unknown): string;
export function utf8Encode(str: string): Uint8Array;
export function utf8Decode(bytes: Uint8Array): string;
export function bytesToHex(bytes: Uint8Array | ArrayBuffer): string;
export function hexToBytes(hex: string): Uint8Array;
export function bytesToBase64(bytes: Uint8Array | ArrayBuffer): string;
export function base64ToBytes(b64: string): Uint8Array;
export function bytesToBase64Url(bytes: Uint8Array | ArrayBuffer): string;
export function base64UrlToBytes(b64url: string): Uint8Array;
export function sha256Hex(input: string | Uint8Array | ArrayBuffer): Promise<string>;
export function sha256CanonicalJson(value: unknown): Promise<string>;
export function generateUuid(): string;
export function isValidUuid(value: unknown): boolean;
export function isValidSha256(value: unknown): boolean;
export function isValidRfc3339Utc(value: unknown): boolean;
export function nowUtcRfc3339(nowMs?: number): string;
export function createHlc(wallMs: number, counter: number, deviceId: string): HlcTimestamp;
export function compareHlc(a: HlcTimestamp, b: HlcTimestamp): -1 | 0 | 1;
export function tickHlc(localHlc: HlcTimestamp | null, nowMs: number, deviceId: string): HlcTimestamp;
export function mergeHlc(localHlc: HlcTimestamp | null, remoteHlc: HlcTimestamp, nowMs: number, deviceId: string): HlcTimestamp;

export function isSettingSyncable(key: string): boolean;
export function buildDriveObjectName(kind: string, opaqueId: string): string;
export function buildDriveAppProperties(params: {
  namespace: string;
  kind: string;
  schemaVersion?: number;
  opaqueId: string;
  sha256?: string | null;
  generation?: number;
}): Record<string, string>;
export function validateProjectManifest(manifest: unknown): { valid: boolean; errors: string[] };
export function validateSettingRecord(record: unknown): { valid: boolean; errors: string[] };
export function checkCapabilities(
  manifest: ProjectManifest,
  supportedCapabilities: Iterable<string>,
): {
  canEdit: boolean;
  readOnly: boolean;
  schemaTooNew: boolean;
  missingRequired: string[];
  missingOptional: string[];
};

export function evaluateProjectCommit(params: {
  projectState: {
    lifecycle: LifecycleState;
    headRevisionId?: string | null;
    conflictHeads?: string[];
  } | null;
  revisionId: string;
  parents: string[];
  baseRevisionId?: string | null;
}): {
  accepted: boolean;
  code?: string;
  fastForward?: boolean;
  merged?: boolean;
  conflict: boolean;
  newHead?: string;
  conflictHeads: string[];
};

export function normalizePlatformSuffix(platform: string | null | undefined): "android" | "desktop" | "web" | "copia";
export function isModuleVisibleOnPlatform(moduleId: string, platform: string | null | undefined): boolean;
export function buildPlatformSuffixTitle(
  baseTitle: string | null | undefined,
  platform: string | null | undefined,
  existingTitles?: Iterable<string>,
): string;

export function splitPlatformSuffixTitle(title: string | null | undefined): {
  base: string;
  platform: "android" | "desktop" | "web" | "copia" | null;
  index: number;
};
export function forkProjectSeed(projectId: string, platform: string | null | undefined): string;
export function forkProjectIdFromSeedHash(moduleId: string, seedSha256Hex: string): string;
export function planDuplicateCleanup(
  items: Iterable<{ projectId: string; moduleId: string; title: string; contentKey: string }>,
): { keep: string[]; trash: string[] };
export function decideLastWriterWins(
  incomingEditedAtMs: number | null | undefined,
  currentEditedAtMs: number | null | undefined,
): "incoming" | "current";
export function planForkMerge(
  items: Iterable<{ projectId: string; moduleId: string; title: string; editedAtMs?: number; contentKey?: string | null }>,
): { promote: Array<{ fromProjectId: string; intoProjectId: string; title: string }>; trash: string[] };

export function mergeSettings(
  localRecords: SettingRecord[],
  remoteRecords: SettingRecord[],
  options?: { nowMs?: number; deviceId?: string },
): { merged: SettingRecord[]; conflicts: string[]; hlc: HlcTimestamp | null };

export function computeTrashPurgeAfter(deletedAtServerMs: number): number;
export function isTrashExpired(purgeAfterMs: number, serverNowMs: number): boolean;
export function canRestoreTrashItem(entry: { lifecycle: LifecycleState; purgeAfterMs: number } | null, serverNowMs: number): boolean;
export function computeReachableBlobs(params: {
  projects?: Array<{ lifecycle: LifecycleState; headRevisionId?: string | null; conflictHeads?: string[]; revisionIds?: string[] }>;
  revisionsById?: Map<string, ProjectManifest> | Record<string, ProjectManifest>;
  pinnedRevisionIds?: Set<string>;
  activeReservations?: Array<{ sha256: string; status: string; expiresAtMs: number }>;
  activeExportPins?: Array<{ expiresAtMs: number; revisionIds?: string[]; blobHashes?: string[] }>;
  allBlobs?: Array<{ sha256: string; driveFileId?: string; bytes?: number }>;
  serverNowMs?: number;
  versionRetentionMs?: number;
}): {
  reachableHashes: Set<string>;
  reachableRevisionIds: Set<string>;
  refCounts: Map<string, number>;
  gcCandidates: Array<{ sha256: string; driveFileId?: string; bytes?: number }>;
};

export function computeReclaimableBytes(params: {
  targetProjectIds: Iterable<string>;
  projects: Array<{ projectId: string; lifecycle: LifecycleState; headRevisionId?: string | null; conflictHeads?: string[]; revisionIds?: string[] }>;
  revisionsById: Map<string, ProjectManifest> | Record<string, ProjectManifest>;
  blobSizesByHash: Map<string, number> | Record<string, number>;
}): number;

export const BACKUP_FORMAT_VERSION: number;
export const BACKUP_MAGIC: string;
export const DEFAULT_PBKDF2_ITERATIONS: number;
export const MIN_PBKDF2_ITERATIONS: number;
export const MAX_PBKDF2_ITERATIONS: number;
export const DEFAULT_SEGMENT_SIZE_BYTES: number;
export const DEFAULT_READER_LIMITS: Readonly<{
  maxEntries: number;
  maxHeaderBytes: number;
  maxManifestBytes: number;
  maxChecksumsBytes: number;
  maxTotalUncompressedBytes: number;
  maxExpansionRatio: number;
}>;

export class BackupError extends Error {
  code: string;
  constructor(code: string, message: string);
}

export function validateBackupEntryPath(entryPath: string): void;
export function encryptSegmentedBlob(
  plaintext: Uint8Array,
  aesKey: CryptoKey,
  backupId: string,
  logicalPath: string,
  segmentSizeBytes?: number,
): Promise<Uint8Array>;
export function decryptSegmentedBlob(
  encrypted: Uint8Array,
  aesKey: CryptoKey,
  backupId: string,
  logicalPath: string,
): Promise<Uint8Array>;
export function createPortableBackup(params: {
  kind?: BackupKind;
  projects?: unknown[];
  revisions?: ProjectManifest[];
  objects?: Record<string, Uint8Array>;
  settings?: SettingRecord[];
  trash?: TrashEntry[];
  tombstones?: TombstoneRecord[];
  removedProjectIds?: string[];
  removedSettingKeys?: string[];
  scope?: Record<string, unknown> | null;
  baseBackupId?: string | null;
  baseManifestHash?: string | null;
  password?: string | null;
  pbkdf2Iterations?: number;
  segmentSizeBytes?: number;
  backupId?: string;
  createdAt?: string;
}): Promise<{
  bytes: Uint8Array;
  sha256: string;
  backupId: string;
  manifestSha256: string;
  header: Record<string, unknown>;
}>;
export function readAndVerifyPortableBackup(
  archiveBytes: Uint8Array,
  options?: { password?: string | null; limits?: Partial<typeof DEFAULT_READER_LIMITS> },
): Promise<{
  valid: true;
  header: Record<string, unknown>;
  manifest: Record<string, unknown>;
  manifestSha256: string;
  objects: Record<string, Uint8Array>;
  report: {
    backupId: string;
    kind: BackupKind;
    createdAt: string;
    encrypted: boolean;
    projectsCount: number;
    revisionsCount: number;
    assetsCount: number;
    settingsCount: number;
    trashCount: number;
    modules: string[];
    baseBackupId: string | null;
    baseManifestHash: string | null;
  };
}>;
export function materializeIncrementalChain(verifiedBackups: Array<{
  header: Record<string, unknown>;
  manifest: Record<string, unknown>;
  manifestSha256: string;
  objects: Record<string, Uint8Array>;
}>): Promise<{
  projects: unknown[];
  revisions: ProjectManifest[];
  settings: SettingRecord[];
  trash: TrashEntry[];
  tombstones: TombstoneRecord[];
  objects: Record<string, Uint8Array>;
  chainLength: number;
  headBackupId: string;
}>;
export function normalizeSearchText(text: string): string;
export function matchesProjectSearch(title: string, query: string): boolean;
