// Editor de documentos: modelo, edição dos trechos formatados, formas, gráficos e exportação
// (HTML para imprimir ou gerar PDF, e DOCX). O mesmo nos três clientes: os espelhos
// DocumentoEditavel.kt (Android) e EditableDocument.cs (Windows) são conferidos por
// documento-editor-casos.json (node scripts/documento-editor-casos.mjs).
//
// Unidades: tamanhos da página, das imagens, formas e gráficos em milímetros; fontes em pontos.

export const FORMATO = "slt.documento";
export const VERSAO = 1;
export const FONTES = ["Calibri", "Arial", "Times New Roman", "Georgia", "Verdana", "Courier New", "Trebuchet MS", "Garamond"];
export const PAGINAS = { A4: [210, 297], Carta: [215.9, 279.4], Oficio: [215.9, 355.6] };
export const ESTILOS = ["normal", "titulo1", "titulo2", "titulo3", "citacao"];
export const ALINHAMENTOS = ["esquerda", "centro", "direita", "justificado"];
export const FORMAS = ["retangulo", "retangulo-arredondado", "elipse", "triangulo", "losango", "seta", "estrela", "linha"];
export const GRAFICOS = ["colunas", "barras", "linhas", "pizza"];
export const CORES_DAS_SERIES = ["#3D8BFF", "#F28C28", "#2BA84A", "#D64545", "#8E5BD6", "#1FA3A3", "#C9A227", "#6B7280"];
/** Ordem fixa das marcas de formatação de um trecho (também a ordem em que são gravadas). */
export const MARCAS = ["negrito", "italico", "sublinhado", "tachado", "fonte", "tamanho", "cor", "realce"];
const LOGICAS = new Set(["negrito", "italico", "sublinhado", "tachado"]);
const TIPOS_DE_IMAGEM = new Set(["image/png", "image/jpeg", "image/gif"]);
const LIMITE_DE_MIDIAS = 25 * 1024 * 1024;
/** Parte do DOCX que leva o documento do editor (para reabrir com toda a edição). */
export const PARTE_DO_EDITOR = "slt/documento.json";

// ---------------------------------------------------------------- números e textos

/** Número com até duas casas, sem zeros sobrando, igual nas três linguagens. */
export function num(valor) {
  const centesimos = Math.round(Math.abs(valor) * 100);
  const sinal = valor < 0 && centesimos !== 0 ? "-" : "";
  const inteiro = Math.floor(centesimos / 100);
  const resto = centesimos % 100;
  if (resto === 0) return `${sinal}${inteiro}`;
  const casas = resto % 10 === 0 ? String(resto / 10) : String(resto).padStart(2, "0");
  return `${sinal}${inteiro}.${casas}`;
}

/** Número para o leitor (rótulos dos gráficos), com vírgula decimal. */
export function numeroLegivel(valor) {
  return num(valor).replace(".", ",");
}

export function escaparXml(texto) {
  let saida = "";
  for (const c of texto) {
    if (c === "&") saida += "&amp;";
    else if (c === "<") saida += "&lt;";
    else if (c === ">") saida += "&gt;";
    else if (c === '"') saida += "&quot;";
    else if (c === "'") saida += "&apos;";
    else {
      const codigo = c.codePointAt(0);
      // XML 1.0 não aceita a maior parte dos caracteres de controle.
      if (codigo < 0x20 && c !== "\t" && c !== "\n" && c !== "\r") continue;
      if (codigo === 0xfffe || codigo === 0xffff) continue;
      saida += c;
    }
  }
  return saida;
}

function textoCss(texto) {
  let saida = '"';
  for (const c of texto) {
    if (c === '"' || c === "\\") saida += `\\${c}`;
    else if (c === "\n" || c === "\r") saida += "\\A ";
    else if (c.codePointAt(0) < 0x20) continue;
    else saida += c;
  }
  return `${saida}"`;
}

const corValida = (cor) => typeof cor === "string" && /^#[0-9A-Fa-f]{6}$/.test(cor);
const limitar = (valor, minimo, maximo, padrao) =>
  typeof valor === "number" && Number.isFinite(valor) ? Math.min(maximo, Math.max(minimo, valor)) : padrao;
const umDe = (valor, opcoes, padrao) => (opcoes.includes(valor) ? valor : padrao);
const texto = (valor, maximo) => (typeof valor === "string" ? valor.slice(0, maximo) : "");

// ---------------------------------------------------------------- documento

export function documentoNovo() {
  return {
    formato: FORMATO,
    versao: VERSAO,
    titulo: "Documento sem título",
    pagina: { tamanho: "A4", orientacao: "retrato", margens: { topo: 25, direita: 20, baixo: 25, esquerda: 20 } },
    estilo: { fonte: "Calibri", tamanho: 11, entrelinhas: 1.15 },
    cabecalho: { texto: "", alinhamento: "centro" },
    rodape: { texto: "", alinhamento: "centro", numeroDePagina: true },
    midias: {},
    blocos: [{ id: "b1", tipo: "paragrafo", estilo: "normal", alinhamento: "esquerda", lista: null, nivel: 0, trechos: [] }],
  };
}

/** Próximo identificador de bloco ("b" + número), sem repetir os que já existem. */
export function proximoId(documento) {
  let maior = 0;
  for (const bloco of documento.blocos) {
    const m = /^b(\d{1,9})$/.exec(bloco.id ?? "");
    if (m) maior = Math.max(maior, Number(m[1]));
  }
  return `b${maior + 1}`;
}

function trechoLimpo(entrada) {
  const t = { texto: texto(entrada?.texto, 100000) };
  for (const marca of MARCAS) {
    const v = entrada?.[marca];
    if (LOGICAS.has(marca)) { if (v === true) t[marca] = true; }
    else if (marca === "fonte") { if (FONTES.includes(v)) t.fonte = v; }
    else if (marca === "tamanho") { if (typeof v === "number" && Number.isFinite(v)) t.tamanho = Math.round(limitar(v, 6, 96, 11) * 2) / 2; }
    else if (corValida(v)) t[marca] = v.toUpperCase();
  }
  return t;
}

