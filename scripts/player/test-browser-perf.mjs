/**
 * Medição P01/P13 (§17) na web: 100 ciclos de abrir, reproduzir e fechar mídia local no Chromium headless,
 * registrando P50/P95 até o avanço do relógio e delta de JSHeapUsedSize após coleta de lixo via CDP.
 */
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4372");
const cycles = Number(process.argv[3] ?? 100);
if (base.protocol !== "http:" || !["127.0.0.1", "localhost"].includes(base.hostname)) {
  throw new Error("Use uma origem local.");
}

const fixture = await readFile(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));
const browser = await chromium.launch({
  headless: true,
  chromiumSandbox: true,
  channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chrome",
});

try {
  const page = await browser.newPage({ locale: "pt-BR" });
  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Performance.enable");
  const errors = [];
  page.on("pageerror", (error) => {
    if (!/React error #418|hydration/i.test(error.message)) errors.push(error.message);
  });

  await page.goto(new URL("/player", base).href);
  const open = page.getByRole("button", { name: "Abrir arquivos", exact: true });
  const close = page.getByRole("button", { name: "Fechar arquivo", exact: true });
  await open.waitFor();

  async function playCycle() {
    let chooser;
    for (let attempt = 0; !chooser && attempt < 5; attempt++) {
      const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
      await open.click();
      chooser = await selected;
    }
    assert.ok(chooser, "Seletor de arquivos não respondeu.");
    const start = performance.now();
    await chooser.setFiles({ name: "ciclo-p13.webm", mimeType: "video/webm", buffer: fixture });
    await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
    await page.waitForFunction(() => {
      const video = document.querySelector(".slt-viewer video");
      return video?.videoWidth === 128 && video.currentTime > 0.08;
    });
    const elapsed = performance.now() - start;
    await close.click();
    await page.locator(".slt-viewer video").waitFor({ state: "detached" });
    return elapsed;
  }

  async function usedHeap() {
    await cdp.send("HeapProfiler.collectGarbage");
    const { metrics } = await cdp.send("Performance.getMetrics");
    const bytes = metrics.find((m) => m.name === "JSHeapUsedSize")?.value;
    assert.ok(Number.isFinite(bytes) && bytes > 0, "Chromium não reportou JSHeapUsedSize.");
    return bytes;
  }

  for (let w = 0; w < 5; w++) await playCycle();
  const before = await usedHeap();
  const times = [];
  for (let i = 0; i < cycles; i++) times.push(await playCycle());
  const after = await usedHeap();
  assert.deepEqual(errors, []);
  times.sort((a, b) => a - b);
  const pct = (p) => Math.round(times[Math.ceil(times.length * p) - 1]);
  const deltaBytes = after - before;
  assert.ok(deltaBytes <= 10 * 1024 * 1024, `Crescimento residual de heap excedeu 10 MB: ${deltaBytes} B`);
  console.log(JSON.stringify({
    browser: browser.version(),
    cycles,
    clockP50Ms: pct(0.5),
    clockP95Ms: pct(0.95),
    jsHeapBeforeBytes: before,
    jsHeapAfterBytes: after,
    deltaBytes,
    fixture: "vp8-opus.webm",
  }));
} finally {
  await browser.close();
}
