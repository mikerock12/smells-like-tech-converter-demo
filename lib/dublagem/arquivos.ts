import { ARQUIVOS, chavesDe, type ArquivoDoModelo, type Idioma, type ModeloDeDublagem } from "./catalogo";

/** Os modelos ficam no OPFS deste navegador (pasta `modelos`), junto do tradutor de legendas. */
const pasta = async () => (await navigator.storage.getDirectory()).getDirectoryHandle("modelos", { create: true });

async function pronto(arquivo: ArquivoDoModelo): Promise<boolean> {
  try {
    const onde = await pasta();
    await onde.getFileHandle(`${arquivo.nome}.ok`);
    return (await (await onde.getFileHandle(arquivo.nome)).getFile()).size === arquivo.bytes;
  } catch { return false; }
}

export async function lerModelo(chave: string): Promise<File> { return (await (await pasta()).getFileHandle(ARQUIVOS[chave].nome)).getFile(); }

/** Quantos bytes ainda faltam baixar para esta qualidade e idioma. */
export async function faltaBaixar(chaves: string[]): Promise<number> {
  let falta = 0;
  for (const chave of chaves) if (!(await pronto(ARQUIVOS[chave]))) falta += ARQUIVOS[chave].bytes;
  return falta;
}

export async function baixarModelos(chaves: string[], avisar: (feito: number, total: number) => void, sinal: AbortSignal) {
  const faltam: ArquivoDoModelo[] = [];
  for (const chave of chaves) if (!(await pronto(ARQUIVOS[chave]))) faltam.push(ARQUIVOS[chave]);
  if (!faltam.length) return;
  const total = faltam.reduce((t, a) => t + a.bytes, 0);
  const espaco = await navigator.storage.estimate?.().catch(() => undefined);
  if (espaco?.quota && espaco.quota - (espaco.usage ?? 0) < total * 1.05)
    throw new Error(`O navegador só tem ${Math.round((espaco.quota - (espaco.usage ?? 0)) / 1e6)} MB livres, e os modelos pedem ${Math.round(total / 1e6)} MB. Libere espaço no aparelho ou use o aplicativo.`);
  await navigator.storage.persist?.().catch(() => false);
  const { default: Fabrica } = await import("@/workers/dublagem-arquivos?worker");
  let antes = 0;
  for (const arquivo of faltam) {
    sinal.throwIfAborted();
    const worker = new Fabrica();
    try {
      await new Promise<void>((resolver, rejeitar) => {
        sinal.addEventListener("abort", () => rejeitar(new DOMException("Cancelado.", "AbortError")), { once: true });
        worker.onmessage = ({ data }: MessageEvent<{ feito?: number; pronto?: boolean; erro?: string }>) => {
          if (data.erro) rejeitar(new Error(data.erro));
          else if (data.pronto) resolver();
          else avisar(antes + (data.feito ?? 0), total);
        };
        worker.onerror = (e) => rejeitar(new Error(e.message || "O download parou."));
        worker.postMessage({ ...arquivo, url: arquivo.url ?? `/modelos/${arquivo.nome}` });
      });
    } finally { worker.terminate(); }
    antes += arquivo.bytes;
    avisar(antes, total);
  }
}

/** Apaga deste navegador os modelos de uma qualidade; os comuns ficam para as outras. */
export async function apagarModelos(modelo: ModeloDeDublagem, idioma: Idioma, tudo = false) {
  const onde = await pasta();
  for (const chave of tudo ? chavesDe(modelo, idioma) : [...(modelo.arquivos ?? []), ...Object.values(modelo.vozes ?? {}).flatMap((v) => v.arquivos)])
    for (const nome of [ARQUIVOS[chave].nome, `${ARQUIVOS[chave].nome}.ok`]) await onde.removeEntry(nome).catch(() => undefined);
}
