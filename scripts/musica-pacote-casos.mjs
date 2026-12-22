/**
 * Gera packages/converter-core/musica-pacote-casos.json: as regras do pacote de faixas
 * (combinações, nomes, validação, vídeo e o projeto de cada arquivo) com o "esperado"
 * calculado pela referência em JS. Rode depois de mudar musica-pacote.mjs:
 *
 *   node scripts/musica-pacote-casos.mjs
 *
 * MusicStemPackageTests (C#) e PacoteDeFaixasTest (Kotlin) recalculam e comparam.
 */

import { writeFileSync } from "node:fs";
import { novoEfeito } from "../packages/converter-core/musica-dsp.mjs";
import { esperadoDoPacote } from "../packages/converter-core/musica-pacote-casos.mjs";

const efeito = (tipo, id, extra = {}) => ({ ...novoEfeito(tipo, id), ...extra });

const entrada = {
  modelos: ["spleeter", "roformer"],
  nomesDeGrupo: [
    { modelo: "spleeter", faixas: ["vozes"] },
    { modelo: "spleeter", faixas: ["baixo", "vozes"] },
    { modelo: "spleeter", faixas: ["vozes", "bateria", "baixo"] },
    { modelo: "spleeter", faixas: ["vozes", "bateria", "baixo", "outros"] },
    { modelo: "roformer", faixas: ["guitarra", "baixo", "piano"] },
  ],
  nomes: {
    titulo: "Minha Música: Ação!",
    grupos: [{ nome: "Voz", faixas: ["vozes"] }, { nome: "voz", faixas: ["baixo"] }, { nome: "Sem bateria", faixas: ["vozes", "baixo", "outros"] }, { nome: "***", faixas: ["outros"] }],
    extensao: "wav",
  },
  problemas: [
    { modelo: "spleeter", grupos: [] },
    { modelo: "spleeter", grupos: [{ nome: "Voz", faixas: [] }] },
    { modelo: "spleeter", grupos: [{ nome: "Guitarra", faixas: ["guitarra"] }] },
    { modelo: "spleeter", grupos: [{ nome: "A", faixas: ["vozes", "vozes"] }] },
    { modelo: "spleeter", grupos: [{ nome: "A", faixas: ["vozes"] }, { nome: "a", faixas: ["baixo"] }] },
    { modelo: "spleeter", grupos: [{ nome: " ", faixas: ["vozes"] }] },
    { modelo: "roformer", grupos: [{ nome: "Guitarra", faixas: ["guitarra"] }] },
    { modelo: "nenhum", grupos: [{ nome: "Voz", faixas: ["vozes"] }] },
  ],
  arquivo: {
    modelo: "spleeter",
    taxa: 48000,
    ajustes: {
      vozes: { ganhoDb: -3, pan: 20, efeitos: [efeito("compressor", "fx-comp"), efeito("reverberacao", "fx-rev", { mistura: 0.3 })] },
      baixo: { ganhoDb: 2, pan: -10, efeitos: [efeito("equalizador", "fx-eq", { gravesDb: 6 })] },
    },
    master: [efeito("limitador", "fx-lim", { tetoDb: -1 })],
    grupo: { nome: "Voz e baixo", faixas: ["baixo", "vozes"] },
    quadros: 9600,
    geradores: {
      vozes: { tipo: "ruido", semente: 3, amplitude: 0.3, canais: 2 },
      baixo: { tipo: "seno", frequencia: 55, amplitude: 0.5, canais: 2 },
      bateria: { tipo: "impulsos", periodo: 2400, amplitude: 0.8, canais: 2 },
      outros: { tipo: "seno", frequencia: 440, amplitude: 0.2, canais: 2 },
    },
    amostras: [0, 1, 100, 2400, 4800, 9599],
  },
  tratamentos: [
    null,
    { refinarAgudos: true, reduzirRuido: true, restauracao: 60, aceleracao: true },
    { refinarAgudos: "sim", restauracao: 150.6 },
    { restauracao: -5, aceleracao: 1 },
  ],
};

const caso = { descricao: "Regras do pacote de faixas do conversor: combinações, nomes, validação, vídeo e mistura de um arquivo.", entrada, esperado: esperadoDoPacote(entrada) };
writeFileSync(new URL("../packages/converter-core/musica-pacote-casos.json", import.meta.url), `${JSON.stringify(caso, null, 2)}\n`);
console.log("musica-pacote-casos.json gravado.");
