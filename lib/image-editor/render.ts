"use client";

import {
  ajustarImagem, ajustesNeutros, cantosDaPerspectiva, coberturaDoGradiente, homografia, sementeDaCamada,
  type Camada, type Documento, type Mascara,
} from "@/packages/converter-core/imagem-documento.mjs";

/**
 * O compositor do editor de imagem no navegador. A geometria é a mesma do Windows e do Android
 * (docs/image-editor/ADR-RENDER.md):
 *
 * - cada camada tem uma caixa local (foto: o tamanho da foto; texto: a caixa das linhas; forma:
 *   largura × altura) e um raster que pode passar da caixa (contorno, sombra, traço) por `origem`;
 * - local → tela: translação (x, y) · rotação (ângulo, em torno do canto da caixa) · escala ·
 *   perspectiva (homografia da caixa para os 4 cantos deslocados);
 * - os ajustes saem de imagem-documento.mjs (a mesma conta nos três clientes);
 * - máscara multiplica o alfa na tela; recorte usa o alfa da camada de base logo abaixo;
 * - mistura e opacidade pelo Skia (modos do W3C).
 */

type Tela = HTMLCanvasElement | OffscreenCanvas;
type Contexto = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;

export interface Raster { tela: Tela; origemX: number; origemY: number; largura: number; altura: number }

function nova(largura: number, altura: number): Tela {
  const w = Math.max(1, Math.ceil(largura));
  const h = Math.max(1, Math.ceil(altura));
  if (typeof OffscreenCanvas !== "undefined") return new OffscreenCanvas(w, h);
  const c = document.createElement("canvas");
  c.width = w;
  c.height = h;
  return c;
}

function contexto(t: Tela): Contexto {
  const ctx = t.getContext("2d", { willReadFrequently: true }) as Contexto | null;
  if (!ctx) throw new Error("O navegador não disponibilizou o canvas.");
  return ctx;
}

/** Famílias genéricas: as mesmas nos três clientes (o display é a sans em peso pesado). */
export function fonteCss(c: Camada) {
  const familia = { sans: "sans-serif", serif: "serif", mono: "monospace", display: "sans-serif" }[c.fonte ?? "sans"];
  const peso = c.fonte === "display" ? "900 " : c.negrito ? "bold " : "";
  return `${c.italico ? "italic " : ""}${peso}${c.tamanho ?? 48}px ${familia}`;
}

/** A caixa das linhas de texto (largura da maior linha × linhas · entrelinha). */
export function caixaDoTexto(c: Camada, medir: Contexto) {
  medir.font = fonteCss(c);
  const linhas = (c.texto ?? "").split("\n");
  const largura = Math.max(1, ...linhas.map((l) => medir.measureText(l).width));
  return { linhas, largura, altura: linhas.length * (c.tamanho ?? 48) * (c.entrelinha ?? 1.2) };
}

function margemDoTexto(c: Camada) {
  const contorno = c.contorno?.largura ?? 0;
  const sombra = c.sombra ? Math.max(Math.abs(c.sombra.x), Math.abs(c.sombra.y)) + 2 * c.sombra.desfoque : 0;
  return Math.ceil(contorno + sombra + 2);
}

function rasterDoTexto(c: Camada): Raster {
  const medida = contexto(nova(1, 1));
  const { linhas, largura, altura } = caixaDoTexto(c, medida);
  const m = margemDoTexto(c);
  const tela = nova(largura + 2 * m, altura + 2 * m);
  const ctx = contexto(tela);
  ctx.font = fonteCss(c);
  ctx.textBaseline = "top";
  ctx.lineJoin = "round";
  const altoDaLinha = (c.tamanho ?? 48) * (c.entrelinha ?? 1.2);
  const xDe = (linha: string) => {
    const w = ctx.measureText(linha).width;
    return m + (c.alinhamento === "centro" ? (largura - w) / 2 : c.alinhamento === "direita" ? largura - w : 0);
  };
  if (c.sombra) {
    ctx.shadowColor = c.sombra.cor;
    ctx.shadowOffsetX = c.sombra.x;
    ctx.shadowOffsetY = c.sombra.y;
    // O Canvas mede o desfoque da sombra como 2σ; o Skia dos outros clientes usa σ = desfoque/2.
    ctx.shadowBlur = c.sombra.desfoque;
  }
  linhas.forEach((linha, i) => {
    const x = xDe(linha);
    const y = m + i * altoDaLinha;
    // Contorno por baixo (o dobro da largura, metade fica sob o preenchimento).
    if (c.contorno && c.contorno.largura > 0) {
      ctx.strokeStyle = c.contorno.cor;
      ctx.lineWidth = c.contorno.largura * 2;
      ctx.strokeText(linha, x, y);
    }
    ctx.fillStyle = c.cor ?? "#ffffff";
    ctx.fillText(linha, x, y);
  });
  return { tela, origemX: -m, origemY: -m, largura, altura };
}

