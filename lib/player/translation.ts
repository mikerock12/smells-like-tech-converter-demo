/**
 * Tradução local de legendas para português (P08.5) com os modelos OPUS-MT. Os modelos são
 * baixados uma vez do serviço de modelos, conferidos pelo SHA-256 e guardados no OPFS; a tradução
 * roda num worker com o ONNX Runtime e o núcleo Rust (`slt_player_text.wasm`), que divide e
 * remonta as falas igual ao Windows e ao Android. O texto das legendas não sai do aparelho e os
 * tempos não mudam. Sem inglês na origem, o texto passa pelo inglês (pivô), e o rótulo avisa.
 */
import catalogo from "../../packages/converter-core/player-traducao/modelos.json" with { type: "json" };
import type { Cue } from "./subtitles";

export type TranslationModel = keyof typeof catalogo.modelos;
export type TranslationSource = "en" | "other";
export const TRANSLATION_CATALOG = catalogo;
type ModelFile = { nome: string; bytes: number; sha256: string };

/** Modelos usados para traduzir a partir do idioma escolhido, na ordem. */
export const translationSteps = (source: TranslationSource): TranslationModel[] => source === "en" ? ["en-pt"] : ["mul-en", "en-pt"];
const files = (model: TranslationModel): ModelFile[] => Object.values(catalogo.modelos[model].arquivos);
export const translationBytes = (source: TranslationSource) => translationSteps(source).flatMap(files).reduce((total, file) => total + file.bytes, 0);

async function folder() {
  return (await navigator.storage.getDirectory()).getDirectoryHandle("modelos", { create: true });
}

const hex = (buffer: ArrayBuffer) => [...new Uint8Array(buffer)].map((byte) => byte.toString(16).padStart(2, "0")).join("");

/** Se os arquivos do modelo estão no aparelho com o tamanho certo (o SHA-256 é conferido ao baixar). */
export async function translationInstalled(model: TranslationModel): Promise<boolean> {
  try {
    const directory = await folder();
    for (const file of files(model)) if ((await (await directory.getFileHandle(file.nome)).getFile()).size !== file.bytes) return false;
    return true;
  } catch {
    return false;
  }
}

/** Baixa o que faltar dos modelos da origem escolhida, conferindo tamanho e SHA-256 antes de guardar. */
export async function downloadTranslation(source: TranslationSource, progress: (fraction: number) => void, signal?: AbortSignal) {
  const wanted = translationSteps(source).flatMap(files);
  const total = wanted.reduce((sum, file) => sum + file.bytes, 0);
  const directory = await folder();
  let done = 0;
  for (const file of wanted) {
    const existing = await directory.getFileHandle(file.nome).then((handle) => handle.getFile()).catch(() => null);
    if (existing?.size === file.bytes) { done += file.bytes; progress(done / total); continue; }
    const response = await fetch(new URL(catalogo.endereco + file.nome).pathname, { signal });
    if (!response.ok || !response.body) throw new Error("Não foi possível baixar o tradutor. Confira a conexão e tente de novo.");
    const bytes = new Uint8Array(file.bytes);
    const reader = response.body.getReader();
    let received = 0;
    for (;;) {
      const { done: finished, value } = await reader.read();
      if (finished) break;
      if (received + value.length > file.bytes) { await reader.cancel(); throw new Error("O tradutor baixado é maior que o esperado."); }
      bytes.set(value, received);
      received += value.length;
      progress((done + received) / total);
    }
    if (received !== file.bytes || hex(await crypto.subtle.digest("SHA-256", bytes)) !== file.sha256) throw new Error("O tradutor baixado não confere e foi descartado.");
    signal?.throwIfAborted();
    const stream = await (await directory.getFileHandle(file.nome, { create: true })).createWritable();
    try { await stream.write(bytes); await stream.close(); } catch (error) { await stream.abort().catch(() => undefined); throw error; }
    done += file.bytes;
  }
  progress(1);
}

/** Apaga os modelos de tradução do aparelho. */
export async function removeTranslation() {
  const directory = await folder();
  for (const model of Object.keys(catalogo.modelos) as TranslationModel[]) {
    for (const file of files(model)) await directory.removeEntry(file.nome).catch(() => undefined);
  }
}

export type TranslationProgress = { done: number; total: number; step: number; steps: number };
type WorkerReply = { progress?: TranslationProgress; texts?: string[]; error?: string };

