import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4338");
const cycles = Number(process.argv[3] ?? 100);
if (base.protocol !== "http:" || base.hostname !== "127.0.0.1" || !Number.isInteger(cycles) || cycles < 1 || cycles > 1000) {
  throw new Error("Use uma origem local IPv4 e de 1 a 1000 ciclos.");
}
const fixture = await readFile(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));
const browser = await chromium.launch({ headless: true, chromiumSandbox: true, channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium" });
try {
  const page = await browser.newPage({ locale: "pt-BR" });
  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Performance.enable");
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.goto(new URL("/player", base).href);
  const open = page.getByRole("button", { name: "Abrir arquivos", exact: true });
  const close = page.getByRole("button", { name: "Fechar arquivo", exact: true });
  await open.waitFor();

  async function playFixture() {
    let chooser;
    for (let attempt = 0; !chooser && attempt < 5; attempt++) {
      const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
      await open.click();
      chooser = await selected;
    }
    assert.ok(chooser, "O seletor não respondeu.");
    const start = performance.now();
    await chooser.setFiles({ name: "reabertura.webm", mimeType: "video/webm", buffer: fixture });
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
    const bytes = metrics.find((metric) => metric.name === "JSHeapUsedSize")?.value;
    assert.ok(Number.isFinite(bytes) && bytes > 0, "O Chromium não reportou o heap da página.");
    return bytes;
  }

  for (let warmup = 0; warmup < 5; warmup++) await playFixture();
  const before = await usedHeap();
  const times = [];
  for (let cycle = 0; cycle < cycles; cycle++) times.push(await playFixture());
  const after = await usedHeap();
  assert.deepEqual(errors, []);
  times.sort((a, b) => a - b);
  const percentile = (p) => Math.round(times[Math.ceil(times.length * p) - 1]);
  console.log(JSON.stringify({ browser: browser.version(), cycles, clockP50Ms: percentile(.5), clockP95Ms: percentile(.95),
    jsHeapBeforeBytes: before, jsHeapAfterBytes: after, fixture: "vp8-opus.webm" }));
} finally {
  await browser.close();
}
