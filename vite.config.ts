import { fileURLToPath } from "node:url";
import vinext from "vinext";
import { defineConfig } from "vite";
const headers = { "Cross-Origin-Opener-Policy": "same-origin", "Cross-Origin-Embedder-Policy": "require-corp", "Cross-Origin-Resource-Policy": "same-origin" };
export default defineConfig({ build: { target: "es2022" }, worker: { format: "es" }, server: { headers }, preview: { headers },
  resolve: { alias: { "cloudflare:workers": fileURLToPath(new URL("./lib/sem-cloudflare.ts", import.meta.url)) } }, plugins: [vinext()] });
