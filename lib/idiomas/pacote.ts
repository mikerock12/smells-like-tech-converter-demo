import indice from "@/packages/converter-core/idiomas/indice.json";

export type Idioma = { id: string; nome: string; rtl: boolean; bytes?: number; sha256?: string };
export type Mensagens = Record<string, string>;
export const IDIOMAS: readonly Idioma[] = indice.idiomas;
export const IDIOMA_BASE = indice.base;
const pasta = `/idiomas/v${indice.versao}`;
const cacheId = `converter-idiomas-v${indice.versao}`;

export function texto(mensagens: Mensagens, original: string, partes: readonly (string | number)[] = []) {
  const chave = original.trim().replace(/\s+/gu, " ");
  const frase = Object.hasOwn(mensagens, chave) ? original.replace(original.trim(), () => mensagens[chave]) : original;
  return partes.length ? frase.replace(/\{(\d+)\}/g, (referencia, i: string) => partes[Number(i)]?.toString() ?? referencia) : frase;
}

export async function validarPacote(idioma: Idioma, bytes: ArrayBuffer): Promise<Mensagens> {
  if (bytes.byteLength !== idioma.bytes || !idioma.sha256) throw new Error("Pacote de idioma incompatível.");
  const sha = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  if (Array.from(sha, (v) => v.toString(16).padStart(2, "0")).join("") !== idioma.sha256) throw new Error("Pacote de idioma inválido.");
  const dados = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
  if (dados.versao !== indice.versao || dados.idioma !== idioma.id || !dados.mensagens || Array.isArray(dados.mensagens)) {
    throw new Error("Pacote de idioma incompatível.");
  }
  // Os cinco idiomas somam mais de 2 MB: só baixa quem escolhe um deles, nunca quem fica em português.
  const { default: revisados } = await import("@/packages/converter-core/idiomas/player.json");
  const adicionais = (revisados as Record<string, Mensagens>)[idioma.id];
  // Os textos do app são revisados depois do pacote distribuído, então valem sobre ele.
  return { ...dados.mensagens, ...adicionais } as Mensagens;
}

export async function obterPacote(idioma: Idioma, sinal: AbortSignal) {
  const url = `${pasta}/${idioma.id}.json`;
  const cache = await globalThis.caches?.open(cacheId).catch(() => undefined);
  const salvo = await cache?.match(url);
  if (salvo) {
    try { return await validarPacote(idioma, await salvo.arrayBuffer()); }
    catch { await cache?.delete(url); }
  }
  const resposta = await fetch(url, { signal: sinal });
  if (!resposta.ok) throw new Error("Não foi possível baixar o idioma.");
  const bytes = await resposta.arrayBuffer();
  const mensagens = await validarPacote(idioma, bytes);
  await cache?.put(url, new Response(bytes, { headers: { "Content-Type": "application/json" } })).catch(() => undefined);
  return mensagens;
}

export async function apagarPacote(id: string) {
  if (id === IDIOMA_BASE || !IDIOMAS.some((idioma) => idioma.id === id)) return;
  const cache = await globalThis.caches?.open(cacheId);
  await cache?.delete(`${pasta}/${id}.json`);
}
