/**
 * Codec portátil `.sltbackup` / `.sltproject` v1 (ZIP + AEAD AES-256-GCM segmentado + PBKDF2-HMAC-SHA256).
 * Implementa a especificação normativa em `docs/cloud-sync/backup-format-v1.md`:
 * - Modos: full, project, custom, settings, incremental
 * - Proteções: anti-zip-slip, anti-zip-bomb, nomes reservados Windows, rejeição de duplicatas,
 *   validação estrita de SHA-256, verificação sem importação, validação de cadeia incremental.
 */

import { unzipSync, zipSync } from "fflate";
import {
  base64ToBytes,
  bytesToBase64,
  canonicalizeJson,
  generateUuid,
  isValidSha256,
  nowUtcRfc3339,
  sha256Hex,
  utf8Decode,
  utf8Encode,
} from "./canonical.mjs";
import { ERROR_CODES, isSettingSyncable } from "./schemas.mjs";

export const BACKUP_FORMAT_VERSION = 1;
export const BACKUP_MAGIC = "SLTBACKUP";
export const ENCRYPTED_MAGIC = new Uint8Array([0x53, 0x4c, 0x54, 0x45]); // "SLTE"
export const DEFAULT_PBKDF2_ITERATIONS = 600_000;
export const MIN_PBKDF2_ITERATIONS = 100_000;
export const MAX_PBKDF2_ITERATIONS = 2_000_000;
export const DEFAULT_SEGMENT_SIZE_BYTES = 1024 * 1024; // 1 MiB

export const DEFAULT_READER_LIMITS = Object.freeze({
  maxEntries: 50_000,
  maxHeaderBytes: 64 * 1024,
  maxManifestBytes: 64 * 1024 * 1024,
  maxChecksumsBytes: 32 * 1024 * 1024,
  maxTotalUncompressedBytes: 16 * 1024 * 1024 * 1024, // 16 GiB
  maxExpansionRatio: 100,
});

const RESERVED_WIN_NAMES = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i;

export class BackupError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "BackupError";
    this.code = code;
  }
}

export function validateBackupEntryPath(entryPath) {
  if (typeof entryPath !== "string" || !entryPath.length || entryPath.length > 255) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Caminho de entrada inválido no backup: ${entryPath}`);
  }
  if (entryPath.startsWith("/") || entryPath.startsWith("\\") || entryPath.includes("\\") || /^[a-zA-Z]:/.test(entryPath)) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Caminho absoluto ou com barra invertida rejeitado: ${entryPath}`);
  }
  if (entryPath.includes("\0")) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Byte nulo no caminho de entrada.");
  }
  const segments = entryPath.split("/");
  if (segments.length > 2) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Profundidade de diretório excedida: ${entryPath}`);
  }
  for (const seg of segments) {
    if (!seg || seg === "." || seg === ".." || RESERVED_WIN_NAMES.test(seg)) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Segmento proibido no backup: ${entryPath}`);
    }
  }
  const allowed =
    entryPath === "header.json" ||
    entryPath === "manifest.json" ||
    entryPath === "manifest.json.enc" ||
    entryPath === "checksums.json" ||
    /^objects\/[0-9a-f]{64}(\.enc)?$/.test(entryPath);
  if (!allowed) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Entrada fora da allowlist do formato .sltbackup: ${entryPath}`);
  }
}

function writeU32BE(buf, offset, val) {
  buf[offset] = (val >>> 24) & 0xff;
  buf[offset + 1] = (val >>> 16) & 0xff;
  buf[offset + 2] = (val >>> 8) & 0xff;
  buf[offset + 3] = val & 0xff;
}

function readU32BE(buf, offset) {
  return (
    ((buf[offset] << 24) >>> 0) |
    (buf[offset + 1] << 16) |
    (buf[offset + 2] << 8) |
    buf[offset + 3]
  ) >>> 0;
}

async function deriveAesKey(password, salt, iterations) {
  if (typeof password !== "string" || !password.length) {
    throw new BackupError(ERROR_CODES.BACKUP_WRONG_PASSWORD, "Senha obrigatória para backup criptografado.");
  }
  if (!Number.isInteger(iterations) || iterations < MIN_PBKDF2_ITERATIONS || iterations > MAX_PBKDF2_ITERATIONS) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Iterações PBKDF2 fora do intervalo permitido: ${iterations}`);
  }
  const baseKey = await crypto.subtle.importKey("raw", utf8Encode(password), "PBKDF2", false, ["deriveKey"]);
  return crypto.subtle.deriveKey(
    { name: "PBKDF2", salt, iterations, hash: "SHA-256" },
    baseKey,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
}