/**
 * Traduz o texto das falas para português e devolve novas falas com os mesmos tempos.
 * Cancelar encerra o worker na hora.
 */
export function translateCues(cues: readonly Cue[], source: TranslationSource, progress: (value: TranslationProgress) => void, signal?: AbortSignal): Promise<Cue[]> {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL("../../workers/player-translation.ts", import.meta.url), { type: "module" });
    const stop = () => { worker.terminate(); reject(new DOMException("Tradução cancelada.", "AbortError")); };
    if (signal?.aborted) return stop();
    signal?.addEventListener("abort", stop, { once: true });
    worker.onmessage = ({ data }: MessageEvent<WorkerReply>) => {
      if (data.progress) return progress(data.progress);
      signal?.removeEventListener("abort", stop);
      worker.terminate();
      if (data.texts && data.texts.length === cues.length) resolve(cues.map((cue, index) => ({ ...cue, text: data.texts![index] })));
      else reject(new Error(data.error ?? "Não foi possível traduzir a legenda."));
    };
    worker.onerror = () => { signal?.removeEventListener("abort", stop); worker.terminate(); reject(new Error("Não foi possível traduzir a legenda.")); };
    worker.postMessage({ texts: cues.map((cue) => cue.text), steps: translationSteps(source) });
  });
}

// ------------------------------------------------------------------ formato do núcleo

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true });

/** `[u32 n]` e `n × ([u32 bytes][UTF-8])`, com o texto já em NFKC, como o núcleo espera. */
export function packTexts(texts: readonly string[]) {
  const encoded = texts.map((text) => encoder.encode(text.normalize("NFKC")));
  const out = new Uint8Array(4 + encoded.reduce((total, bytes) => total + 4 + bytes.length, 0));
  const view = new DataView(out.buffer);
  view.setUint32(0, encoded.length, true);
  let at = 4;
  for (const bytes of encoded) { view.setUint32(at, bytes.length, true); out.set(bytes, at + 4); at += 4 + bytes.length; }
  return out;
}

/** Resposta de `OP_MT_ENCODE`: os ids de cada frase (lista vazia para frase mantida como está). */
export function unpackSentences(out: Uint8Array): Int32Array[] | null {
  if (out[0] !== 0) return null;
  const view = new DataView(out.buffer, out.byteOffset, out.byteLength);
  const count = view.getUint32(1, true);
  const sentences: Int32Array[] = [];
  let at = 5;
  for (let i = 0; i < count; i++) {
    const length = view.getUint32(at, true);
    sentences.push(new Int32Array(Array.from({ length }, (_, index) => view.getUint32(at + 4 + index * 4, true))));
    at += 4 + length * 4;
  }
  return sentences;
}

/** Argumento de `OP_MT_DECODE`: as falas de origem seguidas dos ids gerados para cada frase. */
export function packGenerated(texts: Uint8Array, generated: readonly number[][]) {
  const size = generated.reduce((total, ids) => total + 4 + ids.length * 4, 4);
  const out = new Uint8Array(texts.length + size);
  out.set(texts);
  const view = new DataView(out.buffer);
  let at = texts.length;
  view.setUint32(at, generated.length, true);
  at += 4;
  for (const ids of generated) {
    view.setUint32(at, ids.length, true);
    ids.forEach((id, index) => view.setUint32(at + 4 + index * 4, id, true));
    at += 4 + ids.length * 4;
  }
  return out;
}

/** Resposta de `OP_MT_DECODE`: as falas traduzidas na ordem original. */
export function unpackTexts(out: Uint8Array): string[] | null {
  if (out[0] !== 0) return null;
  const view = new DataView(out.buffer, out.byteOffset, out.byteLength);
  const count = view.getUint32(1, true);
  const texts: string[] = [];
  let at = 5;
  for (let i = 0; i < count; i++) {
    const length = view.getUint32(at, true);
    texts.push(decoder.decode(out.subarray(at + 4, at + 4 + length)));
    at += 4 + length;
  }
  return texts;
}

/** Busca gulosa: o maior logit a cada passo, sem o token de preenchimento, até o fim da frase. */
export function greedyLimit(inputLength: number) {
  return Math.min(256, inputLength * 3 + 10);
}

export function pickToken(logits: Float32Array, padding: number) {
  let best = -1;
  let score = -Infinity;
  for (let index = 0; index < logits.length; index++) {
    if (index !== padding && logits[index] > score) { score = logits[index]; best = index; }
  }
  return best;
}
