/// <reference lib="webworker" />
import { runTextTool, TEXT_OP, TEXT_WASM, type TextToolWasm } from "../lib/player/text-tools";
import { greedyLimit, packGenerated, packTexts, pickToken, TRANSLATION_CATALOG, unpackSentences, unpackTexts, type TranslationModel } from "../lib/player/translation";

async function loadText(): Promise<TextToolWasm> {
  let response = await fetch(TEXT_WASM).catch(() => undefined);
  if (!response?.ok && typeof caches !== "undefined") response = await caches.match(TEXT_WASM, { ignoreSearch: true }).catch(() => undefined);
  if (!response?.ok) throw new Error("Ferramentas de texto indisponíveis.");
  const { instance } = await WebAssembly.instantiate(await response.arrayBuffer());
  const exports = instance.exports as TextToolWasm;
  if (exports.slt_player_abi() !== 1) throw new Error("ABI do Player incompatível.");
  return exports;
}

async function readModel(name: string) {
  const directory = await (await navigator.storage.getDirectory()).getDirectoryHandle("modelos");
  return new Uint8Array(await (await (await directory.getFileHandle(name)).getFile()).arrayBuffer());
}

self.onmessage = async ({ data }: MessageEvent<{ texts: string[]; steps: TranslationModel[] }>) => {
  try {
    const text = await loadText();
    const ort = await import("onnxruntime-web/wasm");
    ort.env.wasm.wasmPaths = new URL("/motores/recorte/", self.location.href).href;
    ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.max(1, Math.min(4, (navigator.hardwareConcurrency || 2) - 1)) : 1;
    let texts = data.texts;
    for (const [step, name] of data.steps.entries()) {
      const model = TRANSLATION_CATALOG.modelos[name];
      const tokenizer = await readModel(model.arquivos.tokenizer.nome);
      const options = { graphOptimizationLevel: "all" as const, executionProviders: ["wasm"] };
      const encoderSession = await ort.InferenceSession.create(await readModel(model.arquivos.encoder.nome), options);
      const decoderSession = await ort.InferenceSession.create(await readModel(model.arquivos.decoder.nome), options);
      try {
        const packed = packTexts(texts);
        const encoded = runTextTool(text, TEXT_OP.translateEncode, tokenizer, packed);
        const sentences = encoded && unpackSentences(encoded);
        if (!sentences) throw new Error("A legenda não pôde ser preparada para a tradução.");
        const generated: number[][] = [];
        for (const [index, ids] of sentences.entries()) {
          generated.push(ids.length ? await translate(ort, encoderSession, decoderSession, ids, model) : []);
          self.postMessage({ progress: { done: index + 1, total: sentences.length, step, steps: data.steps.length } });
        }
        const decoded = runTextTool(text, TEXT_OP.translateDecode, tokenizer, packGenerated(packed, generated));
        const next = decoded && unpackTexts(decoded);
        if (!next || next.length !== texts.length) throw new Error("A tradução não pôde ser remontada.");
        texts = next;
      } finally {
        await encoderSession.release();
        await decoderSession.release();
      }
    }
    self.postMessage({ texts });
  } catch (error) {
    self.postMessage({ error: error instanceof Error ? error.message : "Não foi possível traduzir a legenda." });
  }
};

type Ort = typeof import("onnxruntime-web/wasm");
type Session = Awaited<ReturnType<Ort["InferenceSession"]["create"]>>;

async function translate(ort: Ort, encoderSession: Session, decoderSession: Session, ids: Int32Array, model: { inicio: number; fim: number; vazio: number }) {
  const length = ids.length;
  const input = new ort.Tensor("int64", BigInt64Array.from(ids, (id) => BigInt(id)), [1, length]);
  const mask = new ort.Tensor("int64", new BigInt64Array(length).fill(BigInt(1)), [1, length]);
  const { last_hidden_state: hidden } = await encoderSession.run({ input_ids: input, attention_mask: mask });
  const output = [model.inicio];
  for (let step = 0; step < greedyLimit(length); step++) {
    const decoderInput = new ort.Tensor("int64", BigInt64Array.from(output, (id) => BigInt(id)), [1, output.length]);
    const { logits } = await decoderSession.run({ input_ids: decoderInput, encoder_hidden_states: hidden, encoder_attention_mask: mask });
    const next = pickToken(logits.data as Float32Array, model.vazio);
    logits.dispose();
    decoderInput.dispose();
    if (next === model.fim || next < 0) break;
    output.push(next);
  }
  hidden.dispose();
  return output.slice(1);
}
