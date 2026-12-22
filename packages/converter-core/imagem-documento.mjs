/**
 * Editor de imagem (SLT Image Studio): o documento `.sltimage` versão 2 e a matemática de pixel
 * que precisa dar o mesmo resultado no site, no Windows e no Android.
 *
 * O desenho (transformações, modos de mistura, formas, texto) é do Skia de cada cliente
 * (Canvas 2D, SkiaSharp, Canvas do Android): os três seguem os modos de mistura do W3C. O que o
 * Skia não faz igual em todo lugar — ajustes de luz e cor, curvas, HSL por faixa, vinheta,
 * granulação, nitidez, desfoque e máscaras por gradiente — sai daqui, com espelhos em
 * Engine.Image/ImageAdjustments.cs (Windows/plugin) e imagem/AjustesDaImagem.kt (Android),
 * conferidos por imagem-casos.json (docs/image-editor/ADR-RENDER.md).
 *
 * Versão 1 (só foto e texto, três ajustes) continua abrindo: `migrar` a traz para a 2.
 */

export const VERSAO_DO_DOCUMENTO = 2;

export const TIPOS_DE_CAMADA = ["foto", "texto", "forma"];
/** Modos de mistura (W3C Compositing, os mesmos nomes do Canvas 2D). */
export const MISTURAS = ["normal", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn",
  "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity"];
export const ROTULOS_DAS_MISTURAS = {
  normal: "Normal", multiply: "Multiplicar", screen: "Tela", overlay: "Sobrepor", darken: "Escurecer", lighten: "Clarear",
  "color-dodge": "Subexposição de cor", "color-burn": "Superexposição de cor", "hard-light": "Luz direta", "soft-light": "Luz suave",
  difference: "Diferença", exclusion: "Exclusão", hue: "Matiz", saturation: "Saturação", color: "Cor", luminosity: "Luminosidade",
};
export const FORMAS = ["retangulo", "elipse", "linha", "seta", "poligono"];
export const FONTES = ["sans", "serif", "mono", "display"];
export const ALINHAMENTOS = ["esquerda", "centro", "direita"];
/** As oito faixas do HSL por cor, com o centro de cada uma (graus). */
export const FAIXAS_HSL = [
  { id: "vermelho", centro: 0 }, { id: "laranja", centro: 30 }, { id: "amarelo", centro: 60 }, { id: "verde", centro: 120 },
  { id: "aqua", centro: 180 }, { id: "azul", centro: 240 }, { id: "roxo", centro: 270 }, { id: "magenta", centro: 300 },
];

/** Os ajustes de uma camada, todos neutros. Os limites de cada um estão em LIMITES_DOS_AJUSTES. */
export const AJUSTES_NEUTROS = {
  exposicao: 0, brilho: 0, contraste: 1, saturacao: 1, vibrance: 0, temperatura: 0, matiz: 0,
  realces: 0, sombras: 0, brancos: 0, pretos: 0, gama: 1,
  curvas: null, hsl: null, vinheta: 0, granulacao: 0, nitidez: 0, desfoque: 0,
};
export const LIMITES_DOS_AJUSTES = {
  exposicao: [-4, 4], brilho: [-1, 1], contraste: [0, 4], saturacao: [0, 4], vibrance: [-1, 1], temperatura: [-1, 1], matiz: [-1, 1],
  realces: [-1, 1], sombras: [-1, 1], brancos: [-1, 1], pretos: [-1, 1], gama: [0.1, 10],
  vinheta: [-1, 1], granulacao: [0, 1], nitidez: [0, 2], desfoque: [0, 100],
};

const ID = /^[a-zA-Z0-9-]{1,64}$/;
const COR = /^#[\da-f]{6}([\da-f]{2})?$/i;
const entre = (n, min, max) => typeof n === "number" && Number.isFinite(n) && n >= min && n <= max;

/* ------------------------------------------------------------------ documento */

export function camadaNova(tipo, nome, id) {
  const base = { id, nome, tipo, visivel: true, bloqueada: false, opacidade: 1, mistura: "normal", recorte: false,
    x: 0, y: 0, escala: 1, angulo: 0, perspectiva: null, ajustes: { ...AJUSTES_NEUTROS }, mascara: null };
  if (tipo === "texto") return { ...base, texto: "Texto", cor: "#ffffff", tamanho: 48, fonte: "sans", negrito: false, italico: false,
    alinhamento: "esquerda", entrelinha: 1.2, contorno: null, sombra: null };
  if (tipo === "forma") return { ...base, cor: "#ffffff", forma: { tipo: "retangulo", largura: 200, altura: 120, preenchimento: "#ff7a00", traco: null, raio: 0, pontos: null } };
  return { ...base, asset: "" };
}

