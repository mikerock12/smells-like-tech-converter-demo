import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright";

const root = new URL("../../public/motores/player/", import.meta.url);
const [worklet, wasm] = await Promise.all([readFile(new URL("dsp-worklet.js", root)), readFile(new URL("slt_player.wasm", root))]);
const server = createServer((request, reply) => {
  if (request.url === "/" || request.url === "/favicon.ico") reply.end("<!doctype html><title>SLT Player DSP</title><button>Ativar áudio</button>");
  else if (request.url === "/dsp-worklet.js") reply.writeHead(200, { "Content-Type": "text/javascript" }).end(worklet);
  else if (request.url === "/slt_player.wasm") reply.writeHead(200, { "Content-Type": "application/wasm" }).end(wasm);
  else reply.writeHead(404).end();
});
await new Promise((resolve, reject) => { server.once("error", reject); server.listen(0, "127.0.0.1", resolve); });
try {
  const browser = await chromium.launch({ headless: true, chromiumSandbox: true, channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium" });
  try {
    const page = await browser.newPage();
    await page.goto(`http://127.0.0.1:${server.address().port}`);
    await page.evaluate(() => {
      window.testResult = new Promise((resolve, reject) => {
        const timeout = setTimeout(() => reject(new Error("AudioWorklet sem resposta")), 5000);
        document.querySelector("button").onclick = async () => {
          const context = new AudioContext({ sampleRate: 48000 });
          try {
            await context.resume();
            await context.audioWorklet.addModule("/dsp-worklet.js");
            const wasmModule = await WebAssembly.compileStreaming(fetch("/slt_player.wasm"));
            const worklet = new AudioWorkletNode(context, "slt-player-stereo", { outputChannelCount: [2], processorOptions: { module: wasmModule } });
            const oscillator = context.createOscillator();
            oscillator.frequency.value = 440;
            const input = context.createGain();
            input.gain.value = .15;
            const silent = context.createGain();
            silent.gain.value = 0;
            oscillator.connect(input).connect(worklet).connect(silent).connect(context.destination);
            let baseline;
            worklet.onprocessorerror = () => reject(new Error("AudioWorklet falhou"));
            worklet.port.onmessage = ({ data }) => {
              if (!(data.peak > .07)) return;
              if (baseline === undefined) {
                baseline = data.peak;
                worklet.port.postMessage({ gain: 6, balance: 0 });
              } else if (data.peak > baseline * 1.7) {
                worklet.port.postMessage({ close: true });
                oscillator.stop();
                clearTimeout(timeout);
                void context.close();
                resolve({ baseline, boosted: data.peak, ratio: data.peak / baseline });
              }
            };
            oscillator.start();
          } catch (error) {
            clearTimeout(timeout);
            void context.close();
            reject(error);
          }
        };
      });
    });
    await page.getByRole("button").click();
    const output = await page.evaluate(() => window.testResult);
    assert.ok(output.ratio > 1.7 && output.ratio < 2.2);
    console.log(JSON.stringify({ browser: browser.version(), ...output }));
  } finally { await browser.close(); }
} finally { server.close(); }
