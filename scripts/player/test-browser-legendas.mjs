// Legendas de texto dentro do vídeo e aparência das legendas, em Chromium e Firefox sem janela.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4342");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const webm = await readFile(new URL("../../fixtures/player/subtitles/webvtt.webm", import.meta.url));

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true,
  } : {}) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 900 } });
    const errors = [];
    // React #418 vem da hidratação do cabeçalho comum do site e já aparece fora do Player.
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    const requests = [];
    page.on("request", (request) => { if (!request.url().startsWith(base.origin) && !request.url().startsWith("blob:") && !request.url().startsWith("data:")) requests.push(request.url()); });
    await page.goto(new URL("/player", base).href);
    const button = page.getByRole("button", { name: "Abrir arquivos", exact: true });
    let chooser;
    for (let attempt = 0; !chooser && attempt < 10; attempt++) {
      const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
      await button.click();
      chooser = await selected;
    }
    assert.ok(chooser, "O seletor de arquivos do Player não respondeu.");
    await chooser.setFiles({ name: "legendado.webm", mimeType: "video/webm", buffer: webm });
    await page.locator(".slt-player-title strong", { hasText: "legendado.webm" }).waitFor();
    // Abre "Controles avançados" e confere que abriu: um clique antes da hidratação se perde no Firefox.
    const advanced = page.locator("details", { has: page.locator("summary", { hasText: "Controles avançados" }) }).first();
    for (let attempt = 0; attempt < 20 && !await advanced.evaluate((details) => details.open); attempt++) {
      await advanced.locator("summary").first().click();
      await page.waitForTimeout(250);
    }

    const embedded = page.locator("fieldset.slt-embedded");
    try {
      await embedded.getByRole("button", { name: /Usar esta legenda · #1 · webvtt/ }).click({ timeout: 15_000 });
    } catch (failure) {
      await page.screenshot({ path: `build/player/legendas-${driver.name()}.png`, fullPage: true });
      console.error(await page.locator(".slt-playback").innerText().catch(() => "(sem .slt-playback)"));
      throw failure;
    }
    await embedded.getByText(/Legenda do arquivo carregada: 2 trechos/).waitFor();
    await page.locator("video").evaluate((video) => { video.currentTime = 0.6; });
    const bottom = page.locator(".slt-captions:not(.slt-captions-top)");
    await bottom.getByText("Olá, ação", { exact: true }).waitFor();

    // A mesma trilha na segunda posição aparece no alto do vídeo.
    await embedded.getByRole("combobox", { name: "Carregar em" }).selectOption("1");
    await embedded.getByRole("button", { name: /Usar esta legenda · #1/ }).click();
    await page.locator(".slt-captions-top").getByText("Olá, ação", { exact: true }).waitFor();

    const style = page.locator("details.slt-subtitle-style");
    await style.locator("summary").click();
    await style.getByRole("slider", { name: /Tamanho/ }).fill("150");
    await style.getByRole("combobox", { name: "Cor" }).selectOption("#ffe15a");
    await style.getByRole("checkbox", { name: "Sombra no texto" }).uncheck();
    const computed = await bottom.evaluate((element) => ({ size: element.style.getPropertyValue("--slt-sub-size"), color: getComputedStyle(element).color, shadow: getComputedStyle(element).textShadow }));
    assert.deepEqual(computed, { size: "1.5", color: "rgb(255, 225, 90)", shadow: "none" });
    const saved = JSON.parse(await page.evaluate(() => localStorage.getItem("slt-player-subtitle-style")));
    assert.equal(saved.size, 150);
    await page.reload();
    assert.equal(JSON.parse(await page.evaluate(() => localStorage.getItem("slt-player-subtitle-style"))).color, "#ffe15a");
    assert.deepEqual(requests, [], "A leitura das legendas não pode acessar outros servidores.");
    assert.deepEqual(errors, []);
    console.log(`${driver.name()}: legenda WebVTT do WebM nas duas posições, aparência aplicada e guardada`);
  } finally {
    await browser.close();
  }
}
