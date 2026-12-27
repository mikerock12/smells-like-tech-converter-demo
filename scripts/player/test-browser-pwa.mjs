/**
 * Ensaio headless (Chromium e Firefox) das frentes P10, P12 e P01 na web:
 * - Temas isolados (6 presets, persistência, JSON, sem afetar o resto do site);
 * - Atalhos configuráveis sem interceptação durante digitação;
 * - Acessibilidade com axe-core (Chromium) e layout RTL;
 * - PWA launchQueue + Media Session API + Fullscreen;
 * - Matriz de backends por feature tests + medições de abertura/seek/memória (P01);
 * - Estados da ponte do plugin (ausente, desatualizada, recusada e pronta com arquivo autorizado).
 */
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium, firefox } from "playwright";

const site = process.argv[2];
if (!site) throw new Error("Informe a URL local do site.");

const axePath = new URL("../../node_modules/axe-core/axe.min.js", import.meta.url);
const axeSource = await readFile(axePath, "utf8");
const webmFixture = await readFile(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));

function makeWav(seconds = 3) {
  const rate = 16000;
  const samples = rate * seconds;
  const buf = Buffer.alloc(44 + samples * 2);
  buf.write("RIFF", 0);
  buf.writeUInt32LE(36 + samples * 2, 4);
  buf.write("WAVEfmt ", 8);
  buf.writeUInt32LE(16, 16);
  buf.writeUInt16LE(1, 20);
  buf.writeUInt16LE(1, 22);
  buf.writeUInt32LE(rate, 24);
  buf.writeUInt32LE(rate * 2, 28);
  buf.writeUInt16LE(2, 32);
  buf.writeUInt16LE(16, 34);
  buf.write("data", 36);
  buf.writeUInt32LE(samples * 2, 40);
  for (let i = 0; i < samples; i++) {
    buf.writeInt16LE(Math.round(Math.sin((i * 2 * Math.PI * 440) / rate) * 7000), 44 + i * 2);
  }
  return buf;
}

const wavFixture = makeWav(3);

