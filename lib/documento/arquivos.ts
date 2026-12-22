import { strFromU8, strToU8, unzipSync, zipSync } from "fflate";

import {
  FONTES, PARTE_DO_EDITOR, deTexto, documentoNovo, normalizarTrechos, paraDocx, paraHtml, proximoId, validarDocumento,
} from "@/packages/converter-core/documento-editor.mjs";

import type { Bloco, Documento, Paragrafo, Trecho } from "./modelo";

/**
 * Abrir e gravar os arquivos do editor de documentos. O mesmo código roda no site e nos apps
 * (que carregam o editor numa WebView local): .sltdoc é o projeto completo; o DOCX gravado aqui
 * leva o projeto junto (slt/documento.json) e reabre com tudo; DOCX de outros programas,
 * TXT e Markdown viram parágrafos, títulos, listas, tabelas e imagens.
 */

export const EXTENSOES_ABERTAS = [".sltdoc", ".docx", ".txt", ".md", ".markdown", ".json"];
const MAXIMO = 64 * 1024 * 1024;

export function base64DeBytes(bytes: Uint8Array): string {
  let binario = "";
  for (let i = 0; i < bytes.length; i += 0x8000) binario += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(binario);
}

export function bytesDeBase64(texto: string): Uint8Array {
  const binario = atob(texto);
  const bytes = new Uint8Array(binario.length);
  for (let i = 0; i < binario.length; i += 1) bytes[i] = binario.charCodeAt(i);
  return bytes;
}

const extensao = (nome: string) => nome.slice(nome.lastIndexOf(".")).toLowerCase();
const tituloDoNome = (nome: string) => nome.replace(/\.[^.]+$/, "").slice(0, 200) || "Documento sem título";

/**
 * Abre um arquivo. `textoExtraido` é o texto que o leitor de documentos do app já tirou de um
 * formato que o editor não lê sozinho (ODT, RTF, EPUB, PDF...).
 */
export function abrirDocumento(nome: string, bytes: Uint8Array, textoExtraido?: string): Documento {
  if (bytes.length > MAXIMO) throw new Error("O documento passa de 64 MiB.");
  const ext = extensao(nome);
  let doc: Documento;
  if (ext === ".sltdoc" || ext === ".json") {
    doc = validarDocumento(JSON.parse(new TextDecoder().decode(bytes))) as Documento;
  } else if (ext === ".docx") {
    doc = deDocx(bytes);
    if (doc.titulo === "Documento sem título") doc.titulo = tituloDoNome(nome);
  } else if (ext === ".txt" || ext === ".md" || ext === ".markdown") {
    doc = deMarkdown(new TextDecoder().decode(bytes));
    doc.titulo = tituloDoNome(nome);
  } else if (textoExtraido !== undefined) {
    doc = deTexto(textoExtraido) as Documento;
    doc.titulo = tituloDoNome(nome);
  } else {
    throw new Error("O editor abre .sltdoc, .docx, .txt e .md. Outros documentos abrem pelo SLT Player.");
  }
  return validarDocumento(doc) as Documento;
}

export function gravarSltdoc(doc: Documento): Uint8Array {
  return strToU8(JSON.stringify(doc));
}

export function gravarDocx(doc: Documento): Uint8Array {
  const { arquivos, imagens } = paraDocx(doc) as unknown as { arquivos: Record<string, string>; imagens: { caminho: string; midia: string }[] };
  const zip: Record<string, Uint8Array> = {};
  for (const [caminho, texto] of Object.entries(arquivos)) zip[caminho] = strToU8(texto);
  for (const { caminho, midia } of imagens) zip[caminho] = bytesDeBase64(doc.midias[midia].dados);
  zip[PARTE_DO_EDITOR] = strToU8(JSON.stringify(doc));
  return zipSync(zip, { level: 6 });
}

export function gravarHtml(doc: Documento): Uint8Array {
  return strToU8(paraHtml(doc));
}

