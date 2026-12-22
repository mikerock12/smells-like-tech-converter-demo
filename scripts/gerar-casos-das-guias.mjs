// Gera packages/converter-core/guias-casos.json a partir da regra JS (a referência). Os testes
// do site, do Windows e do Android conferem os mesmos casos: `node scripts/gerar-casos-das-guias.mjs`.
import fs from "node:fs";
import { alinharCamada, preencher, TOLERANCIA, TOLERANCIA_DO_GIRO } from "../packages/converter-core/guias.mjs";

const deitada = { largura: 1920, altura: 1080, quadroW: 1080, quadroH: 1920 };
const quadrada = { largura: 500, altura: 500, quadroW: 1080, quadroH: 1920 };
const entradas = [
  { nome: "perto do centro encaixa no centro", medidas: quadrada, bruta: { x: 0.509, y: 0.495, escala: 0.5 } },
  { nome: "longe de tudo não encaixa", medidas: quadrada, bruta: { x: 0.37, y: 0.41, escala: 0.5 } },
  { nome: "borda esquerda encosta na borda do quadro", medidas: quadrada, bruta: { x: 0.258, y: 0.3, escala: 0.5 } },
  { nome: "giro quase reto vira reto", medidas: deitada, bruta: { x: 0.5, y: 0.5, giro: 88 } },
  { nome: "giro longe do reto continua", medidas: deitada, bruta: { x: 0.5, y: 0.5, giro: 80 } },
  { nome: "encaixa na borda de outra camada", medidas: quadrada, bruta: { x: 0.758, y: 0.594, escala: 0.3 }, referencias: [{ esquerda: 0.2, topo: 0.1, direita: 0.6, base: 0.5 }] },
  { nome: "giro 3D entra na caixa", medidas: quadrada, bruta: { x: 0.505, y: 0.4, escala: 0.6, giroY: 40 } },
];
const arredondar = (v) => Math.round(v * 1e6) / 1e6;
const alinhar = entradas.map((e) => {
  const r = alinharCamada(e.bruta, e.medidas, e.referencias ?? []);
  const guias = r.guias.map((g) => ({ vertical: g.vertical, posicao: arredondar(g.posicao), tipo: g.tipo }))
    .sort((a, b) => (a.vertical === b.vertical ? a.posicao - b.posicao : a.vertical ? -1 : 1));
  return { ...e, referencias: e.referencias ?? [], esperado: { x: arredondar(r.transformacao.x), y: arredondar(r.transformacao.y), giro: r.transformacao.giro, reta: r.reta, guias } };
});
const preencherCasos = [["paisagem em quadro em pé", deitada], ["quadrada em quadro em pé", quadrada]]
  .map(([nome, medidas]) => ({ nome, medidas, esperado: arredondar(preencher({}, medidas).escala) }));
fs.writeFileSync(new URL("../packages/converter-core/guias-casos.json", import.meta.url),
  JSON.stringify({ tolerancia: TOLERANCIA, toleranciaDoGiro: TOLERANCIA_DO_GIRO, alinhar, preencher: preencherCasos }, null, 2) + "\n");
console.log(alinhar.map((c) => `${c.nome}: ${JSON.stringify(c.esperado)}`).join("\n"));
