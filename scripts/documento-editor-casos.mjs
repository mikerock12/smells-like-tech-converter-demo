#!/usr/bin/env node
// Gera packages/converter-core/documento-editor-casos.json a partir de documento-editor.mjs.
// O DocumentoEditavelTest (Kotlin) e o EditableDocumentTests (C#) leem os mesmos casos.
//   node scripts/documento-editor-casos.mjs            grava
//   node scripts/documento-editor-casos.mjs --conferir  só confere
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import * as editor from "../packages/converter-core/documento-editor.mjs";

const raiz = join(dirname(fileURLToPath(import.meta.url)), "..");
const destino = join(raiz, "packages/converter-core/documento-editor-casos.json");

// PNG de 1 × 1 px (vermelho) para o caso com imagem.
const PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC";

const completo = {
  formato: "slt.documento",
  versao: 1,
  titulo: "Relatório <trimestral> & \"metas\"",
  pagina: { tamanho: "Carta", orientacao: "paisagem", margens: { topo: 20, direita: 15.5, baixo: 20, esquerda: 15.5 } },
  estilo: { fonte: "Georgia", tamanho: 12, entrelinhas: 1.5 },
  cabecalho: { texto: "Smells Like Tech · \"Converter\"", alinhamento: "direita" },
  rodape: { texto: "Uso interno", alinhamento: "centro", numeroDePagina: true },
  midias: { "m1": { tipo: "image/png", dados: PNG }, "mx": { tipo: "image/webp", dados: PNG } },
  blocos: [
    { id: "b1", tipo: "paragrafo", estilo: "titulo1", alinhamento: "centro", trechos: [{ texto: "Resultados de 2026" }] },
    { id: "b2", tipo: "paragrafo", estilo: "normal", alinhamento: "justificado", trechos: [
      { texto: "Texto " }, { texto: "negrito", negrito: true }, { texto: ", " }, { texto: "itálico", italico: true },
      { texto: " e " }, { texto: "colorido", cor: "#d64545", realce: "#fff3a0", fonte: "Arial", tamanho: 14 },
      { texto: " com\nquebra e\ttab.", sublinhado: true, tachado: true },
    ] },
    { id: "b3", tipo: "paragrafo", estilo: "titulo2", trechos: [{ texto: "Metas" }] },
    { id: "b4", tipo: "paragrafo", lista: "marcadores", nivel: 0, trechos: [{ texto: "Primeira" }] },
    { id: "b5", tipo: "paragrafo", lista: "marcadores", nivel: 1, trechos: [{ texto: "Sub" }] },
    { id: "b6", tipo: "paragrafo", lista: "numerada", nivel: 0, trechos: [{ texto: "Um" }] },
    { id: "b7", tipo: "paragrafo", lista: "numerada", nivel: 0, trechos: [{ texto: "Dois" }] },
    { id: "b8", tipo: "paragrafo", estilo: "citacao", trechos: [{ texto: "Citação" }] },
    { id: "b9", tipo: "paragrafo", lista: "numerada", nivel: 0, trechos: [{ texto: "Outra lista" }] },
    { id: "b10", tipo: "imagem", midia: "m1", largura: 40, altura: 40, alinhamento: "direita", legenda: "Figura 1" },
    { id: "b11", tipo: "imagem", midia: "mx", largura: 40, altura: 40 },
    { id: "b12", tipo: "tabela", celulas: [["Mês", "Valor"], ["Jan", "10"], ["Fev"]], cabecalho: true },
    { id: "b13", tipo: "forma", forma: "estrela", largura: 30, altura: 30, preenchimento: "#f28c28", contorno: "#1f2937", espessura: 1.5 },
    { id: "b14", tipo: "forma", forma: "seta", largura: 50, altura: 12, preenchimento: null, contorno: "#3d8bff", espessura: 2, alinhamento: "esquerda" },
    { id: "b15", tipo: "forma", forma: "linha", largura: 120, altura: 0.5, contorno: "#000000", espessura: 1 },
    { id: "b16", tipo: "quebra" },
    { id: "b17", tipo: "grafico", grafico: "colunas", titulo: "Vendas", rotulos: ["Jan", "Fev", "Mar"], series: [{ nome: "Loja", valores: [12, 7.5, 18] }, { nome: "Site", valores: [5, 9, 14] }], largura: 150, altura: 90 },
    { id: "b18", tipo: "grafico", grafico: "pizza", titulo: "", rotulos: ["A", "B", "C"], series: [{ nome: "Parte", valores: [50, 30, 20] }], largura: 80, altura: 80 },
    { id: "b19", tipo: "grafico", grafico: "linhas", titulo: "Saldo", rotulos: ["S1", "S2", "S3", "S4"], series: [{ nome: "Saldo", valores: [-4, 2, 6.25, 3] }], largura: 120, altura: 70 },
    { id: "b20", tipo: "grafico", grafico: "barras", titulo: "Horas", rotulos: ["Seg", "Ter"], series: [{ nome: "Horas", valores: [3, 8] }], largura: 100, altura: 50 },
    { id: "b21", tipo: "divisor" },
    { tipo: "paragrafo", trechos: [{ texto: "Sem id" }] },
    { id: "b2", tipo: "paragrafo", trechos: [{ texto: "Id repetido" }] },
    { id: "b30", tipo: "desconhecido" },
  ],
};

