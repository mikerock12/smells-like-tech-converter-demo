import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { PDFDocument } from "pdf-lib";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4319");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4X8DwHwAGUAJv5ic++gAAAABJRU5ErkJggg==", "base64");
const pdf = await PDFDocument.create();
pdf.addPage([450, 320]).drawText("SLT Player - fixture");
pdf.addPage([450, 320]).drawText("Consultavel em duas paginas");
const pdfBytes = Buffer.from(await pdf.save());
const video = await readFile(new URL("../../fixtures/player/vp8-opus.webm", import.meta.url));
const multitrack = await readFile(new URL("../../fixtures/player/two-audio-tracks.webm", import.meta.url));
const jxl = await readFile(new URL("../../fixtures/player/static-8bit.jxl", import.meta.url));

function wave(rate = 44100, seconds = 14) {
  const count = rate * seconds;
  const buffer = Buffer.alloc(44 + count * 2);
  buffer.write("RIFF", 0);
  buffer.writeUInt32LE(buffer.length - 8, 4);
  buffer.write("WAVEfmt ", 8);
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20);
  buffer.writeUInt16LE(1, 22);
  buffer.writeUInt32LE(rate, 24);
  buffer.writeUInt32LE(rate * 2, 28);
  buffer.writeUInt16LE(2, 32);
  buffer.writeUInt16LE(16, 34);
  buffer.write("data", 36);
  buffer.writeUInt32LE(count * 2, 40);
  for (let i = 0; i < count; i++) buffer.writeInt16LE(Math.round(Math.sin(2 * Math.PI * 440 * i / rate) * 7000), 44 + i * 2);
  return buffer;
}

