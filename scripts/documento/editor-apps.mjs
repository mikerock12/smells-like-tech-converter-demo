// Gera a cópia do editor de documentos que os apps carregam offline: o Android na WebView
// (assets/editor-documento) e o Windows na WebView2 (Assets/EditorDocumento). É o mesmo código
// do site (lib/documento). Use --conferir para só verificar se as cópias estão em dia.
import { build } from "esbuild";
import { readFileSync, writeFileSync, mkdirSync, existsSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const raiz = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
const conferir = process.argv.includes("--conferir");
const destinos = [
  join(raiz, "android/app/src/main/assets/editor-documento"),
  join(raiz, "desktop/src/SmellsLikeTech.Converter.Desktop/Assets/EditorDocumento"),
];

const resultado = await build({
  entryPoints: [join(raiz, "lib/documento/nos-apps.ts")],
  bundle: true, minify: true, format: "iife", target: ["es2020", "chrome90"], write: false, legalComments: "none",
  tsconfig: join(raiz, "tsconfig.json"), charset: "utf8", logLevel: "error",
});
const js = resultado.outputFiles[0].text;
const html = `<!DOCTYPE html>
<html lang="pt-BR"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Editor de documentos</title>
<style>html,body{margin:0;height:100%;background:#0f1115;color:#f3f4f6;color-scheme:dark}#editor{padding:8px;box-sizing:border-box;min-height:100%}</style>
</head><body><div id="editor"></div><script src="editor.js"></script></body></html>
`;

let falhou = false;
for (const pasta of destinos) {
  for (const [nome, conteudo] of [["index.html", html], ["editor.js", js]]) {
    const caminho = join(pasta, nome);
    if (conferir) {
      if (!existsSync(caminho) || readFileSync(caminho, "utf8") !== conteudo) { console.error(`Desatualizado: ${caminho}`); falhou = true; }
    } else {
      mkdirSync(pasta, { recursive: true });
      writeFileSync(caminho, conteudo);
    }
  }
}
if (falhou) { console.error("Rode: node scripts/documento/editor-apps.mjs"); process.exit(1); }
console.log(conferir ? "Editor de documentos dos apps em dia." : `Editor de documentos gerado (${(js.length / 1024).toFixed(0)} KiB) em ${destinos.length} pastas.`);
