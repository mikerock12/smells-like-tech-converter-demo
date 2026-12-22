/**
 * Transporte Google Drive API v3 (espaço appDataFolder) com suporte a:
 * - listagem paginada com fields mínimos e filtro por namespace
 * - changes.getStartPageToken + changes.list
 * - upload multipart (objetos pequenos) e upload resumable com Content-Range / 308 / status probe
 * - download por streaming com verificação SHA-256 end-to-end e suporte a Range
 * - consulta de quota (about.get) sem assumir 15 GB quando ilimitado/não informado
 * - backoff exponencial com jitter e respeito estrito a Retry-After
 *
 * Nunca loga tokens ou URLs de sessão resumable.
 */

import {
  DEFAULT_CHUNK_SIZE_BYTES,
  ERROR_CODES,
  RESUMABLE_CHUNK_GRANULARITY_BYTES,
  sha256Hex,
} from "../../packages/cloud-sync-contracts/index.mjs";

export const DRIVE_API_BASE = "https://www.googleapis.com/drive/v3";
export const DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3";

export interface DriveFileMeta {
  id: string;
  name: string;
  size?: string;
  mimeType?: string;
  md5Checksum?: string;
  sha256Checksum?: string;
  modifiedTime?: string;
  appProperties?: Record<string, string>;
}

export interface DriveQuotaInfo {
  available: boolean;
  limitBytes: number | null;
  usageBytes: number | null;
  usageInDriveBytes: number | null;
  usageInDriveTrashBytes: number | null;
  unlimitedOrUnspecified: boolean;
  emailAddress?: string;
}

export class DriveTransportError extends Error {
  readonly code: string;
  readonly httpStatus: number;
  readonly retryable: boolean;
  readonly retryAfterMs: number | null;

  constructor(
    code: string,
    message: string,
    httpStatus: number,
    retryable = false,
    retryAfterMs: number | null = null,
  ) {
    super(message);
    this.name = "DriveTransportError";
    this.code = code;
    this.httpStatus = httpStatus;
    this.retryable = retryable;
    this.retryAfterMs = retryAfterMs;
  }
}

export interface DriveTransportOptions {
  apiBase?: string;
  uploadBase?: string;
  fetchImpl?: typeof fetch;
  maxRetries?: number;
  baseDelayMs?: number;
  sleepImpl?: (ms: number) => Promise<void>;
}

function parseRetryAfterMs(headerVal: string | null): number | null {
  if (!headerVal) return null;
  const secs = Number(headerVal);
  if (Number.isFinite(secs) && secs >= 0) return Math.round(secs * 1000);
  const dateMs = Date.parse(headerVal);
  if (!Number.isNaN(dateMs)) return Math.max(0, dateMs - Date.now());
  return null;
}

async function classifyDriveError(res: Response): Promise<DriveTransportError> {
  const status = res.status;
  const retryAfterMs = parseRetryAfterMs(res.headers.get("retry-after"));
  let reason = "";
  let message = `Drive API respondeu HTTP ${status}`;
  try {
    const body = await res.json() as {
      error?: { message?: string; errors?: Array<{ reason?: string; message?: string }> };
    };
    reason = body.error?.errors?.[0]?.reason ?? "";
    if (body.error?.message) message = body.error.message.slice(0, 200);
  } catch {
    // corpo não JSON
  }

  if (status === 401) {
    return new DriveTransportError(ERROR_CODES.UNAUTHORIZED, message, status, false);
  }
  if (status === 507 || reason === "storageQuotaExceeded") {
    return new DriveTransportError(ERROR_CODES.QUOTA_EXCEEDED, message, status, false);
  }
  if (status === 429 || reason === "rateLimitExceeded" || reason === "userRateLimitExceeded") {
    return new DriveTransportError(ERROR_CODES.RATE_LIMITED, message, status, true, retryAfterMs);
  }
  if (status === 403) {
    if (reason === "insufficientFilePermissions" || reason === "insufficientPermissions" || reason === "accessNotConfigured") {
      return new DriveTransportError(ERROR_CODES.SCOPE_DENIED, message, status, false);
    }
    return new DriveTransportError(ERROR_CODES.SCOPE_DENIED, message, status, false);
  }
  if (status === 404) {
    return new DriveTransportError(ERROR_CODES.BLOB_MISSING, message, status, false);
  }
  if (status >= 500) {
    return new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, message, status, true, retryAfterMs);
  }
  return new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, message, status, false);
}

