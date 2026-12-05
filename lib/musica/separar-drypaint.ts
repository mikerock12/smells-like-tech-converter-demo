import type { carregarNucleoNativo } from "@/packages/converter-core/nativo.mjs";

type Stft = Awaited<ReturnType<typeof carregarNucleoNativo>>["criarStftComplexa"];
type Config = { frames: number; heads: number; context: number; transition: number };

export async function separarDryPaint(
  pai: Float32Array[], guia: Float32Array[] | undefined, criarStft: Stft, config: Config,
  inferir: (pcm: Float32Array) => Promise<Float32Array>, progresso: (f: number) => void,
) {
  const hop = 441;
  const bloco = (config.frames - 1) * hop;
  const contexto = config.context * hop;
  const transicao = config.transition * hop;
  const util = bloco - 2 * contexto;
  const passo = util - transicao;
  const n = pai[0].length;
  const pcm = [new Float32Array(bloco), new Float32Array(bloco)];
  const principal = [new Float32Array(n), new Float32Array(n)];
  const segunda = [new Float32Array(n), new Float32Array(n)];
  const stft = criarStft(2048, hop, bloco);
  const periodo = Math.max(1, 2 * (n - 1));
  const refletir = (i: number) => {
    const j = Math.abs(i) % periodo;
    return j < n ? j : periodo - j;
  };
  try {
    for (let inicio = 0; inicio < n; inicio += passo) {
      for (let i = 0; i < bloco; i++) {
        const j = refletir(inicio - contexto + i);
        for (let c = 0; c < 2; c++) pcm[c][i] = pai[c][j];
      }
      const espectro = stft.analisar(pcm[0], pcm[1]);
      const mascaras = await inferir(espectro);
      if (mascaras.length !== espectro.length * config.heads || mascaras.some((v) => !Number.isFinite(v)))
        throw new Error("O Dry Paint retornou máscaras inválidas.");
      let primeiro = stft.sintetizar(mascaras.subarray(0, espectro.length), true).map((c) => c.slice());
      if (guia) {
        let outro = stft.sintetizar(mascaras.subarray(espectro.length), true);
        let afinidade = 0;
        for (let i = 0; i < bloco; i++) {
          const j = refletir(inicio - contexto + i);
          for (let c = 0; c < 2; c++) afinidade += (primeiro[c][i] - outro[c][i]) * guia[c][j];
        }
        if (afinidade < 0) [primeiro, outro] = [outro, primeiro];
        for (let c = 0; c < 2; c++)
          for (let i = 0; i < bloco; i++) primeiro[c][i] += (pcm[c][i] - primeiro[c][i] - outro[c][i]) / 2;
      }
      const count = Math.min(util, n - inicio);
      const ultima = inicio + count >= n;
      for (let i = 0; i < count; i++) {
        const entrada = inicio && i < transicao ? i / (transicao - 1) : 1;
        const saida = !ultima && i >= passo ? (util - 1 - i) / (transicao - 1) : 1;
        for (let c = 0; c < 2; c++) principal[c][inicio + i] += primeiro[c][contexto + i] * Math.min(entrada, saida);
      }
      progresso((inicio + count) / n);
      if (ultima) break;
    }
    for (let c = 0; c < 2; c++)
      for (let i = 0; i < n; i++) segunda[c][i] = pai[c][i] - principal[c][i];
    return [principal, segunda];
  } finally { stft.fechar(); }
}