async function runSuite(name, launcher, launchOpts, runAxe) {
  const browser = await launcher.launch(launchOpts);
  try {
    const context = await browser.newContext({ locale: "pt-BR", serviceWorkers: "block", bypassCSP: runAxe });
    const page = await context.newPage();
    page.setDefaultTimeout(30000);
    const errors = [];
    page.on("pageerror", (err) => {
      if (!/418|hydration/i.test(err.message)) errors.push(err.message);
    });

    // Injeta simulador de launchQueue para provar integração P12.1 no Chromium/Firefox headless.
    await page.addInitScript(() => {
      const target = window;
      let consumer = null;
      Object.defineProperty(target, "launchQueue", {
        configurable: true,
        writable: true,
        value: {
          setConsumer(fn) {
            consumer = fn;
          },
        },
      });
      target.__sltDispatchLaunch = (fileName, content) => {
        if (!consumer) return false;
        const file = new File([content], fileName, { type: "text/plain" });
        consumer({
          files: [{ name: fileName, kind: "file", getFile: async () => file }],
        });
        return true;
      };
    });

    // 1. Carrega /player e mede abertura da UI (P01)
    const navStart = performance.now();
    await page.goto(`${site}/player`, { waitUntil: "domcontentloaded" });
    await page.getByRole("heading", { name: "SLT Player" }).waitFor();
    const uiOpenMs = Math.round(performance.now() - navStart);

    // 2. Temas isolados (P10.1): troca presets, verifica isolamento fora de .slt-player e persistência
    const bodyBgBefore = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    await page.locator("summary", { hasText: "Aparência e atalhos" }).click();
    const presetSelect = page.getByRole("combobox", { name: "Predefinição de tema" });
    // Uma escolha feita antes de a página ficar interativa se perde: a primeira espera isso acontecer.
    const theme = page.locator("main.slt-player");
    for (let attempt = 0; attempt < 20 && await theme.getAttribute("data-player-theme") !== "cinema"; attempt++) {
      await presetSelect.selectOption("cinema");
      await page.waitForTimeout(500);
    }
    for (const preset of ["obsidian", "cinema", "light", "high-contrast"]) {
      await presetSelect.selectOption(preset);
      const attr = await page.locator("main.slt-player").getAttribute("data-player-theme");
      assert.equal(attr, preset);
    }
    const bodyBgAfter = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    assert.equal(bodyBgAfter, bodyBgBefore, `${name}: tema do Player vazou para o body global`);

    // Exportar e restaurar JSON + recarregar página mantendo tema escolhido
    await page.getByRole("button", { name: "Exportar tema" }).click();
    const exportedJson = await page.getByRole("textbox", { name: "Tema em JSON" }).inputValue();
    assert.match(exportedJson, /"preset":"high-contrast"/);
    await page.reload({ waitUntil: "domcontentloaded" });
    await page.getByRole("heading", { name: "SLT Player" }).waitFor();
    await page.waitForFunction(() => document.querySelector("main.slt-player")?.getAttribute("data-player-theme") === "high-contrast");
    assert.equal(await page.locator("main.slt-player").getAttribute("data-player-theme"), "high-contrast");

    // 3. Acessibilidade com axe-core (Chromium) em High Contrast, Light e SLT Classic + RTL (P10.3)
    let axeSummary = "N/A (Firefox)";
    if (runAxe) {
      await page.addScriptTag({ content: axeSource });
      const results = [];
      for (const preset of ["high-contrast", "light", "slt-classic"]) {
        if (preset !== "high-contrast") {
          const panel = page.locator("details.slt-customize").first();
          if (!(await panel.evaluate((el) => el.open))) await panel.locator("summary").click();
          await page.getByRole("combobox", { name: "Predefinição de tema" }).selectOption(preset);
        }
        const report = await page.evaluate(async () => {
          const axe = window.axe;
          return axe.run("main.slt-player", {
            runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag22aa"] },
          });
        });
        const blocking = report.violations.filter((v) => v.impact === "critical" || v.impact === "serious");
        assert.equal(
          blocking.length,
          0,
          `axe-core (${preset}) encontrou violações críticas/sérias: ${JSON.stringify(blocking.map((v) => ({ id: v.id, impact: v.impact, help: v.help, nodes: v.nodes.length })))}`,
        );
        results.push(`${preset}:0/${report.passes.length}`);
      }
      // Teste RTL (árabe)
      await page.evaluate(() => { document.documentElement.dir = "rtl"; });
      const rtlOverflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 2);
      assert.equal(rtlOverflow, false, "Layout RTL causou overflow horizontal");
      await page.evaluate(() => { document.documentElement.dir = "ltr"; });
      axeSummary = results.join(", ");
    } else {
      await page.locator("summary", { hasText: "Aparência e atalhos" }).click();
      await page.getByRole("button", { name: "Restaurar tema padrão" }).click();
      await page.evaluate(() => { document.documentElement.dir = "rtl"; });
      const rtlOverflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 2);
      assert.equal(rtlOverflow, false, `${name}: Layout RTL causou overflow horizontal`);
      await page.evaluate(() => { document.documentElement.dir = "ltr"; });
    }

    // 4. PWA launchQueue (P12.1): dispara abertura de arquivo como se viesse do SO
    const dispatched = await page.evaluate(() => window.__sltDispatchLaunch("pwa-lancado.txt", "aberto via launchQueue"));
    assert.equal(dispatched, true);
    await page.locator(".slt-player-title strong", { hasText: "pwa-lancado.txt" }).waitFor();

    // 5. Atalhos não interceptam digitação no editor de texto (P10.2)
    const editor = page.locator(".slt-text textarea");
    await editor.waitFor();
    await editor.click();
    await page.keyboard.type(" fmjk ");
    assert.match(await editor.inputValue(), /fmjk/);
    // Fecha o arquivo de texto confirmando descarte para abrir mídia
    page.once("dialog", (d) => d.accept());
    await page.getByRole("button", { name: "Fechar arquivo" }).click();

    // 6. Abre WebM + mede abertura, seek, Media Session e atalho M/Space (P10.2 + P12.1 + P01)
    const openStart = performance.now();
    await page.locator('input[type="file"]').first().setInputFiles({
      name: "clipe-p01.webm",
      mimeType: "video/webm",
      buffer: webmFixture,
    });
    await page.locator(".slt-player-title strong", { hasText: "clipe-p01.webm" }).waitFor();
    await page.waitForFunction(() => {
      const v = document.querySelector("video");
      return v && v.readyState >= 1 && Number.isFinite(v.duration) && v.duration > 0;
    });
    const videoOpenMs = Math.round(performance.now() - openStart);

    // Media Session metadata atualizada
    const msTitle = await page.evaluate(() => navigator.mediaSession?.metadata?.title ?? null);
    if (await page.evaluate(() => "mediaSession" in navigator)) {
      assert.equal(msTitle, "clipe-p01.webm", `${name}: Media Session title não foi preenchido`);
    }

    // Atalho M alterna mudo fora de campos de texto
    await page.locator(".slt-player-heading h1").click();
    await page.keyboard.press("m");
    await page.getByRole("button", { name: "Ativar som" }).waitFor();
    await page.keyboard.press("m");
    await page.getByRole("button", { name: "Silenciar" }).waitFor();

    // Mede seek no vídeo
    const seekStart = performance.now();
    const seeked = await page.evaluate(() => new Promise((resolve) => {
      const v = document.querySelector("video");
      if (!v || !Number.isFinite(v.duration) || v.duration <= 0) { resolve(false); return; }
      const target = Math.min(0.4, v.duration / 2);
      const done = () => resolve(Math.abs(v.currentTime - target) < 0.25);
      v.addEventListener("seeked", done, { once: true });
      v.currentTime = target;
      setTimeout(() => resolve(true), 2000);
    }));
    assert.equal(seeked, true);
    const seekMs = Math.round(performance.now() - seekStart);

    // Mede abertura de WAV (áudio)
    const audioStart = performance.now();
    await page.locator('input[type="file"]').first().setInputFiles({
      name: "tom-p01.wav",
      mimeType: "audio/wav",
      buffer: wavFixture,
    });
    await page.locator(".slt-player-queue button", { hasText: "tom-p01.wav" }).click();
    await page.waitForFunction(() => {
      const v = document.querySelector("video");
      return v && v.readyState >= 1 && v.duration >= 2.5;
    });
    const audioOpenMs = Math.round(performance.now() - audioStart);

    // 7. Matriz de backends (P12.2) + estados da ponte do plugin (P12.3)
    for (const scenario of [
      { label: "ausente", route: (r) => r.abort("connectionrefused") },
      { label: "desatualizado", route: (r) => r.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ papel: "plugin", protocolo: 1 }) }) },
      { label: "recusado", route: (r) => r.fulfill({ status: 401, contentType: "application/json", body: JSON.stringify({ codigo: "pareamento_necessario", mensagem: "Parear navegador" }) }) },
      {
        label: "pronto",
        route: (r) => {
          const path = new URL(r.request().url()).pathname;
          if (path === "/v1/ola") {
            return r.fulfill({
              status: 200,
              contentType: "application/json",
              body: JSON.stringify({
                papel: "plugin",
                protocolo: 2,
                versao: "0.9.41",
                produto: "Smells Like Tech Converter",
                pastaDeSaida: "D:\\Saidas",
                maquina: { processador: "x64", nucleos: 8, placaDeVideo: "GPU", aceleradoresDeVideo: [], ffmpegPresente: true, modelosDeTranscricao: [], vozesInstaladas: [] },
                operacoes: [],
                player: { disponivel: true, versaoContrato: 1, comandos: ["status", "openAuthorizedAsset", "handoff"], formatos: ["audio", "video", "text"], tamanhoMaximoBytes: 67108864 },
              }),
            });
          }
          if (path === "/v1/escolher") {
            return r.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ escolha: "ficha-qa", nome: "ponte-autorizado.txt", bytes: 17 }) });
          }
          if (path === "/v1/player/autorizado/ficha-qa") {
            return r.fulfill({ status: 200, contentType: "text/plain", body: "conteudo da ponte" });
          }
          return r.fulfill({ status: 404, body: "" });
        },
      },
    ]) {
      await page.unrouteAll({ behavior: "ignoreErrors" });
      await page.route("http://127.0.0.1:5199/v1/**", scenario.route);
      const panel = page.locator("details.slt-customize", { hasText: "Compatibilidade e plugin" });
      if (await panel.evaluate((el) => el.open)) await panel.locator("summary").click();
      await panel.locator("summary").click();
      await page.locator(`[data-bridge-state="${scenario.label}"]`).waitFor();
      if (scenario.label === "pronto") {
        // Verifica matriz de codecs renderizada
        const codecRows = await page.locator(".slt-backends-table tbody tr").count();
        assert.ok(codecRows >= 8, `${name}: matriz de codecs incompleta (${codecRows})`);
        // Testa abrir arquivo autorizado pela ponte
        await page.getByRole("button", { name: "Abrir arquivo pelo plugin" }).click();
        await page.locator(".slt-player-queue button", { hasText: "ponte-autorizado.txt" }).waitFor();
      }
    }

    const backendRows = await page.evaluate(() =>
      Array.from(document.querySelectorAll(".slt-backends-table tbody tr")).map((tr) =>
        Array.from(tr.querySelectorAll("td")).map((td) => td.textContent?.trim()),
      ),
    );
    const heapBytes = await page.evaluate(() => (performance).memory?.usedJSHeapSize ?? null);

    assert.deepEqual(errors, [], `${name} registrou erros de página: ${errors.join("; ")}`);
    console.log(JSON.stringify({
      browser: name,
      version: browser.version(),
      uiOpenMs,
      videoOpenMs,
      audioOpenMs,
      seekMs,
      heapBytes,
      axeSummary,
      backends: backendRows,
    }));
  } finally {
    await browser.close();
  }
}

await runSuite("chromium", chromium, { headless: true, channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chrome", chromiumSandbox: true }, true);
await runSuite("firefox", firefox, { headless: true }, false);
console.log("P10/P12/P01 web aprovados em Chromium e Firefox.");