/** O traço da forma: o do campo, ou o preenchimento com 4 px nas linhas e setas sem traço. */
function tracoDaForma(c: Camada) {
  const f = c.forma!;
  if (f.traco) return f.traco;
  return f.tipo === "linha" || f.tipo === "seta" ? { cor: f.preenchimento ?? c.cor ?? "#ffffff", largura: 4 } : null;
}

export function pontaDaSeta(largura: number) {
  const comprimento = Math.max(12, 4 * largura);
  return { comprimento, meia: comprimento * 0.6 };
}

function rasterDaForma(c: Camada): Raster {
  const f = c.forma!;
  const traco = tracoDaForma(c);
  const ponta = f.tipo === "seta" ? pontaDaSeta(traco?.largura ?? 4).comprimento : 0;
  const m = Math.ceil((traco?.largura ?? 0) / 2 + ponta + 2);
  const tela = nova(f.largura + 2 * m, f.altura + 2 * m);
  const ctx = contexto(tela);
  ctx.translate(m, m);
  ctx.lineJoin = "round";
  ctx.lineCap = "round";
  const preencherETracar = () => {
    if (f.preenchimento && f.tipo !== "linha" && f.tipo !== "seta") { ctx.fillStyle = f.preenchimento; ctx.fill(); }
    if (traco) { ctx.strokeStyle = traco.cor; ctx.lineWidth = traco.largura; ctx.stroke(); }
  };
  ctx.beginPath();
  if (f.tipo === "retangulo") ctx.roundRect(0, 0, f.largura, f.altura, Math.min(f.raio, f.largura / 2, f.altura / 2));
  else if (f.tipo === "elipse") ctx.ellipse(f.largura / 2, f.altura / 2, f.largura / 2, f.altura / 2, 0, 0, Math.PI * 2);
  else if (f.tipo === "poligono") {
    (f.pontos ?? []).forEach(([x, y], i) => (i ? ctx.lineTo(x * f.largura, y * f.altura) : ctx.moveTo(x * f.largura, y * f.altura)));
    ctx.closePath();
  } else {
    ctx.moveTo(0, 0);
    ctx.lineTo(f.largura, f.altura);
  }
  preencherETracar();
  if (f.tipo === "seta" && traco) {
    const { comprimento, meia } = pontaDaSeta(traco.largura);
    const ang = Math.atan2(f.altura, f.largura);
    ctx.save();
    ctx.translate(f.largura, f.altura);
    ctx.rotate(ang);
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(-comprimento, meia);
    ctx.lineTo(-comprimento, -meia);
    ctx.closePath();
    ctx.fillStyle = traco.cor;
    ctx.fill();
    ctx.restore();
  }
  return { tela, origemX: -m, origemY: -m, largura: f.largura, altura: f.altura };
}

/** O σ máximo, em pixels, de um desfoque feito na cópia reduzida da foto. */
const SIGMA_REDUZIDO = 8;

function rasterDaFoto(c: Camada, fotos: Map<string, ImageBitmap>): Raster | null {
  const foto = fotos.get(c.asset ?? "");
  if (!foto) return null;
  const tela = nova(foto.width, foto.height);
  contexto(tela).drawImage(foto, 0, 0);
  return { tela, origemX: 0, origemY: 0, largura: foto.width, altura: foto.height };
}

