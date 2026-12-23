// Legenda salva por vídeo, em Chromium e Firefox sem janela: abre um vídeo, carrega um SRT, atrasa a
// legenda, salva, recarrega a página, reabre o mesmo vídeo e confere que ela volta com a sincronia;
// outro vídeo abre sem legenda e apagar funciona. Nenhum som: o vídeo de teste não tem áudio.
// Uso: node scripts/player/test-browser-legenda-salva.mjs [http://127.0.0.1:4342]
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4342");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const webm = await readFile(new URL("../../fixtures/player/subtitles/webvtt.webm", import.meta.url));
const outro = Buffer.concat([webm, Buffer.from([0xec, 0x81, 0x00])]);
const srt = Buffer.from("1\n00:00:01,000 --> 00:00:03,000\nOlá, ação!\n");

async function abrir(page, buffer, nome) {
  await page.goto(new URL("/player", base).href);
  const button = page.getByRole("button", { name: "Abrir arquivos", exact: true });
  let chooser;
  for (let attempt = 0; !chooser && attempt < 10; attempt++) {
    const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
    await button.click();
    chooser = await selected;
  }
  assert.ok(chooser, "O seletor de arquivos do Player não respondeu.");
  await chooser.setFiles({ name: nome, mimeType: "video/webm", buffer });
  await page.locator(".slt-player-title strong", { hasText: nome }).waitFor();
}

async function painel(page) {
  const advanced = page.locator("details", { has: page.locator("summary", { hasText: "Controles avançados" }) }).first();
  for (let attempt = 0; attempt < 20 && !await advanced.evaluate((details) => details.open); attempt++) {
    await advanced.locator("summary").first().click();
    await page.waitForTimeout(250);
  }
}

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? { channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true } : {}) });
  try {
    const context = await browser.newContext({ locale: "pt-BR", viewport: { width: 1280, height: 900 } });
    const page = await context.newPage();
    const errors = [];
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    await abrir(page, webm, "filme.webm");
    await painel(page);
    await page.locator('input[accept^=".srt,.vtt"]').first().setInputFiles({ name: "minha.srt", mimeType: "text/plain", buffer: srt });
    const editor = page.locator("details.slt-subtitle-editor").first();
    await editor.locator("summary", { hasText: "minha.srt" }).waitFor();
    if (!await editor.evaluate((details) => details.open)) await editor.locator("summary").click();
    const atraso = editor.getByRole("spinbutton", { name: /Atraso/ }).first();
    await atraso.fill("1.5");
    await atraso.blur();
    await page.getByRole("button", { name: "Salvar legenda para este vídeo", exact: true }).click();
    await page.getByText("Legenda salva. Ela volta sozinha quando você abrir este vídeo.").waitFor();

    // Mesmo conteúdo com outro nome: a legenda é do vídeo, não do nome do arquivo.
    await abrir(page, webm, "renomeado.webm");
    await painel(page);
    await page.getByText("Legenda salva carregada").waitFor();
    await editor.locator("summary", { hasText: "minha.srt" }).waitFor();
    if (!await editor.evaluate((details) => details.open)) await editor.locator("summary").click();
    assert.equal(await atraso.inputValue(), "1.5", "a sincronia volta junto");

    await abrir(page, outro, "outro.webm");
    await painel(page);
    await page.waitForTimeout(1000);
    assert.equal(await page.locator("details.slt-subtitle-editor").count(), 0, "outro vídeo abre sem a legenda");

    await abrir(page, webm, "filme.webm");
    await painel(page);
    await page.getByRole("button", { name: "Apagar legenda salva", exact: true }).click();
    await page.getByText("Legenda salva apagada. A que está aberta continua na tela.").waitFor();
    await abrir(page, webm, "filme.webm");
    await painel(page);
    await page.waitForTimeout(1000);
    assert.equal(await page.locator("details.slt-subtitle-editor").count(), 0, "apagada não volta");
    assert.deepEqual(errors, []);
    console.log(`${driver.name()}: legenda salva, reaberta com a sincronia e apagada`);
  } finally { await browser.close(); }
}
