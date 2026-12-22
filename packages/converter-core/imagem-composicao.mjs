/**
 * Recorte em forma (retângulo, círculo ou livre), tamanho da imagem e fundo feito da própria foto.
 * Espelho de ComposicaoDaImagem.kt (Android) e ImageComposition.cs (Windows): tudo vira o documento
 * .sltimage versão 2. O círculo é uma máscara radial, o recorte livre é uma máscara de pincel
 * invertida que preenche o contorno, e o fundo da foto é uma camada de foto comum (id "fundo-…")
 * embaixo de tudo, com os ajustes de desfoque, granulação etc.
 */
import { AJUSTES_NEUTROS, camadaNova, conferirDocumento } from "./imagem-documento.mjs";

export const PREFIXO_DO_FUNDO = "fundo-";

export const EFEITOS_DO_FUNDO = [
  { id: "desfocada", rotulo: "Desfocada" },
  { id: "granulada", rotulo: "Granulada" },
  { id: "negativa", rotulo: "Negativa" },
  { id: "estourada", rotulo: "Estourada" },
  { id: "preto-e-branco", rotulo: "Preto e branco" },
  { id: "natural", rotulo: "Sem efeito" },
];

export const ehFundo = (c) => typeof c.id === "string" && c.id.startsWith(PREFIXO_DO_FUNDO);

const copia = (o) => structuredClone(o);

/** A área inteira dentro da tela, com pelo menos um pixel. */
export function limitar(area, largura, altura) {
  const e = Math.min(Math.max(area.esquerda, 0), largura - 1);
  const t = Math.min(Math.max(area.topo, 0), altura - 1);
  return { esquerda: e, topo: t, direita: Math.min(Math.max(area.direita, e + 1), largura), base: Math.min(Math.max(area.base, t + 1), altura) };
}

function moverMascara(m, dx, dy) {
  if (!m) return m;
  if (m.tipo === "linear") return { ...m, x0: m.x0 + dx, y0: m.y0 + dy, x1: m.x1 + dx, y1: m.y1 + dy };
  if (m.tipo === "radial") return { ...m, cx: m.cx + dx, cy: m.cy + dy };
  return { ...m, tracos: m.tracos.map((t) => ({ ...t, pontos: t.pontos.map(([x, y]) => [x + dx, y + dy]) })) };
}

/** Recorta a tela na área (arredondada para pixels inteiros). */
export function recortarRetangulo(doc, area, tamanhoDaFoto) {
  const { width: w, height: h } = doc.canvas;
  const a = limitar(area, w, h);
  const esquerda = Math.floor(a.esquerda);
  const topo = Math.floor(a.topo);
  const direita = Math.max(0, w - Math.ceil(a.direita));
  const base = Math.max(0, h - Math.ceil(a.base));
  const novo = copia(doc);
  novo.canvas.width = w - esquerda - direita;
  novo.canvas.height = h - topo - base;
  novo.layers = novo.layers.map((c) => ({ ...c, x: c.x - esquerda, y: c.y - topo, mascara: moverMascara(c.mascara, -esquerda, -topo) }));
  return cobrirComOFundo(novo, tamanhoDaFoto);
}

function mascarar(doc, mascara) {
  let puladas = 0;
  doc.layers = doc.layers.map((c) => {
    if (ehFundo(c)) return c;
    if (c.mascara) { puladas += 1; return c; }
    return { ...c, mascara: copia(mascara) };
  });
  conferirDocumento(doc);
  return puladas;
}

/** Recorta no retângulo que envolve a elipse e põe nela uma máscara radial em cada camada. */
export function recortarElipse(doc, area, tamanhoDaFoto) {
  const novo = recortarRetangulo(doc, area, tamanhoDaFoto);
  const { width: w, height: h } = novo.canvas;
  const puladas = mascarar(novo, { tipo: "radial", invertida: false, cx: w / 2, cy: h / 2, rx: Math.max(1, w / 2), ry: Math.max(1, h / 2), suavidade: 0 });
  return { documento: novo, puladas };
}