/** Versão 1 → 2: os três ajustes vão para `ajustes`, e o resto recebe o neutro. */
export function migrar(doc) {
  if (!doc || typeof doc !== "object") throw new Error("Documento de imagem incompatível.");
  if (doc.schemaVersion === VERSAO_DO_DOCUMENTO) {
    // O Windows e o Android podem omitir os campos opcionais nulos: completa com o neutro.
    if (!Array.isArray(doc.layers) || !doc.canvas || typeof doc.canvas !== "object") throw new Error("Documento de imagem incompatível.");
    return {
      ...doc,
      canvas: { ...doc.canvas, fundo: doc.canvas.fundo ?? null },
      layers: doc.layers.map((c) => {
        if (!c || typeof c !== "object") return c;
        const nova = camadaNova(c.tipo, c.nome, c.id);
        const camada = { ...nova, ...c, ajustes: { ...AJUSTES_NEUTROS, ...(c.ajustes ?? {}) } };
        for (const k of ["perspectiva", "mascara", "contorno", "sombra"]) if (k in nova || k === "perspectiva" || k === "mascara") camada[k] = c[k] ?? null;
        for (const k of ["curvas", "hsl"]) camada.ajustes[k] = c.ajustes?.[k] ?? null;
        if (c.tipo === "forma" && c.forma && typeof c.forma === "object")
          camada.forma = { preenchimento: null, traco: null, raio: 0, pontos: null, ...c.forma };
        return camada;
      }),
    };
  }
  if (doc.schemaVersion !== 1 || !Array.isArray(doc.layers)) throw new Error("Documento de imagem incompatível.");
  return {
    ...doc,
    schemaVersion: VERSAO_DO_DOCUMENTO,
    canvas: { ...doc.canvas, fundo: null },
    layers: doc.layers.map((c) => {
      const { exposicao = 0, contraste = 1, saturacao = 1, ...resto } = c;
      const nova = camadaNova(c.tipo, c.nome, c.id);
      return { ...nova, ...resto, ajustes: { ...AJUSTES_NEUTROS, exposicao, contraste, saturacao } };
    }),
  };
}

function conferirAjustes(a) {
  if (!a || typeof a !== "object") return false;
  for (const [k, [min, max]] of Object.entries(LIMITES_DOS_AJUSTES)) if (!entre(a[k], min, max)) return false;
  if (a.curvas !== null) {
    if (typeof a.curvas !== "object") return false;
    for (const canal of ["rgb", "r", "g", "b"]) {
      const pontos = a.curvas[canal];
      if (pontos === undefined || pontos === null) continue;
      if (!Array.isArray(pontos) || pontos.length < 2 || pontos.length > 16) return false;
      let anterior = -1;
      for (const p of pontos) {
        if (!Array.isArray(p) || p.length !== 2 || !entre(p[0], 0, 1) || !entre(p[1], 0, 1) || p[0] <= anterior) return false;
        anterior = p[0];
      }
    }
  }
  if (a.hsl !== null && (!Array.isArray(a.hsl) || a.hsl.length !== FAIXAS_HSL.length ||
      !a.hsl.every((f) => f && entre(f.h, -180, 180) && entre(f.s, -1, 1) && entre(f.l, -1, 1)))) return false;
  return true;
}

function conferirMascara(m, canvas) {
  if (m === null) return true;
  if (!m || typeof m !== "object" || typeof m.invertida !== "boolean") return false;
  const lado = 4 * Math.max(canvas.width, canvas.height);
  const ponto = (v) => entre(v, -lado, lado);
  if (m.tipo === "linear") return ponto(m.x0) && ponto(m.y0) && ponto(m.x1) && ponto(m.y1);
  if (m.tipo === "radial") return ponto(m.cx) && ponto(m.cy) && entre(m.rx, 1, lado) && entre(m.ry, 1, lado) && entre(m.suavidade, 0, 1);
  if (m.tipo === "pincel") {
    if (!Array.isArray(m.tracos) || m.tracos.length > 512) return false;
    let pontos = 0;
    for (const t of m.tracos) {
      if (!t || !entre(t.raio, 1, 2048) || !entre(t.dureza, 0, 1) || typeof t.apagar !== "boolean" || !Array.isArray(t.pontos)) return false;
      pontos += t.pontos.length;
      if (pontos > 20000 || !t.pontos.every((p) => Array.isArray(p) && p.length === 2 && ponto(p[0]) && ponto(p[1]))) return false;
    }
    return true;
  }
  return false;
}

