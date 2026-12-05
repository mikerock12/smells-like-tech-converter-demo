/// <reference lib="webworker" />
/**
 * Separação de faixas no navegador, fora da página e longe da thread de áudio: o modelo
 * Spleeter 4stems (ONNX Runtime Web, WASM) roda trecho a trecho; a matemática é a do núcleo
 * (musica-separacao.mjs), igual à dos apps. Nenhum áudio sai do aparelho.
 */

import { MODELO_DE_SEPARACAO, separar } from "@/packages/converter-core/musica-separacao.mjs";
import { carregarNucleoNativo } from "@/packages/converter-core/nativo.mjs";
import { ROFORMER_COMPACTO } from "@/packages/converter-core/musica-modelos.mjs";
import { modeloRoFormer, PERFIL_ROCK_PRECISION, ROFORMER_LEGADO, ROFORMER_ROCK_PRECISION } from "@/packages/converter-core/roformer-manifesto.mjs";
import { planejarRestauracao } from "@/packages/converter-core/restaurador.mjs";
import { APOLLO, restaurarComApollo } from "@/packages/converter-core/apollo.mjs";
import { separarRoFormer } from "./roformer";
import type { FaixaSeparada } from "./separacao";
import INFORMACOES_DO_NUCLEO from "@/packages/nativo/slt_native.json";
import especialistas from "@/packages/converter-core/musica-catalogo/roformer-especialistas-local.json";
import { separarDryPaint } from "./separar-drypaint";

export type Pedido = { tipo: "separar"; canais: Float32Array[]; modo: string; nativo: boolean; mascara: "classica" | "refinada"; gpu?: boolean; refinarAgudos?: boolean; recuperarBateria?: number; dividirVoz?: boolean }
  | { tipo: "especialista"; modelo: keyof typeof especialistas; canais: Float32Array[]; guia?: Float32Array[] }
  | { tipo: "finalizarRock"; faixas: FaixaSeparada[]; refinarAgudos?: boolean }
  | { tipo: "restaurar"; canais: Float32Array[]; taxa: number; perfil: string; intensidade: number }
  | { tipo: "restaurarAudio"; canais: Float32Array[]; taxa: number; opcoes: unknown }
  | { tipo: "diagnosticarAudio"; canais: Float32Array[]; taxa: number; opcoes: unknown }
  | { tipo: "cancelar" };

let cancelado = false;

/** O runtime do ONNX com WebGPU, no R2 (passa do limite de arquivo do Workers); a versão casa com o package.json. */
const RUNTIME_WEBGPU = "ort-1.30.0-simd-threaded.asyncify.wasm";

/**
 * O núcleo com a versão na URL: /motores tem cache de 7 dias (e o service worker guarda), e um
 * núcleo antigo guardado dava "Diagnóstico de áudio indisponível neste núcleo". Se mesmo assim
 * vier um sem as capacidades desta versão, busca de novo sem cache.
 */
async function carregarWasm() {
  const endereco = `/motores/nativo/slt_native.wasm?v=${INFORMACOES_DO_NUCLEO.sha256.slice(0, 16)}`;
  let nucleo = await baixarNucleo(endereco, "default");
  if (!nucleo.tem("chiado")) nucleo = await baixarNucleo(endereco, "reload");
  return nucleo;
}

async function baixarNucleo(endereco: string, cache: RequestCache) {
  const resposta = await fetch(endereco, { cache });
  if (!resposta.ok) throw new Error("Não foi possível carregar o núcleo de áudio.");
  return carregarNucleoNativo(await resposta.arrayBuffer());
}

async function modelo(roformer: boolean | "apollo" | typeof PERFIL_ROCK_PRECISION | keyof typeof especialistas): Promise<ArrayBuffer> {
  const dados = roformer === "apollo" ? APOLLO : roformer === PERFIL_ROCK_PRECISION ? modeloRoFormer(ROFORMER_ROCK_PRECISION, "compact")
    : roformer === "dueto" || roformer === "guitarra" ? { ...especialistas[roformer], arquivo: especialistas[roformer].file }
    : roformer ? ROFORMER_COMPACTO : MODELO_DE_SEPARACAO;
  const raiz = await navigator.storage.getDirectory();
  const pasta = await raiz.getDirectoryHandle("modelos", { create: true });
  const arquivo = await (await pasta.getFileHandle(dados.arquivo)).getFile();
  if (arquivo.size !== dados.bytes) throw new Error("O tamanho do modelo de separação não confere.");
  const bytes = await arquivo.arrayBuffer();
  const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  if (Array.from(hash, (b) => b.toString(16).padStart(2, "0")).join("") !== dados.sha256) {
    throw new Error("O modelo de separação não confere. Apague o modelo salvo e tente novamente.");
  }
  return bytes;
}

