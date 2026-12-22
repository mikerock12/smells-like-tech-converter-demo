// Ensaio sem janela da imagem do SLT Player (Chromium e Firefox): a foto abre inteira, cabe inteira
// em tela cheia e girada, e a roda do mouse e a pinça ampliam no ponto. Uso: node scripts/player/test-imagem.mjs <site local>
import assert from "node:assert/strict";
import { chromium, firefox } from "playwright";

const base = new URL(process.argv[2] ?? "http://127.0.0.1:4342");
if (!["127.0.0.1", "localhost", "[::1]"].includes(base.hostname)) throw new Error("Use um servidor de teste local.");

const report = [];
for (const driver of [chromium, firefox].filter((entry) => !process.env.SLT_PLAYER_BROWSER || entry.name() === process.env.SLT_PLAYER_BROWSER)) {
  const browser = await driver.launch({ headless: true, ...(driver.name() === "chromium" ? {
    channel: process.env.SLT_PLAYER_CHROMIUM_CHANNEL ?? "chromium", chromiumSandbox: true,
  } : {}) });
  try {
    const page = await browser.newPage({ locale: "pt-BR", viewport: { width: 1280, height: 860 } });
    await page.goto(new URL("/player", base).href);
    // Foto em retrato maior que a tela (1500 × 2000), com marcas nos cantos, feita no próprio navegador.
    const png = Buffer.from(await page.evaluate(async () => {
      const canvas = Object.assign(document.createElement("canvas"), { width: 1500, height: 2000 });
      const c = canvas.getContext("2d");
      c.fillStyle = "#285aa0"; c.fillRect(0, 0, 1500, 2000);
      c.fillStyle = "#fff"; for (const [x, y] of [[0, 0], [1350, 0], [0, 1850], [1350, 1850]]) c.fillRect(x, y, 150, 150);
      const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/png"));
      return [...new Uint8Array(await blob.arrayBuffer())];
    }));
    const button = page.getByRole("button", { name: "Abrir arquivos", exact: true });
    let chooser;
    for (let attempt = 0; !chooser && attempt < 10; attempt++) {
      const selected = page.waitForEvent("filechooser", { timeout: 2500 }).catch(() => undefined);
      await button.click();
      chooser = await selected;
    }
    assert.ok(chooser, "O seletor de arquivos do Player não respondeu.");
    await chooser.setFiles({ name: "retrato.png", mimeType: "image/png", buffer: png });
    await page.waitForFunction(() => document.querySelector(".slt-image-stage img")?.naturalWidth === 1500);

    // Retângulos da área e da imagem desenhada (com zoom, giro e deslocamento).
    const medir = () => page.evaluate(() => {
      const stage = document.querySelector(".slt-image-stage").getBoundingClientRect();
      const image = document.querySelector(".slt-image-stage img").getBoundingClientRect();
      return { stage: { x: stage.x, y: stage.y, w: stage.width, h: stage.height }, image: { x: image.x, y: image.y, w: image.width, h: image.height } };
    });
    const inteira = ({ stage, image }) => image.x >= stage.x - 1.5 && image.y >= stage.y - 1.5
      && image.x + image.w <= stage.x + stage.w + 1.5 && image.y + image.h <= stage.y + stage.h + 1.5
      && (Math.abs(image.w - stage.w) <= 2 || Math.abs(image.h - stage.h) <= 2);
    const esperarInteira = async (oque) => {
      let ultimo;
      for (let i = 0; i < 40; i++) { ultimo = await medir(); if (inteira(ultimo)) return ultimo; await page.waitForTimeout(100); }
      assert.fail(`${driver.name()}: ${oque} não ficou inteira: ${JSON.stringify(ultimo)}`);
    };
    const aberta = await esperarInteira("a foto ao abrir");

    // Roda do mouse: amplia no cursor, e o ponto da foto sob ele não sai do lugar.
    const cursor = { x: aberta.stage.x + aberta.stage.w * .35, y: aberta.stage.y + aberta.stage.h * .4 };
    const pontoNaFoto = (m) => ({ x: (cursor.x - m.image.x) / m.image.w, y: (cursor.y - m.image.y) / m.image.h });
    const antes = pontoNaFoto(aberta);
    await page.mouse.move(cursor.x, cursor.y);
    for (let i = 0; i < 3; i++) { await page.mouse.wheel(0, -100); await page.waitForTimeout(80); }
    await page.waitForTimeout(200);
    const ampliada = await medir();
    const depois = pontoNaFoto(ampliada);
    assert.ok(ampliada.image.w > aberta.image.w * 1.4, `${driver.name()}: a roda não ampliou (${aberta.image.w} → ${ampliada.image.w})`);
    assert.ok(Math.abs(antes.x - depois.x) < .01 && Math.abs(antes.y - depois.y) < .01,
      `${driver.name()}: o ponto sob o cursor mudou: ${JSON.stringify(antes)} → ${JSON.stringify(depois)}`);
    assert.equal(await page.evaluate(() => scrollY), 0, "a roda sobre a imagem não pode rolar a página");
    for (let i = 0; i < 6; i++) { await page.mouse.wheel(0, 100); await page.waitForTimeout(60); }
    await page.waitForTimeout(200);
    const reduzida = await medir();
    assert.ok(reduzida.image.w < aberta.image.w, `${driver.name()}: a roda para trás não reduziu`);
    await page.getByRole("button", { name: "Ajustar", exact: true }).click();
    await esperarInteira("Ajustar");

    // Pinça com dois dedos (eventos de ponteiro de toque): afastar os dedos amplia.
    await page.evaluate(({ x, y }) => {
      const stage = document.querySelector(".slt-image-stage");
      const ev = (type, id, px) => stage.dispatchEvent(new PointerEvent(type, { pointerId: id, pointerType: "touch", clientX: px, clientY: y, bubbles: true, isPrimary: id === 11 }));
      ev("pointerdown", 11, x - 40); ev("pointerdown", 12, x + 40);
      for (let step = 1; step <= 8; step++) { ev("pointermove", 11, x - 40 - step * 10); ev("pointermove", 12, x + 40 + step * 10); }
      ev("pointerup", 11, x - 120); ev("pointerup", 12, x + 120);
    }, { x: aberta.stage.x + aberta.stage.w / 2, y: aberta.stage.y + aberta.stage.h / 2 });
    await page.waitForTimeout(200);
    const pinca = await medir();
    assert.ok(pinca.image.w > aberta.image.w * 1.6, `${driver.name()}: a pinça não ampliou (${aberta.image.w} → ${pinca.image.w})`);
    await page.getByRole("button", { name: "Ajustar", exact: true }).click();
    await esperarInteira("Ajustar depois da pinça");

    // Tela cheia: a área ocupa a tela e a foto continua inteira (e maior).
    let telaCheia = "sem suporte";
    await page.locator(".slt-image-viewer").getByRole("button", { name: "Tela cheia", exact: true }).click();
    if (await page.waitForFunction(() => !!document.fullscreenElement, null, { timeout: 3000 }).then(() => true, () => false)) {
      const cheia = await esperarInteira("a foto em tela cheia");
      assert.ok(cheia.image.h >= aberta.image.h, `${driver.name()}: em tela cheia a foto não cresceu`);
      telaCheia = `${Math.round(cheia.image.w)}×${Math.round(cheia.image.h)} em ${Math.round(cheia.stage.w)}×${Math.round(cheia.stage.h)}`;
      await page.locator(".slt-image-exit-fullscreen").click();
      await page.waitForFunction(() => !document.fullscreenElement);
      await esperarInteira("a foto de volta da tela cheia");
    }

    // Girada 90°: continua inteira, agora deitada.
    await page.getByRole("button", { name: "Girar", exact: true }).click();
    const girada = await esperarInteira("a foto girada");
    assert.ok(girada.image.w > girada.image.h, `${driver.name()}: a foto girada não ficou deitada`);
    report.push(`${driver.name()}: abre inteira ${Math.round(aberta.image.w)}×${Math.round(aberta.image.h)} em ${Math.round(aberta.stage.w)}×${Math.round(aberta.stage.h)}; `
      + `roda ${Math.round(aberta.image.w)}→${Math.round(ampliada.image.w)} no cursor; pinça →${Math.round(pinca.image.w)}; tela cheia ${telaCheia}; girada inteira`);
  } finally {
    await browser.close();
  }
}
console.log(report.join("\n"));
console.log("Imagem do SLT Player: OK");
