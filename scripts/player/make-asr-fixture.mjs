// Gera fixtures/player/asr/impressao.json: casos da chave do cache da legenda automática,
// conferidos pelos testes da web, do Windows e do Android.
import { writeFileSync } from "node:fs";
import { asrFingerprint } from "../../lib/player/asr-cache.ts";

export const byteAt = (index) => (index * 31 + 7) & 255;
const cases = [
  { size: 0, model: "small", language: "pt" },
  { size: 10, model: "tiny", language: "auto" },
  { size: (1 << 20) + 10, model: "base", language: "pt" },
  { size: 3 * (1 << 20) + 5, model: "large-v3-turbo", language: "en" },
];
for (const item of cases) {
  const bytes = new Uint8Array(item.size).map((_, index) => byteAt(index));
  item.key = await asrFingerprint(new Blob([bytes]), item.model, item.language);
}
writeFileSync(new URL("../../fixtures/player/asr/impressao.json", import.meta.url),
  `${JSON.stringify({ formula: "SHA-256(\"slt-player-asr-v1\\n\" + tamanho + \"\\n\" + modelo + \"\\n\" + idioma + \"\\n\" + primeiro MiB + último MiB sem sobrepor)", byte: "(i * 31 + 7) & 255", cases }, null, 2)}\n`);
console.log(cases.map((item) => `${item.size} ${item.key}`).join("\n"));
