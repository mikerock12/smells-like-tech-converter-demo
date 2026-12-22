/**
 * Gera packages/converter-core/imagem-casos.json: a matemática de pixel do editor de imagem
 * (ajustes, curvas, HSL, vinheta, grão, nitidez, desfoque, máscaras por gradiente, perspectiva)
 * calculada pela referência em JS. O C# e o Kotlin leem o mesmo arquivo.
 *
 *   node scripts/imagem-casos.mjs
 */
import { writeFileSync } from "node:fs";

import { AJUSTES_NEUTROS, ajustarCor, ajustarImagem, cantosDaPerspectiva, coberturaDoGradiente, homografia, ruido, sementeDaCamada } from "../packages/converter-core/imagem-documento.mjs";

const cores = [[0, 0, 0], [1, 1, 1], [0.5, 0.5, 0.5], [0.9, 0.2, 0.1], [0.1, 0.6, 0.3], [0.2, 0.3, 0.85], [0.95, 0.75, 0.2], [0.35, 0.2, 0.55]];
const hslNeutro = () => Array.from({ length: 8 }, () => ({ h: 0, s: 0, l: 0 }));
const ajustes = [
  {},
  { exposicao: 1 }, { exposicao: -1.5 }, { brilho: 0.4 }, { contraste: 1.6 }, { contraste: 0.5 }, { saturacao: 0 }, { saturacao: 1.8 },
  { vibrance: 0.7 }, { temperatura: 0.6 }, { matiz: -0.5 }, { realces: -0.8 }, { sombras: 0.9 }, { brancos: 0.5 }, { pretos: -0.6 }, { gama: 1.8 },
  { curvas: { rgb: [[0, 0], [0.25, 0.15], [0.75, 0.9], [1, 1]] } },
  { curvas: { rgb: null, r: [[0, 0.1], [1, 0.9]], g: null, b: [[0, 0], [0.5, 0.7], [1, 1]] } },
  { hsl: hslNeutro().map((f, i) => (i === 0 ? { h: 30, s: 0.5, l: 0.2 } : i === 5 ? { h: -20, s: -0.6, l: -0.3 } : f)) },
  { exposicao: 0.5, contraste: 1.2, saturacao: 1.1, temperatura: -0.3, sombras: 0.4, realces: -0.3, curvas: { rgb: [[0, 0.05], [1, 0.95]] } },
];
const cor = ajustes.map((parcial) => {
  const a = { ...AJUSTES_NEUTROS, ...parcial };
  return { ajustes: a, cores: cores.map((c) => ({ entrada: c, saida: ajustarCor(c[0], c[1], c[2], a) })) };
});

// Imagem pequena (7 × 5) com gradiente e cor: a parte com vizinhança e posição.
const largura = 7;
const altura = 5;
const base = [];
for (let y = 0; y < altura; y += 1) for (let x = 0; x < largura; x += 1) base.push(Math.round(255 * x / (largura - 1)), Math.round(255 * y / (altura - 1)), (x * 37 + y * 91) % 256, 255);
// desfoque 9 e 60: σ > 2, o desfoque em três caixas (o fundo desfocado da composição).
const espaciais = [{ desfoque: 3 }, { desfoque: 9 }, { desfoque: 60, nitidez: 0.5 }, { nitidez: 1.5 }, { vinheta: 0.8 }, { vinheta: -0.6 }, { granulacao: 0.7 }, { desfoque: 2, nitidez: 1, vinheta: 0.4, granulacao: 0.3, exposicao: 0.3 }];
const semente = sementeDaCamada("camada-de-teste");
const imagens = espaciais.map((parcial) => {
  const a = { ...AJUSTES_NEUTROS, ...parcial };
  return { ajustes: a, saida: Array.from(ajustarImagem(Uint8ClampedArray.from(base), largura, altura, a, semente)) };
});

const mascaras = [
  { tipo: "linear", invertida: false, x0: 0, y0: 0, x1: 100, y1: 50 },
  { tipo: "linear", invertida: true, x0: 50, y0: 10, x1: 10, y1: 90 },
  { tipo: "radial", invertida: false, cx: 50, cy: 40, rx: 30, ry: 20, suavidade: 0.5 },
  { tipo: "radial", invertida: true, cx: 10, cy: 10, rx: 60, ry: 60, suavidade: 0 },
].map((m) => ({ mascara: m, pontos: [[0, 0], [25, 12], [50, 40], [75, 30], [100, 50], [10, 95]].map(([x, y]) => ({ x, y, v: coberturaDoGradiente(m, x, y) })) }));

const cantos = cantosDaPerspectiva(200, 100, [10, 5, -20, 0, 0, 15, 8, -4]);
const casos = {
  cor, largura, altura, base, semente, imagens, mascaras,
  ruido: [[0, 0, 0], [5, 9, 1234], [1023, 777, semente], [-3, 4, 99]].map(([x, y, s]) => ({ x, y, semente: s, v: ruido(x, y, s) })),
  perspectiva: { largura: 200, altura: 100, deslocamentos: [10, 5, -20, 0, 0, 15, 8, -4], cantos, matriz: homografia(200, 100, cantos) },
  sementes: ["a", "camada-de-teste", "8f4c-11aa"].map((id) => ({ id, semente: sementeDaCamada(id) })),
};
writeFileSync(new URL("../packages/converter-core/imagem-casos.json", import.meta.url), `${JSON.stringify(casos)}\n`);
console.log(`${cor.length} ajustes × ${cores.length} cores, ${imagens.length} imagens, ${mascaras.length} máscaras`);
