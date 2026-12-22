// Tradução local de legendas (P08.5) em Chromium e Firefox sem janela: baixa o tradutor pela rota
// /modelos/ do Worker local, traduz para português mantendo os tempos, exporta a trilha traduzida
// e remove o tradutor. O Chromium também traduz pelo pivô. Antes, ponha os arquivos publicados no
// R2 local do ensaio (estado em build/player/web-qa-<porta>/estado):
//   wrangler r2 object put smells-like-tech-converter-instaladores/modelos/<arquivo> --file <arquivo>
//     --local --persist-to build/player/web-qa-4342/estado --config dist/server/wrangler.json
// Uso: node scripts/player/test-browser-traducao.mjs [http://127.0.0.1:4342]
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4342");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const webm = await readFile(new URL("../../fixtures/player/subtitles/webvtt.webm", import.meta.url));
const srt = (linhas) => Buffer.from(linhas.map(([inicio, fim, texto], i) => `${i + 1}\n${inicio} --> ${fim}\n${texto}\n`).join("\n"));
const ingles = srt([["00:00:01,000", "00:00:03,000", "Can you hear me? Hello?"], ["00:00:06,500", "00:00:09,000", "- Who's there?\n- It's me, open the door."], ["00:00:09,500", "00:00:12,000", "<i>Take a deep breath\nand tell me everything.</i>"]]);
const espanhol = srt([["00:00:01,000", "00:00:03,000", "¿Dónde está la estación de tren?"]]);

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? { channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true } : {}) });
  try {
    const context = await browser.newContext({ locale: "pt-BR", viewport: { width: 1280, height: 900 }, acceptDownloads: true });
    await context.addInitScript(() => { delete window.showSaveFilePicker; });
    const page = await context.newPage();
    const servidos = [];
    page.on("response", (response) => {
      const nome = new URL(response.url()).pathname.match(/^\/modelos\/(opus-mt-[^/]+)$/)?.[1];
      if (nome) { assert.equal(response.status(), 200, nome); servidos.push(nome); }
    });
    const errors = [];
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    page.on("console", (message) => { if (["error", "warning"].includes(message.type())) console.error(`[console ${message.type()}] ${message.text()}`); });
    page.on("worker", (worker) => worker.on("close", () => console.error(`[worker encerrado] ${worker.url()}`)));
    const requests = [];
    page.on("request", (request) => { if (!request.url().startsWith(base.origin) && !/^(blob|data):/.test(request.url())) requests.push(request.url()); });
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
    const advanced = page.locator("details", { has: page.locator("summary", { hasText: "Controles avançados" }) }).first();
    for (let attempt = 0; attempt < 20 && !await advanced.evaluate((details) => details.open); attempt++) {
      await advanced.locator("summary").first().click();
      await page.waitForTimeout(250);
    }

    async function traduzir(nome, conteudo, origem, esperado, tempo) {
      await page.locator('input[accept^=".srt,.vtt"]').first().setInputFiles({ name: nome, mimeType: "text/plain", buffer: conteudo });
      const editor = page.locator("details.slt-subtitle-editor").first();
      await editor.locator("summary", { hasText: nome }).waitFor();
      if (!await editor.evaluate((details) => details.open)) await editor.locator("summary").click();
      await editor.getByRole("combobox", { name: "Idioma da legenda" }).selectOption(origem);
      // Espera a conferência dos arquivos: o botão só fica ativo depois dela.
      const acao = editor.locator("button:enabled", { hasText: /Baixar tradutor|Traduzir para português/ });
      await acao.waitFor({ timeout: 30_000 });
      if (/Baixar/.test(await acao.innerText())) await acao.click();
      await editor.getByRole("button", { name: "Traduzir para português" }).click({ timeout: 120_000 });
      await editor.getByText("A tradução abriu na outra trilha de legenda.").waitFor({ timeout: 240_000 });
      const traduzida = page.locator("details.slt-subtitle-editor").nth(1);
      await traduzida.locator("summary", { hasText: origem === "en" ? "· português" : "(via inglês)" }).waitFor();
      if (!await traduzida.evaluate((details) => details.open)) await traduzida.locator("summary").click();
      await traduzida.locator(".slt-subtitle-list li", { hasText: tempo }).filter({ hasText: esperado }).waitFor();
      return { editor, traduzida };
    }

    const { editor, traduzida } = await traduzir("ingles.srt", ingles, "en", "Quem está aí?", "00:00:06.500");
    await traduzida.locator(".slt-subtitle-list li", { hasText: "00:00:01.000" }).filter({ hasText: "Olá?" }).waitFor();
    const download = page.waitForEvent("download");
    await traduzida.getByRole("button", { name: "Exportar SRT" }).click();
    const arquivo = await download;
    assert.equal(arquivo.suggestedFilename(), "ingles-traduzida.srt");
    const exportado = await readFile(await arquivo.path(), "utf8");
    assert.match(exportado, /00:00:06,500 --> 00:00:09,000\r?\n- Quem está aí\?\r?\n- Sou eu, abra a porta\./);
    assert.match(exportado, /00:00:09,500 --> 00:00:12,000\r?\n<i>[^\n]+\r?\n[^\n]+<\/i>/);
    if (driver.name() === "chromium") {
      await traduzir("espanhol.srt", espanhol, "other", "estação", "00:00:01.000");
      assert.ok(servidos.some((nome) => nome.startsWith("opus-mt-mul-en")));
    }
    await editor.getByRole("button", { name: "Remover tradutor" }).click();
    await editor.getByRole("button", { name: /Baixar tradutor/ }).waitFor();
    assert.deepEqual(requests, [], "A tradução não pode acessar outros servidores.");
    assert.deepEqual(errors, []);
    console.log(`${driver.name()}: tradução local com tempos preservados, exportação "-traduzida" e remoção do tradutor (${servidos.length} arquivos servidos)`);
  } catch (failure) {
    const page = browser.contexts()[0]?.pages()[0];
    if (page) console.error(await page.locator(".slt-subtitle-translation").allInnerTexts().catch(() => []));
    if (page) await page.screenshot({ path: `build/player/traducao-${driver.name()}.png`, fullPage: true }).catch(() => undefined);
    throw failure;
  } finally {
    await browser.close();
  }
}
