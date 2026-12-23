import { asrFingerprint } from "./asr-cache.ts";
import type { Cue, SubtitleTiming } from "./subtitles.ts";

/**
 * Legendas que a pessoa salvou para um vídeo: as duas trilhas, com as falas editadas e o ajuste de
 * sincronia. O arquivo é achado pela impressão digital, então a legenda volta mesmo se o vídeo mudar
 * de pasta ou de nome. Mesmo formato nos três apps (`fixtures/player/legenda-salva/exemplo.json`).
 * Diferente do cache da transcrição, nada aqui é apagado sozinho.
 */
export interface SavedTrack { name: string; cues: Cue[]; timing: SubtitleTiming; translated: boolean }
export type SavedTracks = [SavedTrack | null, SavedTrack | null];

const FORMAT = "slt.player-legendas.v1";
const MAX_CUES = 12_000;
const DB = "slt-player-legendas-salvas";
const STORE = "legendas";

export const savedKey = (file: Blob) => asrFingerprint(file, "legenda-salva", "v1");

export function writeSaved(tracks: readonly (SavedTrack | null)[]): string {
  const trilhas = tracks.flatMap((track, trilha) => track?.cues.length ? [{
    trilha, nome: track.name, atrasoUs: track.timing.offsetUs, escala: track.timing.scale, traduzida: track.translated,
    falas: track.cues.map(({ start, end, text }) => ({ inicio: start, fim: end, texto: text })),
  }] : []);
  if (!trilhas.length) throw new Error("Abra ou gere uma legenda antes de salvar.");
  return JSON.stringify({ formato: FORMAT, trilhas });
}

/** Um registro estragado ou de outra versão devolve erro e nada é aberto. */
export function readSaved(text: string): SavedTracks {
  const json = JSON.parse(text);
  if (json?.formato !== FORMAT || !Array.isArray(json.trilhas)) throw new Error("Legenda salva em formato desconhecido.");
  const result: SavedTracks = [null, null];
  for (const { trilha, nome, atrasoUs, escala, traduzida, falas } of json.trilhas) {
    const cues: Cue[] = Array.isArray(falas) ? falas.map(({ inicio, fim, texto }) => ({ start: inicio, end: fim, text: texto })) : [];
    const valid = cues.length > 0 && cues.length <= MAX_CUES && (trilha === 0 || trilha === 1) && typeof nome === "string"
      && Number.isSafeInteger(atrasoUs) && Number.isFinite(escala) && escala > 0
      && cues.every(({ start, end, text }) => Number.isSafeInteger(start) && Number.isSafeInteger(end) && start >= 0 && end > start && typeof text === "string");
    if (!valid) throw new Error("Legenda salva em formato desconhecido.");
    result[trilha as 0 | 1] = { name: nome, cues, timing: { offsetUs: atrasoUs, scale: escala }, translated: traduzida === true };
  }
  return result;
}

async function store<T>(mode: IDBTransactionMode, action: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open(DB, 1);
    request.onupgradeneeded = () => request.result.createObjectStore(STORE);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  try {
    return await new Promise<T>((resolve, reject) => {
      const transaction = db.transaction(STORE, mode);
      const request = action(transaction.objectStore(STORE));
      transaction.oncomplete = () => resolve(request.result);
      transaction.onerror = transaction.onabort = () => reject(transaction.error);
    });
  } finally { db.close(); }
}

export async function findSaved(file: Blob): Promise<SavedTracks | null> {
  const key = await savedKey(file);
  const text = await store("readonly", (s) => s.get(key) as IDBRequest<string | undefined>);
  return text ? readSaved(text) : null;
}

export async function saveSubtitles(file: Blob, tracks: readonly (SavedTrack | null)[]) {
  const text = writeSaved(tracks);
  const key = await savedKey(file);
  await store("readwrite", (s) => s.put(text, key));
}

export async function forgetSubtitles(file: Blob) {
  const key = await savedKey(file);
  await store("readwrite", (s) => s.delete(key));
}
