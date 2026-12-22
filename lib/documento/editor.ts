import {
  ALINHAMENTOS, ESTILOS, FONTES, FORMAS, GRAFICOS, PAGINAS, aplicarEdicao, documentoNovo, fatiar, formatarIntervalo, formatoDoIntervalo,
  formatoNaPosicao, htmlDosTrechos, normalizarTrechos, numeracao, paraHtml, proximoId, svgDaForma, svgDoGrafico, tamanhoDaPagina,
  textoDosTrechos, validarDocumento,
} from "@/packages/converter-core/documento-editor.mjs";

import { abrirDocumento, base64DeBytes, gravarDocx, gravarHtml, gravarSltdoc } from "./arquivos";
import { CSS_DO_EDITOR } from "./estilo";
import type { Bloco, Documento, Formato, Forma, Grafico, Imagem, Paragrafo, Tabela, Trecho } from "./modelo";

/**
 * Editor de documentos do SLT Converter. Uma implementação só, sem framework, montada pelo site
 * (/editor/documento) e pelos apps para Windows (WebView2) e Android (WebView), que carregam uma
 * cópia local deste código: os três editam igual. O modelo é o slt.documento v1 do núcleo.
 */
export type ArquivoAberto = { nome: string; bytes: Uint8Array; texto?: string };

export type PonteDoEditor = {
  /** Grava um arquivo onde a pessoa escolher. */
  salvar(nome: string, tipo: string, bytes: Uint8Array): Promise<void> | void;
  /** Escolhe um documento para abrir; sem ela, o editor usa um campo de arquivo. */
  abrir?(): Promise<ArquivoAberto | null>;
  /** Imprime ou salva em PDF; sem ela, o editor imprime por um quadro escondido. */
  imprimir?(html: string, titulo: string): void;
  /** Avisa quando o documento passa a ter (ou deixa de ter) mudanças não salvas. */
  aoMudar?(sujo: boolean): void;
};

export type ControleDoEditor = {
  abrir(arquivo: ArquivoAberto): void;
  documento(): Documento;
  sujo(): boolean;
  desmontar(): void;
};

type Selecao = { id: string; inicio: number; fim: number };
const TAMANHOS = [8, 9, 10, 10.5, 11, 12, 14, 16, 18, 20, 24, 28, 32, 36, 40, 48, 60, 72];
const ROTULO_DO_ESTILO: Record<string, string> = { normal: "Texto normal", titulo1: "Título 1", titulo2: "Título 2", titulo3: "Título 3", citacao: "Citação" };
const TAG: Record<string, string> = { normal: "p", titulo1: "h1", titulo2: "h2", titulo3: "h3", citacao: "blockquote" };
const TAMANHO_DO_ESTILO: Record<string, number | null> = { normal: null, titulo1: 20, titulo2: 16, titulo3: 13, citacao: null };
const ALINHA_CSS: Record<string, string> = { esquerda: "left", centro: "center", direita: "right", justificado: "justify" };
const ROTULO_DA_FORMA: Record<string, string> = {
  retangulo: "Retângulo", "retangulo-arredondado": "Retângulo arredondado", elipse: "Elipse", triangulo: "Triângulo",
  losango: "Losango", seta: "Seta", estrela: "Estrela", linha: "Linha",
};
const ROTULO_DO_GRAFICO: Record<string, string> = { colunas: "Colunas", barras: "Barras", linhas: "Linhas", pizza: "Pizza" };
const MARCADORES = ["•", "◦", "▪", "•", "◦"];

function el<K extends keyof HTMLElementTagNameMap>(tag: K, props: Record<string, unknown> = {}, ...filhos: (Node | string | null | false | undefined)[]): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on") && typeof v === "function") e.addEventListener(k.slice(2).toLowerCase(), v as EventListener);
    else if (k === "class") e.className = String(v);
    else if (k === "style") e.setAttribute("style", String(v));
    else if (k in e && typeof v !== "string") (e as unknown as Record<string, unknown>)[k] = v;
    else e.setAttribute(k, v === true ? "" : String(v));
  }
  for (const f of filhos) if (f !== null && f !== undefined && f !== false) e.append(f);
  return e;
}

// ---------------------------------------------------------------- texto <-> elemento

/** O texto de um parágrafo editável: nós de texto e <br> (o último <br> é só o que dá altura à linha). */
function textoDoElemento(raiz: HTMLElement): string {
  let texto = "";
  let ultimoBr = false;
  const andar = (no: Node) => {
    if (no.nodeType === Node.TEXT_NODE) { texto += (no as Text).data; if ((no as Text).data) ultimoBr = false; return; }
    if (no.nodeName === "BR") { texto += "\n"; ultimoBr = true; return; }
    const bloco = no !== raiz && (no.nodeName === "DIV" || no.nodeName === "P");
    if (bloco && texto && !texto.endsWith("\n")) texto += "\n";
    for (const f of Array.from(no.childNodes)) andar(f);
  };
  andar(raiz);
  if (ultimoBr && texto.endsWith("\n")) texto = texto.slice(0, -1);
  return texto.replace(/\u00a0/g, " ").replace(/\u200b/g, "");
}

function htmlDoParagrafo(trechos: Trecho[]): string {
  const texto = textoDosTrechos(trechos);
  const html = htmlDosTrechos(trechos);
  if (!texto) return "<br>";
  return texto.endsWith("\n") ? `${html}<br>` : html;
}

function deslocamento(raiz: HTMLElement, alvo: Node, offset: number): number {
  let total = 0;
  let achou = false;
  const andar = (no: Node): void => {
    if (achou) return;
    if (no === alvo) {
      if (no.nodeType === Node.TEXT_NODE) { total += offset; achou = true; return; }
      const filhos = Array.from(no.childNodes);
      for (let i = 0; i < Math.min(offset, filhos.length); i += 1) total += comprimento(filhos[i]);
      achou = true;
      return;
    }
    if (no.nodeType === Node.TEXT_NODE) { total += (no as Text).data.length; return; }
    if (no.nodeName === "BR") { total += 1; return; }
    for (const f of Array.from(no.childNodes)) { andar(f); if (achou) return; }
  };
  andar(raiz);
  return total;
}

function comprimento(no: Node): number {
  if (no.nodeType === Node.TEXT_NODE) return (no as Text).data.length;
  if (no.nodeName === "BR") return 1;
  let n = 0;
  for (const f of Array.from(no.childNodes)) n += comprimento(f);
  return n;
}

function pontoNoTexto(raiz: HTMLElement, posicao: number): [Node, number] {
  let resta = posicao;
  let achado: [Node, number] | null = null;
  const andar = (no: Node): void => {
    if (achado) return;
    if (no.nodeType === Node.TEXT_NODE) {
      const t = no as Text;
      if (resta <= t.data.length) { achado = [t, resta]; return; }
      resta -= t.data.length;
      return;
    }
    if (no.nodeName === "BR") {
      if (resta === 0) { const pai = no.parentNode!; achado = [pai, Array.from(pai.childNodes).indexOf(no as ChildNode)]; return; }
      resta -= 1;
      if (resta === 0) { const pai = no.parentNode!; achado = [pai, Array.from(pai.childNodes).indexOf(no as ChildNode) + 1]; }
      return;
    }
    for (const f of Array.from(no.childNodes)) andar(f);
  };
  andar(raiz);
  return achado ?? [raiz, raiz.childNodes.length];
}

function selecionarNoElemento(raiz: HTMLElement, inicio: number, fim = inicio) {
  const sel = window.getSelection();
  if (!sel) return;
  const r = document.createRange();
  const [a, ao] = pontoNoTexto(raiz, inicio);
  const [b, bo] = pontoNoTexto(raiz, fim);
  r.setStart(a, ao);
  r.setEnd(b, bo);
  sel.removeAllRanges();
  sel.addRange(r);
}

// ---------------------------------------------------------------- editor

