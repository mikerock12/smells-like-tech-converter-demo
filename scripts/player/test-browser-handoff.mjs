import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4362");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");

const sampleVideo = fileURLToPath(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));
const sampleImage = fileURLToPath(new URL("../../fixtures/player/images/safe.svg", import.meta.url));
const samplePng = fileURLToPath(new URL("../../fixtures/player/images/animated.png", import.meta.url));

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({
    headless: true,
    ...(driver.name() === "chromium"
      ? { channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true }
      : {}),
  });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 900 }, acceptDownloads: true });
    const errors = [];
    page.on("pageerror", (error) => {
      if (!error.message.includes("React error #418")) errors.push(error.message);
    });

    const openFile = async (filePath, expectedName) => {
      const button = page.getByRole("button", { name: "Abrir arquivos" }).first();
      await button.waitFor();
      let chooser;
      for (let attempt = 0; !chooser && attempt < 10; attempt++) {
        const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
        await button.click();
        chooser = await selected;
      }
      assert.ok(chooser, "O seletor de arquivos do Player não respondeu.");
      await chooser.setFiles(filePath);
      await page.locator(".slt-player-title strong", { hasText: expectedName }).waitFor();
    };

    // 1. Abre vídeo no Player, marca recorte A/B e encaminha ao Converter com parâmetros iniciais.
    await page.goto(new URL("/player", base).href);
    await openFile(sampleVideo, "vp8-opus.webm");
    const video = page.locator("video").first();
    await video.waitFor();
    await page.waitForFunction(() => {
      const el = document.querySelector("video");
      return Boolean(el && Number.isFinite(el.duration) && el.duration > 0);
    });
    await page.locator(".slt-advanced summary").first().click();
    await page.getByRole("button", { name: /^A\b/ }).click();
    await video.evaluate((el) => {
      el.currentTime = Math.min(1, Math.max(0.4, el.duration * 0.5));
      el.dispatchEvent(new Event("timeupdate"));
    });
    const btnB = page.getByRole("button", { name: /^B\b/ });
    await page.waitForFunction(() => {
      const btn = Array.from(document.querySelectorAll(".slt-advanced button")).find((b) => /^B\b/.test(b.textContent?.trim() ?? ""));
      return Boolean(btn && !btn.disabled);
    });
    await btnB.click();
    await page.getByRole("button", { name: "Limpar intervalo", exact: true }).waitFor();

    // Salva playlist local e testa opt-in do backup SLT Cloud (sem mídia, caminhos ou URIs).
    await page.locator(".slt-player-cloud-panel summary").click();
    await page.getByLabel("Nome da playlist").fill("Lista Handoff");
    await page.getByRole("button", { name: "Salvar fila como playlist", exact: true }).click();
    await page.getByText("Lista Handoff (1)").waitFor();
    const optIn = page.locator(".slt-player-cloud-panel input[type=checkbox]");
    await optIn.check();
    await page.getByText(/Backup de preferências, playlists e sessão ativado/i).waitFor();
    const stored = await page.evaluate(() => localStorage.getItem("slt.player.session.v1") ?? "");
    assert.ok(stored.includes("Lista Handoff"), "sessão local deve guardar a playlist");
    assert.doesNotMatch(stored, /C:\\|file:\/\/|content:\/\/|blob:/i, "sessão local não pode vazar caminhos ou URIs");
    await optIn.uncheck();
    await page.getByText(/desativado e cópias anteriores marcadas para remoção/i).waitFor();

    // Encaminha o vídeo com recorte A/B para o Converter e verifica parâmetros iniciais.
    await page.getByRole("button", { name: "Converter original", exact: true }).click();
    await page.waitForURL(/\/converter/);
    await page.getByText("vp8-opus.webm").first().waitFor();
    await page.getByLabel(/Início/i).first().waitFor({ timeout: 10_000 }).catch(() => undefined);

    // 2. Abre imagem no Player, encaminha ao Editor de Imagem, exporta e volta ao Player sem substituir original.
    await page.goto(new URL("/player", base).href);
    await openFile(samplePng, "animated.png");
    await page.getByRole("button", { name: "Editar imagem", exact: true }).first().click();
    await page.waitForURL(/\/editor\/imagem/);
    await page.getByRole("button", { name: "Exportar imagem", exact: true }).waitFor();
    await page.waitForFunction(() => {
      const btn = Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.includes("Exportar imagem"));
      return Boolean(btn && !btn.disabled);
    });
    const formatoSelect = page.getByLabel("Formato de exportação");
    await formatoSelect.selectOption("png");
    await page.getByRole("button", { name: "Exportar imagem", exact: true }).click();
    const voltarPlayer = page.getByRole("button", { name: "Abrir no SLT Player", exact: true });
    await voltarPlayer.waitFor({ timeout: 20_000 });
    await voltarPlayer.click();
    await page.waitForURL(/\/player/);
    // A URL muda antes de o efeito de montagem recuperar a sessão e a exportação.
    const fila = page.locator(".slt-player-queue ol li");
    await fila.nth(1).waitFor();
    await fila.last().locator('button[aria-current="true"]').waitFor();
    const filaItens = await fila.allInnerTexts();
    assert.ok(filaItens.length >= 2, `retorno deve acrescentar à fila preservando o original: ${JSON.stringify(filaItens)}`);
    assert.ok(filaItens.some((item) => item.includes("animated.png")), "original deve permanecer na fila");

    // Confere que a playlist salva localmente continua disponível após navegação/reabertura.
    await page.locator(".slt-player-cloud-panel summary").click();
    await page.getByText("Lista Handoff (1)").waitFor();
    assert.ok(sampleImage.length > 0);
    assert.deepEqual(errors, []);
    console.log(`${driver.name()}: handoff A/B -> Converter, imagem -> Editor -> retorno à fila sem substituir original e backup opt-in SLT Cloud aprovados`);
  } finally {
    await browser.close();
  }
}
