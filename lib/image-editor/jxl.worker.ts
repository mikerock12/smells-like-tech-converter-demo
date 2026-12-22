/// <reference lib="webworker" />
import { codificarJxl, pedidoJxl } from "@/lib/converter/motores/jxl";

// Um worker por exportação: o heap do codec (perto de 100 MiB por megapixel sem perdas) volta ao
// sistema quando o worker termina, e uma falha de memória não deixa o codec quebrado na página.
self.onmessage = async ({ data: { imagem, qualidade, opcoes } }) => {
  try {
    const bytes = await codificarJxl(imagem, qualidade, pedidoJxl({ qualidade, ...opcoes }));
    self.postMessage({ bytes }, { transfer: [bytes] });
  } catch (erro) {
    self.postMessage({ erro: erro instanceof Error ? erro.message : String(erro) });
  }
};