const r1 = (v) => Math.round(v * 10) / 10;

/**
 * Preenche o polígono com traços horizontais de pincel (apagando; a máscara é invertida, então o
 * que foi apagado é o que aparece). O raio cresce até caber nos limites do formato.
 */
export function tracosQuePreenchem(poligono, largura, altura) {
  let raio = Math.max(1, altura / 240);
  for (;;) {
    const tracos = [];
    for (let y = raio; y <= altura - raio * 0.5; y += raio) {
      const cortes = [];
      for (let i = 0; i < poligono.length; i += 1) {
        const a = poligono[i];
        const b = poligono[(i + 1) % poligono.length];
        if ((a[1] <= y && b[1] > y) || (b[1] <= y && a[1] > y)) cortes.push(a[0] + ((y - a[1]) / (b[1] - a[1])) * (b[0] - a[0]));
      }
      cortes.sort((p, q) => p - q);
      for (let k = 0; k + 1 < cortes.length; k += 2) {
        let x0 = Math.min(Math.max(cortes[k], 0), largura);
        let x1 = Math.min(Math.max(cortes[k + 1], 0), largura);
        if (x1 - x0 > 2 * raio) { x0 += raio; x1 -= raio; } else { const m = (x0 + x1) / 2; x0 = m; x1 = m; }
        tracos.push({ raio: Math.round(raio * 100) / 100, dureza: 1, apagar: true, pontos: [[r1(x0), r1(y)], [r1(x1), r1(y)]] });
      }
    }
    if (tracos.length <= 480 || raio >= 2048) return tracos;
    raio *= 1.5;
  }
}

/** Recorta no contorno desenhado com o dedo ou o mouse (pontos em pixels do documento). */
export function recortarLivre(doc, contorno, tamanhoDaFoto) {
  if (contorno.length < 3) throw new Error("Desenhe uma volta em torno da área que fica.");
  const area = limitar({ esquerda: Math.min(...contorno.map((p) => p[0])), topo: Math.min(...contorno.map((p) => p[1])),
    direita: Math.max(...contorno.map((p) => p[0])), base: Math.max(...contorno.map((p) => p[1])) }, doc.canvas.width, doc.canvas.height);
  const novo = recortarRetangulo(doc, area, tamanhoDaFoto);
  const dx = Math.floor(area.esquerda);
  const dy = Math.floor(area.topo);
  const local = contorno.map(([x, y]) => [x - dx, y - dy]);
  const puladas = mascarar(novo, { tipo: "pincel", invertida: true, tracos: tracosQuePreenchem(local, novo.canvas.width, novo.canvas.height) });
  return { documento: novo, puladas };
}

/** Largura e altura na proporção (largura ÷ altura) que contêm a tela atual sem cortar. */
export function tamanhoNaProporcao(largura, altura, razao) {
  return largura / altura < razao ? [Math.max(1, Math.round(altura * razao)), altura] : [largura, Math.max(1, Math.round(largura / razao))];
}

function escalarMascara(m, f, dx, dy) {
  if (m.tipo === "linear") return { ...m, x0: m.x0 * f + dx, x1: m.x1 * f + dx, y0: m.y0 * f + dy, y1: m.y1 * f + dy };
  if (m.tipo === "radial") return { ...m, cx: m.cx * f + dx, cy: m.cy * f + dy, rx: Math.max(1, m.rx * f), ry: Math.max(1, m.ry * f) };
  return { ...m, tracos: m.tracos.map((t) => ({ ...t, raio: Math.min(2048, Math.max(1, t.raio * f)), pontos: t.pontos.map(([x, y]) => [x * f + dx, y * f + dy]) })) };
}