async function especialista(pedido: Extract<Pedido, { tipo: "especialista" }>): Promise<FaixaSeparada[]> {
  const config = especialistas[pedido.modelo];
  const voz = pedido.modelo === "dueto";
  self.postMessage({ tipo: "etapa", etapa: voz ? "Separando as duas vozes com Dry Paint" : "Separando guitarra base e solo com Dry Paint" });
  const nucleo = await carregarWasm();
  const ort = await import("onnxruntime-web/wasm");
  ort.env.wasm.wasmPaths = new URL("/motores/recorte/", self.location.href).href;
  ort.env.wasm.numThreads = 1;
  const sessao = await ort.InferenceSession.create(new Uint8Array(await modelo(pedido.modelo)), {
    graphOptimizationLevel: "basic", enableCpuMemArena: false, enableMemPattern: false, executionProviders: ["wasm"],
    extra: { session: { disable_prepacking: "1" } },
  });
  try {
    const [primeira, segunda] = await separarDryPaint(pedido.canais, pedido.guia, (fft, hop, bloco) => nucleo.criarStftComplexa(fft, hop, bloco), config, async (espectro) => {
      if (cancelado) throw new Error("Separação cancelada.");
      const entrada = new ort.Tensor("float32", espectro, [1, config.frames, 4100]);
      try {
        const { mascaras } = await sessao.run({ espectro: entrada }, ["mascaras"]);
        try {
          if (mascaras.type !== "float32" || mascaras.dims.length !== 3 || !mascaras.dims.every((d, k) => d === [config.heads, config.frames, 4100][k]))
            throw new Error("O Dry Paint retornou dimensões incompatíveis.");
          return (mascaras.data as Float32Array).slice();
        } finally { mascaras.dispose(); }
      } finally { entrada.dispose(); }
    }, (fracao) => self.postMessage({ tipo: "progresso", fracao }));
    return voz ? [{ id: "voz_principal", rotulo: "Voz principal", canais: primeira }, { id: "backing_vocal", rotulo: "Backing vocal", canais: segunda }]
      : [{ id: "guitarra_base", rotulo: "Guitarra base", canais: segunda }, { id: "guitarra_solo", rotulo: "Guitarra solo", canais: primeira }];
  } finally { await sessao.release(); }
}

