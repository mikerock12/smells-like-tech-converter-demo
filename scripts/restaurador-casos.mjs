/**
 * Gera packages/converter-core/restaurador-casos.json: diagnósticos sintéticos (como o núcleo
 * nativo mede) e opções, com o plano esperado pela referência em JS. O C# e o Kotlin leem o
 * mesmo arquivo e precisam chegar aos mesmos parâmetros.
 *
 *   node scripts/restaurador-casos.mjs
 */
import { writeFileSync } from "node:fs";

import { CURVA_ALVO, TERCOS, planejarRestauracao } from "../packages/converter-core/restaurador.mjs";

const base = { duracao: 180, picoDb: -0.8, rmsDb: -16, cristaDb: 15.2, dc: 0, recorte: 0, pisoDeRuidoDb: -75, zumbidoHz: 50, zumbidoDb: 2, bandaHz: 20000, estalosPorMinuto: 0, correlacao: 0.8, silencio: 0.02, agudosDb: -25, dinamicaDb: 18, taxa: 44100, planuraDoRuido: 0.2 };
// Diagnósticos reais do núcleo (ABI 1.3): show esmagado (The Muffs ao vivo, MP3 do YouTube), a
// mixagem limpa da bancada e a mesma mixagem esmagada de propósito (laboratorio/restaurador/simular.py).
const muffs = {"duracao":153.216,"picoDb":3.9483,"rmsDb":-4.3707,"cristaDb":8.319,"dc":0.0001,"recorte":0,"pisoDeRuidoDb":-5.25,"zumbidoHz":60,"zumbidoDb":4.8421,"bandaHz":20158.7363,"estalosPorMinuto":0.3916,"correlacao":0.9808,"silencio":0.0008,"agudosDb":-26.8178,"dinamicaDb":1.5,"taxa":48000,"planuraDoRuido":0,"limiteDb":0.25,"pertoDoLimite":0.3317,"oitava31":-21.9057,"oitava63":-11.4032,"oitava125":-2.3043,"oitava250":-0.0616,"oitava500":4.0167,"oitava1k":0,"oitava2k":-3.7451,"oitava4k":-7.6376,"oitava8k":-12.863,"oitava16k":-20.6667};
const esmagadaSimulada = {"duracao":15,"picoDb":0.2722,"rmsDb":-12.7181,"cristaDb":12.9903,"dc":0.0006,"recorte":0,"pisoDeRuidoDb":-16.75,"zumbidoHz":60,"zumbidoDb":7.1342,"bandaHz":20158.7363,"estalosPorMinuto":8,"correlacao":0.778,"silencio":0,"agudosDb":-26.1949,"dinamicaDb":8,"taxa":44100,"planuraDoRuido":0.0221,"limiteDb":-1.85,"pertoDoLimite":0.0243,"oitava31":4.057,"oitava63":6.9899,"oitava125":9.2965,"oitava250":7.4804,"oitava500":3.7157,"oitava1k":0,"oitava2k":1.6842,"oitava4k":-2.7262,"oitava8k":-7.0677,"oitava16k":-60};
const mixagemLimpa = {"duracao":15,"picoDb":-1,"rmsDb":-22.7436,"cristaDb":21.7436,"dc":0.0002,"recorte":0,"pisoDeRuidoDb":-30.25,"zumbidoHz":60,"zumbidoDb":6.3456,"bandaHz":22050,"estalosPorMinuto":0,"correlacao":0.8862,"silencio":0,"agudosDb":-27.1586,"dinamicaDb":14,"taxa":44100,"planuraDoRuido":0.0075,"limiteDb":-8.25,"pertoDoLimite":0.0124,"oitava31":8.6147,"oitava63":10.906,"oitava125":12.827,"oitava250":8.2022,"oitava500":3.7034,"oitava1k":0,"oitava2k":1.5591,"oitava4k":-2.0649,"oitava8k":-5.6965,"oitava16k":-60};
// Os três estragos do teste externo (laboratorio/restaurador/estragos.py), diagnosticados pelo núcleo 1.4.
const mp324k = {"duracao":15,"picoDb":-2.2496,"rmsDb":-23.1869,"cristaDb":20.9373,"dc":0.0003,"recorte":0,"pisoDeRuidoDb":-30.75,"zumbidoHz":50,"zumbidoDb":5,"bandaHz":4489.8481,"estalosPorMinuto":0,"correlacao":0.8877,"silencio":0,"agudosDb":-100.3997,"dinamicaDb":14,"taxa":44100,"planuraDoRuido":0,"limiteDb":-8.65,"pertoDoLimite":0.0124,"oitava31":8.3527,"oitava63":10.681,"oitava125":12.5476,"oitava250":7.946,"oitava500":3.5344,"oitava1k":0,"oitava2k":1.4575,"oitava4k":-5.5699,"oitava8k":-87.7284,"oitava16k":-84.1928,"estabilidade4k":-35,"estabilidade8k":-3.25,"estabilidade12k":-3.25};
const showCelular = {"duracao":15,"picoDb":-0.3024,"rmsDb":-14.1104,"cristaDb":13.808,"dc":0.0019,"recorte":0,"pisoDeRuidoDb":-19.25,"zumbidoHz":50,"zumbidoDb":5,"bandaHz":17959.3926,"estalosPorMinuto":0,"correlacao":0.8598,"silencio":0,"agudosDb":-27.6981,"dinamicaDb":10,"taxa":44100,"planuraDoRuido":0.0342,"limiteDb":-2.55,"pertoDoLimite":0.0235,"oitava31":8.6559,"oitava63":9.7876,"oitava125":12.2212,"oitava250":7.7693,"oitava500":3.7863,"oitava1k":0,"oitava2k":1.8904,"oitava4k":-1.8621,"oitava8k":-5.6152,"oitava16k":-12.714,"estabilidade4k":-6.75,"estabilidade8k":-7.5,"estabilidade12k":-8.25};
const antigoChiado = {"duracao":15,"picoDb":-0.9149,"rmsDb":-22.239,"cristaDb":21.3241,"dc":0.0002,"recorte":0,"pisoDeRuidoDb":-30.75,"zumbidoHz":50,"zumbidoDb":5,"bandaHz":22050,"estalosPorMinuto":0,"correlacao":1,"silencio":0,"agudosDb":-34.433,"dinamicaDb":15,"taxa":44100,"planuraDoRuido":0.1494,"limiteDb":-7.45,"pertoDoLimite":0.0121,"oitava31":8.6118,"oitava63":10.9034,"oitava125":12.824,"oitava250":8.2002,"oitava500":3.7033,"oitava1k":0,"oitava2k":1.5629,"oitava4k":-2.041,"oitava8k":-7.1333,"oitava16k":-17.9659,"estabilidade4k":-8.5,"estabilidade8k":-2.25,"estabilidade12k":-0.5};
/** Medição da ABI 1.5 (slt_audio_measure) com os terços na curva-alvo mais `desvio` (dB por terço). */
const medida = (extra = {}, desvio = () => 0) => ({ lufs: -16, picoVerdadeiroDb: -0.6, overs: 0, bandaHz: 20000, quedaNaBordaDb: 6, zumbidoHz: 60, zumbidoDb: 2, plateia: 0.1,
  ...Object.fromEntries(TERCOS.map((f, i) => [`terco${f}`, Math.round((CURVA_ALVO[i] + desvio(f)) * 100) / 100])), ...extra });