/** Confere tudo o que vem de fora (projeto aberto de outro aparelho). Lança se algo não fecha. */
export function conferirDocumento(doc) {
  const falha = (motivo) => { throw new Error(`Documento de imagem incompatível: ${motivo}.`); };
  if (!doc || doc.schemaVersion !== VERSAO_DO_DOCUMENTO) falha("versão");
  if (typeof doc.documentId !== "string" || !ID.test(doc.documentId) || typeof doc.title !== "string" || doc.title.length > 512) falha("identificação");
  const c = doc.canvas;
  if (!c || c.colorSpace !== "sRGB" || !["RGBA8", "RGBA16"].includes(c.pixelFormat) || !Number.isInteger(c.width) || !Number.isInteger(c.height) ||
      !entre(c.width, 1, 16384) || !entre(c.height, 1, 16384) || c.width * c.height > 16 * 1024 ** 2 ||
      !(c.fundo === null || (typeof c.fundo === "string" && COR.test(c.fundo)))) falha("tela");
  if (!Array.isArray(doc.layers) || doc.layers.length > 64) falha("camadas");
  const ids = new Set();
  for (const l of doc.layers) {
    if (!l || typeof l.id !== "string" || !ID.test(l.id) || ids.has(l.id) || typeof l.nome !== "string" || l.nome.length > 512) falha("camada");
    if (!TIPOS_DE_CAMADA.includes(l.tipo) || typeof l.visivel !== "boolean" || typeof l.bloqueada !== "boolean" || typeof l.recorte !== "boolean") falha("camada");
    if (!MISTURAS.includes(l.mistura) || !entre(l.opacidade, 0, 1) || !entre(l.x, -32768, 32768) || !entre(l.y, -32768, 32768) ||
        !entre(l.escala, 0.01, 16) || !entre(l.angulo, -360, 360)) falha(`transformação de ${l.nome}`);
    if (l.perspectiva !== null && (!Array.isArray(l.perspectiva) || l.perspectiva.length !== 8 || !l.perspectiva.every((v) => entre(v, -32768, 32768)))) falha("perspectiva");
    if (!conferirAjustes(l.ajustes)) falha(`ajustes de ${l.nome}`);
    if (!conferirMascara(l.mascara, c)) falha(`máscara de ${l.nome}`);
    if (l.tipo === "foto" && !/^[a-f0-9]{64}$/.test(l.asset ?? "")) falha("foto");
    if (l.tipo === "texto" && (typeof l.texto !== "string" || l.texto.length > 4096 || !COR.test(l.cor) || !entre(l.tamanho, 1, 4096) ||
        !FONTES.includes(l.fonte) || !ALINHAMENTOS.includes(l.alinhamento) || typeof l.negrito !== "boolean" || typeof l.italico !== "boolean" ||
        !entre(l.entrelinha, 0.5, 4) ||
        !(l.contorno === null || (COR.test(l.contorno?.cor ?? "") && entre(l.contorno.largura, 0, 256))) ||
        !(l.sombra === null || (COR.test(l.sombra?.cor ?? "") && entre(l.sombra.x, -512, 512) && entre(l.sombra.y, -512, 512) && entre(l.sombra.desfoque, 0, 256))))) falha("texto");
    if (l.tipo === "forma") {
      const f = l.forma;
      if (!f || !FORMAS.includes(f.tipo) || !entre(f.largura, 1, 32768) || !entre(f.altura, 0, 32768) || !entre(f.raio, 0, 16384) ||
          !(f.preenchimento === null || COR.test(f.preenchimento)) ||
          !(f.traco === null || (COR.test(f.traco?.cor ?? "") && entre(f.traco.largura, 0.5, 512))) ||
          !(f.pontos === null || (Array.isArray(f.pontos) && f.pontos.length >= 3 && f.pontos.length <= 256 &&
            f.pontos.every((p) => Array.isArray(p) && entre(p[0], 0, 1) && entre(p[1], 0, 1)))) ||
          (f.tipo === "poligono" && f.pontos === null)) falha("forma");
    }
    ids.add(l.id);
  }
  return doc;
}