/** O conteúdo da camada com os ajustes, no tamanho dela (antes da transformação). */
export function rasterDaCamada(c: Camada, fotos: Map<string, ImageBitmap>): Raster | null {
  const r = c.tipo === "foto" ? rasterDaFoto(c, fotos) : c.tipo === "texto" ? rasterDoTexto(c) : rasterDaForma(c);
  if (!r || ajustesNeutros(c.ajustes)) return r;
  // Um desfoque forte (o fundo desfocado da composição) já apaga os detalhes finos: a foto é
  // desfocada numa cópia reduzida, com σ de até 8 pixels, e volta ao tamanho com suavização, como no
  // Android e no Windows. Grão e nitidez precisam do tamanho real.
  const sigma = c.ajustes.desfoque / 2;
  if (c.tipo === "foto" && sigma > SIGMA_REDUZIDO && c.ajustes.granulacao === 0 && c.ajustes.nitidez === 0) {
    const s = SIGMA_REDUZIDO / sigma;
    const menor = nova(Math.max(1, Math.round(r.tela.width * s)), Math.max(1, Math.round(r.tela.height * s)));
    const cm = contexto(menor);
    cm.imageSmoothingQuality = "high";
    cm.drawImage(r.tela, 0, 0, menor.width, menor.height);
    const dados = cm.getImageData(0, 0, menor.width, menor.height);
    ajustarImagem(dados.data, dados.width, dados.height, { ...c.ajustes, desfoque: c.ajustes.desfoque * menor.width / r.tela.width }, sementeDaCamada(c.id));
    cm.putImageData(dados, 0, 0);
    const ctx = contexto(r.tela);
    ctx.clearRect(0, 0, r.tela.width, r.tela.height);
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(menor, 0, 0, r.tela.width, r.tela.height);
    return r;
  }
  const ctx = contexto(r.tela);
  const dados = ctx.getImageData(0, 0, r.tela.width, r.tela.height);
  ajustarImagem(dados.data, dados.width, dados.height, c.ajustes, sementeDaCamada(c.id));
  ctx.putImageData(dados, 0, 0);
  return r;
}

type Matriz = number[];
const multiplicar = (a: Matriz, b: Matriz): Matriz => [
  a[0] * b[0] + a[1] * b[3] + a[2] * b[6], a[0] * b[1] + a[1] * b[4] + a[2] * b[7], a[0] * b[2] + a[1] * b[5] + a[2] * b[8],
  a[3] * b[0] + a[4] * b[3] + a[5] * b[6], a[3] * b[1] + a[4] * b[4] + a[5] * b[7], a[3] * b[2] + a[4] * b[5] + a[5] * b[8],
  a[6] * b[0] + a[7] * b[3] + a[8] * b[6], a[6] * b[1] + a[7] * b[4] + a[8] * b[7], a[6] * b[2] + a[7] * b[5] + a[8] * b[8],
];

/** Pixel do raster → tela (3×3 por linhas): translação · rotação · escala · perspectiva · origem. */
export function matrizDaCamada(c: Camada, r: Raster): Matriz {
  const rad = (c.angulo * Math.PI) / 180;
  const cos = Math.cos(rad) * c.escala;
  const sen = Math.sin(rad) * c.escala;
  const afim = [cos, -sen, c.x, sen, cos, c.y, 0, 0, 1];
  const persp = c.perspectiva ? homografia(r.largura, r.altura, cantosDaPerspectiva(r.largura, r.altura, c.perspectiva)) : [1, 0, 0, 0, 1, 0, 0, 0, 1];
  return multiplicar(multiplicar(afim, persp), [1, 0, r.origemX, 0, 1, r.origemY, 0, 0, 1]);
}

function inverter(m: Matriz): Matriz {
  const [a, b, c, d, e, f, g, h, i] = m;
  const A = e * i - f * h;
  const B = -(d * i - f * g);
  const C = d * h - e * g;
  const det = a * A + b * B + c * C || 1e-12;
  return [A / det, -(b * i - c * h) / det, (b * f - c * e) / det, B / det, (a * i - c * g) / det, -(a * f - c * d) / det, C / det, -(a * h - b * g) / det, (a * e - b * d) / det];
}