// ---------------------------------------------------------------- Markdown e texto

/** Markdown simples: "#" títulos, "> " citação, listas, "---" divisor, **negrito**, *itálico* e ~~tachado~~. */
export function deMarkdown(texto: string): Documento {
  const doc = documentoNovo() as Documento;
  doc.blocos = [];
  const linhas = texto.replace(/\r\n?/g, "\n").split("\n");
  let tabela: string[][] | null = null;
  const fechar = () => {
    if (tabela) doc.blocos.push({ id: proximoId(doc), tipo: "tabela", celulas: tabela, cabecalho: true });
    tabela = null;
  };
  for (const crua of linhas) {
    const linha = crua.replace(/\s+$/u, "");
    if (/^\|.*\|$/.test(linha.trim())) {
      if (/^\|[\s:|-]+\|$/.test(linha.trim())) continue;
      (tabela ??= []).push(linha.trim().slice(1, -1).split("|").map((c) => c.trim()));
      continue;
    }
    if (linha.includes("\t") && linha.split("\t").length >= 2) {
      (tabela ??= []).push(linha.split("\t").map((c) => c.trim()));
      continue;
    }
    fechar();
    const limpa = linha.trim();
    if (!limpa) continue;
    if (/^(-{3,}|\*{3,}|_{3,})$/.test(limpa)) { doc.blocos.push({ id: proximoId(doc), tipo: "divisor" }); continue; }
    const p: Paragrafo = { id: proximoId(doc), tipo: "paragrafo", estilo: "normal", alinhamento: "esquerda", lista: null, nivel: 0, trechos: [] };
    let conteudo = limpa;
    const titulo = /^(#{1,3})\s+(.*)$/.exec(limpa);
    const citacao = /^>\s?(.*)$/.exec(limpa);
    const marcador = /^[•\-*·▪◦+]\s+(.*)$/u.exec(limpa);
    const numero = /^\d{1,3}[.)]\s+(.*)$/.exec(limpa);
    const recuo = Math.min(4, Math.floor((linha.length - linha.trimStart().length) / 2));
    if (titulo) { p.estilo = (`titulo${titulo[1].length}`) as Paragrafo["estilo"]; conteudo = titulo[2]; }
    else if (citacao) { p.estilo = "citacao"; conteudo = citacao[1]; }
    else if (marcador) { p.lista = "marcadores"; p.nivel = recuo; conteudo = marcador[1]; }
    else if (numero) { p.lista = "numerada"; p.nivel = recuo; conteudo = numero[1]; }
    p.trechos = trechosDoMarkdown(conteudo);
    doc.blocos.push(p);
  }
  fechar();
  if (doc.blocos.length === 0) doc.blocos = (documentoNovo() as Documento).blocos;
  return doc;
}

function trechosDoMarkdown(texto: string): Trecho[] {
  const saida: Trecho[] = [];
  const padrao = /(\*\*[^*]+\*\*|__[^_]+__|~~[^~]+~~|\*[^*]+\*|_[^_]+_)/g;
  let ultimo = 0;
  for (const m of texto.matchAll(padrao)) {
    if (m.index! > ultimo) saida.push({ texto: texto.slice(ultimo, m.index) });
    const s = m[0];
    if (s.startsWith("**") || s.startsWith("__")) saida.push({ texto: s.slice(2, -2), negrito: true });
    else if (s.startsWith("~~")) saida.push({ texto: s.slice(2, -2), tachado: true });
    else saida.push({ texto: s.slice(1, -1), italico: true });
    ultimo = m.index! + s.length;
  }
  if (ultimo < texto.length) saida.push({ texto: texto.slice(ultimo) });
  return normalizarTrechos(saida) as Trecho[];
}

// ---------------------------------------------------------------- DOCX