/**
 * Muda a tela para largura × altura: o conteúdo é reduzido ou ampliado para caber inteiro e fica
 * no centro; o espaço que sobra é o fundo (cor, transparência ou a camada de fundo da foto).
 */
export function enquadrar(doc, largura, altura, tamanhoDaFoto) {
  if (!(Number.isInteger(largura) && Number.isInteger(altura) && largura >= 1 && altura >= 1 && largura <= 16384 && altura <= 16384))
    throw new Error("Escolha um tamanho entre 1 e 16384 pixels.");
  const novo = copia(doc);
  const { width: w, height: h } = novo.canvas;
  const f = Math.min(largura / w, altura / h);
  const dx = (largura - w * f) / 2;
  const dy = (altura - h * f) / 2;
  const limite = (v) => Math.min(32768, Math.max(-32768, v));
  novo.canvas.width = largura;
  novo.canvas.height = altura;
  // A perspectiva fica no espaço da camada, que a escala já leva junto.
  novo.layers = novo.layers.map((c) => ({ ...c, x: limite(c.x * f + dx), y: limite(c.y * f + dy), escala: Math.min(16, Math.max(0.01, c.escala * f)),
    mascara: c.mascara ? escalarMascara(c.mascara, f, dx, dy) : c.mascara }));
  return cobrirComOFundo(novo, tamanhoDaFoto);
}

/** Refaz a posição das camadas de fundo para cobrirem a tela inteira, sem distorcer. */
export function cobrirComOFundo(doc, tamanhoDaFoto) {
  const { width: w, height: h } = doc.canvas;
  doc.layers = doc.layers.map((c) => {
    if (!ehFundo(c)) return c;
    const t = tamanhoDaFoto(c.asset);
    if (!t) return c;
    const [fw, fh] = t;
    const e = Math.min(16, Math.max(0.01, Math.max(w / fw, h / fh)));
    return { ...c, escala: e, angulo: 0, perspectiva: null, mascara: null, x: (w - fw * e) / 2, y: (h - fh * e) / 2 };
  });
  conferirDocumento(doc);
  return doc;
}

/** Os ajustes de cada efeito; intensidade de 0 a 1. O desfoque acompanha o tamanho da tela. */
export function ajustesDoEfeito(efeito, intensidade, ladoMaior) {
  const i = Math.min(1, Math.max(0, intensidade));
  const a = { ...AJUSTES_NEUTROS };
  const borrao = Math.min(40, Math.max(2, (ladoMaior / 1000) * 6));
  if (efeito === "desfocada") a.desfoque = Math.min(100, Math.max(2, (ladoMaior / 1000) * 30 * (0.2 + i)));
  else if (efeito === "granulada") { a.granulacao = 0.25 + 0.75 * i; a.desfoque = borrao; }
  else if (efeito === "negativa") { a.curvas = { rgb: [[0, 1], [1, 0]], r: null, g: null, b: null }; a.desfoque = borrao * i; }
  else if (efeito === "estourada") { a.exposicao = 0.6 + 2.4 * i; a.contraste = 1.2 + 0.6 * i; a.desfoque = borrao; }
  else if (efeito === "preto-e-branco") { a.saturacao = 0; a.contraste = 1 + 0.4 * i; a.desfoque = borrao * i; }
  else a.desfoque = borrao * i;
  return a;
}

/** A foto que vira fundo: a de baixo que não é fundo (normalmente a foto original). */
export function fotoDeBase(doc) {
  return doc.layers.find((c) => c.tipo === "foto" && !ehFundo(c) && c.asset)?.asset ?? null;
}

export const fundoAtual = (doc) => doc.layers.find(ehFundo) ?? null;

export function semFundoDaFoto(doc) {
  return { ...copia(doc), layers: doc.layers.filter((c) => !ehFundo(c)).map(copia) };
}