/* ------------------------------------------------------------------ matemática de pixel */

const limitar = (v, a, b) => (v < a ? a : v > b ? b : v);
/** sRGB ↔ linear (IEC 61966-2-1). */
export const paraLinear = (c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
export const paraSrgb = (c) => (c <= 0.0031308 ? c * 12.92 : 1.055 * c ** (1 / 2.4) - 0.055);

/** Interpolação monótona (Fritsch–Carlson) dos pontos da curva: [x, y] crescentes em x. */
export function curvaMonotona(pontos) {
  const n = pontos.length;
  const xs = pontos.map((p) => p[0]);
  const ys = pontos.map((p) => p[1]);
  const d = [];
  const m = new Array(n).fill(0);
  for (let i = 0; i < n - 1; i += 1) d.push((ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]));
  m[0] = d[0];
  m[n - 1] = d[n - 2];
  for (let i = 1; i < n - 1; i += 1) m[i] = d[i - 1] * d[i] <= 0 ? 0 : (d[i - 1] + d[i]) / 2;
  for (let i = 0; i < n - 1; i += 1) {
    if (d[i] === 0) { m[i] = 0; m[i + 1] = 0; continue; }
    const a = m[i] / d[i];
    const b = m[i + 1] / d[i];
    const s = a * a + b * b;
    if (s > 9) { const t = 3 / Math.sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i]; }
  }
  return (x) => {
    if (x <= xs[0]) return ys[0];
    if (x >= xs[n - 1]) return ys[n - 1];
    let i = 0;
    while (i < n - 2 && x > xs[i + 1]) i += 1;
    const h = xs[i + 1] - xs[i];
    const t = (x - xs[i]) / h;
    const t2 = t * t;
    const t3 = t2 * t;
    return (2 * t3 - 3 * t2 + 1) * ys[i] + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * ys[i + 1] + (t3 - t2) * h * m[i + 1];
  };
}

/**
 * As tabelas (256 entradas por canal, 0 a 1) da parte tonal: níveis (pretos/brancos), sombras,
 * realces, brilho, contraste, gama e curvas. A mesma tabela nos três clientes.
 */
export function tabelasTonais(a) {
  const lo = -0.2 * a.pretos;
  const hi = 1 - 0.2 * a.brancos;
  const curva = (pts) => (pts ? curvaMonotona(pts) : null);
  const crgb = curva(a.curvas?.rgb);
  const canais = [curva(a.curvas?.r), curva(a.curvas?.g), curva(a.curvas?.b)];
  const base = new Float64Array(256);
  for (let i = 0; i < 256; i += 1) {
    let x = i / 255;
    x = (x - lo) / (hi - lo);
    x = limitar(x, 0, 1);
    x += 0.5 * a.sombras * 4 * x * (1 - x) * (1 - x) + 0.5 * a.realces * 4 * x * x * (1 - x);
    x += a.brilho * x * (1 - x);
    x = (x - 0.5) * a.contraste + 0.5;
    x = limitar(x, 0, 1);
    if (a.gama !== 1) x = x ** (1 / a.gama);
    if (crgb) x = limitar(crgb(x), 0, 1);
    base[i] = x;
  }
  return canais.map((c) => Float64Array.from(base, (v) => (c ? limitar(c(v), 0, 1) : v)));
}

const amostrar = (tabela, x) => {
  const p = limitar(x, 0, 1) * 255;
  const i = Math.floor(p);
  if (i >= 255) return tabela[255];
  const f = p - i;
  return tabela[i] + (tabela[i + 1] - tabela[i]) * f;
};

function rgbParaHsl(r, g, b) {
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h;
  if (max === r) h = (g - b) / d + (g < b ? 6 : 0);
  else if (max === g) h = (b - r) / d + 2;
  else h = (r - g) / d + 4;
  return [h * 60, s, l];
}

function hslParaRgb(h, s, l) {
  if (s === 0) return [l, l, l];
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  const canal = (t) => {
    let u = t;
    if (u < 0) u += 1;
    if (u > 1) u -= 1;
    if (u < 1 / 6) return p + (q - p) * 6 * u;
    if (u < 1 / 2) return q;
    if (u < 2 / 3) return p + (q - p) * (2 / 3 - u) * 6;
    return p;
  };
  const hh = (((h % 360) + 360) % 360) / 360;
  return [canal(hh + 1 / 3), canal(hh), canal(hh - 1 / 3)];
}

