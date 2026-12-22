/// <reference lib="webworker" />
import { decodificarJxl } from "../lib/converter/motores/jxl";

const worker = self as unknown as DedicatedWorkerGlobalScope;
worker.onmessage = async ({ data: file }: MessageEvent<Blob>) => {
  try {
    const pixels = await decodificarJxl(await file.arrayBuffer());
    const canvas = new OffscreenCanvas(pixels.width, pixels.height);
    const context = canvas.getContext("2d");
    if (!context) throw new Error("O navegador não disponibilizou o canvas.");
    context.putImageData(pixels, 0, 0);
    worker.postMessage({ image: await canvas.convertToBlob() });
  } catch (error) {
    worker.postMessage({ error: error instanceof Error ? error.message : "Não foi possível abrir o JPEG XL." });
  }
};