/** Desenha o raster pela homografia (o Canvas 2D só faz afim): inversa por pixel, bilinear. */
function desenharEmPerspectiva(destino: Contexto, largura: number, altura: number, r: Raster, m: Matriz) {
  const fonte = contexto(r.tela).getImageData(0, 0, r.tela.width, r.tela.height);
  const cantos = [[0, 0], [r.tela.width, 0], [r.tela.width, r.tela.height], [0, r.tela.height]].map(([x, y]) => {
    const w = m[6] * x + m[7] * y + m[8];
    return [(m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w];
  });
  const x0 = Math.max(0, Math.floor(Math.min(...cantos.map((p) => p[0]))));
  const y0 = Math.max(0, Math.floor(Math.min(...cantos.map((p) => p[1]))));
  const x1 = Math.min(largura, Math.ceil(Math.max(...cantos.map((p) => p[0]))));
  const y1 = Math.min(altura, Math.ceil(Math.max(...cantos.map((p) => p[1]))));
  if (x1 <= x0 || y1 <= y0) return;
  const inv = inverter(m);
  const saida = destino.createImageData(x1 - x0, y1 - y0);
  const fw = fonte.width;
  const fh = fonte.height;
  const fd = fonte.data;
  for (let y = y0; y < y1; y += 1) {
    for (let x = x0; x < x1; x += 1) {
      const px = x + 0.5;
      const py = y + 0.5;
      const w = inv[6] * px + inv[7] * py + inv[8];
      const u = (inv[0] * px + inv[1] * py + inv[2]) / w - 0.5;
      const v = (inv[3] * px + inv[4] * py + inv[5]) / w - 0.5;
      if (u < -1 || v < -1 || u > fw || v > fh) continue;
      const iu = Math.floor(u);
      const iv = Math.floor(v);
      const fu = u - iu;
      const fv = v - iv;
      const o = ((y - y0) * (x1 - x0) + (x - x0)) * 4;
      // Bilinear em alfa pré-multiplicado (sem franja escura na borda), fora do raster = transparente.
      let r = 0; let g = 0; let b = 0; let a = 0;
      const somar = (xx: number, yy: number, peso: number) => {
        if (peso === 0 || xx < 0 || yy < 0 || xx >= fw || yy >= fh) return;
        const p = (yy * fw + xx) * 4;
        const al = (fd[p + 3] / 255) * peso;
        r += fd[p] * al; g += fd[p + 1] * al; b += fd[p + 2] * al; a += al;
      };
      somar(iu, iv, (1 - fu) * (1 - fv));
      somar(iu + 1, iv, fu * (1 - fv));
      somar(iu, iv + 1, (1 - fu) * fv);
      somar(iu + 1, iv + 1, fu * fv);
      if (a <= 0) continue;
      saida.data[o] = r / a; saida.data[o + 1] = g / a; saida.data[o + 2] = b / a; saida.data[o + 3] = a * 255;
    }
  }
  const temporaria = nova(x1 - x0, y1 - y0);
  contexto(temporaria).putImageData(saida, 0, 0);
  destino.drawImage(temporaria, x0, y0);
}

/** A máscara (cobertura 0–255 no alfa) no tamanho da tela. */
export function telaDaMascara(m: Mascara, largura: number, altura: number): Tela {
  const tela = nova(largura, altura);
  const ctx = contexto(tela);
  if (m.tipo === "pincel") {
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, largura, altura);
    for (const t of m.tracos) {
      ctx.globalCompositeOperation = t.apagar ? "destination-out" : "source-over";
      const passo = Math.max(1, t.raio * 0.25);
      const pingo = (x: number, y: number) => {
        const g = ctx.createRadialGradient(x, y, t.raio * t.dureza, x, y, t.raio);
        g.addColorStop(0, "rgba(255,255,255,1)");
        g.addColorStop(1, "rgba(255,255,255,0)");
        ctx.fillStyle = g;
        ctx.beginPath();
        ctx.arc(x, y, t.raio, 0, Math.PI * 2);
        ctx.fill();
      };
      t.pontos.forEach(([x, y], i) => {
        if (i === 0) { pingo(x, y); return; }
        const [ax, ay] = t.pontos[i - 1];
        const passos = Math.max(1, Math.ceil(Math.hypot(x - ax, y - ay) / passo));
        for (let s = 1; s <= passos; s += 1) pingo(ax + ((x - ax) * s) / passos, ay + ((y - ay) * s) / passos);
      });
    }
    if (m.invertida) {
      ctx.globalCompositeOperation = "xor";
      ctx.fillStyle = "#fff";
      ctx.fillRect(0, 0, largura, altura);
    }
    return tela;
  }
  const dados = ctx.createImageData(largura, altura);
  for (let y = 0; y < altura; y += 1) {
    for (let x = 0; x < largura; x += 1) {
      const o = (y * largura + x) * 4;
      dados.data[o] = dados.data[o + 1] = dados.data[o + 2] = 255;
      dados.data[o + 3] = Math.floor(coberturaDoGradiente(m, x + 0.5, y + 0.5) * 255 + 0.5);
    }
  }
  ctx.putImageData(dados, 0, 0);
  return tela;
}

