/**
 * Motor Web do SLT Cloud Sync (`CloudSyncEngine`).
 *
 * Responsabilidades:
 * - Gerencia sessão autenticada (cookie HttpOnly no navegador ou Bearer em testes),
 *   token Google curto exclusivamente em memória (jamais em localStorage/SW/IndexedDB).
 * - Isolamento estrito por conta (`accountId` = hash de `sub`); pausa e limpa tokens em memória ao trocar conta.
 * - Push/Pull incremental com deduplicação de blobs, upload resumable direto ao Drive,
 *   download sob demanda com verificação SHA-256, conflitos sem sobrescrita silenciosa.
 * - Lixeira universal (90 dias), restauração e exclusão definitiva.
 * - Exportação, verificação e importação de backups portáveis `.sltbackup` 100% funcionais mesmo desconectado.
 * - Consulta real de quota Google via `about.get` + estimativa separada do Converter.
 */

import {
  DRIVE_OBJECT_KINDS,
  ERROR_CODES,
  LIFECYCLE_STATES,
  buildDriveAppProperties,
  buildDriveObjectName,
  canonicalizeJson,
  computeReclaimableBytes,
  computeTrashPurgeAfter,
  createHlc,
  createPortableBackup,
  generateUuid,
  isModuleVisibleOnPlatform,
  isSettingSyncable,
  materializeIncrementalChain,
  decideLastWriterWins,
  planForkMerge,
  nowUtcRfc3339,
  readAndVerifyPortableBackup,
  sha256Hex,
  splitPlatformSuffixTitle,
  tickHlc,
  utf8Decode,
  utf8Encode,
  type BackupKind,
  type ProjectManifest,
  type SettingRecord,
  type SyncState,
  type TrashEntry,
} from "../../packages/cloud-sync-contracts/index.mjs";
import { DriveTransport, DriveTransportError, type DriveQuotaInfo } from "./drive-transport.ts";
import { discoverExistingOpfsMusicProjects, getWebModuleAdapter } from "./adapters.ts";
import { guessMimeFromName, isSafeRelPath } from "./opfs-studios.ts";
import {
  atualizarProgressoRecuperavel,
  concluirTrabalhoRecuperavel,
  registrarTrabalhoRecuperavel,
} from "../recuperacao.ts";
import {
  LocalCloudSyncStore,
  type ClientSyncPreferences,
  type LocalProjectRecord,
  type OutboxRecord,
} from "./local-store.ts";

export interface CloudSessionInfo {
  authenticated: boolean;
  accountId: string | null;
  deviceId: string | null;
  emailMasked: string | null;
  driveNamespace: string | null;
  generation: number;
  maintenanceEnabled: boolean;
  grantStatus: string;
  lastGrantError: string | null;
  deletionPending: boolean;
  deletionRequestedAt: number | null;
  deletionScheduledFor: number | null;
}

export interface TransferProgress {
  opId: string;
  projectId: string;
  direction: "upload" | "download" | "backup";
  phase?: string;
  detail?: string;
  bytesTransferred: number;
  totalBytes: number;
  percent: number;
  startedAtMs: number;
  bytesPerSecond: number | null;
  etaSeconds: number | null;
  status: "running" | "paused" | "cancelled" | "done" | "error";
}

export interface ConverterStorageBreakdown {
  totalUniqueBytes: number;
  byModuleBytes: Record<string, number>;
  trashReclaimableBytes: number;
  sharedAssetsCount: number;
}

export interface CloudSyncEngineOptions {
  apiBase?: string;
  fetchImpl?: typeof fetch;
  drive?: DriveTransport;
  store?: LocalCloudSyncStore;
  bearerToken?: string | null;
  deviceId?: string;
  platform?: "web" | "windows" | "android";
}

/** Instante da edição de uma revisão: `extensions.editedAtMs`, senão a data de criação. */
function editedAtOfManifest(manifest: { createdAt?: string; extensions?: unknown } | null | undefined, fallbackMs = 0): number {
  if (!manifest) return fallbackMs;
  const ext = manifest.extensions as { editedAtMs?: unknown } | undefined;
  const e = Number(ext?.editedAtMs);
  if (Number.isFinite(e) && e > 0) return e;
  const c = manifest.createdAt ? Date.parse(manifest.createdAt) : NaN;
  return Number.isFinite(c) && c > 0 ? c : fallbackMs;
}

interface DiskStateEntry {
  /** Impressão digital rápida: estado + nome/tamanho/data das mídias (sem ler o conteúdo delas). */
  qfp: string;
  /** Revisão do catálogo que esse conteúdo representa. */
  rev: string | null;
}

/** Mídia de um projeto do estúdio: lida do disco, ou só referenciada pelo hash quando não mudou. */
interface OpfsAsset {
  role: string;
  mime: string;
  bytes: Uint8Array;
  originalName: string;
  knownSha256?: string;
  size?: number;
}

interface FileShaEntry { s: number; m: number; h: string }

const FILE_SHA_STORAGE_KEY = "slt_cloud_file_sha";
const FILE_SHA_MAX_ENTRIES = 4000;

interface OpfsCandidate {
  key: string;
  moduleId: "music-studio" | "video-studio" | "image-editor";
  projectId: string;
  qfp: string;
  /** Última alteração no navegador (estado ou mídia): base da regra "a última alteração vale". */
  editedAtMs: number;
  load: () => Promise<{
    title: string;
    state: Record<string, unknown>;
    assets: Array<OpfsAsset>;
    migrationId: string;
  } | null>;
}

export class CloudSyncEngine {
  readonly #apiBase: string;
  readonly #fetch: typeof fetch;
  readonly #drive: DriveTransport;
  readonly #store: LocalCloudSyncStore;
  readonly #platform: "web" | "windows" | "android";
  readonly #listeners = new Set<() => void>();
  #bearerToken: string | null;
  #deviceId: string;

  // Token Google curto EXCLUSIVAMENTE em memória
  #googleAccessToken: string | null = null;
  #googleTokenExpiresAt = 0;