/** Põe (ou troca) a camada de fundo feita da própria foto, embaixo de tudo. */
export function fundoDaFoto(doc, efeito, intensidade, tamanhoDaFoto, id) {
  const novo = semFundoDaFoto(doc);
  const asset = fotoDeBase(novo);
  if (!asset) throw new Error("Abra uma foto para usar como fundo.");
  if (novo.layers.length >= 64) throw new Error("O limite é de 64 camadas.");
  const rotulo = EFEITOS_DO_FUNDO.find((e) => e.id === efeito)?.rotulo ?? "Sem efeito";
  const camada = { ...camadaNova("foto", `Fundo: ${rotulo} ${Math.round(intensidade * 100)}%`, (PREFIXO_DO_FUNDO + id).slice(0, 36)),
    asset, bloqueada: true, ajustes: ajustesDoEfeito(efeito, intensidade, Math.max(novo.canvas.width, novo.canvas.height)) };
  novo.layers = [camada, ...novo.layers];
  return cobrirComOFundo(novo, tamanhoDaFoto);
}

/** Efeito e intensidade guardados no nome da camada de fundo ("Fundo: Desfocada 60%"). */
export function lerFundo(c) {
  const nome = (c.nome ?? "").replace(/^Fundo: /, "");
  const efeito = EFEITOS_DO_FUNDO.find((e) => nome.startsWith(e.rotulo));
  if (!efeito) return null;
  const n = Number.parseInt(nome.slice(efeito.rotulo.length).trim().replace(/%$/, ""), 10);
  return { efeito: efeito.id, intensidade: Number.isFinite(n) ? n / 100 : 0.6 };
}

/* ---- cor do fundo pelo arco-íris ---- */

/** Matiz (0–360) e luz (-1 escuro … 0 cor pura … 1 claro) → #rrggbb. */
export function corDoArcoIris(matiz, luz) {
  const h = ((((matiz % 360) + 360) % 360) / 60);
  const x = 1 - Math.abs((h % 2) - 1);
  const [r, g, b] = [[1, x, 0], [x, 1, 0], [0, 1, x], [0, x, 1], [x, 0, 1], [1, 0, x]][Math.min(5, Math.floor(h))];
  const l = Math.min(1, Math.max(-1, luz));
  const canal = (v) => Math.min(255, Math.max(0, Math.round((l >= 0 ? v + (1 - v) * l : v * (1 + l)) * 255)));
  return "#" + [r, g, b].map((v) => canal(v).toString(16).padStart(2, "0")).join("");
}

/** O inverso aproximado de corDoArcoIris, para o seletor abrir na cor atual. */
export function matizELuz(cor) {
  const v = Number.parseInt(cor.replace("#", "").slice(0, 6), 16);
  const r = ((v >> 16) & 255) / 255;
  const g = ((v >> 8) & 255) / 255;
  const b = (v & 255) / 255;
  const mx = Math.max(r, g, b);
  const mn = Math.min(r, g, b);
  const d = mx - mn;
  let matiz = d < 1e-9 ? 0 : mx === r ? 60 * (((g - b) / d) % 6) : mx === g ? 60 * ((b - r) / d + 2) : 60 * ((r - g) / d + 4);
  matiz = (matiz + 360) % 360;
  const luz = d < 1e-9 ? mx * 2 - 1 : mx >= 0.999 ? mn : mn <= 0.001 ? mx - 1 : mn - (1 - mx);
  return [matiz, Math.min(1, Math.max(-1, luz))];
}

/* ---- o quadro de recorte na tela (igual ao Android: ComposicaoNoEditor.kt) ---- */

export const PROPORCOES_DO_RECORTE = [["Livre", null], ["1:1", 1], ["4:5", 0.8], ["3:4", 0.75], ["9:16", 9 / 16], ["16:9", 16 / 9], ["4:3", 4 / 3]];
export const PROPORCOES_DA_TELA = PROPORCOES_DO_RECORTE.slice(1);
export const TAMANHOS_PRONTOS = [[1080, 1080], [1080, 1350], [1080, 1920], [1920, 1080]];