/** Peso de cada faixa do HSL para uma matiz: triângulo até o centro das vizinhas. */
function pesosHsl(h) {
  const pesos = new Array(FAIXAS_HSL.length).fill(0);
  for (let i = 0; i < FAIXAS_HSL.length; i += 1) {
    const c = FAIXAS_HSL[i].centro;
    const ant = FAIXAS_HSL[(i + FAIXAS_HSL.length - 1) % FAIXAS_HSL.length].centro;
    const prox = FAIXAS_HSL[(i + 1) % FAIXAS_HSL.length].centro;
    const dist = ((h - c + 540) % 360) - 180;
    const largura = dist < 0 ? ((c - ant + 360) % 360) : ((prox - c + 360) % 360);
    pesos[i] = Math.max(0, 1 - Math.abs(dist) / largura);
  }
  return pesos;
}

/**
 * Um pixel (r, g, b de 0 a 1, sRGB) pelos ajustes sem vizinhança: exposição, temperatura e
 * matiz no linear; a parte tonal pelas tabelas; saturação, vibrance e HSL por faixa.
 */
export function ajustarCor(r, g, b, a, tabelas = tabelasTonais(a)) {
  let lr = paraLinear(r);
  let lg = paraLinear(g);
  let lb = paraLinear(b);
  if (a.exposicao !== 0) { const k = 2 ** a.exposicao; lr *= k; lg *= k; lb *= k; }
  if (a.temperatura !== 0 || a.matiz !== 0) {
    lr *= 1 + 0.2 * a.temperatura;
    lb *= 1 - 0.2 * a.temperatura;
    lg *= 1 - 0.2 * a.matiz;
  }
  let sr = amostrar(tabelas[0], paraSrgb(limitar(lr, 0, 1)));
  let sg = amostrar(tabelas[1], paraSrgb(limitar(lg, 0, 1)));
  let sb = amostrar(tabelas[2], paraSrgb(limitar(lb, 0, 1)));
  if (a.saturacao !== 1 || a.vibrance !== 0) {
    const lum = 0.2126 * sr + 0.7152 * sg + 0.0722 * sb;
    const atual = Math.max(sr, sg, sb) - Math.min(sr, sg, sb);
    const k = a.saturacao * (1 + a.vibrance * (1 - atual));
    sr = lum + (sr - lum) * k;
    sg = lum + (sg - lum) * k;
    sb = lum + (sb - lum) * k;
  }
  sr = limitar(sr, 0, 1);
  sg = limitar(sg, 0, 1);
  sb = limitar(sb, 0, 1);
  if (a.hsl) {
    const [h, s, l] = rgbParaHsl(sr, sg, sb);
    if (s > 0) {
      const pesos = pesosHsl(h);
      let dh = 0;
      let ds = 0;
      let dl = 0;
      for (let i = 0; i < pesos.length; i += 1) {
        if (pesos[i] === 0) continue;
        dh += pesos[i] * a.hsl[i].h;
        ds += pesos[i] * a.hsl[i].s;
        dl += pesos[i] * a.hsl[i].l;
      }
      // A luminância só mexe onde há cor: um cinza não muda com o HSL.
      [sr, sg, sb] = hslParaRgb(h + dh, limitar(s * (1 + ds), 0, 1), limitar(l + dl * s * 0.5, 0, 1));
    }
  }
  return [sr, sg, sb];
}

/** Ruído determinístico em [-1, 1] por pixel (o mesmo nos três clientes): hash de 32 bits. */
export function ruido(x, y, semente) {
  let h = (Math.imul(x, 0x27d4eb2d) ^ Math.imul(y, 0x165667b1) ^ semente) >>> 0;
  h = Math.imul(h ^ (h >>> 15), 0x85ebca6b) >>> 0;
  h = (h ^ (h >>> 13)) >>> 0;
  h = Math.imul(h, 0xc2b2ae35) >>> 0;
  h = (h ^ (h >>> 16)) >>> 0;
  return (h & 0xffff) / 32767.5 - 1;
}

