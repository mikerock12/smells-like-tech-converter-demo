/** O codec ficou sem memória: a tela mostra o tamanho e as alternativas, traduzidos. */
export class SemMemoriaParaJxl extends Error {
  constructor(readonly largura: number, readonly altura: number) {
    super("O navegador ficou sem memória para gravar a imagem em JPEG XL.");
  }
}

/**
 * JPEG XL da exportação do estúdio de imagem num worker descartável. Sem perdas, o codec em
 * WebAssembly pede perto de 100 MiB por megapixel; na página, esse heap nunca era devolvido e um
 * "Aborted()" por falta de memória quebrava as exportações seguintes até recarregar.
 */
export async function jxlNoWorker(imagem: ImageData, qualidade: number, opcoes: Record<string, unknown>): Promise<ArrayBuffer> {
  const { default: Fabrica } = await import("./jxl.worker?worker");
  const worker = new Fabrica({ name: "jxl-estudio" });
  const semMemoria = () => new SemMemoriaParaJxl(imagem.width, imagem.height);
  try {
    return await new Promise<ArrayBuffer>((resolve, reject) => {
      worker.onmessage = ({ data }) => {
        if (data.bytes) resolve(data.bytes);
        else reject(/abort|memory|memória|out of bounds/i.test(data.erro) ? semMemoria() : new Error(data.erro));
      };
      worker.onerror = () => reject(semMemoria());
      worker.postMessage({ imagem, qualidade, opcoes });
    });
  } finally { worker.terminate(); }
}
