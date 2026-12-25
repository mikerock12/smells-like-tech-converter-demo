/// <reference lib="webworker" />
type Ort = typeof import("onnxruntime-web/wasm");
let ort: Ort;
let sessao: Awaited<ReturnType<Ort["InferenceSession"]["create"]>>;

self.onmessage = async ({ data }: MessageEvent<{ modelo?: ArrayBuffer; banco?: Float32Array }>) => {
  try {
    if (data.modelo) {
      ort = await import("onnxruntime-web/wasm");
      ort.env.wasm.wasmPaths = new URL("/motores/recorte/", self.location.href).href;
      ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.max(1, Math.min(4, (navigator.hardwareConcurrency || 2) - 1)) : 1;
      sessao = await ort.InferenceSession.create(new Uint8Array(data.modelo), { executionProviders: ["wasm"], graphOptimizationLevel: "all" });
      self.postMessage({ pronto: true });
      return;
    }
    const banco = data.banco!;
    const entrada = new ort.Tensor("float32", banco, [1, banco.length / 80, 80]);
    const saida = await sessao.run({ [sessao.inputNames[0]]: entrada });
    const vetor = (saida[sessao.outputNames[0]].data as Float32Array).slice();
    self.postMessage({ vetor }, [vetor.buffer]);
  } catch (erro) {
    self.postMessage({ erro: erro instanceof Error ? erro.message : "O identificador de vozes falhou." });
  }
};
