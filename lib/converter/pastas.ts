import { MAXIMO_DE_ARQUIVOS, ficaDeFora } from "@/packages/converter-core/volume-igual.mjs";

/** Um arquivo que veio de uma pasta: o nome dela e o caminho dele lá dentro ("Ao vivo/faixa.mp3"). */
export interface DaPasta {
  readonly arquivo: File;
  readonly pasta: string;
  readonly dentro: string;
}

const porNome = new Intl.Collator("pt-BR", { numeric: true, sensitivity: "base" });

function arrumar(lista: DaPasta[]): DaPasta[] {
  return lista
    .filter((item) => !ficaDeFora(item.dentro))
    .sort((a, b) => porNome.compare(`${a.pasta}/${a.dentro}`, `${b.pasta}/${b.dentro}`))
    .slice(0, MAXIMO_DE_ARQUIVOS);
}

/** Os arquivos do seletor de pasta: o navegador informa "Pasta/sub/arquivo" em cada um. */
export function daEscolhaDePasta(arquivos: Iterable<File>): DaPasta[] {
  return arrumar([...arquivos].map((arquivo) => {
    const [pasta, ...resto] = (arquivo.webkitRelativePath || arquivo.name).split("/");
    return resto.length ? { arquivo, pasta, dentro: resto.join("/") } : { arquivo, pasta: "", dentro: pasta };
  }));
}

/**
 * O que foi solto na página, separando arquivos avulsos de pastas. As entradas precisam ser
 * pedidas antes de qualquer espera: depois do evento o navegador apaga a lista.
 */
export function entradasSoltas(dados: DataTransfer): { avulsos: File[]; pastas: FileSystemDirectoryEntry[] } {
  const avulsos: File[] = [];
  const pastas: FileSystemDirectoryEntry[] = [];
  for (const item of Array.from(dados.items)) {
    if (item.kind !== "file") continue;
    const entrada = item.webkitGetAsEntry?.();
    if (entrada?.isDirectory) pastas.push(entrada as FileSystemDirectoryEntry);
    else {
      const arquivo = item.getAsFile();
      if (arquivo) avulsos.push(arquivo);
    }
  }
  return { avulsos, pastas };
}

export async function daPastaSolta(raiz: FileSystemDirectoryEntry): Promise<DaPasta[]> {
  const achados: DaPasta[] = [];
  const andar = async (pasta: FileSystemDirectoryEntry, caminho: string): Promise<void> => {
    const leitor = pasta.createReader();
    // readEntries devolve no máximo 100 por vez: repete até vir vazio.
    for (;;) {
      const lote = await new Promise<FileSystemEntry[]>((resolva, rejeite) => leitor.readEntries(resolva, rejeite));
      if (!lote.length) return;
      for (const entrada of lote) {
        if (achados.length >= MAXIMO_DE_ARQUIVOS * 2) return;
        const dentro = caminho + entrada.name;
        if (entrada.isDirectory) {
          if (!ficaDeFora(`${dentro}/x`)) await andar(entrada as FileSystemDirectoryEntry, `${dentro}/`);
        } else {
          const arquivo = await new Promise<File | null>((resolva) => (entrada as FileSystemFileEntry).file(resolva, () => resolva(null)));
          if (arquivo) achados.push({ arquivo, pasta: raiz.name, dentro });
        }
      }
    }
  };
  await andar(raiz, "");
  return arrumar(achados);
}
