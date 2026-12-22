import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright";

const [site, readyFile, waveFile] = process.argv.slice(2);
if (!site || !readyFile || !waveFile) throw new Error("Informe o site local, o arquivo de sessão temporária e o WAV de fala.");
const siteUrl = new URL(site);
assert.equal(siteUrl.protocol, "http:");
assert.equal(siteUrl.hostname, "127.0.0.1");
const origin = siteUrl.origin;
const { address, code } = JSON.parse(await readFile(readyFile, "utf8"));
assert.equal(new URL(address).hostname, "127.0.0.1");
const pair = await fetch(new URL("/v1/parear", address), {
  method: "POST",
  headers: { Origin: origin, "X-Smells-Like-Tech": "1", "Content-Type": "application/json" },
  body: JSON.stringify({ codigo: code }),
});
assert.equal(pair.status, 200);
const { sessao } = await pair.json();
assert.ok(sessao);
const presentation = await fetch(new URL("/v1/ola", address), { headers: { Origin: origin, "X-SLT-Pareamento": sessao } });
assert.equal(presentation.status, 200);
const hello = await presentation.json();
assert.equal(hello.papel, "plugin");
assert.equal(hello.player.protocolo, "slt.player.v1");
assert.ok(hello.player.disponivel && hello.player.imagensTecnicas);
const capabilities = await fetch(new URL("/v1/player/capabilities", address), {
  headers: { Origin: origin, "X-SLT-Pareamento": sessao },
});
assert.equal(capabilities.status, 200);
assert.ok(Object.keys(await capabilities.json()).length > 0);
console.log("Sessão temporária confirmada pela API local.");

const browser = await chromium.launch({ headless: true, channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true });
try {
  const page = await browser.newPage({ locale: "pt-BR", serviceWorkers: "block" });
  page.setDefaultTimeout(45000);
  await page.addInitScript(({ source, id }) => {
    if (location.origin === source) localStorage.setItem("slt.plugin.sessao", id);
  }, { source: origin, id: sessao });
  const jobs = [];
  page.on("requestfailed", (request) => {
    const url = new URL(request.url());
    if (url.port === "5199") console.log("Requisição da ponte", url.pathname, request.failure()?.errorText);
  });
  page.on("console", (message) => {
    if (message.type() === "error" && /Content Security Policy|local network|CORS/i.test(message.text()))
      console.log(message.text().replace(/\?chave=[^ "'\s]+/g, "?chave=[omitida]"));
  });
  await page.route("http://127.0.0.1:5199/v1/**", async (route) => {
    const request = route.request();
    const target = new URL(request.url());
    if (target.pathname.endsWith("/eventos")) { await route.abort(); return; }
    const headers = await request.allHeaders();
    delete headers.host;
    delete headers["content-length"];
    delete headers.origin;
    const response = await fetch(new URL(target.pathname + target.search, address), {
      method: request.method(),
      headers: { ...headers, Origin: origin },
      body: request.postDataBuffer() ?? undefined,
      signal: AbortSignal.timeout(30000),
    });
    console.log("Ponte", request.method(), target.pathname.replace(/[a-f0-9-]{36}/g, "<trabalho>"), response.status);
    if (target.pathname === "/v1/trabalhos" && request.method() === "POST") jobs.push(response.status);
    await route.fulfill({ status: response.status, headers: Object.fromEntries(response.headers),
      body: Buffer.from(await response.arrayBuffer()) });
  });
  await page.goto(`${origin}/player`);
  const probe = await page.evaluate(async () => {
    const token = localStorage.getItem("slt.plugin.sessao");
    try {
      const response = await fetch("http://127.0.0.1:5199/v1/ola", { headers: { "X-SLT-Pareamento": token ?? "" } });
      const body = await response.json();
      return { status: response.status, paired: body.papel === "plugin" && !body.pareamentoNecessario };
    } catch (error) { return { error: error.message }; }
  });
  assert.deepEqual(probe, { status: 200, paired: true });
  let chooser;
  for (let attempt = 0; !chooser && attempt < 8; attempt++) {
    const selection = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
    await page.getByRole("button", { name: "Abrir arquivos", exact: true }).click();
    chooser = await selection;
  }
  assert.ok(chooser);
  await chooser.setFiles({ name: "fala-player.wav", mimeType: "audio/wav",
    buffer: await readFile(waveFile) });
  await page.getByRole("button", { name: "Gerar legenda no Converter" }).click();
  await page.waitForURL("**/converter/audio-para-srt");
  await page.getByRole("heading", { name: /Plugin ligado/ }).waitFor();
  await page.getByText("fala-player.wav", { exact: true }).first().waitFor();
  await page.getByRole("combobox", { name: "Modelo", exact: true }).selectOption("base");
  await page.getByRole("button", { name: /^Transcrever(?:\s|$)/ }).first().click();
  await page.getByRole("button", { name: "Revisar legenda com a mídia original" }).click({ timeout: 120000 });
  await page.waitForURL("**/player");
  await page.locator(".slt-player-title strong").filter({ hasText: "fala-player.wav" }).waitFor();
  await page.getByText("Controles avançados", { exact: true }).click();
  await page.locator(".slt-subtitle-editor summary").click();
  const recognized = await page.locator(".slt-subtitle-editor textarea").inputValue();
  assert.match(recognized, /programa|computador|converte/i);
  assert.deepEqual(jobs, [202]);
  console.log("Whisper tiny em português: upload pareado, SRT autenticado e retorno à mídia original aprovados.");
} finally { await browser.close(); }
