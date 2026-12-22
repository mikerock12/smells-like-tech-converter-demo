// Ensaio sem janela dos rótulos de modelo pelo benefício (Chromium): a página de transcrição anuncia o benefício
// no topo com o selo técnico, e o seletor mostra "Qualidade da transcrição" com o nome do modelo no detalhe.
// Uso: node scripts/player/test-rotulos-modelos.mjs <site local>
import assert from "node:assert/strict";
import { chromium } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4343");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const browser = await chromium.launch({ headless: true, channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true });
try {
  const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 860 } });
  await page.goto(new URL("/converter/audio-para-texto", base).href);
  const beneficio = page.locator(".converter__beneficio");
  await beneficio.waitFor();
  assert.match(await beneficio.innerText(), /Transcreva com qualidade máxima, sem mandar o áudio para servidor\./);
  assert.match(await beneficio.locator(".selo-tecnico").innerText(), /motor Whisper · modelo Large disponível/);
  // Um WAV mudo de 1 s basta para abrir as opções da ferramenta.
  const amostras = 8000, wav = Buffer.alloc(44 + amostras * 2);
  wav.write("RIFF", 0); wav.writeUInt32LE(36 + amostras * 2, 4); wav.write("WAVEfmt ", 8); wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22); wav.writeUInt32LE(8000, 24); wav.writeUInt32LE(16000, 28);
  wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34); wav.write("data", 36); wav.writeUInt32LE(amostras * 2, 40);
  await page.locator('input[type="file"]').first().setInputFiles({ name: "mudo.wav", mimeType: "audio/wav", buffer: wav });
  const grupo = page.locator(".grupo").first();
  await grupo.locator(".grupo__ferramenta select").selectOption("voz.transcrever");
  const campo = grupo.locator("label.field").filter({ has: page.getByText("Qualidade da transcrição", { exact: true }) });
  await campo.waitFor({ timeout: 15000 });
  const select = campo.locator("select");
  const opcoes = await select.locator("option").allInnerTexts();
  assert.deepEqual(opcoes, ["Equilibrado (recomendado)", "Rápido", "Alta qualidade", "Qualidade máxima"]);
  assert.equal(await select.inputValue(), "small");
  assert.match(await campo.locator(".field__ajuda").innerText(), /Motor Whisper Small/);
  await select.selectOption("large");
  assert.match(await campo.locator(".field__ajuda").innerText(), /Demora mais.*Motor Whisper Large v3/);
  await page.screenshot({ path: "build/entrega-1.0.58/rotulos-transcricao.png" });
  console.log("OK rótulos:", opcoes.join(" | "));
} finally {
  await browser.close();
}
