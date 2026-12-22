/**
 * Persistência local-first da camada Web para o SLT Cloud Sync:
 * - Metadados, revisões, outbox durável, configurações, lixeira e preferências em IndexedDB (`slt-cloud-sync`).
 * - Blobs de mídia e estado em OPFS (`cloud-sync-blobs/<sha256>`) com fallback automático em IndexedDB/memória.
 * - Isolamento estrito por `accountId` (ou `"local"` quando desconectado) para evitar vazamento entre contas.
 * - GC local LRU que jamais remove blobs referenciados por itens dirty, queued, uploading ou pinned.
 */

import {
  sha256Hex,
  type LifecycleState,
  type ProjectManifest,
  type SettingRecord,
  type SyncState,
  type TombstoneRecord,
  type TrashEntry,
} from "../../packages/cloud-sync-contracts/index.mjs";

const DB_NAME = "slt-cloud-sync-v1";
const DB_VERSION = 1;

export interface LocalProjectRecord {
  projectId: string;
  accountScope: string; // accountId ou "local"
  moduleId: string;
  title: string;
  lifecycle: LifecycleState;
  syncState: SyncState;
  headRevisionId: string | null;
  conflictHeads: string[];
  revisionIds: string[];
  localAvailable: boolean;
  keepOffline: boolean;
  updatedAt: string;
  lastSyncedAt: string | null;
  lastError: string | null;
  estimatedBytes: number;
  migrationId?: string | null;
  /** Cópia local apagada só deste navegador: o projeto continua no SLT Cloud ("só na nuvem"). */
  deviceRemoved?: boolean;
}

export interface OutboxRecord {
  opId: string;
  accountScope: string;
  kind: "project" | "settings" | "trash" | "restore" | "purge";
  entityId: string;
  baseRevisionId: string | null;
  payload: Record<string, unknown>;
  attempts: number;
  status: "queued" | "uploading" | "committing" | "failedRetryable" | "failedPermanent";
  lastError: string | null;
  resumableSessions: Record<string, string>; // sha256 -> sessionUri (nunca expor em logs)
  createdAtMs: number;
  updatedAtMs: number;
}

export interface ClientSyncPreferences {
  autoSync: boolean;
  wifiOnly: boolean;
  maxBandwidthKbps: number; // 0 = ilimitado
  cacheMaxBytes: number;
  versionRetentionDays: number;
  enabledModules: string[];
  onDemandDownload: boolean;
  cursor: number;
  generation: number;
  lastSyncAt: string | null;
  lastBackupAt: string | null;
  onboardingCompleted: boolean;
}

export const DEFAULT_CLIENT_PREFS: ClientSyncPreferences = {
  autoSync: true,
  wifiOnly: false,
  maxBandwidthKbps: 0,
  cacheMaxBytes: 2 * 1024 * 1024 * 1024, // 2 GiB cache local LRU padrão
  versionRetentionDays: 30,
  enabledModules: [
    "music-studio",
    "image-editor",
    "video-studio",
    "stickers",
    "audio-restorer",
    "transcription",
    "narration-tts",
    "subtitles",
    "pdf-ocr",
    "converter-recipes",
  ],
  onDemandDownload: true,
  cursor: 0,
  generation: 1,
  lastSyncAt: null,
  lastBackupAt: null,
  onboardingCompleted: false,
};

interface BlobIndexEntry {
  sha256: string;
  bytes: number;
  lastAccessedMs: number;
  storage: "opfs" | "idb" | "memory";
  driveFileId: string | null;
}

function openIdb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("projects")) db.createObjectStore("projects", { keyPath: ["accountScope", "projectId"] });
      if (!db.objectStoreNames.contains("revisions")) db.createObjectStore("revisions", { keyPath: "revisionId" });
      if (!db.objectStoreNames.contains("settings")) db.createObjectStore("settings", { keyPath: ["accountScope", "compositeKey"] });
      if (!db.objectStoreNames.contains("trash")) db.createObjectStore("trash", { keyPath: ["accountScope", "projectId"] });
      if (!db.objectStoreNames.contains("tombstones")) db.createObjectStore("tombstones", { keyPath: ["accountScope", "entityId"] });
      if (!db.objectStoreNames.contains("outbox")) db.createObjectStore("outbox", { keyPath: "opId" });
      if (!db.objectStoreNames.contains("prefs")) db.createObjectStore("prefs", { keyPath: "accountScope" });
      if (!db.objectStoreNames.contains("blobIndex")) db.createObjectStore("blobIndex", { keyPath: "sha256" });
      if (!db.objectStoreNames.contains("blobFallback")) db.createObjectStore("blobFallback", { keyPath: "sha256" });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