/** Abre um documento vindo de um arquivo (não confiável): só passa o que o modelo conhece, dentro dos limites. */
export function validarDocumento(entrada) {
  if (!entrada || typeof entrada !== "object" || entrada.formato !== FORMATO) throw new Error("Este arquivo não é um documento do editor.");
  if (typeof entrada.versao !== "number" || entrada.versao > VERSAO) throw new Error("Documento de uma versão mais nova do editor.");
  const base = documentoNovo();
  const pagina = entrada.pagina ?? {};
  const margens = pagina.margens ?? {};
  const doc = {
    formato: FORMATO,
    versao: VERSAO,
    titulo: texto(entrada.titulo, 200) || base.titulo,
    pagina: {
      tamanho: umDe(pagina.tamanho, Object.keys(PAGINAS), "A4"),
      orientacao: umDe(pagina.orientacao, ["retrato", "paisagem"], "retrato"),
      margens: {
        topo: limitar(margens.topo, 0, 80, 25), direita: limitar(margens.direita, 0, 80, 20),
        baixo: limitar(margens.baixo, 0, 80, 25), esquerda: limitar(margens.esquerda, 0, 80, 20),
      },
    },
    estilo: {
      fonte: umDe(entrada.estilo?.fonte, FONTES, "Calibri"),
      tamanho: Math.round(limitar(entrada.estilo?.tamanho, 6, 96, 11) * 2) / 2,
      entrelinhas: limitar(entrada.estilo?.entrelinhas, 1, 3, 1.15),
    },
    cabecalho: { texto: texto(entrada.cabecalho?.texto, 500), alinhamento: umDe(entrada.cabecalho?.alinhamento, ["esquerda", "centro", "direita"], "centro") },
    rodape: {
      texto: texto(entrada.rodape?.texto, 500),
      alinhamento: umDe(entrada.rodape?.alinhamento, ["esquerda", "centro", "direita"], "centro"),
      numeroDePagina: entrada.rodape?.numeroDePagina !== false,
    },
    midias: {},
    blocos: [],
  };
  let bytes = 0;
  for (const [id, midia] of Object.entries(entrada.midias ?? {}).slice(0, 200)) {
    if (!/^m[0-9a-z-]{1,40}$/.test(id) || !TIPOS_DE_IMAGEM.has(midia?.tipo) || typeof midia?.dados !== "string") continue;
    if (!/^[A-Za-z0-9+/]*={0,2}$/.test(midia.dados)) continue;
    bytes += Math.floor(midia.dados.length * 3 / 4);
    if (bytes > LIMITE_DE_MIDIAS) break;
    doc.midias[id] = { tipo: midia.tipo, dados: midia.dados };
  }
  const vistos = new Set();
  for (const bloco of (Array.isArray(entrada.blocos) ? entrada.blocos : []).slice(0, 5000)) {
    const limpo = blocoLimpo(bloco, doc.midias);
    if (!limpo) continue;
    const id = typeof bloco.id === "string" && /^b\d{1,9}$/.test(bloco.id) && !vistos.has(bloco.id) ? bloco.id : "";
    if (id) vistos.add(id);
    doc.blocos.push({ id, ...limpo });
  }
  // Blocos sem identificador (ou repetido) ganham um novo, depois dos que já existem.
  for (const bloco of doc.blocos) if (!bloco.id) bloco.id = proximoId(doc);
  if (doc.blocos.length === 0) doc.blocos.push({ ...base.blocos[0] });
  return doc;
}

function blocoLimpo(b, midias) {
  const alinhamento = umDe(b?.alinhamento, ALINHAMENTOS, "esquerda");
  switch (b?.tipo) {
    case "paragrafo":
      return {
        tipo: "paragrafo",
        estilo: umDe(b.estilo, ESTILOS, "normal"),
        alinhamento,
        lista: umDe(b.lista, ["marcadores", "numerada"], null),
        nivel: Math.round(limitar(b.nivel, 0, 4, 0)),
        trechos: normalizarTrechos((Array.isArray(b.trechos) ? b.trechos : []).slice(0, 2000).map(trechoLimpo)),
      };
    case "imagem":
      if (typeof b.midia !== "string" || !midias[b.midia]) return null;
      return {
        tipo: "imagem", midia: b.midia, largura: limitar(b.largura, 5, 400, 100), altura: limitar(b.altura, 5, 400, 60),
        alinhamento: umDe(alinhamento, ["esquerda", "centro", "direita"], "centro"), legenda: texto(b.legenda, 500),
      };
    case "tabela": {
      const linhas = (Array.isArray(b.celulas) ? b.celulas : []).slice(0, 200).map((l) => (Array.isArray(l) ? l : []).slice(0, 30).map((c) => texto(c, 5000)));
      const colunas = Math.max(1, ...linhas.map((l) => l.length));
      const celulas = (linhas.length ? linhas : [[""]]).map((l) => Array.from({ length: colunas }, (_, i) => l[i] ?? ""));
      return { tipo: "tabela", celulas, cabecalho: b.cabecalho !== false };
    }
    case "forma":
      return {
        tipo: "forma", forma: umDe(b.forma, FORMAS, "retangulo"),
        largura: limitar(b.largura, 2, 400, 60), altura: limitar(b.altura, 0.5, 400, 30),
        preenchimento: corValida(b.preenchimento) ? b.preenchimento.toUpperCase() : null,
        contorno: corValida(b.contorno) ? b.contorno.toUpperCase() : "#1F2937",
        espessura: limitar(b.espessura, 0, 20, 1),
        alinhamento: umDe(alinhamento, ["esquerda", "centro", "direita"], "centro"),
      };
    case "grafico": {
      const rotulos = (Array.isArray(b.rotulos) ? b.rotulos : []).slice(0, 50).map((r) => texto(r, 80));
      const series = (Array.isArray(b.series) ? b.series : []).slice(0, 8).map((s) => ({
        nome: texto(s?.nome, 80),
        valores: rotulos.map((_, i) => limitar(Array.isArray(s?.valores) ? s.valores[i] : 0, -1e12, 1e12, 0)),
      }));
      return {
        tipo: "grafico", grafico: umDe(b.grafico, GRAFICOS, "colunas"), titulo: texto(b.titulo, 200),
        rotulos, series: series.length ? series : [{ nome: "Série 1", valores: rotulos.map(() => 0) }],
        largura: limitar(b.largura, 40, 400, 150), altura: limitar(b.altura, 30, 400, 90),
        alinhamento: umDe(alinhamento, ["esquerda", "centro", "direita"], "centro"),
      };
    }
    case "quebra":
      return { tipo: "quebra" };
    case "divisor":
      return { tipo: "divisor" };
    default:
      return null;
  }
}

// ---------------------------------------------------------------- trechos formatados

export const textoDosTrechos = (trechos) => trechos.map((t) => t.texto).join("");

function mesmoFormato(a, b) {
  return MARCAS.every((m) => (a[m] ?? null) === (b[m] ?? null));
}

function formatoDe(trecho) {
  const f = {};
  for (const m of MARCAS) if (trecho[m] !== undefined && trecho[m] !== null && trecho[m] !== false) f[m] = trecho[m];
  return f;
}

/** Junta trechos vizinhos de mesmo formato e tira os vazios. */
export function normalizarTrechos(trechos) {
  const saida = [];
  for (const t of trechos) {
    if (!t.texto) continue;
    const anterior = saida[saida.length - 1];
    if (anterior && mesmoFormato(anterior, t)) anterior.texto += t.texto;
    else saida.push({ texto: t.texto, ...formatoDe(t) });
  }
  return saida;
}

/** Formato da letra na posição (a última, se a posição for o fim). */
export function formatoNaPosicao(trechos, posicao) {
  let inicio = 0;
  let ultimo = {};
  for (const t of trechos) {
    const fim = inicio + t.texto.length;
    if (posicao < fim) return formatoDe(t);
    ultimo = formatoDe(t);
    inicio = fim;
  }
  return ultimo;
}

/**
 * O texto do campo mudou (digitado, colado, apagado): mantém a formatação do que ficou e dá
 * ao texto novo o formato da letra antes dele (ou da primeira, no começo).
 */
export function aplicarEdicao(trechos, novoTexto, formatoDoNovo = null) {
  const antigo = textoDosTrechos(trechos);
  if (antigo === novoTexto) return normalizarTrechos(trechos);
  let prefixo = 0;
  const menor = Math.min(antigo.length, novoTexto.length);
  while (prefixo < menor && antigo.charCodeAt(prefixo) === novoTexto.charCodeAt(prefixo)) prefixo += 1;
  let sufixo = 0;
  while (sufixo < menor - prefixo && antigo.charCodeAt(antigo.length - 1 - sufixo) === novoTexto.charCodeAt(novoTexto.length - 1 - sufixo)) sufixo += 1;
  const inserido = novoTexto.slice(prefixo, novoTexto.length - sufixo);
  const formato = formatoDoNovo ?? (prefixo > 0 ? formatoNaPosicao(trechos, prefixo - 1) : formatoNaPosicao(trechos, 0));
  return normalizarTrechos([
    ...fatiar(trechos, 0, prefixo),
    { texto: inserido, ...formato },
    ...fatiar(trechos, antigo.length - sufixo, antigo.length),
  ]);
}

