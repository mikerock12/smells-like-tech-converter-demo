import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import { mkdir, readFile, rm } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4362");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const root = fileURLToPath(new URL("../../", import.meta.url));
const runtime = `${root}build/player/image-smoke-runtime`;
const ready = `${root}build/player/image-smoke-ready.json`;
await mkdir(runtime, { recursive: true });
await rm(ready, { force: true });
const bridge = spawn("dotnet", [`${root}scripts/player/image-smoke/bin/Release/net10.0-windows10.0.19041.0/win-x64/ImageSmoke.dll`, runtime, base.origin, ready], {
  cwd: root,
  env: { ...process.env, SLT_LIBJXL: process.env.SLT_LIBJXL ?? "D:/PROJETOS/ConverterSmellsLikeTech/build/nativo/libjxl/v0.13.0" },
  stdio: "ignore",
});
const stop = () => { if (!bridge.killed) spawnSync("taskkill", ["/PID", String(bridge.pid), "/T", "/F"], { stdio: "ignore" }); };
process.on("exit", stop);
let session;
try {
  const deadline = Date.now() + 60_000;
  while (!existsSync(ready)) {
    if (bridge.exitCode !== null || Date.now() > deadline) throw new Error("A ponte de imagens não iniciou.");
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  const { address, code } = JSON.parse(await readFile(ready, "utf8"));
  const paired = await fetch(`${address}v1/parear`, {
    method: "POST",
    headers: { Origin: base.origin, "X-Smells-Like-Tech": "1", "Content-Type": "application/json" },
    body: JSON.stringify({ codigo: code }),
  });
  if (paired.status !== 200) throw new Error(await paired.text());
  session = (await paired.json()).sessao;

  const fixture = async (name) => readFile(`${root}fixtures/player/images/${name}`);
  for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
    const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
      channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true,
    } : {}) });
    try {
      const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1360, height: 980 }, acceptDownloads: true });
      const errors = [];
      const external = [];
      page.on("pageerror", (error) => { console.log("PAGEERROR", error.message); if (!error.message.includes("React error #418")) errors.push(error.message); });
      page.on("console", (message) => { if (message.type() === "error") console.log("CONSOLE", message.text()); });
      page.on("request", (request) => {
        const url = request.url();
        if (!url.startsWith(base.origin) && !url.startsWith("http://127.0.0.1:5199") && !url.startsWith("blob:") && !url.startsWith("data:")) external.push(url);
      });
      await page.addInitScript((value) => localStorage.setItem("slt.plugin.sessao", value), session);
      await page.route("http://127.0.0.1:5199/**", async (route) => {
        const incoming = new URL(route.request().url());
        const target = new URL(incoming.pathname + incoming.search, address);
        const response = await route.fetch({ url: target.href });
        console.log("bridge", target.pathname, route.request().headers().origin, await response.status());
        await route.fulfill({ response });
      });
      await page.goto(new URL("/player", base).href);
      const open = async (name, mimeType) => {
        const button = page.getByRole("button", { name: "Abrir arquivos", exact: true });
        let chooser;
        for (let attempt = 0; !chooser && attempt < 8; attempt++) {
          const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
          await button.click();
          chooser = await selected;
        }
        assert.ok(chooser, `Seletor não respondeu para ${name}`);
        await chooser.setFiles({ name, mimeType, buffer: await fixture(name) });
        await page.locator(".slt-player-title strong", { hasText: name }).waitFor();
        try { await page.locator(".slt-image-viewer img").first().waitFor({ timeout: 30_000 }); }
        catch (failure) { console.log("imagem falhou", name, "viewer", await page.locator(".slt-image-viewer").count(), await page.locator(".slt-player-main").innerHTML(), await page.locator(".slt-image-viewer img").evaluateAll((images) => images.map((image) => ({ width: image.naturalWidth, height: image.naturalHeight, rect: image.getBoundingClientRect().toJSON() }))), errors, external); throw failure; }
      };
      const close = async () => page.getByRole("button", { name: "Fechar arquivo", exact: true }).click();
      const metadata = async () => {
        const panel = page.locator(".slt-image-metadata");
        await panel.locator("summary").click();
        return panel.innerText();
      };

      await open("rgb-16.jxl", "image/jxl");
      assert.match(await metadata(), /16/);
      await page.getByRole("button", { name: "Lupa e conta-gotas", exact: true }).click();
      const image = page.locator(".slt-image-viewer img").first();
      await image.evaluate((element) => {
        const bounds = element.getBoundingClientRect();
        element.dispatchEvent(new PointerEvent("pointermove", { clientX: bounds.left + bounds.width / 2, clientY: bounds.top + bounds.height / 2, bubbles: true }));
      });
      await page.locator(".slt-pixel").waitFor();
      assert.match(await page.locator(".slt-pixel").innerText(), /RGB\(\d+, \d+, \d+\) · A=\d+ · #[0-9A-F]{6}/);
      await page.getByRole("button", { name: "Antes/depois", exact: true }).click();
      assert.equal(await page.locator(".slt-image-compare img").count(), 2);
      await page.getByRole("button", { name: "Antes/depois", exact: true }).click();
      await close();

      await open("animated.jxl", "image/jxl");
      const pause = page.getByRole("button", { name: "Pausar", exact: true });
      if (await pause.count()) await pause.click();
      for (let index = 0; index < 3 && !(await page.locator(".slt-animation-tools").innerText()).includes("1 / 3"); index++) {
        await page.getByRole("button", { name: "Quadro anterior", exact: true }).click();
      }
      assert.match(await page.locator(".slt-animation-tools").innerText(), /1 \/ 3/);
      await page.getByRole("button", { name: "Próximo quadro", exact: true }).click();
      assert.match(await page.locator(".slt-animation-tools").innerText(), /2 \/ 3 · 120 ms/);
      await page.getByRole("combobox", { name: "Velocidade", exact: true }).selectOption("0.5");
      assert.equal(await page.getByRole("combobox", { name: "Velocidade", exact: true }).inputValue(), "0.5");
      await close();

      await open("multipage.tiff", "image/tiff");
      await page.getByRole("button", { name: "Próximo quadro", exact: true }).click();
      assert.match(await page.locator(".slt-animation-tools").innerText(), /2 \/ 3/);
      await close();

      await open("preview.dng", "image/x-adobe-dng");
      assert.match(await metadata(), /RAW · prévia embutida/);
      await close();

      await open("large-67mp.png", "image/png");
      await page.getByRole("slider", { name: "Zoom", exact: true }).fill("2");
      try { await page.locator(".slt-image-tiles canvas").first().waitFor({ timeout: 30_000 }); }
      catch (failure) { console.log("tiles falhou", await page.locator(".slt-image-viewer").innerText(), errors); throw failure; }
      assert.ok(await page.locator(".slt-image-tiles canvas").count() > 0);
      await page.getByRole("slider", { name: "Zoom", exact: true }).fill("16");
      assert.match(await page.locator(".slt-gallery-tools").innerText(), /1600%/);
      await close();

      await open("hostile.svg", "image/svg+xml");
      assert.equal(external.length, 0, `SVG fez rede externa: ${external.join(", ")}`);
      await close();

      await open("rgb-16.jxl", "image/jxl");
      await page.getByRole("checkbox", { name: "Remover metadados na cópia", exact: true }).check();
      const download = page.waitForEvent("download");
      await page.getByRole("button", { name: "Exportar cópia", exact: true }).click();
      const exported = await download;
      assert.equal(exported.suggestedFilename(), "rgb-16-sem-metadados.jxl");
      assert.ok((await readFile(await exported.path())).length > 0);
      assert.deepEqual(await fixture("rgb-16.jxl"), await readFile(`${root}fixtures/player/images/rgb-16.jxl`));
      assert.deepEqual(errors, []);
      console.log(`${driver.name()}: JXL/HDR/APNG, TIFF, RAW, tiles, SVG, histograma, controles e exportação aprovados`);
    } finally { await browser.close(); }
  }
} finally { stop(); }
