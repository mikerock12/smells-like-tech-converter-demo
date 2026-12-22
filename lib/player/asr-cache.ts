/**
 * Cache da legenda automática do Player. A chave é a mesma nos três aplicativos
 * (`fixtures/player/asr/impressao.json`): SHA-256 de "slt-player-asr-v1", tamanho, modelo e idioma,
 * seguidos do primeiro e do último MiB do arquivo. Só a legenda fica guardada, neste navegador.
 */
const EDGE = 1 << 20;
const DB = "slt-player-asr";
const STORE = "legendas";
const LIMIT = 64;

export async function asrFingerprint(file: Blob, model: string, language: string): Promise<string> {
  const head = Math.min(file.size, EDGE);
  const tail = Math.min(file.size - head, EDGE);
  const parts: BlobPart[] = [`slt-player-asr-v1\n${file.size}\n${model}\n${language}\n`, file.slice(0, head)];
  if (tail > 0) parts.push(file.slice(file.size - tail));
  const digest = await crypto.subtle.digest("SHA-256", await new Blob(parts).arrayBuffer());
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB, 1);
    request.onupgradeneeded = () => request.result.createObjectStore(STORE);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

interface Entry { srt: string; used: number }

export async function cachedSubtitle(key: string): Promise<string | undefined> {
  const db = await open();
  try {
    const entry = await new Promise<Entry | undefined>((resolve, reject) => {
      const request = db.transaction(STORE).objectStore(STORE).get(key);
      request.onsuccess = () => resolve(request.result as Entry | undefined);
      request.onerror = () => reject(request.error);
    });
    if (entry) db.transaction(STORE, "readwrite").objectStore(STORE).put({ ...entry, used: Date.now() }, key);
    return entry?.srt;
  } finally { db.close(); }
}

export async function storeSubtitle(key: string, srt: string) {
  const db = await open();
  try {
    await new Promise<void>((resolve, reject) => {
      const transaction = db.transaction(STORE, "readwrite");
      const store = transaction.objectStore(STORE);
      store.put({ srt, used: Date.now() } satisfies Entry, key);
      const all = store.openCursor();
      const entries: [IDBValidKey, number][] = [];
      all.onsuccess = () => {
        const cursor = all.result;
        if (cursor) { entries.push([cursor.key, (cursor.value as Entry).used]); cursor.continue(); return; }
        // Mantém só as 64 legendas usadas mais recentemente.
        entries.sort((a, b) => b[1] - a[1]).slice(LIMIT).forEach(([old]) => store.delete(old));
      };
      transaction.oncomplete = () => resolve();
      transaction.onerror = () => reject(transaction.error);
    });
  } finally { db.close(); }
}
