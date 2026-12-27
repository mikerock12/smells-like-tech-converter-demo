import type { Wllama } from "@wllama/wllama";

import { arquivosKokoro, prepararKokoro } from "../converter/pagina/kokoro";
import { ARQUIVOS, vozesDe, type Idioma, type ModeloDeDublagem } from "./catalogo";
import { lerModelo } from "./arquivos";

/** Um modelo do llama.cpp por vez: a memória da página volta quando ele fecha. */
export async function abrirLlama(chaves: string[], contexto: number): Promise<Wllama> {
  const { Wllama: Motor } = await import("@wllama/wllama");
  const partes: Blob[] = [];
  for (const [i, chave] of chaves.entries()) {
    const arquivo = await lerModelo(chave);
    // O segundo arquivo é o de som, e o motor o reconhece pelo nome.
    if (i > 0) Object.defineProperty(arquivo, "name", { value: "mmproj.gguf" });
    partes.push(arquivo);
  }
  const tentar = async (camadas: number) => {
    const motor = new Motor({ default: "/motores/dublagem/wllama.wasm" }, { suppressNativeLog: true });
    try {
      await motor.loadModel(partes, { n_ctx: contexto, n_threads: Math.max(1, Math.min(8, (navigator.hardwareConcurrency || 2) - 1)), n_gpu_layers: camadas });
      return motor;
    } catch (erro) {
      await motor.exit().catch(() => undefined);
      throw erro;
    }
  };
  const adaptador = await (navigator as { gpu?: { requestAdapter(): Promise<unknown> } }).gpu?.requestAdapter().catch(() => null);
  if (adaptador) {
    try { return await tentar(999); } catch (erro) { console.warn("[dublagem] a placa de vídeo não serviu; seguindo no processador:", erro); }
  }
  try { return await tentar(0); } catch (erro) {
    throw new Error("O navegador não teve memória para abrir o modelo. Feche outras abas ou use o aplicativo ou o plugin.", { cause: erro });
  }
}

/** As vozes prontas num worker próprio; fechar devolve a memória. */
export class VozesNoNavegador {
  private constructor(private readonly worker: Worker, private readonly passos: number, private readonly idioma: Idioma) {}

  static async abrir(modelo: ModeloDeDublagem, idioma: Idioma): Promise<VozesNoNavegador> {
    const chines = idioma === "zh";
    if (chines) await prepararKokoro();
    const arquivos: [string, ArrayBuffer][] = chines ? await arquivosKokoro() : [];
    for (const chave of vozesDe(modelo, idioma)!.arquivos) arquivos.push([chave, await (await lerModelo(chave)).arrayBuffer()]);
    const worker = new Worker("/motores/dublagem/vozes.js?v=2");
    const vozes = new VozesNoNavegador(worker, modelo.passos ?? 8, idioma);
    try { await vozes.pedir({ tipo: "preparar", chines, arquivos }, arquivos.map(([, b]) => b)); } catch (erro) { worker.terminate(); throw erro; }
    return vozes;
  }

  private pedir<T>(mensagem: object, transferir: Transferable[] = []): Promise<T> {
    return new Promise((resolver, rejeitar) => {
      this.worker.onmessage = ({ data }) => (data.tipo === "erro" ? rejeitar(new Error(data.mensagem)) : resolver(data as T));
      this.worker.onerror = (e) => rejeitar(new Error(e.message || "A voz pronta parou."));
      this.worker.postMessage(mensagem, transferir);
    });
  }
  falar(texto: string, voz: number, ritmo = 1) { return this.pedir<{ pcm: Float32Array; taxa: number }>({ tipo: "falar", texto, voz, ritmo, idioma: this.idioma, passos: this.passos }); }
  fechar() { this.worker.terminate(); }
}

/** O identificador de vozes (CAM++) no ONNX Runtime; recebe o banco de filtros pronto. */
export async function abrirPersonagens() {
  const { default: Fabrica } = await import("@/workers/dublagem-personagens?worker");
  const worker = new Fabrica();
  const pedir = <T,>(mensagem: object, transferir: Transferable[]) => new Promise<T>((resolver, rejeitar) => {
    worker.onmessage = ({ data }: MessageEvent<{ erro?: string }>) => (data.erro ? rejeitar(new Error(data.erro)) : resolver(data as T));
    worker.onerror = (e) => rejeitar(new Error(e.message || "O identificador de vozes parou."));
    worker.postMessage(mensagem, transferir);
  });
  const modelo = await (await lerModelo("personagens")).arrayBuffer();
  try { await pedir({ modelo }, [modelo]); } catch (erro) { worker.terminate(); throw erro; }
  return { vetor: async (banco: Float32Array) => (await pedir<{ vetor: Float32Array }>({ banco }, [banco.buffer as ArrayBuffer])).vetor, fechar: () => worker.terminate() };
}

export const tamanhoDe = (chaves: string[]) => chaves.reduce((t, c) => t + ARQUIVOS[c].bytes, 0);