const minimo = { formato: "slt.documento", versao: 1, blocos: [] };

const documentos = [];
for (const [nome, entrada] of [["completo", completo], ["minimo", minimo]]) {
  const doc = editor.validarDocumento(entrada);
  const docx = editor.paraDocx(doc);
  documentos.push({ nome, entrada, documento: doc, numeracao: editor.numeracao(doc.blocos), html: editor.paraHtml(doc), docx });
}

const importacao = [
  "Título\n\n• a\n- b\n* c\n1. um\n2) dois\nNome\tIdade\nAna\t30\n  \nFim   ",
  "",
  "Uma linha só",
].map((texto) => ({ texto, documento: editor.deTexto(texto) }));

// Edição dos trechos: uma sequência de passos sobre o mesmo parágrafo.
const passos = [
  { op: "editar", texto: "Olá mundo" },
  { op: "formatar", inicio: 0, fim: 3, mudanca: { negrito: true } },
  { op: "editar", texto: "Olá, mundo" },
  { op: "editar", texto: "Olá, mundo!" },
  { op: "formatar", inicio: 5, fim: 10, mudanca: { cor: "#3D8BFF", tamanho: 18 } },
  { op: "formatar", inicio: 1, fim: 7, mudanca: { negrito: null, italico: true } },
  { op: "editar", texto: "Oi, mundo!" },
  { op: "editar", texto: "Oi, novo mundo!" },
  { op: "editar", texto: "Xi, novo mundo!" },
  { op: "editar", texto: "" },
  { op: "editar", texto: "recomeço" },
];
let trechos = [];
const edicao = passos.map((passo) => {
  trechos = passo.op === "editar"
    ? editor.aplicarEdicao(trechos, passo.texto)
    : editor.formatarIntervalo(trechos, passo.inicio, passo.fim, passo.mudanca);
  const total = editor.textoDosTrechos(trechos).length;
  return { ...passo, trechos, formato: editor.formatoDoIntervalo(trechos, 0, Math.min(total, 4)), formatoNoCursor: editor.formatoDoIntervalo(trechos, total, total) };
});

const formas = editor.FORMAS.map((forma) => ({ forma, largura: 40, altura: 25, primitivas: editor.geometriaDaForma(forma, 40, 25) }));
const numeros = [0, 1, -1, 0.5, 1.005, 2.345, 12.3456, -0.004, 1e6, 7.1, 0.07, 99.995].map((valor) => ({ valor, texto: editor.num(valor), legivel: editor.numeroLegivel(valor) }));
const escalas = [0, 0.3, 1, 7, 10, 12, 18, 99, 101, 2500].map((valor) => ({ valor, escala: editor.escalaRedonda(valor) }));

const json = JSON.stringify({ versao: 1, documentos, importacao, edicao, formas, numeros, escalas }, null, 2) + "\n";
if (process.argv.includes("--conferir")) {
  if (readFileSync(destino, "utf8").replace(/\r\n/g, "\n") !== json) {
    console.error("documento-editor-casos.json desatualizado: rode node scripts/documento-editor-casos.mjs");
    process.exit(1);
  }
  console.log("Casos do editor de documentos em dia.");
} else {
  writeFileSync(destino, json);
  console.log(`Casos do editor gravados (${documentos.length} documentos, ${edicao.length} passos de edição).`);
}