/** Trechos entre duas posições do texto. */
export function fatiar(trechos, inicio, fim) {
  const saida = [];
  let posicao = 0;
  for (const t of trechos) {
    const a = Math.max(inicio, posicao);
    const b = Math.min(fim, posicao + t.texto.length);
    if (a < b) saida.push({ ...formatoDe(t), texto: t.texto.slice(a - posicao, b - posicao) });
    posicao += t.texto.length;
  }
  return saida;
}

/** Aplica uma mudança de formato (marca: valor; null tira a marca) ao intervalo [inicio, fim). */
export function formatarIntervalo(trechos, inicio, fim, mudanca) {
  const total = textoDosTrechos(trechos).length;
  const a = Math.max(0, Math.min(inicio, fim));
  const b = Math.min(total, Math.max(inicio, fim));
  if (a >= b) return normalizarTrechos(trechos);
  const meio = fatiar(trechos, a, b).map((t) => {
    const novo = { ...t };
    for (const marca of MARCAS) {
      if (!(marca in mudanca)) continue;
      const v = mudanca[marca];
      if (v === null || v === false || v === undefined) delete novo[marca];
      else novo[marca] = v;
    }
    return novo;
  });
  return normalizarTrechos([...fatiar(trechos, 0, a), ...meio, ...fatiar(trechos, b, total)]);
}

/** O formato comum a todo o intervalo (o que a barra mostra marcado). */
export function formatoDoIntervalo(trechos, inicio, fim) {
  const a = Math.min(inicio, fim);
  const b = Math.max(inicio, fim);
  if (a === b) return formatoNaPosicao(trechos, Math.max(0, a - 1));
  const partes = fatiar(trechos, a, b);
  if (partes.length === 0) return {};
  const comum = formatoDe(partes[0]);
  for (const p of partes.slice(1)) {
    for (const m of Object.keys(comum)) if (p[m] !== comum[m]) delete comum[m];
  }
  return comum;
}

// ---------------------------------------------------------------- importar texto

/**
 * Texto de um documento (o leitor de Word, ODF, RTF, EPUB devolve texto) vira blocos:
 * cada linha um parágrafo; "• ", "- ", "* " viram marcadores; "1. " ou "1) " numeração;
 * linhas seguidas com tabulação viram tabela.
 */
export function deTexto(textoDoArquivo) {
  const doc = documentoNovo();
  doc.blocos = [];
  const linhas = textoDoArquivo.replace(/\r\n?/g, "\n").split("\n");
  let tabela = null;
  const fecharTabela = () => {
    if (tabela) doc.blocos.push({ id: proximoId(doc), ...blocoLimpo({ tipo: "tabela", celulas: tabela, cabecalho: true }, {}) });
    tabela = null;
  };
  for (const crua of linhas) {
    const linha = crua.replace(/\s+$/u, "");
    if (linha.includes("\t") && linha.split("\t").length >= 2) {
      (tabela ??= []).push(linha.split("\t").map((c) => c.trim()));
      continue;
    }
    fecharTabela();
    const limpa = linha.trim();
    if (!limpa) continue;
    let lista = null;
    let conteudo = limpa;
    const marcador = /^[•\-*·▪◦]\s+(.*)$/u.exec(limpa);
    const numero = /^\d{1,3}[.)]\s+(.*)$/u.exec(limpa);
    if (marcador) { lista = "marcadores"; conteudo = marcador[1]; }
    else if (numero) { lista = "numerada"; conteudo = numero[1]; }
    doc.blocos.push({ id: proximoId(doc), tipo: "paragrafo", estilo: "normal", alinhamento: "esquerda", lista, nivel: 0, trechos: [{ texto: conteudo }] });
  }
  fecharTabela();
  if (doc.blocos.length === 0) doc.blocos = documentoNovo().blocos;
  return doc;
}

/** Número de cada item de lista numerada (a contagem recomeça quando a lista é interrompida). */
export function numeracao(blocos) {
  const numeros = [];
  const contagem = [0, 0, 0, 0, 0];
  let anteriorNumerada = false;
  for (const b of blocos) {
    if (b.tipo === "paragrafo" && b.lista === "numerada") {
      if (!anteriorNumerada) contagem.fill(0);
      contagem[b.nivel] += 1;
      for (let n = b.nivel + 1; n < contagem.length; n += 1) contagem[n] = 0;
      numeros.push(contagem[b.nivel]);
      anteriorNumerada = true;
    } else {
      numeros.push(0);
      anteriorNumerada = false;
    }
  }
  return numeros;
}

// ---------------------------------------------------------------- formas e gráficos

// Pontas da estrela de 5 pontas (cos e sen de -90° + k·36°), fixas para dar o mesmo número nas três linguagens.
const ESTRELA = [
  [0, -1], [0.587785252292473, -0.809016994374947], [0.951056516295154, -0.309016994374947],
  [0.951056516295154, 0.309016994374947], [0.587785252292473, 0.809016994374947], [0, 1],
  [-0.587785252292473, 0.809016994374947], [-0.951056516295154, 0.309016994374947],
  [-0.951056516295154, -0.309016994374947], [-0.587785252292473, -0.809016994374947],
];

/** Desenho de uma forma em primitivas (milímetros, origem no canto de cima à esquerda). */
export function geometriaDaForma(forma, largura, altura) {
  const w = largura;
  const h = altura;
  switch (forma) {
    case "retangulo-arredondado":
      return [{ tipo: "retangulo", x: 0, y: 0, w, h, raio: Math.min(w, h) * 0.15 }];
    case "elipse":
      return [{ tipo: "elipse", cx: w / 2, cy: h / 2, rx: w / 2, ry: h / 2 }];
    case "triangulo":
      return [{ tipo: "poligono", pontos: [[w / 2, 0], [w, h], [0, h]] }];
    case "losango":
      return [{ tipo: "poligono", pontos: [[w / 2, 0], [w, h / 2], [w / 2, h], [0, h / 2]] }];
    case "seta": {
      const cabeca = Math.min(w * 0.4, h);
      return [{ tipo: "poligono", pontos: [[0, h * 0.25], [w - cabeca, h * 0.25], [w - cabeca, 0], [w, h / 2], [w - cabeca, h], [w - cabeca, h * 0.75], [0, h * 0.75]] }];
    }
    case "estrela":
      return [{
        tipo: "poligono",
        pontos: ESTRELA.map(([c, s], i) => {
          const r = i % 2 === 0 ? 1 : 0.4;
          return [w / 2 + c * r * (w / 2), h / 2 + s * r * (h / 2)];
        }),
      }];
    case "linha":
      return [{ tipo: "linha", pontos: [[0, h / 2], [w, h / 2]] }];
    default:
      return [{ tipo: "retangulo", x: 0, y: 0, w, h, raio: 0 }];
  }
}

/** Escala "redonda" do eixo: 1, 2 ou 5 vezes uma potência de 10, acima do valor. */
export function escalaRedonda(valor) {
  if (!(valor > 0)) return 1;
  let potencia = 1;
  while (potencia * 10 <= valor) potencia *= 10;
  while (potencia > valor) potencia /= 10;
  for (const fator of [1, 2, 5, 10]) if (fator * potencia >= valor) return fator * potencia;
  return 10 * potencia;
}

const PT = 0.3528;