const mp3Parede = medida({ bandaHz: 15500, quedaNaBordaDb: 38, lufs: -11 }, (f) => (f > 15500 ? -40 : 0));
const showPlateia = medida({ plateia: 0.72, lufs: -12.5, bandaHz: 16000, quedaNaBordaDb: 9 }, (f) => (f < 200 ? -6 : f > 4000 ? -5 : 2));
const fitaRampa = medida({ bandaHz: 9500, quedaNaBordaDb: 8, zumbidoHz: 60, zumbidoDb: 14, lufs: -21 }, (f) => (f > 6000 ? -12 : 0));
const limpaMedida = medida();
const brilhante = medida({}, (f) => (f > 3000 ? 14 : 0));
const entradas = [
  { nome: "gravação boa: nada muda", d: base, opcoes: { perfil: "auto" } },
  { nome: "fita com zumbido, chiado e estalos", d: { ...base, zumbidoHz: 60, zumbidoDb: 18, pisoDeRuidoDb: -48, planuraDoRuido: 0.7, estalosPorMinuto: 30, dc: 0.01 }, opcoes: { perfil: "archive", intensidade: 50 } },
  { nome: "show com recorte e ruído, plateia preservada", d: { ...base, picoDb: -0.05, recorte: 0.004, pisoDeRuidoDb: -50, planuraDoRuido: 0.55 }, opcoes: { perfil: "live", intensidade: 60, preservarAmbiencia: 90 } },
  { nome: "mp3 com banda cortada", d: { ...base, bandaHz: 15500 }, opcoes: { perfil: "lossy", intensidade: 35 } },
  { nome: "automático em intensidade zero", d: { ...base, zumbidoDb: 25 }, opcoes: { perfil: "auto", intensidade: 0 } },
  { nome: "manual com etapas escolhidas", d: { ...base, zumbidoHz: 60 }, opcoes: { perfil: "manual", etapas: { zumbido: 80, ruido: 40, brilho: -50, grave: 50, recorte: 30 } } },
  { nome: "mp3 com a IA ligada (Apollo)", d: { ...base, bandaHz: 15500 }, opcoes: { perfil: "lossy", intensidade: 35, ia: true } },
  { nome: "automático com IA e banda cheia: sem Apollo", d: base, opcoes: { perfil: "auto", ia: true } },
  { nome: "avançado dosando o Apollo", d: base, opcoes: { perfil: "manual", etapas: { compressao: 60 } } },
  { nome: "show esmagado por limitador (ao vivo)", d: muffs, opcoes: { perfil: "live", intensidade: 35 } },
  { nome: "show esmagado no automático", d: muffs, opcoes: { perfil: "auto", intensidade: 35 } },
  { nome: "mixagem esmagada de propósito", d: esmagadaSimulada, opcoes: { perfil: "auto", intensidade: 60 } },
  { nome: "mixagem limpa: nada muda", d: mixagemLimpa, opcoes: { perfil: "auto", intensidade: 35 } },
  { nome: "avançado com ataque e equilíbrio tonal", d: muffs, opcoes: { perfil: "manual", etapas: { transientes: 70, timbre: 50 } } },
  { nome: "antigo com chiado no perfil fita", d: antigoChiado, opcoes: { perfil: "archive", intensidade: 35 } },
  { nome: "antigo com chiado no automático, intensidade alta", d: antigoChiado, opcoes: { perfil: "auto", intensidade: 80 } },
  { nome: "show de celular com ruído", d: showCelular, opcoes: { perfil: "live", intensidade: 35 } },
  { nome: "apollo ligado no show sem corte de compressão não roda (item 11)", d: showCelular, opcoes: { perfil: "live", intensidade: 35, ia: true } },
  { nome: "mp3 de 24 kbps com o apollo ligado", d: mp324k, opcoes: { perfil: "lossy", intensidade: 0, ia: true } },
  { nome: "avançado com o apollo ligado sem dosar", d: mp324k, opcoes: { perfil: "manual", ia: true, etapas: { ruido: 50 } } },
  // v4: com a medição da ABI 1.5.
  { nome: "v4: mixagem limpa medida, nada muda", d: base, medida: limpaMedida, opcoes: { perfil: "auto" } },
  { nome: "v4: parede de codec no automático vira perfil MP3", d: { ...base, bandaHz: 15500 }, medida: mp3Parede, opcoes: { perfil: "auto", intensidade: 50, ia: true } },
  { nome: "v4: plateia no automático vira perfil show", d: { ...base, pisoDeRuidoDb: -45, planuraDoRuido: 0.5 }, medida: showPlateia, opcoes: { perfil: "auto", intensidade: 35 } },
  { nome: "v4: fita em rampa com IA: sem Apollo, com exciter", d: { ...base, zumbidoHz: 60, zumbidoDb: 9, bandaHz: 9500, estalosPorMinuto: 25 }, medida: fitaRampa, opcoes: { perfil: "archive", intensidade: 50, ia: true } },
  { nome: "v4: zumbido do detector novo no automático", d: { ...base, zumbidoHz: 50, zumbidoDb: 4 }, medida: { ...limpaMedida, zumbidoHz: 60, zumbidoDb: 13 }, opcoes: { perfil: "auto", intensidade: 35 } },
  { nome: "v4: manter o volume da entrada", d: base, medida: brilhante, opcoes: { perfil: "auto", intensidade: 60, manterVolume: true } },
  { nome: "v4: avançado com estalos sem detecção", d: base, medida: limpaMedida, opcoes: { perfil: "manual", etapas: { estalos: 80, timbre: 40 } } },
  { nome: "v4: avançado com Apollo em microfone avisa", d: { ...base, bandaHz: 9500 }, medida: fitaRampa, opcoes: { perfil: "manual", etapas: { compressao: 100 } } },
  { nome: "v4: chiado medido em 4–8 kHz com banda curta", d: { ...base, bandaHz: 9000, estabilidade4k: -2, estabilidade8k: -40, estabilidade12k: -40 }, medida: { ...fitaRampa, bandaHz: 9000, zumbidoDb: 2 }, opcoes: { perfil: "archive", intensidade: 35 } },
  { nome: "v4: picos acima de 0 dBFS", d: { ...base, picoDb: 1.2 }, medida: { ...brilhante, overs: 420, picoVerdadeiroDb: 1.8 }, opcoes: { perfil: "auto", intensidade: 35 } },
  { nome: "opções inválidas voltam ao padrão", d: { ...base, estalosPorMinuto: 60 }, opcoes: { perfil: "xyz", intensidade: 500, etapas: { ruido: 900 } } },
];
const casos = entradas.map((e) => {
  const plano = planejarRestauracao(e.d, e.opcoes, e.medida ?? null);
  return { nome: e.nome, diagnostico: e.d, medida: e.medida ?? null, opcoes: e.opcoes, esperado: { perfil: plano.perfil, perfilAplicado: plano.perfilAplicado, etapas: plano.etapas.map((x) => x.id), parametros: plano.parametros,
    reparo: plano.reparo, cadeia: plano.cadeia, ia: plano.ia, avisos: plano.avisos, semMudanca: plano.semMudanca, recomendacoes: plano.avaliacao.recomendacoes } };
});
writeFileSync(new URL("../packages/converter-core/restaurador-casos.json", import.meta.url), `${JSON.stringify(casos, null, 2)}\n`);
console.log(`${casos.length} casos do restaurador`);
