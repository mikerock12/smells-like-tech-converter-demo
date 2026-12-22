/// <reference lib="webworker" />
import { decodificarJxl } from "../lib/converter/motores/jxl";
import { decodificarHeic, contarImagensHeic } from "../lib/converter/motores/heic";
import { contarPaginasTiff, decodificarTiff } from "../lib/converter/motores/tiff";

const worker = self as unknown as DedicatedWorkerGlobalScope;
worker.onmessage = async ({ data }: MessageEvent<{ file: File; format: number; page: number; count: boolean }>) => {
  try {
    const { file, format, page, count } = data;
    const bytes = await file.arrayBuffer();
    if (count) {
      const total = format === 0x307 ? await contarImagensHeic(bytes) : format === 0x308 ? contarPaginasTiff(bytes) : 1;
      worker.postMessage({ count: total });
      return;
    }
    const pixels = format === 0x305 ? await decodificarJxl(bytes) : format === 0x307 ? await decodificarHeic(bytes, page) : await decodificarTiff(bytes, page);
    const canvas = new OffscreenCanvas(pixels.width, pixels.height);
    const context = canvas.getContext("2d");
    if (!context) throw new Error("O navegador não disponibilizou o canvas.");
    context.putImageData(pixels, 0, 0);
    worker.postMessage({ image: await canvas.convertToBlob() });
  } catch (error) {
    worker.postMessage({ error: error instanceof Error ? error.message : "Não foi possível abrir a imagem." });
  }
};