/** Desenho de um gráfico em primitivas (milímetros): retângulos, linhas, círculos, setores e textos. */
export function geometriaDoGrafico(g) {
  const w = g.largura;
  const h = g.altura;
  const saida = [];
  const corTexto = "#1F2937";
  let topo = 4;
  if (g.titulo) {
    saida.push({ tipo: "texto", x: w / 2, y: 4 + 11 * PT, texto: g.titulo, tamanho: 11, ancora: "meio", cor: corTexto, negrito: true });
    topo = 6 + 11 * PT + 2;
  }
  // Legenda embaixo, uma linha com todas as séries (ou rótulos, na pizza).
  const itens = g.grafico === "pizza" ? g.rotulos : g.series.map((s) => s.nome);
  const baixo = h - 4 - (itens.length ? 8 * PT + 3 : 0);
  if (itens.length) {
    const passo = w / itens.length;
    itens.forEach((nome, i) => {
      const x = passo * i + 3;
      const y = h - 4 - 8 * PT;
      saida.push({ tipo: "retangulo", x, y, w: 3, h: 3, cor: CORES_DAS_SERIES[i % CORES_DAS_SERIES.length] });
      saida.push({ tipo: "texto", x: x + 4, y: y + 3, texto: nome, tamanho: 8, ancora: "inicio", cor: corTexto, negrito: false });
    });
  }
  if (g.grafico === "pizza") {
    const valores = g.rotulos.map((_, i) => Math.max(0, g.series[0]?.valores[i] ?? 0));
    const total = valores.reduce((a, b) => a + b, 0);
    const r = Math.max(1, Math.min(w - 8, baixo - topo) / 2);
    const cx = w / 2;
    const cy = topo + (baixo - topo) / 2;
    let angulo = 0;
    valores.forEach((v, i) => {
      if (total <= 0 || v <= 0) return;
      const fim = angulo + (v / total) * 360;
      saida.push({ tipo: "setor", cx, cy, r, inicio: angulo, fim, cor: CORES_DAS_SERIES[i % CORES_DAS_SERIES.length] });
      angulo = fim;
    });
    if (total <= 0) saida.push({ tipo: "circulo", cx, cy, r, cor: "#E5E7EB" });
    return saida;
  }
  const todos = g.series.flatMap((s) => s.valores);
  const maximo = escalaRedonda(Math.max(0, ...todos));
  const minimo = Math.min(0, ...todos) < 0 ? -escalaRedonda(-Math.min(0, ...todos)) : 0;
  const horizontal = g.grafico === "barras";
  const esquerda = 4 + 7 * PT * Math.max(numeroLegivel(maximo).length, numeroLegivel(minimo).length) * 0.6 + 2;
  const area = { x: horizontal ? 4 + 8 * PT * 6 : esquerda, y: topo, w: 0, h: 0 };
  area.w = w - 4 - area.x;
  area.h = baixo - 8 * PT - 3 - topo;
  if (area.w <= 1 || area.h <= 1) return saida;
  const faixa = maximo - minimo || 1;
  const n = Math.max(1, g.rotulos.length);
  // Grade e rótulos do eixo de valores: 5 divisões.
  for (let k = 0; k <= 5; k += 1) {
    const valor = minimo + (faixa * k) / 5;
    if (horizontal) {
      const x = area.x + (area.w * k) / 5;
      saida.push({ tipo: "linha", pontos: [[x, area.y], [x, area.y + area.h]], cor: "#E5E7EB", espessura: 0.2 });
      saida.push({ tipo: "texto", x, y: area.y + area.h + 7 * PT + 1, texto: numeroLegivel(valor), tamanho: 7, ancora: "meio", cor: corTexto, negrito: false });
    } else {
      const y = area.y + area.h - (area.h * k) / 5;
      saida.push({ tipo: "linha", pontos: [[area.x, y], [area.x + area.w, y]], cor: "#E5E7EB", espessura: 0.2 });
      saida.push({ tipo: "texto", x: area.x - 1.5, y: y + 7 * PT / 3, texto: numeroLegivel(valor), tamanho: 7, ancora: "fim", cor: corTexto, negrito: false });
    }
  }
  const zero = (valor) => (horizontal ? area.x + (area.w * (valor - minimo)) / faixa : area.y + area.h - (area.h * (valor - minimo)) / faixa);
  // Rótulos das categorias.
  g.rotulos.forEach((rotulo, i) => {
    if (horizontal) {
      const y = area.y + (area.h * (i + 0.5)) / n;
      saida.push({ tipo: "texto", x: area.x - 1.5, y: y + 8 * PT / 3, texto: rotulo, tamanho: 8, ancora: "fim", cor: corTexto, negrito: false });
    } else {
      const x = area.x + (area.w * (i + 0.5)) / n;
      saida.push({ tipo: "texto", x, y: area.y + area.h + 8 * PT + 1, texto: rotulo, tamanho: 8, ancora: "meio", cor: corTexto, negrito: false });
    }
  });
  if (g.grafico === "linhas") {
    g.series.forEach((s, j) => {
      const cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.length];
      const pontos = s.valores.map((v, i) => [area.x + (area.w * (i + 0.5)) / n, zero(v)]);
      if (pontos.length > 1) saida.push({ tipo: "linha", pontos, cor, espessura: 0.6 });
      for (const [x, y] of pontos) saida.push({ tipo: "circulo", cx: x, cy: y, r: 0.9, cor });
    });
  } else {
    const grupo = (horizontal ? area.h : area.w) / n;
    const largura = (grupo * 0.7) / Math.max(1, g.series.length);
    g.series.forEach((s, j) => {
      const cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.length];
      s.valores.forEach((v, i) => {
        const inicio = grupo * i + grupo * 0.15 + largura * j;
        const a = zero(0);
        const b = zero(v);
        if (horizontal) saida.push({ tipo: "retangulo", x: Math.min(a, b), y: area.y + inicio, w: Math.abs(b - a), h: largura, cor });
        else saida.push({ tipo: "retangulo", x: area.x + inicio, y: Math.min(a, b), w: largura, h: Math.abs(b - a), cor });
      });
    });
  }
  // Eixos.
  if (horizontal) saida.push({ tipo: "linha", pontos: [[zero(0), area.y], [zero(0), area.y + area.h]], cor: "#6B7280", espessura: 0.3 });
  else saida.push({ tipo: "linha", pontos: [[area.x, zero(0)], [area.x + area.w, zero(0)]], cor: "#6B7280", espessura: 0.3 });
  return saida;
}

/** Ponto do círculo no ângulo (graus, 0 em cima, sentido horário). */
export function pontoNoCirculo(cx, cy, r, graus) {
  const rad = ((graus - 90) * Math.PI) / 180;
  return [cx + r * Math.cos(rad), cy + r * Math.sin(rad)];
}

// ---------------------------------------------------------------- HTML (imprimir e PDF)

