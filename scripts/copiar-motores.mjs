#!/usr/bin/env node
/**
 * Copia para public/motores/ os arquivos que precisam ser servidos da nossa origem e
 * que o empacotador não resolve sozinho: worker, núcleos e idiomas do Tesseract,
 * mapas de caracteres, fontes e decodificadores de PDF.
 *
 * Roda antes do build e do dev. A pasta é ignorada pelo git: os binários já vivem
 * em node_modules, com versões e integridade registradas no lockfile.
 */
import { copyFileSync, cpSync, mkdirSync, readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const raiz = join(dirname(fileURLToPath(import.meta.url)), "..");
const destino = join(raiz, "public", "motores", "tesseract");
mkdirSync(destino, { recursive: true });

copyFileSync(join(raiz, "node_modules", "tesseract.js", "dist", "worker.min.js"), join(destino, "worker.min.js"));

const nucleo = join(raiz, "node_modules", "tesseract.js-core");
let copiados = 1;
for (const arquivo of readdirSync(nucleo)) {
  if (/^tesseract-core.*\.(js|wasm)$/.test(arquivo)) {
    copyFileSync(join(nucleo, arquivo), join(destino, arquivo));
    copiados += 1;
  }
}

console.log(`motores: ${copiados} arquivos do Tesseract em public/motores/tesseract`);

// Pacotes fixados no lockfile: nenhuma consulta a CDN durante a conversão.
const idiomas = join(destino, "idiomas");
mkdirSync(idiomas, { recursive: true });
for (const idioma of ["por", "eng", "spa"]) {
  copyFileSync(join(raiz, "node_modules", "@tesseract.js-data", idioma, "4.0.0_best_int", `${idioma}.traineddata.gz`), join(idiomas, `${idioma}.traineddata.gz`));
}
for (const pasta of ["cmaps", "standard_fonts", "wasm"]) {
  cpSync(join(raiz, "node_modules", "pdfjs-dist", pasta), join(raiz, "public", "motores", "pdfjs", pasta), { recursive: true });
}
console.log("motores: idiomas OCR e recursos de PDF servidos pelo próprio site");

// Somente o runtime WASM CPU: os builds JSEP/asyncify são maiores e não são usados aqui.
const recorte = join(raiz, "public", "motores", "recorte");
mkdirSync(recorte, { recursive: true });
// ort.webgpu.min.mjs e o .asyncify.mjs carregam o runtime com WebGPU (placa de vídeo) em tempo
// de execução, fora do bundle; o .asyncify.wasm (25,5 MiB) passa do limite de arquivo do
// Workers e vem do R2, por /modelos/ (lib/musica/separacao.worker.ts).
for (const nome of ["ort-wasm-simd-threaded.mjs", "ort-wasm-simd-threaded.wasm", "ort.webgpu.min.mjs", "ort-wasm-simd-threaded.asyncify.mjs"]) {
  copyFileSync(join(raiz, "node_modules", "onnxruntime-web", "dist", nome), join(recorte, nome));
}
for (const nome of ["u2netp.onnx", "LICENSE", "README.md"]) copyFileSync(join(raiz, "packages", "recorte", nome), join(recorte, nome));
copyFileSync(join(raiz, "packages", "recorte", "LICENSE-ONNX-Runtime"), join(recorte, "LICENSE-ONNX-Runtime"));

// Dublagem: llama.cpp em WebAssembly/WebGPU (wllama, MIT) e o executor das vozes prontas.
const dublagem = join(raiz, "public", "motores", "dublagem");
mkdirSync(dublagem, { recursive: true });
copyFileSync(join(raiz, "node_modules", "@wllama", "wllama", "esm", "wasm", "wllama.wasm"), join(dublagem, "wllama.wasm"));
for (const nome of ["vozes.js", "llama.cpp-LICENSE.txt"]) copyFileSync(join(raiz, "packages", "dublagem", nome), join(dublagem, nome));

const nativo = join(raiz, "public", "motores", "nativo");
mkdirSync(nativo, { recursive: true });
for (const nome of ["slt_native.wasm", "slt_native.json"]) {
  copyFileSync(join(raiz, "packages", "nativo", nome), join(nativo, nome));
}