/** Desfoque gaussiano separável (σ em pixels) de um canal float, com a borda repetida. */
function gauss(canal, largura, altura, sigma) {
  if (!(sigma > 0)) return canal;
  const raio = Math.ceil(3 * sigma);
  const kernel = new Float64Array(2 * raio + 1);
  let soma = 0;
  for (let i = -raio; i <= raio; i += 1) { kernel[i + raio] = Math.exp(-(i * i) / (2 * sigma * sigma)); soma += kernel[i + raio]; }
  for (let i = 0; i < kernel.length; i += 1) kernel[i] /= soma;
  const meio = new Float64Array(canal.length);
  const saida = new Float64Array(canal.length);
  for (let y = 0; y < altura; y += 1) {
    for (let x = 0; x < largura; x += 1) {
      let v = 0;
      for (let k = -raio; k <= raio; k += 1) v += kernel[k + raio] * canal[y * largura + limitar(x + k, 0, largura - 1)];
      meio[y * largura + x] = v;
    }
  }
  for (let y = 0; y < altura; y += 1) {
    for (let x = 0; x < largura; x += 1) {
      let v = 0;
      for (let k = -raio; k <= raio; k += 1) v += kernel[k + raio] * meio[limitar(y + k, 0, altura - 1) * largura + x];
      saida[y * largura + x] = v;
    }
  }
  return saida;
}

/**
 * Acima de σ = 2 a gaussiana exata custa (6σ + 1) contas por pixel e trava a exportação de fotos
 * grandes: três caixas separáveis dão o mesmo desfoque em tempo linear. A mesma conta, na mesma
 * ordem, nos espelhos em C# e Kotlin.
 */
export function desfocar(canal, largura, altura, sigma) {
  if (!(sigma > 2)) return gauss(canal, largura, altura, sigma);
  const ideal = Math.sqrt(4 * sigma * sigma + 1);
  let menor = Math.max(1, Math.floor(ideal) | 1);
  if (menor > ideal) menor -= 2;
  const maiores = Math.min(3, Math.max(0, Math.trunc((3 * (4 * sigma * sigma + 1 - menor * menor)) / (4 * menor + 4) + 0.5)));
  const saida = Float64Array.from(canal);
  const temporario = new Float64Array(canal.length);
  const caixa = (origem, destino, linhas, tamanho, passo, distancia, raio) => {
    const divisor = 2 * raio + 1;
    const ultimo = tamanho - 1;
    for (let linha = 0; linha < linhas; linha += 1) {
      const base = linha * distancia;
      let soma = 0;
      for (let i = -raio; i <= raio; i += 1) soma += origem[base + limitar(i, 0, ultimo) * passo];
      for (let i = 0; i <= ultimo; i += 1) {
        destino[base + i * passo] = soma / divisor;
        soma += origem[base + Math.min(i + raio + 1, ultimo) * passo] - origem[base + Math.max(i - raio, 0) * passo];
      }
    }
  };
  for (let i = 0; i < 3; i += 1) {
    const raio = (menor - 1) / 2 + (i < maiores ? 1 : 0);
    caixa(saida, temporario, altura, largura, 1, largura, raio);
    caixa(temporario, saida, largura, altura, largura, 1, raio);
  }
  return saida;
}

/** Os ajustes que mudam alguma coisa (para pular o trabalho quando a camada está neutra). */
export function ajustesNeutros(a) {
  return Object.entries(AJUSTES_NEUTROS).every(([k, v]) => a[k] === v);
}

/**
 * A camada inteira (RGBA8, sem pré-multiplicar, largura × altura) pelos ajustes, no lugar. A
 * semente do grão vem do id da camada, para a mesma camada ter o mesmo grão em todo lugar.
 */