function idbReq<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function getOpfsBlobsDir(): Promise<FileSystemDirectoryHandle | null> {
  try {
    if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return null;
    const root = await navigator.storage.getDirectory();
    return await root.getDirectoryHandle("cloud-sync-blobs", { create: true });
  } catch {
    return null;
  }
}

export class LocalCloudSyncStore {
  #dbPromise: Promise<IDBDatabase> | null = null;
  readonly #useMemoryFallback: boolean;
  readonly #mem = {
    projects: new Map<string, LocalProjectRecord>(),
    revisions: new Map<string, ProjectManifest & { pinned?: boolean; driveFileId?: string | null }>(),
    settings: new Map<string, SettingRecord & { accountScope: string; compositeKey: string }>(),
    trash: new Map<string, TrashEntry & { accountScope: string }>(),
    tombstones: new Map<string, TombstoneRecord & { accountScope: string }>(),
    outbox: new Map<string, OutboxRecord>(),
    prefs: new Map<string, ClientSyncPreferences>(),
    blobIndex: new Map<string, BlobIndexEntry>(),
    blobs: new Map<string, Uint8Array>(),
  };

  constructor(options: { forceMemory?: boolean } = {}) {
    this.#useMemoryFallback = Boolean(options.forceMemory || typeof indexedDB === "undefined");
  }

  async #db(): Promise<IDBDatabase> {
    if (!this.#dbPromise) this.#dbPromise = openIdb();
    return this.#dbPromise;
  }

  async getStorageQuotaEstimate(): Promise<{ usageBytes: number | null; quotaBytes: number | null; persisted: boolean }> {
    try {
      if (typeof navigator === "undefined" || !navigator.storage) {
        return { usageBytes: null, quotaBytes: null, persisted: false };
      }
      const est = navigator.storage.estimate ? await navigator.storage.estimate() : {};
      const persisted = navigator.storage.persisted ? await navigator.storage.persisted() : false;
      return {
        usageBytes: typeof est.usage === "number" ? est.usage : null,
        quotaBytes: typeof est.quota === "number" ? est.quota : null,
        persisted,
      };
    } catch {
      return { usageBytes: null, quotaBytes: null, persisted: false };
    }
  }

  async requestPersistence(): Promise<boolean> {
    try {
      if (typeof navigator !== "undefined" && navigator.storage?.persist) {
        return await navigator.storage.persist();
      }
    } catch {
      // ignorado
    }
    return false;
  }

  // ---- Preferências ----
  async getPrefs(accountScope: string): Promise<ClientSyncPreferences> {
    if (this.#useMemoryFallback) {
      return { ...DEFAULT_CLIENT_PREFS, ...(this.#mem.prefs.get(accountScope) ?? {}) };
    }
    const db = await this.#db();
    const tx = db.transaction("prefs", "readonly");
    const row = await idbReq(tx.objectStore("prefs").get(accountScope)) as (ClientSyncPreferences & { accountScope: string }) | undefined;
    return { ...DEFAULT_CLIENT_PREFS, ...(row ?? {}) };
  }

  async savePrefs(accountScope: string, patch: Partial<ClientSyncPreferences>): Promise<ClientSyncPreferences> {
    const next = { ...(await this.getPrefs(accountScope)), ...patch };
    if (this.#useMemoryFallback) {
      this.#mem.prefs.set(accountScope, next);
      return next;
    }
    const db = await this.#db();
    const tx = db.transaction("prefs", "readwrite");
    await idbReq(tx.objectStore("prefs").put({ ...next, accountScope }));
    return next;
  }

  // ---- Projetos ----
  async listProjects(accountScope: string): Promise<LocalProjectRecord[]> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.projects.values()].filter((p) => p.accountScope === accountScope);
    }
    const db = await this.#db();
    const tx = db.transaction("projects", "readonly");
    const all = await idbReq(tx.objectStore("projects").getAll()) as LocalProjectRecord[];
    return all.filter((p) => p.accountScope === accountScope);
  }

  async getProject(accountScope: string, projectId: string): Promise<LocalProjectRecord | null> {
    if (this.#useMemoryFallback) {
      return this.#mem.projects.get(`${accountScope}:${projectId}`) ?? null;
    }
    const db = await this.#db();
    const tx = db.transaction("projects", "readonly");
    const row = await idbReq(tx.objectStore("projects").get([accountScope, projectId])) as LocalProjectRecord | undefined;
    return row ?? null;
  }

  async putProject(record: LocalProjectRecord): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.projects.set(`${record.accountScope}:${record.projectId}`, record);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("projects", "readwrite");
    await idbReq(tx.objectStore("projects").put(record));
  }

  async deleteProject(accountScope: string, projectId: string): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.projects.delete(`${accountScope}:${projectId}`);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("projects", "readwrite");
    await idbReq(tx.objectStore("projects").delete([accountScope, projectId]));
  }

  // ---- Revisões ----
  async putRevision(manifest: ProjectManifest & { pinned?: boolean; driveFileId?: string | null }): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.revisions.set(manifest.revisionId, manifest);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("revisions", "readwrite");
    await idbReq(tx.objectStore("revisions").put(manifest));
  }

  async getRevision(revisionId: string): Promise<(ProjectManifest & { pinned?: boolean; driveFileId?: string | null }) | null> {
    if (this.#useMemoryFallback) {
      return this.#mem.revisions.get(revisionId) ?? null;
    }
    const db = await this.#db();
    const tx = db.transaction("revisions", "readonly");
    const row = await idbReq(tx.objectStore("revisions").get(revisionId)) as (ProjectManifest & { pinned?: boolean; driveFileId?: string | null }) | undefined;
    return row ?? null;
  }

  async listRevisionsForProject(projectId: string): Promise<Array<ProjectManifest & { pinned?: boolean; driveFileId?: string | null }>> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.revisions.values()].filter((r) => r.projectId === projectId);
    }
    const db = await this.#db();
    const tx = db.transaction("revisions", "readonly");
    const all = await idbReq(tx.objectStore("revisions").getAll()) as Array<ProjectManifest & { pinned?: boolean; driveFileId?: string | null }>;
    return all.filter((r) => r.projectId === projectId);
  }

  // ---- Configurações ----
  async listSettings(accountScope: string): Promise<SettingRecord[]> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.settings.values()].filter((s) => s.accountScope === accountScope);
    }
    const db = await this.#db();
    const tx = db.transaction("settings", "readonly");
    const all = await idbReq(tx.objectStore("settings").getAll()) as Array<SettingRecord & { accountScope: string }>;
    return all.filter((s) => s.accountScope === accountScope);
  }

  async putSetting(accountScope: string, record: SettingRecord): Promise<void> {
    const compositeKey = `${record.scope}:${record.moduleId ?? ""}:${record.projectId ?? ""}:${record.key}`;
    if (this.#useMemoryFallback) {
      this.#mem.settings.set(`${accountScope}:${compositeKey}`, { ...record, accountScope, compositeKey });
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("settings", "readwrite");
    await idbReq(tx.objectStore("settings").put({ ...record, accountScope, compositeKey }));
  }

  // ---- Lixeira e Tombstones ----
  async listTrash(accountScope: string): Promise<TrashEntry[]> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.trash.values()].filter((t) => t.accountScope === accountScope);
    }
    const db = await this.#db();
    const tx = db.transaction("trash", "readonly");
    const all = await idbReq(tx.objectStore("trash").getAll()) as Array<TrashEntry & { accountScope: string }>;
    return all.filter((t) => t.accountScope === accountScope);
  }

  async putTrash(accountScope: string, entry: TrashEntry): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.trash.set(`${accountScope}:${entry.projectId}`, { ...entry, accountScope });
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("trash", "readwrite");
    await idbReq(tx.objectStore("trash").put({ ...entry, accountScope }));
  }

  async deleteTrash(accountScope: string, projectId: string): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.trash.delete(`${accountScope}:${projectId}`);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("trash", "readwrite");
    await idbReq(tx.objectStore("trash").delete([accountScope, projectId]));
  }

  async listTombstones(accountScope: string): Promise<TombstoneRecord[]> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.tombstones.values()].filter((t) => t.accountScope === accountScope);
    }
    const db = await this.#db();
    const tx = db.transaction("tombstones", "readonly");
    const all = await idbReq(tx.objectStore("tombstones").getAll()) as Array<TombstoneRecord & { accountScope: string }>;
    return all.filter((t) => t.accountScope === accountScope);
  }

  async putTombstone(accountScope: string, tomb: TombstoneRecord): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.tombstones.set(`${accountScope}:${tomb.entityId}`, { ...tomb, accountScope });
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("tombstones", "readwrite");
    await idbReq(tx.objectStore("tombstones").put({ ...tomb, accountScope }));
  }

  async deleteTombstone(accountScope: string, entityId: string): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.tombstones.delete(`${accountScope}:${entityId}`);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("tombstones", "readwrite");
    await idbReq(tx.objectStore("tombstones").delete([accountScope, entityId]));
  }

  // ---- Outbox durável ----
  async listOutbox(accountScope: string): Promise<OutboxRecord[]> {
    if (this.#useMemoryFallback) {
      return [...this.#mem.outbox.values()]
        .filter((o) => o.accountScope === accountScope)
        .sort((a, b) => a.createdAtMs - b.createdAtMs);
    }
    const db = await this.#db();
    const tx = db.transaction("outbox", "readonly");
    const all = await idbReq(tx.objectStore("outbox").getAll()) as OutboxRecord[];
    return all.filter((o) => o.accountScope === accountScope).sort((a, b) => a.createdAtMs - b.createdAtMs);
  }

  async putOutbox(entry: OutboxRecord): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.outbox.set(entry.opId, entry);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("outbox", "readwrite");
    await idbReq(tx.objectStore("outbox").put(entry));
  }

  async deleteOutbox(opId: string): Promise<void> {
    if (this.#useMemoryFallback) {
      this.#mem.outbox.delete(opId);
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("outbox", "readwrite");
    await idbReq(tx.objectStore("outbox").delete(opId));
  }

  // ---- Blobs content-addressed (OPFS com fallback IDB/memória) ----
  async putBlob(bytes: Uint8Array, options: { expectedSha256?: string; driveFileId?: string | null } = {}): Promise<{ sha256: string; bytes: number }> {
    const sha256 = await sha256Hex(bytes);
    if (options.expectedSha256 && sha256 !== options.expectedSha256) {
      throw new Error(`Integridade falhou ao gravar blob local: esperado ${options.expectedSha256}, obtido ${sha256}`);
    }

    if (this.#useMemoryFallback) {
      this.#mem.blobs.set(sha256, new Uint8Array(bytes));
      this.#mem.blobIndex.set(sha256, {
        sha256,
        bytes: bytes.length,
        lastAccessedMs: Date.now(),
        storage: "memory",
        driveFileId: options.driveFileId ?? this.#mem.blobIndex.get(sha256)?.driveFileId ?? null,
      });
      return { sha256, bytes: bytes.length };
    }

    let storage: "opfs" | "idb" = "idb";
    const opfsDir = await getOpfsBlobsDir();
    if (opfsDir) {
      try {
        const tmpName = `${sha256}.tmp`;
        const handle = await opfsDir.getFileHandle(sha256, { create: true });
        const writable = await handle.createWritable();
        await writable.write(bytes as unknown as BufferSource);
        await writable.close();
        try { await opfsDir.removeEntry(tmpName); } catch { /* ok */ }
        storage = "opfs";
      } catch {
        storage = "idb";
      }
    }

    const db = await this.#db();
    if (storage === "idb") {
      const txBlob = db.transaction("blobFallback", "readwrite");
      await idbReq(txBlob.objectStore("blobFallback").put({ sha256, bytes }));
    }
    const txIdx = db.transaction("blobIndex", "readwrite");
    const existing = await idbReq(txIdx.objectStore("blobIndex").get(sha256)) as BlobIndexEntry | undefined;
    await idbReq(txIdx.objectStore("blobIndex").put({
      sha256,
      bytes: bytes.length,
      lastAccessedMs: Date.now(),
      storage,
      driveFileId: options.driveFileId ?? existing?.driveFileId ?? null,
    }));
    return { sha256, bytes: bytes.length };
  }

  async getBlob(sha256: string): Promise<Uint8Array | null> {
    if (this.#useMemoryFallback) {
      const b = this.#mem.blobs.get(sha256);
      if (b) {
        const idx = this.#mem.blobIndex.get(sha256);
        if (idx) idx.lastAccessedMs = Date.now();
        return new Uint8Array(b);
      }
      return null;
    }

    const db = await this.#db();
    const txIdx = db.transaction("blobIndex", "readwrite");
    const idx = await idbReq(txIdx.objectStore("blobIndex").get(sha256)) as BlobIndexEntry | undefined;
    if (!idx) return null;

    if (idx.storage === "opfs") {
      const opfsDir = await getOpfsBlobsDir();
      if (opfsDir) {
        try {
          const handle = await opfsDir.getFileHandle(sha256);
          const file = await handle.getFile();
          const data = new Uint8Array(await file.arrayBuffer());
          idx.lastAccessedMs = Date.now();
          const txUp = db.transaction("blobIndex", "readwrite");
          await idbReq(txUp.objectStore("blobIndex").put(idx));
          return data;
        } catch {
          return null;
        }
      }
    }
    const txBlob = db.transaction("blobFallback", "readonly");
    const row = await idbReq(txBlob.objectStore("blobFallback").get(sha256)) as { bytes: Uint8Array } | undefined;
    return row ? new Uint8Array(row.bytes) : null;
  }

  async hasBlob(sha256: string): Promise<boolean> {
    return (await this.getBlob(sha256)) !== null;
  }

  async getBlobDriveFileId(sha256: string): Promise<string | null> {
    if (this.#useMemoryFallback) {
      return this.#mem.blobIndex.get(sha256)?.driveFileId ?? null;
    }
    const db = await this.#db();
    const tx = db.transaction("blobIndex", "readonly");
    const idx = await idbReq(tx.objectStore("blobIndex").get(sha256)) as BlobIndexEntry | undefined;
    return idx?.driveFileId ?? null;
  }

  async setBlobDriveFileId(sha256: string, driveFileId: string): Promise<void> {
    if (this.#useMemoryFallback) {
      const idx = this.#mem.blobIndex.get(sha256);
      if (idx) idx.driveFileId = driveFileId;
      else this.#mem.blobIndex.set(sha256, { sha256, bytes: 0, lastAccessedMs: Date.now(), storage: "memory", driveFileId });
      return;
    }
    const db = await this.#db();
    const tx = db.transaction("blobIndex", "readwrite");
    const idx = await idbReq(tx.objectStore("blobIndex").get(sha256)) as BlobIndexEntry | undefined;
    if (idx) {
      idx.driveFileId = driveFileId;
      await idbReq(tx.objectStore("blobIndex").put(idx));
    }
  }

  /**
   * GC local LRU: remove apenas blobs recuperáveis (já sincronizados e não fixados offline)
   * até respeitar `maxCacheBytes`. Jamais apaga cópia única de projeto dirty/localOnly/queued.
   */
  async evictLocalCacheLru(accountScope: string, maxCacheBytes: number): Promise<{ evictedCount: number; freedBytes: number }> {
    const projects = await this.listProjects(accountScope);
    const protectedHashes = new Set<string>();
    for (const p of projects) {
      const isProtected = p.keepOffline || p.syncState !== "synced";
      if (!isProtected) continue;
      for (const revId of p.revisionIds) {
        const rev = await this.getRevision(revId);
        if (!rev) continue;
        protectedHashes.add(rev.stateObject.sha256);
        for (const a of rev.assets) protectedHashes.add(a.sha256);
      }
    }

    let entries: BlobIndexEntry[];
    if (this.#useMemoryFallback) {
      entries = [...this.#mem.blobIndex.values()];
    } else {
      const db = await this.#db();
      const tx = db.transaction("blobIndex", "readonly");
      entries = await idbReq(tx.objectStore("blobIndex").getAll()) as BlobIndexEntry[];
    }

    let totalBytes = entries.reduce((sum, e) => sum + e.bytes, 0);
    if (totalBytes <= maxCacheBytes) return { evictedCount: 0, freedBytes: 0 };

    const candidates = entries
      .filter((e) => !protectedHashes.has(e.sha256) && Boolean(e.driveFileId))
      .sort((a, b) => a.lastAccessedMs - b.lastAccessedMs);

    let evictedCount = 0;
    let freedBytes = 0;
    const opfsDir = this.#useMemoryFallback ? null : await getOpfsBlobsDir();

    for (const c of candidates) {
      if (totalBytes <= maxCacheBytes) break;
      if (this.#useMemoryFallback) {
        this.#mem.blobs.delete(c.sha256);
        this.#mem.blobIndex.delete(c.sha256);
      } else {
        if (c.storage === "opfs" && opfsDir) {
          try { await opfsDir.removeEntry(c.sha256); } catch { /* ok */ }
        }
        const db = await this.#db();
        const tx = db.transaction(["blobFallback", "blobIndex"], "readwrite");
        await idbReq(tx.objectStore("blobFallback").delete(c.sha256));
        await idbReq(tx.objectStore("blobIndex").delete(c.sha256));
      }
      totalBytes -= c.bytes;
      freedBytes += c.bytes;
      evictedCount++;
    }

    return { evictedCount, freedBytes };
  }
}
