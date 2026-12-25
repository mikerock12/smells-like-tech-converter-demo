#!/usr/bin/env node
// Gera packages/converter-core/volume-igual-casos.json a partir de volume-igual.mjs.
// Os espelhos C# (LoudnessTests) e Kotlin (VolumeIgualTest) leem os mesmos casos.
//   node scripts/volume-igual-casos.mjs            grava
//   node scripts/volume-igual-casos.mjs --conferir  só confere
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { completarGanho, extensaoDoVolume, ficaDeFora, filtroDoVolume, ganhoParaOAlvo, lerRelatorio, lugarNaSaida, taxaDeBits } from "../packages/converter-core/volume-igual.mjs";

const destino = join(dirname(fileURLToPath(import.meta.url)), "..", "packages/converter-core/volume-igual-casos.json");

const filtros = [[-9, 0.5, -14, 44100], [-24, -3, -14, 44100], [-60, -40, -14, 48000], [-14, -1, -14, 44100], [-18.37, -6.2, -11, 48000], [-15.5, -0.3, -18, 96000]]
  .map(([lufs, pico, alvo, taxa]) => ({ lufs, pico, alvo, taxa, filtro: filtroDoVolume(ganhoParaOAlvo(lufs, alvo), pico, taxa) }));
const completar = [[5.5, -19.5, -2, -16.2, -14], [10, -24, -3, -14.6, -14], [5.5, -19.5, -2, -13.9, -14], [18, -32, -4, -20, -14], [9.02, -23.02, -9, -14, -14], [12, -26, -1, -15.1, -14]]
  .map(([ganho, lufs, pico, depois, alvo]) => ({ ganho, lufs, pico, depois, alvo, novo: Number(completarGanho(ganho, lufs, pico, depois, alvo).toFixed(6)) }));
const relatorios = [
  '[Parsed_loudnorm_1 @ 0x1]\n{\n\t"input_i" : "-21.34",\n\t"input_tp" : "-3.02",\n\t"input_lra" : "5.10"\n}\n',
  '{ "input_i" : "-inf", "input_tp" : "-inf" }',
  '{ "input_i" : "-9.00", "input_tp" : "0.80" } fim { "input_i" : "-10.50", "input_tp" : "1.20" }',
  '{ "input_i" : "-71.20", "input_tp" : "-50.00" }',
].map((log) => ({ log, medida: lerRelatorio(log) }));
const extensoes = [["original", "MP3"], ["original", "wma"], ["original", "opus"], ["original", ""], ["flac", "mp3"], ["original", "m4a"]]
  .map(([formato, extensao]) => ({ formato, extensao, saida: extensaoDoVolume(formato, extensao) }));
const bitrates = [0, 64, 96, 128, 160, 192, 256, 320, 900].map((origem) => ({ origem, kbps: taxaDeBits(origem) }));
const pastas = [["Rock", "a.mp3", true], ["Rock", "Ao vivo/c.ogg", true], ["Rock", "Ao vivo/Lado B/d.flac", false], ["", "a.mp3", true]]
  .map(([pasta, dentro, mesmoVolume]) => ({ pasta, dentro, mesmoVolume, lugar: lugarNaSaida(pasta, dentro, mesmoVolume) }));
const fora = ["a.mp3", ".oculto.mp3", ".cache/a.mp3", "Ao vivo - mesmo volume/c.ogg", "Ao vivo - Mesmo Volume/c.ogg", "Ao vivo/c - mesmo volume.ogg"]
  .map((dentro) => ({ dentro, fora: ficaDeFora(dentro) }));

const texto = JSON.stringify({ versao: 1, filtros, completar, relatorios, extensoes, bitrates, pastas, fora }, null, 2) + "\n";
if (process.argv.includes("--conferir")) {
  if (readFileSync(destino, "utf8").replace(/\r\n/g, "\n") !== texto) { console.error("volume-igual-casos.json desatualizado: rode node scripts/volume-igual-casos.mjs"); process.exit(1); }
  console.log("Casos do volume igual em dia.");
} else { writeFileSync(destino, texto); console.log("volume-igual-casos.json gravado."); }
