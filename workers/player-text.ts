import { runTextTool, TEXT_WASM, type TextToolWasm } from "../lib/player/text-tools";

let engine: Promise<TextToolWasm> | undefined;
function load() {
  return engine ??= (async () => {
    let response = await fetch(TEXT_WASM).catch(() => undefined);
    if (!response?.ok && typeof caches !== "undefined") response = await caches.match(TEXT_WASM, { ignoreSearch: true }).catch(() => undefined);
    if (!response?.ok) throw new Error("Ferramentas de texto indisponíveis.");
    const { instance } = await WebAssembly.instantiate(await response.arrayBuffer());
    const exports = instance.exports as TextToolWasm;
    if (exports.slt_player_abi() !== 1) throw new Error("ABI do Player incompatível.");
    return exports;
  })().catch((error: unknown) => { engine = undefined; throw error; });
}

const encoder = new TextEncoder();
self.onmessage = async ({ data }: MessageEvent<{ id: number; op: number; text: string | Uint8Array; arg: Uint8Array }>) => {
  try {
    const result = runTextTool(await load(), data.op, typeof data.text === "string" ? encoder.encode(data.text) : data.text, data.arg);
    self.postMessage({ id: data.id, result });
  } catch {
    self.postMessage({ id: data.id, error: true });
  }
};
