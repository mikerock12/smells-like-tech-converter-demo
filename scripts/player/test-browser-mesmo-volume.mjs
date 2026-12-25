// Ensaio sem janela e sem som do "mesmo volume" e do lote por pasta (Chromium e Firefox): uma pasta com
// subpasta entra pelo seletor, o .zip sai com as mesmas subpastas, e o FFmpeg confere volume, etiquetas e capa.
// Uso: node scripts/player/test-browser-mesmo-volume.mjs <site local>   (precisa de ffmpeg e ffprobe no PATH)
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { unzipSync } from "fflate";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4343");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const raiz = mkdtempSync(join(tmpdir(), "slt-volume-"));
const rodar = (programa, args) => {
  const r = spawnSync(programa, args, { encoding: "utf8", maxBuffer: 1 << 26 });
  assert.equal(r.status, 0, r.stderr);
  return r.stdout + r.stderr;
};
const ff = (...args) => rodar("ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...args]);
const medir = (arquivo) => {
  const log = rodar("ffmpeg", ["-hide_banner", "-nostats", "-i", arquivo, "-map", "0:a:0", "-af", "loudnorm=dual_mono=true:print_format=json", "-f", "null", "-"]);
  const r = JSON.parse(log.match(/\{[^{}]*"input_i"[^{}]*\}/g).at(-1));
  return { lufs: Number(r.input_i), pico: Number(r.input_tp) };
};
const sondar = (arquivo) => JSON.parse(rodar("ffprobe", ["-v", "error", "-show_streams", "-show_format", "-of", "json", arquivo]));

const pasta = join(raiz, "Rock");
mkdirSync(join(pasta, "Ao vivo"), { recursive: true });
mkdirSync(join(pasta, "Antigas - mesmo volume"), { recursive: true });
const som = (nivel, canais = 2, dur = 12) => ["-f", "lavfi", "-i", `aevalsrc='${Array(canais).fill(`${nivel}*(0.25*sin(2*PI*330*t)+0.75*exp(-18*mod(t\\,0.5))*sin(2*PI*90*t))`).join("|")}':s=44100:d=${dur}`];
const capa = join(raiz, "capa.jpg");
ff("-f", "lavfi", "-i", "color=red:size=300x300:d=1", "-frames:v", "1", capa);
const etiquetas = ["-metadata", "title=Canção um", "-metadata", "artist=Artista", "-metadata", "REPLAYGAIN_TRACK_GAIN=-9 dB"];
ff(...som(0.9), "-i", capa, "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic", "-id3v2_version", "3", "-b:a", "192k", ...etiquetas, join(pasta, "1 alta.mp3"));
ff(...som(0.12), "-ar", "96000", "-sample_fmt", "s32", ...etiquetas, join(pasta, "2 baixa.flac"));
ff(...som(0.1), "-c:a", "pcm_s24le", join(pasta, "3 baixa.wav"));
ff(...som(0.2, 1), "-b:a", "128k", ...etiquetas, join(pasta, "Ao vivo", "4 mono.mp3"));
ff(...som(0.3), "-c:a", "libvorbis", ...etiquetas, join(pasta, "Ao vivo", "5 ogg.ogg"));
ff(...som(0.3), join(pasta, "Antigas - mesmo volume", "velha.mp3"));
writeFileSync(join(pasta, "lista.txt"), "nada");
writeFileSync(join(pasta, ".oculto.mp3"), "nada");

// Lote grande: 24 músicas curtas e uma com defeito.
const grande = join(raiz, "Playlist");
mkdirSync(grande);
for (let i = 1; i <= 24; i += 1) ff(...som(0.03 * i, 2, 4), "-b:a", "128k", join(grande, `${i}.mp3`));
ff(...som(0.4, 2, 240), "-b:a", "256k", join(raiz, "longa.mp3"));
writeFileSync(join(grande, "25 defeito.mp3"), Buffer.alloc(5000, 7));

async function abrir(navegador, semLimite) {
  const page = await navegador.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 900 }, acceptDownloads: true });
  const erros = [];
  // Com o limite trocado, o texto do servidor não bate com o da página (#418): é do ensaio.
  page.on("pageerror", (e) => { if (!semLimite || !e.message.includes("#418")) erros.push(e.message); });
  // O lote grande é do Pro: só neste ensaio, o limite do grátis é trocado no código servido.
  if (semLimite) await page.route("**/*.js", async (rota) => {
    const r = await rota.fetch();
    await rota.fulfill({ response: r, body: (await r.text()).replace(/\blote:5\b/g, "lote:500") });
  });
  await page.goto(new URL("/converter/mesmo-volume-nas-musicas", base).href);
  await page.getByRole("button", { name: "Escolher a pasta das músicas" }).waitFor();
  await page.waitForTimeout(1500);
  return { page, erros };
}
async function converter(page, origem, prazo) {
  await page.locator("input[data-pasta]").setInputFiles(origem);
  const grupo = page.locator(".grupo").first();
  await grupo.waitFor({ timeout: 60_000 });
  await grupo.getByRole("button", { name: /^Igualar/ }).click();
  const zip = page.getByRole("button", { name: "Baixar tudo em .zip" });
  await page.waitForFunction(() => {
    const botao = [...document.querySelectorAll("button")].find((b) => b.textContent === "Baixar tudo em .zip");
    return botao?.classList.contains("button--primary");
  }, null, { timeout: prazo });
  const [baixado] = await Promise.all([page.waitForEvent("download"), zip.click()]);
  return { nome: baixado.suggestedFilename(), arquivos: unzipSync(readFileSync(await baixado.path())) };
}

