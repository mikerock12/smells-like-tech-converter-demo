/**
 * "Mesmo volume nas músicas de uma pasta" e o lote por pasta: as regras comuns.
 *
 * As contas são as mesmas do aplicativo Windows (LoudnessPlan.cs e BatchFolder.cs) e do
 * Android (VolumeIgual.kt): mede em LUFS (EBU R128), aplica um ganho só na música inteira e
 * segura os picos que passariam do teto. Os casos ficam em volume-igual-casos.json, conferidos
 * pelos três. O navegador não tem o FFmpeg: aqui também estão a medição e o limitador dele.
 */

import { fasesDoPicoReal, loudnessIntegrado, picos } from "./musica-master.mjs";

export const GANHO_MAXIMO = 20;
/** Quantas vezes o volume é conferido quando o limitador age. */
const MEDIDAS_COM_LIMITADOR = 3;
/** Pico real máximo depois do ganho, em dBTP. */
export const TETO = -1;
export const ALVOS = [
  { lufs: -11, rotulo: "Alto (−11 LUFS), para festa e carro" },
  { lufs: -14, rotulo: "Padrão dos aplicativos de música (−14 LUFS)" },
  { lufs: -16, rotulo: "Suave (−16 LUFS), para fones e fala" },
  { lufs: -18, rotulo: "Baixo (−18 LUFS), para músicas com muita variação" },
];
export const ALVO_PADRAO = -14;
export const SUFIXO_DO_MESMO_VOLUME = " - mesmo volume";
export const MAXIMO_DE_ARQUIVOS = 5000;
/** Formatos gravados no próprio formato; os outros (WMA, AIFF, AMR) saem em M4A. */
export const FORMATOS_GRAVADOS = ["mp3", "wav", "flac", "aac", "m4a", "ogg", "opus"];
const BITRATES = [128, 160, 192, 256, 320];

export function alvoValido(valor) {
  const alvo = Number(valor);
  return ALVOS.some((a) => a.lufs === alvo) ? alvo : ALVO_PADRAO;
}

export const ganhoParaOAlvo = (lufs, alvo) => Math.min(GANHO_MAXIMO, alvo - lufs);
export const precisaSegurar = (ganho, pico) => pico + ganho > TETO;

/**
 * O ganho que falta depois de medir com o limitador. Ele come parte de cada dB acima do teto; a parte que
 * rendeu até aqui diz quanto pedir a mais (no máximo o triplo do que falta), ou a menos, se passou do alvo.
 */
export function completarGanho(ganho, lufs, pico, depois, alvo) {
  const acimaDoTeto = Math.max(ganho - (TETO - pico), 0.01);
  const rendeu = Math.min(1, Math.max(1 / 3, 1 - (lufs + ganho - depois) / acimaDoTeto));
  return Math.min(GANHO_MAXIMO, ganho + (alvo - depois) / rendeu);
}

/** O filtro do FFmpeg para o ganho, com o limitador só quando os picos passariam do teto. */
export function filtroDoVolume(ganho, pico, taxa) {
  const volume = `volume=${ganho.toFixed(2)}dB`;
  if (!precisaSegurar(ganho, pico)) return volume;
  return `${volume},aresample=176400,alimiter=limit=${Math.pow(10, TETO / 20).toFixed(4)}:attack=5:release=80:level=disabled:latency=1,aresample=${taxa}`;
}

/** O resumo do loudnorm: volume e pico real. Nulo no silêncio; sem relatório, erro. */
export function lerRelatorio(log) {
  const achados = String(log).match(/\{[^{}]*"input_i"[^{}]*\}/g);
  if (!achados) throw new Error("O volume desta música não pôde ser medido.");
  const relatorio = JSON.parse(achados[achados.length - 1]);
  const numero = (nome) => (Number.isFinite(Number.parseFloat(relatorio[nome])) ? Number.parseFloat(relatorio[nome]) : -Infinity);
  const lufs = numero("input_i");
  return lufs > -70 ? { lufs, pico: numero("input_tp") } : null;
}

export function extensaoDoVolume(formato, extensao) {
  if (formato && formato !== "original") return formato;
  const propria = String(extensao).replace(/^\./, "").toLowerCase();
  return FORMATOS_GRAVADOS.includes(propria) ? propria : "m4a";
}

/** Um degrau acima da taxa do original, para a nova gravação não perder qualidade. */
export function taxaDeBits(origemKbps) {
  const origem = origemKbps > 0 ? origemKbps : 256;
  return BITRATES.find((b) => b >= origem * 1.15) ?? 320;
}

/* ------------------------------------------------------------------ pasta */

const partes = (caminho) => String(caminho).split(/[\\/]+/).filter(Boolean);

/** Arquivo escondido, ou resultado de uma rodada anterior do volume: fica de fora. `dentro` é relativo à pasta escolhida. */
export function ficaDeFora(dentro) {
  const p = partes(dentro);
  return p.some((parte) => parte.startsWith(".")) || p.slice(0, -1).some((parte) => parte.toLowerCase().endsWith(SUFIXO_DO_MESMO_VOLUME));
}

/** A pasta do arquivo na saída: o nome da pasta escolhida (com o sufixo) e as subpastas dela. */
export function lugarNaSaida(pasta, dentro, mesmoVolume) {
  const topo = (partes(pasta).pop() || "Músicas") + (mesmoVolume ? SUFIXO_DO_MESMO_VOLUME : "");
  return [topo, ...partes(dentro).slice(0, -1)].join("/");
}

