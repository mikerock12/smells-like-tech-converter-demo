import { Zip, ZipPassThrough } from "fflate";

/**
 * Baixar um lote inteiro de uma vez, com as subpastas: num .zip ou direto numa pasta do
 * computador. Tudo sai do navegador, sem servidor.
 */
export interface ParaBaixar {
  readonly nome: string;
  /** "Rock - mesmo volume/Ao vivo", ou nada para um arquivo avulso. */
  readonly pasta?: string;
  readonly bytes: number;
  readonly ler: () => Promise<Blob>;
}

/** O ZIP comum vai até 4 GB: acima disso, o lote sai em partes. */
const MAXIMO_POR_ZIP = 3.5 * 1024 ** 3;
const PEDACO = 8 * 1024 * 1024;

const semProibidos = (nome: string) => nome.replace(/[\\/:*?"<>|]/g, "_");

/**
 * O plugin guarda tudo numa pasta só e numera os nomes repetidos: "Faixa 1 (2).mp3". No lote o
 * arquivo volta ao nome da música, porque ele vai para a subpasta dela.
 */
export function nomeSemNumero(original: string, produzido: string): string {
  const base = original.replace(/\.[^.]+$/, "");
  const resto = produzido.startsWith(base) ? /^ \(\d+\)(\.[^.]+)$/.exec(produzido.slice(base.length)) : null;
  return resto ? base + resto[1] : produzido;
}

/** Caminhos sem repetição: dois arquivos de mesmo nome na mesma pasta ganham "(2)". */
export function caminhosDoLote(itens: readonly Pick<ParaBaixar, "nome" | "pasta">[]): string[] {
  const usados = new Set<string>();
  return itens.map(({ nome, pasta }) => {
    const base = [...(pasta ?? "").split("/").filter(Boolean).map(semProibidos), semProibidos(nome)].join("/");
    let caminho = base;
    for (let n = 2; usados.has(caminho.toLowerCase()); n += 1) caminho = base.replace(/(\.[^./]+)?$/, ` (${n})$1`);
    usados.add(caminho.toLowerCase());
    return caminho;
  });
}

/** Em quantos ZIPs o lote cabe, pela ordem dos arquivos. */
export function dividirEmZips<T extends { bytes: number }>(itens: readonly T[], maximo = MAXIMO_POR_ZIP): T[][] {
  const partes: T[][] = [];
  let soma = 0;
  for (const item of itens) {
    if (!partes.length || soma + item.bytes > maximo) { partes.push([]); soma = 0; }
    partes[partes.length - 1].push(item);
    soma += item.bytes;
  }
  return partes;
}

/** Junta em blocos guardados pelo navegador (disco, se precisar), sem o lote todo na memória. */
export async function criarZip(itens: readonly { caminho: string; ler: () => Promise<Blob> }[], aoAvancar: (feitos: number) => void = () => {}): Promise<Blob> {
  const blocos: Blob[] = [];
  let soltos: Uint8Array[] = [];
  let falha: Error | null = null;
  const zip = new Zip((erro, dados) => { if (erro) falha = erro; else soltos.push(dados); });
  const guardar = () => { if (soltos.length) blocos.push(new Blob(soltos as BlobPart[])); soltos = []; };
  for (const [i, { caminho, ler }] of itens.entries()) {
    const blob = await ler();
    const arquivo = new ZipPassThrough(caminho);
    zip.add(arquivo);
    for (let p = 0; p < blob.size || p === 0; p += PEDACO) {
      arquivo.push(new Uint8Array(await blob.slice(p, p + PEDACO).arrayBuffer()), p + PEDACO >= blob.size);
      guardar();
    }
    if (falha) throw falha;
    aoAvancar(i + 1);
  }
  zip.end();
  guardar();
  return new Blob(blocos, { type: "application/zip" });
}

function baixar(blob: Blob, nome: string) {
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = nome;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

/** O nome do ZIP: a pasta de cima, quando o lote inteiro veio dela. */
export function nomeDoLote(itens: readonly Pick<ParaBaixar, "pasta">[]): string {
  const topos = new Set(itens.map((item) => (item.pasta ?? "").split("/")[0]));
  const unico = topos.size === 1 ? [...topos][0] : "";
  return unico ? semProibidos(unico) : "converter-smells-like-tech";
}

export async function baixarEmZip(itens: readonly ParaBaixar[], aoAvancar: (feitos: number) => void): Promise<void> {
  const caminhos = caminhosDoLote(itens);
  const partes = dividirEmZips(itens.map((item, i) => ({ ...item, caminho: caminhos[i] })));
  const nome = nomeDoLote(itens);
  let antes = 0;
  for (const [i, parte] of partes.entries()) {
    const blob = await criarZip(parte, (feitos) => aoAvancar(antes + feitos));
    baixar(blob, partes.length > 1 ? `${nome} (parte ${i + 1}).zip` : `${nome}.zip`);
    antes += parte.length;
  }
}

type SeletorDePasta = (opcoes: { mode: "readwrite"; id?: string }) => Promise<FileSystemDirectoryHandle>;
const seletor = () => (window as unknown as { showDirectoryPicker?: SeletorDePasta }).showDirectoryPicker;

/** Chrome e Edge no computador gravam direto numa pasta; nos outros sobra o ZIP. */
export const podeSalvarEmPasta = () => typeof window !== "undefined" && typeof seletor() === "function";

/** Grava o lote com as subpastas na pasta escolhida. Devolve falso se a pessoa desistiu. */
export async function salvarEmPasta(itens: readonly ParaBaixar[], aoAvancar: (feitos: number) => void): Promise<boolean> {
  let raiz: FileSystemDirectoryHandle;
  try {
    raiz = await seletor()!.call(window, { mode: "readwrite", id: "lote" });
  } catch (erro) {
    if (erro instanceof DOMException && erro.name === "AbortError") return false;
    throw erro;
  }
  const pastas = new Map<string, FileSystemDirectoryHandle>([["", raiz]]);
  const abrir = async (caminho: string): Promise<FileSystemDirectoryHandle> => {
    const pronta = pastas.get(caminho);
    if (pronta) return pronta;
    const corte = caminho.lastIndexOf("/");
    const nova = await (await abrir(corte < 0 ? "" : caminho.slice(0, corte))).getDirectoryHandle(caminho.slice(corte + 1), { create: true });
    pastas.set(caminho, nova);
    return nova;
  };
  for (const [i, caminho] of caminhosDoLote(itens).entries()) {
    const corte = caminho.lastIndexOf("/");
    const pasta = await abrir(corte < 0 ? "" : caminho.slice(0, corte));
    const nome = caminho.slice(corte + 1);
    // Um arquivo que já estava lá não é trocado: o novo ganha um número.
    let livre = nome;
    for (let n = 2; await pasta.getFileHandle(livre).then(() => true, () => false); n += 1) livre = nome.replace(/(\.[^.]+)?$/, ` (${n})$1`);
    const escrita = await (await pasta.getFileHandle(livre, { create: true })).createWritable();
    await escrita.write(await itens[i].ler());
    await escrita.close();
    aoAvancar(i + 1);
  }
  return true;
}
