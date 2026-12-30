// Ensaio sem janela da barra do SLT Player: faixa de áudio, legendas e velocidade ao lado da busca, dentro e
// fora da tela cheia, e o espectro da música sem ligar nada. Uso: node scripts/player/test-browser-barra.mjs <site local>
// Sem som: o Chromium abre mudo e o Firefox com volume zero.
import assert from "node:assert/strict";
import { mkdir, readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4342");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");
const midia = (nome) => fileURLToPath(new URL(`../../fixtures/player/${nome}`, import.meta.url));
const fotos = process.env.SLT_PLAYER_FOTOS;
if (fotos) await mkdir(fotos, { recursive: true });

for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true, args: ["--mute-audio"],
  } : { firefoxUserPrefs: { "media.volume_scale": "0.0", "media.autoplay.default": 0 } }) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 860 } });
    const errors = [];
    page.on("pageerror", (error) => { if (!error.message.includes("React error #418")) errors.push(error.message); });
    const foto = (nome) => fotos && page.screenshot({ path: `${fotos}/${driver.name()}-${nome}.png` });
    await page.goto(new URL("/player", base).href);
    async function abrir(caminho) {
      let chooser;
      for (let attempt = 0; !chooser && attempt < 10; attempt++) {
        const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
        await page.getByRole("button", { name: "Abrir arquivos", exact: true }).click();
        chooser = await selected;
      }
      assert.ok(chooser, "O seletor de arquivos não respondeu.");
      await chooser.setFiles(caminho);
      await page.waitForFunction(() => document.querySelector("video")?.duration > 10);
    }
    const botao = (nome) => page.locator(".slt-timeline").getByRole("button", { name: nome, exact: true });
    const opcao = (nome) => page.getByRole("menuitemradio", { name: nome });
    const abrirMenu = async (nome) => { await page.mouse.move(400, 300); await page.mouse.move(420, 320); await botao(nome).click(); await page.getByRole("menu").waitFor(); };
    const legenda = (texto) => page.locator(".slt-captions", { hasText: texto });

    // ---- vídeo com duas faixas de áudio e duas legendas
    await abrir(midia("faixas-e-legendas.webm"));
    assert.equal(await page.locator(".slt-advanced").evaluate((item) => item.open), false);
    const barra = await page.getByLabel("Timeline").boundingBox();
    for (const nome of ["Faixa de áudio", "Legendas", "Velocidade", "Tela cheia"]) {
      const caixa = await botao(nome).boundingBox();
      assert.ok(Math.abs(caixa.y + caixa.height / 2 - barra.y - barra.height / 2) < 14 && caixa.x > barra.x + barra.width, `${nome} fora da linha da barra`);
    }
    await abrirMenu("Legendas");
    await opcao("Legenda 1 · Português").waitFor();
    assert.equal(await opcao("Desativada").getAttribute("aria-checked"), "true");
    await foto("1-legendas");
    await opcao("Legenda 1 · Português").click();
    await legenda("Legenda em português").waitFor();
    await abrirMenu("Legendas");
    assert.equal(await opcao("Legenda 1 · Português").getAttribute("aria-checked"), "true");
    // Pelo teclado: Fim vai ao último item, Esc fecha e devolve o foco ao botão.
    await page.keyboard.press("End");
    assert.match(await page.evaluate(() => document.activeElement.textContent), /Mais opções de legenda/);
    await page.keyboard.press("Escape");
    assert.equal(await page.evaluate(() => document.activeElement.getAttribute("aria-label")), "Legendas");
    await abrirMenu("Legendas");
    await page.getByRole("menuitem", { name: "Segunda legenda" }).click();
    await opcao("Legenda 2 · Inglês").click();
    await legenda("English subtitle").waitFor();
    assert.equal(await legenda("Legenda em português").count(), 1);

    // ---- tela cheia: a mesma barra, o menu segura os controles e a troca de faixa vale
    await botao("Tela cheia").click();
    await page.waitForFunction(() => document.fullscreenElement?.classList.contains("slt-playback"));
    if (await page.getByRole("button", { name: "Reproduzir", exact: true }).count()) await page.getByRole("button", { name: "Reproduzir", exact: true }).click();
    await abrirMenu("Faixa de áudio");
    assert.equal(await opcao("Faixa 1 · Português").getAttribute("aria-checked"), "true");
    await page.waitForTimeout(3600);
    assert.equal(await page.locator(".slt-playback").getAttribute("data-controls"), "shown", "os controles sumiram com o menu aberto");
    await foto("2-tela-cheia-audio");
    const outra = opcao("Faixa 2 · Inglês");
    if (await outra.isEnabled()) {
      await outra.click();
      await page.waitForFunction(() => { const c = document.querySelector(".slt-viewer canvas"); return c && !c.hidden && Number(c.dataset.frames) > 3; }, undefined, { timeout: 15000 });
      await abrirMenu("Faixa de áudio");
      assert.equal(await opcao("Faixa 2 · Inglês").getAttribute("aria-checked"), "true");
      await opcao("Faixa 1 · Português").click();
    } else {
      assert.notEqual(driver.name(), "chromium", "o Chromium deveria trocar de faixa");
      await page.keyboard.press("Escape");
    }
    await page.waitForFunction(() => document.querySelector(".slt-playback").dataset.controls === "hidden", undefined, { timeout: 8000 });
    await abrirMenu("Legendas");
    await page.getByRole("menuitem", { name: /Mais opções de legenda/ }).click();
    await page.waitForFunction(() => !document.fullscreenElement && document.querySelector(".slt-advanced").open);
    await page.getByText("Codificação da legenda").waitFor();
    await page.getByRole("button", { name: "Fechar arquivo" }).click();

    // ---- música: o espectro se mexe sozinho, com o som real, e descansa na pausa
    await abrir(midia("musica-de-teste.flac"));
    assert.equal(await botao("Legendas").count(), 0);
    assert.equal(await botao("Faixa de áudio").count(), 0, "uma faixa só não precisa de menu na música");
    const palco = page.getByRole("img", { name: "Espectro de áudio" });
    await palco.waitFor();
    const tocar = page.getByRole("button", { name: "Reproduzir", exact: true });
    if (await tocar.count()) await tocar.click();
    await page.waitForFunction(() => Number(document.querySelector(".slt-album canvas").dataset.level) > .3, undefined, { timeout: 15000 });
    await foto("3-musica");
    // 220 Hz e 3 kHz se alternam a cada meio segundo: as barras mais altas mudam de lugar.
    const alturas = await page.evaluate(async () => {
      const canvas = document.querySelector(".slt-album canvas"), vistas = new Set();
      for (let i = 0; i < 40; i++) {
        const { data, width, height } = canvas.getContext("2d").getImageData(0, 0, canvas.width, canvas.height);
        let melhor = 0, onde = 0;
        for (let bar = 0; bar < 144; bar++) {
          const x = Math.floor((bar + .5) * width / 144);
          let soma = 0;
          for (let y = 0; y < height; y += 3) if (data[(y * width + x) * 4 + 3] > 100) soma++;
          if (soma > melhor) { melhor = soma; onde = bar; }
        }
        vistas.add(onde);
        await new Promise((resolve) => setTimeout(resolve, 60));
      }
      return [...vistas];
    });
    assert.ok(alturas.some((bar) => bar < 60) && alturas.some((bar) => bar > 84), `barras: ${alturas}`);
    await page.getByRole("button", { name: "Pausar", exact: true }).click();
    await page.waitForFunction(() => Number(document.querySelector(".slt-album canvas").dataset.level) < .01);
    // Confere o arquivo de origem sem disparar o seletor nativo no computador.
    await page.getByRole("button", { name: "Informações da mídia", exact: true }).click();
    const info = page.getByRole("dialog");
    await info.getByText("musica-de-teste.flac", { exact: true }).waitFor();
    await info.getByRole("button", { name: "Fechar", exact: true }).click();
    await page.evaluate(() => {
      Object.defineProperty(navigator, "canShare", { configurable: true, value: ({ files }) => files.length === 1 });
      Object.defineProperty(navigator, "share", { value: async ({ files }) => {
        window.shared = [files[0].name, files[0].size];
      } });
    });
    await page.getByRole("button", { name: "Compartilhar", exact: true }).click();
    const [nome, bytes] = await page.evaluate(() => window.shared);
    assert.equal(nome, "musica-de-teste.flac");
    assert.ok(bytes > 0);
    await page.evaluate(() => Object.defineProperty(navigator, "canShare", { value: () => false }));
    await page.getByRole("button", { name: "Compartilhar", exact: true }).click();
    const link = info.getByRole("link", { name: "Baixar arquivo", exact: true });
    assert.equal(await link.getAttribute("download"), nome);
    const [copia] = await Promise.all([page.waitForEvent("download"), link.press("Enter")]);
    assert.equal(copia.suggestedFilename(), nome);
    assert.deepEqual(await readFile(await copia.path()), await readFile(midia(nome)));
    await info.getByRole("button", { name: "Fechar", exact: true }).click();
    await page.getByText("Aparência e atalhos", { exact: true }).first().click();
    const efeitos = page.getByRole("checkbox", { name: "Efeitos ARGB no espectro de áudio" });
    await efeitos.uncheck();
    assert.equal(await page.evaluate(() => localStorage.getItem("slt.player.argb")), "off");
    await efeitos.check();
    await page.getByText("Aparência e atalhos", { exact: true }).first().click();
    // Celular: nada sai da tela.
    await page.setViewportSize({ width: 390, height: 780 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), "rolagem lateral no celular");
    await foto("4-celular");
    assert.deepEqual(errors, []);
    console.log(`${driver.name()} aprovou os menus de áudio, legendas e velocidade ao lado da barra, a tela cheia e o espectro da música.`);
  } finally { await browser.close(); }
}
