#!/usr/bin/env node
// Gera packages/converter-core/player-zoom-casos.json a partir de player-zoom.mjs.
// Os espelhos C# (PlayerImageZoomTests) e Kotlin (ZoomDaImagemTest) leem os mesmos casos.
//   node scripts/player-zoom-casos.mjs            grava
//   node scripts/player-zoom-casos.mjs --conferir  só confere
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { escalaDeEncaixe, fatorDaRoda, zoomNoPonto } from "../packages/converter-core/player-zoom.mjs";

const destino = join(dirname(fileURLToPath(import.meta.url)), "..", "packages/converter-core/player-zoom-casos.json");
const r = (valor) => Number(valor.toFixed(9));

const encaixe = [
  [800, 600, 4000, 3000, 0, false], [800, 600, 4000, 3000, 90, false], [800, 600, 3000, 4000, 270, false],
  [1920, 1080, 6000, 4000, 0, false], [1920, 1080, 640, 480, 0, false], [1920, 1080, 640, 480, 0, true],
  [1920, 1080, 640, 480, 90, true], [400, 900, 1080, 1920, 180, false], [0, 600, 4000, 3000, 0, false],
].map(([cl, ca, il, ia, rot, amp]) => ({ entrada: [cl, ca, il, ia, rot, amp], escala: r(escalaDeEncaixe(cl, ca, il, ia, rot, amp)) }));

const roda = [1, -1, 3, -3, 0, 12, -12, 0.5].map((passos) => ({ passos, fator: r(fatorDaRoda(passos)) }));

const zoom = [
  [1, 0, 0, 100, 50, 2], [2, 30, -20, -150, 80, 1.5], [3, 10, 10, 0, 0, 0.25], [8, 0, 0, 200, 200, 4],
  [1.2, 15, 5, 40, 40, 0.5], [0.5, 0, 0, 100, 100, 1.15],
].map(([z, px, py, qx, qy, f]) => {
  const saida = zoomNoPonto(z, px, py, qx, qy, f);
  return { entrada: [z, px, py, qx, qy, f], zoom: r(saida.zoom), panX: r(saida.panX), panY: r(saida.panY) };
});

const texto = JSON.stringify({ versao: 1, encaixe, roda, zoom }, null, 2) + "\n";
if (process.argv.includes("--conferir")) {
  if (readFileSync(destino, "utf8").replace(/\r\n/g, "\n") !== texto) { console.error("player-zoom-casos.json desatualizado: rode node scripts/player-zoom-casos.mjs"); process.exit(1); }
  console.log("Casos do zoom do Player em dia.");
} else { writeFileSync(destino, texto); console.log("player-zoom-casos.json gravado."); }
