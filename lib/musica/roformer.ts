import { folhasRoFormer, ROFORMER_LEGADO } from "@/packages/converter-core/roformer-manifesto.mjs";

export async function separarRoFormer(
  canais: Float32Array[], nucleo: { criarStftComplexa: (janela: number, passo: number, comprimento: number) => {
    analisar: (e: Float32Array, d: Float32Array) => Float32Array;
    sintetizar: (mascara: Float32Array, zerarDc: boolean) => Float32Array[];
    reconciliarRock: (mascaras: Float32Array, intensidade: number) => void;
    sintetizarCabeca: (indice: number, zerarDc: boolean) => Float32Array[];
    fechar: () => void;
  } }, executar: (espectro: Float32Array) => Promise<{ dados: Float32Array; liberar: () => void }>, progresso: (f: number) => void,
  manifesto = ROFORMER_LEGADO, intensidade = 2, dividirVoz = true,
) {
  const { windowSamples: bloco, fft, hop, overlap, zeroDc } = manifesto.stft;
  const passo = bloco * (1 - overlap);
  const transicao = Math.floor(bloco / 10);
  const rock = manifesto.profile !== "6";
  const comprimento = canais[0].length;
  if (!comprimento || canais.length > 2 || canais.some((c) => c.length !== comprimento)) throw new Error("Bloco de áudio inválido.");
  const margem = Math.min(passo, comprimento - 1);
  const fim = comprimento + margem;
  const faixas = folhasRoFormer(manifesto, dividirVoz).map((f) => ({ ...f, canais: [new Float32Array(comprimento), new Float32Array(comprimento)] }));
  const pesos = new Float32Array(comprimento);
  const pesosDoBloco = new Float32Array(bloco);
  const pcm = [new Float32Array(bloco), new Float32Array(bloco)];
  const stft = nucleo.criarStftComplexa(fft, hop, bloco);
  try {
    for (let inicio = -margem; inicio < comprimento; inicio += passo) {
      const validos = Math.min(bloco, fim - inicio);
      for (let i = 0; i < validos; i++) {
        let pos = Math.abs(inicio + i);
        if (pos >= comprimento) pos = 2 * (comprimento - 1) - pos;
        pcm[0][i] = canais[0][pos];
        pcm[1][i] = (canais[1] ?? canais[0])[pos];
      }
      for (const canal of pcm) {
        if (validos > bloco - validos) {
          for (let i = validos; i < bloco; i++) canal[i] = canal[2 * (validos - 1) - i];
        } else canal.fill(0, validos);
      }
      const primeiro = Math.max(0, -inicio);
      const ultimo = Math.min(validos, comprimento - inicio);
      for (let i = primeiro; i < ultimo; i++) {
        const entrada = inicio > -margem ? i / (transicao - 1) : 1;
        const saida = inicio + validos < fim ? (bloco - 1 - i) / (transicao - 1) : 1;
        pesosDoBloco[i] = Math.min(1, entrada, saida);
        pesos[inicio + i] += pesosDoBloco[i];
      }
      const espectro = stft.analisar(pcm[0], pcm[1]);
      const { dados: mascaras, liberar } = await executar(espectro);
      try {
        if (mascaras.length !== manifesto.heads.length * espectro.length) throw new Error("O formato de saída do RoFormer não confere.");
        if (rock) stft.reconciliarRock(mascaras, intensidade);
        for (const { indice, canais } of faixas) {
          if (indice < 0) continue;
          const pronto = rock ? stft.sintetizarCabeca(indice, zeroDc)
            : stft.sintetizar(mascaras.subarray(indice * espectro.length, (indice + 1) * espectro.length), zeroDc);
          for (let c = 0; c < 2; c++) {
            for (let i = primeiro; i < ultimo; i++) canais[c][inicio + i] += pronto[c][i] * pesosDoBloco[i];
          }
        }
      } finally { liberar(); }
      progresso(Math.max(0, Math.min(1, (inicio + passo) / comprimento)));
    }
    for (let c = 0; c < 2; c++) for (let i = 0; i < comprimento; i++) {
      let residuo = (canais[c] ?? canais[0])[i];
      for (let f = 0; f < faixas.length - 1; f++) {
        const valor = faixas[f].canais[c][i] / pesos[i];
        if (!Number.isFinite(valor)) throw new Error("O RoFormer devolveu uma amostra inválida.");
        faixas[f].canais[c][i] = valor;
        residuo -= faixas[f].canais[c][i];
      }
      faixas.at(-1)!.canais[c][i] = residuo;
    }
    return faixas.map(({ id, rotulo, canais }) => ({ id, rotulo, canais }));
  } finally { stft.fechar(); }
}