self.onmessage = async (evento: MessageEvent<Pedido>) => {
  const p = evento.data;
  if (p.tipo === "cancelar") {
    cancelado = true;
    return;
  }
  cancelado = false;
  try {
    if (p.tipo === "finalizarRock") {
      const nucleo = await carregarWasm();
      const backing = p.faixas.find((f) => f.id === "backing_vocal" && !f.presenca);
      if (backing && nucleo.tem("rockPrecision")) {
        const mistura = backing.canais.map((c, k) => {
          const soma = new Float32Array(c.length);
          for (const faixa of p.faixas) for (let i = 0; i < soma.length; i++) soma[i] += faixa.canais[k][i];
          return soma;
        });
        backing.presenca = nucleo.presencaRock(mistura, backing.canais, MODELO_DE_SEPARACAO.taxa) as FaixaSeparada["presenca"];
      }
      if (p.refinarAgudos && nucleo.tem("refinoDeAgudos")) {
        self.postMessage({ tipo: "etapa", etapa: "Refinando os agudos" });
        self.postMessage({ tipo: "progresso", fracao: 1 });
        const prontas = nucleo.refinarAgudos({ faixas: p.faixas.map((f) => f.canais), taxa: MODELO_DE_SEPARACAO.taxa, corte: 8000, quanto: 0.8, cancelado: () => cancelado });
        p.faixas.forEach((f, i) => { f.canais = prontas[i]; });
      }
      self.postMessage({ tipo: "pronto", faixas: p.faixas }, p.faixas.flatMap((f) => f.canais.map((c) => c.buffer)));
      return;
    }
    if (p.tipo === "especialista") {
      const faixas = await especialista(p);
      self.postMessage({ tipo: "pronto", faixas }, faixas.flatMap((f) => f.canais.map((c) => c.buffer)));
      return;
    }
    if (p.tipo === "diagnosticarAudio") {
      const nucleo = await carregarWasm();
      const diagnostico = nucleo.diagnosticar({ canais: p.canais, taxa: p.taxa, progresso: (f: number) => self.postMessage({ tipo: "progresso", fracao: 0.9 * f }), cancelado: () => cancelado });
      const medida = nucleo.tem("cadeia") ? nucleo.medirArquivo({ canais: p.canais, taxa: p.taxa }) : null;
      self.postMessage({ tipo: "diagnostico", diagnostico: diagnostico.valores, medida, plano: planejarRestauracao(diagnostico.valores, p.opcoes, medida) });
      return;
    }
    if (p.tipo === "restaurarAudio") {
      // Restaurador v4: diagnóstico e medição → plano → reparo em fluxo (estalos, brilho,
      // transientes) → cadeia pre → Apollo → cadeia post, tudo neste aparelho.
      const nucleo = await carregarWasm();
      const progresso = (etapa: string, fracao: number) => self.postMessage({ tipo: "progresso", etapa, fracao });
      const diagnostico = nucleo.diagnosticar({ canais: p.canais, taxa: p.taxa, progresso: (f: number) => progresso("Analisando a qualidade", 0.15 * f), cancelado: () => cancelado });
      const medida = nucleo.tem("cadeia") ? nucleo.medirArquivo({ canais: p.canais, taxa: p.taxa }) : null;
      const plano = planejarRestauracao(diagnostico.valores, p.opcoes, medida);
      self.postMessage({ tipo: "diagnostico", diagnostico: diagnostico.valores, medida, plano });
      let canais = p.canais;
      let estatisticas = null;
      let relatorioPre = null;
      let relatorioPos = null;
      let tempoDoApollo = null;
      if (!plano.semMudanca) {
        if (!medida) throw new Error("Este núcleo não tem a cadeia do restaurador v4.");
        if (plano.reparo) {
          const pronto = nucleo.reparar({ canais, taxa: p.taxa, parametros: plano.parametros, perfil: diagnostico.perfil,
            progresso: (f: number) => progresso("Tirando estalos", 0.15 + 0.1 * f), cancelado: () => cancelado });
          canais = pronto.canais;
          estatisticas = pronto.estatisticas;
        }
        if (cancelado) throw new Error("Restauração cancelada.");
        progresso("Zumbido, recorte e ruído", 0.25);
        const pre = nucleo.cadeia("pre", { canais, taxa: p.taxa, parametros: plano.cadeia.pre });
        canais = pre.canais;
        relatorioPre = pre.relatorio;
        if (plano.ia) {
          // Reparo de compressão por IA (Apollo), depois da limpeza e antes do timbre. A página
          // já trouxe o áudio a 44,1 kHz.
          if (p.taxa !== APOLLO.taxa) throw new Error("O Apollo precisa do áudio a 44,1 kHz.");
          progresso("Reparando a compressão (Apollo)", 0.35);
          const ort = await import("onnxruntime-web/wasm");
          ort.env.wasm.wasmPaths = new URL("/motores/recorte/", self.location.href).href;
          ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.max(1, Math.min(4, (navigator.hardwareConcurrency || 2) - 1)) : 1;
          const sessao = await ort.InferenceSession.create(new Uint8Array(await modelo("apollo")), { graphOptimizationLevel: "all", enableCpuMemArena: false, executionProviders: ["wasm"] });
          const comeco = performance.now();
          try {
            const corte = new ort.Tensor("float32", new Float32Array([plano.ia.corteHz]), [1]);
            const mistura = new ort.Tensor("float32", new Float32Array([plano.ia.mistura]), [1]);
            const duracao = canais[0].length / p.taxa;
            canais = await restaurarComApollo(canais, async (bloco) => {
              const audio = new ort.Tensor("float32", bloco, [1, 2, APOLLO.bloco]);
              try {
                const { restaurado } = await sessao.run({ audio, corte, mistura });
                try { return (restaurado.data as Float32Array).slice(); } finally { restaurado.dispose(); }
              } finally { audio.dispose(); }
            }, (f) => {
              // Item 1: o "faltam" vem do ritmo medido aqui, não de uma promessa fixa.
              const passado = (performance.now() - comeco) / 1000;
              const faltam = f > 0.02 ? Math.round(passado * (1 - f) / f) : null;
              self.postMessage({ tipo: "progresso", etapa: faltam === null ? "Reparando a compressão (Apollo)" : `Reparando a compressão (Apollo) · faltam ~${faltam < 90 ? `${faltam} s` : `${Math.round(faltam / 60)} min`}`, fracao: 0.35 + 0.55 * f });
            }, () => cancelado);
            tempoDoApollo = { segundos: Math.round((performance.now() - comeco) / 100) / 10, rtf: Math.round(((performance.now() - comeco) / 1000 / duracao) * 100) / 100 };
          } finally { await sessao.release(); }
        }
        if (cancelado) throw new Error("Restauração cancelada.");
        progresso("Timbre e volume", 0.92);
        const pos = nucleo.cadeia("pos", { canais, taxa: p.taxa, parametros: plano.cadeia.pos });
        canais = pos.canais;
        relatorioPos = pos.relatorio;
      }
      // As medidas do resultado (o cartão mostra antes e depois, não só a entrada).
      const depois = plano.semMudanca ? diagnostico.valores : nucleo.diagnosticar({ canais, taxa: p.taxa }).valores;
      const medidaDepois = plano.semMudanca || !medida ? medida : nucleo.medirArquivo({ canais, taxa: p.taxa });
      self.postMessage({ tipo: "restauradoAudio", canais, diagnostico: diagnostico.valores, depois, medida, medidaDepois, plano, estatisticas, relatorioPre, relatorioPos, tempoDoApollo },
        canais === p.canais ? [] : canais.map((c: Float32Array) => c.buffer));
      return;
    }
    if (p.tipo === "restaurar") {
      const nucleo = await carregarWasm();
      const pronto = nucleo.restaurar(p);
      self.postMessage({ tipo: "restaurado", ...pronto }, pronto.canais.map((c: Float32Array) => c.buffer));
      return;
    }
    const rock = p.modo === PERFIL_ROCK_PRECISION;
    const roformer = p.modo === "6" || rock;
    const manifesto = rock ? ROFORMER_ROCK_PRECISION : ROFORMER_LEGADO;
    // Placa de vídeo (WebGPU: NVIDIA, AMD, Intel, Adreno, Mali) para o Spleeter, que é float32
    // e convolucional. O RoFormer INT8 fica no WASM: o WebGPU não roda as operações quantizadas.
    const querGpu = p.gpu === true && !roformer && "gpu" in navigator && !!(await (navigator as Navigator & { gpu: { requestAdapter(): Promise<unknown> } }).gpu.requestAdapter().catch(() => null));
    const bytes = new Uint8Array(await modelo(rock ? PERFIL_ROCK_PRECISION : roformer));
    const threads = self.crossOriginIsolated ? Math.max(1, Math.min(4, (navigator.hardwareConcurrency || 2) - 1)) : 1;
    const opcoesDaSessao = { graphOptimizationLevel: "all" as const, ...(roformer ? { enableCpuMemArena: false, enableMemPattern: false } : {}) };
    let ort: typeof import("onnxruntime-web/wasm");
    let sessao: Awaited<ReturnType<typeof ort.InferenceSession.create>>;
    let naGpu = false;
    try {
      if (!querGpu) throw new Error("sem placa de vídeo");
      // Carregado em tempo de execução, fora do bundle: o .wasm dele não cabe no Workers.
      const gpu = (await import(/* @vite-ignore */ new URL("/motores/recorte/ort.webgpu.min.mjs", self.location.href).href)) as typeof import("onnxruntime-web/webgpu");
      gpu.env.wasm.wasmPaths = { mjs: new URL("/motores/recorte/ort-wasm-simd-threaded.asyncify.mjs", self.location.href).href, wasm: new URL(`/modelos/${RUNTIME_WEBGPU}`, self.location.href).href };
      gpu.env.wasm.numThreads = threads;
      sessao = await gpu.InferenceSession.create(bytes, { ...opcoesDaSessao, executionProviders: ["webgpu", "wasm"] });
      ort = gpu as unknown as typeof ort;
      naGpu = true;
    } catch (erro) {
      // Sem WebGPU, driver que recusou ou sem rede para o runtime: segue no processador, como antes.
      if (querGpu) self.postMessage({ tipo: "acelerador", gpu: false, motivo: erro instanceof Error ? erro.message : String(erro) });
      ort = await import("onnxruntime-web/wasm");
      ort.env.wasm.wasmPaths = new URL("/motores/recorte/", self.location.href).href;
      ort.env.wasm.numThreads = threads;
      sessao = await ort.InferenceSession.create(bytes, { ...opcoesDaSessao, executionProviders: ["wasm"] });
    }
    self.postMessage({ tipo: "acelerador", gpu: naGpu });
    type Faixa = FaixaSeparada;
    const nucleoNativo = roformer || p.refinarAgudos || p.nativo ? await carregarWasm().catch(() => null) : null;
    const comRoFormer = async (canais: Float32Array[], progresso: (f: number) => void): Promise<Faixa[]> => {
      if (!nucleoNativo) throw new Error("Não foi possível carregar o núcleo de áudio.");
      return separarRoFormer(canais, nucleoNativo, async (espectro) => {
        if (cancelado) throw new Error("Separação cancelada.");
        const entrada = new ort.Tensor("float32", espectro, manifesto.input.shape);
        try {
          const resultado = await sessao.run({ [manifesto.input.name]: entrada }, [manifesto.output.name]);
          const mascaras = resultado[manifesto.output.name];
          try {
            if (mascaras.type !== "float32" || mascaras.dims.length !== manifesto.output.shape.length ||
                !mascaras.dims.every((n, i) => n === manifesto.output.shape[i])) throw new Error("O formato de saída do RoFormer não confere.");
            return { dados: mascaras.data as Float32Array, liberar: () => mascaras.dispose() };
          } catch (erro) { mascaras.dispose(); throw erro; }
        } finally { entrada.dispose(); }
      }, progresso, manifesto, p.recuperarBateria, p.dividirVoz);
    };
    const comSpleeter = async (canais: Float32Array[], progresso: (f: number) => void): Promise<Faixa[]> => {
      const m = MODELO_DE_SEPARACAO;
      const comprimento = canais[0].length;
      const faixas: Float32Array[][] = [];
      const opcoes: Parameters<typeof separar>[0] = {
        comprimento,
        canais: canais.length,
        modo: p.modo,
        mascara: p.mascara,
        ler: (c, inicio, n, destino) => destino.set(canais[Math.min(c, canais.length - 1)].subarray(inicio, inicio + n)),
        executar: async (entrada) => {
          const tensor = new ort.Tensor("float32", entrada, [1, 2, m.quadrosPorTrecho, m.bandas]);
          const saida = await sessao.run({ [m.entrada]: tensor });
          return saida[m.saida].data as Float32Array;
        },
        emitir: (f, c, inicio, amostras, n) => {
          faixas[f] ??= [new Float32Array(comprimento), new Float32Array(comprimento)];
          faixas[f][c].set(amostras.subarray(0, n), inicio);
        },
        progresso,
        cancelado: () => cancelado,
      };
      const definicao = p.nativo && nucleoNativo?.tem("separador") ? await nucleoNativo.separar(opcoes) : await separar(opcoes);
      return definicao.map((d, i) => ({ id: d.id, rotulo: d.rotulo, canais: faixas[i] }));
    };
    const motor = roformer ? comRoFormer : comSpleeter;
    let faixas: Faixa[];
    try {
      if (rock) self.postMessage({ tipo: "etapa", etapa: "Separando com Rock Precision · CPU" });
      faixas = await motor(p.canais, (fracao) => self.postMessage({ tipo: "progresso", fracao }));
    } finally {
      await sessao.release();
    }
    if (rock && nucleoNativo?.tem("rockPrecision")) {
      for (const faixa of faixas) {
        if (faixa.id === "piano" || faixa.id === "backing_vocal") {
          faixa.presenca = nucleoNativo.presencaRock(p.canais, faixa.canais, MODELO_DE_SEPARACAO.taxa) as Faixa["presenca"];
        }
      }
    }
    // Refinar agudos: no Spleeter é a máscara refinada (já aplicada); no RoFormer, um Wiener
    // multicanal acima de 8 kHz, com a soma das faixas preservada.
    if (roformer && p.refinarAgudos && nucleoNativo?.tem("refinoDeAgudos")) {
      self.postMessage({ tipo: "etapa", etapa: "Refinando os agudos" });
      const prontas = nucleoNativo.refinarAgudos({ faixas: faixas.map((f) => f.canais), taxa: MODELO_DE_SEPARACAO.taxa, corte: 8000, quanto: 0.8, cancelado: () => cancelado });
      faixas = faixas.map((f, i) => ({ ...f, canais: prontas[i] }));
    }
    self.postMessage({ tipo: "pronto", faixas }, faixas.flatMap((f) => f.canais.map((c) => c.buffer)));
  } catch (erro) {
    self.postMessage({ tipo: "erro", mensagem: cancelado ? "Separação cancelada." : erro instanceof Error ? erro.message : String(erro) });
  }
};