/**
 * Criptografa um buffer em segmentos autenticados AES-256-GCM conforme docs/cloud-sync/backup-format-v1.md.
 */
export async function encryptSegmentedBlob(plaintext, aesKey, backupId, logicalPath, segmentSizeBytes = DEFAULT_SEGMENT_SIZE_BYTES) {
  const data = plaintext instanceof Uint8Array ? plaintext : new Uint8Array(plaintext);
  const totalSegments = Math.max(1, Math.ceil(data.length / segmentSizeBytes));
  const chunks = [];
  const header = new Uint8Array(12);
  header.set(ENCRYPTED_MAGIC, 0);
  header[4] = 1;
  writeU32BE(header, 8, totalSegments);
  chunks.push(header);
  let totalLen = header.length;

  for (let i = 0; i < totalSegments; i++) {
    const start = i * segmentSizeBytes;
    const end = Math.min(data.length, start + segmentSizeBytes);
    const slice = data.subarray(start, end);
    const nonce = crypto.getRandomValues(new Uint8Array(12));
    const aad = utf8Encode(`SLTBACKUP:v1:${backupId}:${logicalPath}:${i}:${totalSegments}`);
    const ctBuf = await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce, additionalData: aad }, aesKey, slice);
    const ct = new Uint8Array(ctBuf);

    const segHeader = new Uint8Array(20);
    writeU32BE(segHeader, 0, i);
    segHeader.set(nonce, 4);
    writeU32BE(segHeader, 16, ct.length);
    chunks.push(segHeader, ct);
    totalLen += segHeader.length + ct.length;
  }

  const result = new Uint8Array(totalLen);
  let pos = 0;
  for (const c of chunks) {
    result.set(c, pos);
    pos += c.length;
  }
  return result;
}

/**
 * Descriptografa e autentica todos os segmentos, impedindo truncamento, reordenação e adulteração.
 */
