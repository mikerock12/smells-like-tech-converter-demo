import { strFromU8, strToU8, unzipSync, zipSync, type Zippable } from "fflate";

import { camadaNova, conferirDocumento as conferirPelaRegra, migrar, type Camada, type Documento, type TipoDeCamada } from "@/packages/converter-core/imagem-documento.mjs";

export type { Camada, Documento };

/**
 * O projeto `.sltimage` (ZIP sem compressão): mimetype, manifest.json (o documento versão 2,
 * conferido por imagem-documento.mjs) e as fotos em assets/<sha256>. Um projeto versão 1 abre
 * migrado; salvar grava a versão 2. O Windows e o Android leem e gravam o mesmo arquivo.
 */

const MIME = "application/vnd.smellsliketech.image-project+zip";
const LIMITE = 128 * 1024 * 1024;

export function camada(tipo: TipoDeCamada, nome: string): Camada {
  return camadaNova(tipo, nome, crypto.randomUUID());
}

export function conferirDocumento(doc: Documento) {
  conferirPelaRegra(doc);
}

export function documentoNovo(titulo: string, largura: number, altura: number): Documento {
  return { schemaVersion: 2, documentId: crypto.randomUUID(), title: titulo,
    canvas: { width: largura, height: altura, colorSpace: "sRGB", pixelFormat: "RGBA8", fundo: null }, layers: [] };
}

/** Recorta a tela pelas margens: as camadas andam junto (as máscaras por gradiente também). */
export function recortar(doc: Documento, esquerda: number, topo: number, direita: number, base: number): Documento {
  const width = doc.canvas.width - esquerda - direita;
  const height = doc.canvas.height - topo - base;
  if (![esquerda, topo, direita, base].every((n) => Number.isInteger(n) && n >= 0) || width < 1 || height < 1)
    throw new Error("As margens devem deixar pelo menos um pixel de largura e altura.");
  const novo: Documento = { ...doc, canvas: { ...doc.canvas, width, height },
    layers: doc.layers.map((c) => ({ ...c, x: c.x - esquerda, y: c.y - topo, mascara: moverMascara(c.mascara, -esquerda, -topo) })) };
  conferirDocumento(novo);
  return novo;
}

function moverMascara(m: Camada["mascara"], dx: number, dy: number): Camada["mascara"] {
  if (!m) return m;
  if (m.tipo === "linear") return { ...m, x0: m.x0 + dx, y0: m.y0 + dy, x1: m.x1 + dx, y1: m.y1 + dy };
  if (m.tipo === "radial") return { ...m, cx: m.cx + dx, cy: m.cy + dy };
  return { ...m, tracos: m.tracos.map((t) => ({ ...t, pontos: t.pontos.map(([x, y]) => [x + dx, y + dy] as [number, number]) })) };
}

/**
 * Gira a tela inteira 90° (horário) ou 180°: cada camada gira em torno do centro da tela e a
 * tela troca largura e altura quando preciso.
 */
export function girarTela(doc: Documento, graus: 90 | 180 | 270): Documento {
  const { width: w, height: h } = doc.canvas;
  const troca = graus !== 180;
  const nw = troca ? h : w;
  const nh = troca ? w : h;
  const girar = (x: number, y: number): [number, number] =>
    graus === 90 ? [h - y, x] : graus === 180 ? [w - x, h - y] : [y, w - x];
  const novo: Documento = { ...doc, canvas: { ...doc.canvas, width: nw, height: nh },
    layers: doc.layers.map((c) => {
      const [x, y] = girar(c.x, c.y);
      let angulo = c.angulo + graus;
      if (angulo > 360) angulo -= 360;
      const m = c.mascara;
      let mascara: Camada["mascara"] = m;
      if (m?.tipo === "linear") {
        const [x0, y0] = girar(m.x0, m.y0);
        const [x1, y1] = girar(m.x1, m.y1);
        mascara = { ...m, x0, y0, x1, y1 };
      } else if (m?.tipo === "radial") {
        const [cx, cy] = girar(m.cx, m.cy);
        mascara = { ...m, cx, cy, rx: troca ? m.ry : m.rx, ry: troca ? m.rx : m.ry };
      } else if (m?.tipo === "pincel") {
        mascara = { ...m, tracos: m.tracos.map((t) => ({ ...t, pontos: t.pontos.map(([px, py]) => girar(px, py)) })) };
      }
      return { ...c, x, y, angulo, mascara };
    }) };
  conferirDocumento(novo);
  return novo;
}

export async function hash(bytes: Uint8Array<ArrayBuffer>) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

export async function salvar(doc: Documento, fontes: Map<string, Blob>) {
  conferirDocumento(doc);
  const zip: Zippable = { mimetype: strToU8(MIME), "manifest.json": strToU8(JSON.stringify(doc)) };
  let total = 0;
  for (const id of new Set(doc.layers.map((c) => c.asset).filter((a): a is string => !!a))) {
    const fonte = fontes.get(id);
    if (!fonte || (total += fonte.size) > LIMITE - 1024 ** 2) throw new Error("Os arquivos do projeto excedem o limite ou estão incompletos.");
    zip["assets/" + id] = new Uint8Array(await fonte.arrayBuffer());
  }
  const pacote = zipSync(zip, { level: 0 });
  return new Blob([pacote as Uint8Array<ArrayBuffer>], { type: MIME });
}

export async function abrir(arquivo: Blob) {
  if (arquivo.size > LIMITE) throw new Error("O limite por projeto é de 128 MiB.");
  const nomes = new Set<string>();
  let total = 0;
  const zip = unzipSync(new Uint8Array(await arquivo.arrayBuffer()), { filter: (f) => {
    total += f.originalSize;
    if (nomes.has(f.name) || nomes.size >= 66 || total > LIMITE || f.compression !== 0 ||
        f.size !== f.originalSize || !/^(mimetype|manifest\.json|assets\/[a-f0-9]{64})$/.test(f.name) ||
        (f.name.startsWith("assets/") && f.size > 64 * 1024 ** 2) ||
        (f.name === "manifest.json" && f.size > 2 * 1024 ** 2) || (f.name === "mimetype" && f.size !== MIME.length)) {
      throw new Error("Estrutura inválida no projeto de imagem.");
    }
    nomes.add(f.name);
    return true;
  } });
  if (!zip.mimetype || strFromU8(zip.mimetype) !== MIME || !zip["manifest.json"]) throw new Error("Arquivo .sltimage inválido.");
  const doc = migrar(JSON.parse(strFromU8(zip["manifest.json"])));
  conferirDocumento(doc);
  const fontes = new Map<string, Blob>();
  for (const c of doc.layers) {
    if (!c.asset || fontes.has(c.asset)) continue;
    const bytes = zip["assets/" + c.asset] as Uint8Array<ArrayBuffer> | undefined;
    if (!bytes || await hash(bytes) !== c.asset) throw new Error("Uma imagem do projeto está ausente ou corrompida.");
    fontes.set(c.asset, new Blob([bytes]));
  }
  return { doc, fontes };
}
