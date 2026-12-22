/**
 * Gera os casos compartilhados da criação musical (packages/converter-core/musica-casos) com
 * o "esperado" calculado pela referência em JS. Rode depois de mudar uma regra:
 *
 *   node scripts/musica-casos.mjs
 *
 * Os testes do C# e do Kotlin leem os mesmos arquivos e recalculam tudo.
 */

import { mkdirSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { novaFaixa, novoBarramento, novoProjetoMusical } from "../packages/converter-core/musica.mjs";
import { novoEfeito } from "../packages/converter-core/musica-dsp.mjs";
import { esperadoDoCasoMusical } from "../packages/converter-core/musica-casos.mjs";

const pasta = new URL("../packages/converter-core/musica-casos/", import.meta.url);
const T = 48000;

const midia = (id, quadros, canais = 1) => ({ id, nome: `${id}.wav`, formato: "wav", taxa: T, canais, quadros, bits: 32 });
const clipe = (id, midiaId, inicio, duracao, extra = {}) => ({ id, midia: midiaId, inicio, inicioNaMidia: 0, duracao, ganhoDb: 0, entradaSuave: 0, saidaSuave: 0, mudo: false, ...extra });
const faixa = (id, nome, i, extra = {}) => ({ ...novaFaixa(id, nome, i), ...extra });
const efeito = (tipo, id, extra = {}) => ({ ...novoEfeito(tipo, id), ...extra });

function base() {
  const p = novoProjetoMusical("caso", "Caso");
  p.midias = [midia("violao", T, 2), midia("baixo", T), midia("voz", T)];
  return p;
}

const casos = {};

casos["01-tres-faixas"] = (() => {
  const p = base();
  p.barramentos = [{ ...novoBarramento("bus-reverb", "Reverb"), efeitos: [efeito("reverberacao", "fx-rev", { mistura: 1 })] }];
  p.faixas = [
    faixa("faixa-violao", "Violão", 0, { pan: -40, clipes: [clipe("c1", "violao", 0, T)] }),
    faixa("faixa-baixo", "Baixo", 1, { ganhoDb: -3, ajusteDireitoDb: -6, clipes: [clipe("c2", "baixo", 4800, T - 4800)] }),
    faixa("faixa-voz", "Voz", 2, { pan: 25, envios: [{ barramento: "bus-reverb", nivelDb: -10, preFader: false }], clipes: [clipe("c3", "voz", 9600, T - 9600)] }),
  ];
  p.master.efeitos = [efeito("limitador", "fx-lim", { tetoDb: -1 })];
  return {
    descricao: "Violão, baixo e voz em tempos diferentes, com pan, ajuste L/R, envio ao reverb e limitador no master.",
    projeto: p,
    midias: { violao: { tipo: "seno", frequencia: 220, frequencia2: 330, amplitude: 0.4 }, baixo: { tipo: "seno", frequencia: 55, amplitude: 0.6 }, voz: { tipo: "ruido", semente: 7, amplitude: 0.3 } },
    renders: [{ inicio: 0, quadros: T, medir: true, wav: [16, 24, 32] }, { inicio: 0, quadros: 24000, somente: "faixa-voz" }],
  };
})();

casos["02-solo-e-mudo"] = (() => {
  const c = structuredClone(casos["01-tres-faixas"]);
  c.descricao = "Solo no violão e na voz, mas a voz também está muda: o mudo vence e só o violão toca.";
  c.projeto.faixas[0].solo = true;
  c.projeto.faixas[2].solo = true;
  c.projeto.faixas[2].mudo = true;
  c.renders = [{ inicio: 0, quadros: 12000 }];
  return c;
})();

casos["03-efeitos"] = (() => {
  const p = novoProjetoMusical("caso-efeitos", "Efeitos");
  const tipos = [
    ["passa-alta", { frequencia: 400 }],
    ["passa-baixa", { frequencia: 2000 }],
    ["equalizador", { gravesDb: 6, mediosDb: -4, mediosFrequencia: 800, mediosQ: 2, presencaDb: 3, agudosDb: -6 }],
    ["compressor", { limiarDb: -24, razao: 4, ataqueMs: 5, liberacaoMs: 80, joelhoDb: 6, ganhoDb: 6 }],
    ["porta", { limiarDb: -20, faixaDb: -40 }],
    ["limitador", { tetoDb: -6, liberacaoMs: 20 }],
    ["desesser", { frequencia: 5000, limiarDb: -40, reducaoMaxDb: 12 }],
    ["saturacao", { driveDb: 12, mistura: 0.8, saidaDb: -3 }],
    ["atraso", { tempoMs: 50, retorno: 0.5, mistura: 0.5 }],
    ["reverberacao", { tamanho: 0.8, amortecimento: 0.3, largura: 0.7, mistura: 0.4 }],
    ["coro", { taxaHz: 1.5, profundidadeMs: 4, mistura: 0.5 }],
    ["tremolo", { taxaHz: 8, profundidade: 0.7 }],
    ["largura", { largura: 1.6 }],
    ["ganho", { ganhoDb: -9 }],
  ];
  p.midias = [midia("ruido", 12000, 2), midia("pulsos", 12000)];
  p.faixas = tipos.map(([tipo, params], i) =>
    faixa(`faixa-${tipo}`, tipo, i, { efeitos: [efeito(tipo, `fx-${tipo}`, params)], clipes: [clipe(`c-${tipo}`, i % 2 ? "pulsos" : "ruido", 0, 12000)] }),
  );
  return {
    descricao: "Cada efeito do catálogo sozinho numa faixa, com ruído estéreo ou impulsos.",
    projeto: p,
    midias: { ruido: { tipo: "ruido", semente: 3, amplitude: 0.5 }, pulsos: { tipo: "impulsos", periodo: 2400, inicio: 10, amplitude: 0.9 } },
    renders: tipos.map(([tipo]) => ({ inicio: 0, quadros: 12000, somente: `faixa-${tipo}` })),
  };
})();

casos["04-automacao-e-rampas"] = (() => {
  const p = base();
  p.faixas = [
    faixa("faixa-violao", "Violão", 0, {
      automacao: { volume: [{ quadro: 0, valor: -24 }, { quadro: 24000, valor: 0 }, { quadro: 36000, valor: -6 }], pan: [{ quadro: 0, valor: -100 }, { quadro: 48000, valor: 100 }] },
      clipes: [clipe("c1", "violao", 0, T, { entradaSuave: 4800, saidaSuave: 9600, ganhoDb: -2 })],
    }),
    faixa("faixa-baixo", "Baixo", 1, { clipes: [clipe("c2", "baixo", 1000, 20000, { inicioNaMidia: 5000 }), clipe("c3", "baixo", 30000, 10000, { mudo: true })] }),
  ];
  return {
    descricao: "Automação de volume e pan, rampas de entrada/saída, ganho do clipe, início na mídia e clipe mudo.",
    projeto: p,
    midias: { violao: { tipo: "seno", frequencia: 440, amplitude: 0.5 }, baixo: { tipo: "ruido", semente: 11, amplitude: 0.4 } },
    renders: [{ inicio: 0, quadros: T }, { inicio: 20000, quadros: 7000 }],
  };
})();

casos["05-barramentos"] = (() => {
  const p = base();
  p.barramentos = [
    { ...novoBarramento("bus-vozes", "Vozes"), ganhoDb: -2, pan: 10, efeitos: [efeito("compressor", "fx-comp")] },
    { ...novoBarramento("bus-delay", "Delay"), efeitos: [efeito("atraso", "fx-delay", { tempoMs: 120, retorno: 0.4, mistura: 1 })] },
    { ...novoBarramento("bus-mudo", "Mudo"), mudo: true },
  ];
  p.faixas = [
    faixa("faixa-voz", "Voz", 0, { saida: "bus-vozes", envios: [{ barramento: "bus-delay", nivelDb: -6, preFader: true }, { barramento: "bus-mudo", nivelDb: 0, preFader: false }], ganhoDb: -12, clipes: [clipe("c1", "voz", 0, T)] }),
    faixa("faixa-baixo", "Baixo", 1, { envios: [{ barramento: "bus-delay", nivelDb: -3, preFader: false }], clipes: [clipe("c2", "baixo", 0, T)] }),
  ];
  return {
    descricao: "Saída para barramento, envio pré-fader (não segue o fader) e pós-fader, e barramento mudo.",
    projeto: p,
    midias: { voz: { tipo: "ruido", semente: 5, amplitude: 0.4 }, baixo: { tipo: "impulsos", periodo: 9000, amplitude: 0.8 } },
    renders: [{ inicio: 0, quadros: T }],
  };
})();

casos["06-metronomo-e-gravacao"] = (() => {
  const p = base();
  p.bpm = 93;
  p.compasso = [3, 4];
  p.contagem = 1;
  p.latencia = { entrada: 240, saida: 480, medida: true, ajuste: 12 };
  p.punch = { ligado: true, entrada: 96000, saida: 144000 };
  p.faixas = [faixa("faixa-violao", "Violão", 0, { clipes: [clipe("c1", "violao", 0, T)] })];
  return {
    descricao: "Metrônomo em 3/4 a 93 BPM, posições em compassos, contagem de um compasso, punch e latência compensada.",
    projeto: p,
    midias: { violao: { tipo: "seno", frequencia: 220, amplitude: 0.2 } },
    posicoes: [0, 1, 30967, 30968, 92903, 1000000],
    metronomo: { inicio: 0, fim: 200000 },
    gravacao: { cursor: 90000, quadroAlinhado: 50000, quadrosCapturados: 120000 },
    renders: [{ inicio: 0, quadros: 40000, metronomo: true }],
  };
})();

casos["07-master"] = (() => {
  const p = base();
  p.faixas = [faixa("faixa-violao", "Violão", 0, { ganhoDb: -12, clipes: [clipe("c1", "violao", 0, T)] }), faixa("faixa-voz", "Voz", 1, { ganhoDb: -18, clipes: [clipe("c2", "voz", 0, T)] })];
  p.master.efeitos = [efeito("equalizador", "fx-eq", { gravesDb: 2, agudosDb: 1.5 }), efeito("compressor", "fx-comp", { limiarDb: -20, razao: 2 })];
  return {
    descricao: "Masterização para streaming (−14 LUFS, teto −1 dBTP) e para podcast, com medidas antes e depois.",
    projeto: p,
    midias: { violao: { tipo: "seno", frequencia: 997, frequencia2: 1499, amplitude: 0.5 }, voz: { tipo: "ruido", semente: 9, amplitude: 0.5 } },
    renders: [{ inicio: 0, quadros: T, medir: true, master: "streaming" }, { inicio: 0, quadros: T, master: "podcast" }],
  };
})();

casos["08-problemas"] = (() => {
  const p = base();
  p.bpm = 400;
  p.taxa = 32000;
  p.faixas = [
    faixa("faixa-a", "A", 0, { pan: 150, saida: "bus-x", clipes: [clipe("c1", "nada", 0, 10), clipe("c2", "voz", 0, T * 2)] }),
    faixa("faixa-a", "A de novo", 1, { efeitos: [{ id: "fx-1", tipo: "flanger", ligado: true }, efeito("compressor", "fx-2", { razao: 50 })] }),
  ];
  return { descricao: "Projeto com erros: os três núcleos recusam com as mesmas mensagens.", projeto: p, midias: {} };
})();

casos["09-separacao"] = {
  descricao: "Matemática da separação (STFT, máscara de Wiener com extensão dos agudos, reconstrução) com um modelo falso determinístico, em 2 e 4 faixas.",
  separacao: { comprimento: 60000, modo: "4", gerador: { tipo: "ruido", semente: 21, amplitude: 0.5, canais: 2 } },
};
casos["10-separacao-2-faixas"] = {
  descricao: "Voz e instrumental com o mesmo modelo falso, entrada mono (duplicada nos dois canais).",
  separacao: { comprimento: 30000, modo: "2", gerador: { tipo: "seno", frequencia: 440, amplitude: 0.5, canais: 1 } },
};

casos["11-arquivo-e-latencia"] = {
  descricao: "Entradas permitidas e recusadas do .sltmusic (caminhos, bomba de compressão) e calibração de latência por pulsos.",
  arquivo: [
    [{ nome: "projeto.json", tamanho: 2000, comprimido: 800 }, { nome: "midias/voz-1.wav", tamanho: 4_000_000, comprimido: 3_000_000 }],
    [{ nome: "projeto.json", tamanho: 2000, comprimido: 800 }, { nome: "../fora.wav", tamanho: 10, comprimido: 10 }],
    [{ nome: "projeto.json", tamanho: 2000, comprimido: 800 }, { nome: "midias/a.wav", tamanho: 900_000_000, comprimido: 1_000_000 }],
    [{ nome: "midias/a.wav", tamanho: 10, comprimido: 10 }],
    [{ nome: "projeto.json", tamanho: 2000, comprimido: 800 }, { nome: "midias/a.exe", tamanho: 10, comprimido: 10 }],
  ],
  latencia: { quadros: 96000, atraso: 1873, pulsos: [4800, 28800, 52800, 76800], taxa: 48000 },
};

casos["12-reducao-de-ruido"] = {
  descricao: "Redução de ruído offline (porta espectral) num seno com ruído.",
  reducaoDeRuido: { comprimento: 48000, gerador: { tipo: "ruido", semente: 2, amplitude: 0.05, canais: 2 } },
};

casos["13-pico-real"] = (() => {
  const p = novoProjetoMusical("caso-pico-real", "Pico real");
  p.midias = [midia("agudo", T, 2)];
  p.faixas = [faixa("faixa-agudo", "Agudo", 0, { clipes: [clipe("c1", "agudo", 0, T)] })];
  return {
    descricao: "Seno perto de fs/4: o pico entre amostras passa do teto; o master desce a mistura até o pico real caber.",
    projeto: p,
    midias: { agudo: { tipo: "seno", frequencia: 11997, frequencia2: 11993, amplitude: 0.95 } },
    renders: [{ inicio: 0, quadros: T, medir: true, master: "sem-alvo" }, { inicio: 0, quadros: T, master: "video" }],
  };
})();

mkdirSync(pasta, { recursive: true });
for (const nome of readdirSync(pasta)) rmSync(new URL(nome, pasta));
for (const [nome, caso] of Object.entries(casos)) {
  const completo = { ...caso, esperado: esperadoDoCasoMusical(caso) };
  writeFileSync(new URL(`${nome}.json`, pasta), `${JSON.stringify(completo, null, 2)}\n`);
  console.log(nome, Object.keys(completo.esperado).join(", "));
}