export function montarEditor(raiz: HTMLElement, opcoes: { ponte: PonteDoEditor; traduz?: (texto: string) => string; arquivo?: ArquivoAberto }): ControleDoEditor {
  const t = opcoes.traduz ?? ((s: string) => s);
  const ponte = opcoes.ponte;
  let doc = documentoNovo() as Documento;
  let nomeDoArquivo = "";
  let historico: string[] = [];
  let futuro: string[] = [];
  let ultimaDigitacao = { id: "", quando: 0 };
  let selecao: Selecao | null = null;
  let objeto: string | null = null; // bloco não textual escolhido
  let todos = false; // Ctrl+A duas vezes: a formatação vale para o documento inteiro
  let pendente: Formato | null = null;
  let compondo = false;
  let sujo = false;
  let ultimoParagrafo = "";

  raiz.replaceChildren();
  raiz.classList.add("slt-doc");
  raiz.append(el("style", {}, CSS_DO_EDITOR));

  const aviso = el("p", { class: "slt-doc-aviso", role: "status", "aria-live": "polite" });
  const barra = el("div", { class: "slt-doc-barra", role: "toolbar", "aria-label": t("Formatação") });
  const painel = el("div", { class: "slt-doc-painel" });
  const pagina = el("div", { class: "slt-doc-pagina", lang: "pt-BR" });
  const mesa = el("div", { class: "slt-doc-mesa" }, pagina);
  const campoDeArquivo = el("input", { type: "file", hidden: true, accept: ".sltdoc,.docx,.txt,.md,.markdown,.json" });
  const campoDeImagem = el("input", { type: "file", hidden: true, accept: "image/png,image/jpeg,image/gif,image/webp,image/bmp" });
  raiz.append(barra, painel, aviso, mesa, campoDeArquivo, campoDeImagem);

  const avisar = (texto: string) => { aviso.textContent = texto; };
  const marcarSujo = (valor: boolean) => { if (sujo !== valor) { sujo = valor; ponte.aoMudar?.(valor); } };

  // ------------------------------------------------ histórico

  function lembrar(digitando?: string) {
    const agora = Date.now();
    if (digitando && ultimaDigitacao.id === digitando && agora - ultimaDigitacao.quando < 1200) { ultimaDigitacao.quando = agora; return; }
    ultimaDigitacao = { id: digitando ?? "", quando: agora };
    historico.push(JSON.stringify(doc));
    if (historico.length > 200) historico.shift();
    futuro = [];
    marcarSujo(true);
  }
  function desfazer() {
    const anterior = historico.pop();
    if (!anterior) return;
    futuro.push(JSON.stringify(doc));
    doc = JSON.parse(anterior);
    ultimaDigitacao = { id: "", quando: 0 };
    objeto = null;
    desenhar();
    marcarSujo(true);
  }
  function refazer() {
    const proximo = futuro.pop();
    if (!proximo) return;
    historico.push(JSON.stringify(doc));
    doc = JSON.parse(proximo);
    objeto = null;
    desenhar();
    marcarSujo(true);
  }

  const bloco = (id: string) => doc.blocos.find((b) => b.id === id);
  const indice = (id: string) => doc.blocos.findIndex((b) => b.id === id);
  const paragrafo = (id: string) => { const b = bloco(id); return b?.tipo === "paragrafo" ? b : undefined; };
  const editavel = (id: string) => pagina.querySelector<HTMLElement>(`[data-editavel="${id}"]`);
  const novoParagrafo = (base?: Paragrafo): Paragrafo => ({
    id: proximoId(doc), tipo: "paragrafo", estilo: "normal", alinhamento: base?.alinhamento ?? "esquerda",
    lista: base?.lista ?? null, nivel: base?.lista ? base.nivel : 0, trechos: [],
  });

  function focar(id: string, inicio: number, fim = inicio) {
    const e = editavel(id);
    if (!e) return;
    e.focus({ preventScroll: true });
    selecionarNoElemento(e, inicio, fim);
    selecao = { id, inicio, fim };
    ultimoParagrafo = id;
    e.scrollIntoView({ block: "nearest" });
    atualizarBarra();
  }

  // ------------------------------------------------ desenho da página

  function desenharPagina() {
    const [largura, altura] = tamanhoDaPagina(doc.pagina);
    const m = doc.pagina.margens;
    pagina.style.width = `${largura}mm`;
    pagina.style.minHeight = `${altura}mm`;
    pagina.style.padding = `${m.topo}mm ${m.direita}mm ${m.baixo}mm ${m.esquerda}mm`;
    pagina.style.fontFamily = `'${doc.estilo.fonte}', sans-serif`;
    pagina.style.fontSize = `${doc.estilo.tamanho}pt`;
    pagina.style.lineHeight = String(doc.estilo.entrelinhas);
    pagina.replaceChildren();
    if (doc.cabecalho.texto) pagina.append(el("div", { class: "slt-doc-cabecalho", style: `text-align:${ALINHA_CSS[doc.cabecalho.alinhamento]}` }, doc.cabecalho.texto));
    const numeros = numeracao(doc.blocos);
    doc.blocos.forEach((b, i) => pagina.append(desenharBloco(b, numeros[i])));
    if (doc.rodape.texto || doc.rodape.numeroDePagina) {
      const partes = [doc.rodape.texto, doc.rodape.numeroDePagina ? `[${t("Número da página")}]` : ""].filter(Boolean).join(" · ");
      pagina.append(el("div", { class: "slt-doc-rodape", style: `text-align:${ALINHA_CSS[doc.rodape.alinhamento]}` }, partes));
    }
  }

  function desenharBloco(b: Bloco, numero: number): HTMLElement {
    if (b.tipo === "paragrafo") {
      const tag = TAG[b.estilo] ?? "p";
      const campo = document.createElement(tag);
      campo.className = "slt-doc-texto";
      campo.contentEditable = "true";
      campo.spellcheck = true;
      campo.dataset.editavel = b.id;
      campo.style.textAlign = ALINHA_CSS[b.alinhamento];
      campo.setAttribute("aria-label", t(ROTULO_DO_ESTILO[b.estilo]));
      campo.innerHTML = htmlDoParagrafo(b.trechos);
      const caixa = el("div", { class: `slt-doc-bloco${todos ? " slt-doc-todos" : ""}`, "data-bloco": b.id });
      if (b.lista) {
        caixa.classList.add("slt-doc-item");
        caixa.style.marginLeft = `${6 * b.nivel}mm`;
        caixa.append(el("span", { class: "slt-doc-marca", "aria-hidden": "true" }, b.lista === "numerada" ? `${numero}.` : MARCADORES[b.nivel]));
      } else if (b.nivel) {
        caixa.style.marginLeft = `${10 * b.nivel}mm`;
      }
      caixa.append(campo);
      return caixa;
    }
    const caixa = el("div", {
      class: `slt-doc-bloco slt-doc-objeto${objeto === b.id ? " slt-doc-escolhido" : ""}`, "data-bloco": b.id, tabindex: 0,
      role: "button", "aria-label": t(rotuloDoBloco(b)),
      onclick: (e: Event) => { if ((e.target as HTMLElement).closest("[data-celula]")) return; escolherObjeto(b.id); },
      onkeydown: (e: KeyboardEvent) => {
        if ((e.target as HTMLElement).closest("[data-celula]")) return;
        if (e.key === "Delete" || e.key === "Backspace") { e.preventDefault(); apagarBloco(b.id); }
        else if (e.key === "Enter") { e.preventDefault(); escolherObjeto(b.id); }
      },
    });
    if (b.tipo === "imagem") {
      const midia = doc.midias[b.midia];
      const figura = el("figure", { style: `text-align:${ALINHA_CSS[b.alinhamento]}` },
        el("img", { src: `data:${midia?.tipo};base64,${midia?.dados}`, alt: b.legenda, style: `width:${b.largura}mm;height:${b.altura}mm` }),
        b.legenda ? el("figcaption", {}, b.legenda) : null);
      caixa.append(figura);
    } else if (b.tipo === "tabela") {
      const tabela = el("table");
      b.celulas.forEach((linha, l) => {
        const tr = el("tr");
        linha.forEach((celula, c) => {
          const td = el(b.cabecalho && l === 0 ? "th" : "td", { contenteditable: "true", "data-celula": `${l}:${c}` });
          td.textContent = celula;
          td.addEventListener("focus", () => { objeto = b.id; desenharPainel(); });
          td.addEventListener("input", () => {
            lembrar(`${b.id}:${l}:${c}`);
            const atual = bloco(b.id) as Tabela | undefined;
            if (atual) atual.celulas[l][c] = textoDoElemento(td).slice(0, 5000);
          });
          td.addEventListener("keydown", (e) => {
            if (e.key === "Tab") {
              e.preventDefault();
              const celulas = Array.from(tabela.querySelectorAll<HTMLElement>("[data-celula]"));
              const i = celulas.indexOf(td) + (e.shiftKey ? -1 : 1);
              if (i >= celulas.length && !e.shiftKey) { mudarTabela(b.id, "linha+"); return; }
              celulas[Math.max(0, i)]?.focus();
            }
          });
          tr.append(td);
        });
        tabela.append(tr);
      });
      caixa.append(tabela);
    } else if (b.tipo === "forma") {
      caixa.append(el("div", { class: "slt-doc-desenho", style: `text-align:${ALINHA_CSS[b.alinhamento]}` }));
      (caixa.lastChild as HTMLElement).innerHTML = svgDaForma(b);
      ajustarSvg(caixa, b.largura);
    } else if (b.tipo === "grafico") {
      caixa.append(el("div", { class: "slt-doc-desenho", style: `text-align:${ALINHA_CSS[b.alinhamento]}` }));
      (caixa.lastChild as HTMLElement).innerHTML = svgDoGrafico(b);
      ajustarSvg(caixa, b.largura);
    } else if (b.tipo === "quebra") {
      caixa.append(el("div", { class: "slt-doc-quebra" }, t("Quebra de página")));
    } else if (b.tipo === "divisor") {
      caixa.append(el("hr"));
    }
    return caixa;
  }

  function ajustarSvg(caixa: HTMLElement, larguraMm: number) {
    const svg = caixa.querySelector("svg");
    if (svg) { svg.style.width = `${larguraMm}mm`; svg.style.maxWidth = "100%"; svg.style.height = "auto"; }
  }

  const rotuloDoBloco = (b: Bloco) => ({ imagem: "Imagem", tabela: "Tabela", forma: "Forma", grafico: "Gráfico", quebra: "Quebra de página", divisor: "Divisor", paragrafo: "Parágrafo" })[b.tipo];

  function desenhar() {
    desenharPagina();
    desenharPainel();
    atualizarBarra();
  }

  // ------------------------------------------------ edição do texto

  function lerParagrafo(campo: HTMLElement, redesenhar: boolean) {
    const id = campo.dataset.editavel!;
    const p = paragrafo(id);
    if (!p) return;
    const novo = textoDoElemento(campo);
    const antigo = textoDosTrechos(p.trechos);
    if (novo === antigo && !pendente) return;
    lembrar(id);
    const pos = posicaoNoCampo(campo)?.fim ?? novo.length;
    const formato = pendente ? { ...formatoNaPosicao(p.trechos, Math.max(0, pos - 1)), ...pendente } : null;
    p.trechos = aplicarEdicao(p.trechos, novo, formato as null) as Trecho[];
    if (formato) {
      // aplicarEdicao limpa as marcas com valor falso; o pendente pode ter tirado uma marca.
      pendente = null;
      redesenhar = true;
    }
    if (redesenhar || campoForaDoPadrao(campo)) {
      campo.innerHTML = htmlDoParagrafo(p.trechos);
      selecionarNoElemento(campo, pos);
    }
  }

  /** O navegador às vezes cria <div>, <b> ou <font> sozinho: aí o parágrafo é redesenhado. */
  function campoForaDoPadrao(campo: HTMLElement) {
    for (const no of Array.from(campo.querySelectorAll("*"))) if (no.nodeName !== "SPAN" && no.nodeName !== "BR") return true;
    return false;
  }

  function posicaoNoCampo(campo: HTMLElement): { inicio: number; fim: number } | null {
    const sel = window.getSelection();
    if (!sel || sel.rangeCount === 0) return null;
    const r = sel.getRangeAt(0);
    if (!campo.contains(r.startContainer) || !campo.contains(r.endContainer)) return null;
    const a = deslocamento(campo, r.startContainer, r.startOffset);
    const b = deslocamento(campo, r.endContainer, r.endOffset);
    return { inicio: Math.min(a, b), fim: Math.max(a, b) };
  }

  function dividir(id: string, inicio: number, fim: number) {
    const p = paragrafo(id);
    if (!p) return;
    lembrar();
    const total = textoDosTrechos(p.trechos).length;
    // Enter numa linha vazia de lista encerra a lista.
    if (p.lista && total === 0) { p.lista = null; p.nivel = 0; desenhar(); focar(id, 0); return; }
    const depois = fatiar(p.trechos, fim, total) as Trecho[];
    p.trechos = normalizarTrechos(fatiar(p.trechos, 0, inicio)) as Trecho[];
    const novo = novoParagrafo(p);
    novo.trechos = normalizarTrechos(depois) as Trecho[];
    // Enter no começo leva o texto (e o estilo) para baixo; no meio ou no fim, a linha nova é texto normal.
    novo.estilo = (inicio === 0 && total > 0) || p.estilo === "citacao" ? p.estilo : "normal";
    doc.blocos.splice(indice(id) + 1, 0, novo);
    desenhar();
    focar(novo.id, 0);
  }

  function juntarComAnterior(id: string) {
    const i = indice(id);
    const p = paragrafo(id);
    if (!p || i <= 0) return;
    if (p.lista || p.nivel) { lembrar(); p.lista = null; p.nivel = 0; desenhar(); focar(id, 0); return; }
    const anterior = doc.blocos[i - 1];
    lembrar();
    if (anterior.tipo !== "paragrafo") {
      if (anterior.tipo === "quebra" || anterior.tipo === "divisor") { doc.blocos.splice(i - 1, 1); desenhar(); focar(id, 0); }
      else { escolherObjeto(anterior.id); }
      return;
    }
    const pos = textoDosTrechos(anterior.trechos).length;
    anterior.trechos = normalizarTrechos([...anterior.trechos, ...p.trechos]) as Trecho[];
    doc.blocos.splice(i, 1);
    desenhar();
    focar(anterior.id, pos);
  }

  function juntarComProximo(id: string) {
    const i = indice(id);
    const p = paragrafo(id);
    const proximo = doc.blocos[i + 1];
    if (!p || !proximo) return;
    lembrar();
    const pos = textoDosTrechos(p.trechos).length;
    if (proximo.tipo === "paragrafo") {
      p.trechos = normalizarTrechos([...p.trechos, ...proximo.trechos]) as Trecho[];
      doc.blocos.splice(i + 1, 1);
    } else if (proximo.tipo === "quebra" || proximo.tipo === "divisor") {
      doc.blocos.splice(i + 1, 1);
    } else {
      escolherObjeto(proximo.id);
      return;
    }
    desenhar();
    focar(id, pos);
  }

  function colar(id: string, inicio: number, fim: number, texto: string) {
    const p = paragrafo(id);
    if (!p) return;
    lembrar();
    const linhas = texto.replace(/\r\n?/g, "\n").split("\n");
    const total = textoDosTrechos(p.trechos).length;
    const formato = pendente ?? formatoNaPosicao(p.trechos, Math.max(0, inicio - 1));
    const resto = fatiar(p.trechos, fim, total) as Trecho[];
    p.trechos = normalizarTrechos([...fatiar(p.trechos, 0, inicio), { texto: linhas[0], ...formato }]) as Trecho[];
    let ultimo = p;
    let i = indice(id);
    for (const linha of linhas.slice(1)) {
      const novo = novoParagrafo(p);
      novo.estilo = "normal";
      novo.trechos = normalizarTrechos([{ texto: linha, ...formato }]) as Trecho[];
      doc.blocos.splice(++i, 0, novo);
      ultimo = novo;
    }
    const pos = textoDosTrechos(ultimo.trechos).length;
    ultimo.trechos = normalizarTrechos([...ultimo.trechos, ...resto]) as Trecho[];
    pendente = null;
    desenhar();
    focar(ultimo.id, pos);
  }

  // Clicar na margem ou no espaço vazio da folha leva o cursor ao parágrafo mais próximo.
  pagina.addEventListener("mousedown", (e) => {
    const alvo = e.target as HTMLElement;
    if (alvo.closest("[data-bloco]") && !alvo.classList.contains("slt-doc-pagina")) return;
    const blocos = Array.from(pagina.querySelectorAll<HTMLElement>("[data-editavel]"));
    if (blocos.length === 0) return;
    let melhor = blocos[blocos.length - 1];
    let distancia = Infinity;
    for (const b of blocos) {
      const r = b.getBoundingClientRect();
      const d = e.clientY < r.top ? r.top - e.clientY : e.clientY > r.bottom ? e.clientY - r.bottom : 0;
      if (d < distancia) { distancia = d; melhor = b; }
    }
    e.preventDefault();
    const r = melhor.getBoundingClientRect();
    const id = melhor.dataset.editavel!;
    focar(id, e.clientY < r.top ? 0 : textoDoElemento(melhor).length);
  });
  pagina.addEventListener("compositionstart", () => { compondo = true; });
  pagina.addEventListener("compositionend", (e) => {
    compondo = false;
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    if (campo) lerParagrafo(campo, false);
  });
  pagina.addEventListener("input", (e) => {
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    if (!campo) return;
    todos = false;
    // Compondo (teclados de celular, acentos): só lê o texto; redesenhar quebraria a composição.
    lerParagrafo(campo, false);
    if (compondo || (e as InputEvent).isComposing) return;
  });
  pagina.addEventListener("beforeinput", (evento) => {
    const e = evento as InputEvent;
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    if (!campo) return;
    const id = campo.dataset.editavel!;
    const pos = posicaoNoCampo(campo);
    if (!pos) return;
    const total = textoDoElemento(campo).length;
    if (e.inputType === "insertParagraph") {
      e.preventDefault();
      lerParagrafo(campo, false);
      dividir(id, pos.inicio, pos.fim);
    } else if (e.inputType === "insertLineBreak") {
      e.preventDefault();
      lerParagrafo(campo, false);
      colarNoMesmo(id, pos.inicio, pos.fim, "\n");
    } else if (e.inputType === "deleteContentBackward" && pos.inicio === 0 && pos.fim === 0) {
      e.preventDefault();
      juntarComAnterior(id);
    } else if (e.inputType === "deleteContentForward" && pos.inicio === total && pos.fim === total) {
      e.preventDefault();
      juntarComProximo(id);
    }
  });

  function colarNoMesmo(id: string, inicio: number, fim: number, texto: string) {
    const p = paragrafo(id);
    if (!p) return;
    lembrar();
    const total = textoDosTrechos(p.trechos).length;
    const formato = pendente ?? formatoNaPosicao(p.trechos, Math.max(0, inicio - 1));
    p.trechos = normalizarTrechos([...fatiar(p.trechos, 0, inicio), { texto, ...formato }, ...fatiar(p.trechos, fim, total)]) as Trecho[];
    pendente = null;
    const campo = editavel(id);
    if (campo) { campo.innerHTML = htmlDoParagrafo(p.trechos); selecionarNoElemento(campo, inicio + texto.length); }
  }

  pagina.addEventListener("paste", (e) => {
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    const celula = (e.target as HTMLElement).closest<HTMLElement>("[data-celula]");
    const texto = e.clipboardData?.getData("text/plain") ?? "";
    if (celula) { e.preventDefault(); document.execCommand("insertText", false, texto.replace(/\r\n?/g, "\n")); return; }
    if (!campo) return;
    e.preventDefault();
    const pos = posicaoNoCampo(campo);
    if (!pos) return;
    lerParagrafo(campo, false);
    colar(campo.dataset.editavel!, pos.inicio, pos.fim, texto);
  });
  pagina.addEventListener("drop", (e) => {
    // Soltar texto ou arquivos no meio do documento criaria HTML solto: só imagens entram.
    const arquivo = e.dataTransfer?.files?.[0];
    e.preventDefault();
    if (arquivo && arquivo.type.startsWith("image/")) void inserirImagem(arquivo);
  });
  pagina.addEventListener("focusin", (e) => {
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    if (campo) {
      ultimoParagrafo = campo.dataset.editavel!;
      if (objeto) { objeto = null; desenharPainel(); for (const o of Array.from(pagina.querySelectorAll(".slt-doc-escolhido"))) o.classList.remove("slt-doc-escolhido"); }
    }
  });
  pagina.addEventListener("keydown", (e) => {
    const campo = (e.target as HTMLElement).closest<HTMLElement>("[data-editavel]");
    if (!campo) return;
    const id = campo.dataset.editavel!;
    const pos = posicaoNoCampo(campo);
    const total = textoDoElemento(campo).length;
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "a") {
      if (pos && pos.inicio === 0 && pos.fim === total) {
        e.preventDefault();
        todos = true;
        for (const b of Array.from(pagina.querySelectorAll(".slt-doc-bloco"))) b.classList.add("slt-doc-todos");
        avisar(t("Documento inteiro selecionado: a formatação vale para todo o texto."));
      }
      return;
    }
    if (e.key === "ArrowUp" && pos && pos.inicio === 0 && pos.fim === 0) {
      const anterior = doc.blocos.slice(0, indice(id)).reverse().find((b) => b.tipo === "paragrafo");
      if (anterior) { e.preventDefault(); focar(anterior.id, textoDosTrechos((anterior as Paragrafo).trechos).length); }
    } else if (e.key === "ArrowDown" && pos && pos.inicio === total) {
      const proximo = doc.blocos.slice(indice(id) + 1).find((b) => b.tipo === "paragrafo");
      if (proximo) { e.preventDefault(); focar(proximo.id, 0); }
    } else if (e.key === "Tab") {
      e.preventDefault();
      mudarRecuo(e.shiftKey ? -1 : 1);
    }
  });

  const aoMudarSelecao = () => {
    const sel = window.getSelection();
    const no = sel?.anchorNode;
    const campo = (no instanceof Element ? no : no?.parentElement)?.closest<HTMLElement>("[data-editavel]");
    if (!campo || !pagina.contains(campo)) return;
    const pos = posicaoNoCampo(campo);
    if (!pos) return;
    const id = campo.dataset.editavel!;
    if (selecao?.id !== id || selecao.inicio !== pos.inicio || selecao.fim !== pos.fim) {
      if (selecao && (selecao.inicio !== pos.inicio || selecao.id !== id)) pendente = null;
      selecao = { id, ...pos };
      ultimoParagrafo = id;
      atualizarBarra();
    }
  };
  document.addEventListener("selectionchange", aoMudarSelecao);

  // ------------------------------------------------ formatação

  function alvos(): { p: Paragrafo; inicio: number; fim: number }[] {
    if (todos) return doc.blocos.filter((b): b is Paragrafo => b.tipo === "paragrafo").map((p) => ({ p, inicio: 0, fim: textoDosTrechos(p.trechos).length }));
    if (!selecao) return [];
    const p = paragrafo(selecao.id);
    return p ? [{ p, inicio: selecao.inicio, fim: selecao.fim }] : [];
  }

  function formatoAtual(): Formato {
    const lista = alvos();
    if (lista.length === 0) return {};
    const { p, inicio, fim } = lista[0];
    const f = formatoDoIntervalo(p.trechos, inicio, fim) as Formato;
    return pendente ? { ...f, ...pendente } : f;
  }

  function formatar(mudanca: Formato) {
    const lista = alvos();
    if (lista.length === 0) { avisar(t("Clique no texto antes de formatar.")); return; }
    if (lista.length === 1 && lista[0].inicio === lista[0].fim) {
      // Sem seleção: vale para o que for digitado a seguir.
      pendente = { ...(pendente ?? {}), ...mudanca };
      atualizarBarra();
      focar(lista[0].p.id, lista[0].inicio);
      return;
    }
    lembrar();
    for (const { p, inicio, fim } of lista) p.trechos = formatarIntervalo(p.trechos, inicio, fim, mudanca) as Trecho[];
    const s = selecao;
    desenhar();
    if (s && !todos) focar(s.id, s.inicio, s.fim);
  }

  function alternar(marca: "negrito" | "italico" | "sublinhado" | "tachado") {
    formatar({ [marca]: formatoAtual()[marca] ? null : true } as Formato);
  }

  function paragrafosAlvo(): Paragrafo[] {
    if (todos) return doc.blocos.filter((b): b is Paragrafo => b.tipo === "paragrafo");
    const p = paragrafo(selecao?.id ?? ultimoParagrafo);
    return p ? [p] : [];
  }

  function mudarParagrafo(mudar: (p: Paragrafo) => void) {
    const lista = paragrafosAlvo();
    if (lista.length === 0) { avisar(t("Clique no texto antes de formatar.")); return; }
    lembrar();
    lista.forEach(mudar);
    const s = selecao;
    desenhar();
    if (s && !todos) focar(s.id, s.inicio, s.fim);
  }

  function mudarRecuo(passo: number) {
    mudarParagrafo((p) => { p.nivel = Math.max(0, Math.min(4, p.nivel + passo)); });
  }

  // ------------------------------------------------ blocos

  function inserirDepois(novo: Bloco, depoisDe?: string) {
    lembrar();
    const ref = depoisDe ?? objeto ?? selecao?.id ?? ultimoParagrafo;
    const i = ref ? indice(ref) : -1;
    const atual = i >= 0 ? doc.blocos[i] : undefined;
    // Inserir num parágrafo vazio troca o parágrafo pelo objeto.
    if (atual?.tipo === "paragrafo" && !textoDosTrechos(atual.trechos) && novo.tipo !== "paragrafo") doc.blocos.splice(i, 1, novo);
    else doc.blocos.splice(i >= 0 ? i + 1 : doc.blocos.length, 0, novo);
    // Sempre há um parágrafo depois de um objeto no fim, para continuar escrevendo.
    if (novo.tipo !== "paragrafo" && doc.blocos[doc.blocos.length - 1].tipo !== "paragrafo") doc.blocos.push(novoParagrafo());
    if (novo.tipo !== "paragrafo" && novo.tipo !== "quebra" && novo.tipo !== "divisor") objeto = novo.id;
    desenhar();
    if (novo.tipo === "tabela") pagina.querySelector<HTMLElement>(`[data-bloco="${novo.id}"] [data-celula]`)?.focus();
  }

  function escolherObjeto(id: string) {
    objeto = id;
    selecao = null;
    for (const o of Array.from(pagina.querySelectorAll(".slt-doc-escolhido"))) o.classList.remove("slt-doc-escolhido");
    pagina.querySelector(`[data-bloco="${id}"]`)?.classList.add("slt-doc-escolhido");
    desenharPainel();
    atualizarBarra();
  }

  function apagarBloco(id: string) {
    const i = indice(id);
    if (i < 0) return;
    lembrar();
    doc.blocos.splice(i, 1);
    if (doc.blocos.length === 0) doc.blocos.push(novoParagrafo());
    objeto = null;
    desenhar();
    const vizinho = doc.blocos[Math.min(i, doc.blocos.length - 1)];
    if (vizinho.tipo === "paragrafo") focar(vizinho.id, 0);
  }

  function moverBloco(id: string, passo: number) {
    const i = indice(id);
    const j = i + passo;
    if (i < 0 || j < 0 || j >= doc.blocos.length) return;
    lembrar();
    const [b] = doc.blocos.splice(i, 1);
    doc.blocos.splice(j, 0, b);
    desenhar();
  }

  function mudarObjeto<T extends Bloco>(id: string, mudar: (b: T) => void, redesenharPainel = false) {
    const b = bloco(id) as T | undefined;
    if (!b) return;
    lembrar(`objeto:${id}`);
    mudar(b);
    const velho = pagina.querySelector(`[data-bloco="${id}"]`);
    if (velho) velho.replaceWith(desenharBloco(b, numeracao(doc.blocos)[indice(id)]));
    if (redesenharPainel) desenharPainel();
  }

  function mudarTabela(id: string, acao: "linha+" | "linha-" | "coluna+" | "coluna-") {
    mudarObjeto<Tabela>(id, (b) => {
      const colunas = b.celulas[0]?.length ?? 1;
      if (acao === "linha+" && b.celulas.length < 200) b.celulas.push(Array.from({ length: colunas }, () => ""));
      if (acao === "linha-" && b.celulas.length > 1) b.celulas.pop();
      if (acao === "coluna+" && colunas < 30) b.celulas.forEach((l) => l.push(""));
      if (acao === "coluna-" && colunas > 1) b.celulas.forEach((l) => l.pop());
    });
    if (acao === "linha+") {
      const celulas = pagina.querySelectorAll<HTMLElement>(`[data-bloco="${id}"] [data-celula]`);
      const t2 = bloco(id) as Tabela;
      celulas[celulas.length - (t2.celulas[0]?.length ?? 1)]?.focus();
    }
  }

  async function lerImagem(arquivo: Blob): Promise<{ tipo: string; dados: string; largura: number; altura: number }> {
    const url = URL.createObjectURL(arquivo);
    try {
      const img = new Image();
      img.src = url;
      await img.decode();
      let tipo = arquivo.type;
      let bytes = new Uint8Array(await arquivo.arrayBuffer());
      // O documento guarda PNG, JPEG ou GIF (o que o Word abre); o resto vira PNG.
      if (!["image/png", "image/jpeg", "image/gif"].includes(tipo) || bytes.length > 8 * 1024 * 1024) {
        const escala = Math.min(1, 2400 / Math.max(img.naturalWidth, img.naturalHeight));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(img.naturalWidth * escala));
        canvas.height = Math.max(1, Math.round(img.naturalHeight * escala));
        canvas.getContext("2d")!.drawImage(img, 0, 0, canvas.width, canvas.height);
        tipo = tipo === "image/png" || tipo === "image/gif" || tipo === "image/webp" ? "image/png" : "image/jpeg";
        const blob = await new Promise<Blob | null>((r) => canvas.toBlob(r, tipo, 0.9));
        if (!blob) throw new Error(t("Não deu para ler a imagem."));
        bytes = new Uint8Array(await blob.arrayBuffer());
      }
      return { tipo, dados: base64DeBytes(bytes), largura: img.naturalWidth, altura: img.naturalHeight };
    } finally {
      URL.revokeObjectURL(url);
    }
  }

  async function inserirImagem(arquivo: Blob) {
    try {
      const imagem = await lerImagem(arquivo);
      const [largura] = tamanhoDaPagina(doc.pagina);
      const util = largura - doc.pagina.margens.esquerda - doc.pagina.margens.direita;
      const l = Math.min(util, 120, Math.max(10, imagem.largura * 0.2646));
      const a = Math.min(400, Math.max(5, l * imagem.altura / Math.max(1, imagem.largura)));
      let n = Object.keys(doc.midias).length + 1;
      while (doc.midias[`m${n}`]) n += 1;
      const midia = `m${n}`;
      doc.midias[midia] = { tipo: imagem.tipo, dados: imagem.dados };
      inserirDepois({ id: proximoId(doc), tipo: "imagem", midia, largura: Math.round(l), altura: Math.round(a), alinhamento: "centro", legenda: "" });
    } catch (erro) {
      avisar(erro instanceof Error ? erro.message : String(erro));
    }
  }

  // ------------------------------------------------ painel do objeto, página, cabeçalho e rodapé

  function numero(rotulo: string, valor: number, min: number, max: number, passo: number, mudar: (v: number) => void) {
    const campo = el("input", { type: "number", value: String(valor), min: String(min), max: String(max), step: String(passo) });
    const aplicar = (v: number) => { if (Number.isFinite(v)) { const c = Math.min(max, Math.max(min, v)); campo.value = String(c); mudar(c); } };
    campo.addEventListener("change", () => aplicar(Number(campo.value)));
    return el("label", { class: "slt-doc-campo" }, t(rotulo),
      el("span", { class: "slt-doc-ajuste" },
        el("button", { type: "button", "aria-label": `${t(rotulo)} −`, onclick: () => aplicar(Number(campo.value) - passo) }, "−"),
        campo,
        el("button", { type: "button", "aria-label": `${t(rotulo)} +`, onclick: () => aplicar(Number(campo.value) + passo) }, "+")));
  }
  function escolha(rotulo: string, valor: string, opcoes: [string, string][], mudar: (v: string) => void) {
    const s = el("select", { "aria-label": t(rotulo), onchange: (e: Event) => mudar((e.target as HTMLSelectElement).value) },
      ...opcoes.map(([v, r]) => el("option", { value: v, selected: v === valor }, t(r))));
    return el("label", { class: "slt-doc-campo" }, t(rotulo), s);
  }
  function textoLivre(rotulo: string, valor: string, maximo: number, mudar: (v: string) => void) {
    const campo = el("input", { type: "text", value: valor, maxLength: maximo });
    campo.addEventListener("input", () => mudar(campo.value));
    return el("label", { class: "slt-doc-campo slt-doc-largo" }, t(rotulo), campo);
  }
  function corEscolhida(rotulo: string, valor: string | null, mudar: (v: string | null) => void, semCor?: string) {
    const campo = el("input", { type: "color", value: valor ?? "#000000", "aria-label": t(rotulo) });
    campo.addEventListener("change", () => mudar(campo.value.toUpperCase()));
    return el("span", { class: "slt-doc-campo" }, t(rotulo), campo,
      semCor ? el("button", { type: "button", onclick: () => mudar(null) }, t(semCor)) : null);
  }
  const lados: [string, string][] = [["esquerda", "Esquerda"], ["centro", "Centro"], ["direita", "Direita"]];

  function desenharPainel() {
    painel.replaceChildren();
    const b = objeto ? bloco(objeto) : undefined;
    if (b && b.tipo !== "paragrafo") {
      const id = b.id;
      const comum = el("div", { class: "slt-doc-grupo" },
        el("strong", {}, t(rotuloDoBloco(b))),
        el("button", { type: "button", onclick: () => moverBloco(id, -1) }, t("Subir")),
        el("button", { type: "button", onclick: () => moverBloco(id, 1) }, t("Descer")),
        el("button", { type: "button", class: "slt-doc-perigo", onclick: () => apagarBloco(id) }, t("Apagar")),
        el("button", { type: "button", onclick: () => { objeto = null; desenhar(); } }, t("Concluído")));
      painel.append(comum);
      const grupo = el("div", { class: "slt-doc-grupo" });
      if (b.tipo === "imagem") {
        const proporcao = b.altura / Math.max(1, b.largura);
        grupo.append(
          numero("Largura (mm)", b.largura, 5, 400, 5, (v) => mudarObjeto<Imagem>(id, (x) => { x.largura = v; x.altura = Math.min(400, Math.max(5, Math.round(v * proporcao))); }, true)),
          numero("Altura (mm)", b.altura, 5, 400, 5, (v) => mudarObjeto<Imagem>(id, (x) => { x.altura = v; })),
          escolha("Posição", b.alinhamento, lados, (v) => mudarObjeto<Imagem>(id, (x) => { x.alinhamento = v as Imagem["alinhamento"]; })),
          textoLivre("Legenda", b.legenda, 500, (v) => mudarObjeto<Imagem>(id, (x) => { x.legenda = v; })));
      } else if (b.tipo === "tabela") {
        grupo.append(
          el("button", { type: "button", onclick: () => mudarTabela(id, "linha+") }, t("+ Linha")),
          el("button", { type: "button", onclick: () => mudarTabela(id, "linha-") }, t("− Linha")),
          el("button", { type: "button", onclick: () => mudarTabela(id, "coluna+") }, t("+ Coluna")),
          el("button", { type: "button", onclick: () => mudarTabela(id, "coluna-") }, t("− Coluna")),
          el("label", { class: "slt-doc-campo" }, el("input", { type: "checkbox", checked: b.cabecalho, onchange: (e: Event) => mudarObjeto<Tabela>(id, (x) => { x.cabecalho = (e.target as HTMLInputElement).checked; }) }), t("Primeira linha é cabeçalho")));
      } else if (b.tipo === "forma") {
        grupo.append(
          escolha("Forma", b.forma, FORMAS.map((f: string) => [f, ROTULO_DA_FORMA[f] ?? f]), (v) => mudarObjeto<Forma>(id, (x) => { x.forma = v; })),
          numero("Largura (mm)", b.largura, 2, 400, 5, (v) => mudarObjeto<Forma>(id, (x) => { x.largura = v; })),
          numero("Altura (mm)", b.altura, 0.5, 400, 5, (v) => mudarObjeto<Forma>(id, (x) => { x.altura = v; })),
          corEscolhida("Preenchimento", b.preenchimento, (v) => mudarObjeto<Forma>(id, (x) => { x.preenchimento = v; }), "Sem preenchimento"),
          corEscolhida("Contorno", b.contorno, (v) => mudarObjeto<Forma>(id, (x) => { x.contorno = v ?? "#1F2937"; })),
          numero("Espessura (pt)", b.espessura, 0, 20, 0.5, (v) => mudarObjeto<Forma>(id, (x) => { x.espessura = v; })),
          escolha("Posição", b.alinhamento, lados, (v) => mudarObjeto<Forma>(id, (x) => { x.alinhamento = v as Forma["alinhamento"]; })));
      } else if (b.tipo === "grafico") {
        grupo.append(
          escolha("Tipo de gráfico", b.grafico, GRAFICOS.map((g: string) => [g, ROTULO_DO_GRAFICO[g] ?? g]), (v) => mudarObjeto<Grafico>(id, (x) => { x.grafico = v as Grafico["grafico"]; })),
          textoLivre("Título do gráfico", b.titulo, 200, (v) => mudarObjeto<Grafico>(id, (x) => { x.titulo = v; })),
          numero("Largura (mm)", b.largura, 40, 400, 5, (v) => mudarObjeto<Grafico>(id, (x) => { x.largura = v; })),
          numero("Altura (mm)", b.altura, 30, 400, 5, (v) => mudarObjeto<Grafico>(id, (x) => { x.altura = v; })),
          escolha("Posição", b.alinhamento, lados, (v) => mudarObjeto<Grafico>(id, (x) => { x.alinhamento = v as Grafico["alinhamento"]; })));
        painel.append(grupo, dadosDoGrafico(b));
        return;
      }
      painel.append(grupo);
      return;
    }
    // Sem objeto escolhido: a página, o cabeçalho e o rodapé.
    const detalhes = el("details", { class: "slt-doc-detalhes" }, el("summary", {}, t("Página, cabeçalho e rodapé")));
    const mudarDoc = (mudar: () => void, redesenhar = true) => { lembrar("pagina"); mudar(); if (redesenhar) desenharPagina(); };
    detalhes.append(el("div", { class: "slt-doc-grupo" },
      escolha("Tamanho do papel", doc.pagina.tamanho, Object.keys(PAGINAS).map((p) => [p, p === "Oficio" ? "Ofício" : p]), (v) => mudarDoc(() => { doc.pagina.tamanho = v as Documento["pagina"]["tamanho"]; })),
      escolha("Orientação", doc.pagina.orientacao, [["retrato", "Retrato"], ["paisagem", "Paisagem"]], (v) => mudarDoc(() => { doc.pagina.orientacao = v as Documento["pagina"]["orientacao"]; })),
      numero("Margem de cima (mm)", doc.pagina.margens.topo, 0, 80, 1, (v) => mudarDoc(() => { doc.pagina.margens.topo = v; })),
      numero("Margem de baixo (mm)", doc.pagina.margens.baixo, 0, 80, 1, (v) => mudarDoc(() => { doc.pagina.margens.baixo = v; })),
      numero("Margem esquerda (mm)", doc.pagina.margens.esquerda, 0, 80, 1, (v) => mudarDoc(() => { doc.pagina.margens.esquerda = v; })),
      numero("Margem direita (mm)", doc.pagina.margens.direita, 0, 80, 1, (v) => mudarDoc(() => { doc.pagina.margens.direita = v; })),
      escolha("Fonte do documento", doc.estilo.fonte, FONTES.map((f: string) => [f, f]), (v) => mudarDoc(() => { doc.estilo.fonte = v; })),
      numero("Tamanho do texto (pt)", doc.estilo.tamanho, 6, 96, 0.5, (v) => mudarDoc(() => { doc.estilo.tamanho = v; })),
      escolha("Espaço entre linhas", String(doc.estilo.entrelinhas), [["1", "Simples"], ["1.15", "1,15"], ["1.5", "1,5"], ["2", "Duplo"]], (v) => mudarDoc(() => { doc.estilo.entrelinhas = Number(v); }))),
    el("div", { class: "slt-doc-grupo" },
      textoLivre("Cabeçalho", doc.cabecalho.texto, 500, (v) => mudarDoc(() => { doc.cabecalho.texto = v; })),
      escolha("Posição do cabeçalho", doc.cabecalho.alinhamento, lados, (v) => mudarDoc(() => { doc.cabecalho.alinhamento = v as Documento["cabecalho"]["alinhamento"]; })),
      textoLivre("Rodapé", doc.rodape.texto, 500, (v) => mudarDoc(() => { doc.rodape.texto = v; })),
      escolha("Posição do rodapé", doc.rodape.alinhamento, lados, (v) => mudarDoc(() => { doc.rodape.alinhamento = v as Documento["rodape"]["alinhamento"]; })),
      el("label", { class: "slt-doc-campo" }, el("input", { type: "checkbox", checked: doc.rodape.numeroDePagina, onchange: (e: Event) => mudarDoc(() => { doc.rodape.numeroDePagina = (e.target as HTMLInputElement).checked; }) }), t("Número da página no rodapé"))));
    painel.append(detalhes);
  }

  function dadosDoGrafico(b: Grafico) {
    const id = b.id;
    const tabela = el("table", { class: "slt-doc-dados" });
    const cabeca = el("tr", {}, el("th", {}, t("Categoria")));
    b.series.forEach((s, j) => {
      const nome = el("input", { type: "text", value: s.nome, maxLength: 80, "aria-label": t("Nome da série") });
      nome.addEventListener("input", () => mudarObjeto<Grafico>(id, (x) => { x.series[j].nome = nome.value; }));
      cabeca.append(el("th", {}, nome));
    });
    tabela.append(cabeca);
    b.rotulos.forEach((rotulo, i) => {
      const campo = el("input", { type: "text", value: rotulo, maxLength: 80, "aria-label": t("Categoria") });
      campo.addEventListener("input", () => mudarObjeto<Grafico>(id, (x) => { x.rotulos[i] = campo.value; }));
      const tr = el("tr", {}, el("td", {}, campo));
      b.series.forEach((s, j) => {
        const v = el("input", { type: "number", value: String(s.valores[i] ?? 0), step: "any", "aria-label": `${s.nome} · ${rotulo}` });
        v.addEventListener("input", () => { const n = Number(v.value); if (Number.isFinite(n)) mudarObjeto<Grafico>(id, (x) => { x.series[j].valores[i] = n; }); });
        tr.append(el("td", {}, v));
      });
      tabela.append(tr);
    });
    return el("div", { class: "slt-doc-grupo" }, tabela,
      el("button", { type: "button", onclick: () => mudarObjeto<Grafico>(id, (x) => { if (x.rotulos.length < 50) { x.rotulos.push(`${t("Item")} ${x.rotulos.length + 1}`); x.series.forEach((s) => s.valores.push(0)); } }, true) }, t("+ Categoria")),
      el("button", { type: "button", onclick: () => mudarObjeto<Grafico>(id, (x) => { if (x.rotulos.length > 1) { x.rotulos.pop(); x.series.forEach((s) => s.valores.pop()); } }, true) }, t("− Categoria")),
      el("button", { type: "button", onclick: () => mudarObjeto<Grafico>(id, (x) => { if (x.series.length < 8) x.series.push({ nome: `${t("Série")} ${x.series.length + 1}`, valores: x.rotulos.map(() => 0) }); }, true) }, t("+ Série")),
      el("button", { type: "button", onclick: () => mudarObjeto<Grafico>(id, (x) => { if (x.series.length > 1) x.series.pop(); }, true) }, t("− Série")));
  }

  // ------------------------------------------------ barra

  const controles: { atualizar: () => void }[] = [];
  const grupo = (...filhos: Node[]) => el("div", { class: "slt-doc-grupo" }, ...filhos);
  function botao(rotulo: string, texto: string, acao: () => void, ativo?: () => boolean) {
    const b = el("button", { type: "button", title: t(rotulo), "aria-label": t(rotulo), onmousedown: (e: Event) => e.preventDefault(), onclick: acao }, texto);
    if (ativo) controles.push({ atualizar: () => { const a = ativo(); b.setAttribute("aria-pressed", String(a)); b.classList.toggle("slt-doc-ativo", a); } });
    return b;
  }
  function lista(rotulo: string, opcoesDaLista: () => [string, string][], valor: () => string, mudar: (v: string) => void) {
    const s = el("select", { "aria-label": t(rotulo), title: t(rotulo) });
    s.addEventListener("change", () => mudar(s.value));
    const preencher = () => {
      const opcoesAtuais = opcoesDaLista();
      if (s.options.length !== opcoesAtuais.length) s.replaceChildren(...opcoesAtuais.map(([v, r]) => el("option", { value: v }, t(r))));
      s.value = valor();
    };
    controles.push({ atualizar: preencher });
    return s;
  }

  const tituloDoDocumento = el("input", { type: "text", class: "slt-doc-titulo", "aria-label": t("Título do documento"), maxLength: 200 });
  tituloDoDocumento.addEventListener("input", () => { lembrar("titulo"); doc.titulo = tituloDoDocumento.value || t("Documento sem título"); });
  controles.push({ atualizar: () => { if (document.activeElement !== tituloDoDocumento) tituloDoDocumento.value = doc.titulo; } });

  const estiloAtual = () => paragrafo(selecao?.id ?? ultimoParagrafo)?.estilo ?? "normal";
  const tamanhoAtual = () => {
    const f = formatoAtual();
    return String(f.tamanho ?? TAMANHO_DO_ESTILO[estiloAtual()] ?? doc.estilo.tamanho);
  };
  const mudarTamanho = (passo: number) => {
    const atual = Number(tamanhoAtual());
    const proximo = passo > 0 ? TAMANHOS.find((v) => v > atual) ?? 96 : [...TAMANHOS].reverse().find((v) => v < atual) ?? 6;
    formatar({ tamanho: proximo });
  };
  const corDoTexto = el("input", { type: "color", value: "#000000", title: t("Cor do texto"), "aria-label": t("Cor do texto") });
  corDoTexto.addEventListener("change", () => formatar({ cor: corDoTexto.value.toUpperCase() === "#000000" ? undefined : corDoTexto.value.toUpperCase() } as Formato));
  corDoTexto.addEventListener("input", () => { /* só aplica ao fechar o seletor */ });
  const realce = el("input", { type: "color", value: "#FFF59D", title: t("Cor do realce"), "aria-label": t("Cor do realce") });
  realce.addEventListener("change", () => formatar({ realce: realce.value.toUpperCase() }));

  barra.append(
    grupo(tituloDoDocumento),
    grupo(
      botao("Novo documento", t("Novo"), () => novo()),
      botao("Abrir documento", t("Abrir"), () => void abrirEscolhido()),
      botao("Salvar o projeto (.sltdoc)", t("Salvar"), () => void salvar("sltdoc")),
      botao("Exportar para Word (.docx)", "DOCX", () => void salvar("docx")),
      botao("Imprimir ou salvar em PDF", "PDF", () => imprimir()),
      botao("Exportar para HTML", "HTML", () => void salvar("html"))),
    grupo(
      botao("Desfazer (Ctrl+Z)", "↶", desfazer),
      botao("Refazer (Ctrl+Y)", "↷", refazer)),
    grupo(
      lista("Estilo do parágrafo", () => ESTILOS.map((e: string) => [e, ROTULO_DO_ESTILO[e]]), estiloAtual, (v) => mudarParagrafo((p) => { p.estilo = v as Paragrafo["estilo"]; })),
      lista("Fonte", () => FONTES.map((f: string) => [f, f]), () => formatoAtual().fonte ?? doc.estilo.fonte, (v) => formatar({ fonte: v })),
      botao("Diminuir a letra", "A−", () => mudarTamanho(-1)),
      lista("Tamanho da letra", () => TAMANHOS.map((v) => [String(v), String(v).replace(".", ",")]).concat([[tamanhoAtual(), tamanhoAtual().replace(".", ",")]]).filter((x, i, a) => a.findIndex((y) => y[0] === x[0]) === i).sort((a, b) => Number(a[0]) - Number(b[0])) as [string, string][], tamanhoAtual, (v) => formatar({ tamanho: Number(v) })),
      botao("Aumentar a letra", "A+", () => mudarTamanho(1))),
    grupo(
      botao("Negrito (Ctrl+B)", "N", () => alternar("negrito"), () => !!formatoAtual().negrito),
      botao("Itálico (Ctrl+I)", "I", () => alternar("italico"), () => !!formatoAtual().italico),
      botao("Sublinhado (Ctrl+U)", "S", () => alternar("sublinhado"), () => !!formatoAtual().sublinhado),
      botao("Tachado", "T̶", () => alternar("tachado"), () => !!formatoAtual().tachado),
      corDoTexto,
      realce,
      botao("Tirar o realce", "⌫", () => formatar({ realce: null } as unknown as Formato)),
      botao("Limpar a formatação", "Tx", () => formatar({ negrito: null, italico: null, sublinhado: null, tachado: null, fonte: null, tamanho: null, cor: null, realce: null } as unknown as Formato))),
    grupo(
      ...ALINHAMENTOS.map((a: string) => botao(({ esquerda: "Alinhar à esquerda", centro: "Centralizar", direita: "Alinhar à direita", justificado: "Justificar" } as Record<string, string>)[a],
        ({ esquerda: "⇤", centro: "↔", direita: "⇥", justificado: "☰" } as Record<string, string>)[a],
        () => mudarParagrafo((p) => { p.alinhamento = a as Paragrafo["alinhamento"]; }),
        () => paragrafo(selecao?.id ?? ultimoParagrafo)?.alinhamento === a)),
      botao("Lista com marcadores", "•≡", () => mudarParagrafo((p) => { p.lista = p.lista === "marcadores" ? null : "marcadores"; }), () => paragrafo(selecao?.id ?? ultimoParagrafo)?.lista === "marcadores"),
      botao("Lista numerada", "1≡", () => mudarParagrafo((p) => { p.lista = p.lista === "numerada" ? null : "numerada"; }), () => paragrafo(selecao?.id ?? ultimoParagrafo)?.lista === "numerada"),
      botao("Diminuir o recuo (Shift+Tab)", "⇠", () => mudarRecuo(-1)),
      botao("Aumentar o recuo (Tab)", "⇢", () => mudarRecuo(1))),
    grupo(
      botao("Inserir imagem", t("Imagem"), () => void escolherImagem()),
      botao("Inserir tabela", t("Tabela"), () => inserirDepois({ id: proximoId(doc), tipo: "tabela", celulas: [["", "", ""], ["", "", ""], ["", "", ""]], cabecalho: true })),
      botao("Inserir forma", t("Forma"), () => inserirDepois({ id: proximoId(doc), tipo: "forma", forma: "retangulo-arredondado", largura: 60, altura: 30, preenchimento: "#DBEAFE", contorno: "#1F2937", espessura: 1, alinhamento: "centro" })),
      botao("Inserir gráfico", t("Gráfico"), () => inserirDepois({
        id: proximoId(doc), tipo: "grafico", grafico: "colunas", titulo: "", rotulos: [`${t("Item")} 1`, `${t("Item")} 2`, `${t("Item")} 3`],
        series: [{ nome: `${t("Série")} 1`, valores: [3, 5, 2] }], largura: 150, altura: 90, alinhamento: "centro",
      })),
      botao("Inserir linha divisória", t("Divisor"), () => inserirDepois({ id: proximoId(doc), tipo: "divisor" })),
      botao("Inserir quebra de página", t("Quebra de página"), () => inserirDepois({ id: proximoId(doc), tipo: "quebra" }))),
  );

  function atualizarBarra() {
    for (const c of controles) c.atualizar();
    const f = formatoAtual();
    if (document.activeElement !== corDoTexto) corDoTexto.value = (f.cor ?? "#000000").toLowerCase();
  }

  // ------------------------------------------------ arquivos

  function trocarDocumento(novoDoc: Documento, nome: string) {
    doc = validarDocumento(novoDoc) as Documento;
    nomeDoArquivo = nome;
    historico = [];
    futuro = [];
    selecao = null;
    objeto = null;
    todos = false;
    pendente = null;
    ultimoParagrafo = doc.blocos.find((b) => b.tipo === "paragrafo")?.id ?? "";
    desenhar();
    marcarSujo(false);
    const primeiro = doc.blocos.find((b) => b.tipo === "paragrafo");
    if (primeiro) focar(primeiro.id, 0);
  }

  function novo() {
    if (sujo && !confirm(t("Descartar as mudanças não salvas e começar um documento novo?"))) return;
    trocarDocumento(documentoNovo() as Documento, "");
    avisar(t("Documento novo."));
  }

  function abrirArquivo(arquivo: ArquivoAberto) {
    try {
      trocarDocumento(abrirDocumento(arquivo.nome, arquivo.bytes, arquivo.texto), arquivo.nome);
      avisar(`${t("Aberto")}: ${arquivo.nome}`);
    } catch (erro) {
      avisar(erro instanceof Error ? t(erro.message) : String(erro));
    }
  }

  async function abrirEscolhido() {
    if (sujo && !confirm(t("Descartar as mudanças não salvas e abrir outro documento?"))) return;
    if (ponte.abrir) {
      const arquivo = await ponte.abrir();
      if (arquivo) abrirArquivo(arquivo);
      return;
    }
    campoDeArquivo.value = "";
    campoDeArquivo.click();
  }
  campoDeArquivo.addEventListener("change", async () => {
    const f = campoDeArquivo.files?.[0];
    if (f) abrirArquivo({ nome: f.name, bytes: new Uint8Array(await f.arrayBuffer()) });
  });

  async function escolherImagem() {
    campoDeImagem.value = "";
    campoDeImagem.click();
  }
  campoDeImagem.addEventListener("change", () => { const f = campoDeImagem.files?.[0]; if (f) void inserirImagem(f); });

  const nomeBase = () => (doc.titulo || nomeDoArquivo.replace(/\.[^.]+$/, "") || "documento").replace(/[\\/:*?"<>|]+/g, " ").trim().slice(0, 120) || "documento";

  async function salvar(tipo: "sltdoc" | "docx" | "html") {
    try {
      if (tipo === "sltdoc") await ponte.salvar(`${nomeBase()}.sltdoc`, "application/json", gravarSltdoc(doc));
      else if (tipo === "docx") await ponte.salvar(`${nomeBase()}.docx`, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", gravarDocx(doc));
      else await ponte.salvar(`${nomeBase()}.html`, "text/html", gravarHtml(doc));
      if (tipo === "sltdoc" || tipo === "docx") marcarSujo(false);
      avisar(t(tipo === "sltdoc" ? "Projeto salvo." : tipo === "docx" ? "Documento do Word salvo. Ele reabre aqui com toda a edição." : "HTML salvo."));
    } catch (erro) {
      if (erro instanceof DOMException && erro.name === "AbortError") return;
      avisar(erro instanceof Error ? erro.message : String(erro));
    }
  }

  function imprimir() {
    const html = paraHtml(doc);
    if (ponte.imprimir) { ponte.imprimir(html, doc.titulo); return; }
    const quadro = el("iframe", { class: "slt-doc-impressao", title: t("Impressão"), srcdoc: html });
    quadro.addEventListener("load", () => {
      quadro.contentWindow?.focus();
      quadro.contentWindow?.print();
      setTimeout(() => quadro.remove(), 60_000);
    });
    raiz.append(quadro);
    avisar(t("Na janela de impressão, escolha “Salvar como PDF” para gerar o PDF."));
  }

  const atalhos = (e: KeyboardEvent) => {
    if (!raiz.contains(e.target as Node) || !(e.ctrlKey || e.metaKey) || e.altKey) return;
    const k = e.key.toLowerCase();
    const acao: Record<string, () => void> = {
      b: () => alternar("negrito"), i: () => alternar("italico"), u: () => alternar("sublinhado"),
      z: () => (e.shiftKey ? refazer() : desfazer()), y: refazer, s: () => void salvar("sltdoc"), p: imprimir,
    };
    if (acao[k]) {
      if ((k === "z" || k === "y") && (e.target as HTMLElement).closest("input:not([type=color]),select,[data-celula]")) return;
      e.preventDefault();
      if (k === "z" || k === "y") {
        const ativo = document.activeElement as HTMLElement | null;
        const campo = ativo?.closest<HTMLElement>("[data-editavel]");
        if (campo) lerParagrafo(campo, false);
      }
      acao[k]();
    }
  };
  raiz.addEventListener("keydown", atalhos);
  const aoSair = (e: BeforeUnloadEvent) => { if (sujo) { e.preventDefault(); e.returnValue = ""; } };
  window.addEventListener("beforeunload", aoSair);

  if (opcoes.arquivo) abrirArquivo(opcoes.arquivo);
  else trocarDocumento(documentoNovo() as Documento, "");

  return {
    abrir: abrirArquivo,
    documento: () => JSON.parse(JSON.stringify(doc)) as Documento,
    sujo: () => sujo,
    desmontar: () => {
      document.removeEventListener("selectionchange", aoMudarSelecao);
      window.removeEventListener("beforeunload", aoSair);
      raiz.replaceChildren();
    },
  };
}
