import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4362");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const jxl = await readFile(new URL("../../fixtures/player/static-8bit.jxl", import.meta.url));

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true,
  } : {}) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 900 }, acceptDownloads: true });
    const errors = [];
    const remoteCalls = [];
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    await page.route("https://1.1.1.1/**", async (route) => {
      remoteCalls.push(route.request().url());
      await route.fulfill({ status: 302, headers: { location: "https://8.8.8.8/static-8bit.jxl", "access-control-allow-origin": "*" }, body: "" });
    });
    await page.route("https://8.8.8.8/**", async (route) => {
      remoteCalls.push(route.request().url());
      await route.fulfill({ status: 200, contentType: "image/jxl", headers: { "access-control-allow-origin": "*" }, body: jxl });
    });
    await page.goto(new URL("/player", base).href);
    // Um clique antes de a página ficar interativa se perde: tenta de novo.
    const technical = page.getByText("Web · HTMLMediaElement", { exact: true });
    for (let attempt = 0; attempt < 10 && !await technical.isVisible(); attempt++) {
      await page.getByRole("button", { name: "Informações técnicas", exact: true }).click();
      await technical.waitFor({ timeout: 3000 }).catch(() => undefined);
    }
    await technical.waitFor();
    await page.getByLabel("Abrir URL HTTP(S) pública", { exact: true }).fill("http://127.0.0.1/privado");
    await page.getByRole("button", { name: "Abrir URL", exact: true }).click();
    await page.getByText("PermissionDenied", { exact: true }).waitFor();
    assert.equal(remoteCalls.length, 0, "URL privada não pode gerar rede");

    await page.getByLabel("Abrir URL HTTP(S) pública", { exact: true }).fill("https://1.1.1.1/inicio");
    await page.getByRole("button", { name: "Abrir URL", exact: true }).click();
    await page.getByText(/redirects entre origens|Para abrir um domínio remoto/).waitFor();
    assert.equal(remoteCalls.length, 1, "redirect opaco não pode ser seguido sem validar o destino");
    await page.getByLabel("Abrir URL HTTP(S) pública", { exact: true }).fill("https://8.8.8.8/static-8bit.jxl");
    await page.getByRole("button", { name: "Abrir URL", exact: true }).click();
    await page.locator(".slt-player-title strong", { hasText: "static-8bit.jxl" }).waitFor();
    await page.locator(".slt-image-viewer img").first().waitFor();
    assert.equal(remoteCalls.length, 2, "origem pública direta deve ser aberta uma vez");
    await page.getByRole("button", { name: "Atualizar métricas", exact: true }).click();
    assert.match(await page.locator(".slt-metrics").innerText(), /openUs: \d+/);
    const download = page.waitForEvent("download");
    await page.getByRole("button", { name: "Exportar diagnóstico", exact: true }).click();
    const diagnostic = JSON.parse(await readFile(await (await download).path(), "utf8"));
    assert.equal(diagnostic.schema, "slt.player.diagnostics.v1");
    assert.equal(diagnostic.metrics.dropped_frames, 0);
    assert.equal(JSON.stringify(diagnostic).includes("static-8bit"), false);
    assert.deepEqual(errors, []);
    console.log(`${driver.name()}: protocolo, capabilities, URL pública com redirect, SSRF e diagnóstico local aprovados`);
  } finally { await browser.close(); }
}