/* ------------------------------------------------------------------ navegador */

const VAZIO = new Float32Array(0);

/** Só o volume. Uma música mono soa nas duas caixas, e é assim que ela é medida. */
const volumeDe = (canais, taxa) => loudnessIntegrado(canais[0] ?? VAZIO, canais[1] ?? canais[0] ?? VAZIO, taxa);

export function medirVolume(canais, taxa) {
  const esq = canais[0] ?? VAZIO;
  const dir = canais[1] ?? esq;
  const lufs = volumeDe(canais, taxa);
  return Number.isFinite(lufs) ? { lufs, pico: picos(esq, dir).realDb } : null;
}

/**
 * Segura os picos reais no teto, no próprio buffer: 5 ms de antecipação, para o ganho já estar
 * embaixo quando o pico chega, e 80 ms para voltar. Os canais recebem sempre o mesmo ganho.
 */
export function segurarPicos(canais, taxa, tetoDb = TETO) {
  const n = canais[0].length;
  const teto = Math.pow(10, tetoDb / 20);
  const fases = fasesDoPicoReal();
  // O ganho que cada amostra pede, pelo pico entre ela e a vizinha.
  const pedido = new Float32Array(n).fill(1);
  let segura = false;
  for (const canal of canais) {
    for (let i = 0; i < n; i += 1) {
      let pico = Math.abs(canal[i]);
      // Longe do teto, o pico entre as amostras também não passa: não vale a conta.
      if (pico > teto * 0.4) {
        for (let f = 1; f < 4; f += 1) {
          const c = fases[f];
          let soma = 0;
          for (let k = 0; k < 12; k += 1) {
            const j = i + k - 5;
            if (j >= 0 && j < n) soma += canal[j] * c[k];
          }
          pico = Math.max(pico, Math.abs(soma));
        }
      }
      if (pico > teto) {
        const ganho = teto / pico;
        segura = true;
        // O pico entre i e i + 1 pede o ganho nas duas.
        if (ganho < pedido[i]) pedido[i] = ganho;
        if (i + 1 < n && ganho < pedido[i + 1]) pedido[i + 1] = ganho;
      }
    }
  }
  if (!segura) return false;

  const janela = Math.max(1, Math.round(taxa * 0.005));
  const volta = Math.exp(-1 / (taxa * 0.08));
  // Menor ganho dos próximos 5 ms (fila monótona), soltura suave e média de 5 ms.
  const fila = new Int32Array(janela + 1);
  let inicio = 0;
  let tamanho = 0;
  const media = new Float32Array(janela).fill(1);
  let soma = janela;
  let solto = 1;
  let proximo = 0;
  for (let i = -janela + 1; i < n; i += 1) {
    for (; proximo <= Math.min(n - 1, i + janela - 1); proximo += 1) {
      while (tamanho > 0 && pedido[fila[(inicio + tamanho - 1) % fila.length]] >= pedido[proximo]) tamanho -= 1;
      fila[(inicio + tamanho) % fila.length] = proximo;
      tamanho += 1;
    }
    while (tamanho > 0 && fila[inicio] < i) {
      inicio = (inicio + 1) % fila.length;
      tamanho -= 1;
    }
    const menor = tamanho > 0 ? pedido[fila[inicio]] : 1;
    solto = menor < solto ? menor : volta * solto + (1 - volta) * menor;
    const casa = (i + janela * 2) % janela;
    soma += solto - media[casa];
    media[casa] = solto;
    if (i < 0) continue;
    const ganho = Math.min(1, soma / janela);
    for (const canal of canais) canal[i] *= ganho;
  }
  return true;
}

function multiplicar(canais, ganhoDb) {
  const g = Math.pow(10, ganhoDb / 20);
  for (const canal of canais) for (let i = 0; i < canal.length; i += 1) canal[i] *= g;
}

/**
 * Deixa a música no alvo, no próprio buffer. Quando os picos são segurados, mede de novo e
 * completa o que o limitador tirou, como no Windows. Devolve o volume de antes e de depois
 * (nulo no silêncio, que sai como entrou).
 */
export function igualarVolume(canais, taxa, alvo, aoAvancar = () => {}) {
  const antes = medirVolume(canais, taxa);
  aoAvancar(0.4);
  if (!antes) return null;
  const ganho = ganhoParaOAlvo(antes.lufs, alvo);
  if (!precisaSegurar(ganho, antes.pico)) {
    multiplicar(canais, ganho);
    return { antes: antes.lufs, depois: antes.lufs + ganho, segurou: false };
  }
  // O limitador tira um pouco do volume: confere e completa. Numa música só de batidas secas, uma vez não basta.
  const originais = canais.map((canal) => canal.slice());
  let usado = ganho;
  for (let volta = 1; ; volta += 1) {
    multiplicar(canais, usado);
    segurarPicos(canais, taxa);
    const depois = volumeDe(canais, taxa);
    aoAvancar(Math.min(0.95, 0.4 + volta * 0.2));
    const completo = completarGanho(usado, antes.lufs, antes.pico, depois, alvo);
    if (volta === MEDIDAS_COM_LIMITADOR || Math.abs(completo - usado) < 0.1) return { antes: antes.lufs, depois, segurou: true };
    canais.forEach((canal, i) => canal.set(originais[i]));
    usado = completo;
  }
}