export function ajustarImagem(pixels, largura, altura, a, semente = 0) {
  if (ajustesNeutros(a)) return pixels;
  const tabelas = tabelasTonais(a);
  const n = largura * altura;
  const canais = [new Float64Array(n), new Float64Array(n), new Float64Array(n)];
  const cx = (largura - 1) / 2;
  const cy = (altura - 1) / 2;
  const metade = Math.hypot(cx, cy) || 1;
  for (let i = 0; i < n; i += 1) {
    const [r, g, b] = ajustarCor(pixels[i * 4] / 255, pixels[i * 4 + 1] / 255, pixels[i * 4 + 2] / 255, a, tabelas);
    canais[0][i] = r;
    canais[1][i] = g;
    canais[2][i] = b;
  }
  if (a.desfoque > 0) for (let c = 0; c < 3; c += 1) canais[c] = desfocar(canais[c], largura, altura, a.desfoque / 2);
  if (a.nitidez > 0) {
    for (let c = 0; c < 3; c += 1) {
      const suave = gauss(canais[c], largura, altura, 1);
      for (let i = 0; i < n; i += 1) canais[c][i] += a.nitidez * (canais[c][i] - suave[i]);
    }
  }
  for (let y = 0; y < altura; y += 1) {
    for (let x = 0; x < largura; x += 1) {
      const i = y * largura + x;
      let r = canais[0][i];
      let g = canais[1][i];
      let b = canais[2][i];
      if (a.vinheta !== 0) {
        const d = Math.hypot(x - cx, y - cy) / metade;
        const t = limitar((d - 0.4) / 0.6, 0, 1);
        const m = t * t * (3 - 2 * t);
        if (a.vinheta > 0) { const k = 1 - 0.8 * a.vinheta * m; r *= k; g *= k; b *= k; }
        else { const k = -0.8 * a.vinheta * m; r += (1 - r) * k; g += (1 - g) * k; b += (1 - b) * k; }
      }
      if (a.granulacao > 0) {
        const v = a.granulacao * 0.15 * ruido(x, y, semente);
        r += v; g += v; b += v;
      }
      pixels[i * 4] = Math.floor(limitar(r, 0, 1) * 255 + 0.5);
      pixels[i * 4 + 1] = Math.floor(limitar(g, 0, 1) * 255 + 0.5);
      pixels[i * 4 + 2] = Math.floor(limitar(b, 0, 1) * 255 + 0.5);
    }
  }
  return pixels;
}

/** A semente do grão a partir do id da camada (FNV-1a de 32 bits). */
export function sementeDaCamada(id) {
  let h = 0x811c9dc5;
  for (let i = 0; i < id.length; i += 1) h = Math.imul(h ^ id.charCodeAt(i), 0x01000193) >>> 0;
  return h;
}

/* ------------------------------------------------------------------ máscaras */

/**
 * Cobertura (0 a 1) de uma máscara por gradiente num ponto da tela. O pincel é desenhado pelo
 * Skia de cada cliente (círculos com borda suave), então não está aqui.
 */
export function coberturaDoGradiente(m, x, y) {
  let v;
  if (m.tipo === "linear") {
    const dx = m.x1 - m.x0;
    const dy = m.y1 - m.y0;
    const comp = dx * dx + dy * dy || 1;
    const t = limitar(((x - m.x0) * dx + (y - m.y0) * dy) / comp, 0, 1);
    v = 1 - t * t * (3 - 2 * t);
  } else {
    const d = Math.hypot((x - m.cx) / m.rx, (y - m.cy) / m.ry);
    const dentro = 1 - m.suavidade;
    const t = limitar((d - dentro) / Math.max(1e-6, 1 - dentro), 0, 1);
    v = 1 - t * t * (3 - 2 * t);
  }
  return m.invertida ? 1 - v : v;
}

/** A perspectiva (8 deslocamentos dos cantos) vira os 4 cantos de destino, na ordem do Skia. */
export function cantosDaPerspectiva(largura, altura, p) {
  const base = [[0, 0], [largura, 0], [largura, altura], [0, altura]];
  return base.map(([x, y], i) => [x + (p?.[i * 2] ?? 0), y + (p?.[i * 2 + 1] ?? 0)]);
}

/**
 * A homografia que leva o retângulo largura × altura aos 4 cantos (matriz 3×3 por linhas). O
 * site desenha por ela (o Canvas 2D só faz afim); o Windows e o Android usam a matriz do Skia.
 */
export function homografia(largura, altura, cantos) {
  const [[x0, y0], [x1, y1], [x2, y2], [x3, y3]] = cantos;
  const dx1 = x1 - x2;
  const dx2 = x3 - x2;
  const dy1 = y1 - y2;
  const dy2 = y3 - y2;
  const sx = x0 - x1 + x2 - x3;
  const sy = y0 - y1 + y2 - y3;
  const det = dx1 * dy2 - dx2 * dy1 || 1e-12;
  const g = (sx * dy2 - dx2 * sy) / det;
  const h = (dx1 * sy - sx * dy1) / det;
  const a = x1 - x0 + g * x1;
  const b = x3 - x0 + h * x3;
  const d = y1 - y0 + g * y1;
  const e = y3 - y0 + h * y3;
  return [a / largura, b / altura, x0, d / largura, e / altura, y0, g / largura, h / altura, 1];
}
