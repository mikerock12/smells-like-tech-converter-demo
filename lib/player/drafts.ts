/**
 * Rascunhos de recuperação do editor de texto do Player. Ficam só neste
 * navegador (IndexedDB) e nunca substituem o arquivo de origem: o usuário
 * escolhe restaurar o rascunho no editor e então salva uma cópia.
 */
export type TextDraft = { key: string; name: string; text: string; savedAt: number };

export interface DraftStore {
  get(key: string): Promise<TextDraft | undefined>;
  put(draft: TextDraft): Promise<void>;
  delete(key: string): Promise<void>;
  list(): Promise<TextDraft[]>;
}

export const DRAFT_LIMIT = 20;
export const DRAFT_MAX_AGE = 30 * 24 * 60 * 60 * 1000;

/** Identifica o arquivo pela combinação nome, tamanho, data e codificação escolhida. */
export async function draftKey(file: { name: string; size: number; lastModified: number }, encoding = 0) {
  const data = new TextEncoder().encode(JSON.stringify([file.name, file.size, file.lastModified, encoding]));
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", data));
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** Guarda o rascunho e descarta os mais antigos além do limite e os vencidos. */
export async function keepDraft(store: DraftStore, draft: TextDraft, now = Date.now()) {
  await store.put(draft);
  const drafts = (await store.list()).sort((a, b) => b.savedAt - a.savedAt);
  await Promise.all(drafts
    .filter((item, index) => item.key !== draft.key && (index >= DRAFT_LIMIT || now - item.savedAt > DRAFT_MAX_AGE))
    .map((item) => store.delete(item.key)));
}

/** Devolve o rascunho só quando ele difere do texto aberto e ainda está no prazo. */
export async function recoverDraft(store: DraftStore, key: string, opened: string, now = Date.now()) {
  const draft = await store.get(key);
  if (!draft) return undefined;
  if (draft.text === opened || now - draft.savedAt > DRAFT_MAX_AGE) { await store.delete(key); return undefined; }
  return draft;
}

function request<T>(value: IDBRequest<T>) {
  return new Promise<T>((resolve, reject) => {
    value.onsuccess = () => resolve(value.result);
    value.onerror = () => reject(value.error ?? new Error("IndexedDB"));
  });
}

let database: Promise<IDBDatabase> | undefined;

function open() {
  database ??= new Promise<IDBDatabase>((resolve, reject) => {
    const opening = indexedDB.open("slt-player-drafts", 1);
    opening.onupgradeneeded = () => { opening.result.createObjectStore("drafts", { keyPath: "key" }); };
    opening.onsuccess = () => resolve(opening.result);
    opening.onerror = () => { database = undefined; reject(opening.error ?? new Error("IndexedDB")); };
  });
  return database;
}

async function drafts(mode: IDBTransactionMode) {
  return (await open()).transaction("drafts", mode).objectStore("drafts");
}

export const browserDrafts: DraftStore = {
  async get(key) { return await request((await drafts("readonly")).get(key)) as TextDraft | undefined; },
  async put(draft) { await request((await drafts("readwrite")).put(draft)); },
  async delete(key) { await request((await drafts("readwrite")).delete(key)); },
  async list() { return await request((await drafts("readonly")).getAll()) as TextDraft[]; },
};