  #session: CloudSessionInfo = {
    authenticated: false,
    accountId: null,
    deviceId: null,
    emailMasked: null,
    driveNamespace: null,
    generation: 1,
    maintenanceEnabled: false,
    grantStatus: "disconnected",
    lastGrantError: null,
    deletionPending: false,
    deletionRequestedAt: null,
    deletionScheduledFor: null,
  };

  #quota: DriveQuotaInfo | null = null;
  #activeTransfer: TransferProgress | null = null;
  #abortController: AbortController | null = null;
  #paused = false;
  #syncing = false;
  #pollTimer: ReturnType<typeof setTimeout> | null = null;
  #lastHlc = createHlc(0, 0, "local");
  readonly #memDiskState = new Map<string, Record<string, DiskStateEntry>>();
  #fileShaCache: Map<string, FileShaEntry> | null = null;
  /** Leituras de mídia feitas pela indexação (diagnóstico e testes). */
  mediaReads = 0;

  constructor(options: CloudSyncEngineOptions = {}) {
    this.#apiBase = (options.apiBase ?? "").replace(/\/+$/, "");
    this.#fetch = options.fetchImpl ?? ((input, init) => fetch(input, init));
    this.#drive = options.drive ?? new DriveTransport({ fetchImpl: this.#fetch });
    this.#store = options.store ?? new LocalCloudSyncStore();
    this.#platform = options.platform ?? "web";
    this.#bearerToken = options.bearerToken ?? null;
    this.#deviceId = options.deviceId ?? generateUuid();
  }

  get platform(): "web" | "windows" | "android" {
    return this.#platform;
  }

  get store(): LocalCloudSyncStore {
    return this.#store;
  }

  get session(): CloudSessionInfo {
    return { ...this.#session };
  }

  get quota(): DriveQuotaInfo | null {
    return this.#quota ? { ...this.#quota } : null;
  }

  get activeTransfer(): TransferProgress | null {
    return this.#activeTransfer ? { ...this.#activeTransfer } : null;
  }

  get accountScope(): string {
    return this.#session.authenticated && this.#session.accountId ? this.#session.accountId : "local";
  }

  get isSyncing(): boolean {
    return this.#syncing;
  }

  subscribe(listener: () => void): () => void {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  #emit(): void {
    for (const l of this.#listeners) {
      try { l(); } catch { /* não quebrar observadores */ }
    }
  }

  async #apiFetch(path: string, init: RequestInit = {}): Promise<Response> {
    const headers = new Headers(init.headers);
    if (this.#bearerToken) headers.set("Authorization", `Bearer ${this.#bearerToken}`);
    if (init.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
    return this.#fetch(`${this.#apiBase}${path}`, {
      ...init,
      headers,
      credentials: this.#bearerToken ? "omit" : "same-origin",
    });
  }

  async refreshSession(): Promise<CloudSessionInfo> {
    try {
      const res = await this.#apiFetch("/api/cloud-sync/v1/session", { method: "GET" });
      if (!res.ok) {
        this.#clearMemoryCredentials();
        this.#session = {
          authenticated: false,
          accountId: null,
          deviceId: null,
          emailMasked: null,
          driveNamespace: null,
          generation: 1,
          maintenanceEnabled: false,
          grantStatus: res.status === 503 ? "unavailable" : "disconnected",
          lastGrantError: res.status === 503 ? ERROR_CODES.COORDINATOR_UNAVAILABLE : null,
          deletionPending: false,
          deletionRequestedAt: null,
          deletionScheduledFor: null,
        };
        this.#emit();
        return this.session;
      }
      const data = await res.json() as {
        accountId: string;
        deviceId: string;
        emailMasked: string;
        driveNamespace: string;
        generation: number;
        maintenanceEnabled: boolean;
        grantStatus: string;
        lastGrantError: string | null;
        deletionPending?: boolean;
        deletionRequestedAt?: number | null;
        deletionScheduledFor?: number | null;
      };

      // Troca de conta detectada: pausa transferências e invalida tokens em memória
      if (this.#session.accountId && this.#session.accountId !== data.accountId) {
        this.cancelActiveTransfer();
        this.#clearMemoryCredentials();
      }

      this.#deviceId = data.deviceId || this.#deviceId;
      this.#session = {
        authenticated: true,
        accountId: data.accountId,
        deviceId: data.deviceId,
        emailMasked: data.emailMasked,
        driveNamespace: data.driveNamespace,
        generation: data.generation,
        maintenanceEnabled: data.maintenanceEnabled,
        grantStatus: data.grantStatus,
        lastGrantError: data.lastGrantError,
        deletionPending: Boolean(data.deletionPending),
        deletionRequestedAt: typeof data.deletionRequestedAt === "number" ? data.deletionRequestedAt : null,
        deletionScheduledFor: typeof data.deletionScheduledFor === "number" ? data.deletionScheduledFor : null,
      };
      this.#emit();
      return this.session;
    } catch {
      // Modo offline/degradado: mantém trabalho local operante
      this.#emit();
      return this.session;
    }
  }

  #clearMemoryCredentials(): void {
    this.#googleAccessToken = null;
    this.#googleTokenExpiresAt = 0;
  }

  async #getGoogleAccessToken(forceRefresh = false): Promise<string> {
    const now = Date.now();
    if (!forceRefresh && this.#googleAccessToken && now < this.#googleTokenExpiresAt - 60_000) {
      return this.#googleAccessToken;
    }
    const res = await this.#apiFetch("/api/cloud-sync/v1/auth/access-token", { method: "POST" });
    if (!res.ok) {
      const err = await res.json().catch(() => ({})) as { error?: string; message?: string };
      this.#clearMemoryCredentials();
      if (res.status === 401 || err.error === ERROR_CODES.TOKEN_REVOKED) {
        this.#session.grantStatus = "revoked";
        this.#session.lastGrantError = err.error ?? ERROR_CODES.UNAUTHORIZED;
        this.#emit();
      }
      throw new DriveTransportError(err.error ?? ERROR_CODES.UNAUTHORIZED, err.message ?? "Reautorização Google necessária.", res.status);
    }
    const data = await res.json() as { accessToken: string; expiresIn: number };
    this.#googleAccessToken = data.accessToken;
    this.#googleTokenExpiresAt = now + (data.expiresIn ?? 3000) * 1000;
    return this.#googleAccessToken;
  }

  getLoginUrl(options: { returnTo?: string; forceConsent?: boolean } = {}): string {
    const qs = new URLSearchParams({
      platform: "web",
      returnTo: options.returnTo ?? "/cloud-sync",
    });
    if (options.forceConsent) qs.set("consent", "1");
    return `${this.#apiBase}/api/cloud-sync/v1/auth/start?${qs.toString()}`;
  }

  async logoutThisDevice(): Promise<void> {
    this.cancelActiveTransfer();
    this.stopPolling();
    try {
      await this.#apiFetch("/api/cloud-sync/v1/session/logout", { method: "POST" });
    } finally {
      this.#clearMemoryCredentials();
      this.#session = {
        authenticated: false,
        accountId: null,
        deviceId: null,
        emailMasked: null,
        driveNamespace: null,
        generation: 1,
        maintenanceEnabled: false,
        grantStatus: "disconnected",
        lastGrantError: null,
        deletionPending: false,
        deletionRequestedAt: null,
        deletionScheduledFor: null,
      };
      this.#quota = null;
      this.#emit();
    }
  }

  async disconnectGoogleAccount(options: { deleteCloudData?: boolean; confirmPhrase?: string } = {}): Promise<{ deletedCloudObjects: number }> {
    this.cancelActiveTransfer();
    this.stopPolling();
    const res = await this.#apiFetch("/api/cloud-sync/v1/account/disconnect", {
      method: "POST",
      body: JSON.stringify({
        revokeGoogleGrant: true,
        deleteCloudData: Boolean(options.deleteCloudData),
        confirmPhrase: options.confirmPhrase,
      }),
    });
    const data = await res.json().catch(() => ({})) as { deletedCloudObjects?: number; error?: string; message?: string };
    if (!res.ok) throw new Error(data.message ?? data.error ?? "Falha ao desconectar conta Google.");
    this.#clearMemoryCredentials();
    this.#session = {
      authenticated: false,
      accountId: null,
      deviceId: null,
      emailMasked: null,
      driveNamespace: null,
      generation: 1,
      maintenanceEnabled: false,
      grantStatus: "revoked",
      lastGrantError: null,
      deletionPending: false,
      deletionRequestedAt: null,
      deletionScheduledFor: null,
    };
    this.#quota = null;
    this.#emit();
    return { deletedCloudObjects: data.deletedCloudObjects ?? 0 };
  }

  /**
   * Solicita o código de 8 caracteres para exclusão da conta do SLT Cloud Sync.
   * O código é enviado ao e-mail da conta Google conectada (nunca salvo no servidor).
   */
  async requestAccountDeletion(): Promise<{ sent: boolean; emailMasked: string; expiresAt: number; maxAttempts: number }> {
    const res = await this.#apiFetch("/api/cloud-sync/v1/account/delete/request", {
      method: "POST",
      body: JSON.stringify({}),
    });
    const data = await res.json().catch(() => ({})) as {
      sent?: boolean;
      emailMasked?: string;
      expiresAt?: number;
      maxAttempts?: number;
      error?: string;
      message?: string;
    };
    if (!res.ok) {
      throw new Error(data.message ?? data.error ?? "Não foi possível enviar o código de confirmação.");
    }
    return {
      sent: Boolean(data.sent),
      emailMasked: data.emailMasked ?? this.#session.emailMasked ?? "***",
      expiresAt: Number(data.expiresAt ?? 0),
      maxAttempts: Number(data.maxAttempts ?? 5),
    };
  }

  /**
   * Confirma o código de 8 caracteres e coloca a conta em exclusão pendente por 30 dias.
   * Pausa imediatamente a sincronização e interrompe transferências ativas.
   */
  async confirmAccountDeletion(code: string): Promise<{
    deletionPending: boolean;
    deletionRequestedAt: number;
    deletionScheduledFor: number;
    scheduledDateLabel: string;
  }> {
    const res = await this.#apiFetch("/api/cloud-sync/v1/account/delete/confirm", {
      method: "POST",
      body: JSON.stringify({ code }),
    });
    const data = await res.json().catch(() => ({})) as {
      deletionPending?: boolean;
      deletionRequestedAt?: number;
      deletionScheduledFor?: number;
      scheduledDateLabel?: string;
      error?: string;
      message?: string;
    };
    if (!res.ok) {
      throw new Error(data.message ?? data.error ?? "Código inválido ou vencido.");
    }
    this.cancelActiveTransfer();
    this.stopPolling();
    this.#clearMemoryCredentials();
    this.#session = {
      ...this.#session,
      deletionPending: true,
      deletionRequestedAt: Number(data.deletionRequestedAt ?? Date.now()),
      deletionScheduledFor: Number(data.deletionScheduledFor ?? 0),
    };
    this.#emit();
    return {
      deletionPending: true,
      deletionRequestedAt: this.#session.deletionRequestedAt!,
      deletionScheduledFor: this.#session.deletionScheduledFor!,
      scheduledDateLabel: data.scheduledDateLabel ?? "",
    };
  }

  /**
   * Desfaz a exclusão pendente dentro do prazo de 30 dias e reativa a sincronização.
   */
  async cancelAccountDeletion(): Promise<{ deletionPending: boolean; cancelled: boolean }> {
    const res = await this.#apiFetch("/api/cloud-sync/v1/account/delete/cancel", {
      method: "POST",
      body: JSON.stringify({}),
    });
    const data = await res.json().catch(() => ({})) as {
      deletionPending?: boolean;
      cancelled?: boolean;
      error?: string;
      message?: string;
    };
    if (!res.ok) {
      throw new Error(data.message ?? data.error ?? "Não foi possível desfazer a exclusão.");
    }
    this.#session = {
      ...this.#session,
      deletionPending: false,
      deletionRequestedAt: null,
      deletionScheduledFor: null,
    };
    this.#emit();
    return { deletionPending: false, cancelled: Boolean(data.cancelled) };
  }

  async listDevices(): Promise<Array<{ deviceId: string; platform: string; label: string; appVersion: string; lastSeenAt: number; revoked: boolean; current: boolean }>> {
    const res = await this.#apiFetch("/api/cloud-sync/v1/devices", { method: "GET" });
    if (!res.ok) return [];
    const data = await res.json() as { devices?: Array<{ deviceId: string; platform: string; label: string; appVersion: string; lastSeenAt: number; revoked: boolean; current: boolean }> };
    return data.devices ?? [];
  }

  async revokeDevice(deviceId: string): Promise<boolean> {
    const res = await this.#apiFetch("/api/cloud-sync/v1/devices/revoke", {
      method: "POST",
      body: JSON.stringify({ deviceId }),
    });
    return res.ok;
  }

  async refreshQuota(): Promise<DriveQuotaInfo | null> {
    if (!this.#session.authenticated || this.#session.deletionPending) return null;
    try {
      const token = await this.#getGoogleAccessToken();
      this.#quota = await this.#drive.getAboutQuota(token);
      this.#emit();
      return this.#quota;
    } catch {
      return null;
    }
  }

  async computeConverterBreakdown(): Promise<ConverterStorageBreakdown> {
    const scope = this.accountScope;
    const projects = await this.#store.listProjects(scope);
    const seenAll = new Set<string>();
    const hashCount = new Map<string, number>();
    const byModuleBytes: Record<string, number> = {};
    const revisionsById = new Map<string, ProjectManifest>();
    const blobSizes = new Map<string, number>();

    for (const p of projects) {
      if (p.lifecycle === LIFECYCLE_STATES.PURGED) continue;
      let modSum = 0;
      const seenMod = new Set<string>();
      for (const revId of p.revisionIds) {
        const rev = await this.#store.getRevision(revId);
        if (!rev) continue;
        revisionsById.set(revId, rev);
        const add = (sha: string, bytes: number) => {
          blobSizes.set(sha, bytes);
          seenAll.add(sha);
          hashCount.set(sha, (hashCount.get(sha) ?? 0) + 1);
          if (!seenMod.has(sha)) {
            seenMod.add(sha);
            modSum += bytes;
          }
        };
        add(rev.stateObject.sha256, rev.stateObject.bytes);
        for (const a of rev.assets) add(a.sha256, a.bytes);
      }
      byModuleBytes[p.moduleId] = (byModuleBytes[p.moduleId] ?? 0) + modSum;
    }

    let totalUniqueBytes = 0;
    for (const h of seenAll) totalUniqueBytes += blobSizes.get(h) ?? 0;

    const trashedIds = projects.filter((p) => p.lifecycle === LIFECYCLE_STATES.TRASHED).map((p) => p.projectId);
    const trashReclaimableBytes = computeReclaimableBytes({
      targetProjectIds: trashedIds,
      projects,
      revisionsById,
      blobSizesByHash: blobSizes,
    });
    const sharedAssetsCount = [...hashCount.values()].filter((c) => c > 1).length;

    return { totalUniqueBytes, byModuleBytes, trashReclaimableBytes, sharedAssetsCount };
  }

  /**
   * Salva um projeto localmente primeiro (local-first atômico) e enfileira no outbox idempotente.
   * Nunca marca como `synced` antes da confirmação durável do coordenador.
   */
  async saveProjectLocal(params: {
    projectId?: string;
    moduleId: string;
    title: string;
    state: Record<string, unknown>;
    assets?: Array<{ role: string; mime: string; bytes: Uint8Array; required?: boolean; originalName?: string; knownSha256?: string; size?: number }>;
    keepOffline?: boolean;
    migrationId?: string | null;
    queueForCloud?: boolean;
    /** Instante da última alteração (padrão: agora). Vai em `extensions.editedAtMs` do manifesto. */
    editedAtMs?: number;
  }): Promise<{ project: LocalProjectRecord; manifest: ProjectManifest }> {
    const scope = this.accountScope;
    const adapter = getWebModuleAdapter(params.moduleId);
    const existing = params.projectId ? await this.#store.getProject(scope, params.projectId) : null;
    const baseRevisionId = existing?.headRevisionId ?? null;
    const parents = baseRevisionId ? [baseRevisionId] : [];

    const serialized = await adapter.serialize({
      projectId: params.projectId,
      title: params.title,
      state: params.state,
      assets: params.assets,
      parents,
      authorDeviceId: this.#deviceId,
    });
    serialized.manifest.extensions = {
      ...((serialized.manifest.extensions as Record<string, unknown> | undefined) ?? {}),
      editedAtMs: params.editedAtMs && params.editedAtMs > 0 ? params.editedAtMs : Date.now(),
    };

    // Persiste estado e assets localmente de forma content-addressed
    await this.#store.putBlob(serialized.stateBytes, { expectedSha256: serialized.manifest.stateObject.sha256 });
    let totalBytes = serialized.stateBytes.length;
    for (const [hash, bytes] of Object.entries(serialized.assetsBytes)) {
      await this.#store.putBlob(bytes, { expectedSha256: hash });
      totalBytes += bytes.length;
    }
    await this.#store.putRevision(serialized.manifest);

    const revIds = [...new Set([...(existing?.revisionIds ?? []), serialized.manifest.revisionId])];
    const shouldQueue = Boolean(params.queueForCloud ?? this.#session.authenticated);
    const syncState: SyncState = shouldQueue ? "queued" : "localOnly";

    const record: LocalProjectRecord = {
      projectId: serialized.manifest.projectId,
      accountScope: scope,
      moduleId: params.moduleId,
      title: serialized.manifest.title,
      lifecycle: LIFECYCLE_STATES.ACTIVE,
      syncState,
      headRevisionId: serialized.manifest.revisionId,
      conflictHeads: existing?.conflictHeads ?? [],
      revisionIds: revIds,
      localAvailable: true,
      keepOffline: params.keepOffline ?? existing?.keepOffline ?? true,
      updatedAt: serialized.manifest.createdAt,
      lastSyncedAt: existing?.lastSyncedAt ?? null,
      lastError: null,
      estimatedBytes: totalBytes,
      migrationId: params.migrationId ?? existing?.migrationId ?? null,
    };
    await this.#store.putProject(record);

    if (shouldQueue) {
      const opId = generateUuid();
      const outboxEntry: OutboxRecord = {
        opId,
        accountScope: scope,
        kind: "project",
        entityId: record.projectId,
        baseRevisionId,
        payload: {
          projectId: record.projectId,
          moduleId: record.moduleId,
          revisionId: serialized.manifest.revisionId,
          parents,
          baseRevisionId,
          stateObject: serialized.manifest.stateObject,
          assets: serialized.manifest.assets,
        },
        attempts: 0,
        status: "queued",
        lastError: null,
        resumableSessions: {},
        createdAtMs: Date.now(),
        updatedAtMs: Date.now(),
      };
      await this.#store.putOutbox(outboxEntry);
    }

    this.#emit();
    return { project: record, manifest: serialized.manifest };
  }

  /**
   * Salva uma configuração sincronizável com relógio HLC e enfileira no outbox.
   */
  async setSyncableSetting(key: string, value: unknown, options: { scope?: "global" | "module" | "project"; moduleId?: string | null; projectId?: string | null; tombstone?: boolean } = {}): Promise<SettingRecord> {
    if (!isSettingSyncable(key)) {
      throw new Error(`Chave estritamente local não pode ser sincronizada: ${key}`);
    }
    this.#lastHlc = tickHlc(this.#lastHlc, Date.now(), this.#deviceId);
    const rec: SettingRecord = {
      key,
      scope: options.scope ?? "global",
      moduleId: options.moduleId ?? null,
      projectId: options.projectId ?? null,
      value: options.tombstone ? null : value,
      schemaVersion: 1,
      hlc: this.#lastHlc,
      tombstone: Boolean(options.tombstone),
    };
    const accountScope = this.accountScope;
    await this.#store.putSetting(accountScope, rec);
    if (this.#session.authenticated) {
      await this.#store.putOutbox({
        opId: generateUuid(),
        accountScope,
        kind: "settings",
        entityId: key,
        baseRevisionId: null,
        payload: { records: [rec] },
        attempts: 0,
        status: "queued",
        lastError: null,
        resumableSessions: {},
        createdAtMs: Date.now(),
        updatedAtMs: Date.now(),
      });
    }
    this.#emit();
    return rec;
  }

  async getSyncableSetting(key: string, options: { scope?: "global" | "module" | "project"; moduleId?: string | null; projectId?: string | null } = {}): Promise<SettingRecord | undefined> {
    const scope = options.scope ?? "global";
    const moduleId = options.moduleId ?? null;
    const projectId = options.projectId ?? null;
    const records = await this.#store.listSettings(this.accountScope);
    return records.filter((record) => record.key === key && record.scope === scope && (record.moduleId ?? null) === moduleId && (record.projectId ?? null) === projectId)
      .sort((a, b) => b.hlc.wallMs - a.hlc.wallMs)[0];
  }

  /**
   * Move um projeto para a lixeira (global e por módulo; retenção 90 dias UTC).
   */
  async moveToTrash(projectId: string): Promise<TrashEntry> {
    const scope = this.accountScope;
    const proj = await this.#store.getProject(scope, projectId);
    if (!proj) throw new Error("Projeto não encontrado.");

    const nowMs = Date.now();
    const purgeAfterMs = computeTrashPurgeAfter(nowMs);
    const entry: TrashEntry = {
      projectId: proj.projectId,
      moduleId: proj.moduleId,
      title: proj.title,
      lastRevisionId: proj.headRevisionId ?? "",
      deletedAt: nowUtcRfc3339(nowMs),
      deletedAtMs: nowMs,
      purgeAfter: nowUtcRfc3339(purgeAfterMs),
      purgeAfterMs,
      lifecycle: LIFECYCLE_STATES.TRASHED,
      generation: this.#session.generation,
      estimatedBytes: proj.estimatedBytes,
    };

    await this.#store.putProject({ ...proj, lifecycle: LIFECYCLE_STATES.TRASHED, syncState: this.#session.authenticated ? "queued" : "trashed" });
    await this.#store.putTrash(scope, entry);

    if (this.#session.authenticated) {
      await this.#store.putOutbox({
        opId: generateUuid(),
        accountScope: scope,
        kind: "trash",
        entityId: projectId,
        baseRevisionId: proj.headRevisionId,
        payload: { projectId },
        attempts: 0,
        status: "queued",
        lastError: null,
        resumableSessions: {},
        createdAtMs: nowMs,
        updatedAtMs: nowMs,
      });
    }
    this.#emit();
    return entry;
  }

  async restoreFromTrash(projectIds: string[]): Promise<void> {
    const scope = this.accountScope;
    if (this.#session.authenticated) {
      const res = await this.#apiFetch("/api/cloud-sync/v1/trash/restore", {
        method: "POST",
        body: JSON.stringify({ opId: generateUuid(), projectIds, generation: this.#session.generation }),
      });
      if (!res.ok) throw new Error("Não foi possível restaurar item na nuvem (pode ter vencido os 90 dias).");
    }
    for (const id of projectIds) {
      const proj = await this.#store.getProject(scope, id);
      if (proj && proj.lifecycle === LIFECYCLE_STATES.TRASHED) {
        await this.#store.putProject({ ...proj, lifecycle: LIFECYCLE_STATES.ACTIVE, syncState: this.#session.authenticated ? "synced" : "localOnly" });
      }
      await this.#store.deleteTrash(scope, id);
    }
    this.#emit();
  }

  async purgeFromTrash(projectIds: string[]): Promise<void> {
    const scope = this.accountScope;
    if (projectIds.length === 0) return;
    if (this.#session.authenticated) {
      const res = await this.#apiFetch("/api/cloud-sync/v1/trash/purge", {
        method: "POST",
        body: JSON.stringify({ opId: generateUuid(), projectIds, generation: this.#session.generation }),
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({})) as { message?: string };
        throw new Error(err.message ?? "Falha ao excluir definitivamente na nuvem.");
      }
    }
    const now = nowUtcRfc3339();
    for (const id of projectIds) {
      const proj = await this.#store.getProject(scope, id);
      if (proj) {
        await this.#store.putProject({ ...proj, lifecycle: LIFECYCLE_STATES.PURGED, syncState: "purged", headRevisionId: null });
      }
      await this.#store.deleteTrash(scope, id);
      await this.#store.putTombstone(scope, {
        entityId: id,
        entityKind: "project",
        generation: this.#session.generation,
        sequence: 0,
        purgedAt: now,
      });
    }
    this.#emit();
  }

  pauseTransfers(): void {
    this.#paused = true;
    if (this.#activeTransfer) this.#activeTransfer.status = "paused";
    this.#emit();
  }

  resumeTransfers(): void {
    this.#paused = false;
    void this.syncNow();
  }

  cancelActiveTransfer(): void {
    this.#abortController?.abort();
    this.#abortController = null;
    if (this.#activeTransfer) {
      this.#activeTransfer.status = "cancelled";
      this.#activeTransfer = null;
    }
    this.#emit();
  }

  /**
   * Executa um ciclo completo Push (outbox) + Pull (changes) + GC local LRU.
   */
  async syncNow(options?: { mode?: "sync" | "backup" }): Promise<{ pushed: number; pulled: number; errors: string[] }> {
    if (!this.#session.authenticated || this.#syncing || this.#paused) {
      return { pushed: 0, pulled: 0, errors: [] };
    }
    if (this.#session.deletionPending) {
      return { pushed: 0, pulled: 0, errors: ["A sincronização está pausada porque sua conta do SLT Cloud Sync está em exclusão pendente."] };
    }
    if (typeof navigator !== "undefined" && navigator.onLine === false) {
      return { pushed: 0, pulled: 0, errors: ["Dispositivo offline; alterações mantidas na fila local."] };
    }

    const mode = options?.mode === "backup" ? "backup" : "sync";
    const recoveryId = mode === "backup" ? "cloud-backup" : "cloud-sync";
    let cancelledByGuard = false;
    if (typeof window !== "undefined") {
      registrarTrabalhoRecuperavel({
        id: recoveryId,
        kind: mode === "backup" ? "cloud-backup" : "cloud-sync",
        title: mode === "backup" ? "Backup na nuvem SLT Cloud" : "Sincronização SLT Cloud",
        route: "/cloud-sync",
        payload: { mode },
        onCancel: () => {
          cancelledByGuard = true;
          this.cancelActiveTransfer();
        },
      });
    }

    this.#syncing = true;
    this.#emit();
    const scope = this.accountScope;
    const errors: string[] = [];
    let pushed = 0;
    let pulled = 0;

    const updateDownloadProgress = (
      projectId: string,
      title: string,
      doneBytes: number,
      totalBytes: number,
      startedAtMs: number,
      fileLabel: string,
    ) => {
      const elapsedSec = (Date.now() - startedAtMs) / 1000;
      const bps = elapsedSec >= 0.4 && doneBytes > 0 ? doneBytes / elapsedSec : null;
      const eta = bps && bps > 1 && totalBytes > doneBytes ? Math.ceil((totalBytes - doneBytes) / bps) : null;
      const rawPct = totalBytes > 0 ? (doneBytes * 100) / totalBytes : 0;
      const pct = totalBytes > 0 && doneBytes < totalBytes ? Math.min(99.9, rawPct) : Math.min(100, rawPct);
      this.#activeTransfer = {
        opId: "pull",
        projectId,
        direction: "download",
        phase: "Baixando do Google Drive",
        detail: `"${title}" · ${fileLabel}`,
        bytesTransferred: doneBytes,
        totalBytes,
        percent: pct,
        startedAtMs,
        bytesPerSecond: bps,
        etaSeconds: eta,
        status: "running",
      };
      if (typeof window !== "undefined") {
        atualizarProgressoRecuperavel(recoveryId, Math.round(pct), "Baixando do Google Drive");
      }
      this.#emit();
    };

    try {
      this.#activeTransfer = {
        opId: "sync-prep",
        projectId: "",
        direction: "backup",
        phase: "Preparando sincronização",
        detail: "Verificando projetos locais (Música, Vídeo e Imagem)…",
        bytesTransferred: 0,
        totalBytes: 0,
        percent: 0,
        startedAtMs: Date.now(),
        bytesPerSecond: null,
        etaSeconds: null,
        status: "running",
      };
      this.#emit();
      await this.ingestAllLocalProjects().catch(() => 0);

      const accessToken = await this.#getGoogleAccessToken();
      const namespace = this.#session.driveNamespace ?? "slt-converter-v1";

      // 1. Push Outbox
      const outbox = await this.#store.listOutbox(scope);
      for (const item of outbox) {
        if (this.#paused || cancelledByGuard) break;
        try {
          if (item.kind === "project") {
            await this.#pushProjectOutboxItem(item, accessToken, namespace);
          } else if (item.kind === "settings") {
            const res = await this.#apiFetch("/api/cloud-sync/v1/commits", {
              method: "POST",
              headers: { "Idempotency-Key": item.opId },
              body: JSON.stringify({ kind: "settings", opId: item.opId, generation: this.#session.generation, records: item.payload.records }),
            });
            if (!res.ok) throw new Error(`Falha ao sincronizar configurações (HTTP ${res.status})`);
          } else if (item.kind === "trash") {
            const res = await this.#apiFetch("/api/cloud-sync/v1/commits", {
              method: "POST",
              headers: { "Idempotency-Key": item.opId },
              body: JSON.stringify({ kind: "trash", opId: item.opId, generation: this.#session.generation, projectId: item.payload.projectId }),
            });
            if (!res.ok && res.status !== 404 && res.status !== 409) throw new Error(`Falha ao sincronizar lixeira (HTTP ${res.status})`);
            const nowTrashMs = Date.now();
            const data = res.ok
              ? await res.json() as { deletedAt: string; deletedAtMs: number; purgeAfter: string; purgeAfterMs: number }
              : {
                deletedAt: nowUtcRfc3339(nowTrashMs),
                deletedAtMs: nowTrashMs,
                purgeAfter: nowUtcRfc3339(computeTrashPurgeAfter(nowTrashMs)),
                purgeAfterMs: computeTrashPurgeAfter(nowTrashMs),
              };
            const proj = await this.#store.getProject(scope, item.entityId);
            if (proj) {
              await this.#store.putProject({ ...proj, lifecycle: LIFECYCLE_STATES.TRASHED, syncState: "trashed" });
              await this.#store.putTrash(scope, {
                projectId: proj.projectId,
                moduleId: proj.moduleId,
                title: proj.title,
                lastRevisionId: proj.headRevisionId ?? "",
                deletedAt: data.deletedAt,
                deletedAtMs: data.deletedAtMs,
                purgeAfter: data.purgeAfter,
                purgeAfterMs: data.purgeAfterMs,
                lifecycle: LIFECYCLE_STATES.TRASHED,
                generation: this.#session.generation,
                estimatedBytes: proj.estimatedBytes,
              });
            }
          }
          await this.#store.deleteOutbox(item.opId);
          pushed++;
        } catch (err) {
          const msg = err instanceof Error ? err.message : "Erro ao sincronizar item.";
          errors.push(msg);
          const isPermanent = err instanceof DriveTransportError && !err.retryable && err.httpStatus !== 401;
          await this.#store.putOutbox({
            ...item,
            attempts: item.attempts + 1,
            status: isPermanent ? "failedPermanent" : "failedRetryable",
            lastError: msg,
            updatedAtMs: Date.now(),
          });
          if (item.kind === "project") {
            const proj = await this.#store.getProject(scope, item.entityId);
            if (proj) {
              const st: SyncState = err instanceof DriveTransportError && err.code === ERROR_CODES.QUOTA_EXCEEDED
                ? "quotaExceeded"
                : err instanceof DriveTransportError && err.httpStatus === 401
                  ? "authRequired"
                  : isPermanent ? "failedPermanent" : "failedRetryable";
              await this.#store.putProject({ ...proj, syncState: st, lastError: msg });
            }
          }
        }
      }

      // 2. Pull state & incremental changes
      const stateRes = await this.#apiFetch("/api/cloud-sync/v1/state", { method: "GET" });
      if (stateRes.ok) {
        const remote = await stateRes.json() as {
          meta: { sequence: number; generation: number };
          devicePlatforms?: Record<string, string>;
          projects: Array<{
            projectId: string; moduleId: string; lifecycle: "ACTIVE" | "TRASHED" | "PURGE_PENDING" | "PURGED";
            headRevisionId: string | null; conflictHeads: string[]; revisionIds: string[];
            deletedAtMs: number | null; purgeAfterMs: number | null; generation: number;
          }>;
          revisions: Array<{
            revisionId: string; projectId: string; parents: string[];
            stateObject: { sha256: string; bytes: number }; assets: ProjectManifest["assets"];
            createdAt: string; driveFileId: string | null; pinned: boolean; editedAtMs?: number;
          }>;
          blobs: Array<{ sha256: string; driveFileId: string; status: string }>;
          settings: SettingRecord[];
          tombstones: Array<{ entityId: string; entityKind: "project" | "setting" | "pack"; generation: number; sequence: number; purgedAt: string }>;
        };
        const remoteEditedAt = new Map<string, number>();
        for (const r of remote.revisions ?? []) {
          remoteEditedAt.set(r.revisionId, Number(r.editedAtMs) || Date.parse(r.createdAt) || 0);
        }

        for (const b of remote.blobs ?? []) {
          if (b.status === "confirmed" && b.driveFileId) {
            await this.#store.setBlobDriveFileId(b.sha256, b.driveFileId);
          }
        }

        for (const r of remote.revisions ?? []) {
          const localRev = await this.#store.getRevision(r.revisionId);
          const needsManifestFetch = !localRev || (Boolean(r.driveFileId) && localRev.title === r.projectId.slice(0, 8));
          if (needsManifestFetch) {
            let hydratedManifest: (ProjectManifest & { driveFileId?: string | null; pinned?: boolean }) | null = null;
            if (r.driveFileId) {
              try {
                const raw = await this.#drive.downloadBytes(accessToken, r.driveFileId);
                const parsed = JSON.parse(utf8Decode(raw)) as ProjectManifest;
                if (parsed && parsed.revisionId) {
                  hydratedManifest = {
                    ...parsed,
                    driveFileId: r.driveFileId,
                    pinned: r.pinned,
                  };
                }
              } catch {
                // fallback para metadados leves do coordenador
              }
            }
            if (hydratedManifest) {
              await this.#store.putRevision(hydratedManifest);
            } else if (!localRev) {
              await this.#store.putRevision({
                format: "slt.project",
                schemaVersion: 1,
                projectId: r.projectId,
                moduleId: remote.projects.find((p) => p.projectId === r.projectId)?.moduleId ?? "music-studio",
                moduleSchemaVersion: 1,
                title: r.projectId.slice(0, 8),
                createdAt: r.createdAt,
                revisionId: r.revisionId,
                parents: r.parents,
                authorDeviceId: this.#deviceId,
                stateObject: r.stateObject,
                assets: r.assets ?? [],
                requiredCapabilities: [],
                optionalCapabilities: [],
                driveFileId: r.driveFileId,
                pinned: r.pinned,
              });
            }
          }
        }

        // Conflitos antigos no coordenador: nada de cópias. A versão editada por último vira o head e o resto sai.
        for (const p of remote.projects ?? []) {
          if (p.lifecycle !== LIFECYCLE_STATES.ACTIVE || !p.conflictHeads || p.conflictHeads.length === 0) continue;
          if (!isModuleVisibleOnPlatform(p.moduleId, this.#platform)) continue;
          try {
            let newestRev = p.headRevisionId;
            let newestAt = p.headRevisionId ? (remoteEditedAt.get(p.headRevisionId) ?? 0) : 0;
            for (const c of p.conflictHeads) {
              const at = remoteEditedAt.get(c) ?? 0;
              if (at > newestAt) { newestRev = c; newestAt = at; }
            }
            if (newestRev && newestRev !== p.headRevisionId) {
              const cManifest = await this.#store.getRevision(newestRev);
              const headRev = p.headRevisionId ? await this.#store.getRevision(p.headRevisionId) : null;
              if (cManifest) {
                const cStateBytes = await this.#ensureBlobLocal(cManifest.stateObject.sha256, accessToken);
                const title = (headRev?.title && headRev.title !== p.projectId.slice(0, 8) ? headRev.title : null)
                  ?? cManifest.title ?? `Projeto ${p.moduleId}`;
                const newHead = await this.#commitContentAsHead({
                  scope,
                  moduleId: p.moduleId,
                  targetId: p.projectId,
                  title,
                  stateBytes: cStateBytes,
                  assets: cManifest.assets ?? [],
                  parentHead: p.headRevisionId,
                  editedAtMs: newestAt,
                  accessToken,
                  namespace,
                });
                if (newHead) {
                  p.headRevisionId = newHead;
                  p.revisionIds = [...new Set([...(p.revisionIds ?? []), newHead])];
                  pushed++;
                }
              }
            }
            for (const cRevId of p.conflictHeads) {
              await this.#apiFetch("/api/cloud-sync/v1/conflicts/clear", {
                method: "POST",
                body: JSON.stringify({ projectId: p.projectId, conflictHead: cRevId }),
              });
            }
            p.conflictHeads = [];
          } catch (healErr) {
            errors.push(healErr instanceof Error ? healErr.message : "Falha ao resolver divergência automaticamente.");
          }
        }

        const hasOpfs = typeof navigator !== "undefined" && Boolean(navigator.storage?.getDirectory);
        // Figurinhas são exclusivas do Android (WhatsApp no Android); demais módulos aparecem em todos os apps.
        const autoPullModules = this.#platform === "android"
          ? new Set(["music-studio", "video-studio", "image-editor", "stickers"])
          : new Set(["music-studio", "video-studio", "image-editor"]);

        // Remove cache local de figurinhas em plataformas que não são Android (sem tocar na nuvem).
        if (this.#platform !== "android") {
          const existingLocal = await this.#store.listProjects(scope);
          for (const lp of existingLocal) {
            if (lp.moduleId === "stickers") {
              await this.#store.deleteProject(scope, lp.projectId);
              await this.#store.deleteTrash(scope, lp.projectId);
            }
          }
        }

        // Soma total global de bytes de todos os projetos a baixar/materializar
        let globalDlTotalBytes = 0;
        let globalDlTotalFiles = 0;
        const globalDlStart = Date.now();
        let globalDlDoneBytes = 0;
        let globalDlDoneFiles = 0;
        if (hasOpfs) {
          const seenPullShas = new Set<string>();
          for (const p of remote.projects ?? []) {
            if (!isModuleVisibleOnPlatform(p.moduleId, this.#platform)) continue;
            if (p.lifecycle !== LIFECYCLE_STATES.ACTIVE || !autoPullModules.has(p.moduleId) || !p.headRevisionId) continue;
            const local = await this.#store.getProject(scope, p.projectId);
            if (local?.deviceRemoved) continue;
            const hasLocal = local?.headRevisionId === p.headRevisionId && Boolean(local?.localAvailable) && local?.syncState === "synced";
            if (hasLocal && (await this.#hasOpfsProject(p.moduleId, p.projectId))) continue;
            const rev = await this.#store.getRevision(p.headRevisionId);
            if (!rev) continue;
            if (seenPullShas.add(rev.stateObject.sha256)) {
              globalDlTotalBytes += rev.stateObject.bytes;
            }
            for (const a of rev.assets) {
              if (seenPullShas.add(a.sha256)) {
                globalDlTotalBytes += a.bytes;
                globalDlTotalFiles++;
              }
            }
          }
        }

        const pendingTrashIds = new Set(
          (await this.#store.listOutbox(scope)).filter((o) => o.kind === "trash").map((o) => o.entityId),
        );

        for (const p of remote.projects ?? []) {
          if (!isModuleVisibleOnPlatform(p.moduleId, this.#platform)) continue;

          const local = await this.#store.getProject(scope, p.projectId);
          // Exclusão local ainda não enviada: não ressuscita o projeto.
          if (local && local.lifecycle === LIFECYCLE_STATES.TRASHED && p.lifecycle === LIFECYCLE_STATES.ACTIVE && pendingTrashIds.has(p.projectId)) {
            continue;
          }
          const deviceRemoved = Boolean(local?.deviceRemoved) && p.lifecycle === LIFECYCLE_STATES.ACTIVE;
          const headRev = p.headRevisionId ? await this.#store.getRevision(p.headRevisionId) : null;
          const resolvedTitle = (headRev?.title && headRev.title !== p.projectId.slice(0, 8))
            ? headRev.title
            : (local?.title ?? `Projeto ${p.moduleId}`);
          const resolvedBytes = headRev
            ? headRev.stateObject.bytes + headRev.assets.reduce((s, a) => s + a.bytes, 0)
            : (local?.estimatedBytes ?? 0);

          // Alteração local ainda não enviada (falhou nesta rodada): a pasta local não é sobrescrita; a próxima
          // sincronização envia e a regra "a última alteração vale" decide qual versão fica.
          if (local && (local.syncState === "dirty" || local.syncState === "queued") && local.headRevisionId
            && local.headRevisionId !== p.headRevisionId && local.lifecycle === LIFECYCLE_STATES.ACTIVE) {
            continue;
          }

          let hasLocalState = local?.headRevisionId === p.headRevisionId && Boolean(local?.localAvailable);
          const nextState: SyncState =
            p.lifecycle === LIFECYCLE_STATES.PURGED ? "purged"
              : p.lifecycle === LIFECYCLE_STATES.TRASHED ? "trashed"
                : deviceRemoved ? "remoteOnly" : "synced";

          if (!deviceRemoved && p.lifecycle === LIFECYCLE_STATES.ACTIVE && autoPullModules.has(p.moduleId) && headRev && hasOpfs) {
            const needsMaterialize = !hasLocalState || !(await this.#hasOpfsProject(p.moduleId, p.projectId));
            if (needsMaterialize) {
              try {
                const totalDenom = Math.max(globalDlTotalBytes, headRev.stateObject.bytes + headRev.assets.reduce((s, a) => s + a.bytes, 0));
                updateDownloadProgress(p.projectId, resolvedTitle, globalDlDoneBytes, totalDenom, globalDlStart, "estado");
                const stateBytes = await this.#ensureBlobLocal(headRev.stateObject.sha256, accessToken);
                globalDlDoneBytes += stateBytes.length;
                updateDownloadProgress(p.projectId, resolvedTitle, globalDlDoneBytes, Math.max(totalDenom, globalDlDoneBytes), globalDlStart, "estado");
                const assetsBytes: Record<string, Uint8Array> = {};
                for (let aIdx = 0; aIdx < headRev.assets.length; aIdx++) {
                  const a = headRev.assets[aIdx];
                  try {
                    globalDlDoneFiles++;
                    const fileLabel = `arquivo ${globalDlDoneFiles}/${Math.max(1, globalDlTotalFiles)}`;
                    updateDownloadProgress(p.projectId, resolvedTitle, globalDlDoneBytes, Math.max(totalDenom, globalDlDoneBytes), globalDlStart, fileLabel);
                    const data = await this.#ensureBlobLocal(a.sha256, accessToken);
                    assetsBytes[a.sha256] = data;
                    globalDlDoneBytes += data.length;
                    updateDownloadProgress(p.projectId, resolvedTitle, globalDlDoneBytes, Math.max(totalDenom, globalDlDoneBytes), globalDlStart, fileLabel);
                  } catch {
                    if (a.required) throw new Error(`Mídia ausente no Drive (${a.sha256.slice(0, 12)}).`);
                  }
                }
                const ok = await this.#materializeProjectToOpfs(headRev, stateBytes, assetsBytes);
                if (ok) {
                  hasLocalState = true;
                  await this.#recordMaterializedDisk(scope, p.moduleId, p.projectId, p.headRevisionId);
                }
              } catch (matErr) {
                errors.push(matErr instanceof Error ? matErr.message : `Falha ao materializar projeto ${resolvedTitle}.`);
              }
            }
          }

          await this.#store.putProject({
            projectId: p.projectId,
            accountScope: scope,
            moduleId: p.moduleId,
            title: resolvedTitle,
            lifecycle: p.lifecycle,
            syncState: nextState,
            headRevisionId: p.headRevisionId,
            conflictHeads: [],
            revisionIds: p.revisionIds,
            localAvailable: deviceRemoved ? false : hasLocalState,
            keepOffline: local?.keepOffline ?? hasLocalState,
            deviceRemoved,
            updatedAt: headRev?.createdAt ?? local?.updatedAt ?? nowUtcRfc3339(),
            lastSyncedAt: nowUtcRfc3339(),
            lastError: null,
            estimatedBytes: resolvedBytes,
          });

          if ((p.lifecycle === LIFECYCLE_STATES.TRASHED || p.lifecycle === LIFECYCLE_STATES.PURGED)
            && local && local.lifecycle === LIFECYCLE_STATES.ACTIVE) {
            // Excluído em outro aparelho (sem edição posterior aqui): sai deste navegador também.
            await this.#removeOpfsProject(p.moduleId, p.projectId);
            this.#forgetDisk(scope, p.projectId);
          }
          if (p.lifecycle === LIFECYCLE_STATES.TRASHED && p.deletedAtMs && p.purgeAfterMs) {
            await this.#store.putTrash(scope, {
              projectId: p.projectId,
              moduleId: p.moduleId,
              title: resolvedTitle,
              lastRevisionId: p.headRevisionId ?? "",
              deletedAt: nowUtcRfc3339(p.deletedAtMs),
              deletedAtMs: p.deletedAtMs,
              purgeAfter: nowUtcRfc3339(p.purgeAfterMs),
              purgeAfterMs: p.purgeAfterMs,
              lifecycle: LIFECYCLE_STATES.TRASHED,
              generation: p.generation,
              estimatedBytes: resolvedBytes,
            });
          } else if (p.lifecycle === LIFECYCLE_STATES.ACTIVE || p.lifecycle === LIFECYCLE_STATES.PURGED) {
            await this.#store.deleteTrash(scope, p.projectId);
          }
          pulled++;
        }

        for (const s of remote.settings ?? []) {
          await this.#store.putSetting(scope, s);
        }
        for (const t of remote.tombstones ?? []) {
          await this.#store.putTombstone(scope, t);
        }

        try {
          const cleaned = await this.#consolidateDuplicateCopies(scope, accessToken, namespace);
          if (cleaned > 0) pushed += cleaned;
        } catch (cleanErr) {
          errors.push(cleanErr instanceof Error ? cleanErr.message : "Falha ao limpar cópias repetidas.");
        }

        const prefs = await this.#store.getPrefs(scope);
        // Toda sincronização completa também é um backup na nuvem: os dois horários andam juntos.
        const syncedAt = nowUtcRfc3339();
        await this.#store.savePrefs(scope, {
          cursor: remote.meta.sequence,
          generation: remote.meta.generation,
          lastSyncAt: syncedAt,
          lastBackupAt: syncedAt,
        });
        await this.#store.evictLocalCacheLru(scope, prefs.cacheMaxBytes);
      }
    } catch (err) {
      errors.push(err instanceof Error ? err.message : "Erro durante sincronização.");
    } finally {
      this.#syncing = false;
      this.#activeTransfer = null;
      if (typeof window !== "undefined") {
        concluirTrabalhoRecuperavel(recoveryId);
      }
      this.#emit();
    }

    return { pushed, pulled, errors };
  }

  async #pushProjectOutboxItem(item: OutboxRecord, accessToken: string, namespace: string): Promise<void> {
    const scope = item.accountScope;
    const projectId = String(item.payload.projectId);
    const revisionId = String(item.payload.revisionId);
    const manifest = await this.#store.getRevision(revisionId);
    if (!manifest) throw new Error(`Revisão local ausente: ${revisionId}`);

    const proj = await this.#store.getProject(scope, projectId);
    if (proj) await this.#store.putProject({ ...proj, syncState: "uploading" });
    this.#emit();

    // Lista todos os blobs necessários (estado + assets)
    const blobReqs: Array<{ sha256: string; bytes: number; mime: string }> = [
      { sha256: manifest.stateObject.sha256, bytes: manifest.stateObject.bytes, mime: "application/json" },
      ...manifest.assets.map((a) => ({ sha256: a.sha256, bytes: a.bytes, mime: a.mime })),
    ];

    const resResp = await this.#apiFetch("/api/cloud-sync/v1/blobs/reserve", {
      method: "POST",
      body: JSON.stringify({
        opId: item.opId,
        generation: this.#session.generation,
        blobs: blobReqs.map((b) => ({ sha256: b.sha256, bytes: b.bytes })),
      }),
    });
    if (!resResp.ok) throw new Error(`Falha ao reservar blobs (HTTP ${resResp.status})`);
    const resData = await resResp.json() as {
      reservations: Array<{ sha256: string; bytes: number; driveFileId: string; driveName: string; alreadyUploaded: boolean }>;
    };

    const totalUploadBytes = resData.reservations.filter((r) => !r.alreadyUploaded).reduce((s, r) => s + r.bytes, 0);
    let uploadedSoFar = 0;
    const uploadStartedAtMs = Date.now();
    this.#abortController = new AbortController();
    const emitUploadProgress = (doneBytes: number, detail: string) => {
      const elapsedSec = (Date.now() - uploadStartedAtMs) / 1000;
      const bps = elapsedSec >= 0.4 && doneBytes > 0 ? doneBytes / elapsedSec : null;
      const eta = bps && bps > 1 && totalUploadBytes > doneBytes ? Math.ceil((totalUploadBytes - doneBytes) / bps) : null;
      const pct = totalUploadBytes > 0 ? Math.min(100, (doneBytes * 100) / totalUploadBytes) : 100;
      this.#activeTransfer = {
        opId: item.opId,
        projectId,
        direction: "upload",
        phase: "Enviando ao Google Drive",
        detail,
        bytesTransferred: doneBytes,
        totalBytes: totalUploadBytes,
        percent: pct,
        startedAtMs: uploadStartedAtMs,
        bytesPerSecond: bps,
        etaSeconds: eta,
        status: "running",
      };
      this.#emit();
    };
    emitUploadProgress(0, `"${manifest.title}"`);

    for (let rIdx = 0; rIdx < resData.reservations.length; rIdx++) {
      const r = resData.reservations[rIdx];
      if (r.alreadyUploaded) {
        await this.#store.setBlobDriveFileId(r.sha256, r.driveFileId);
        continue;
      }
      const bytes = await this.#store.getBlob(r.sha256);
      if (!bytes) throw new Error(`Blob local ausente para upload: ${r.sha256}`);
      const mime = blobReqs.find((b) => b.sha256 === r.sha256)?.mime ?? "application/octet-stream";
      const fileLabel = `"${manifest.title}" · arquivo ${rIdx + 1}/${resData.reservations.length}`;
      const appProperties = buildDriveAppProperties({
        namespace,
        kind: DRIVE_OBJECT_KINDS.BLOB,
        opaqueId: r.sha256,
        sha256: r.sha256,
        generation: this.#session.generation,
      });

      const uploaded = bytes.length <= 256 * 1024
        ? await this.#drive.uploadMultipart(accessToken, {
          fileId: r.driveFileId || undefined,
          name: r.driveName,
          mimeType: mime,
          bytes,
          appProperties,
        })
        : await this.#drive.uploadResumable(accessToken, {
          fileId: r.driveFileId || undefined,
          name: r.driveName,
          mimeType: mime,
          totalBytes: bytes.length,
          appProperties,
          existingSessionUri: item.resumableSessions[r.sha256] ?? null,
          readSlice: (off, len) => bytes.subarray(off, off + len),
          signal: this.#abortController.signal,
          onSessionCreated: async (uri) => {
            item.resumableSessions[r.sha256] = uri;
            await this.#store.putOutbox(item);
          },
          onProgress: (done) => {
            emitUploadProgress(uploadedSoFar + done, fileLabel);
          },
        });

      uploadedSoFar += bytes.length;
      emitUploadProgress(uploadedSoFar, fileLabel);
      const confirmRes = await this.#apiFetch("/api/cloud-sync/v1/blobs/confirm", {
        method: "POST",
        body: JSON.stringify({ sha256: r.sha256, driveFileId: uploaded.id }),
      });
      if (!confirmRes.ok) throw new Error(`Confirmação de blob falhou (HTTP ${confirmRes.status})`);
      await this.#store.setBlobDriveFileId(r.sha256, uploaded.id);
    }

    const activeManifest = manifest;

    // Publica manifesto imutável no Drive e envia commit ao coordenador (com ramificação automática sem conflito)
    const manifestBytes = utf8Encode(canonicalizeJson(activeManifest));
    const manifestMeta = await this.#drive.uploadMultipart(accessToken, {
      name: buildDriveObjectName(DRIVE_OBJECT_KINDS.REVISION, activeManifest.revisionId),
      mimeType: "application/json",
      bytes: manifestBytes,
      appProperties: buildDriveAppProperties({
        namespace,
        kind: DRIVE_OBJECT_KINDS.REVISION,
        opaqueId: activeManifest.revisionId,
        generation: this.#session.generation,
      }),
    });

    if (proj) await this.#store.putProject({ ...proj, syncState: "committing" });
    this.#emit();

    const commitRes = await this.#apiFetch("/api/cloud-sync/v1/commits", {
      method: "POST",
      headers: { "Idempotency-Key": item.opId },
      body: JSON.stringify({
        kind: "project",
        opId: item.opId,
        generation: this.#session.generation,
        projectId,
        moduleId: activeManifest.moduleId,
        revisionId: activeManifest.revisionId,
        parents: activeManifest.parents,
        baseRevisionId: item.baseRevisionId,
        stateObject: activeManifest.stateObject,
        assets: activeManifest.assets,
        manifestDriveFileId: manifestMeta.id,
        lastWriterWins: true,
        editedAtMs: editedAtOfManifest(activeManifest, Date.now()),
      }),
    });
    if (!commitRes.ok) {
      const err = await commitRes.json().catch(() => ({})) as { error?: string; message?: string };
      if (commitRes.status === 409 && err.error === "ENTITY_PURGED") {
        // Excluído de vez em outro aparelho depois desta edição: a exclusão vale aqui também.
        const gone = await this.#store.getProject(scope, projectId);
        if (gone) await this.#store.putProject({ ...gone, lifecycle: LIFECYCLE_STATES.PURGED, syncState: "purged", localAvailable: false });
        await this.#store.putTombstone(scope, { entityId: projectId, entityKind: "project", generation: this.#session.generation, sequence: 0, purgedAt: nowUtcRfc3339() });
        return;
      }
      throw new Error(err.message ?? err.error ?? `Commit falhou (HTTP ${commitRes.status})`);
    }
    const commitData = await commitRes.json() as {
      head: string;
      conflict?: boolean;
      superseded?: boolean;
      forkRequired?: boolean;
      lifecycle?: string;
      conflictHeads?: string[];
      committedAt: string;
    };
    const superseded = Boolean(commitData.superseded || commitData.forkRequired);

    if (superseded && commitData.lifecycle === LIFECYCLE_STATES.TRASHED) {
      // A exclusão feita em outro aparelho é mais recente que esta edição: sai deste navegador também
      // (continua 90 dias na Lixeira do SLT Cloud).
      const latest = await this.#store.getProject(scope, projectId);
      if (latest) {
        await this.#store.putProject({ ...latest, lifecycle: LIFECYCLE_STATES.TRASHED, syncState: "trashed", localAvailable: false, lastError: null });
      }
      await this.#removeOpfsProject(activeManifest.moduleId, projectId);
      this.#forgetDisk(scope, projectId);
      return;
    }

    if (!superseded && commitData.head && commitData.head !== activeManifest.revisionId) {
      // Conteúdo idêntico já estava na nuvem: o coordenador devolveu o head atual.
      this.#retargetDiskRevision(scope, activeManifest.revisionId, commitData.head);
    }
    // Um projeto só em todos os aparelhos: se a versão da nuvem é mais nova, ela vale e o pull a grava aqui.
    const latest = await this.#store.getProject(scope, projectId);
    if (latest) {
      await this.#store.putProject({
        ...latest,
        headRevisionId: commitData.head || latest.headRevisionId,
        conflictHeads: [],
        syncState: "synced",
        ...(superseded ? { localAvailable: false } : {}),
        lastSyncedAt: commitData.committedAt,
        lastError: null,
      });
    }
  }

  #applyTitleToState(moduleId: string, stateBytes: Uint8Array, newProjectId: string, newTitle: string): Uint8Array {
    try {
      const obj = JSON.parse(utf8Decode(stateBytes)) as Record<string, unknown>;
      if (!obj || typeof obj !== "object") return stateBytes;
      if (moduleId === "music-studio") {
        obj.id = newProjectId;
        obj.titulo = newTitle;
      } else if (moduleId === "video-studio") {
        obj.title = newTitle;
      } else if (moduleId === "image-editor") {
        obj.documentId = newProjectId;
        obj.title = newTitle;
        if (obj.manifest && typeof obj.manifest === "object") {
          const m = obj.manifest as Record<string, unknown>;
          m.documentId = newProjectId;
          m.title = newTitle;
        }
      } else if (moduleId === "stickers") {
        obj.packId = newProjectId.replace(/^sticker-/, "");
        if (obj.pacote && typeof obj.pacote === "object") {
          (obj.pacote as Record<string, unknown>).nome = newTitle;
        }
      } else {
        if ("titulo" in obj) obj.titulo = newTitle;
        else obj.title = newTitle;
      }
      return utf8Encode(canonicalizeJson(obj));
    } catch {
      return stateBytes;
    }
  }

  /**
   * Grava `stateBytes` + `assets` (mídias já confirmadas no Drive) como a nova versão de `targetId`, pela regra
   * "a última alteração vale". Junta as cópias antigas por plataforma e resolve conflitos antigos: o projeto
   * continua UM só. Devolve o novo head ou `null` quando a nuvem já tinha uma versão mais nova.
   */
  async #commitContentAsHead(params: {
    scope: string;
    moduleId: string;
    targetId: string;
    title: string;
    stateBytes: Uint8Array;
    assets: ProjectManifest["assets"];
    parentHead: string | null;
    editedAtMs: number;
    accessToken: string;
    namespace: string;
  }): Promise<string | null> {
    const { title, targetId } = params;
    const updatedStateBytes = this.#applyTitleToState(params.moduleId, params.stateBytes, targetId, title);
    const stateSha = await sha256Hex(updatedStateBytes);
    await this.#store.putBlob(updatedStateBytes, { expectedSha256: stateSha });

    const reserveOpId = generateUuid();
    const resResp = await this.#apiFetch("/api/cloud-sync/v1/blobs/reserve", {
      method: "POST",
      body: JSON.stringify({
        opId: reserveOpId,
        generation: this.#session.generation,
        blobs: [{ sha256: stateSha, bytes: updatedStateBytes.length }],
      }),
    });
    if (!resResp.ok) throw new Error(`Falha ao reservar o estado de ${title} (HTTP ${resResp.status})`);
    const resData = await resResp.json() as {
      reservations: Array<{ sha256: string; driveFileId: string; driveName: string; alreadyUploaded: boolean }>;
    };
    const r = resData.reservations[0];
    if (r && !r.alreadyUploaded) {
      const uploaded = await this.#drive.uploadMultipart(params.accessToken, {
        fileId: r.driveFileId || undefined,
        name: r.driveName,
        mimeType: "application/json",
        bytes: updatedStateBytes,
        appProperties: buildDriveAppProperties({
          namespace: params.namespace,
          kind: DRIVE_OBJECT_KINDS.BLOB,
          opaqueId: stateSha,
          sha256: stateSha,
          generation: this.#session.generation,
        }),
      });
      const conf = await this.#apiFetch("/api/cloud-sync/v1/blobs/confirm", {
        method: "POST",
        body: JSON.stringify({ sha256: stateSha, driveFileId: uploaded.id }),
      });
      if (!conf.ok) throw new Error(`Falha ao confirmar o estado de ${title} (HTTP ${conf.status})`);
      await this.#store.setBlobDriveFileId(stateSha, uploaded.id);
    }

    const revId = generateUuid();
    const createdAt = nowUtcRfc3339();
    const manifest: ProjectManifest = {
      format: "slt.project",
      schemaVersion: 1,
      projectId: targetId,
      moduleId: params.moduleId,
      moduleSchemaVersion: 1,
      title,
      createdAt,
      revisionId: revId,
      parents: params.parentHead ? [params.parentHead] : [],
      authorDeviceId: this.#deviceId,
      stateObject: { sha256: stateSha, bytes: updatedStateBytes.length },
      assets: params.assets,
      requiredCapabilities: [],
      optionalCapabilities: [],
      extensions: { editedAtMs: params.editedAtMs },
    } as ProjectManifest;
    const manifestMeta = await this.#drive.uploadMultipart(params.accessToken, {
      name: buildDriveObjectName(DRIVE_OBJECT_KINDS.REVISION, revId),
      mimeType: "application/json",
      bytes: utf8Encode(canonicalizeJson(manifest)),
      appProperties: buildDriveAppProperties({
        namespace: params.namespace,
        kind: DRIVE_OBJECT_KINDS.REVISION,
        opaqueId: revId,
        generation: this.#session.generation,
      }),
    });
    const opId = generateUuid();
    const commitRes = await this.#apiFetch("/api/cloud-sync/v1/commits", {
      method: "POST",
      headers: { "Idempotency-Key": opId },
      body: JSON.stringify({
        kind: "project",
        opId,
        generation: this.#session.generation,
        projectId: targetId,
        moduleId: params.moduleId,
        revisionId: revId,
        parents: manifest.parents,
        baseRevisionId: params.parentHead,
        stateObject: manifest.stateObject,
        assets: manifest.assets,
        manifestDriveFileId: manifestMeta.id,
        lastWriterWins: true,
        editedAtMs: params.editedAtMs,
      }),
    });
    if (!commitRes.ok) throw new Error(`Falha ao gravar a versão de ${title} (HTTP ${commitRes.status})`);
    const data = await commitRes.json() as { head: string; committedAt?: string; superseded?: boolean };
    if (data.superseded) return null;
    const finalHead = data.head || revId;
    const committedAt = data.committedAt ?? createdAt;
    await this.#store.putRevision({ ...manifest, driveFileId: manifestMeta.id, pinned: false });

    const prevLocal = await this.#store.getProject(params.scope, targetId);
    const totalBytes = updatedStateBytes.length + params.assets.reduce((sum, a) => sum + a.bytes, 0);
    await this.#store.putProject({
      projectId: targetId,
      accountScope: params.scope,
      moduleId: params.moduleId,
      title,
      lifecycle: LIFECYCLE_STATES.ACTIVE,
      syncState: prevLocal?.deviceRemoved ? "remoteOnly" : "synced",
      headRevisionId: finalHead,
      conflictHeads: [],
      revisionIds: [...new Set([...(prevLocal?.revisionIds ?? []), finalHead])],
      localAvailable: !prevLocal?.deviceRemoved,
      keepOffline: prevLocal?.keepOffline ?? true,
      updatedAt: createdAt,
      lastSyncedAt: committedAt,
      lastError: null,
      estimatedBytes: totalBytes,
      deviceRemoved: Boolean(prevLocal?.deviceRemoved),
      migrationId: prevLocal?.migrationId ?? null,
    });

    const hasOpfs = typeof navigator !== "undefined" && Boolean(navigator.storage?.getDirectory);
    if (!prevLocal?.deviceRemoved && hasOpfs && isModuleVisibleOnPlatform(params.moduleId, this.#platform)
      && ["music-studio", "video-studio", "image-editor"].includes(params.moduleId)) {
      const assetsBytes: Record<string, Uint8Array> = {};
      for (const asset of params.assets) {
        const bytes = await this.#store.getBlob(asset.sha256);
        if (bytes) assetsBytes[asset.sha256] = bytes;
      }
      const ok = await this.#materializeProjectToOpfs({ ...manifest, revisionId: finalHead }, updatedStateBytes, assetsBytes).catch(() => false);
      if (ok) await this.#recordMaterializedDisk(params.scope, params.moduleId, targetId, finalHead);
    }
    return finalHead;
  }

  /**
   * Junta ao projeto original as cópias `-android`, `-desktop` e `-web` das versões anteriores (`planForkMerge`):
   * a alteração mais recente do grupo vira a versão do original e as cópias vão para a Lixeira (90 dias).
   */
  async #consolidateDuplicateCopies(scope: string, accessToken: string, namespace: string): Promise<number> {
    const active = (await this.#store.listProjects(scope)).filter((p) => p.lifecycle === LIFECYCLE_STATES.ACTIVE
      && (p.syncState === "synced" || p.syncState === "remoteOnly")
      && p.moduleId !== "stickers"
      && Boolean(p.headRevisionId));
    const groups = new Map<string, LocalProjectRecord[]>();
    for (const p of active) {
      const key = `${p.moduleId}\u0000${splitPlatformSuffixTitle(p.title).base.toLowerCase()}`;
      const list = groups.get(key) ?? [];
      list.push(p);
      groups.set(key, list);
    }
    const items: Array<{ projectId: string; moduleId: string; title: string; editedAtMs: number; contentKey: string | null }> = [];
    const byId = new Map<string, { project: LocalProjectRecord; rev: ProjectManifest; stateBytes: Uint8Array | null }>();
    for (const list of groups.values()) {
      if (!list.some((p) => splitPlatformSuffixTitle(p.title).platform)) continue;
      for (const p of list) {
        const rev = await this.#store.getRevision(p.headRevisionId!);
        if (!rev) continue;
        let stateBytes = await this.#store.getBlob(rev.stateObject.sha256);
        if (!stateBytes) {
          try {
            stateBytes = await this.#ensureBlobLocal(rev.stateObject.sha256, accessToken);
          } catch {
            stateBytes = null;
          }
        }
        let contentKey: string | null = null;
        if (stateBytes) {
          const normalized = this.#applyTitleToState(p.moduleId, stateBytes, "__slt_norm__", "__slt_norm__");
          const assetShas = [...new Set(rev.assets.map((a) => a.sha256))].sort();
          contentKey = await sha256Hex(utf8Encode(`${await sha256Hex(normalized)}|${assetShas.join(",")}`));
        }
        items.push({ projectId: p.projectId, moduleId: p.moduleId, title: p.title, editedAtMs: editedAtOfManifest(rev), contentKey });
        byId.set(p.projectId, { project: p, rev, stateBytes });
      }
    }
    if (items.length === 0) return 0;
    const plan = planForkMerge(items) as { promote: Array<{ fromProjectId: string; intoProjectId: string; title: string }>; trash: string[] };
    const keepFromTrash = new Set<string>();
    for (const pr of plan.promote) {
      const from = byId.get(pr.fromProjectId);
      const into = byId.get(pr.intoProjectId);
      let ok = false;
      if (from?.stateBytes && into) {
        try {
          await this.#commitContentAsHead({
            scope,
            moduleId: into.project.moduleId,
            targetId: pr.intoProjectId,
            title: pr.title,
            stateBytes: from.stateBytes,
            assets: from.rev.assets,
            parentHead: into.project.headRevisionId,
            editedAtMs: editedAtOfManifest(from.rev),
            accessToken,
            namespace,
          });
          ok = true;
        } catch {
          ok = false;
        }
      }
      // Sem levar a alteração mais nova para o original, a cópia fica (nada se perde).
      if (!ok) keepFromTrash.add(pr.fromProjectId);
    }
    let cleaned = 0;
    for (const pid of plan.trash) {
      if (keepFromTrash.has(pid)) continue;
      const p = byId.get(pid)?.project;
      if (!p) continue;
      const opId = generateUuid();
      const res = await this.#apiFetch("/api/cloud-sync/v1/commits", {
        method: "POST",
        headers: { "Idempotency-Key": opId },
        body: JSON.stringify({ kind: "trash", opId, generation: this.#session.generation, projectId: pid }),
      });
      if (!res.ok) continue;
      const data = await res.json() as { deletedAt: string; deletedAtMs: number; purgeAfter: string; purgeAfterMs: number };
      await this.#store.putProject({ ...p, lifecycle: LIFECYCLE_STATES.TRASHED, syncState: "trashed", localAvailable: false });
      await this.#store.putTrash(scope, {
        projectId: pid,
        moduleId: p.moduleId,
        title: p.title,
        lastRevisionId: p.headRevisionId ?? "",
        deletedAt: data.deletedAt,
        deletedAtMs: data.deletedAtMs,
        purgeAfter: data.purgeAfter,
        purgeAfterMs: data.purgeAfterMs,
        lifecycle: LIFECYCLE_STATES.TRASHED,
        generation: this.#session.generation,
        estimatedBytes: p.estimatedBytes,
      });
      // O conteúdo continua no Drive (e na Lixeira); só a cópia local deste navegador sai.
      await this.#removeOpfsProject(p.moduleId, pid);
      this.#forgetDisk(scope, pid);
      cleaned++;
    }
    return cleaned;
  }

  /**
   * "Só deste navegador": apaga a cópia local (OPFS) e mantém o projeto no SLT Cloud, que passa a aparecer
   * como "só na nuvem" com a opção "Baixar aqui". Só vale para projetos que já estão na nuvem.
   */
  async removeFromDevice(projectId: string): Promise<boolean> {
    const scope = this.accountScope;
    const proj = await this.#store.getProject(scope, projectId);
    if (!proj || proj.lifecycle !== LIFECYCLE_STATES.ACTIVE || !proj.headRevisionId) return false;
    if (proj.syncState !== "synced" && proj.syncState !== "remoteOnly") return false;
    await this.#removeOpfsProject(proj.moduleId, projectId);
    this.#forgetDisk(scope, projectId);
    await this.#store.putProject({ ...proj, deviceRemoved: true, localAvailable: false, syncState: "remoteOnly" });
    this.#emit();
    return true;
  }

  /** O projeto ativo como o SLT Cloud o conhece (para a pergunta de exclusão dentro dos estúdios). */
  async findActiveProject(projectId: string): Promise<LocalProjectRecord | null> {
    const proj = await this.#store.getProject(this.accountScope, projectId);
    return proj && proj.lifecycle === LIFECYCLE_STATES.ACTIVE ? proj : null;
  }

  /**
   * "Do SLT Cloud também" pela lista de um estúdio: Lixeira de 90 dias (sai de todos os aparelhos na próxima
   * sincronização) e a cópia deste navegador sai na hora, para sumir da lista do estúdio.
   */
  async moveToTrashAndRemoveLocal(projectId: string): Promise<void> {
    const scope = this.accountScope;
    const proj = await this.#store.getProject(scope, projectId);
    if (!proj) return;
    await this.moveToTrash(projectId);
    await this.#removeOpfsProject(proj.moduleId, projectId);
    this.#forgetDisk(scope, projectId);
    this.#emit();
  }

  /** Desfaz o "Só deste navegador": a próxima sincronização baixa o projeto de novo para este navegador. */
  async downloadToDevice(projectId: string): Promise<void> {
    const scope = this.accountScope;
    const proj = await this.#store.getProject(scope, projectId);
    if (!proj) return;
    await this.#store.putProject({
      ...proj,
      deviceRemoved: false,
      localAvailable: false,
      syncState: proj.syncState === "remoteOnly" ? "synced" : proj.syncState,
    });
    this.#emit();
  }

  /** Um projeto está no SLT Cloud quando já tem head confirmado pelo coordenador. */
  static isInCloud(p: Pick<LocalProjectRecord, "headRevisionId" | "syncState">): boolean {
    return Boolean(p.headRevisionId) && (p.syncState === "synced" || p.syncState === "remoteOnly");
  }

  async #removeOpfsProject(moduleId: string, projectId: string): Promise<void> {
    const folder = moduleId === "music-studio" ? "musica"
      : moduleId === "video-studio" ? "estudio"
        : moduleId === "image-editor" ? "imagem" : null;
    if (!folder || !projectId || projectId.includes("/") || projectId.includes("..")) return;
    try {
      if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return;
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle(folder);
      await dir.removeEntry(projectId, { recursive: true });
    } catch {
      // a pasta já não existe
    }
  }

  // ---- Estado do disco (indexação rápida) ----
  // Para cada projeto local guarda a impressão digital rápida (estado + tamanho/data das mídias) e a revisão
  // que ela representa. Se nada mudou, a indexação não relê nem recalcula o SHA-256 das mídias.

  #diskStateStorageKey(scope: string): string {
    return `slt_cloud_disk_state:${scope}`;
  }

  #loadDiskState(scope: string): Record<string, DiskStateEntry> {
    const mem = this.#memDiskState.get(scope);
    if (mem) return { ...mem };
    try {
      if (typeof window !== "undefined" && window.localStorage) {
        const raw = window.localStorage.getItem(this.#diskStateStorageKey(scope));
        if (raw) {
          const parsed = JSON.parse(raw) as Record<string, DiskStateEntry>;
          if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
            this.#memDiskState.set(scope, parsed);
            return { ...parsed };
          }
        }
      }
    } catch {
      // estado corrompido: recomeça
    }
    return {};
  }

  #saveDiskState(scope: string, state: Record<string, DiskStateEntry>): void {
    this.#memDiskState.set(scope, { ...state });
    try {
      if (typeof window !== "undefined" && window.localStorage) {
        window.localStorage.setItem(this.#diskStateStorageKey(scope), JSON.stringify(state));
      }
    } catch {
      // armazenamento cheio: fica só em memória
    }
  }

  // ---- Cache de SHA-256 por arquivo do estúdio (caminho + tamanho + data) ----

  #fileShas(): Map<string, FileShaEntry> {
    if (this.#fileShaCache) return this.#fileShaCache;
    const map = new Map<string, FileShaEntry>();
    try {
      if (typeof window !== "undefined" && window.localStorage) {
        const raw = window.localStorage.getItem(FILE_SHA_STORAGE_KEY);
        const parsed = raw ? JSON.parse(raw) as Record<string, FileShaEntry> : null;
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
          for (const [k, v] of Object.entries(parsed)) {
            if (v && typeof v.h === "string" && /^[a-f0-9]{64}$/.test(v.h)) map.set(k, v);
          }
        }
      }
    } catch {
      // cache corrompido: recomeça
    }
    this.#fileShaCache = map;
    return map;
  }

  #saveFileShas(): void {
    const map = this.#fileShas();
    while (map.size > FILE_SHA_MAX_ENTRIES) {
      const oldest = map.keys().next().value;
      if (oldest === undefined) break;
      map.delete(oldest);
    }
    try {
      if (typeof window !== "undefined" && window.localStorage) {
        window.localStorage.setItem(FILE_SHA_STORAGE_KEY, JSON.stringify(Object.fromEntries(map)));
      }
    } catch {
      // armazenamento cheio: fica só em memória
    }
  }

  /**
   * Mídia de um projeto do estúdio. Se o arquivo não mudou (tamanho e data) e o conteúdo já está no
   * armazenamento local, entra só pela referência, sem ler nem recalcular o hash. Assim uma mudança de
   * volume, efeito ou corte relê apenas o projeto; uma faixa nova (separação, restauração) é lida uma vez.
   */
  async #opfsAsset(cacheKey: string, file: File, role: string, mime: string, originalName: string): Promise<{ asset: OpfsAsset; sha: string; size: number }> {
    const map = this.#fileShas();
    const hit = map.get(cacheKey);
    if (hit && hit.s === file.size && hit.m === file.lastModified && await this.#store.hasBlob(hit.h).catch(() => false)) {
      return { asset: { role, mime, bytes: new Uint8Array(0), originalName, knownSha256: hit.h, size: file.size }, sha: hit.h, size: file.size };
    }
    this.mediaReads++;
    const bytes = new Uint8Array(await file.arrayBuffer());
    const sha = await sha256Hex(bytes);
    map.delete(cacheKey);
    map.set(cacheKey, { s: file.size, m: file.lastModified, h: sha });
    return { asset: { role, mime, bytes, originalName }, sha, size: bytes.length };
  }

  #forgetDisk(scope: string, projectId: string): void {
    const st = this.#loadDiskState(scope);
    let changed = false;
    for (const key of Object.keys(st)) {
      if (key.slice(key.indexOf(":") + 1) === projectId) {
        delete st[key];
        changed = true;
      }
    }
    if (changed) this.#saveDiskState(scope, st);
  }

  #retargetDiskRevision(scope: string, fromRev: string, toRev: string): void {
    const st = this.#loadDiskState(scope);
    let changed = false;
    for (const entry of Object.values(st)) {
      if (entry.rev === fromRev) {
        entry.rev = toRev;
        changed = true;
      }
    }
    if (changed) this.#saveDiskState(scope, st);
  }

  async #recordMaterializedDisk(scope: string, moduleId: string, projectId: string, rev: string | null): Promise<void> {
    try {
      if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return;
      const folder = moduleId === "music-studio" ? "musica"
        : moduleId === "video-studio" ? "estudio"
          : moduleId === "image-editor" ? "imagem" : null;
      if (!folder) return;
      const root = await navigator.storage.getDirectory();
      const dir = await (await root.getDirectoryHandle(folder)).getDirectoryHandle(projectId);
      const cand = await this.#candidateFor(moduleId, projectId, dir);
      if (!cand) return;
      const st = this.#loadDiskState(scope);
      st[cand.key] = { qfp: cand.qfp, rev };
      this.#saveDiskState(scope, st);
    } catch {
      // a próxima indexação calcula do zero
    }
  }

  async #candidateFor(moduleId: string, dirName: string, dir: FileSystemDirectoryHandle): Promise<OpfsCandidate | null> {
    if (moduleId === "music-studio") return this.#musicCandidate(dirName, dir);
    if (moduleId === "video-studio") return this.#videoCandidate(dirName, dir);
    if (moduleId === "image-editor") return this.#imageCandidate(dirName, dir);
    return null;
  }

  async #quickFingerprint(moduleId: string, parts: string[]): Promise<string> {
    return sha256Hex(utf8Encode(`slt-disk:v1\n${moduleId}\n${parts.join("\n")}`));
  }

  async #musicCandidate(dirName: string, projDir: FileSystemDirectoryHandle): Promise<OpfsCandidate | null> {
    let rawText: string | null = null;
    let stateMtime = 0;
    for (const fname of ["projeto.json", "projeto.json.tmp"]) {
      try {
        const stateFile = await (await projDir.getFileHandle(fname)).getFile();
        rawText = await stateFile.text();
        stateMtime = stateFile.lastModified;
        break;
      } catch { /* tenta a cópia de segurança */ }
    }
    if (!rawText) return null;
    let parsed: Record<string, unknown>;
    try {
      parsed = JSON.parse(rawText) as Record<string, unknown>;
    } catch {
      return null;
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    const projectId = (typeof parsed.id === "string" && parsed.id.trim()) ? parsed.id.trim() : dirName;
    const title = (typeof parsed.titulo === "string" && parsed.titulo.trim())
      ? parsed.titulo.trim()
      : ((typeof parsed.title === "string" && parsed.title.trim()) ? parsed.title.trim() : dirName);

    // Só as mídias que o projeto usa (`midias[].id` + ".wav"); sem referência, todas as .wav da pasta.
    const files: Array<{ name: string; file: File }> = [];
    try {
      const midiasDir = await projDir.getDirectoryHandle("midias");
      const wavNames: string[] = [];
      for await (const [mName, mHandle] of (midiasDir as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
        if (mHandle.kind === "file" && mName.toLowerCase().endsWith(".wav")) wavNames.push(mName);
      }
      const referenced = new Set(
        (Array.isArray(parsed.midias) ? parsed.midias : [])
          .map((m) => (m && typeof m === "object" ? (m as { id?: unknown }).id : null))
          .filter((id): id is string => typeof id === "string" && id.length > 0)
          .map((id) => `${id}.wav`),
      );
      const chosen = referenced.size > 0 ? wavNames.filter((n) => referenced.has(n)) : wavNames;
      chosen.sort((x, y) => x.localeCompare(y));
      for (const name of chosen) {
        files.push({ name, file: await (await midiasDir.getFileHandle(name)).getFile() });
      }
    } catch { /* sem mídias */ }

    const qfp = await this.#quickFingerprint("music-studio", [
      await sha256Hex(utf8Encode(rawText)),
      ...files.map((f) => `midias/${f.name}:${f.file.size}:${f.file.lastModified}`),
    ]);
    return {
      key: `music-studio:${projectId}`,
      moduleId: "music-studio",
      editedAtMs: Math.max(stateMtime, ...files.map((f) => f.file.lastModified)),
      projectId,
      qfp,
      load: async () => {
        const assets: Array<OpfsAsset> = [];
        for (const f of files) {
          const { asset } = await this.#opfsAsset(`music-studio/${dirName}/midias/${f.name}`, f.file, "audio", "audio/wav", f.name);
          assets.push(asset);
        }
        this.#saveFileShas();
        return { title, state: parsed, assets, migrationId: `opfs-music:${dirName}` };
      },
    };
  }

  async #videoCandidate(dirName: string, projDir: FileSystemDirectoryHandle): Promise<OpfsCandidate | null> {
    let projText: string;
    let stateMtime = 0;
    try {
      const stateFile = await (await projDir.getFileHandle("projeto.json")).getFile();
      projText = await stateFile.text();
      stateMtime = stateFile.lastModified;
    } catch {
      return null;
    }
    let projObj: Record<string, unknown>;
    try {
      projObj = JSON.parse(projText) as Record<string, unknown>;
    } catch {
      return null;
    }
    if (!projObj || typeof projObj !== "object" || Array.isArray(projObj)) return null;
    let metaText = "";
    let title = `Estúdio de Vídeo · ${String(projObj.destino ?? "personalizado")} (${String(projObj.saida ?? "video")})`;
    try {
      metaText = await (await (await projDir.getFileHandle("meta.json")).getFile()).text();
      const meta = JSON.parse(metaText) as { title?: string };
      if (meta.title?.trim()) title = meta.title.trim();
    } catch { /* meta opcional */ }

    const files: Array<{ name: string; file: File }> = [];
    try {
      const midiasDir = await projDir.getDirectoryHandle("midias");
      const names: string[] = [];
      for await (const [mName, mHandle] of (midiasDir as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
        if (mHandle.kind === "file") names.push(mName);
      }
      names.sort((x, y) => x.localeCompare(y));
      for (const name of names) {
        if (!isSafeRelPath(`midias/${name}`)) continue;
        files.push({ name, file: await (await midiasDir.getFileHandle(name)).getFile() });
      }
    } catch { /* sem mídias */ }

    const qfp = await this.#quickFingerprint("video-studio", [
      await sha256Hex(utf8Encode(`${projText}\n${metaText}`)),
      ...files.map((f) => `midias/${f.name}:${f.file.size}:${f.file.lastModified}`),
    ]);
    return {
      key: `video-studio:${dirName}`,
      moduleId: "video-studio",
      editedAtMs: Math.max(stateMtime, ...files.map((f) => f.file.lastModified)),
      projectId: dirName,
      qfp,
      load: async () => {
        const filesManifest: Array<{ relPath: string; sha256: string; bytes: number; mime: string }> = [];
        const assets: Array<OpfsAsset> = [];
        const seenShas = new Set<string>();
        for (const f of files) {
          const mime = guessMimeFromName(f.name);
          const { asset, sha, size } = await this.#opfsAsset(`video-studio/${dirName}/midias/${f.name}`, f.file, "video-media", mime, f.name);
          filesManifest.push({ relPath: `midias/${f.name}`, sha256: sha, bytes: size, mime });
          if (!seenShas.has(sha)) {
            seenShas.add(sha);
            assets.push(asset);
          }
        }
        this.#saveFileShas();
        const state: Record<string, unknown> = {
          format: "slt.video-studio.v1",
          title,
          projeto: projObj,
          files: filesManifest,
        };
        return { title, state, assets, migrationId: `opfs-video:${dirName}` };
      },
    };
  }

  async #imageCandidate(dirName: string, docDir: FileSystemDirectoryHandle): Promise<OpfsCandidate | null> {
    let mfText: string;
    let stateMtime = 0;
    try {
      const stateFile = await (await docDir.getFileHandle("manifest.json")).getFile();
      mfText = await stateFile.text();
      stateMtime = stateFile.lastModified;
    } catch {
      return null;
    }
    let manifestObj: Record<string, unknown> & { documentId?: string; title?: string; layers?: Array<{ asset?: string }> };
    try {
      manifestObj = JSON.parse(mfText) as typeof manifestObj;
    } catch {
      return null;
    }
    if (!manifestObj || typeof manifestObj !== "object" || Array.isArray(manifestObj)) return null;
    const docId = (typeof manifestObj.documentId === "string" && manifestObj.documentId.trim()) ? manifestObj.documentId.trim() : dirName;
    const title = (typeof manifestObj.title === "string" && manifestObj.title.trim()) ? manifestObj.title.trim() : "Projeto de imagem";
    const referenced = [...new Set(
      (manifestObj.layers ?? [])
        .map((l) => l?.asset)
        .filter((x): x is string => typeof x === "string" && /^[a-f0-9]{64}$/.test(x)),
    )].sort();

    const files: Array<{ name: string; file: File }> = [];
    let missingAsset = false;
    if (referenced.length > 0) {
      try {
        const assetsDir = await docDir.getDirectoryHandle("assets");
        for (const aid of referenced) {
          try {
            files.push({ name: aid, file: await (await assetsDir.getFileHandle(aid)).getFile() });
          } catch {
            missingAsset = true;
            break;
          }
        }
      } catch {
        missingAsset = true;
      }
    }
    const qfp = await this.#quickFingerprint("image-editor", [
      await sha256Hex(utf8Encode(mfText)),
      missingAsset ? "missing" : "",
      ...files.map((f) => `assets/${f.name}:${f.file.size}:${f.file.lastModified}`),
    ]);
    return {
      key: `image-editor:${docId}`,
      moduleId: "image-editor",
      editedAtMs: Math.max(stateMtime, ...files.map((f) => f.file.lastModified)),
      projectId: docId,
      qfp,
      load: async () => {
        // Projeto com mídia faltando (ainda sendo gravado) não entra no catálogo nesta rodada.
        if (missingAsset) return null;
        const filesManifest: Array<{ relPath: string; sha256: string; bytes: number; mime: string }> = [];
        const assets: Array<OpfsAsset> = [];
        for (const f of files) {
          const { asset, sha, size } = await this.#opfsAsset(`image-editor/${dirName}/assets/${f.name}`, f.file, "image-asset", "application/octet-stream", f.name);
          filesManifest.push({ relPath: `assets/${f.name}`, sha256: sha, bytes: size, mime: "application/octet-stream" });
          assets.push(asset);
        }
        this.#saveFileShas();
        const state: Record<string, unknown> = {
          format: "slt.image-editor.v1",
          documentId: docId,
          manifest: manifestObj,
          files: filesManifest,
        };
        return { title, state, assets, migrationId: `opfs-image:${docId}` };
      },
    };
  }

  /**
   * Abre/hidrata um projeto sob demanda, baixando do Drive apenas blobs ausentes no cache local
   * e validando SHA-256 end-to-end antes de abrir no editor real.
   */
  async openProjectForEditing(projectId: string, revisionId?: string): Promise<{
    manifest: ProjectManifest;
    state: Record<string, unknown>;
    assets: Array<{ sha256: string; role: string; mime: string; bytesData?: Uint8Array }>;
    readOnly: boolean;
    missingRequiredCapabilities: string[];
  }> {
    const scope = this.accountScope;
    const proj = await this.#store.getProject(scope, projectId);
    if (!proj) throw new Error("Projeto não encontrado.");
    const targetRevId = revisionId ?? proj.headRevisionId;
    if (!targetRevId) throw new Error("Projeto sem revisão ativa.");

    let manifest = await this.#store.getRevision(targetRevId);
    if (!manifest) throw new Error("Manifesto da revisão não disponível.");

    // Se o manifesto completo está no Drive, baixa para obter título/capacidades completos
    if (manifest.driveFileId && this.#session.authenticated && !manifest.requiredCapabilities.length) {
      const token = await this.#getGoogleAccessToken();
      const raw = await this.#drive.downloadBytes(token, manifest.driveFileId);
      const parsed = JSON.parse(utf8Decode(raw)) as ProjectManifest;
      await this.#store.putRevision({ ...parsed, driveFileId: manifest.driveFileId });
      manifest = { ...parsed, driveFileId: manifest.driveFileId };
    }

    const ensureBlob = async (sha256: string): Promise<Uint8Array> => {
      const local = await this.#store.getBlob(sha256);
      if (local) {
        if ((await sha256Hex(local)) === sha256) return local;
      }
      if (!this.#session.authenticated) {
        throw new Error(`Arquivo local ausente (${sha256.slice(0, 12)}) e dispositivo desconectado.`);
      }
      const fileId = await this.#store.getBlobDriveFileId(sha256);
      if (!fileId) throw new Error(`Objeto não localizado no Drive (${sha256.slice(0, 12)}).`);
      const token = await this.#getGoogleAccessToken();
      const downloaded = await this.#drive.downloadBytes(token, fileId, { expectedSha256: sha256 });
      await this.#store.putBlob(downloaded, { expectedSha256: sha256, driveFileId: fileId });
      return downloaded;
    };

    const stateBytes = await ensureBlob(manifest.stateObject.sha256);
    const assetsBytes: Record<string, Uint8Array> = {};
    for (const a of manifest.assets) {
      if (a.required) {
        assetsBytes[a.sha256] = await ensureBlob(a.sha256);
      } else {
        try { assetsBytes[a.sha256] = await ensureBlob(a.sha256); } catch { /* opcional */ }
      }
    }

    const adapter = getWebModuleAdapter(manifest.moduleId);
    const hydrated = adapter.hydrate(manifest, stateBytes, assetsBytes);
    await this.#materializeProjectToOpfs(manifest, stateBytes, assetsBytes).catch(() => false);
    await this.#store.putProject({ ...proj, localAvailable: true, title: manifest.title });
    this.#emit();

    return {
      manifest,
      state: hydrated.state,
      assets: hydrated.assets,
      readOnly: hydrated.compatibility.readOnly,
      missingRequiredCapabilities: hydrated.compatibility.missingRequired,
    };
  }

  /**
   * Exporta backup portátil `.sltbackup` / `.sltproject` (100% independente do Google).
   */
  async exportPortableBackup(options: {
    kind: BackupKind;
    projectIds?: string[];
    modules?: string[];
    includeVersions?: boolean;
    includeTrash?: boolean;
    includeSettings?: boolean;
    password?: string | null;
    baseBackupId?: string | null;
    baseManifestHash?: string | null;
    knownObjectHashes?: Set<string>;
  }) {
    const scope = this.accountScope;
    const allProjects = await this.#store.listProjects(scope);
    const selectedProjects = allProjects.filter((p) => {
      if (p.lifecycle === LIFECYCLE_STATES.PURGED) return false;
      if (p.lifecycle === LIFECYCLE_STATES.TRASHED && !options.includeTrash) return false;
      if (options.kind === "settings") return false;
      if (options.projectIds?.length && !options.projectIds.includes(p.projectId)) return false;
      if (options.modules?.length && !options.modules.includes(p.moduleId)) return false;
      return true;
    });

    const revisions: ProjectManifest[] = [];
    const objects: Record<string, Uint8Array> = {};
    let exportPinId: string | null = null;

    if (this.#session.authenticated && selectedProjects.length > 0) {
      try {
        const pinRes = await this.#apiFetch("/api/cloud-sync/v1/exports/pin", {
          method: "POST",
          body: JSON.stringify({
            action: "acquire",
            revisionIds: selectedProjects.flatMap((p) => p.revisionIds),
          }),
        });
        if (pinRes.ok) {
          exportPinId = ((await pinRes.json()) as { pinId?: string }).pinId ?? null;
        }
      } catch {
        // Export local continua mesmo sem coordenador
      }
    }

    try {
      for (const p of selectedProjects) {
        const revIds = options.includeVersions ? p.revisionIds : (p.headRevisionId ? [p.headRevisionId] : []);
        for (const revId of revIds) {
          const rev = await this.#store.getRevision(revId);
          if (!rev) continue;
          revisions.push(rev);
          const hashes = [rev.stateObject.sha256, ...rev.assets.map((a) => a.sha256)];
          for (const h of hashes) {
            if (options.kind === "incremental" && options.knownObjectHashes?.has(h)) continue;
            if (objects[h]) continue;
            const localBytes = await this.#store.getBlob(h);
            if (!localBytes) {
              throw new Error(`Projeto "${p.title}" possui mídia apenas na nuvem (${h.slice(0, 12)}). Baixe antes de exportar como backup completo.`);
            }
            objects[h] = localBytes;
          }
        }
      }

      const settings = options.includeSettings !== false || options.kind === "settings"
        ? await this.#store.listSettings(scope)
        : [];
      const trash = options.includeTrash ? await this.#store.listTrash(scope) : [];
      const tombstones = await this.#store.listTombstones(scope);

      return await createPortableBackup({
        kind: options.kind,
        projects: selectedProjects,
        revisions,
        objects,
        settings,
        trash,
        tombstones,
        password: options.password ?? null,
        baseBackupId: options.baseBackupId ?? null,
        baseManifestHash: options.baseManifestHash ?? null,
      });
    } finally {
      if (exportPinId && this.#session.authenticated) {
        await this.#apiFetch("/api/cloud-sync/v1/exports/pin", {
          method: "POST",
          body: JSON.stringify({ action: "release", pinId: exportPinId }),
        }).catch(() => {});
      }
    }
  }

  /**
   * Verifica um ou mais arquivos `.sltbackup` sem modificar nenhum dado local.
   */
  async verifyPortableBackup(archiveBytes: Uint8Array, password?: string | null) {
    return readAndVerifyPortableBackup(archiveBytes, { password: password ?? null });
  }

  /**
   * Importa backup completo ou cadeia incremental localmente sem exigir conta Google.
   * Política padrão: preserva projetos existentes e importa conflitos como cópia (novo UUID) sem adotar IDs purgados.
   */
  async importPortableBackupChain(
    archives: Array<{ bytes: Uint8Array; password?: string | null }>,
    options: { conflictPolicy?: "copy" | "merge" | "replace"; queueForCloud?: boolean } = {},
  ): Promise<{ importedProjects: number; importedSettings: number }> {
    const verified = [];
    for (const a of archives) {
      verified.push(await readAndVerifyPortableBackup(a.bytes, { password: a.password ?? null }));
    }
    const materialized = await materializeIncrementalChain(verified);
    const scope = this.accountScope;
    const policy = options.conflictPolicy ?? "copy";
    const tombstones = new Set((await this.#store.listTombstones(scope)).map((t) => t.entityId));

    // Grava todos os objetos validados no staging/store local primeiro
    for (const [hash, data] of Object.entries(materialized.objects)) {
      await this.#store.putBlob(data, { expectedSha256: hash });
    }

    let importedProjects = 0;
    for (const rawProj of materialized.projects as Array<{ projectId: string; moduleId: string; title?: string; headRevisionId?: string | null; lifecycle?: string }>) {
      const existing = await this.#store.getProject(scope, rawProj.projectId);
      const isPurged = tombstones.has(rawProj.projectId);
      const needsNewId = isPurged || (existing && policy === "copy");
      const targetId = needsNewId ? generateUuid() : rawProj.projectId;
      const targetRev = materialized.revisions.find((r) => r.revisionId === rawProj.headRevisionId)
        ?? materialized.revisions.find((r) => r.projectId === rawProj.projectId);
      if (!targetRev) continue;

      const importedRev: ProjectManifest = needsNewId
        ? { ...targetRev, projectId: targetId, revisionId: generateUuid(), parents: [] }
        : targetRev;
      await this.#store.putRevision(importedRev);

      await this.#store.putProject({
        projectId: targetId,
        accountScope: scope,
        moduleId: importedRev.moduleId,
        title: needsNewId ? `${importedRev.title} (importado)` : importedRev.title,
        lifecycle: LIFECYCLE_STATES.ACTIVE,
        syncState: options.queueForCloud && this.#session.authenticated ? "queued" : "localOnly",
        headRevisionId: importedRev.revisionId,
        conflictHeads: [],
        revisionIds: [importedRev.revisionId],
        localAvailable: true,
        keepOffline: true,
        updatedAt: nowUtcRfc3339(),
        lastSyncedAt: null,
        lastError: null,
        estimatedBytes: importedRev.stateObject.bytes + importedRev.assets.reduce((s, a) => s + a.bytes, 0),
      });
      const stBytes = materialized.objects[importedRev.stateObject.sha256];
      if (stBytes) {
        await this.#materializeProjectToOpfs(importedRev, stBytes, materialized.objects).catch(() => false);
      }
      importedProjects++;
    }

    let importedSettings = 0;
    for (const s of materialized.settings) {
      if (isSettingSyncable(s.key)) {
        await this.#store.putSetting(scope, s);
        importedSettings++;
      }
    }

    this.#emit();
    return { importedProjects, importedSettings };
  }

  /**
   * Alias retrocompatível para `ingestAllLocalProjects`.
   */
  async ingestLocalMusicProjects(): Promise<number> {
    return this.ingestAllLocalProjects();
  }

  /**
   * Descobre projetos locais existentes no OPFS (Estúdio Musical `musica/<id>`, Estúdio de Vídeo `estudio/<id>`,
   * Estúdio de Imagem `imagem/<id>`) e registra novos/alterados automaticamente no catálogo do SLT Cloud Sync.
   */
  async ingestAllLocalProjects(): Promise<number> {
    if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return 0;
    const scope = this.accountScope;
    let root: FileSystemDirectoryHandle;
    try {
      root = await navigator.storage.getDirectory();
    } catch {
      return 0;
    }

    const [trashList, tombstones, existingOutbox] = await Promise.all([
      this.#store.listTrash(scope),
      this.#store.listTombstones(scope),
      this.#store.listOutbox(scope),
    ]);
    const trashedIds = new Set(trashList.map((t) => t.projectId));
    const purgedIds = new Set(tombstones.map((t) => t.entityId));
    const deletedAtById = new Map<string, number>();
    for (const t of trashList) deletedAtById.set(t.projectId, t.deletedAtMs || 0);
    for (const t of tombstones) {
      deletedAtById.set(t.entityId, Math.max(deletedAtById.get(t.entityId) ?? 0, Date.parse(t.purgedAt) || 0));
    }
    const queuedIds = new Set(existingOutbox.filter((o) => o.kind === "project").map((o) => o.entityId));
    let ingested = 0;

    const upsertIfChanged = async (params: {
      projectId: string;
      moduleId: string;
      title: string;
      state: Record<string, unknown>;
      assets: Array<OpfsAsset>;
      migrationId: string;
      editedAtMs: number;
    }): Promise<boolean> => {
      const { projectId, moduleId, title, state, assets, migrationId, editedAtMs } = params;
      if (trashedIds.has(projectId) || purgedIds.has(projectId)) return false;
      const existing = await this.#store.getProject(scope, projectId);
      if (existing && (existing.lifecycle === LIFECYCLE_STATES.TRASHED || existing.lifecycle === LIFECYCLE_STATES.PURGED)) {
        return false;
      }
      const adapter = getWebModuleAdapter(moduleId);
      const probe = await adapter.serialize({
        projectId,
        title,
        state,
        assets,
        parents: existing?.headRevisionId ? [existing.headRevisionId] : [],
        authorDeviceId: this.#deviceId,
      });

      if (existing && existing.lifecycle === LIFECYCLE_STATES.ACTIVE && existing.headRevisionId) {
        const prevRev = await this.#store.getRevision(existing.headRevisionId);
        if (prevRev) {
          const prevAssetShas = prevRev.assets.map((a) => a.sha256).sort();
          const nextAssetShas = probe.manifest.assets.map((a) => a.sha256).sort();
          const sameAssets = prevAssetShas.length === nextAssetShas.length
            && prevAssetShas.every((s, idx) => s === nextAssetShas[idx]);
          if (prevRev.stateObject.sha256 === probe.manifest.stateObject.sha256 && sameAssets && existing.title === title) {
            if (this.#session.authenticated && existing.syncState === "localOnly" && !queuedIds.has(projectId)) {
              await this.#store.putProject({ ...existing, syncState: "queued" });
              await this.#store.putOutbox({
                opId: generateUuid(),
                accountScope: scope,
                kind: "project",
                entityId: projectId,
                baseRevisionId: prevRev.parents[0] ?? null,
                payload: {
                  projectId,
                  moduleId: existing.moduleId,
                  revisionId: prevRev.revisionId,
                  parents: prevRev.parents,
                  baseRevisionId: prevRev.parents[0] ?? null,
                  stateObject: prevRev.stateObject,
                  assets: prevRev.assets,
                },
                attempts: 0,
                status: "queued",
                lastError: null,
                resumableSessions: {},
                createdAtMs: Date.now(),
                updatedAtMs: Date.now(),
              });
              return true;
            }
            return false;
          }
        }
      }

      await this.saveProjectLocal({
        projectId,
        moduleId,
        title,
        state,
        assets,
        keepOffline: true,
        migrationId,
        editedAtMs,
      });
      return true;
    };

    // Varre as três pastas do OPFS lendo só os JSON e os metadados (tamanho/data) das mídias.
    const candidates: OpfsCandidate[] = [];
    const presentKeys = new Set<string>();
    const scannedModules = new Set<string>();
    const scanFolder = async (folder: string, moduleId: OpfsCandidate["moduleId"]) => {
      let dir: FileSystemDirectoryHandle;
      try {
        dir = await root.getDirectoryHandle(folder);
      } catch {
        return; // pasta ainda não existe: nada a comparar
      }
      try {
        for await (const [dirName, handle] of (dir as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
          if (handle.kind !== "directory") continue;
          presentKeys.add(`${moduleId}:${dirName}`);
          try {
            const cand = await this.#candidateFor(moduleId, dirName, handle as FileSystemDirectoryHandle);
            if (cand) {
              candidates.push(cand);
              presentKeys.add(cand.key);
            }
          } catch { /* pasta inválida */ }
        }
        scannedModules.add(moduleId);
      } catch { /* listagem interrompida: não conclui que algo foi apagado */ }
    };
    await scanFolder("musica", "music-studio");
    await scanFolder("estudio", "video-studio");
    await scanFolder("imagem", "image-editor");

    const disk = this.#loadDiskState(scope);
    let diskChanged = false;

    // Pasta apagada no estúdio: projeto que já estava na nuvem fica "só na nuvem" (sem apagar do SLT Cloud);
    // projeto que nunca subiu vai para a Lixeira local (90 dias, recuperável).
    for (const key of Object.keys(disk)) {
      if (presentKeys.has(key)) continue;
      const sep = key.indexOf(":");
      const moduleId = key.slice(0, sep);
      const projectId = key.slice(sep + 1);
      if (!scannedModules.has(moduleId)) continue;
      delete disk[key];
      diskChanged = true;
      const rec = await this.#store.getProject(scope, projectId);
      if (!rec || rec.lifecycle !== LIFECYCLE_STATES.ACTIVE || rec.deviceRemoved) continue;
      if (rec.headRevisionId && rec.syncState === "synced") {
        await this.#store.putProject({ ...rec, deviceRemoved: true, localAvailable: false, syncState: "remoteOnly" });
      } else {
        for (const o of existingOutbox) {
          if (o.kind === "project" && o.entityId === projectId) await this.#store.deleteOutbox(o.opId);
        }
        await this.moveToTrash(projectId).catch(() => undefined);
      }
    }

    for (const cand of candidates) {
      if (trashedIds.has(cand.projectId) || purgedIds.has(cand.projectId)) {
        // Excluído (Lixeira ou de vez): só volta se foi editado DEPOIS da exclusão. A última alteração vale.
        const deletedRec = await this.#store.getProject(scope, cand.projectId);
        const deletedAt = Math.max(
          deletedAtById.get(cand.projectId) ?? 0,
          deletedRec?.updatedAt ? (Date.parse(deletedRec.updatedAt) || 0) : 0,
        );
        if (decideLastWriterWins(cand.editedAtMs, deletedAt + 1) !== "incoming") continue;
        await this.#store.deleteTrash(scope, cand.projectId);
        await this.#store.deleteTombstone(scope, cand.projectId);
        if (deletedRec) {
          await this.#store.putProject({
            ...deletedRec,
            lifecycle: LIFECYCLE_STATES.ACTIVE,
            syncState: "queued",
            headRevisionId: deletedRec.lifecycle === LIFECYCLE_STATES.PURGED ? null : deletedRec.headRevisionId,
          });
        }
        trashedIds.delete(cand.projectId);
        purgedIds.delete(cand.projectId);
        delete disk[cand.key];
        diskChanged = true;
        const loadedBack = await cand.load();
        if (!loadedBack) continue;
        await this.saveProjectLocal({
          projectId: cand.projectId,
          moduleId: cand.moduleId,
          title: loadedBack.title,
          state: loadedBack.state,
          assets: loadedBack.assets,
          keepOffline: true,
          migrationId: loadedBack.migrationId,
          editedAtMs: cand.editedAtMs,
        });
        ingested++;
        const back = await this.#store.getProject(scope, cand.projectId);
        if (back) disk[cand.key] = { qfp: cand.qfp, rev: back.headRevisionId };
        continue;
      }
      let rec = await this.#store.getProject(scope, cand.projectId);
      if (rec?.deviceRemoved) {
        // A pasta voltou (o usuário baixou ou recriou o projeto): volta a valer a cópia local.
        rec = { ...rec, deviceRemoved: false, localAvailable: true, syncState: rec.syncState === "remoteOnly" ? "synced" : rec.syncState };
        await this.#store.putProject(rec);
      }
      const prev = disk[cand.key];
      if (prev && prev.qfp === cand.qfp && rec && rec.lifecycle === LIFECYCLE_STATES.ACTIVE
        && rec.headRevisionId && rec.headRevisionId === prev.rev) {
        continue; // nada mudou desde a última indexação
      }
      const loaded = await cand.load();
      if (!loaded) continue;
      if (await upsertIfChanged({ projectId: cand.projectId, moduleId: cand.moduleId, editedAtMs: cand.editedAtMs, ...loaded })) {
        ingested++;
      }
      const after = await this.#store.getProject(scope, cand.projectId);
      if (after && after.lifecycle === LIFECYCLE_STATES.ACTIVE) {
        disk[cand.key] = { qfp: cand.qfp, rev: after.headRevisionId };
        diskChanged = true;
      }
    }
    if (diskChanged) this.#saveDiskState(scope, disk);
    if (ingested > 0) this.#emit();

    return ingested;
  }

  async #ensureBlobLocal(sha256: string, accessToken: string): Promise<Uint8Array> {
    const local = await this.#store.getBlob(sha256);
    if (local && (await sha256Hex(local)) === sha256) return local;
    const fileId = await this.#store.getBlobDriveFileId(sha256);
    if (!fileId) throw new Error(`Objeto não localizado no Drive (${sha256.slice(0, 12)}).`);
    const downloaded = await this.#drive.downloadBytes(accessToken, fileId, { expectedSha256: sha256 });
    await this.#store.putBlob(downloaded, { expectedSha256: sha256, driveFileId: fileId });
    return downloaded;
  }

  async #hasOpfsProject(moduleId: string, projectId: string): Promise<boolean> {
    try {
      if (moduleId === "stickers") return true; // Figurinhas ficam em IndexedDB na Web
      if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return false;
      const root = await navigator.storage.getDirectory();
      if (moduleId === "music-studio") {
        const d = await (await root.getDirectoryHandle("musica")).getDirectoryHandle(projectId);
        await d.getFileHandle("projeto.json");
        return true;
      }
      if (moduleId === "video-studio") {
        const d = await (await root.getDirectoryHandle("estudio")).getDirectoryHandle(projectId);
        await d.getFileHandle("projeto.json");
        return true;
      }
      if (moduleId === "image-editor") {
        const d = await (await root.getDirectoryHandle("imagem")).getDirectoryHandle(projectId);
        await d.getFileHandle("manifest.json");
        return true;
      }
      return true;
    } catch {
      return false;
    }
  }

  async #writeOpfsRelPath(baseDir: FileSystemDirectoryHandle, relPath: string, data: Uint8Array): Promise<void> {
    const parts = relPath.split("/").filter(Boolean);
    let cur = baseDir;
    for (let i = 0; i < parts.length - 1; i++) {
      cur = await cur.getDirectoryHandle(parts[i], { create: true });
    }
    const fh = await cur.getFileHandle(parts[parts.length - 1], { create: true });
    const ws = await fh.createWritable();
    await ws.write(data as unknown as BufferSource);
    await ws.close();
  }

  async #materializeProjectToOpfs(
    manifest: ProjectManifest,
    stateBytes: Uint8Array,
    assetsBytes: Record<string, Uint8Array>,
  ): Promise<boolean> {
    if (manifest.moduleId === "stickers") return true;
    if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return false;
    const root = await navigator.storage.getDirectory();

    if (manifest.moduleId === "music-studio") {
      const musicaDir = await root.getDirectoryHandle("musica", { create: true });
      const projDir = await musicaDir.getDirectoryHandle(manifest.projectId, { create: true });
      const midiasDir = await projDir.getDirectoryHandle("midias", { create: true });

      for (const asset of manifest.assets) {
        const data = assetsBytes[asset.sha256];
        if (!data) continue;
        const safeName = (asset.originalName || `${asset.assetId}.wav`).replace(/^.*[\\/]/, "");
        if (!safeName) continue;
        const fh = await midiasDir.getFileHandle(safeName, { create: true });
        const ws = await fh.createWritable();
        await ws.write(data as unknown as BufferSource);
        await ws.close();
      }

      for (const targetName of ["projeto.json.tmp", "projeto.json"]) {
        const fh = await projDir.getFileHandle(targetName, { create: true });
        const ws = await fh.createWritable();
        await ws.write(stateBytes as unknown as BufferSource);
        await ws.close();
      }
      return true;
    }

    if (manifest.moduleId === "video-studio") {
      const parsed = JSON.parse(utf8Decode(stateBytes)) as {
        title?: string;
        projeto?: Record<string, unknown>;
        files?: Array<{ relPath?: string; sha256?: string }>;
      };
      if (!parsed.projeto || !isSafeRelPath(manifest.projectId) || manifest.projectId.includes("/")) return false;
      const estudioDir = await root.getDirectoryHandle("estudio", { create: true });
      const projDir = await estudioDir.getDirectoryHandle(manifest.projectId, { create: true });
      for (const f of parsed.files ?? []) {
        if (!f.relPath || !f.sha256 || !isSafeRelPath(f.relPath)) continue;
        const data = assetsBytes[f.sha256];
        if (!data) continue;
        await this.#writeOpfsRelPath(projDir, f.relPath, data);
      }
      const title = parsed.title || manifest.title || "Estúdio de Vídeo";
      await this.#writeOpfsRelPath(projDir, "meta.json", utf8Encode(JSON.stringify({ projectId: manifest.projectId, title })));
      await this.#writeOpfsRelPath(projDir, "projeto.json", utf8Encode(JSON.stringify(parsed.projeto)));
      return true;
    }

    if (manifest.moduleId === "image-editor") {
      const parsed = JSON.parse(utf8Decode(stateBytes)) as {
        documentId?: string;
        manifest?: Record<string, unknown> & { documentId?: string };
        files?: Array<{ relPath?: string; sha256?: string }>;
      };
      if (!parsed.manifest) return false;
      const docId = parsed.documentId || parsed.manifest.documentId || manifest.projectId;
      if (!isSafeRelPath(docId) || docId.includes("/")) return false;
      const imgRoot = await root.getDirectoryHandle("imagem", { create: true });
      const docDir = await imgRoot.getDirectoryHandle(docId, { create: true });
      for (const f of parsed.files ?? []) {
        if (!f.relPath || !f.sha256 || !isSafeRelPath(f.relPath)) continue;
        const data = assetsBytes[f.sha256];
        if (!data) continue;
        await this.#writeOpfsRelPath(docDir, f.relPath, data);
      }
      await this.#writeOpfsRelPath(docDir, "manifest.json", utf8Encode(JSON.stringify(parsed.manifest)));
      return true;
    }

    return true;
  }

  /**
   * Descobre projetos OPFS legados para o assistente de primeira conexão / migração.
   */
  async scanMigrationCandidates() {
    const candidates = await discoverExistingOpfsMusicProjects();
    const existing = await this.#store.listProjects(this.accountScope);
    const migrated = new Set(existing.map((p) => p.migrationId).filter(Boolean));
    return candidates.map((c) => ({
      ...c,
      alreadyMigrated: migrated.has(c.migrationId),
    }));
  }

  async getPreferences(): Promise<ClientSyncPreferences> {
    return this.#store.getPrefs(this.accountScope);
  }

  async updatePreferences(patch: Partial<ClientSyncPreferences>): Promise<ClientSyncPreferences> {
    const next = await this.#store.savePrefs(this.accountScope, patch);
    this.#emit();
    return next;
  }

  startAdaptivePolling(): void {
    this.stopPolling();
    const scheduleNext = (delayMs: number) => {
      this.#pollTimer = setTimeout(async () => {
        if (typeof document !== "undefined" && document.hidden) {
          scheduleNext(60_000);
          return;
        }
        if (this.#session.authenticated && !this.#session.deletionPending) {
          const prefs = await this.getPreferences();
          if (prefs.autoSync) {
            const res = await this.syncNow();
            scheduleNext(res.pushed + res.pulled > 0 ? 30_000 : 60_000);
            return;
          }
        }
        scheduleNext(60_000);
      }, delayMs);
    };
    scheduleNext(30_000);
  }

  stopPolling(): void {
    if (this.#pollTimer) {
      clearTimeout(this.#pollTimer);
      this.#pollTimer = null;
    }
  }
}

let singletonEngine: CloudSyncEngine | null = null;
export function getWebCloudSyncEngine(): CloudSyncEngine {
  if (!singletonEngine) singletonEngine = new CloudSyncEngine();
  return singletonEngine;
}