/**
 * Extrai o próximo offset confirmado de um cabeçalho `Range: bytes=0-524287` em respostas HTTP 308.
 */
export function parseDriveResumableRangeOffset(rangeHeader: string | null): number {
  if (!rangeHeader) return 0;
  const m = /bytes=0-(\d+)/i.exec(rangeHeader);
  if (!m) return 0;
  return Number(m[1]) + 1;
}

export class DriveTransport {
  readonly #apiBase: string;
  readonly #uploadBase: string;
  readonly #fetch: typeof fetch;
  readonly #maxRetries: number;
  readonly #baseDelayMs: number;
  readonly #sleep: (ms: number) => Promise<void>;

  constructor(options: DriveTransportOptions = {}) {
    this.#apiBase = (options.apiBase ?? DRIVE_API_BASE).replace(/\/+$/, "");
    this.#uploadBase = (options.uploadBase ?? DRIVE_UPLOAD_BASE).replace(/\/+$/, "");
    this.#fetch = options.fetchImpl ?? ((input, init) => fetch(input, init));
    this.#maxRetries = options.maxRetries ?? 4;
    this.#baseDelayMs = options.baseDelayMs ?? 300;
    this.#sleep = options.sleepImpl ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
  }

  async #requestWithRetry(url: string, init: RequestInit): Promise<Response> {
    let lastError: unknown;
    for (let attempt = 0; attempt <= this.#maxRetries; attempt++) {
      try {
        const res = await this.#fetch(url, init);
        if (res.ok || res.status === 308 || res.status === 206 || res.status === 204) {
          return res;
        }
        const err = await classifyDriveError(res);
        if (!err.retryable || attempt === this.#maxRetries) throw err;
        const backoff = err.retryAfterMs ?? Math.round(this.#baseDelayMs * Math.pow(2, attempt) * (0.7 + Math.random() * 0.6));
        await this.#sleep(Math.min(backoff, 30_000));
        lastError = err;
      } catch (err) {
        if (err instanceof DriveTransportError) {
          if (!err.retryable || attempt === this.#maxRetries) throw err;
          lastError = err;
        } else {
          if (attempt === this.#maxRetries) {
            throw new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, "Falha de rede ao acessar Google Drive.", 0, true);
          }
          const backoff = Math.round(this.#baseDelayMs * Math.pow(2, attempt) * (0.7 + Math.random() * 0.6));
          await this.#sleep(Math.min(backoff, 30_000));
          lastError = err;
        }
      }
    }
    throw lastError;
  }

  async getAboutQuota(accessToken: string): Promise<DriveQuotaInfo> {
    const url = `${this.#apiBase}/about?fields=storageQuota,user(emailAddress)`;
    const res = await this.#requestWithRetry(url, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    const data = await res.json() as {
      storageQuota?: {
        limit?: string;
        usage?: string;
        usageInDrive?: string;
        usageInDriveTrash?: string;
      };
      user?: { emailAddress?: string };
    };
    const sq = data.storageQuota;
    const limit = sq?.limit !== undefined && sq.limit !== "" ? Number(sq.limit) : null;
    const usage = sq?.usage !== undefined && sq.usage !== "" ? Number(sq.usage) : null;
    const usageInDrive = sq?.usageInDrive !== undefined && sq.usageInDrive !== "" ? Number(sq.usageInDrive) : null;
    const usageInTrash = sq?.usageInDriveTrash !== undefined && sq.usageInDriveTrash !== "" ? Number(sq.usageInDriveTrash) : null;
    return {
      available: Boolean(sq),
      limitBytes: limit !== null && Number.isFinite(limit) ? limit : null,
      usageBytes: usage !== null && Number.isFinite(usage) ? usage : null,
      usageInDriveBytes: usageInDrive !== null && Number.isFinite(usageInDrive) ? usageInDrive : null,
      usageInDriveTrashBytes: usageInTrash !== null && Number.isFinite(usageInTrash) ? usageInTrash : null,
      unlimitedOrUnspecified: limit === null,
      emailAddress: data.user?.emailAddress,
    };
  }

  async generateIds(accessToken: string, count = 1): Promise<string[]> {
    const safeCount = Math.max(1, Math.min(100, Math.trunc(count)));
    const url = `${this.#apiBase}/files/generateIds?count=${safeCount}&space=appDataFolder`;
    const res = await this.#requestWithRetry(url, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    const data = await res.json() as { ids?: string[] };
    return data.ids ?? [];
  }

  async listAppDataFiles(
    accessToken: string,
    params: { namespace?: string; kind?: string; pageToken?: string; pageSize?: number } = {},
  ): Promise<{ files: DriveFileMeta[]; nextPageToken: string | null }> {
    const qParts = ["'appDataFolder' in parents", "trashed = false"];
    if (params.namespace) {
      qParts.push(`appProperties has { key='sltNamespace' and value='${params.namespace.replace(/'/g, "")}' }`);
    }
    if (params.kind) {
      qParts.push(`appProperties has { key='kind' and value='${params.kind.replace(/'/g, "")}' }`);
    }
    const qs = new URLSearchParams({
      spaces: "appDataFolder",
      q: qParts.join(" and "),
      pageSize: String(Math.min(1000, params.pageSize ?? 200)),
      fields: "nextPageToken,files(id,name,size,mimeType,md5Checksum,sha256Checksum,modifiedTime,appProperties)",
    });
    if (params.pageToken) qs.set("pageToken", params.pageToken);

    const res = await this.#requestWithRetry(`${this.#apiBase}/files?${qs.toString()}`, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    const data = await res.json() as { files?: DriveFileMeta[]; nextPageToken?: string };
    return {
      files: data.files ?? [],
      nextPageToken: data.nextPageToken ?? null,
    };
  }

  async listAllAppDataFiles(accessToken: string, namespace: string, kind?: string): Promise<DriveFileMeta[]> {
    const all: DriveFileMeta[] = [];
    let pageToken: string | undefined;
    do {
      const page = await this.listAppDataFiles(accessToken, { namespace, kind, pageToken });
      all.push(...page.files);
      pageToken = page.nextPageToken ?? undefined;
    } while (pageToken);
    return all;
  }

  async getStartPageToken(accessToken: string): Promise<string> {
    const res = await this.#requestWithRetry(`${this.#apiBase}/changes/startPageToken`, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    const data = await res.json() as { startPageToken: string };
    return data.startPageToken;
  }

  async listChanges(
    accessToken: string,
    pageToken: string,
    pageSize = 200,
  ): Promise<{
    changes: Array<{ fileId: string; removed: boolean; file?: DriveFileMeta }>;
    nextPageToken: string | null;
    newStartPageToken: string | null;
  }> {
    const qs = new URLSearchParams({
      pageToken,
      spaces: "appDataFolder",
      pageSize: String(Math.min(1000, pageSize)),
      fields: "nextPageToken,newStartPageToken,changes(fileId,removed,file(id,name,size,mimeType,sha256Checksum,modifiedTime,appProperties))",
    });
    const res = await this.#requestWithRetry(`${this.#apiBase}/changes?${qs.toString()}`, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    const data = await res.json() as {
      changes?: Array<{ fileId: string; removed?: boolean; file?: DriveFileMeta }>;
      nextPageToken?: string;
      newStartPageToken?: string;
    };
    return {
      changes: (data.changes ?? []).map((c) => ({
        fileId: c.fileId,
        removed: Boolean(c.removed),
        file: c.file,
      })),
      nextPageToken: data.nextPageToken ?? null,
      newStartPageToken: data.newStartPageToken ?? null,
    };
  }