const report = [];
for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true, args: ["--mute-audio"],
  } : { firefoxUserPrefs: { "media.volume_scale": "0.0", "media.autoplay.default": 0 } }) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 860 }, acceptDownloads: true });
    // Sem janela não há seletor de arquivos do sistema: o "Salvar como" cai no download, que o teste confere.
    await page.addInitScript(() => { delete window.showSaveFilePicker; delete Window.prototype.showSaveFilePicker; });
    await page.addInitScript(() => {
      if (typeof AudioBufferSourceNode !== "function") return;
      window.sltTestFrequencies = [];
      const start = AudioBufferSourceNode.prototype.start;
      AudioBufferSourceNode.prototype.start = function (...args) {
        const buffer = this.buffer;
        if (buffer && buffer.duration >= .012) {
          const signal = buffer.getChannelData(0);
          const crossings = [];
          for (let i = 1; i < signal.length; i++) {
            if (signal[i - 1] <= 0 && signal[i] > 0) crossings.push(i - signal[i] / (signal[i] - signal[i - 1]));
          }
          if (crossings.length > 2) {
            const period = (crossings.at(-1) - crossings[0]) / (crossings.length - 1);
            const hz = this.playbackRate.value * buffer.sampleRate / period;
            window.sltTestFrequencies.push(hz);
            if (window.sltTestFrequencies.length > 16) window.sltTestFrequencies.shift();
          }
        }
        return start.apply(this, args);
      };
    });
    const errors = [];
    const outbound = [];
    const documentRequests = [];
    // React #418 vem da hidratação do cabeçalho comum do site (registrado no AGENTS.md), fora do Player.
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    page.on("request", (request) => {
      if (request.method() === "POST" && request.postDataBuffer()?.includes(Buffer.from("SLT-PRIVATE-FIXTURE"))) outbound.push(request.url());
      if (new URL(request.url()).hostname === "player-fixture.invalid") documentRequests.push(request.url());
    });
    const open = async (name, mimeType, buffer) => {
      const button = page.getByRole("button", { name: "Abrir arquivos", exact: true });
      let chooser;
      for (let attempt = 0; !chooser && attempt < 10; attempt++) {
        const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
        await button.click();
        chooser = await selected;
      }
      assert.ok(chooser, "O seletor de arquivos do Player não respondeu.");
      await chooser.setFiles({ name, mimeType, buffer });
      await page.locator(".slt-player-title strong", { hasText: name }).waitFor();
    };
    const close = async () => page.getByRole("button", { name: "Fechar arquivo" }).click();
    // Com alterações, o Player mostra o diff antes de gravar a cópia.
    const saveCopy = async (target = page, removed, added) => {
      await target.getByRole("button", { name: "Salvar como", exact: true }).click();
      const diff = target.getByLabel("Diferenças", { exact: true });
      await diff.waitFor();
      const shown = await diff.innerText();
      if (removed) assert.ok(shown.includes(`-${removed}`), shown);
      if (added) assert.ok(shown.includes(`+${added}`), shown);
      await target.getByRole("button", { name: "Confirmar e salvar", exact: true }).click();
    };
    const legacyEditorCheck = async () => {
      const editor = page.getByRole("textbox", { name: "Texto", exact: true });
      await editor.fill("Preço € Œ\n");
      const saved = page.waitForEvent("download");
      await saveCopy(page, "Preço €", "Preço € Œ");
      assert.deepEqual([...await readFile(await (await saved).path())], [0x50, 0x72, 0x65, 0xe7, 0x6f, 0x20, 0x80, 0x20, 0x8c, 0x0d, 0x0a]);
      await editor.fill("世\n");
      await saveCopy();
      await page.getByText("Esta codificação não representa todos os caracteres do texto.", { exact: true }).waitFor();
      await editor.fill("Preço €\n");
    };
    // Ao abrir, a mídia começa sozinha; sem isso (o navegador recusou), o teste toca pelo botão.
    const tocar = async () => {
      try { await page.getByRole("button", { name: "Pausar", exact: true }).waitFor({ timeout: 3000 }); }
      catch { await page.getByRole("button", { name: "Reproduzir", exact: true }).click(); }
    };
    const pausar = async () => { await tocar(); await page.getByRole("button", { name: "Pausar", exact: true }).click(); };
    await page.goto(new URL("/", base).href);
    const playerLink = page.locator('header a[href="/player"]');
    await playerLink.waitFor();
    const start = performance.now();
    await playerLink.click();
    await page.getByRole("button", { name: "Abrir arquivos" }).waitFor();
    const navigationMs = Math.round(performance.now() - start);
    const firstMedia = performance.now();
    await open("A4.wav", "audio/wav", wave());
    await tocar();
    await page.waitForFunction(() => document.querySelector("video")?.currentTime > .1);
    const playingMs = Math.round(performance.now() - firstMedia);
    await page.getByText("Controles avançados", { exact: true }).click();
    await page.getByRole("button", { name: "Ativar equalizador estéreo" }).click();
    await page.waitForFunction(() => document.querySelector("meter")?.value > .03);
    await page.getByRole("button", { name: "Pausar" }).click();
    await page.getByRole("button", { name: "Avançar 10 s" }).click();
    await page.waitForFunction(() => {
      const media = document.querySelector("video");
      return media?.currentTime > 10 && !media.seeking;
    });
    await page.getByRole("slider", { name: "Timeline" }).evaluate((input) => {
      const writeValue = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set;
      for (const time of ["4", "7", "11"]) {
        writeValue.call(input, time);
        input.dispatchEvent(new Event("input", { bubbles: true }));
      }
    });
    await page.waitForFunction(() => {
      const media = document.querySelector("video");
      return media?.currentTime === 11 && !media.seeking && media.paused;
    });
    await page.getByRole("combobox", { name: "Velocidade" }).selectOption("1.5");
    assert.equal(await page.locator("video").evaluate((element) => element.playbackRate), 1.5);
    await page.locator('input[accept^=".srt,.vtt"]').first().setInputFiles({ name: "legenda.srt", mimeType: "text/plain", buffer: Buffer.from("1\n00:00:10,000 --> 00:00:14,000\nOlá mundo\n") });
    await page.locator(".slt-subtitle-editor").first().locator("summary").waitFor();
    await page.locator("video").evaluate((element) => { element.currentTime = 11; });
    await page.locator(".slt-captions").getByText("Olá mundo", { exact: true }).waitFor();
    const captions = page.locator(".slt-subtitle-editor").first();
    await captions.locator("summary").click();
    const cueText = captions.locator('textarea[name="texto"]');
    await cueText.fill("Um dois");
    await captions.getByRole("spinbutton", { name: "Início (s)" }).fill("10.5");
    await captions.getByRole("spinbutton", { name: "Fim (s)" }).fill("13.5");
    await captions.getByRole("button", { name: "Salvar trecho" }).click();
    await captions.getByRole("button", { name: /Um dois/ }).waitFor();
    await page.locator("video").evaluate((element) => { element.currentTime = 12; });
    await cueText.evaluate((element) => element.setSelectionRange(2, 2));
    await captions.getByRole("button", { name: "Dividir no ponto atual" }).click();
    assert.equal(await captions.locator("li").count(), 2);
    await captions.getByRole("button", { name: "Unir ao próximo trecho" }).click();
    assert.equal(await captions.locator("li").count(), 1);
    const offset = captions.getByRole("spinbutton", { name: "Atraso da legenda (s)" });
    await offset.fill("0.5");
    await offset.press("Tab");
    const scale = captions.getByRole("spinbutton", { name: "Escala dos tempos (%)" });
    await scale.fill("110");
    await scale.press("Tab");
    const sidecarPromise = page.waitForEvent("download");
    await captions.getByRole("button", { name: "Exportar VTT" }).click();
    const sidecar = await sidecarPromise;
    assert.equal((await readFile(await sidecar.path())).toString(), "WEBVTT\n\n00:00:12.050 --> 00:00:15.350\nUm\ndois\n");
    if (process.env.SLT_PLAYER_SCREENSHOT && driver.name() === "chromium") {
      await page.evaluate(() => window.scrollTo({ top: 0, behavior: "instant" }));
      await page.screenshot({ path: process.env.SLT_PLAYER_SCREENSHOT, fullPage: true });
    }
    await close();

    const videoStart = performance.now();
    await open("vp8-opus.webm", "video/webm", video);
    await tocar();
    await page.waitForFunction(() => {
      const media = document.querySelector("video");
      return media?.videoWidth === 128 && media.videoHeight === 72 && media.currentTime > 0.1;
    });
    const videoMs = Math.round(performance.now() - videoStart);
    await close();
    let advancedPlayback = false;
    if (await page.evaluate(() => typeof VideoDecoder === "function" && typeof AudioDecoder === "function")) {
      await open("duas-trilhas.webm", "video/webm", multitrack);
      await pausar();
      await page.getByText("Controles avançados", { exact: true }).click();
      await page.getByRole("button", { name: "Usar decodificação avançada" }).click();
      await page.locator(".slt-viewer canvas").waitFor();
      await page.getByRole("combobox", { name: "Velocidade" }).selectOption("0.5");
      const timeline = page.getByRole("slider", { name: "Timeline" });
      await timeline.fill("0.25");
      await page.getByRole("button", { name: "Reproduzir" }).click();
      await page.waitForFunction(() => {
        const canvas = document.querySelector(".slt-viewer canvas");
        const level = document.querySelector(".slt-level meter");
        const timeline = document.querySelector('[aria-label="Timeline"]');
        return canvas?.width === 128 && canvas.height === 72 && Number(canvas.dataset.frames) > 2
          && level?.value > .005 && level.value < .12 && timeline?.valueAsNumber > .35 && document.querySelector("video")?.paused;
      });
      const pitch = page.getByRole("combobox", { name: "Tonalidade" });
      async function expectFrequency(frequency) {
        await page.waitForFunction((hz) => window.sltTestFrequencies
          .filter((value) => Math.abs(value - hz) < hz * .01).length >= 3, frequency);
      }
      await expectFrequency(440);
      await page.evaluate(() => { window.sltTestFrequencies.length = 0; });
      await pitch.selectOption("follow");
      await expectFrequency(220);
      await page.evaluate(() => { window.sltTestFrequencies.length = 0; });
      await pitch.selectOption("independent");
      await page.getByRole("slider", { name: /Semitons/ }).fill("12");
      await expectFrequency(880);
      await page.evaluate(() => { window.sltTestFrequencies.length = 0; });
      await pitch.selectOption("preserve");
      await expectFrequency(440);
      const meter = page.locator(".slt-level meter");
      const originalPeak = await meter.evaluate((element) => element.value);
      await page.getByRole("button", { name: "Ativar equalizador estéreo" }).click();
      const band = page.getByRole("slider", { name: "500 Hz", exact: true });
      await band.fill("12");
      await page.waitForFunction((baseline) => document.querySelector(".slt-level meter")?.value > baseline * 1.5, originalPeak);
      await band.fill("0");
      // A faixa se escolhe no menu ao lado da barra de busca.
      await page.locator(".slt-timeline").getByRole("button", { name: "Faixa de áudio", exact: true }).click();
      await page.getByRole("menuitemradio").nth(1).click();
      await page.waitForFunction(() => {
        const level = document.querySelector(".slt-level meter");
        const timeline = document.querySelector('[aria-label="Timeline"]');
        return level?.value > .25 && timeline?.valueAsNumber > .35;
      });
      await page.getByRole("button", { name: "Pausar" }).click();
      await page.getByRole("button", { name: "Voltar à reprodução padrão" }).click();
      await page.locator(".slt-viewer video").waitFor();
      await page.waitForFunction(() => document.querySelector("video")?.currentTime > .35);
      advancedPlayback = true;
      await close();
    }
    if (process.env.SLT_PLAYER_REQUIRE_ADVANCED === "1") assert.equal(advancedPlayback, true);

    await open("notas.txt", "text/plain", Buffer.from("\ufeffSLT-PRIVATE-FIXTURE\r\n", "utf16le"));
    const editor = page.getByRole("textbox", { name: "Texto", exact: true });
    await editor.fill("Ação\nMúsica\n");
    const downloadPromise = page.waitForEvent("download");
    await saveCopy(page, "SLT-PRIVATE-FIXTURE", "Música");
    const download = await downloadPromise;
    assert.equal((await readFile(await download.path())).toString("utf16le"), "\ufeffAção\r\nMúsica\r\n");
    await close();

    // Ferramentas do editor: JSON, localizar/substituir com regex, desfazer/refazer e ir à linha.
    await open("dados.json", "application/json", Buffer.from('{"nome":"Ação","itens":[1,2]}\n'));
    const value = () => page.getByRole("textbox", { name: "Texto", exact: true }).inputValue();
    await page.getByRole("button", { name: "Formatar JSON", exact: true }).click();
    await page.getByText("JSON formatado.", { exact: true }).waitFor();
    const formatted = '{\n  "nome": "Ação",\n  "itens": [\n    1,\n    2\n  ]\n}';
    assert.equal(await value(), formatted);
    await page.getByRole("searchbox", { name: "Localizar", exact: true }).fill("(\\d)");
    await page.getByLabel("Expressão regular", { exact: true }).check();
    await page.getByRole("textbox", { name: "Substituir por", exact: true }).fill("<$1>");
    const matches = (count) => page.waitForFunction((n) => document.querySelector('output[aria-label="Ocorrências"]')?.textContent === n, count);
    await matches("2");
    await page.getByRole("button", { name: "Substituir tudo", exact: true }).click();
    await page.getByText("2 substituições.", { exact: true }).waitFor();
    assert.equal(await value(), formatted.replace("1", "<1>").replace("2", "<2>"));
    await page.getByRole("button", { name: "Desfazer", exact: true }).click();
    assert.equal(await value(), formatted);
    await page.getByRole("button", { name: "Refazer", exact: true }).click();
    assert.ok((await value()).includes("<2>"));
    await page.getByRole("searchbox", { name: "Localizar", exact: true }).fill("(a+)+$");
    await matches("0");
    await page.getByRole("spinbutton", { name: "Ir à linha", exact: true }).fill("3");
    await page.getByRole("button", { name: "Ir", exact: true }).click();
    await page.getByText("Linha 3, coluna 1", { exact: true }).waitFor();
    await page.getByRole("button", { name: "Validar JSON", exact: true }).click();
    await page.getByText("JSON inválido na linha 4, coluna 5.", { exact: true }).waitFor();
    await page.getByText("7 linhas · 9 palavras · 55 caracteres", { exact: true }).waitFor();
    const jsonCopy = page.waitForEvent("download");
    await saveCopy(page, '{"nome":"Ação","itens":[1,2]}', '  "nome": "Ação",');
    assert.equal((await readFile(await (await jsonCopy).path())).toString("utf8"), formatted.replace("1", "<1>").replace("2", "<2>"));
    await close();

    // Windows-1252 não é UTF-8 válido: o Player recusa a detecção e oferece a escolha explícita.
    await open("legado.txt", "text/plain", Buffer.from([0x50, 0x72, 0x65, 0xe7, 0x6f, 0x20, 0x80, 0x0d, 0x0a]));
    await page.getByRole("combobox", { name: "Abrir como texto", exact: true }).selectOption({ label: "Windows-1252" });
    await page.getByRole("button", { name: "Abrir", exact: true }).click();
    await page.waitForFunction(() => document.querySelector('textarea[aria-label="Texto"]')?.value === "Preço €\n");
    await legacyEditorCheck();
    await close();

    // Codificação multibyte: Shift_JIS com ida e volta exata fica editável.
    await open("japones.txt", "text/plain", Buffer.from([0x93, 0xfa, 0x96, 0x7b, 0x0a]));
    await page.getByRole("combobox", { name: "Abrir como texto", exact: true }).selectOption({ label: "Shift_JIS" });
    await page.getByRole("button", { name: "Abrir", exact: true }).click();
    await page.waitForFunction(() => document.querySelector('textarea[aria-label="Texto"]')?.value === "日本\n");
    assert.equal(await page.getByRole("textbox", { name: "Texto", exact: true }).getAttribute("readonly"), null);
    await close();

    // Realce, tabela CSV com edição de célula e prévia Markdown inerte.
    await open("realce.json", "application/json", Buffer.from('{"chave": 12}\n'));
    await page.locator(".slt-code-layered .slt-code-layer span").first().waitFor({ state: "attached" });
    const tokenClasses = await page.locator(".slt-code-layer span").evaluateAll((spans) => spans.map((span) => span.className));
    assert.ok(tokenClasses.some((name) => /key/.test(name)) && tokenClasses.some((name) => /number/.test(name)), tokenClasses.join());
    await close();
    await open("tabela.csv", "text/csv", Buffer.from("nome;valor\nAção;1\n"));
    await page.getByRole("button", { name: "Tabela", exact: true }).click();
    const cell = page.getByRole("textbox", { name: "2:2", exact: true });
    assert.equal(await cell.inputValue(), "1");
    await cell.fill("2;3");
    await cell.press("Enter");
    await page.getByRole("button", { name: "Texto", exact: true }).click();
    await page.waitForFunction(() => document.querySelector('textarea[aria-label="Texto"]')?.value === 'nome;valor\nAção;"2;3"\n');
    // A tabela editada não foi salva: o Player pergunta antes de descartar.
    page.once("dialog", (dialog) => void dialog.accept());
    await close();
    await open("nota.md", "text/markdown", Buffer.from("# Título\n\nTexto <script>window.sltMd=1</script> **forte** ![x](https://player-fixture.invalid/x.png)\n"));
    await page.getByRole("button", { name: "Prévia", exact: true }).click();
    const preview = page.getByLabel("Prévia Markdown", { exact: true });
    await preview.getByRole("heading", { name: "Título" }).waitFor();
    assert.ok((await preview.innerText()).includes("<script>window.sltMd=1</script>"));
    assert.equal(await page.evaluate(() => window.sltMd), undefined);
    assert.equal(await preview.locator("img, script, iframe").count(), 0);
    await close();

    // Arquivo acima do orçamento do editor: leitura em partes, só para leitura.
    const big = Buffer.from("linha de teste ção\n".repeat(200_000));
    await open("grande.log", "text/plain", big);
    await page.getByText(/Parte 1 de \d+/).waitFor();
    await page.getByRole("button", { name: "Próxima parte", exact: true }).click();
    await page.getByText(/Parte 2 de \d+/).waitFor();
    const part = await page.getByRole("textbox", { name: "Texto", exact: true }).inputValue();
    assert.ok(part.length > 100_000 && !part.includes("\ufffd"));
    await close();

    if (driver.name() === "chromium") {
      // Salvar sobre o original pelo File System Access, com aviso quando o arquivo mudou no disco.
      await page.evaluate(() => {
        const state = { bytes: new TextEncoder().encode("antes\n"), modified: 1_000 };
        window.sltFakeDisk = state;
        const handle = {
          kind: "file", name: "original.txt",
          getFile: async () => new File([state.bytes], "original.txt", { type: "text/plain", lastModified: state.modified }),
          requestPermission: async () => "granted",
          createWritable: async () => {
            const parts = [];
            return { write: async (data) => { parts.push(new Uint8Array(await data.arrayBuffer())); },
              close: async () => { state.bytes = new Uint8Array(await new Blob(parts).arrayBuffer()); state.modified += 1; } };
          },
        };
        window.showOpenFilePicker = async () => [handle];
      });
      await page.getByRole("button", { name: "Abrir para editar", exact: true }).click();
      await page.locator(".slt-player-title strong", { hasText: "original.txt" }).waitFor();
      await page.getByRole("textbox", { name: "Texto", exact: true }).fill("depois\n");
      await page.getByRole("button", { name: "Salvar", exact: true }).click();
      await page.getByLabel("Diferenças", { exact: true }).waitFor();
      await page.getByRole("button", { name: "Confirmar e salvar", exact: true }).click();
      await page.waitForFunction(() => new TextDecoder().decode(window.sltFakeDisk.bytes) === "depois\n");
      await page.evaluate(() => { window.sltFakeDisk.modified += 50; });
      await page.getByRole("textbox", { name: "Texto", exact: true }).fill("terceira\n");
      let asked = "";
      page.once("dialog", (dialog) => { asked = dialog.message(); void dialog.dismiss(); });
      await page.getByRole("button", { name: "Salvar", exact: true }).click();
      await page.getByRole("button", { name: "Confirmar e salvar", exact: true }).click();
      await page.waitForTimeout(500);
      assert.match(asked, /alterado fora do Player/);
      assert.equal(await page.evaluate(() => new TextDecoder().decode(window.sltFakeDisk.bytes)), "depois\n");
      page.once("dialog", (dialog) => void dialog.accept());
      await close();
    }

    // Rascunho de recuperação: edição sem salvar sobrevive ao fechamento abrupto da aba
    // e volta só quando o usuário escolhe restaurá-la. O arquivo de origem não muda.
    const draftFolder = await mkdtemp(join(tmpdir(), "slt-player-draft-"));
    try {
      const draftPath = join(draftFolder, "rascunho.txt");
      const draftOriginal = Buffer.from("linha original\n");
      await writeFile(draftPath, draftOriginal);
      const openDraft = async (target) => {
        const button = target.getByRole("button", { name: "Abrir arquivos", exact: true });
        let chooser;
        for (let attempt = 0; !chooser && attempt < 10; attempt++) {
          const selected = target.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
          await button.click();
          chooser = await selected;
        }
        assert.ok(chooser, "O seletor do ensaio de rascunho não respondeu.");
        await chooser.setFiles(draftPath);
        await target.getByRole("textbox", { name: "Texto", exact: true }).waitFor();
      };
      const draftContext = await browser.newContext({ locale: "pt-BR", acceptDownloads: true });
      await draftContext.addInitScript(() => { delete window.showSaveFilePicker; delete Window.prototype.showSaveFilePicker; });
      const writer = await draftContext.newPage();
      await writer.goto(new URL("/player", base).href);
      await openDraft(writer);
      await writer.getByRole("textbox", { name: "Texto", exact: true }).fill("rascunho não salvo\n");
      await writer.waitForTimeout(1500);
      await writer.close();
      const reader = await draftContext.newPage();
      await reader.goto(new URL("/player", base).href);
      await openDraft(reader);
      await reader.getByText("Rascunho de recuperação encontrado", { exact: true }).waitFor();
      assert.equal(await reader.getByRole("textbox", { name: "Texto", exact: true }).inputValue(), "linha original\n");
      await reader.getByRole("button", { name: "Restaurar rascunho" }).click();
      assert.equal(await reader.getByRole("textbox", { name: "Texto", exact: true }).inputValue(), "rascunho não salvo\n");
      const draftCopy = reader.waitForEvent("download");
      await saveCopy(reader, "linha original", "rascunho não salvo");
      assert.equal((await readFile(await (await draftCopy).path())).toString("utf8"), "rascunho não salvo\n");
      assert.deepEqual(await readFile(draftPath), draftOriginal);
      await reader.getByRole("button", { name: "Fechar arquivo" }).click();
      await openDraft(reader);
      await reader.waitForTimeout(500);
      assert.equal(await reader.getByText("Rascunho de recuperação encontrado", { exact: true }).count(), 0, "a cópia salva remove o rascunho");
      await draftContext.close();
    } finally { await rm(draftFolder, { recursive: true, force: true }); }

    await open("páginas.pdf", "application/pdf", pdfBytes);
    await page.waitForFunction(() => document.querySelector(".slt-pdf canvas")?.width >= 450);
    await page.getByRole("button", { name: "Próxima página" }).click();
    await page.getByText("2 / 2", { exact: true }).waitFor();
    const pdfSearch = page.getByRole("searchbox", { name: "Buscar no PDF" });
    await pdfSearch.fill("fixture");
    await pdfSearch.press("Enter");
    await page.getByText("1 / 2", { exact: true }).waitFor();
    await pdfSearch.fill("CONSULTAVEL EM DUAS");
    await pdfSearch.press("Enter");
    await page.getByText("2 / 2", { exact: true }).waitFor();
    await pdfSearch.fill("nao consta");
    await pdfSearch.press("Enter");
    await page.getByText("Nenhum resultado", { exact: true }).waitFor();
    await close();

    const documents = [
      ["texto.docx", "Olá, texto local!\nSegunda linha."],
      ["planilha.xlsx", "Dados locais\n\nPopulação\t\t42"],
      ["slides.pptx", "Primeiro slide\n\nConclusão"],
      ["aberto.odt", "Documento aberto\n\nParágrafo com acentos."],
      ["aberto.ods", "Planilha aberta\n\nTotal\t42"],
      ["aberto.odp", "Apresentação aberta"],
      ["livro.epub", "Começo do livro\n\nCapítulo local.\n\nFim do livro"],
      ["texto.rtf", "Olá!\n😀\t世 Local."],
    ];
    for (const [name, expected] of documents) {
      const content = await readFile(new URL(`../../fixtures/player/documents/${name}`, import.meta.url));
      await open(name === "texto.docx" ? "texto-com-mime-errado.zzz" : name, "text/plain", content);
      const preview = page.getByLabel("Texto do documento", { exact: true });
      await preview.waitFor();
      assert.equal(await preview.inputValue(), expected, name);
      await close();
    }
    for (const name of ["limite.docx", "entidade.docx", "fora.epub", "dados.zip", "truncado.rtf"]) {
      await open(name, "application/zip", await readFile(new URL(`../../fixtures/player/documents/${name}`, import.meta.url)));
      await page.getByRole("alert").filter({ hasText: "Não foi possível abrir a prévia deste documento." }).waitFor();
      assert.equal(await page.getByLabel("Texto do documento", { exact: true }).count(), 0);
      await close();
    }
    assert.deepEqual(documentRequests, []);

    await open("estático.jxl", "image/jxl", jxl);
    await page.waitForFunction(() => document.querySelector(".slt-image img")?.naturalWidth === 64);
    await close();

    await open("pixel.png", "image/png", png);
    await page.waitForFunction(() => document.querySelector(".slt-image img")?.naturalWidth === 1);
    if (!process.env.SLT_PLAYER_MEDIA_ONLY) {
      await page.getByRole("button", { name: "Editar imagem" }).click();
      await page.waitForURL("**/editor/imagem");
      await page.getByText("pixel.png", { exact: true }).first().waitFor();

      await page.goBack();
      await page.waitForURL("**/player");
      await page.locator(".slt-player-title strong", { hasText: "pixel.png" }).waitFor();
      await close();
      await open("A4.wav", "audio/wav", wave());
      await page.getByRole("button", { name: "Converter original" }).click();
      await page.waitForURL("**/converter");
      await page.getByText("A4.wav", { exact: true }).first().waitFor();
      await page.goBack();
      await page.waitForURL("**/player");
      await page.locator(".slt-player-title strong", { hasText: "A4.wav" }).waitFor();
      await close();

      await open("recorte.webm", "video/webm", video);
      await page.getByText("Controles avançados", { exact: true }).click();
      const seekTo = (time) => page.locator("video").evaluate((element, position) => new Promise((resolve) => {
        element.addEventListener("seeked", () => resolve(), { once: true });
        element.currentTime = position;
      }), time);
      await seekTo(.375);
      await page.getByRole("button", { name: "A", exact: true }).click();
      await seekTo(1.125);
      await page.getByRole("button", { name: "B", exact: true }).click();
      await page.getByRole("button", { name: "Abrir no Estúdio de Vídeo" }).click();
      await page.waitForURL("**/estudio");
      await page.getByRole("status").filter({ hasText: "recorte.webm" }).waitFor();
      await page.locator(".estudio__preset").first().click();
      await page.getByRole("button", { name: /^Vídeo · MP4/ }).click();
      await page.getByRole("button", { name: /Adicionar arquivo do SLT Player/ }).click();
      await page.locator(".estudio__lista").getByRole("button", { name: /recorte\.webm/ }).click();
      const videoRange = await page.locator("label.estudio__campo").filter({ hasText: "Início exato (s)" })
        .locator('input[type="number"]').inputValue();
      assert.ok(Number(videoRange.replace(",", ".")) > .25, `O corte do Player chegou com início ${videoRange}.`);

      await page.goBack();
      await page.waitForURL("**/player");
      await page.locator(".slt-player-title strong", { hasText: "recorte.webm" }).waitFor();
      await close();
      await open("recorte-musica.wav", "audio/wav", wave());
      await page.getByRole("button", { name: "Abrir no Estúdio Musical" }).click();
      await page.waitForURL("**/estudio/musica");
      await page.getByRole("status").filter({ hasText: "recorte-musica.wav" }).waitFor();
      await page.getByRole("button", { name: /^Em branco/ }).click();
      await page.getByRole("button", { name: /Adicionar arquivo do SLT Player/ }).click();
      await page.getByText("recorte-musica", { exact: true }).first().waitFor();
    }
    assert.deepEqual(errors, []);
    assert.deepEqual(outbound, []);
    const result = { browser: driver.name(), version: browser.version(), navigationMs, selectionToAudioClockMs: playingMs, selectionToVideoClockMs: videoMs, advancedPlayback };
    report.push(result);
    console.log(JSON.stringify(result));
  } finally { await browser.close(); }
}
assert.ok(report.length > 0, "Nenhum navegador foi especificado corretamente.");