function svgDasPrimitivas(primitivas, largura, altura, preenchimento, contorno, espessura) {
  let svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${num(largura)}mm" height="${num(altura)}mm" viewBox="0 0 ${num(largura)} ${num(altura)}">`;
  const tinta = (cor) => (cor ? ` fill="${cor}"` : ` fill="none"`);
  const traco = contorno ? ` stroke="${contorno}" stroke-width="${num(espessura * PT)}"` : "";
  for (const p of primitivas) {
    if (p.tipo === "retangulo") {
      svg += `<rect x="${num(p.x)}" y="${num(p.y)}" width="${num(p.w)}" height="${num(p.h)}"${p.raio ? ` rx="${num(p.raio)}"` : ""}${tinta(p.cor ?? preenchimento)}${p.cor ? "" : traco}/>`;
    } else if (p.tipo === "elipse") {
      svg += `<ellipse cx="${num(p.cx)}" cy="${num(p.cy)}" rx="${num(p.rx)}" ry="${num(p.ry)}"${tinta(preenchimento)}${traco}/>`;
    } else if (p.tipo === "poligono") {
      svg += `<polygon points="${p.pontos.map(([x, y]) => `${num(x)},${num(y)}`).join(" ")}"${tinta(preenchimento)}${traco}/>`;
    } else if (p.tipo === "linha") {
      const cor = p.cor ?? contorno ?? "#000000";
      const largura = p.espessura ?? espessura * PT;
      svg += `<polyline points="${p.pontos.map(([x, y]) => `${num(x)},${num(y)}`).join(" ")}" fill="none" stroke="${cor}" stroke-width="${num(largura)}"/>`;
    } else if (p.tipo === "circulo") {
      svg += `<circle cx="${num(p.cx)}" cy="${num(p.cy)}" r="${num(p.r)}" fill="${p.cor}"/>`;
    } else if (p.tipo === "setor") {
      if (p.fim - p.inicio >= 359.999) {
        svg += `<circle cx="${num(p.cx)}" cy="${num(p.cy)}" r="${num(p.r)}" fill="${p.cor}"/>`;
      } else {
        const [x0, y0] = pontoNoCirculo(p.cx, p.cy, p.r, p.inicio);
        const [x1, y1] = pontoNoCirculo(p.cx, p.cy, p.r, p.fim);
        const grande = p.fim - p.inicio > 180 ? 1 : 0;
        svg += `<path d="M${num(p.cx)} ${num(p.cy)} L${num(x0)} ${num(y0)} A${num(p.r)} ${num(p.r)} 0 ${grande} 1 ${num(x1)} ${num(y1)} Z" fill="${p.cor}" stroke="#FFFFFF" stroke-width="0.3"/>`;
      }
    } else if (p.tipo === "texto") {
      const ancora = p.ancora === "meio" ? "middle" : p.ancora === "fim" ? "end" : "start";
      svg += `<text x="${num(p.x)}" y="${num(p.y)}" font-size="${num(p.tamanho * PT)}" text-anchor="${ancora}" fill="${p.cor}"${p.negrito ? ' font-weight="bold"' : ""}>${escaparXml(p.texto)}</text>`;
    }
  }
  return `${svg}</svg>`;
}

function estiloDoTrecho(t) {
  const css = [];
  if (t.negrito) css.push("font-weight:bold");
  if (t.italico) css.push("font-style:italic");
  const decoracao = [t.sublinhado ? "underline" : "", t.tachado ? "line-through" : ""].filter(Boolean).join(" ");
  if (decoracao) css.push(`text-decoration:${decoracao}`);
  if (t.fonte) css.push(`font-family:'${t.fonte}'`);
  if (t.tamanho) css.push(`font-size:${num(t.tamanho)}pt`);
  if (t.cor) css.push(`color:${t.cor}`);
  if (t.realce) css.push(`background:${t.realce}`);
  return css.join(";");
}

export function htmlDosTrechos(trechos) {
  return trechos.map((t) => {
    const conteudo = escaparXml(t.texto).replace(/\n/g, "<br>");
    const estilo = estiloDoTrecho(t);
    return estilo ? `<span style="${estilo}">${conteudo}</span>` : conteudo;
  }).join("");
}

/** O desenho de uma forma em SVG, do mesmo jeito que sai no HTML e no PDF. */
export function svgDaForma(b) {
  const altura = b.forma === "linha" ? Math.max(b.altura, b.espessura * PT) : b.altura;
  return svgDasPrimitivas(geometriaDaForma(b.forma, b.largura, altura), b.largura, altura, b.preenchimento, b.contorno, b.espessura);
}

/** O desenho de um gráfico em SVG, do mesmo jeito que sai no HTML e no PDF. */
export function svgDoGrafico(b) {
  return svgDasPrimitivas(geometriaDoGrafico(b), b.largura, b.altura, null, null, 0);
}

const TAG = { normal: "p", titulo1: "h1", titulo2: "h2", titulo3: "h3", citacao: "blockquote" };
const ALINHA_CSS = { esquerda: "left", centro: "center", direita: "right", justificado: "justify" };

export function tamanhoDaPagina(pagina) {
  const [a, b] = PAGINAS[pagina.tamanho] ?? PAGINAS.A4;
  return pagina.orientacao === "paisagem" ? [b, a] : [a, b];
}

/** HTML completo do documento, pronto para imprimir ou virar PDF (cabeçalho, rodapé e número da página nas margens). */
export function paraHtml(doc) {
  const [largura, altura] = tamanhoDaPagina(doc.pagina);
  const m = doc.pagina.margens;
  const caixa = { esquerda: "left", centro: "center", direita: "right" };
  let pagina = `@page{size:${num(largura)}mm ${num(altura)}mm;margin:${num(m.topo)}mm ${num(m.direita)}mm ${num(m.baixo)}mm ${num(m.esquerda)}mm;`;
  if (doc.cabecalho.texto) pagina += `@top-${caixa[doc.cabecalho.alinhamento]}{content:${textoCss(doc.cabecalho.texto)};font-size:9pt;color:#4B5563}`;
  if (doc.rodape.texto || doc.rodape.numeroDePagina) {
    const partes = [];
    if (doc.rodape.texto) partes.push(textoCss(doc.rodape.texto));
    if (doc.rodape.texto && doc.rodape.numeroDePagina) partes.push('" · "');
    if (doc.rodape.numeroDePagina) partes.push('"Página " counter(page) " de " counter(pages)');
    pagina += `@bottom-${caixa[doc.rodape.alinhamento]}{content:${partes.join(" ")};font-size:9pt;color:#4B5563}`;
  }
  pagina += "}";
  const css = `${pagina}
body{margin:0;font-family:'${doc.estilo.fonte}',sans-serif;font-size:${num(doc.estilo.tamanho)}pt;line-height:${num(doc.estilo.entrelinhas)};color:#000000}
p,h1,h2,h3,blockquote{margin:0 0 6pt}
h1{font-size:20pt}h2{font-size:16pt}h3{font-size:13pt}
blockquote{margin-left:10mm;font-style:italic;color:#374151}
.item{display:flex;gap:2mm}.marca{flex:none;min-width:5mm}
table{border-collapse:collapse;width:100%;margin:0 0 6pt}td,th{border:0.5pt solid #6B7280;padding:1.5pt 4pt;vertical-align:top;text-align:left}th{background:#F3F4F6}
figure{margin:0 0 6pt}figcaption{font-size:9pt;font-style:italic;color:#4B5563}
hr{border:0;border-top:0.75pt solid #6B7280;margin:6pt 0}
.quebra{break-after:page}`;
  const numeros = numeracao(doc.blocos);
  const marcadores = ["•", "◦", "▪", "•", "◦"];
  let corpo = "";
  doc.blocos.forEach((b, i) => {
    const alinha = (a) => ` style="text-align:${ALINHA_CSS[a] ?? "left"}"`;
    if (b.tipo === "paragrafo") {
      const tag = TAG[b.estilo] ?? "p";
      const conteudo = htmlDosTrechos(b.trechos) || "<br>";
      if (b.lista) {
        const marca = b.lista === "numerada" ? `${numeros[i]}.` : marcadores[b.nivel];
        corpo += `<div class="item" style="margin-left:${num(6 * b.nivel)}mm"><span class="marca">${marca}</span><${tag}${alinha(b.alinhamento)}>${conteudo}</${tag}></div>\n`;
      } else {
        const recuo = b.nivel ? `;margin-left:${num(10 * b.nivel)}mm` : "";
        corpo += `<${tag} style="text-align:${ALINHA_CSS[b.alinhamento]}${recuo}">${conteudo}</${tag}>\n`;
      }
    } else if (b.tipo === "imagem") {
      const midia = doc.midias[b.midia];
      const legenda = b.legenda ? `<figcaption>${escaparXml(b.legenda)}</figcaption>` : "";
      corpo += `<figure${alinha(b.alinhamento)}><img src="data:${midia.tipo};base64,${midia.dados}" style="width:${num(b.largura)}mm;height:${num(b.altura)}mm" alt="${escaparXml(b.legenda)}">${legenda}</figure>\n`;
    } else if (b.tipo === "tabela") {
      corpo += "<table>";
      b.celulas.forEach((linha, l) => {
        const cela = b.cabecalho && l === 0 ? "th" : "td";
        corpo += `<tr>${linha.map((c) => `<${cela}>${escaparXml(c).replace(/\n/g, "<br>")}</${cela}>`).join("")}</tr>`;
      });
      corpo += "</table>\n";
    } else if (b.tipo === "forma") {
      const altura = b.forma === "linha" ? Math.max(b.altura, b.espessura * PT) : b.altura;
      corpo += `<div${alinha(b.alinhamento)}>${svgDasPrimitivas(geometriaDaForma(b.forma, b.largura, altura), b.largura, altura, b.preenchimento, b.contorno, b.espessura)}</div>\n`;
    } else if (b.tipo === "grafico") {
      corpo += `<div${alinha(b.alinhamento)}>${svgDasPrimitivas(geometriaDoGrafico(b), b.largura, b.altura, null, null, 0)}</div>\n`;
    } else if (b.tipo === "quebra") {
      corpo += '<div class="quebra"></div>\n';
    } else if (b.tipo === "divisor") {
      corpo += "<hr>\n";
    }
  });
  return `<!DOCTYPE html>\n<html lang="pt-BR"><head><meta charset="utf-8"><title>${escaparXml(doc.titulo)}</title><style>${css}</style></head><body>\n${corpo}</body></html>\n`;
}