const falhas = [];
for (const [nome, tipo, opcoes] of [["chromium", chromium, { channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium" }], ["firefox", firefox, {}]]) {
  const navegador = await tipo.launch({ headless: true, ...opcoes });
  try {
    const { page, erros } = await abrir(navegador, false);
    const inicio = Date.now();
    const { nome: nomeDoZip, arquivos } = await converter(page, pasta, 180_000);
    assert.equal(nomeDoZip, "Rock - mesmo volume.zip");
    assert.deepEqual(Object.keys(arquivos).sort(), ["1 alta.mp3", "2 baixa.flac", "3 baixa.wav", "Ao vivo/4 mono.mp3", "Ao vivo/5 ogg.opus"].map((c) => `Rock - mesmo volume/${c}`).sort());
    for (const [caminho, bytes] of Object.entries(arquivos)) {
      const destino = join(raiz, nome, caminho);
      mkdirSync(dirname(destino), { recursive: true });
      writeFileSync(destino, bytes);
      const { lufs, pico } = medir(destino);
      const s = sondar(destino), audio = s.streams.find((f) => f.codec_type === "audio");
      const tags = JSON.stringify([s.format.tags, audio.tags]);
      console.log(nome, caminho, lufs, "LUFS", pico, "dBTP", audio.codec_name, audio.sample_rate, audio.bits_per_raw_sample ?? "", `${audio.channels} canal(is)`, tags);
      assert.ok(Math.abs(lufs + 14) <= 0.8, `${caminho}: ${lufs}`);
      assert.ok(pico <= 0.3, `${caminho}: pico ${pico}`);
      if (!caminho.endsWith(".wav")) assert.match(tags, /Canção um/, caminho);
      assert.doesNotMatch(tags, /-9 dB/, caminho);
      if (caminho.includes("1 alta")) assert.equal(s.streams.find((f) => f.codec_type === "video")?.codec_name, "mjpeg");
      if (caminho.endsWith(".flac")) { assert.equal(audio.sample_rate, "96000"); assert.equal(audio.bits_per_raw_sample, "24"); }
      if (caminho.endsWith(".wav")) assert.equal(audio.codec_name, "pcm_s24le");
      if (caminho.includes("mono")) assert.equal(audio.channels, 1);
    }
    await page.screenshot({ path: join("build", `mesmo-volume-${nome}.png`), fullPage: true });
    assert.deepEqual(erros, []);
    console.log(`OK ${nome}: pasta em ${((Date.now() - inicio) / 1000).toFixed(1)} s`);
    await page.close();

    const lote = await abrir(navegador, true);
    const t = Date.now();
    const zip = await converter(lote.page, grande, 300_000);
    assert.equal(Object.keys(zip.arquivos).length, 24, "o arquivo com defeito não para o lote");
    assert.match(await lote.page.locator(".jobs").first().innerText(), /25 defeito/);
    assert.match(await lote.page.locator("main").innerText(), /1 com erro|25 defeito/);
    assert.equal(await lote.page.evaluate(() => (localStorage.getItem("slt_recovery_journal") ?? "").includes("lote-")), false);
    assert.deepEqual(lote.erros, []);
    console.log(`OK ${nome}: 25 arquivos em ${((Date.now() - t) / 1000).toFixed(1)} s`);
    await lote.page.close();

    // Uma música de 4 min, avulsa: o nome ganha o sufixo e a original continua como estava.
    const avulsa = await abrir(navegador, false);
    const t4 = Date.now();
    await avulsa.page.locator('input[type="file"]:not([data-pasta])').first().setInputFiles(join(raiz, "longa.mp3"));
    await avulsa.page.locator(".grupo").first().getByRole("button", { name: /^Igualar/ }).click();
    const link = avulsa.page.locator('.jobs [download="longa-mesmo-volume.mp3"]').first();
    await link.waitFor({ timeout: 180_000 });
    console.log(`OK ${nome}: música de 4 min em ${((Date.now() - t4) / 1000).toFixed(1)} s`);
  } catch (erro) {
    falhas.push(nome);
    console.error(`FALHOU ${nome}:`, erro);
  } finally {
    await navegador.close();
  }
}
rmSync(raiz, { recursive: true, force: true });
if (falhas.length) process.exit(1);
