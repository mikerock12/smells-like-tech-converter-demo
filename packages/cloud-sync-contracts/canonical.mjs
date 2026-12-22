/**
 * Canonicalização JSON (RFC 8785 / JCS), hashing SHA-256 e relógio lógico híbrido (HLC)
 * para o SLT Cloud Sync. Zero dependências externas; funciona em Node 22+, Browser e Workers.
 */

const HEX = "0123456789abcdef";

/**
 * Serializa um valor JSON de acordo com RFC 8785 (JSON Canonicalization Scheme).
 * Rejeita NaN, Infinity e undefined fora de propriedades de objeto.
 */
export function canonicalizeJson(value) {
  if (value === null) return "null";
  const type = typeof value;
  if (type === "boolean") return value ? "true" : "false";
  if (type === "number") {
    if (!Number.isFinite(value)) {
      throw new TypeError(`Número não finito não permitido em JSON canônico: ${value}`);
    }
    return Object.is(value, -0) ? "0" : JSON.stringify(value);
  }
  if (type === "string") return JSON.stringify(value);
  if (Array.isArray(value)) {
    const items = new Array(value.length);
    for (let i = 0; i < value.length; i++) {
      const item = value[i];
      items[i] = item === undefined ? "null" : canonicalizeJson(item);
    }
    return `[${items.join(",")}]`;
  }
  if (type === "object") {
    const keys = Object.keys(value)
      .filter((k) => value[k] !== undefined)
      .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    const parts = [];
    for (const key of keys) {
      parts.push(`${JSON.stringify(key)}:${canonicalizeJson(value[key])}`);
    }
    return `{${parts.join(",")}}`;
  }
  throw new TypeError(`Tipo não suportado em JSON canônico: ${type}`);
}

export function utf8Encode(str) {
  return new TextEncoder().encode(str);
}

export function utf8Decode(bytes) {
  return new TextDecoder("utf-8", { fatal: true }).decode(bytes);
}

export function bytesToHex(bytes) {
  const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let out = "";
  for (let i = 0; i < arr.length; i++) {
    const b = arr[i];
    out += HEX[b >> 4] + HEX[b & 0x0f];
  }
  return out;
}

export function hexToBytes(hex) {
  if (typeof hex !== "string" || hex.length % 2 !== 0 || !/^[0-9a-fA-F]*$/.test(hex)) {
    throw new TypeError("Hexadecimal inválido.");
  }
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

export function bytesToBase64(bytes) {
  const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  if (typeof Buffer !== "undefined") {
    return Buffer.from(arr.buffer, arr.byteOffset, arr.byteLength).toString("base64");
  }
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < arr.length; i += chunk) {
    binary += String.fromCharCode(...arr.subarray(i, i + chunk));
  }
  return btoa(binary);
}

export function base64ToBytes(b64) {
  if (typeof Buffer !== "undefined") {
    return new Uint8Array(Buffer.from(b64, "base64"));
  }
  const binary = atob(b64);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}

export function bytesToBase64Url(bytes) {
  return bytesToBase64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function base64UrlToBytes(b64url) {
  const pad = b64url.length % 4 === 0 ? "" : "=".repeat(4 - (b64url.length % 4));
  return base64ToBytes(b64url.replace(/-/g, "+").replace(/_/g, "/") + pad);
}

/**
 * Calcula SHA-256 hexadecimal minúsculo sobre Uint8Array ou string UTF-8 usando WebCrypto.
 */
export async function sha256Hex(input) {
  const data = typeof input === "string" ? utf8Encode(input) : (input instanceof Uint8Array ? input : new Uint8Array(input));
  const digest = await crypto.subtle.digest("SHA-256", data);
  return bytesToHex(new Uint8Array(digest));
}

/**
 * Calcula SHA-256 hexadecimal minúsculo do JSON canônico (RFC 8785) de um objeto.
 */
export async function sha256CanonicalJson(value) {
  return sha256Hex(canonicalizeJson(value));
}

export function generateUuid() {
  return crypto.randomUUID();
}

export function isValidUuid(value) {
  return typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-7][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

export function isValidSha256(value) {
  return typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
}

export function isValidRfc3339Utc(value) {
  if (typeof value !== "string") return false;
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value)) return false;
  return !Number.isNaN(Date.parse(value));
}

export function nowUtcRfc3339(nowMs = Date.now()) {
  return new Date(nowMs).toISOString();
}

/**
 * Relógio lógico híbrido (HLC) determinístico para merge de configurações e campos independentes.
 * Formato: { wallMs: number, counter: number, deviceId: string }
 */
export function createHlc(wallMs, counter, deviceId) {
  return {
    wallMs: Math.max(0, Math.trunc(wallMs)),
    counter: Math.max(0, Math.trunc(counter)),
    deviceId: String(deviceId),
  };
}

export function compareHlc(a, b) {
  if (a.wallMs !== b.wallMs) return a.wallMs < b.wallMs ? -1 : 1;
  if (a.counter !== b.counter) return a.counter < b.counter ? -1 : 1;
  if (a.deviceId !== b.deviceId) return a.deviceId < b.deviceId ? -1 : 1;
  return 0;
}

export function tickHlc(localHlc, nowMs, deviceId) {
  const prevMs = localHlc ? localHlc.wallMs : 0;
  const prevCounter = localHlc ? localHlc.counter : 0;
  if (nowMs > prevMs) {
    return createHlc(nowMs, 0, deviceId);
  }
  return createHlc(prevMs, prevCounter + 1, deviceId);
}

export function mergeHlc(localHlc, remoteHlc, nowMs, deviceId) {
  const lMs = localHlc ? localHlc.wallMs : 0;
  const rMs = remoteHlc ? remoteHlc.wallMs : 0;
  const maxMs = Math.max(nowMs, lMs, rMs);
  let counter = 0;
  if (maxMs === lMs && maxMs === rMs) {
    counter = Math.max(localHlc.counter, remoteHlc.counter) + 1;
  } else if (maxMs === lMs) {
    counter = localHlc.counter + 1;
  } else if (maxMs === rMs) {
    counter = remoteHlc.counter + 1;
  }
  return createHlc(maxMs, counter, deviceId);
}
