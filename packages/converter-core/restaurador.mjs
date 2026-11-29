/**
 * Restaurar áudio com IA (experimental): o diagnóstico vira etapas e parâmetros.
 *
 * Versão 4 (PLANO-RESTAURADOR.md, seções 4 e 6): cadeia por perfil, em ordem fixa, e cada
 * etapa só liga se o diagnóstico pedir:
 *
 *   [estalos, transientes, brilho: reparo em fluxo] → DC/passa-altas 30 Hz → zumbido →
 *   recorte → ruído → [Apollo] → autoEQ para a curva-alvo → [exciter] → loudness e teto.
 *
 * As medidas vêm do núcleo nativo, igual nos três clientes: o diagnóstico de sempre
 * (slt_audio_analyzer_*) e a medição da ABI 1.5 (slt_audio_measure: BS.1770, pico verdadeiro,
 * banda, "parede × rampa", zumbido por Welch, plateia e terços de oitava). A cadeia roda em
 * slt_audio_chain_pre (antes do Apollo) e slt_audio_chain_post (depois). Estas regras só
 * decidem. São conservadoras por desenho: o que a gravação perdeu não volta com filtro, e o
 * Apollo (JusperLee/Apollo, CC BY-SA 4.0, convertido para ONNX e baixado sob demanda) só
 * roda com a opção "ia", e fora do perfil MP3 só quando os agudos param "em parede"
 * (compressão), nunca em microfone ou fita, que descem "em rampa".
 *
 * Espelhos: Core/Music/AudioRestoration.cs (Windows/plugin) e musica/RestauradorDeAudio.kt
 * (Android), conferidos pelos casos em restaurador-casos.json.
 */

export const VERSAO_DO_RESTAURADOR = 4;