// ---------------------------------------------------------------- DOCX

const MM_TWIP = 56.6929133858; // 1 mm em vigésimos de ponto
const MM_EMU = 36000;
const twip = (mm) => Math.round(mm * MM_TWIP);
const emu = (mm) => Math.round(mm * MM_EMU);
const JC = { esquerda: "left", centro: "center", direita: "right", justificado: "both" };
const ESTILO_DOCX = { titulo1: "Heading1", titulo2: "Heading2", titulo3: "Heading3", citacao: "Quote" };
const GEOMETRIA_DOCX = {
  retangulo: "rect", "retangulo-arredondado": "roundRect", elipse: "ellipse", triangulo: "triangle",
  losango: "diamond", seta: "rightArrow", estrela: "star5", linha: "line",
};
const EXTENSAO = { "image/png": "png", "image/jpeg": "jpeg", "image/gif": "gif" };

const NS_DOC = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape" xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" mc:Ignorable="wps"';
const XML = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n';

function runsDocx(trechos, extra = "") {
  return trechos.map((t) => {
    let pr = extra;
    if (t.fonte) pr += `<w:rFonts w:ascii="${escaparXml(t.fonte)}" w:hAnsi="${escaparXml(t.fonte)}" w:cs="${escaparXml(t.fonte)}"/>`;
    if (t.negrito) pr += "<w:b/>";
    if (t.italico) pr += "<w:i/>";
    if (t.tachado) pr += "<w:strike/>";
    if (t.cor) pr += `<w:color w:val="${t.cor.slice(1)}"/>`;
    if (t.tamanho) pr += `<w:sz w:val="${Math.round(t.tamanho * 2)}"/><w:szCs w:val="${Math.round(t.tamanho * 2)}"/>`;
    if (t.realce) pr += `<w:shd w:val="clear" w:color="auto" w:fill="${t.realce.slice(1)}"/>`;
    if (t.sublinhado) pr += '<w:u w:val="single"/>';
    const partes = t.texto.split(/(\n|\t)/);
    const conteudo = partes.map((p) => (p === "\n" ? "<w:br/>" : p === "\t" ? "<w:tab/>" : p ? `<w:t xml:space="preserve">${escaparXml(p)}</w:t>` : "")).join("");
    return `<w:r>${pr ? `<w:rPr>${pr}</w:rPr>` : ""}${conteudo}</w:r>`;
  }).join("");
}

function desenhoInline(id, larguraMm, alturaMm, grafico) {
  return `<w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="${emu(larguraMm)}" cy="${emu(alturaMm)}"/><wp:docPr id="${id}" name="Objeto ${id}"/><a:graphic>${grafico}</a:graphic></wp:inline></w:drawing></w:r>`;
}

function graficoDocx(g) {
  const seriesXml = g.series.map((s, j) => {
    const cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.length].slice(1);
    const cat = `<c:cat><c:strLit><c:ptCount val="${g.rotulos.length}"/>${g.rotulos.map((r, i) => `<c:pt idx="${i}"><c:v>${escaparXml(r)}</c:v></c:pt>`).join("")}</c:strLit></c:cat>`;
    const val = `<c:val><c:numLit><c:formatCode>General</c:formatCode><c:ptCount val="${s.valores.length}"/>${s.valores.map((v, i) => `<c:pt idx="${i}"><c:v>${num(v)}</c:v></c:pt>`).join("")}</c:numLit></c:val>`;
    const pontos = g.grafico === "pizza"
      ? g.rotulos.map((_, i) => `<c:dPt><c:idx val="${i}"/><c:bubble3D val="0"/><c:spPr><a:solidFill><a:srgbClr val="${CORES_DAS_SERIES[i % CORES_DAS_SERIES.length].slice(1)}"/></a:solidFill></c:spPr></c:dPt>`).join("")
      : "";
    const visual = g.grafico === "linhas"
      ? `<c:spPr><a:ln w="22225"><a:solidFill><a:srgbClr val="${cor}"/></a:solidFill></a:ln></c:spPr><c:marker><c:symbol val="circle"/><c:size val="5"/></c:marker>`
      : g.grafico === "pizza" ? "" : `<c:spPr><a:solidFill><a:srgbClr val="${cor}"/></a:solidFill></c:spPr><c:invertIfNegative val="0"/>`;
    return `<c:ser><c:idx val="${j}"/><c:order val="${j}"/><c:tx><c:v>${escaparXml(s.nome)}</c:v></c:tx>${visual}${pontos}${cat}${val}${g.grafico === "linhas" ? '<c:smooth val="0"/>' : ""}</c:ser>`;
  }).join("");
  const eixos = '<c:axId val="111111111"/><c:axId val="222222222"/>';
  let tipo;
  if (g.grafico === "pizza") tipo = `<c:pieChart><c:varyColors val="1"/>${seriesXml}<c:firstSliceAng val="0"/></c:pieChart>`;
  else if (g.grafico === "linhas") tipo = `<c:lineChart><c:grouping val="standard"/><c:varyColors val="0"/>${seriesXml}<c:marker val="1"/>${eixos}</c:lineChart>`;
  else tipo = `<c:barChart><c:barDir val="${g.grafico === "barras" ? "bar" : "col"}"/><c:grouping val="clustered"/><c:varyColors val="0"/>${seriesXml}<c:gapWidth val="80"/>${eixos}</c:barChart>`;
  const eixosXml = g.grafico === "pizza" ? "" :
    `<c:catAx><c:axId val="111111111"/><c:scaling><c:orientation val="minMax"/></c:scaling><c:delete val="0"/><c:axPos val="${g.grafico === "barras" ? "l" : "b"}"/><c:numFmt formatCode="General" sourceLinked="0"/><c:tickLblPos val="nextTo"/><c:crossAx val="222222222"/><c:crosses val="autoZero"/><c:auto val="1"/><c:lblAlgn val="ctr"/><c:lblOffset val="100"/></c:catAx>` +
    `<c:valAx><c:axId val="222222222"/><c:scaling><c:orientation val="minMax"/></c:scaling><c:delete val="0"/><c:axPos val="${g.grafico === "barras" ? "b" : "l"}"/><c:majorGridlines/><c:numFmt formatCode="General" sourceLinked="0"/><c:tickLblPos val="nextTo"/><c:crossAx val="111111111"/><c:crosses val="autoZero"/><c:crossBetween val="between"/></c:valAx>`;
  const titulo = g.titulo
    ? `<c:title><c:tx><c:rich><a:bodyPr/><a:p><a:r><a:t>${escaparXml(g.titulo)}</a:t></a:r></a:p></c:rich></c:tx><c:overlay val="0"/></c:title><c:autoTitleDeleted val="0"/>`
    : '<c:autoTitleDeleted val="1"/>';
  return `${XML}<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><c:roundedCorners val="0"/><c:chart>${titulo}<c:plotArea><c:layout/>${tipo}${eixosXml}</c:plotArea><c:legend><c:legendPos val="b"/><c:overlay val="0"/></c:legend><c:plotVisOnly val="1"/></c:chart></c:chartSpace>`;
}