export async function decryptSegmentedBlob(encrypted, aesKey, backupId, logicalPath) {
  const buf = encrypted instanceof Uint8Array ? encrypted : new Uint8Array(encrypted);
  if (buf.length < 12) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Arquivo cifrado truncado (cabeçalho incompleto).");
  }
  for (let i = 0; i < 4; i++) {
    if (buf[i] !== ENCRYPTED_MAGIC[i]) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Magic SLTE inválido.");
    }
  }
  if (buf[4] !== 1) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Versão de envelope cifrado não suportada: ${buf[4]}`);
  }
  const totalSegments = readU32BE(buf, 8);
  if (totalSegments < 1 || totalSegments > 1_000_000) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Contagem de segmentos inválida: ${totalSegments}`);
  }

  let offset = 12;
  const plainParts = [];
  let plainTotal = 0;

  for (let i = 0; i < totalSegments; i++) {
    if (offset + 20 > buf.length) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Segmento ${i} truncado.`);
    }
    const segIndex = readU32BE(buf, offset);
    if (segIndex !== i) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Ordem de segmento adulterada: esperado ${i}, recebido ${segIndex}.`);
    }
    const nonce = buf.subarray(offset + 4, offset + 16);
    const ctLen = readU32BE(buf, offset + 16);
    offset += 20;
    if (ctLen < 16 || offset + ctLen > buf.length) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Corpo do segmento ${i} truncado ou inválido.`);
    }
    const ct = buf.subarray(offset, offset + ctLen);
    offset += ctLen;

    const aad = utf8Encode(`SLTBACKUP:v1:${backupId}:${logicalPath}:${i}:${totalSegments}`);
    let plainBuf;
    try {
      plainBuf = await crypto.subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData: aad }, aesKey, ct);
    } catch {
      throw new BackupError(ERROR_CODES.BACKUP_WRONG_PASSWORD, "Senha incorreta ou dados corrompidos/adulterados.");
    }
    const plain = new Uint8Array(plainBuf);
    plainParts.push(plain);
    plainTotal += plain.length;
  }

  if (offset !== buf.length) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Bytes excedentes após o último segmento cifrado.");
  }

  const out = new Uint8Array(plainTotal);
  let pos = 0;
  for (const p of plainParts) {
    out.set(p, pos);
    pos += p.length;
  }
  return out;
}

/**
 * Cria um pacote `.sltbackup` v1 completo, de projeto, personalizado, configurações ou incremental.
 *
 * @param {object} params
 * @param {"full"|"project"|"custom"|"settings"|"incremental"} params.kind
 * @param {Array} [params.projects]
 * @param {Array} [params.revisions]
 * @param {Record<string, Uint8Array>} [params.objects] Mapa sha256 -> bytes brutos (estados + mídias)
 * @param {Array} [params.settings]
 * @param {Array} [params.trash]
 * @param {Array} [params.tombstones]
 * @param {Array<string>} [params.removedProjectIds]
 * @param {Array<string>} [params.removedSettingKeys]
 * @param {string|null} [params.baseBackupId]
 * @param {string|null} [params.baseManifestHash]
 * @param {string|null} [params.password]
 * @param {number} [params.pbkdf2Iterations]
 * @param {number} [params.segmentSizeBytes]
 * @param {string} [params.backupId]
 * @param {string} [params.createdAt]
 */
export async function createPortableBackup({
  kind = "full",
  projects = [],
  revisions = [],
  objects = {},
  settings = [],
  trash = [],
  tombstones = [],
  removedProjectIds = [],
  removedSettingKeys = [],
  scope = null,
  baseBackupId = null,
  baseManifestHash = null,
  password = null,
  pbkdf2Iterations = DEFAULT_PBKDF2_ITERATIONS,
  segmentSizeBytes = DEFAULT_SEGMENT_SIZE_BYTES,
  backupId = generateUuid(),
  createdAt = nowUtcRfc3339(),
}) {
  if (!["full", "project", "custom", "settings", "incremental"].includes(kind)) {
    throw new BackupError(ERROR_CODES.VALIDATION_ERROR, `Modo de backup inválido: ${kind}`);
  }
  if (kind === "incremental" && (!baseBackupId || !isValidSha256(baseManifestHash))) {
    throw new BackupError(ERROR_CODES.BACKUP_MISSING_BASE, "Backup incremental exige baseBackupId e baseManifestHash válidos.");
  }

  // Filtra configurações estritamente sincronizáveis (nunca vazar tokens, senhas ou licenças)
  const safeSettings = settings.filter((s) => isSettingSyncable(s.key));
  const encrypted = Boolean(password);

  let aesKey = null;
  let encryptionMeta = null;
  if (encrypted) {
    const salt = crypto.getRandomValues(new Uint8Array(16));
    aesKey = await deriveAesKey(password, salt, pbkdf2Iterations);
    encryptionMeta = {
      cipher: "AES-256-GCM",
      iterations: pbkdf2Iterations,
      kdf: "PBKDF2-HMAC-SHA256",
      saltBase64: bytesToBase64(salt),
      segmentSizeBytes,
    };
  }

  // Deduplica e confere hashes reais de todos os objetos incluídos
  const assetsMeta = {};
  const normalizedObjects = new Map();
  for (const [declaredHash, rawBytes] of Object.entries(objects)) {
    const bytes = rawBytes instanceof Uint8Array ? rawBytes : new Uint8Array(rawBytes);
    const actualHash = await sha256Hex(bytes);
    if (declaredHash !== actualHash) {
      throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, `Hash divergente para objeto ${declaredHash} (real: ${actualHash}).`);
    }
    normalizedObjects.set(actualHash, bytes);
    assetsMeta[actualHash] = { bytes: bytes.length, sha256: actualHash };
  }

  const manifestObj = {
    schemaVersion: BACKUP_FORMAT_VERSION,
    backupId,
    createdAt,
    kind,
    baseBackupId,
    baseManifestHash,
    projects,
    revisions,
    assets: assetsMeta,
    settings: safeSettings,
    trash,
    tombstones,
    removedProjectIds,
    removedSettingKeys,
  };

  const manifestBytes = utf8Encode(canonicalizeJson(manifestObj));
  const manifestSha256 = await sha256Hex(manifestBytes);

  const effectiveScope = scope ?? {
    includeSettings: safeSettings.length > 0 || kind === "full" || kind === "settings",
    includeTrash: trash.length > 0,
    includeVersions: revisions.length > projects.length,
    modules: [...new Set(projects.map((p) => p.moduleId))].sort(),
    projectIds: projects.map((p) => p.projectId).sort(),
  };

  const headerObj = {
    magic: BACKUP_MAGIC,
    formatVersion: BACKUP_FORMAT_VERSION,
    backupId,
    createdAt,
    kind,
    scope: effectiveScope,
    counts: {
      projects: projects.length,
      revisions: revisions.length,
      assets: normalizedObjects.size,
      settings: safeSettings.length,
      trashItems: trash.length,
    },
    hashAlgorithm: "sha256",
    compression: "store",
    encrypted,
    encryption: encryptionMeta,
    baseBackupId,
    baseManifestHash,
  };

  const headerBytes = utf8Encode(canonicalizeJson(headerObj));
  const zipFiles = {};
  const checksumEntries = [];

  const addEntry = async (path, data, level = 0) => {
    validateBackupEntryPath(path);
    zipFiles[path] = [data, { level }];
    checksumEntries.push({
      path,
      sha256: await sha256Hex(data),
      bytes: data.length,
    });
  };

  await addEntry("header.json", headerBytes, 6);

  if (encrypted) {
    const encManifest = await encryptSegmentedBlob(manifestBytes, aesKey, backupId, "manifest.json", segmentSizeBytes);
    await addEntry("manifest.json.enc", encManifest, 0);
    for (const [hash, raw] of [...normalizedObjects.entries()].sort((a, b) => a[0].localeCompare(b[0]))) {
      const encObj = await encryptSegmentedBlob(raw, aesKey, backupId, `objects/${hash}`, segmentSizeBytes);
      await addEntry(`objects/${hash}.enc`, encObj, 0);
    }
  } else {
    await addEntry("manifest.json", manifestBytes, 6);
    for (const [hash, raw] of [...normalizedObjects.entries()].sort((a, b) => a[0].localeCompare(b[0]))) {
      await addEntry(`objects/${hash}`, raw, 0);
    }
  }

  checksumEntries.sort((a, b) => a.path.localeCompare(b.path));
  const checksumCore = {
    schemaVersion: BACKUP_FORMAT_VERSION,
    backupId,
    manifestSha256,
    entries: checksumEntries,
  };

  let checksumObj = checksumCore;
  if (encrypted) {
    const nonce = crypto.getRandomValues(new Uint8Array(12));
    const aad = utf8Encode(`SLTBACKUP:v1:${backupId}:checksums.json:0:1`);
    const ct = new Uint8Array(
      await crypto.subtle.encrypt(
        { name: "AES-GCM", iv: nonce, additionalData: aad },
        aesKey,
        utf8Encode(canonicalizeJson(checksumCore)),
      ),
    );
    checksumObj = {
      ...checksumCore,
      encryptedAuth: {
        nonceBase64: bytesToBase64(nonce),
        ciphertextBase64: bytesToBase64(ct),
      },
    };
  }

  zipFiles["checksums.json"] = [utf8Encode(canonicalizeJson(checksumObj)), { level: 6 }];
  const archiveBytes = zipSync(zipFiles);
  const archiveSha256 = await sha256Hex(archiveBytes);

  return {
    bytes: archiveBytes,
    sha256: archiveSha256,
    backupId,
    manifestSha256,
    header: headerObj,
  };
}

/**
 * Inspeciona o cabeçalho central do ZIP bruto para detectar entradas duplicadas ou zip-bomb
 * antes mesmo de descomprimir os dados.
 */
function scanZipDirectoryForHostileEntries(archiveBytes, limits) {
  const bytes = archiveBytes instanceof Uint8Array ? archiveBytes : new Uint8Array(archiveBytes);
  // Localiza EOCD (End of Central Directory: 0x06054b50)
  let eocdOffset = -1;
  const minOffset = Math.max(0, bytes.length - 65557);
  for (let i = bytes.length - 22; i >= minOffset; i--) {
    if (bytes[i] === 0x50 && bytes[i + 1] === 0x4b && bytes[i + 2] === 0x05 && bytes[i + 3] === 0x06) {
      eocdOffset = i;
      break;
    }
  }
  if (eocdOffset < 0) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Arquivo ZIP inválido (EOCD ausente).");
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const entryCount = view.getUint16(eocdOffset + 10, true);
  const cdOffset = view.getUint32(eocdOffset + 16, true);
  if (entryCount > limits.maxEntries) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Número de entradas excede limite (${entryCount} > ${limits.maxEntries}).`);
  }

  const seen = new Set();
  let totalUncompressed = 0;
  let pos = cdOffset;
  for (let i = 0; i < entryCount; i++) {
    if (pos + 46 > bytes.length || view.getUint32(pos, true) !== 0x02014b50) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Diretório central ZIP corrompido.");
    }
    const method = view.getUint16(pos + 10, true);
    const compSize = view.getUint32(pos + 20, true);
    const uncompSize = view.getUint32(pos + 24, true);
    const nameLen = view.getUint16(pos + 28, true);
    const extraLen = view.getUint16(pos + 30, true);
    const commentLen = view.getUint16(pos + 32, true);
    const externalAttr = view.getUint32(pos + 38, true);

    // Bloqueia symlinks POSIX (0120000 no high 16 bits de externalAttr)
    const unixMode = (externalAttr >>> 16) & 0o170000;
    if (unixMode === 0o120000) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Symlinks são proibidos em backups .sltbackup.");
    }

    const name = utf8Decode(bytes.subarray(pos + 46, pos + 46 + nameLen));
    validateBackupEntryPath(name);
    if (seen.has(name)) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Entrada duplicada detectada no ZIP: ${name}`);
    }
    seen.add(name);

    if (method !== 0 && compSize > 0 && uncompSize / compSize > limits.maxExpansionRatio) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Taxa de expansão suspeita (possível zip-bomb) em ${name}.`);
    }
    totalUncompressed += uncompSize;
    if (totalUncompressed > limits.maxTotalUncompressedBytes) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Tamanho total descomprimido excede o limite configurado.");
    }
    pos += 46 + nameLen + extraLen + commentLen;
  }
}