/** A camada já posta na tela (transformada e com a máscara), antes da opacidade e da mistura. */
function camadaNaTela(c: Camada, fotos: Map<string, ImageBitmap>, largura: number, altura: number): Tela | null {
  const r = rasterDaCamada(c, fotos);
  if (!r) return null;
  const tela = nova(largura, altura);
  const ctx = contexto(tela);
  const m = matrizDaCamada(c, r);
  if (c.perspectiva) desenharEmPerspectiva(ctx, largura, altura, r, m);
  else {
    ctx.setTransform(m[0], m[3], m[1], m[4], m[2], m[5]);
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(r.tela, 0, 0);
    ctx.setTransform(1, 0, 0, 1, 0, 0);
  }
  if (c.mascara) {
    ctx.globalCompositeOperation = "destination-in";
    ctx.drawImage(telaDaMascara(c.mascara, largura, altura), 0, 0);
    ctx.globalCompositeOperation = "source-over";
  }
  return tela;
}

/**
 * Guarda as camadas já postas na tela: mexer numa camada só refaz aquela. A chave é o JSON da
 * camada (o que define o pixel), mais o tamanho da tela.
 */
export class Compositor {
  private cache = new Map<string, { chave: string; tela: Tela | null }>();

  renderizar(doc: Documento, fotos: Map<string, ImageBitmap>, destino: Tela) {
    const { width: largura, height: altura } = doc.canvas;
    if (destino.width !== largura) destino.width = largura;
    if (destino.height !== altura) destino.height = altura;
    const ctx = contexto(destino);
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = "source-over";
    ctx.clearRect(0, 0, largura, altura);
    if (doc.canvas.fundo) { ctx.fillStyle = doc.canvas.fundo; ctx.fillRect(0, 0, largura, altura); }
    const vivas = new Set<string>();
    let base: Tela | null = null;
    for (const c of doc.layers) {
      vivas.add(c.id);
      const chave = `${largura}x${altura}:${JSON.stringify({ ...c, nome: "", visivel: true, bloqueada: false, opacidade: 1, mistura: "", recorte: false })}`;
      let item = this.cache.get(c.id);
      if (!item || item.chave !== chave) {
        item = { chave, tela: camadaNaTela(c, fotos, largura, altura) };
        this.cache.set(c.id, item);
      }
      let tela = item.tela;
      if (!c.recorte) base = tela;
      if (!c.visivel || !tela) continue;
      if (c.recorte) {
        // Recorte: só aparece onde a camada de base (a primeira abaixo sem recorte) tem alfa.
        const recortada = nova(largura, altura);
        const r = contexto(recortada);
        r.drawImage(tela, 0, 0);
        r.globalCompositeOperation = "destination-in";
        if (base) r.drawImage(base, 0, 0);
        else r.clearRect(0, 0, largura, altura);
        tela = recortada;
      }
      ctx.globalAlpha = c.opacidade;
      ctx.globalCompositeOperation = c.mistura === "normal" ? "source-over" : c.mistura;
      ctx.drawImage(tela, 0, 0);
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = "source-over";
    for (const id of [...this.cache.keys()]) if (!vivas.has(id)) this.cache.delete(id);
  }

  limpar() {
    this.cache.clear();
  }
}

/** Os 4 cantos da caixa da camada na tela (para as alças de seleção). */
export function cantosNaTela(c: Camada, r: Raster): [number, number][] {
  const persp = c.perspectiva ? cantosDaPerspectiva(r.largura, r.altura, c.perspectiva) : [[0, 0], [r.largura, 0], [r.largura, r.altura], [0, r.altura]];
  const rad = (c.angulo * Math.PI) / 180;
  return persp.map(([x, y]) => [c.x + (Math.cos(rad) * x - Math.sin(rad) * y) * c.escala, c.y + (Math.sin(rad) * x + Math.cos(rad) * y) * c.escala]);
}
