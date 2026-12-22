// Gera packages/converter-core/imagem-composicao-casos.json: o resultado esperado da composição
// (recorte em forma, tamanho, fundo da foto, arco-íris) calculado em JS. Os testes do Android
// (ComposicaoDaImagemTest) e do Windows (ImageCompositionTests) conferem contra ele.
// Uso: node scripts/imagem-composicao-casos.mjs [--conferir]
import { readFileSync, writeFileSync } from "node:fs";
import { camadaNova } from "../packages/converter-core/imagem-documento.mjs";
import * as C from "../packages/converter-core/imagem-composicao.mjs";

const destino = new URL("../packages/converter-core/imagem-composicao-casos.json", import.meta.url);
const A = "a".repeat(64);
const tamanho = (asset) => (asset === A ? [400, 300] : null);

const foto = { ...camadaNova("foto", "Foto", "foto"), asset: A };
const texto = { ...camadaNova("texto", "Texto", "texto"), x: 50, y: 40, escala: 1.5 };
const forma = { ...camadaNova("forma", "Forma", "forma"), x: 120, y: 90,
  mascara: { tipo: "linear", invertida: false, x0: 100, y0: 0, x1: 300, y1: 300 } };
const base = { schemaVersion: 2, documentId: "caso", title: "Caso",
  canvas: { width: 400, height: 300, colorSpace: "sRGB", pixelFormat: "RGBA8", fundo: null }, layers: [foto, texto, forma] };

const comFundo = C.fundoDaFoto(base, "negativa", 0.6, tamanho, "caso");
const casos = {
  tamanhoDasFotos: { [A]: [400, 300] },
  base,
  operacoes: [
    { nome: "retangulo", op: "recortarRetangulo", entrada: "base", area: { esquerda: 10.4, topo: 20.6, direita: 210.2, base: 220.9 },
      esperado: C.recortarRetangulo(base, { esquerda: 10.4, topo: 20.6, direita: 210.2, base: 220.9 }, tamanho) },
    { nome: "elipse", op: "recortarElipse", entrada: "base", area: { esquerda: 50, topo: 0, direita: 350, base: 300 },
      ...(({ documento, puladas }) => ({ esperado: documento, puladas }))(C.recortarElipse(base, { esquerda: 50, topo: 0, direita: 350, base: 300 }, tamanho)) },
    { nome: "livre", op: "recortarLivre", entrada: "base", contorno: [[100, 50], [300, 80], [200, 250]],
      ...(({ documento, puladas }) => ({ esperado: documento, puladas }))(C.recortarLivre(base, [[100, 50], [300, 80], [200, 250]], tamanho)) },
    { nome: "enquadrar", op: "enquadrar", entrada: "base", largura: 1080, altura: 1920, esperado: C.enquadrar(base, 1080, 1920, tamanho) },
    { nome: "fundo", op: "fundoDaFoto", entrada: "base", efeito: "negativa", intensidade: 0.6, id: "caso", esperado: comFundo },
    { nome: "fundo-enquadrado", op: "enquadrar", entrada: "fundo", largura: 300, altura: 300, esperado: C.enquadrar(comFundo, 300, 300, tamanho) },
    { nome: "fundo-recortado", op: "recortarElipse", entrada: "fundo", area: { esquerda: 0, topo: 0, direita: 200, base: 300 },
      ...(({ documento, puladas }) => ({ esperado: documento, puladas }))(C.recortarElipse(comFundo, { esquerda: 0, topo: 0, direita: 200, base: 300 }, tamanho)) },
  ],
  efeitos: C.EFEITOS_DO_FUNDO.map((e) => ({ efeito: e.id, intensidade: 0.35, ladoMaior: 1920, ajustes: C.ajustesDoEfeito(e.id, 0.35, 1920) })),
  proporcoes: [[400, 300, 9 / 16], [400, 300, 1], [300, 400, 16 / 9], [1080, 1080, 4 / 5]].map(([w, h, r]) => ({ largura: w, altura: h, razao: r, esperado: C.tamanhoNaProporcao(w, h, r) })),
  arcoIris: [[0, 0], [30, 0.5], [120, -0.5], [210, 0.25], [300, -0.8], [359, 1], [0, -1], [180, 0.9]].map(([m, l]) => ({ matiz: m, luz: l, cor: C.corDoArcoIris(m, l) })),
  inversos: ["#ff0000", "#ffffff", "#000000", "#808080", "#1e78c8", "#ff7a18", "#7fff7f", "#003366"].map((cor) => ({ cor, matizELuz: C.matizELuz(cor) })),
};

const texto2 = JSON.stringify(casos, null, 1) + "\n";
if (process.argv.includes("--conferir")) {
  if (readFileSync(destino, "utf8").replace(/\r\n/g, "\n") !== texto2) { console.error("imagem-composicao-casos.json desatualizado: rode node scripts/imagem-composicao-casos.mjs"); process.exit(1); }
  console.log("imagem-composicao-casos.json em dia");
} else {
  writeFileSync(destino, texto2);
  console.log("gravado", destino.pathname);
}
