#!/usr/bin/env node
// Gera packages/converter-core/pdf-selecao-casos.json a partir de pdf-selecao.mjs.
// Os espelhos Kotlin (SelecaoDoPdfTest) e C# (PdfTextSelectionTests) leem os mesmos casos.
//   node scripts/pdf-selecao-casos.mjs            grava
//   node scripts/pdf-selecao-casos.mjs --conferir  só confere
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { glifoNoPonto, palavraEm, retangulosDaSelecao, textoDaSelecao } from "../packages/converter-core/pdf-selecao.mjs";

const raiz = join(dirname(fileURLToPath(import.meta.url)), "..");
const destino = join(raiz, "packages/converter-core/pdf-selecao-casos.json");

/** Uma linha de texto em glifos de largura fixa, como o leitor de PDF entrega (sem os espaços). */
function linha(texto, x, y, { w = 0.02, h = 0.03, espaco = 0.012, comEspacos = false } = {}) {
  const glifos = [];
  let cursor = x;
  for (const t of texto) {
    if (t === " ") {
      if (comEspacos) glifos.push({ t, x: cursor, y, w: espaco, h });
      cursor += espaco;
      continue;
    }
    glifos.push({ t, x: Number(cursor.toFixed(4)), y, w, h });
    cursor += w;
  }
  return glifos;
}

const paginas = {
  duasLinhas: [...linha("Olá mundo", 0.1, 0.1), ...linha("SLT Player", 0.1, 0.15)],
  comEspacos: linha("PDF com texto", 0.05, 0.5, { comEspacos: true }),
  colunas: [...linha("Esquerda", 0.05, 0.2), ...linha("Direita", 0.6, 0.2)],
};

const casos = [];
for (const [nome, glifos] of Object.entries(paginas)) {
  const consultas = [];
  for (const [x, y] of [[0.11, 0.11], [0.2, 0.16], [0.0, 0.0], [0.9, 0.9], [0.5, 0.21], [0.07, 0.51], [0.3, 0.51]]) {
    const indice = glifoNoPonto(glifos, x, y);
    consultas.push({ x, y, glifo: indice, palavra: palavraEm(glifos, indice) });
  }
  const intervalos = [];
  const n = glifos.length;
  for (const [a, b] of [[0, n - 1], [n - 1, 0], [2, 5], [0, 0], [Math.floor(n / 2), n - 1]]) {
    intervalos.push({ inicio: a, fim: b, texto: textoDaSelecao(glifos, a, b), retangulos: retangulosDaSelecao(glifos, a, b) });
  }
  casos.push({ nome, glifos, consultas, intervalos });
}

const json = JSON.stringify({ versao: 1, casos }, null, 2) + "\n";
if (process.argv.includes("--conferir")) {
  if (readFileSync(destino, "utf8").replace(/\r\n/g, "\n") !== json) {
    console.error("pdf-selecao-casos.json desatualizado: rode node scripts/pdf-selecao-casos.mjs");
    process.exit(1);
  }
  console.log("Casos da seleção do PDF em dia.");
} else {
  writeFileSync(destino, json);
  console.log(`${casos.length} páginas de teste gravadas.`);
}
