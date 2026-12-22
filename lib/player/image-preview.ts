import { unzipSync } from "fflate";
import { PluginClient } from "@/lib/plugin/cliente";
import { readImageMetadata, type ImageMetadata } from "./image-metadata";
import { sanitizeSvg } from "./image-security";
import { needsTechnicalBridge } from "./image-rules";

export type ImagePreviewFrame = { blob: Blob; url: string; durationMs: number };
export type ImagePreview = { metadata: ImageMetadata; frames: ImagePreviewFrame[] };

function workerDecode(file: File, format: number, page: number, count: boolean, signal: AbortSignal): Promise<Blob | number> {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL("../../workers/player-image.ts", import.meta.url), { type: "module" });
    const finish = () => { worker.terminate(); signal.removeEventListener("abort", abort); };
    const abort = () => { finish(); reject(signal.reason); };
    signal.addEventListener("abort", abort, { once: true });
    worker.onmessage = ({ data }) => {
      finish();
      if (data.image instanceof Blob || typeof data.count === "number") resolve(data.image ?? data.count);
      else reject(new Error(String(data.error ?? "Não foi possível abrir a imagem.")));
    };
    worker.onerror = () => { finish(); reject(new Error("Não foi possível carregar o decoder de imagem.")); };
    worker.postMessage({ file, format, page, count });
  });
}

async function bridge(file: File, metadata: ImageMetadata, signal: AbortSignal): Promise<ImagePreview> {
  const plugin = new PluginClient();
  const status = await plugin.procurar();
  if (status.situacao !== "ligado" || !status.apresentacao.player?.imagensTecnicas) {
    throw new Error("Este formato técnico precisa do plugin para preservar profundidade, animação ou a prévia embutida. Vincule o plugin e tente de novo.");
  }
  const packageBlob = await plugin.playerImage(file, signal);
  const entries = unzipSync(new Uint8Array(await packageBlob.arrayBuffer()));
  const manifest = JSON.parse(new TextDecoder().decode(entries["manifest.json"])) as ImageMetadata & { durationsMs: number[]; files: string[] };
  const frames = manifest.files.map((name, index) => {
    const blob = new Blob([entries[name]], { type: "image/png" });
    return { blob, url: URL.createObjectURL(blob), durationMs: manifest.durationsMs[index] ?? 0 };
  });
  return { metadata: { ...metadata, ...manifest }, frames };
}


export async function decodeImagePreview(file: File, format: number, metadata: ImageMetadata, page: number, signal: AbortSignal): Promise<ImagePreview> {
  signal.throwIfAborted();
  if (needsTechnicalBridge(format, file.name, metadata)) return bridge(file, metadata, signal);
  if (format === 0x30b) {
    const blob = new Blob([sanitizeSvg(await file.text())], { type: "image/svg+xml" });
    return { metadata, frames: [{ blob, url: URL.createObjectURL(blob), durationMs: 0 }] };
  }
  if (![0x305, 0x307, 0x308].includes(format)) {
    const url = URL.createObjectURL(file);
    return { metadata, frames: [{ blob: file, url, durationMs: 0 }] };
  }
  const total = await imagePageCount(file, format, metadata, signal);
  const blobs = [await workerDecode(file, format, page, false, signal) as Blob];
  for (let index = blobs.length; index < total && index < 120; index++) {
    blobs.push(await workerDecode(file, format, index, false, signal) as Blob);
    signal.throwIfAborted();
  }
  const frames = blobs.map((blob) => ({ blob, url: URL.createObjectURL(blob), durationMs: 0 }));
  const decodedMetadata = readImageMetadata(new Uint8Array(await blobs[0].arrayBuffer()), 0x302, file.name);
  return { metadata: { ...metadata, frameCount: total, alpha: decodedMetadata.alpha, grayscale: decodedMetadata.grayscale }, frames };
}

export async function imagePageCount(file: File, format: number, metadata: ImageMetadata, signal: AbortSignal): Promise<number> {
  if (metadata.frameCount) return metadata.frameCount;
  if (![0x307, 0x308].includes(format)) return 1;
  return await workerDecode(file, format, 0, true, signal) as number;
}