/** As oitavas do diagnóstico (Hz) e os nomes dos campos/parâmetros do reparo em fluxo. */
export const OITAVAS = [31.5, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
const SUFIXOS = ["31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"];
/** Referência por oitava ÷ 1 kHz: só para quando não há a medição por terço (cliente antigo). */
export const REFERENCIA_TONAL = [3, 5, 4.5, 2.5, 1, 0, -2, -4.5, -7.5, -13];

/** Terços de oitava da medição e a curva-alvo (restaurador-curva.json; a mesma do núcleo). */
export const TERCOS = [63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000];
export const CURVA_ALVO = [13.3, 14.5, 8.5, 11.6, 9.5, 9.8, 10.8, 7.2, 8.4, 6.7, 5.2, 2.0, -1.7, -1.8, -4.6, -6.1, -6.8, -11.5, -15.6, -17.4, -20.1, -24.2, -28.2, -37.1, -43.5];
/** Nomes dos campos de slt_audio_measure (SLT_MEASURE_* em slt_media_api.h). */
export const CAMPOS_DA_MEDIDA = ["lufs", "picoVerdadeiroDb", "overs", "bandaHz", "quedaNaBordaDb", "zumbidoHz", "zumbidoDb", "plateia", ...TERCOS.map((f) => `terco${f}`)];
/** Parâmetros e relatórios da cadeia (SLT_CHAIN_* em slt_media_api.h), na ordem da ABI. */
export const PARAMETROS_DA_CADEIA_PRE = ["hpfHz", "dehum", "humHz", "declip", "ruido", "pisoDb"];
export const RELATORIO_DA_CADEIA_PRE = ["zumbidoHz", "zumbidoAntesDb", "zumbidoDepoisDb", "filtrosDeZumbido", "recortes", "ruidoDb"];
export const PARAMETROS_DA_CADEIA_POS = ["eq", "bandaHz", "exciter", "alvoLufs", "tetoDbtp"];
export const RELATORIO_DA_CADEIA_POS = ["eqMaximoDb", "bandaHz", "exciter", "lufsAntes", "ganhoDb", "limitadorDb", "picoVerdadeiroDb", "lufsDepois"];

export const PERFIS_DO_RESTAURADOR = [
  { id: "auto", rotulo: "Automático", resumo: "Analisa e trata só o que encontrar, com cuidado." },
  { id: "lossy", rotulo: "MP3 / música comprimida", resumo: "Com a IA ligada, o Apollo refaz o que a compressão destruiu; depois, timbre e volume." },
  { id: "live", rotulo: "Show ao vivo / gravação de fã", resumo: "Ruído, zumbido, recorte e timbre. Não recria os agudos que o microfone não gravou." },
  { id: "archive", rotulo: "Fita, vinil ou gravação antiga", resumo: "Zumbido, estalos, chiado e timbre." },
  { id: "manual", rotulo: "Avançado (eu escolho)", resumo: "Você liga e dosa cada etapa." },
];

/** As etapas que o Avançado dosa (uma barra cada). */
export const ETAPAS_DO_RESTAURADOR = [
  { id: "compressao", rotulo: "Reparo de compressão por IA (Apollo)" },
  { id: "dc", rotulo: "Deslocamento DC" },
  { id: "zumbido", rotulo: "Zumbido da rede (50/60 Hz)" },
  { id: "estalos", rotulo: "Estalos e cliques" },
  { id: "recorte", rotulo: "Recorte (distorção por volume alto)" },
  { id: "ruido", rotulo: "Chiado e ruído de fundo" },
  { id: "grave", rotulo: "Ronco e vento (corte de grave)" },
  { id: "brilho", rotulo: "Brilho (agudos)" },
  { id: "transientes", rotulo: "Ataque e dinâmica (gravação esmagada)" },
  { id: "timbre", rotulo: "Equilíbrio tonal (graves, médios e agudos)" },
];
/** Etapas que só aparecem no resultado (o Avançado não dosa). */
const ETAPAS_DO_RESULTADO = [
  { id: "exciter", rotulo: "Harmônicos nos agudos (exciter)" },
  { id: "volume", rotulo: "Volume final (BS.1770) e teto de pico" },
];
export function rotuloDaEtapa(id) {
  return [...ETAPAS_DO_RESTAURADOR, ...ETAPAS_DO_RESULTADO].find((e) => e.id === id)?.rotulo ?? id;
}

export const FORMATOS_DO_RESTAURADOR = ["wav-24", "flac", "wav-32f", "mp3"];

/** Volume final quando não é para manter o da entrada (PLANO, seção 4). */
export const LOUDNESS_PADRAO = -14;
export const TETO_DBTP = -1;

const limitar = (v, a, b) => Math.min(b, Math.max(a, v));
const arredondar = (v) => Math.round(v * 1e4) / 1e4;
const numero = (v, padrao) => (Number.isFinite(Number(v)) ? Number(v) : padrao);

/** As opções como viajam na conversão (texto JSON ou objeto), normalizadas. */
export function lerOpcoesDoRestaurador(entrada) {
  let o = entrada;
  if (typeof entrada === "string") {
    try { o = entrada ? JSON.parse(entrada) : {}; } catch { throw new Error("As opções da restauração estão corrompidas. Escolha de novo."); }
  }
  o = o ?? {};
  const perfil = PERFIS_DO_RESTAURADOR.some((p) => p.id === o.perfil) ? o.perfil : "auto";
  const etapas = {};
  for (const e of ETAPAS_DO_RESTAURADOR) etapas[e.id] = limitar(Math.round(numero(o.etapas?.[e.id], 0)), e.id === "brilho" ? -100 : 0, 100);
  return {
    versao: VERSAO_DO_RESTAURADOR,
    perfil,
    intensidade: limitar(Math.round(numero(o.intensidade, 35)), 0, 100),
    preservarAmbiencia: limitar(Math.round(numero(o.preservarAmbiencia, 80)), 0, 100),
    formato: FORMATOS_DO_RESTAURADOR.includes(o.formato) ? o.formato : "wav-24",
    etapas,
    relatorio: o.relatorio === true,
    ia: o.ia === true,
    // Padrão do v4: o restaurado sai em −14 LUFS (BS.1770). Ligado, fica no loudness da
    // entrada, para a comparação ser justa. Os dois respeitam o teto de −1 dBTP.
    manterVolume: o.manterVolume === true,
  };
}

/**
 * A medição da cadeia, ou uma aproximação pelo diagnóstico (cliente sem a ABI 1.5). Sem
 * a medição não há "parede × rampa", plateia nem terços: vale o que o diagnóstico sabe.
 */
export function medidaOuReserva(d, m) {
  if (m && Number.isFinite(m.lufs)) return { ...m, real: true };
  const terços = Object.fromEntries(TERCOS.map((f) => [`terco${f}`, -200]));
  return { lufs: Number.isFinite(d.rmsDb) ? d.rmsDb - 0.7 : -200, picoVerdadeiroDb: d.picoDb, overs: d.picoDb > 0 ? 1 : 0, bandaHz: d.bandaHz, quedaNaBordaDb: null,
    zumbidoHz: d.zumbidoHz, zumbidoDb: null, plateia: 0, ...terços, real: false };
}

/** Os agudos param "em parede" (codec)? Sem a medição, a regra antiga: banda curta. */
function paredeDeCodec(d, m) {
  const nyquist = d.taxa / 2;
  const banda = m.bandaHz > 0 ? m.bandaHz : d.bandaHz;
  if (!(banda > 0) || banda >= 0.95 * nyquist || banda >= 19500) return false;
  if (m.quedaNaBordaDb === null || m.quedaNaBordaDb === undefined) return banda < 0.85 * nyquist && banda < 17000;
  return m.quedaNaBordaDb >= 25;
}

/** Terços com sinal e dentro da banda (os outros não se comparam nem se corrigem). */
function desvioPorTerco(m) {
  let soma = 0;
  let n = 0;
  for (let i = 1; i <= 21; i += 1) {
    const v = m[`terco${TERCOS[i]}`];
    if (!Number.isFinite(v) || v < -60 || (m.bandaHz > 0 && TERCOS[i] > 0.9 * m.bandaHz)) continue;
    const x = v - CURVA_ALVO[i];
    soma += x * x;
    n += 1;
  }
  return n >= 10 ? Math.sqrt(soma / n) : null;
}

function oitavaValida(d, i) {
  const v = d[`oitava${SUFIXOS[i]}`];
  return Number.isFinite(v) && v > -59 && (!(d.bandaHz > 0) || OITAVAS[i] <= 0.9 * d.bandaHz);
}

/** Sem a medição por terço: a distância por oitava à referência antiga, de 63 Hz a 8 kHz. */
function desvioPorOitava(d) {
  let soma = 0;
  let n = 0;
  for (let i = 1; i <= 8; i += 1) {
    if (!oitavaValida(d, i)) continue;
    const x = d[`oitava${SUFIXOS[i]}`] - REFERENCIA_TONAL[i];
    soma += x * x;
    n += 1;
  }
  return n >= 5 ? Math.sqrt(soma / n) : null;
}

/**
 * A estabilidade (dB) mais perto de 0 nas bandas de agudo que o arquivo tem. Com banda
 * curta (fita, celular), 8–16 kHz não existem: vale a de 4–8 kHz (item 5 da seção 6).
 */
function estabilidadeDosAgudos(d, banda) {
  const dentro = (k, topo) => Number.isFinite(d[k]) && d[k] > -59 && (!(banda > 0) || topo <= banda * 1.05);
  const altas = [["estabilidade8k", 12000], ["estabilidade12k", 16000]].filter(([k, topo]) => dentro(k, topo));
  if (altas.length) return Math.max(...altas.map(([k]) => d[k]));
  return dentro("estabilidade4k", 8000) ? d.estabilidade4k : null;
}

/**
 * O que o diagnóstico sugere, com gravidade (0 a 1) e confiança (0 a 1) por problema.
 * `d`: os valores do analisador (CAMPOS_DO_DIAGNOSTICO de nativo.mjs); `medida`: os de
 * slt_audio_measure (CAMPOS_DA_MEDIDA), opcional.
 */
export function avaliarDiagnostico(d, medida = null) {
  const m = medidaOuReserva(d, medida);
  const nyquist = d.taxa / 2;
  const banda = m.bandaHz > 0 ? m.bandaHz : d.bandaHz;
  const recorte = d.recorte > 1e-4 ? limitar(Math.log10(d.recorte / 1e-4) / 2, 0, 1) : 0;
  // Zumbido: com a medição, a média das 3 harmônicas mais proeminentes (Welch de 0,5 Hz); a
  // música sozinha deixa uns poucos dB, e o zumbido de verdade passa de 6.
  const zumbido = Number.isFinite(m.zumbidoDb) ? limitar((m.zumbidoDb - 5) / 10, 0, 1) : limitar((d.zumbidoDb - 6) / 14, 0, 1);
  const zumbidoHz = m.real && (m.zumbidoHz === 50 || m.zumbidoHz === 60) ? m.zumbidoHz : d.zumbidoHz;
  const plano = limitar((d.planuraDoRuido - 0.15) / 0.45, 0, 1);
  const ruido = limitar((d.pisoDeRuidoDb + 70) / 30, 0, 1) * plano;
  const estalos = limitar((d.estalosPorMinuto - 3) / 40, 0, 1);
  const dc = limitar((Math.abs(d.dc) - 0.003) / 0.027, 0, 1);
  const bandaCurta = banda > 0 && banda < 0.85 * nyquist && banda < 17000 ? limitar((17000 - banda) / 7000, 0, 1) : 0;
  const parede = paredeDeCodec(d, m);
  const limitado = Number.isFinite(d.limiteDb) && d.limiteDb > -60 ? limitar((16 - d.cristaDb) / 7, 0, 1) * limitar((14 - (d.limiteDb - d.rmsDb)) / 6, 0, 1) * limitar((15 - d.dinamicaDb) / 6, 0, 1) : 0;
  const estabilidade = estabilidadeDosAgudos(d, banda);
  const chiado = estabilidade === null ? 0 : limitar((estabilidade + 12) / 8, 0, 1);
  const desvio = m.real ? desvioPorTerco(m) : desvioPorOitava(d);
  // Acima de 12 dB de desvio não é uma mixagem (voz sozinha, um tom, instrumento solo): não se equaliza.
  const timbre = desvio === null || desvio > 12 ? 0 : limitar((desvio - 4) / 3.5, 0, 1);
  const plateia = m.real ? limitar((m.plateia - 0.25) / 0.3, 0, 1) : 0;
  const problemas = {
    recorte: { gravidade: arredondar(recorte), confianca: d.picoDb > -1 ? 0.8 : 0.6 },
    zumbido: { gravidade: arredondar(zumbido), confianca: m.real ? 0.85 : 0.7, hz: zumbidoHz },
    ruido: { gravidade: arredondar(ruido), confianca: arredondar(0.4 + 0.4 * plano) },
    estalos: { gravidade: arredondar(estalos), confianca: 0.6 },
    dc: { gravidade: arredondar(dc), confianca: 0.9 },
    banda: { gravidade: arredondar(bandaCurta), confianca: m.real ? 0.8 : 0.5, hz: Math.round(banda), parede },
    limitado: { gravidade: arredondar(limitado), confianca: 0.5 },
    chiado: { gravidade: arredondar(chiado), confianca: 0.6 },
    timbre: { gravidade: arredondar(timbre), confianca: 0.5, desvioDb: desvio === null ? 0 : arredondar(desvio) },
    plateia: { gravidade: arredondar(plateia), confianca: m.real ? 0.6 : 0 },
  };
  // "Esmagada" e plateia não são defeitos que o automático trata: só orientam (itens 8 e 11).
  const tratados = ["recorte", "zumbido", "ruido", "chiado", "estalos", "dc", "timbre"];
  const recomendacoes = tratados.filter((id) => problemas[id].gravidade >= 0.15);
  const avisos = ["o_diagnostico_nao_garante_a_origem"];
  if (bandaCurta >= 0.15) avisos.push(parede ? "banda_cortada_por_compressao" : "banda_limitada");
  if (d.silencio > 0.9) avisos.push("quase_silencio");
  if (m.overs > 0) avisos.push("picos_acima_de_0_dbfs");
  return { problemas, recomendacoes, avisos, semDefeitos: recomendacoes.length === 0 };
}

/** Qual perfil o Automático escolhe (PLANO, seção 4). */
function perfilDoAutomatico(a) {
  const g = (id) => a.problemas[id].gravidade;
  if (a.problemas.banda.parede && g("banda") >= 0.15) return "lossy";
  if (g("plateia") >= 0.15) return "live";
  if (["zumbido", "chiado", "ruido", "estalos", "recorte"].some((id) => g(id) >= 0.15)) return "archive";
  return "leve";
}

const ZERO = { dc: 0, zumbidoHz: 0, zumbido: 0, estalos: 0, recorte: 0, nivelDoRecorte: 0, ruido: 0, arDb: 0, corteGraveHz: 0, tetoDb: 0, ganhoDb: 0,
  entradaDb: 0, transientes: 0, ...Object.fromEntries(SUFIXOS.map((s) => [`eq${s}`, 0])), ruidoPorMinimos: 0, ruidoDesdeHz: 0 };
const PRE = { hpfHz: 0, dehum: 0, humHz: 0, declip: 0, ruido: 0, pisoDb: 0 };
const POS = { eq: 0, bandaHz: 0, exciter: 0, alvoLufs: 0, tetoDbtp: 0 };

/**
 * O plano. `parametros`: o reparo em fluxo (PARAMETROS_DO_REPARO; no v4 só estalos, brilho e
 * os transientes do Avançado), que roda primeiro quando `reparo` é verdadeiro. `cadeia.pre`
 * e `cadeia.pos`: as duas metades da cadeia offline. `ia`: o Apollo, entre elas.
 * `semMudanca`: o áudio sai igual (nada para tratar, intensidade zero ou tudo desligado).
 */
export function planejarRestauracao(d, opcoesBrutas, medida = null) {
  const opcoes = lerOpcoesDoRestaurador(opcoesBrutas);
  const m = medidaOuReserva(d, medida);
  const avaliacao = avaliarDiagnostico(d, medida);
  const p = { ...ZERO };
  const pre = { ...PRE };
  const pos = { ...POS };
  const avisos = [...avaliacao.avisos];
  const s = opcoes.intensidade / 100;
  const g = (id) => avaliacao.problemas[id].gravidade;
  const banda = m.bandaHz > 0 ? m.bandaHz : d.bandaHz;
  const parede = avaliacao.problemas.banda.parede;
  const humHz = avaliacao.problemas.zumbido.hz === 60 ? 60 : 50;
  const nivel = Math.min(1, 10 ** (d.picoDb / 20)) * 0.995;
  let perfilAplicado = opcoes.perfil;
  let usarApollo = false;
  let mistura = 1;

  if (opcoes.perfil === "manual") {
    const e = opcoes.etapas;
    if (e.dc > 0) pre.hpfHz = 20;
    if (e.grave > 0) pre.hpfHz = arredondar(20 + 0.4 * e.grave);
    if (e.zumbido > 0) { pre.dehum = 1; pre.humHz = humHz; }
    if (e.recorte > 0) pre.declip = 1;
    pre.ruido = e.ruido / 100;
    // Item 3: o interpolador de estalos não roda sem detecção (ele criava estalos novos).
    if (e.estalos > 0) {
      if (d.estalosPorMinuto >= 3) p.estalos = e.estalos / 100;
      else avisos.push("estalos_nao_detectados");
    }
    p.arDb = (6 * e.brilho) / 100;
    // Item 8: transientes só aqui, e começam em 0.
    p.transientes = e.transientes / 100;
    if (p.transientes > 0) {
      p.entradaDb = arredondar(-(Math.max(0, d.picoDb + 1.5) + 9 * p.transientes));
      p.recorte = p.transientes;
      p.nivelDoRecorte = Number.isFinite(d.limiteDb) && d.limiteDb > -40 ? 10 ** ((d.limiteDb + p.entradaDb - 2) / 20) : nivel * 10 ** (p.entradaDb / 20);
    }
    pos.eq = e.timbre / 100;
    if (e.compressao > 0) { usarApollo = true; mistura = e.compressao / 100; }
    else if (opcoes.ia) usarApollo = true;
    if (usarApollo && !parede) avisos.push(g("banda") >= 0.15 ? "apollo_em_gravacao_de_microfone" : "apollo_com_banda_cheia");
  } else if (s > 0) {
    const f = limitar(0.4 + 1.2 * s, 0, 1);
    if (opcoes.perfil === "auto") perfilAplicado = perfilDoAutomatico(avaliacao);
    const perfil = perfilAplicado;
    const ruidoMedido = Math.max(g("ruido"), g("chiado"));
    if (perfil === "lossy") {
      if (g("dc") > 0) pre.hpfHz = 20;
      if (g("zumbido") >= 0.15) { pre.dehum = 1; pre.humHz = humHz; }
      pos.eq = arredondar(limitar(0.7 + 0.3 * s, 0, 1));
      if (opcoes.ia) usarApollo = true;
      else avisos.push("reparo_de_compressao_por_ia_desligado");
    } else if (perfil === "live" || perfil === "archive") {
      pre.hpfHz = 30;
      if (g("zumbido") >= 0.15) { pre.dehum = 1; pre.humHz = humHz; }
      if (g("recorte") >= 0.15) pre.declip = 1;
      if (ruidoMedido >= 0.15) pre.ruido = arredondar((perfil === "live" ? 0.3 : 0.5) * f);
      if (perfil === "archive" && g("estalos") >= 0.15 && g("limitado") < 0.15) p.estalos = arredondar(limitar(g("estalos") * f, 0, 1));
      pos.eq = arredondar(perfil === "live" ? f : 0.7 * f);
      // Item 11: o Apollo não roda em microfone ou fita achando que é codec.
      if (opcoes.ia && parede) usarApollo = true;
      else if (opcoes.ia) avisos.push("apollo_so_em_compressao");
      if (!usarApollo && banda >= 7000 && banda < 13000) pos.exciter = 1;
      if (perfil === "live") avisos.push("show_nao_recria_agudos");
    } else {
      // "leve": só o equilíbrio tonal, se estiver longe da curva, e o volume.
      if (g("dc") > 0) pre.hpfHz = 20;
      if (g("timbre") >= 0.25) pos.eq = arredondar(0.4 * f);
      if (opcoes.ia && parede) usarApollo = true;
    }
    if (pos.eq > 0 && g("timbre") < 0.15 && perfil !== "lossy") pos.eq = arredondar(pos.eq * 0.5);
    // Longe demais da curva (> 12 dB) não é uma mixagem (voz sozinha, um tom, instrumento solo): sem EQ.
    const desvio = avaliacao.problemas.timbre.desvioDb;
    if (!(desvio > 0) || desvio > 12) pos.eq = 0;
    mistura = Math.min(1, 0.4 + s);
    if (perfil === "lossy" || perfil === "leve") mistura = 1;
  } else if (opcoes.ia && (opcoes.perfil === "lossy" || parede)) {
    // Intensidade zero com a IA ligada: o Apollo roda sozinho (ligado é usado), e só ele.
    usarApollo = true;
    if (opcoes.perfil === "auto") perfilAplicado = "lossy";
  }
  if (p.estalos > 0) p.dc = 0;

  // O Apollo recria o som inteiro: abaixo do corte fica o original, que o MP3 preserva bem,
  // e acima entra o Apollo. O corte fica 3 kHz abaixo de onde os agudos param.
  const corte = limitar(Math.round(((banda > 0 ? banda : 16000) - 3000) / 100) * 100, 4000, 16000);
  const ia = usarApollo ? { modelo: "apollo", mistura: arredondar(mistura), corteHz: corte } : null;

  for (const k of Object.keys(p)) p[k] = arredondar(p[k]);
  for (const k of Object.keys(pre)) pre[k] = arredondar(pre[k]);
  for (const k of Object.keys(pos)) pos[k] = arredondar(pos[k]);
  const reparo = p.estalos > 0 || p.arDb !== 0 || p.transientes > 0;
  const ativos = [];
  if (ia) ativos.push({ id: "compressao", quanto: ia.mistura });
  if (pre.hpfHz > 0) ativos.push(pre.hpfHz > 25 ? { id: "grave", quanto: pre.hpfHz } : { id: "dc", quanto: 1 });
  if (pre.dehum > 0) ativos.push({ id: "zumbido", quanto: 1, hz: pre.humHz });
  if (p.estalos > 0) ativos.push({ id: "estalos", quanto: p.estalos });
  if (pre.declip > 0 || p.recorte > 0) ativos.push({ id: "recorte", quanto: 1 });
  if (pre.ruido > 0) ativos.push({ id: "ruido", quanto: pre.ruido });
  if (p.arDb !== 0) ativos.push({ id: "brilho", quanto: p.arDb });
  if (p.transientes > 0) ativos.push({ id: "transientes", quanto: p.transientes });
  if (pos.eq > 0) ativos.push({ id: "timbre", quanto: pos.eq });
  if (pos.exciter > 0) ativos.push({ id: "exciter", quanto: 1 });
  // Item 7: amostras acima de 0 dBFS sem mais nada a fazer: só o teto, no loudness da entrada.
  const soOTeto = ativos.length === 0 && m.overs > 0 && (opcoes.perfil === "manual" || s > 0) && Number.isFinite(m.lufs) && m.lufs > -70;
  const semMudanca = ativos.length === 0 && !soOTeto;
  if (soOTeto) {
    pos.alvoLufs = arredondar(m.lufs);
    pos.tetoDbtp = TETO_DBTP;
    ativos.push({ id: "volume", quanto: pos.alvoLufs });
  } else if (!semMudanca) {
    // Item 12: sempre com alvo de loudness (o Avançado não sai 20 LU mais baixo) e teto.
    pos.alvoLufs = opcoes.manterVolume && Number.isFinite(m.lufs) && m.lufs > -70 ? arredondar(m.lufs) : LOUDNESS_PADRAO;
    pos.tetoDbtp = TETO_DBTP;
    ativos.push({ id: "volume", quanto: pos.alvoLufs });
  } else {
    avisos.push(opcoes.perfil === "manual" || s === 0 ? "nada_ligado" : "sem_defeitos_suficientes");
  }
  return { versao: VERSAO_DO_RESTAURADOR, perfil: opcoes.perfil, perfilAplicado, etapas: ativos, parametros: p, reparo, cadeia: { pre, pos }, ia, avisos, semMudanca, avaliacao };
}

const TEXTOS_DOS_AVISOS = {
  o_diagnostico_nao_garante_a_origem: "O diagnóstico mede o arquivo; não garante como ele foi gravado ou comprimido.",
  banda_limitada: "Os agudos param cedo e descem aos poucos (microfone ou fita): o que não foi gravado não volta com filtros nem com o Apollo.",
  banda_cortada_por_compressao: "Os agudos param de repente, como na compressão (MP3/AAC): o Apollo, se ligado, refaz parte deles.",
  quase_silencio: "O áudio é quase todo silêncio.",
  picos_acima_de_0_dbfs: "O arquivo tem amostras acima de 0 dBFS: o teto final de pico verdadeiro as traz para baixo.",
  reparo_de_compressao_por_ia_desligado: "O reparo de compressão por IA (Apollo) está desligado: este perfil faz só a limpeza, o timbre e o volume. Ligue a IA para refazer o que a compressão destruiu.",
  apollo_so_em_compressao: "O Apollo não foi usado: os agudos desta gravação descem aos poucos (microfone ou fita), e ele só refaz o que a compressão cortou.",
  apollo_com_banda_cheia: "Os agudos desta gravação já vão até o fim: o Apollo vai rodar como você pediu, mas tem pouco a refazer.",
  apollo_em_gravacao_de_microfone: "Os agudos descem aos poucos (microfone ou fita): o Apollo vai rodar como você pediu, mas ele foi feito para compressão e pode não ajudar.",
  show_nao_recria_agudos: "Melhora ruído, zumbido, recorte e timbre; não recria os agudos que o microfone não gravou.",
  estalos_nao_detectados: "Nenhum estalo foi detectado: a remoção de estalos ficou desligada para não criar estalos novos.",
  saida_quase_silenciosa: "O resultado ficou quase em silêncio: a restauração foi descartada e o original não mudou.",
  volume_nao_alcancado: "O volume pedido não coube sem passar do teto de pico: o resultado ficou um pouco mais baixo.",
  sem_defeitos_suficientes: "O diagnóstico não encontrou defeitos suficientes para recomendar uma restauração: o áudio sai como entrou.",
  nada_ligado: "Nenhuma etapa ligada: o áudio sai como entrou.",
};

export function textoDoAviso(id) {
  return TEXTOS_DOS_AVISOS[id] ?? id;
}

const f1 = (v) => (Number.isFinite(v) ? v.toFixed(1).replace(".", ",") : "?");
const kHz = (hz) => `${(Math.round(hz / 100) / 10).toString().replace(".", ",")} kHz`;

/** "Zumbido de 60 Hz (forte) · Chiado (leve)…" para a tela, com o que foi medido. */
export function resumoDoDiagnostico(d, medida = null) {
  const a = avaliarDiagnostico(d, medida);
  const m = medidaOuReserva(d, medida);
  const intensidade = (g) => (g >= 0.66 ? "forte" : g >= 0.33 ? "médio" : "leve");
  const nomes = { recorte: "Recorte", zumbido: `Zumbido de ${a.problemas.zumbido.hz} Hz`, ruido: "Ruído de fundo", chiado: "Chiado nos agudos", estalos: "Estalos", dc: "Deslocamento DC",
    timbre: "Timbre desequilibrado" };
  const achados = a.recomendacoes.map((id) => `${nomes[id]} (${intensidade(a.problemas[id].gravidade)})`);
  if (a.problemas.plateia.gravidade >= 0.15) achados.push("Plateia (show ao vivo)");
  // Item 9: a banda medida, sempre (não "22 kHz" quando o arquivo para em 6,4).
  const banda = a.problemas.banda.hz > 0 ? ` · agudos até ~${kHz(a.problemas.banda.hz)}${a.problemas.banda.gravidade >= 0.15 ? (a.problemas.banda.parede ? " (corte de compressão)" : " (microfone ou fita)") : ""}` : "";
  const volume = m.real ? ` · ${f1(m.lufs)} LUFS · pico ${f1(m.picoVerdadeiroDb)} dBTP` : ` · pico ${f1(d.picoDb)} dBFS`;
  return `${achados.length ? achados.join(" · ") : "Sem defeitos fortes"}${banda}${volume} · piso de ruído ${Number.isFinite(d.pisoDeRuidoDb) ? d.pisoDeRuidoDb.toFixed(0) : "?"} dB`;
}

/**
 * Antes → depois com o que mudou de verdade (item 9): loudness, pico verdadeiro, banda,
 * zumbido, piso de ruído e crista. `antes`/`depois`: diagnósticos; `medidas`: as da cadeia.
 */
export function resumoAntesEDepois(antes, depois, medidaAntes = null, medidaDepois = null) {
  const partes = [];
  if (medidaAntes && medidaDepois && Number.isFinite(medidaAntes.lufs) && Number.isFinite(medidaDepois.lufs)) {
    partes.push(`volume ${f1(medidaAntes.lufs)} → ${f1(medidaDepois.lufs)} LUFS`);
    partes.push(`pico ${f1(medidaAntes.picoVerdadeiroDb)} → ${f1(medidaDepois.picoVerdadeiroDb)} dBTP`);
    if (medidaAntes.bandaHz > 0 && medidaDepois.bandaHz > 0) partes.push(`agudos até ${kHz(medidaAntes.bandaHz)} → ${kHz(medidaDepois.bandaHz)}`);
    if (Number.isFinite(medidaAntes.zumbidoDb) && medidaAntes.zumbidoDb > 5) partes.push(`zumbido ${f1(medidaAntes.zumbidoDb)} → ${f1(medidaDepois.zumbidoDb)} dB`);
  } else {
    partes.push(`pico ${f1(antes.picoDb)} → ${f1(depois.picoDb)} dBFS`);
  }
  partes.push(`piso de ruído ${f1(antes.pisoDeRuidoDb)} → ${f1(depois.pisoDeRuidoDb)} dB`);
  partes.push(`crista ${f1(antes.cristaDb)} → ${f1(depois.cristaDb)} dB`);
  return partes.join(" · ");
}

/**
 * O que foi feito, pelos relatórios da cadeia e do reparo (item 10: o cartão diz o que
 * aconteceu, não o que se planejou). `pre`/`pos`: objetos com RELATORIO_DA_CADEIA_*.
 */
export function textoDoQueFoiFeito(plano, pre, pos, estatisticas = null) {
  const feito = [];
  if (plano.ia) feito.push(`Apollo (mistura ${Math.round(plano.ia.mistura * 100)}%, acima de ${kHz(plano.ia.corteHz)})`);
  if (plano.cadeia.pre.hpfHz > 25) feito.push(`corte de grave em ${Math.round(plano.cadeia.pre.hpfHz)} Hz`);
  if (estatisticas?.estalos > 0) feito.push(`${estatisticas.estalos} estalos removidos`);
  if (pre?.filtrosDeZumbido > 0) feito.push(`zumbido de ${pre.zumbidoHz} Hz ${f1(pre.zumbidoAntesDb)} → ${f1(pre.zumbidoDepoisDb)} dB (${pre.filtrosDeZumbido} filtros)`);
  else if (plano.cadeia.pre.dehum > 0) feito.push("zumbido fraco demais para filtrar");
  if (pre?.recortes > 0) feito.push(`${pre.recortes} recortes refeitos`);
  if (plano.cadeia.pre.ruido > 0 && pre) feito.push(`ruído ${f1(pre.ruidoDb)} dB em média`);
  if (pos?.eqMaximoDb >= 0.1) feito.push(`equilíbrio tonal até ${f1(pos.eqMaximoDb)} dB`);
  if (pos?.exciter > 0) feito.push("harmônicos nos agudos");
  if (pos) {
    feito.push(`volume ${f1(pos.lufsAntes)} → ${f1(pos.lufsDepois)} LUFS (${pos.ganhoDb >= 0 ? "+" : ""}${f1(pos.ganhoDb)} dB)`);
    if (pos.limitadorDb < -0.1) feito.push(`limitador ${f1(pos.limitadorDb)} dB`);
    feito.push(`pico ${f1(pos.picoVerdadeiroDb)} dBTP`);
  }
  return feito.join(" · ");
}

/** Quanto faltou para o loudness pedido (item 2), em LU; 0 quando chegou. */
export function faltouParaOVolume(plano, pos) {
  if (!pos || !(plano.cadeia.pos.alvoLufs < 0)) return 0;
  const falta = plano.cadeia.pos.alvoLufs - pos.lufsDepois;
  return falta > 0.5 ? arredondar(falta) : 0;
}

/** Item 12: o resultado quase em silêncio frente à entrada (RMS 20 dB abaixo). */
export function saidaQuaseSilenciosa(rmsEntradaDb, rmsSaidaDb) {
  return Number.isFinite(rmsEntradaDb) && rmsEntradaDb > -80 && (!Number.isFinite(rmsSaidaDb) || rmsSaidaDb < rmsEntradaDb - 20);
}

/** Nome do arquivo restaurado: "show-restaurado.flac". */
export function nomeDoRestaurado(nome, extensao) {
  return `${String(nome).replace(/\.[^.]+$/, "") || "audio"}-restaurado.${extensao}`;
}