/** A área inicial: 80% da tela, no centro. */
export const areaInicial = (largura, altura) => ({ esquerda: largura * 0.1, topo: altura * 0.1, direita: largura * 0.9, base: altura * 0.9 });

/** A maior área na proporção que cabe na tela, com folga de 10%, no centro. */
export function areaTravada(largura, altura, razao) {
  const [w, h] = largura / altura > razao ? [altura * razao, altura] : [largura, largura / razao];
  const lw = w * 0.9;
  const lh = h * 0.9;
  return { esquerda: (largura - lw) / 2, topo: (altura - lh) / 2, direita: (largura + lw) / 2, base: (altura + lh) / 2 };
}

/** Ajuste fino: move uma borda (0 esquerda, 1 topo, 2 direita, 3 base) em `passo` px. */
export function empurrar(a, borda, passo, largura, altura) {
  const c = (v, min, max) => Math.min(max, Math.max(min, v));
  if (borda === 0) return { ...a, esquerda: c(a.esquerda + passo, 0, a.direita - 1) };
  if (borda === 1) return { ...a, topo: c(a.topo + passo, 0, a.base - 1) };
  if (borda === 2) return { ...a, direita: c(a.direita + passo, a.esquerda + 1, largura) };
  return { ...a, base: c(a.base + passo, a.topo + 1, altura) };
}

/**
 * A nova área depois de arrastar uma alça ("mover", "no", "ne", "so", "se", "n", "s", "o", "l") em
 * (dx, dy) px do documento, presa à tela e à proporção travada (largura ÷ altura, ou null).
 */
export function arrastarAlca(a, alca, dx, dy, largura, altura, proporcao) {
  const c = (v, min, max) => Math.min(max, Math.max(min, v));
  const minimo = Math.max(8, Math.min(largura, altura) * 0.02);
  if (alca === "mover") {
    const mx = c(dx, -a.esquerda, largura - a.direita);
    const my = c(dy, -a.topo, altura - a.base);
    return { esquerda: a.esquerda + mx, topo: a.topo + my, direita: a.direita + mx, base: a.base + my };
  }
  let { esquerda: l, topo: t, direita: r, base: b } = a;
  if (["no", "so", "o"].includes(alca)) l = c(l + dx, 0, r - minimo);
  if (["ne", "se", "l"].includes(alca)) r = c(r + dx, l + minimo, largura);
  if (["no", "ne", "n"].includes(alca)) t = c(t + dy, 0, b - minimo);
  if (["so", "se", "s"].includes(alca)) b = c(b + dy, t + minimo, altura);
  if (proporcao == null) return { esquerda: l, topo: t, direita: r, base: b };
  // Com a proporção travada, a borda que mais andou manda e a outra acompanha, ancorada no lado oposto.
  const horizontal = alca === "o" || alca === "l" || (alca !== "n" && alca !== "s" && Math.abs(dx) >= Math.abs(dy));
  if (horizontal) {
    const nh = (r - l) / proporcao;
    if (alca === "no" || alca === "ne") t = b - nh;
    else if (alca === "so" || alca === "se") b = t + nh;
    else { const m = (a.topo + a.base) / 2; t = m - nh / 2; b = m + nh / 2; }
  } else {
    const nw = (b - t) * proporcao;
    if (alca === "no" || alca === "so") l = r - nw;
    else if (alca === "ne" || alca === "se") r = l + nw;
    else { const m = (a.esquerda + a.direita) / 2; l = m - nw / 2; r = m + nw / 2; }
  }
  if (l < -0.5 || t < -0.5 || r > largura + 0.5 || b > altura + 0.5 || r - l < minimo || b - t < minimo) return a;
  return { esquerda: Math.max(0, l), topo: Math.max(0, t), direita: Math.min(largura, r), base: Math.min(altura, b) };
}
