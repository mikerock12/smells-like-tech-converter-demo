/**
 * "Remover objeto" do editor de imagem: a área pintada na prévia (pixels do documento) volta
 * para os pixels da foto pela matriz da camada e é preenchida pelo núcleo nativo (WebAssembly,
 * slt_image_inpaint, método de Telea), a mesma função do Windows e do Android. O resultado é uma
 * foto nova (PNG) no projeto; a original continua no histórico de desfazer.
 */
import { carregarNucleoNativo, type NucleoNativo } from "@/packages/converter-core/nativo.mjs";
import INFORMACOES_DO_NUCLEO from "@/packages/nativo/slt_native.json";
import type { Camada } from "@/packages/converter-core/imagem-documento.mjs";
import { matrizDaCamada } from "./render";

export type Ponto = [number, number];
export interface Pincelada { pontos: Ponto[]; raio: number }

let nucleo: Promise<NucleoNativo> | null = null;

function obterNucleo() {
  nucleo ??= (async () => {
    const resposta = await fetch(`/motores/nativo/slt_native.wasm?v=${INFORMACOES_DO_NUCLEO.sha256.slice(0, 16)}`);
    if (!resposta.ok) throw new Error("Não foi possível carregar o núcleo de imagem.");
    return carregarNucleoNativo(await resposta.arrayBuffer());
  })().catch((e) => { nucleo = null; throw e; });
  return nucleo;
}

/** A área pintada (pixels do documento) num canvas do tamanho da tela. */
function areaNaTela(pinceladas: Pincelada[], largura: number, altura: number) {
  const tela = new OffscreenCanvas(largura, altura);
  const ctx = tela.getContext("2d", { willReadFrequently: true });
  if (!ctx) throw new Error("O navegador não abriu um canvas 2D.");
  ctx.fillStyle = ctx.strokeStyle = "#fff";
  ctx.lineCap = ctx.lineJoin = "round";
  for (const p of pinceladas) {
    ctx.lineWidth = 2 * p.raio;
    ctx.beginPath();
    p.pontos.forEach(([x, y], i) => (i === 0 ? ctx.moveTo(x, y) : ctx.lineTo(x, y)));
    if (p.pontos.length === 1) ctx.arc(p.pontos[0][0], p.pontos[0][1], p.raio, 0, Math.PI * 2);
    ctx.stroke();
    if (p.pontos.length === 1) ctx.fill();
  }
  return ctx.getImageData(0, 0, largura, altura);
}

/**
 * A máscara (um byte por pixel) nos pixels da foto: cada pixel vai para a tela pela matriz da
 * camada e é marcado se cair na área pintada. Depois a máscara cresce [folga] pixels, para pegar
 * a borda do objeto.
 */
export function mascaraNaFoto(c: Camada, larguraDaFoto: number, alturaDaFoto: number, area: ImageData, folga = 2) {
  const m = matrizDaCamada(c, { tela: null as unknown as OffscreenCanvas, origemX: 0, origemY: 0, largura: larguraDaFoto, altura: alturaDaFoto });
  const marcas = new Uint8Array(larguraDaFoto * alturaDaFoto);
  let algum = false;
  for (let y = 0; y < alturaDaFoto; y += 1) {
    for (let x = 0; x < larguraDaFoto; x += 1) {
      const px = x + 0.5;
      const py = y + 0.5;
      const w = m[6] * px + m[7] * py + m[8];
      const tx = Math.floor((m[0] * px + m[1] * py + m[2]) / w);
      const ty = Math.floor((m[3] * px + m[4] * py + m[5]) / w);
      if (tx < 0 || ty < 0 || tx >= area.width || ty >= area.height) continue;
      if (area.data[(ty * area.width + tx) * 4 + 3] >= 128) { marcas[y * larguraDaFoto + x] = 1; algum = true; }
    }
  }
  if (!algum) return null;
  let atual = marcas;
  for (let passo = 0; passo < folga; passo += 1) {
    const proxima = atual.slice();
    for (let y = 0; y < alturaDaFoto; y += 1) {
      for (let x = 0; x < larguraDaFoto; x += 1) {
        if (atual[y * larguraDaFoto + x]) continue;
        if ((x > 0 && atual[y * larguraDaFoto + x - 1]) || (x + 1 < larguraDaFoto && atual[y * larguraDaFoto + x + 1]) ||
            (y > 0 && atual[(y - 1) * larguraDaFoto + x]) || (y + 1 < alturaDaFoto && atual[(y + 1) * larguraDaFoto + x])) proxima[y * larguraDaFoto + x] = 1;
      }
    }
    atual = proxima;
  }
  return atual;
}

/** Preenche a área pintada na foto da camada e devolve a foto nova em PNG. */
export async function removerDaFoto(c: Camada, foto: ImageBitmap, pinceladas: Pincelada[], larguraDaTela: number, alturaDaTela: number, raio = 5) {
  const area = areaNaTela(pinceladas, larguraDaTela, alturaDaTela);
  const mascara = mascaraNaFoto(c, foto.width, foto.height, area);
  if (!mascara) throw new Error("A área pintada não cobre a foto desta camada.");
  const tela = new OffscreenCanvas(foto.width, foto.height);
  const ctx = tela.getContext("2d", { willReadFrequently: true });
  if (!ctx) throw new Error("O navegador não abriu um canvas 2D.");
  ctx.drawImage(foto, 0, 0);
  const dados = ctx.getImageData(0, 0, foto.width, foto.height);
  const preenchida = (await obterNucleo()).preencher(dados.data, foto.width, foto.height, mascara, raio);
  dados.data.set(preenchida);
  ctx.putImageData(dados, 0, 0);
  return tela.convertToBlob({ type: "image/png" });
}

/**
 * "Remover fundo": o recorte do estúdio (U²-Net-p no navegador) sobre a foto da camada. Devolve a
 * foto com o fundo transparente, em PNG.
 */
export async function removerFundoDaFoto(foto: ImageBitmap) {
  const { recortar } = await import("@/lib/estudio/recorte");
  const recorte = await recortar(foto);
  return recorte.convertToBlob({ type: "image/png" });
}