/**
 * Lê e valida integralmente um arquivo `.sltbackup` / `.sltproject` sem alterar dados locais.
 * Serve tanto para "Verificar backup" quanto para staging de importação.
 */
export async function readAndVerifyPortableBackup(archiveBytes, { password = null, limits = DEFAULT_READER_LIMITS } = {}) {
  const bytes = archiveBytes instanceof Uint8Array ? archiveBytes : new Uint8Array(archiveBytes);
  scanZipDirectoryForHostileEntries(bytes, limits);

  let unzipped;
  try {
    unzipped = unzipSync(bytes);
  } catch {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Falha ao descomprimir o contêiner ZIP.");
  }

  const entries = Object.keys(unzipped);
  if (entries.length > limits.maxEntries) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Número de entradas excede limite.");
  }
  for (const name of entries) validateBackupEntryPath(name);

  if (!unzipped["header.json"] || !unzipped["checksums.json"]) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Backup incompleto: header.json ou checksums.json ausente.");
  }
  if (unzipped["header.json"].length > limits.maxHeaderBytes) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "header.json excede tamanho máximo.");
  }
  if (unzipped["checksums.json"].length > limits.maxChecksumsBytes) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "checksums.json excede tamanho máximo.");
  }

  let header;
  let checksums;
  try {
    header = JSON.parse(utf8Decode(unzipped["header.json"]));
    checksums = JSON.parse(utf8Decode(unzipped["checksums.json"]));
  } catch {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "JSON inválido em header.json ou checksums.json.");
  }

  if (header.magic !== BACKUP_MAGIC || header.formatVersion !== BACKUP_FORMAT_VERSION) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Cabeçalho ou versão de backup não suportada.");
  }
  if (checksums.backupId !== header.backupId) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "backupId divergente entre header.json e checksums.json.");
  }

  let aesKey = null;
  if (header.encrypted) {
    if (!header.encryption || header.encryption.cipher !== "AES-256-GCM" || header.encryption.kdf !== "PBKDF2-HMAC-SHA256") {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Parâmetros de criptografia não suportados.");
    }
    const salt = base64ToBytes(header.encryption.saltBase64);
    aesKey = await deriveAesKey(password, salt, header.encryption.iterations);

    // Autentica checksums.json contra adulteração
    if (!checksums.encryptedAuth) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, "Tag AEAD de checksums.json ausente em backup criptografado.");
    }
    const aad = utf8Encode(`SLTBACKUP:v1:${header.backupId}:checksums.json:0:1`);
    let authPlain;
    try {
      authPlain = new Uint8Array(
        await crypto.subtle.decrypt(
          { name: "AES-GCM", iv: base64ToBytes(checksums.encryptedAuth.nonceBase64), additionalData: aad },
          aesKey,
          base64ToBytes(checksums.encryptedAuth.ciphertextBase64),
        ),
      );
    } catch {
      throw new BackupError(ERROR_CODES.BACKUP_WRONG_PASSWORD, "Senha incorreta ou checksums.json adulterado.");
    }
    const expectedCore = canonicalizeJson({
      schemaVersion: checksums.schemaVersion,
      backupId: checksums.backupId,
      manifestSha256: checksums.manifestSha256,
      entries: checksums.entries,
    });
    if (utf8Decode(authPlain) !== expectedCore) {
      throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, "checksums.json não corresponde à tag autenticada.");
    }
  }

  // Verifica TODAS as entradas contra checksums.json (sem omitir nem sobrar entradas)
  const expectedMap = new Map(checksums.entries.map((e) => [e.path, e]));
  const dataEntries = entries.filter((e) => e !== "checksums.json");
  if (dataEntries.length !== expectedMap.size) {
    throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, "Conjunto de entradas diverge de checksums.json.");
  }
  for (const name of dataEntries) {
    const rec = expectedMap.get(name);
    if (!rec) throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, `Entrada inesperada: ${name}`);
    const content = unzipped[name];
    if (content.length !== rec.bytes || (await sha256Hex(content)) !== rec.sha256) {
      throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, `Corrupção detectada na entrada ${name}.`);
    }
  }

  // Lê e valida manifest.json
  const manifestPath = header.encrypted ? "manifest.json.enc" : "manifest.json";
  const rawManifestEntry = unzipped[manifestPath];
  if (!rawManifestEntry) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, `${manifestPath} ausente.`);
  }
  const manifestPlainBytes = header.encrypted
    ? await decryptSegmentedBlob(rawManifestEntry, aesKey, header.backupId, "manifest.json")
    : rawManifestEntry;
  if (manifestPlainBytes.length > limits.maxManifestBytes) {
    throw new BackupError(ERROR_CODES.BACKUP_INVALID, "manifest.json excede tamanho máximo.");
  }
  const actualManifestHash = await sha256Hex(manifestPlainBytes);
  if (actualManifestHash !== checksums.manifestSha256) {
    throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, "Hash do manifesto não confere.");
  }
  const manifest = JSON.parse(utf8Decode(manifestPlainBytes));

  // Lê e valida todos os objetos de mídia/estado
  const objects = {};
  for (const [hash, meta] of Object.entries(manifest.assets ?? {})) {
    const objPath = header.encrypted ? `objects/${hash}.enc` : `objects/${hash}`;
    const rawObj = unzipped[objPath];
    if (!rawObj) {
      throw new BackupError(ERROR_CODES.BLOB_MISSING, `Objeto ausente no backup: ${hash}`);
    }
    const plainObj = header.encrypted
      ? await decryptSegmentedBlob(rawObj, aesKey, header.backupId, `objects/${hash}`)
      : rawObj;
    if (plainObj.length !== meta.bytes || (await sha256Hex(plainObj)) !== hash) {
      throw new BackupError(ERROR_CODES.INTEGRITY_MISMATCH, `Hash SHA-256 inválido para objeto ${hash}.`);
    }
    objects[hash] = plainObj;
  }

  return {
    valid: true,
    header,
    manifest,
    manifestSha256: actualManifestHash,
    objects,
    report: {
      backupId: header.backupId,
      kind: header.kind,
      createdAt: header.createdAt,
      encrypted: header.encrypted,
      projectsCount: manifest.projects.length,
      revisionsCount: manifest.revisions.length,
      assetsCount: Object.keys(objects).length,
      settingsCount: manifest.settings.length,
      trashCount: manifest.trash.length,
      modules: header.scope.modules,
      baseBackupId: header.baseBackupId,
      baseManifestHash: header.baseManifestHash,
    },
  };
}

