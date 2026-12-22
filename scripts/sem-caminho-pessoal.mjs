import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

// Compiladores gravam nos binários o caminho das pastas do PC, e a pasta do usuário traz o nome
// dele. Nada que sai para o público pode levar esse caminho.
// Uso: node scripts/sem-caminho-pessoal.mjs <arquivo ou pasta> [...]
const casa = homedir();
const formas = [casa, casa.replaceAll("\\", "/"), casa.replaceAll("\\", "\\\\")]
  .flatMap(texto => [Buffer.from(texto, "utf8"), Buffer.from(texto, "utf16le")]);
// Pesos dos modelos: grandes demais e sem caminhos de compilação.
const ignorar = /\.(onnx|bin)$/i;

export function arquivosComCaminhoPessoal(alvo) {
  if (statSync(alvo).isDirectory()) return readdirSync(alvo).flatMap(nome => arquivosComCaminhoPessoal(join(alvo, nome)));
  if (ignorar.test(alvo)) return [];
  const conteudo = readFileSync(alvo);
  return formas.some(forma => conteudo.includes(forma)) ? [alvo] : [];
}

export function conferirSemCaminhoPessoal(...alvos) {
  const achados = alvos.flatMap(arquivosComCaminhoPessoal);
  if (achados.length) throw new Error(`A pasta do usuário deste PC aparece em:\n${achados.join("\n")}`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const alvos = process.argv.slice(2);
  if (!alvos.length || alvos.some(alvo => !existsSync(alvo))) throw new Error("Informe arquivos ou pastas existentes.");
  conferirSemCaminhoPessoal(...alvos);
  console.log("Nenhum caminho pessoal nos arquivos conferidos.");
}
