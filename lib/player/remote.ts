import { MAX_REMOTE_BYTES } from "./native.ts";

export const REMOTE_TIMEOUT_MS = 20_000;
export const MAX_REMOTE_REDIRECTS = 5;

export type RemotePolicy = {
  url: string;
  max_bytes: number;
  timeout_seconds: number;
  max_redirects: number;
  cookies: false;
  automatic: false;
};

function ipv4(host: string): number[] | undefined {
  const parts = host.split(".");
  if (parts.length !== 4 || parts.some((part) => !/^(0|[1-9]\d{0,2})$/.test(part) || Number(part) > 255)) return;
  return parts.map(Number);
}

function ipv6(host: string): number[] | undefined {
  if (!host.includes(":")) return;
  const [left, right, ...extra] = host.split("::");
  if (extra.length || (right !== undefined && host.split("::").length !== 2)) return;
  const parse = (part: string) => part ? part.split(":") : [];
  const a = parse(left), b = parse(right ?? "");
  if (a.length + b.length > 8) return;
  const groups = [...a, ...Array(8 - a.length - b.length).fill("0"), ...b];
  const values: number[] = [];
  for (const group of groups) {
    if (/^[0-9a-f]{1,4}$/i.test(group)) values.push(parseInt(group, 16));
    else if (group === groups.at(-1)) {
      const mapped = ipv4(group);
      if (!mapped) return;
      values.push((mapped[0] << 8) | mapped[1], (mapped[2] << 8) | mapped[3]);
    } else return;
  }
  return values.length === 8 ? values : undefined;
}

export function publicIp(host: string): boolean {
  const ip = host.replace(/^\[|\]$/g, "");
  const v4 = ipv4(ip);
  if (v4) {
    const [a, b, c] = v4;
    return !(a === 0 || a === 10 || a === 127 || a >= 224 || (a === 100 && b >= 64 && b <= 127) ||
      (a === 169 && b === 254) || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) ||
      (a === 192 && b === 0 && (c === 0 || c === 2)) || (a === 198 && (b === 18 || b === 19)) ||
      (a === 198 && b === 51 && c === 100) || (a === 203 && b === 0 && c === 113));
  }
  const v6 = ipv6(ip);
  if (!v6) return false;
  const unspecified = v6.every((part) => part === 0);
  const loopback = v6.slice(0, 7).every((part) => part === 0) && v6[7] === 1;
  const mapped = v6.slice(0, 5).every((part) => part === 0) && v6[5] === 0xffff;
  return !(unspecified || loopback || (v6[0] & 0xfe00) === 0xfc00 || (v6[0] & 0xffc0) === 0xfe80 ||
    (v6[0] & 0xff00) === 0xff00 || (mapped && !publicIp(`${v6[6] >> 8}.${v6[6] & 255}.${v6[7] >> 8}.${v6[7] & 255}`)));
}

function validDomain(host: string): boolean {
  const normalized = host.replace(/\.$/, "").toLowerCase();
  if (["localhost", "metadata.google.internal"].includes(normalized) || /\.(localhost|local|internal)$/.test(normalized)) return false;
  return normalized.length <= 253 && normalized.split(".").every((part) => /^(?!-)[a-z0-9-]{1,63}(?<!-)$/.test(part));
}

export function validateRemoteUrl(input: string): RemotePolicy {
  if (!input || input.length > 2048 || [...input].some((character) => character.charCodeAt(0) <= 0x20 || character.charCodeAt(0) === 0x7f)) throw new Error("InvalidMedia");
  let url: URL;
  try { url = new URL(input); } catch { throw new Error("InvalidMedia"); }
  if (url.protocol !== "http:" && url.protocol !== "https:") throw new Error("PermissionDenied");
  if (url.username || url.password) throw new Error("PermissionDenied");
  const host = url.hostname.replace(/^\[|\]$/g, "");
  if (host.includes(":")) { if (!publicIp(host)) throw new Error("PermissionDenied"); }
  else if (ipv4(host)) { if (!publicIp(host)) throw new Error("PermissionDenied"); }
  else if (!validDomain(host)) throw new Error("PermissionDenied");
  if (url.port && (Number(url.port) < 1 || Number(url.port) > 65535)) throw new Error("InvalidMedia");
  return { url: input, max_bytes: MAX_REMOTE_BYTES, timeout_seconds: 20, max_redirects: MAX_REMOTE_REDIRECTS, cookies: false, automatic: false };
}

export type RemoteFetch = (url: string, init: RequestInit) => Promise<Response>;
export type ResolvePublicHost = (hostname: string) => Promise<string[]>;

/** Fetch somente após validar cada destino e cada resposta DNS. O navegador usa a ponte para domínios. */
export async function fetchRemoteFile(input: string, options: {
  fetcher?: RemoteFetch;
  resolve?: ResolvePublicHost;
  signal?: AbortSignal;
  nowName?: string;
} = {}): Promise<File> {
  const fetcher = options.fetcher ?? fetch;
  let policy = validateRemoteUrl(input);
  for (let redirect = 0; redirect <= MAX_REMOTE_REDIRECTS; redirect++) {
    const url = new URL(policy.url);
    const host = url.hostname.replace(/^\[|\]$/g, "");
    if (!host.includes(":") && !ipv4(host)) {
      if (!options.resolve) throw new Error("CapabilityUnavailable: domínios remotos exigem a ponte segura para validar o DNS");
      const addresses = await options.resolve(host);
      if (!addresses.length || addresses.some((address) => !publicIp(address))) throw new Error("PermissionDenied: DNS privado");
    }
    const timeout = AbortSignal.timeout(REMOTE_TIMEOUT_MS);
    const signal = options.signal ? AbortSignal.any([options.signal, timeout]) : timeout;
    const response = await fetcher(url.href, { redirect: "manual", credentials: "omit", cache: "no-store", referrerPolicy: "no-referrer", signal });
    if (response.status === 0 && response.type === "opaqueredirect") {
      throw new Error("CapabilityUnavailable: redirects entre origens exigem a ponte segura");
    }
    if ([301, 302, 303, 307, 308].includes(response.status)) {
      if (redirect === MAX_REMOTE_REDIRECTS) throw new Error("ResourceLimit: redirecionamentos demais");
      const location = response.headers.get("location");
      if (!location) throw new Error("NetworkFailure: redirecionamento sem destino");
      policy = validateRemoteUrl(new URL(location, url).href);
      continue;
    }
    if (!response.ok) throw new Error(`NetworkFailure: HTTP ${response.status}`);
    const declared = Number(response.headers.get("content-length") ?? 0);
    if (declared > MAX_REMOTE_BYTES) throw new Error("ResourceLimit: arquivo remoto acima de 64 MiB");
    const reader = response.body?.getReader();
    if (!reader) throw new Error("NetworkFailure: resposta sem conteúdo");
    const chunks: Uint8Array[] = [];
    let size = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > MAX_REMOTE_BYTES) { await reader.cancel(); throw new Error("ResourceLimit: arquivo remoto acima de 64 MiB"); }
      chunks.push(value);
    }
    const type = response.headers.get("content-type")?.split(";")[0] || "application/octet-stream";
    const rawName = decodeURIComponent(url.pathname.split("/").at(-1) || "remoto");
    const safeName = [...rawName].map((character) => /[\\/]/.test(character) || character.charCodeAt(0) < 32 ? "_" : character).join("").slice(-160);
    return new File(chunks as BlobPart[], options.nowName ?? safeName, { type });
  }
  throw new Error("NetworkFailure");
}
