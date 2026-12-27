import assert from "node:assert/strict";
import { createServer, request } from "node:http";
import { readFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { chromium } from "playwright";

const upstream = new URL(process.argv[2] ?? "http://127.0.0.1:4319");
if (upstream.protocol !== "http:" || upstream.hostname !== "127.0.0.1") throw new Error("Use um servidor local IPv4 de teste.");
// Closing this local origin tests real loss of transport, including requests
// from the service worker. It leaves the rest of the browser online.
const proxy = createServer((incoming, outgoing) => {
  const target = request({ hostname: upstream.hostname, port: upstream.port, path: incoming.url,
    method: incoming.method, headers: incoming.headers }, (response) => {
    outgoing.writeHead(response.statusCode, response.headers);
    response.pipe(outgoing);
  });
  target.on("error", () => outgoing.destroy());
  incoming.pipe(target);
});
await new Promise((resolve, reject) => { proxy.once("error", reject); proxy.listen(0, "127.0.0.1", resolve); });
const address = `http://127.0.0.1:${proxy.address().port}`;
const stopProxy = () => new Promise((resolve) => { proxy.close(resolve); proxy.closeAllConnections(); });
try {
  const browser = await chromium.launch({ headless: true, chromiumSandbox: true, args: ["--mute-audio"], channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium" });
  try {
    const page = await browser.newPage({ locale: "pt-BR" });
    await page.goto(`${address}/player`);
    const deadline = Date.now() + 120_000;
    let prepared = false;
    while (!prepared && Date.now() < deadline) {
      prepared = await page.evaluate(async () => Boolean(navigator.serviceWorker.controller &&
        await caches.match("/player") && await caches.match("/motores/player/slt_player.wasm")
        && await caches.match("/motores/player/slt_player_document.wasm")
        && await caches.match("/motores/player/slt_player_text.wasm")));
      if (!prepared) await delay(400);
    }
    assert.ok(prepared, "O service worker não concluiu a preparação do Player.");
    const file = await readFile(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));
    const choose = async () => {
      const [picker] = await Promise.all([page.waitForEvent("filechooser"), page.getByRole("button", { name: "Abrir arquivos" }).click()]);
      return picker;
    };
    const play = async (picker) => {
      await picker.setFiles({ name: "offline.webm", mimeType: "video/webm", buffer: file });
      try {
        // A mídia começa sozinha ao abrir; sem isso, toca pelo botão.
        if (!await page.getByRole("button", { name: "Pausar", exact: true }).waitFor({ timeout: 4000 }).then(() => true, () => false))
          await page.getByRole("button", { name: "Reproduzir", exact: true }).click({ timeout: 10000 });
        await page.waitForFunction(() => document.querySelector("video")?.currentTime > .1);
      } catch (error) {
        console.error(await page.locator("main.slt-player").innerText());
        throw error;
      }
    };
    const picker = await choose();
    await stopProxy();
    await assert.rejects(fetch(`${address}/api/conta?verificacao-offline=1`));
    await play(picker);
    console.log(`WASM e vídeo local aprovados offline na aba aberta, Chromium ${browser.version()}.`);
    await page.goto(`${address}/player?origem=app`);
    await play(await choose());
    console.log("Navegação e reprodução offline aprovadas após reabrir a página.");

    await page.getByRole("button", { name: "Pausar" }).click();
    await page.getByText("Controles avançados", { exact: true }).click();
    await page.getByRole("button", { name: "Usar decodificação avançada" }).click();
    await page.locator(".slt-viewer canvas").waitFor();
    await page.getByRole("button", { name: "Reproduzir" }).click();
    await page.waitForFunction(() => Number(document.querySelector(".slt-viewer canvas")?.dataset.frames) > 2
      && document.querySelector(".slt-level meter")?.value > .005);
    console.log("Worker WebCodecs, áudio e canvas funcionaram sem o transporte local.");
    await page.getByRole("button", { name: "Fechar arquivo", exact: true }).click();
    const epub = await readFile(new URL("../../fixtures/player/documents/livro.epub", import.meta.url));
    await (await choose()).setFiles({ name: "livro.epub", mimeType: "application/epub+zip", buffer: epub });
    const preview = page.getByLabel("Texto do documento", { exact: true });
    await preview.waitFor();
    assert.equal(await preview.inputValue(), "Começo do livro\n\nCapítulo local.\n\nFim do livro");
    console.log("EPUB aberto offline pelo leitor Rust no worker.");
  } finally { await browser.close(); }
} finally { if (proxy.listening) await stopProxy(); }
