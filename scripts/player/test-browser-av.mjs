import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4352");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor local.");
const mediaFile = new URL("../../fixtures/player/av/flash.webm", import.meta.url);
const mediaPath = fileURLToPath(mediaFile);
const originalBytes = await readFile(mediaPath);

for (const driver of [chromium, firefox].filter((kind) => !process.env.SLT_PLAYER_BROWSER || kind.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true, args: ["--mute-audio"],
  } : { firefoxUserPrefs: { "media.volume_scale": "0.0", "media.autoplay.default": 0 } }) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", acceptDownloads: true, viewport: { width: 1280, height: 860 } });
    const errors = [];
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    await page.goto(new URL("/player", base).href);
    async function open(path = mediaPath, minimumDuration = 5) {
      let chooser;
      for (let attempt = 0; !chooser && attempt < 6; attempt++) {
        const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
        await page.getByRole("button", { name: "Abrir arquivos", exact: true }).click();
        chooser = await selected;
      }
      assert.ok(chooser, "O seletor de arquivos não respondeu.");
      await chooser.setFiles(path);
      await page.waitForFunction((seconds) => document.querySelector("video")?.duration >= seconds, minimumDuration);
      // A mídia começa sozinha ao abrir; o ensaio parte sempre dela pausada.
      const pausar = page.getByRole("button", { name: "Pausar", exact: true });
      if (await pausar.waitFor({ timeout: 3000 }).then(() => true, () => false)) await pausar.click();
      await page.getByRole("button", { name: "Reproduzir", exact: true }).waitFor();
    }
    await open();
    const details = page.getByText("Controles avançados", { exact: true });
    await details.click();
    const chapters = page.getByLabel("Capítulos", { exact: true });
    try { await chapters.selectOption("2", { timeout: 8000 }); }
    catch (error) {
      const panel = await page.locator(".slt-advanced").innerText();
      throw new Error(`${driver.name()} não encontrou os capítulos. Painel: ${panel}`, { cause: error });
    }
    await page.waitForFunction(() => {
      const video = document.querySelector("video");
      return video?.currentTime === 2 && !video.seeking;
    });
    await page.getByRole("button", { name: "Adicionar marcador" }).click();
    await page.getByLabel("Intervalo de avanço e retrocesso").selectOption("5");
    await page.getByRole("button", { name: "Voltar 5 s" }).click();
    await page.getByRole("button", { name: "Ir ao marcador 0:02" }).click();
    await page.waitForFunction(() => document.querySelector("video")?.currentTime === 2);
    await page.getByRole("button", { name: "Prévia da posição" }).click();
    await page.locator("canvas[aria-hidden=true]").waitFor({ state: "visible" });
    await page.getByText("Ajustes de vídeo", { exact: true }).click();
    await page.getByRole("button", { name: "Girar 90°" }).click();
    assert.match(await page.locator("video").evaluate((video) => video.style.transform), /rotate\(90deg\)/);
    await page.getByLabel("Comparar com o original").check();
    assert.match(await page.locator("video").evaluate((video) => video.style.transform), /rotate\(0deg\)/);
    const gamma = page.getByRole("slider", { name: "Gama", exact: true });
    await page.getByLabel("Comparar com o original").uncheck();
    await gamma.focus();
    await gamma.press("ArrowRight");
    const filtered = page.locator(".slt-video-filter");
    await filtered.waitFor({ state: "visible" });
    assert.equal(await filtered.evaluate((node) => node.width), 320);
    await filtered.evaluate((node) => node.dispatchEvent(new Event("webglcontextlost", { cancelable: true })));
    await page.getByRole("status").filter({ hasText: "Filtros avançados de vídeo indisponíveis" }).waitFor();
    assert.equal(await page.locator("video").evaluate((element) => getComputedStyle(element).opacity), "1");
    await page.getByLabel("Comparar com o original").check();
    await filtered.waitFor({ state: "hidden" });
    const download = page.waitForEvent("download");
    await page.getByRole("button", { name: "Salvar quadro em PNG" }).click();
    const png = await readFile(await (await download).path());
    assert.equal(png.subarray(0, 8).toString("hex"), "89504e470d0a1a0a");
    const downloadJxl = page.waitForEvent("download");
    await page.getByRole("button", { name: "Salvar quadro em JPEG XL" }).click();
    const jxl = await readFile(await (await downloadJxl).path());
    const signature = jxl.subarray(0, 12).toString("hex");
    assert.ok(signature.startsWith("ff0a") || signature === "0000000c4a584c200d0a870a", signature);
    assert.deepEqual(await readFile(mediaPath), originalBytes);
    await page.getByLabel("Ocultar cursor").check();
    assert.equal(await page.locator(".slt-viewer").evaluate((viewer) => getComputedStyle(viewer).cursor), "none");
    await page.getByRole("button", { name: "Tela cheia", exact: true }).click();
    await page.waitForFunction(() => document.fullscreenElement?.classList.contains("slt-playback"));
    await page.evaluate(() => document.exitFullscreen());

    await page.getByRole("button", { name: "Fechar arquivo" }).click();
    await open();
    // Retomou do segundo 2, onde estava ao fechar, e andou um pouco até a pausa.
    await page.waitForFunction(() => { const at = document.querySelector("video")?.currentTime; return at >= 2 && at < 4.5; });
    await details.click();
    await page.getByRole("button", { name: "Ir ao marcador 0:02" }).waitFor();

    await page.getByRole("button", { name: "Parar", exact: true }).click();
    await page.waitForFunction(() => {
      const video = document.querySelector("video");
      return video?.currentTime === 0 && !video.seeking;
    });
    await page.getByRole("button", { name: "Reproduzir", exact: true }).evaluate((button) => {
      button.addEventListener("click", () => {
        const video = document.querySelector("video");
        const context = new AudioContext();
        const source = context.createMediaElementSource(video);
        const analyser = context.createAnalyser();
        const pcm = new Float32Array(512);
        analyser.fftSize = pcm.length;
        source.connect(analyser).connect(context.destination);
        const sample = document.createElement("canvas");
        sample.width = sample.height = 1;
        const pixel = sample.getContext("2d", { willReadFrequently: true });
        const audio = [], flashes = [];
        window.sltAvSample = { audio, flashes };
        let white = false;
        let lastAudio = -1;
        const frame = (_now, info) => {
          pixel.drawImage(video, 0, 0, 1, 1);
          const next = pixel.getImageData(0, 0, 1, 1).data[0] > 200;
          if (next && !white) flashes.push({ presentation: info.expectedDisplayTime, pts: info.mediaTime });
          white = next;
          if (!video.ended) video.requestVideoFrameCallback(frame);
        };
        video.requestVideoFrameCallback(frame);
        const poll = setInterval(() => {
          analyser.getFloatTimeDomainData(pcm);
          const index = pcm.findIndex((value) => Math.abs(value) > 0.25);
          const current = context.currentTime;
          if (index >= 0 && current - lastAudio > .35) {
            const stamp = context.getOutputTimestamp();
            if (!stamp.performanceTime) return;
            const begin = current - (pcm.length - index) / context.sampleRate;
            audio.push({ presentation: stamp.performanceTime + (begin - stamp.contextTime) * 1000, current: video.currentTime });
            lastAudio = current;
          }
          if (video.ended) { clearInterval(poll); void context.close(); }
        }, 4);
        void context.resume();
      }, { once: true });
    });
    await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
    await page.waitForFunction(() => document.querySelector("video")?.ended);
    const sync = await page.evaluate(() => window.sltAvSample);
    assert.ok(sync?.audio.length >= 3, JSON.stringify({ navegador: driver.name(), sync, errors }));
    const pairs = sync.flashes.map((frame) => {
      const audio = sync.audio.reduce((best, event) =>
        Math.abs(event.presentation - frame.presentation) < Math.abs(best.presentation - frame.presentation) ? event : best);
      return Math.round(audio.presentation - frame.presentation);
    });
    assert.ok(pairs.length >= 3, JSON.stringify(sync));
    assert.ok(pairs.every(Number.isFinite));
    console.log(JSON.stringify({ navegador: driver.name(), quadros: pairs.length, desvioAudioMenosVideoMs: pairs,
      metodo: "AudioContext.getOutputTimestamp e requestVideoFrameCallback, sem captação física" }));
    await chapters.selectOption("2");
    await page.waitForFunction(() => document.querySelector("video")?.currentTime === 2);
    await page.getByRole("button", { name: "Usar decodificação avançada" }).click();
    const display = page.locator(".slt-viewer canvas[data-frames]");
    await display.waitFor({ state: "visible" });
    await page.waitForFunction(() => {
      const frame = document.querySelector(".slt-viewer canvas[data-frames]");
      return frame?.width === 320 && frame.height === 180;
    });
    for (const name of ["Próximo quadro", "Quadro anterior"]) {
      const before = Number(await display.getAttribute("data-frames"));
      await page.getByRole("button", { name, exact: true }).click();
      await page.waitForFunction((count) => Number(document.querySelector(".slt-viewer canvas[data-frames]")?.dataset.frames) > count, before);
    }
    await page.getByLabel("Ouvir só o áudio", { exact: true }).check();
    await display.waitFor({ state: "hidden" });
    await page.evaluate(() => {
      const start = AudioBufferSourceNode.prototype.start;
      window.sltPcmRates = [];
      AudioBufferSourceNode.prototype.start = function (...args) {
        if (this.buffer) window.sltPcmRates.push(this.buffer.sampleRate);
        return start.apply(this, args);
      };
    });
    const rate = page.getByLabel("Taxa PCM de saída", { exact: true });
    await rate.selectOption("96000");
    await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
    await page.waitForFunction(() => window.sltPcmRates.includes(96000));
    await rate.selectOption("44100");
    await page.waitForFunction(() => window.sltPcmRates.includes(44100));
    await page.getByRole("button", { name: "Fechar arquivo" }).click();
    await open(fileURLToPath(new URL("../../fixtures/player/two-audio-tracks.webm", import.meta.url)), 1);
    await details.click();
    await page.getByRole("button", { name: "Usar decodificação avançada" }).click();
    const visual = page.getByRole("checkbox", { name: "Visualizar áudio" });
    await visual.check();
    await page.getByRole("img", { name: "Espectro de áudio" }).waitFor();
    await page.getByRole("img", { name: "Forma de onda" }).waitFor();
    await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
    await page.waitForFunction(() => [...document.querySelectorAll(".slt-sound-visualizers canvas")].every((item) => {
      const pixels = item.getContext("2d")?.getImageData(0, 0, item.width, item.height).data;
      return pixels?.some((value, index) => index % 4 === 3 && value > 0);
    }), undefined, { timeout: 5000 });
    await visual.uncheck();
    await page.getByRole("img", { name: "Espectro de áudio" }).waitFor({ state: "hidden" });
    console.log(`${driver.name()} aprovou capítulos, retomada, marcadores, miniatura, PNG/JPEG XL, avanço de quadros, áudio sem vídeo, PCM de 96/44,1 kHz, espectro, forma de onda e filtro WebGL.`);
    for (const [file, transfer] of [["hdr-pq.webm", /pq|smpte2084/i], ["hdr-hlg.webm", /hlg|arib-std-b67/i]]) {
      await page.getByRole("button", { name: "Fechar arquivo" }).click();
      await open(fileURLToPath(new URL(`../../fixtures/player/av/${file}`, import.meta.url)), 1);
      await details.click();
      await page.getByRole("button", { name: "Usar decodificação avançada" }).click();
      const output = page.locator(".slt-advanced output").filter({ hasText: "Saída do canvas em SDR" });
      await output.waitFor({ state: "visible" });
      const fields = await output.innerText();
      assert.match(fields, transfer);
      assert.match(fields, /bt2020/i);
      assert.match(fields, /Faixa limitada/i);
      await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
      await page.waitForFunction(() => Number(document.querySelector(".slt-viewer canvas[data-frames]")?.dataset.frames) >= 3);
      const ramp = await page.locator(".slt-viewer canvas[data-frames]").evaluate((rendered) => {
        const context = rendered.getContext("2d");
        return [.05, .3, .6, .9].map((part) => context.getImageData(Math.floor(part * rendered.width), Math.floor(rendered.height / 2), 1, 1).data[0]);
      });
      assert.ok(Math.max(...ramp) - Math.min(...ramp) > 25 && new Set(ramp).size >= 3, JSON.stringify(ramp));
      console.log(`${driver.name()} · ${file} · ${fields}`);
    }
    assert.deepEqual(errors, []);
  } finally { await browser.close(); }
}