  async getFileMetadata(accessToken: string, fileId: string): Promise<DriveFileMeta> {
    const qs = new URLSearchParams({
      fields: "id,name,size,mimeType,md5Checksum,sha256Checksum,modifiedTime,appProperties",
    });
    const res = await this.#requestWithRetry(`${this.#apiBase}/files/${encodeURIComponent(fileId)}?${qs.toString()}`, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    return res.json() as Promise<DriveFileMeta>;
  }

  async deleteFile(accessToken: string, fileId: string): Promise<void> {
    await this.#requestWithRetry(`${this.#apiBase}/files/${encodeURIComponent(fileId)}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${accessToken}` },
    });
  }

  /**
   * Upload multipart atômico para objetos imutáveis pequenos (manifestos, recibos, checkpoints, settings).
   */
  async uploadMultipart(
    accessToken: string,
    params: {
      fileId?: string;
      name: string;
      appProperties: Record<string, string>;
      mimeType: string;
      bytes: Uint8Array;
    },
  ): Promise<DriveFileMeta> {
    const boundary = `slt_cs_${crypto.randomUUID().replaceAll("-", "")}`;
    const metadata: Record<string, unknown> = {
      name: params.name,
      parents: ["appDataFolder"],
      mimeType: params.mimeType,
      appProperties: params.appProperties,
    };
    if (params.fileId) metadata.id = params.fileId;

    const enc = new TextEncoder();
    const head = enc.encode(
      `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${JSON.stringify(metadata)}\r\n` +
      `--${boundary}\r\nContent-Type: ${params.mimeType}\r\n\r\n`,
    );
    const tail = enc.encode(`\r\n--${boundary}--`);
    const body = new Uint8Array(head.length + params.bytes.length + tail.length);
    body.set(head, 0);
    body.set(params.bytes, head.length);
    body.set(tail, head.length + params.bytes.length);

    const url = `${this.#uploadBase}/files?uploadType=multipart&fields=id,name,size,mimeType,md5Checksum,sha256Checksum,modifiedTime,appProperties`;
    const res = await this.#requestWithRetry(url, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": `multipart/related; boundary=${boundary}`,
      },
      body,
    });
    return res.json() as Promise<DriveFileMeta>;
  }

  /**
   * Inicia sessão de upload retomável (resumable) para objetos grandes.
   * ATENÇÃO: A URL retornada é credencial sensível — jamais gravar em logs públicos.
   */
  async startResumableUpload(
    accessToken: string,
    params: {
      fileId?: string;
      name: string;
      appProperties: Record<string, string>;
      mimeType: string;
      totalBytes: number;
    },
  ): Promise<string> {
    const metadata: Record<string, unknown> = {
      name: params.name,
      parents: ["appDataFolder"],
      mimeType: params.mimeType,
      appProperties: params.appProperties,
    };
    if (params.fileId) metadata.id = params.fileId;

    const url = `${this.#uploadBase}/files?uploadType=resumable&fields=id,name,size,mimeType,md5Checksum,sha256Checksum,modifiedTime,appProperties`;
    const res = await this.#requestWithRetry(url, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json; charset=UTF-8",
        "X-Upload-Content-Type": params.mimeType,
        "X-Upload-Content-Length": String(params.totalBytes),
      },
      body: JSON.stringify(metadata),
    });
    const location = res.headers.get("location");
    if (!location) {
      throw new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, "Drive não retornou cabeçalho Location para upload resumable.", res.status);
    }
    return location;
  }

  /**
   * Consulta quantos bytes já foram confirmados pelo Google Drive após interrupção/timeout.
   */
  async probeResumableOffset(sessionUri: string, totalBytes: number): Promise<{ completed: boolean; nextOffset: number; file?: DriveFileMeta }> {
    const res = await this.#fetch(sessionUri, {
      method: "PUT",
      headers: { "Content-Range": `bytes */${totalBytes}` },
    });
    if (res.status === 200 || res.status === 201) {
      return { completed: true, nextOffset: totalBytes, file: await res.json() as DriveFileMeta };
    }
    if (res.status === 308) {
      return { completed: false, nextOffset: parseDriveResumableRangeOffset(res.headers.get("range")) };
    }
    throw await classifyDriveError(res);
  }

  /**
   * Envia um blob completo (ou retoma a partir de `initialOffset` / `existingSessionUri`)
   * usando chunks múltiplos de 256 KiB e streaming por callback `readSlice`.
   */
  async uploadResumable(
    accessToken: string,
    params: {
      fileId?: string;
      name: string;
      appProperties: Record<string, string>;
      mimeType: string;
      totalBytes: number;
      readSlice: (offset: number, length: number) => Promise<Uint8Array> | Uint8Array;
      chunkSizeBytes?: number;
      existingSessionUri?: string | null;
      onSessionCreated?: (sessionUri: string) => void | Promise<void>;
      onProgress?: (confirmedBytes: number, totalBytes: number) => void | Promise<void>;
      signal?: AbortSignal;
    },
  ): Promise<DriveFileMeta> {
    const rawChunkSize = params.chunkSizeBytes ?? DEFAULT_CHUNK_SIZE_BYTES;
    const chunkSize = Math.max(
      RESUMABLE_CHUNK_GRANULARITY_BYTES,
      Math.floor(rawChunkSize / RESUMABLE_CHUNK_GRANULARITY_BYTES) * RESUMABLE_CHUNK_GRANULARITY_BYTES,
    );

    let sessionUri = params.existingSessionUri ?? null;
    let offset = 0;

    if (sessionUri) {
      try {
        const probe = await this.probeResumableOffset(sessionUri, params.totalBytes);
        if (probe.completed && probe.file) return probe.file;
        offset = probe.nextOffset;
      } catch (err) {
        // Sessão expirada (404/410) -> reinicia sessão limpa
        if (err instanceof DriveTransportError && (err.httpStatus === 404 || err.httpStatus === 410)) {
          sessionUri = null;
          offset = 0;
        } else {
          throw err;
        }
      }
    }

    if (!sessionUri) {
      sessionUri = await this.startResumableUpload(accessToken, {
        fileId: params.fileId,
        name: params.name,
        appProperties: params.appProperties,
        mimeType: params.mimeType,
        totalBytes: params.totalBytes,
      });
      await params.onSessionCreated?.(sessionUri);
    }

    if (params.totalBytes === 0) {
      const res = await this.#requestWithRetry(sessionUri, {
        method: "PUT",
        headers: {
          "Content-Type": params.mimeType,
          "Content-Range": "bytes */0",
        },
        body: new Uint8Array(0),
        signal: params.signal,
      });
      return res.json() as Promise<DriveFileMeta>;
    }

    while (offset < params.totalBytes) {
      if (params.signal?.aborted) {
        throw new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, "Upload cancelado pelo usuário.", 0, true);
      }
      const len = Math.min(chunkSize, params.totalBytes - offset);
      const slice = await params.readSlice(offset, len);
      const endByte = offset + slice.length - 1;

      const res = await this.#requestWithRetry(sessionUri, {
        method: "PUT",
        headers: {
          "Content-Type": params.mimeType,
          "Content-Range": `bytes ${offset}-${endByte}/${params.totalBytes}`,
        },
        body: slice as unknown as BodyInit,
        signal: params.signal,
      });

      if (res.status === 200 || res.status === 201) {
        await params.onProgress?.(params.totalBytes, params.totalBytes);
        return res.json() as Promise<DriveFileMeta>;
      }
      if (res.status === 308) {
        const nextOffset = parseDriveResumableRangeOffset(res.headers.get("range"));
        offset = nextOffset > offset ? nextOffset : offset + slice.length;
        await params.onProgress?.(offset, params.totalBytes);
        continue;
      }
      throw await classifyDriveError(res);
    }

    const finalProbe = await this.probeResumableOffset(sessionUri, params.totalBytes);
    if (finalProbe.completed && finalProbe.file) return finalProbe.file;
    throw new DriveTransportError(ERROR_CODES.DRIVE_UNAVAILABLE, "Upload resumable terminou sem confirmação final do Drive.", 500, true);
  }

  /**
   * Baixa um objeto do Drive, opcionalmente com Range, validando SHA-256 end-to-end quando esperado.
   */
  async downloadBytes(
    accessToken: string,
    fileId: string,
    options: {
      expectedSha256?: string;
      rangeStart?: number;
      rangeEnd?: number;
      signal?: AbortSignal;
    } = {},
  ): Promise<Uint8Array> {
    const headers: Record<string, string> = { Authorization: `Bearer ${accessToken}` };
    if (options.rangeStart !== undefined) {
      headers.Range = `bytes=${options.rangeStart}-${options.rangeEnd ?? ""}`;
    }
    const res = await this.#requestWithRetry(`${this.#apiBase}/files/${encodeURIComponent(fileId)}?alt=media`, {
      method: "GET",
      headers,
      signal: options.signal,
    });
    const bytes = new Uint8Array(await res.arrayBuffer());
    if (options.expectedSha256 && options.rangeStart === undefined) {
      const actual = await sha256Hex(bytes);
      if (actual !== options.expectedSha256) {
        throw new DriveTransportError(
          ERROR_CODES.INTEGRITY_MISMATCH,
          `SHA-256 divergente no download de ${fileId}: esperado ${options.expectedSha256}, recebido ${actual}.`,
          500,
          true,
        );
      }
    }
    return bytes;
  }
}