/**
 * Partes do arquivo DOCX: { caminho: texto } e as imagens { caminho, midia }. O cliente junta
 * tudo num ZIP e acrescenta o próprio documento do editor em slt/documento.json (já referenciado
 * em _rels/.rels), para reabrir com toda a edição; o Word ignora essa parte.
 */
export function paraDocx(doc) {
  const arquivos = {};
  const imagens = [];
  const rels = [
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>',
    '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>',
    '<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>',
  ];
  const tipos = [];
  let proximaRel = 4;
  let proximoDesenho = 1;
  let proximoGrafico = 1;
  const midiasUsadas = new Map();
  // Cada lista numerada (sequência sem interrupção) ganha a sua numeração no Word, recomeçando do 1.
  const numIds = [];
  let numerada = 0;
  let anterior = false;
  for (const b of doc.blocos) {
    const esta = b.tipo === "paragrafo" && b.lista === "numerada";
    if (esta && !anterior) numerada += 1;
    numIds.push(esta ? numerada + 1 : 0);
    anterior = esta;
  }
  const [largura, altura] = tamanhoDaPagina(doc.pagina);
  const util = largura - doc.pagina.margens.esquerda - doc.pagina.margens.direita;
  let corpo = "";
  for (const [i, b] of doc.blocos.entries()) {
    if (b.tipo === "paragrafo") {
      let pr = "";
      if (ESTILO_DOCX[b.estilo]) pr += `<w:pStyle w:val="${ESTILO_DOCX[b.estilo]}"/>`;
      else if (b.lista) pr += '<w:pStyle w:val="ListParagraph"/>';
      if (b.lista) pr += `<w:numPr><w:ilvl w:val="${b.nivel}"/><w:numId w:val="${b.lista === "numerada" ? numIds[i] : 1}"/></w:numPr>`;
      else if (b.nivel) pr += `<w:ind w:left="${twip(10 * b.nivel)}"/>`;
      if (b.alinhamento !== "esquerda") pr += `<w:jc w:val="${JC[b.alinhamento]}"/>`;
      corpo += `<w:p>${pr ? `<w:pPr>${pr}</w:pPr>` : ""}${runsDocx(b.trechos)}</w:p>`;
    } else if (b.tipo === "imagem") {
      let rel = midiasUsadas.get(b.midia);
      if (!rel) {
        const midia = doc.midias[b.midia];
        const caminho = `media/${b.midia}.${EXTENSAO[midia.tipo]}`;
        rel = `rId${proximaRel++}`;
        midiasUsadas.set(b.midia, rel);
        rels.push(`<Relationship Id="${rel}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="${caminho}"/>`);
        imagens.push({ caminho: `word/${caminho}`, midia: b.midia });
      }
      const id = proximoDesenho++;
      const grafico = `<a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic><pic:nvPicPr><pic:cNvPr id="${id}" name="Imagem ${id}"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="${rel}"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="${emu(b.largura)}" cy="${emu(b.altura)}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData>`;
      corpo += `<w:p><w:pPr><w:jc w:val="${JC[b.alinhamento]}"/></w:pPr>${desenhoInline(id, b.largura, b.altura, grafico)}</w:p>`;
      if (b.legenda) corpo += `<w:p><w:pPr><w:pStyle w:val="Caption"/><w:jc w:val="${JC[b.alinhamento]}"/></w:pPr>${runsDocx([{ texto: b.legenda }])}</w:p>`;
    } else if (b.tipo === "tabela") {
      const colunas = b.celulas[0].length;
      const coluna = Math.floor(twip(util) / colunas);
      corpo += `<w:tbl><w:tblPr><w:tblStyle w:val="TableGrid"/><w:tblW w:w="${coluna * colunas}" w:type="dxa"/><w:tblLook w:val="04A0" w:firstRow="1" w:lastRow="0" w:firstColumn="0" w:lastColumn="0" w:noHBand="0" w:noVBand="1"/></w:tblPr><w:tblGrid>${`<w:gridCol w:w="${coluna}"/>`.repeat(colunas)}</w:tblGrid>`;
      b.celulas.forEach((linha, l) => {
        const cabecalho = b.cabecalho && l === 0;
        corpo += `<w:tr>${cabecalho ? "<w:trPr><w:tblHeader/></w:trPr>" : ""}${linha.map((c) => `<w:tc><w:tcPr><w:tcW w:w="${coluna}" w:type="dxa"/>${cabecalho ? '<w:shd w:val="clear" w:color="auto" w:fill="F3F4F6"/>' : ""}</w:tcPr><w:p>${c ? runsDocx([{ texto: c, negrito: cabecalho }]) : ""}</w:p></w:tc>`).join("")}</w:tr>`;
      });
      corpo += "</w:tbl>";
    } else if (b.tipo === "forma") {
      const id = proximoDesenho++;
      const altura = b.forma === "linha" ? Math.max(b.altura, 0.5) : b.altura;
      const preenchimento = b.preenchimento && b.forma !== "linha" ? `<a:solidFill><a:srgbClr val="${b.preenchimento.slice(1)}"/></a:solidFill>` : "<a:noFill/>";
      const contorno = b.espessura > 0 ? `<a:ln w="${Math.round(b.espessura * 12700)}"><a:solidFill><a:srgbClr val="${b.contorno.slice(1)}"/></a:solidFill></a:ln>` : "<a:ln><a:noFill/></a:ln>";
      const grafico = `<a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"><wps:wsp><wps:cNvSpPr/><wps:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="${emu(b.largura)}" cy="${emu(altura)}"/></a:xfrm><a:prstGeom prst="${GEOMETRIA_DOCX[b.forma]}"><a:avLst/></a:prstGeom>${preenchimento}${contorno}</wps:spPr><wps:bodyPr/></wps:wsp></a:graphicData>`;
      corpo += `<w:p><w:pPr><w:jc w:val="${JC[b.alinhamento]}"/></w:pPr><mc:AlternateContent><mc:Choice Requires="wps">${desenhoInline(id, b.largura, altura, grafico)}</mc:Choice></mc:AlternateContent></w:p>`;
    } else if (b.tipo === "grafico") {
      const id = proximoDesenho++;
      const n = proximoGrafico++;
      const rel = `rId${proximaRel++}`;
      rels.push(`<Relationship Id="${rel}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="charts/chart${n}.xml"/>`);
      tipos.push(`<Override PartName="/word/charts/chart${n}.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.chart+xml"/>`);
      arquivos[`word/charts/chart${n}.xml`] = graficoDocx(b);
      const grafico = `<a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/chart"><c:chart r:id="${rel}"/></a:graphicData>`;
      corpo += `<w:p><w:pPr><w:jc w:val="${JC[b.alinhamento]}"/></w:pPr>${desenhoInline(id, b.largura, b.altura, grafico)}</w:p>`;
    } else if (b.tipo === "quebra") {
      corpo += '<w:p><w:r><w:br w:type="page"/></w:r></w:p>';
    } else if (b.tipo === "divisor") {
      corpo += '<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="6" w:space="1" w:color="6B7280"/></w:pBdr></w:pPr></w:p>';
    }
  }
  let referencias = "";
  const relCabecalho = `rId${proximaRel++}`;
  const relRodape = `rId${proximaRel++}`;
  if (doc.cabecalho.texto) {
    rels.push(`<Relationship Id="${relCabecalho}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>`);
    tipos.push('<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>');
    arquivos["word/header1.xml"] = `${XML}<w:hdr ${NS_DOC}><w:p><w:pPr><w:pStyle w:val="Header"/><w:jc w:val="${JC[doc.cabecalho.alinhamento]}"/></w:pPr>${runsDocx([{ texto: doc.cabecalho.texto }])}</w:p></w:hdr>`;
    referencias += `<w:headerReference w:type="default" r:id="${relCabecalho}"/>`;
  }
  if (doc.rodape.texto || doc.rodape.numeroDePagina) {
    rels.push(`<Relationship Id="${relRodape}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>`);
    tipos.push('<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>');
    let conteudo = doc.rodape.texto ? runsDocx([{ texto: doc.rodape.texto }]) : "";
    if (doc.rodape.texto && doc.rodape.numeroDePagina) conteudo += runsDocx([{ texto: " · " }]);
    if (doc.rodape.numeroDePagina) {
      conteudo += `${runsDocx([{ texto: "Página " }])}<w:fldSimple w:instr=" PAGE "><w:r><w:t>1</w:t></w:r></w:fldSimple>${runsDocx([{ texto: " de " }])}<w:fldSimple w:instr=" NUMPAGES "><w:r><w:t>1</w:t></w:r></w:fldSimple>`;
    }
    arquivos["word/footer1.xml"] = `${XML}<w:ftr ${NS_DOC}><w:p><w:pPr><w:pStyle w:val="Footer"/><w:jc w:val="${JC[doc.rodape.alinhamento]}"/></w:pPr>${conteudo}</w:p></w:ftr>`;
    referencias += `<w:footerReference w:type="default" r:id="${relRodape}"/>`;
  }
  const m = doc.pagina.margens;
  const orientacao = doc.pagina.orientacao === "paisagem" ? ' w:orient="landscape"' : "";
  corpo += `<w:sectPr>${referencias}<w:pgSz w:w="${twip(largura)}" w:h="${twip(altura)}"${orientacao}/><w:pgMar w:top="${twip(m.topo)}" w:right="${twip(m.direita)}" w:bottom="${twip(m.baixo)}" w:left="${twip(m.esquerda)}" w:header="567" w:footer="567" w:gutter="0"/></w:sectPr>`;
  arquivos["word/document.xml"] = `${XML}<w:document ${NS_DOC}><w:body>${corpo}</w:body></w:document>`;

  const fonte = escaparXml(doc.estilo.fonte);
  const tamanho = Math.round(doc.estilo.tamanho * 2);
  const linha = Math.round(240 * doc.estilo.entrelinhas);
  const titulo = (id, nome, sz, extra = "") => `<w:style w:type="paragraph" w:styleId="${id}"><w:name w:val="${nome}"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="120"/>${extra}</w:pPr><w:rPr><w:b/><w:sz w:val="${sz}"/><w:szCs w:val="${sz}"/></w:rPr></w:style>`;
  arquivos["word/styles.xml"] = `${XML}<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="${fonte}" w:hAnsi="${fonte}" w:cs="${fonte}" w:eastAsia="${fonte}"/><w:sz w:val="${tamanho}"/><w:szCs w:val="${tamanho}"/><w:lang w:val="pt-BR"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="${linha}" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>` +
    '<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>' +
    titulo("Heading1", "heading 1", 40, '<w:outlineLvl w:val="0"/>') + titulo("Heading2", "heading 2", 32, '<w:outlineLvl w:val="1"/>') + titulo("Heading3", "heading 3", 26, '<w:outlineLvl w:val="2"/>') +
    '<w:style w:type="paragraph" w:styleId="Quote"><w:name w:val="Quote"/><w:basedOn w:val="Normal"/><w:qFormat/><w:pPr><w:ind w:left="567"/></w:pPr><w:rPr><w:i/><w:color w:val="374151"/></w:rPr></w:style>' +
    '<w:style w:type="paragraph" w:styleId="Caption"><w:name w:val="caption"/><w:basedOn w:val="Normal"/><w:qFormat/><w:rPr><w:i/><w:color w:val="4B5563"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr></w:style>' +
    '<w:style w:type="paragraph" w:styleId="ListParagraph"><w:name w:val="List Paragraph"/><w:basedOn w:val="Normal"/><w:qFormat/><w:pPr><w:spacing w:after="60"/></w:pPr></w:style>' +
    '<w:style w:type="paragraph" w:styleId="Header"><w:name w:val="header"/><w:basedOn w:val="Normal"/><w:rPr><w:color w:val="4B5563"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr></w:style>' +
    '<w:style w:type="paragraph" w:styleId="Footer"><w:name w:val="footer"/><w:basedOn w:val="Normal"/><w:rPr><w:color w:val="4B5563"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr></w:style>' +
    '<w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4" w:space="0" w:color="6B7280"/><w:left w:val="single" w:sz="4" w:space="0" w:color="6B7280"/><w:bottom w:val="single" w:sz="4" w:space="0" w:color="6B7280"/><w:right w:val="single" w:sz="4" w:space="0" w:color="6B7280"/><w:insideH w:val="single" w:sz="4" w:space="0" w:color="6B7280"/><w:insideV w:val="single" w:sz="4" w:space="0" w:color="6B7280"/></w:tblBorders><w:tblCellMar><w:left w:w="80" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style></w:styles>';

  const niveis = (formato, textos) => textos.map((t, n) =>
    `<w:lvl w:ilvl="${n}"><w:start w:val="1"/><w:numFmt w:val="${formato}"/><w:lvlText w:val="${t}"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="${360 + 360 * (n + 1)}" w:hanging="360"/></w:pPr></w:lvl>`).join("");
  let numeracaoXml = `${XML}<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">` +
    `<w:abstractNum w:abstractNumId="0"><w:multiLevelType w:val="hybridMultilevel"/>${niveis("bullet", ["•", "◦", "▪", "•", "◦"])}</w:abstractNum>` +
    `<w:abstractNum w:abstractNumId="1"><w:multiLevelType w:val="hybridMultilevel"/>${niveis("decimal", ["%1.", "%2.", "%3.", "%4.", "%5."])}</w:abstractNum>` +
    '<w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>';
  const listas = Math.max(1, numerada);
  for (let n = 1; n <= listas; n += 1) {
    numeracaoXml += `<w:num w:numId="${n + 1}"><w:abstractNumId w:val="1"/><w:lvlOverride w:ilvl="0"><w:startOverride w:val="1"/></w:lvlOverride></w:num>`;
  }
  arquivos["word/numbering.xml"] = `${numeracaoXml}</w:numbering>`;
  arquivos["word/settings.xml"] = `${XML}<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:defaultTabStop w:val="709"/><w:characterSpacingControl w:val="doNotCompress"/><w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>`;
  arquivos["word/_rels/document.xml.rels"] = `${XML}<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${rels.join("")}</Relationships>`;
  arquivos["docProps/core.xml"] = `${XML}<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>${escaparXml(doc.titulo)}</dc:title><dc:creator>Smells Like Tech Converter</dc:creator></cp:coreProperties>`;
  arquivos["_rels/.rels"] = `${XML}<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/><Relationship Id="rId3" Type="https://smellsliketech.com.br/2026/relationships/documento" Target="${PARTE_DO_EDITOR}"/></Relationships>`;
  arquivos["[Content_Types].xml"] = `${XML}<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/><Default Extension="jpeg" ContentType="image/jpeg"/><Default Extension="gif" ContentType="image/gif"/><Default Extension="json" ContentType="application/json"/>` +
    '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/><Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>' +
    `${tipos.join("")}</Types>`;
  return { arquivos, imagens };
}