const W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
const R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const A = "http://schemas.openxmlformats.org/drawingml/2006/main";
const WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing";
const TIPO_DA_IMAGEM: Record<string, string> = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif" };

function deDocx(bytes: Uint8Array): Documento {
  let partes: Record<string, Uint8Array>;
  try { partes = unzipSync(bytes); } catch { throw new Error("Este .docx está corrompido ou não é um documento do Word."); }
  const proprio = partes[PARTE_DO_EDITOR];
  if (proprio) return validarDocumento(JSON.parse(strFromU8(proprio))) as Documento;
  const corpo = partes["word/document.xml"];
  if (!corpo) throw new Error("Este .docx não tem o texto do documento.");
  const xml = new DOMParser().parseFromString(strFromU8(corpo), "application/xml");
  const rels = new Map<string, string>();
  const relsXml = partes["word/_rels/document.xml.rels"];
  if (relsXml) {
    for (const r of Array.from(new DOMParser().parseFromString(strFromU8(relsXml), "application/xml").getElementsByTagName("Relationship"))) {
      rels.set(r.getAttribute("Id") ?? "", r.getAttribute("Target") ?? "");
    }
  }
  const doc = documentoNovo() as Documento;
  doc.blocos = [];
  const titulo = partes["docProps/core.xml"] && /<dc:title>([^<]{1,200})<\/dc:title>/.exec(strFromU8(partes["docProps/core.xml"]));
  if (titulo) doc.titulo = titulo[1];
  const body = xml.getElementsByTagNameNS(W, "body")[0];
  if (!body) throw new Error("Este .docx não tem o texto do documento.");
  let imagens = 0;
  for (const no of Array.from(body.children)) {
    if (no.localName === "p") {
      for (const bloco of paragrafoDoDocx(no, doc, partes, rels, () => imagens++)) doc.blocos.push(bloco);
    } else if (no.localName === "tbl") {
      const celulas = Array.from(no.getElementsByTagNameNS(W, "tr")).slice(0, 200).map((tr) =>
        Array.from(tr.getElementsByTagNameNS(W, "tc")).slice(0, 30).map((tc) =>
          Array.from(tc.getElementsByTagNameNS(W, "p")).map((p) => textoDoNo(p)).join("\n")));
      if (celulas.length) doc.blocos.push({ id: "", tipo: "tabela", celulas, cabecalho: true });
    }
  }
  if (doc.blocos.length === 0) doc.blocos = (documentoNovo() as Documento).blocos;
  return doc;
}

function textoDoNo(p: Element): string {
  let texto = "";
  for (const el of Array.from(p.getElementsByTagNameNS(W, "*"))) {
    if (el.localName === "t") texto += el.textContent ?? "";
    else if (el.localName === "tab") texto += "\t";
    else if (el.localName === "br") texto += "\n";
  }
  return texto;
}

function filho(el: Element | null | undefined, nome: string): Element | undefined {
  if (!el) return undefined;
  for (const c of Array.from(el.children)) if (c.localName === nome) return c;
  return undefined;
}
const val = (el: Element | undefined) => el?.getAttributeNS(W, "val") ?? el?.getAttribute("w:val") ?? null;