/**
 * Materializa uma cadeia de backups [base, inc1, inc2, ...] em um snapshot completo verificado.
 * Recusa cadeia quebrada, base ausente, ciclo ou hash divergente.
 */
export async function materializeIncrementalChain(verifiedBackups) {
  if (!Array.isArray(verifiedBackups) || verifiedBackups.length === 0) {
    throw new BackupError(ERROR_CODES.BACKUP_MISSING_BASE, "Cadeia de backup vazia.");
  }
  const base = verifiedBackups[0];
  if (base.header.kind === "incremental") {
    throw new BackupError(ERROR_CODES.BACKUP_MISSING_BASE, "O primeiro arquivo da cadeia deve ser um backup completo/base, não incremental.");
  }

  const seenIds = new Set([base.header.backupId]);
  const projectsMap = new Map(base.manifest.projects.map((p) => [p.projectId, p]));
  const revisionsMap = new Map(base.manifest.revisions.map((r) => [r.revisionId, r]));
  const settingsMap = new Map(base.manifest.settings.map((s) => [`${s.scope}:${s.key}`, s]));
  const trashMap = new Map(base.manifest.trash.map((t) => [t.projectId, t]));
  const tombstonesMap = new Map(base.manifest.tombstones.map((t) => [t.entityId, t]));
  const objects = { ...base.objects };

  let prevId = base.header.backupId;
  let prevManifestHash = base.manifestSha256;

  for (let i = 1; i < verifiedBackups.length; i++) {
    const step = verifiedBackups[i];
    if (seenIds.has(step.header.backupId)) {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Ciclo ou backup duplicado detectado na cadeia: ${step.header.backupId}`);
    }
    if (step.header.kind !== "incremental") {
      throw new BackupError(ERROR_CODES.BACKUP_INVALID, `Passo ${i} da cadeia não é incremental.`);
    }
    if (step.header.baseBackupId !== prevId || step.header.baseManifestHash !== prevManifestHash) {
      throw new BackupError(
        ERROR_CODES.BACKUP_MISSING_BASE,
        `Cadeia incremental quebrada no passo ${i}: esperava base ${prevId} (${prevManifestHash}), recebeu ${step.header.baseBackupId} (${step.header.baseManifestHash}).`,
      );
    }
    seenIds.add(step.header.backupId);

    for (const removedId of step.manifest.removedProjectIds ?? []) {
      projectsMap.delete(removedId);
    }
    for (const removedKey of step.manifest.removedSettingKeys ?? []) {
      settingsMap.delete(removedKey);
    }
    for (const p of step.manifest.projects ?? []) projectsMap.set(p.projectId, p);
    for (const r of step.manifest.revisions ?? []) revisionsMap.set(r.revisionId, r);
    for (const s of step.manifest.settings ?? []) settingsMap.set(`${s.scope}:${s.key}`, s);
    for (const t of step.manifest.trash ?? []) trashMap.set(t.projectId, t);
    for (const tb of step.manifest.tombstones ?? []) tombstonesMap.set(tb.entityId, tb);
    Object.assign(objects, step.objects);

    prevId = step.header.backupId;
    prevManifestHash = step.manifestSha256;
  }

  // Confere que todas as revisões ativas têm seus objetos presentes após materialização
  for (const rev of revisionsMap.values()) {
    if (rev.stateObject?.sha256 && !objects[rev.stateObject.sha256]) {
      throw new BackupError(ERROR_CODES.BLOB_MISSING, `Objeto de estado ausente após materialização: ${rev.stateObject.sha256}`);
    }
    for (const asset of rev.assets ?? []) {
      if (asset.required && !objects[asset.sha256]) {
        throw new BackupError(ERROR_CODES.BLOB_MISSING, `Asset obrigatório ausente após materialização: ${asset.sha256}`);
      }
    }
  }

  return {
    projects: [...projectsMap.values()],
    revisions: [...revisionsMap.values()],
    settings: [...settingsMap.values()],
    trash: [...trashMap.values()],
    tombstones: [...tombstonesMap.values()],
    objects,
    chainLength: verifiedBackups.length,
    headBackupId: prevId,
  };
}