function paragrafoDoDocx(p: Element, doc: Documento, partes: Record<string, Uint8Array>, rels: Map<string, string>, contar: () => number): Bloco[] {
  const pPr = filho(p, "pPr");
  const estiloId = (val(filho(pPr, "pStyle")) ?? "").toLowerCase();
  const estilo: Paragrafo["estilo"] = /^(heading1|titulo1|title|ttulo1)$/.test(estiloId) ? "titulo1"
    : /^(heading2|titulo2|subtitle|ttulo2)$/.test(estiloId) ? "titulo2"
    : /^(heading[3-9]|titulo[3-9]|ttulo[3-9])$/.test(estiloId) ? "titulo3"
    : /quote|citacao|cita/.test(estiloId) ? "citacao" : "normal";
  const jc = val(filho(pPr, "jc"));
  const alinhamento: Paragrafo["alinhamento"] = jc === "center" ? "centro" : jc === "right" || jc === "end" ? "direita" : jc === "both" || jc === "distribute" ? "justificado" : "esquerda";
  const numPr = filho(pPr, "numPr");
  const nivel = Math.min(4, Number(val(filho(numPr, "ilvl")) ?? 0) || 0);
  const numId = val(filho(numPr, "numId"));
  const lista: Paragrafo["lista"] = numId && numId !== "0" ? (/list ?bullet|marcador/i.test(estiloId) ? "marcadores" : "numerada") : null;
  const trechos: Trecho[] = [];
  const extras: Bloco[] = [];
  for (const r of Array.from(p.getElementsByTagNameNS(W, "r"))) {
    const rPr = filho(r, "rPr");
    const formato: Partial<Trecho> = {};
    const liga = (nome: string) => { const el = filho(rPr, nome); return !!el && !/^(0|false|none)$/.test(val(el) ?? ""); };
    if (liga("b")) formato.negrito = true;
    if (liga("i")) formato.italico = true;
    if (filho(rPr, "u") && val(filho(rPr, "u")) !== "none") formato.sublinhado = true;
    if (liga("strike")) formato.tachado = true;
    const cor = val(filho(rPr, "color"));
    if (cor && /^[0-9A-Fa-f]{6}$/.test(cor) && cor !== "000000") formato.cor = `#${cor.toUpperCase()}`;
    const sz = Number(val(filho(rPr, "sz")));
    if (sz > 0) formato.tamanho = Math.round(sz) / 2;
    const fonte = filho(rPr, "rFonts")?.getAttributeNS(W, "ascii");
    if (fonte && FONTES.includes(fonte)) formato.fonte = fonte;
    let texto = "";
    for (const c of Array.from(r.children)) {
      if (c.localName === "t") texto += c.textContent ?? "";
      else if (c.localName === "tab") texto += "\t";
      else if (c.localName === "br" && c.getAttributeNS(W, "type") !== "page") texto += "\n";
      else if (c.localName === "drawing" && contar() < 200) {
        const blip = c.getElementsByTagNameNS(A, "blip")[0];
        const alvo = rels.get(blip?.getAttributeNS(R, "embed") ?? "");
        const dados = alvo ? partes[`word/${alvo.replace(/^\.?\//, "")}`] : undefined;
        const tipo = TIPO_DA_IMAGEM[(alvo ?? "").split(".").pop()?.toLowerCase() ?? ""];
        if (dados && tipo) {
          const ext = c.getElementsByTagNameNS(WP, "extent")[0];
          const largura = Math.min(400, Math.max(5, Number(ext?.getAttribute("cx") ?? 0) / 36000 || 100));
          const altura = Math.min(400, Math.max(5, Number(ext?.getAttribute("cy") ?? 0) / 36000 || 60));
          const midia = `m${Object.keys(doc.midias).length + 1}`;
          doc.midias[midia] = { tipo, dados: base64DeBytes(dados) };
          extras.push({ id: "", tipo: "imagem", midia, largura, altura, alinhamento: "centro", legenda: "" });
        }
      }
    }
    if (texto) trechos.push({ texto, ...formato });
  }
  // Sem id: o validarDocumento dá a cada bloco um id novo e único.
  const saida: Bloco[] = [];
  const normal = normalizarTrechos(trechos) as Trecho[];
  if (normal.length || extras.length === 0) saida.push({ id: "", tipo: "paragrafo", estilo, alinhamento, lista, nivel: lista ? nivel : 0, trechos: normal });
  saida.push(...extras);
  if (Array.from(p.getElementsByTagNameNS(W, "br")).some((b) => b.getAttributeNS(W, "type") === "page")) saida.push({ id: "", tipo: "quebra" });
  return saida;
}
