"use client";

import { useEffect, useRef, useState } from "react";
import type { PDFDocumentProxy, PDFPageProxy, TextLayer } from "pdfjs-dist";
import { Texto } from "../IdiomaDoSite";

const tidyText = (text: string) => text.normalize("NFKC").toLowerCase().replace(/\s+/gu, " ");

async function pageContains(page: PDFPageProxy, query: string, signal: AbortSignal) {
  const reader = page.streamTextContent().getReader();
  let found = false;
  let tail = "";
  try {
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done) return found;
      // PDF.js owns the worker stream. Drain the current page even after a match
      // or cancel so that its terminal message can close the stream normally.
      if (found || signal.aborted) continue;
      for (const item of chunk.value.items) {
        if (!("str" in item)) continue;
        const text = tidyText(tail + item.str + (item.hasEOL ? " " : ""));
        if (text.includes(query)) { found = true; break; }
        tail = text.slice(-query.length);
      }
    }
  } finally {
    reader.releaseLock();
  }
}

export default function PdfPreview({ file }: { file: Blob }) {
  const [document, setDocument] = useState<PDFDocumentProxy>();
  const [page, setPage] = useState(1);
  const [zoom, setZoom] = useState(1);
  const [rotation, setRotation] = useState(0);
  const [error, setError] = useState("");
  const [query, setQuery] = useState("");
  const [searching, setSearching] = useState(false);
  const [matches, setMatches] = useState<number[] | null>(null);
  const [searchError, setSearchError] = useState("");
  const search = useRef<AbortController>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const layer = useRef<HTMLDivElement>(null);
  const frame = useRef<HTMLDivElement>(null);
  // Barra da seleção: aparece sobre o texto selecionado (arrastando o mouse ou o dedo) com Copiar e Selecionar tudo.
  const [selected, setSelected] = useState<{ x: number; y: number; text: string } | null>(null);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    const update = () => {
      const box = frame.current;
      const text = layer.current;
      const current = window.getSelection();
      if (!box || !text || !current || current.isCollapsed || current.rangeCount === 0) { setSelected(null); return; }
      const range = current.getRangeAt(0);
      if (!text.contains(range.commonAncestorContainer)) { setSelected(null); return; }
      const value = current.toString();
      if (!value.trim()) { setSelected(null); return; }
      const area = range.getBoundingClientRect();
      const origin = box.getBoundingClientRect();
      setCopied(false);
      setSelected({ x: area.left - origin.left + box.scrollLeft + area.width / 2, y: area.top - origin.top + box.scrollTop, text: value });
    };
    window.document.addEventListener("selectionchange", update);
    return () => window.document.removeEventListener("selectionchange", update);
  }, []);

  const copySelection = () => {
    const value = window.getSelection()?.toString() || selected?.text || "";
    if (!value) return;
    void navigator.clipboard?.writeText(value).then(() => setCopied(true)).catch(() => undefined);
  };
  const selectAllText = () => {
    const text = layer.current;
    const current = window.getSelection();
    if (!text || !current) return;
    const range = window.document.createRange();
    range.selectNodeContents(text);
    current.removeAllRanges();
    current.addRange(range);
  };
  const library = useRef<typeof import("pdfjs-dist/legacy/build/pdf.mjs")>(null);

  useEffect(() => {
    let active = true;
    let close: (() => Promise<void>) | undefined;
    void Promise.all([import("pdfjs-dist/legacy/build/pdf.mjs"), import("pdfjs-dist/legacy/build/pdf.worker.min.mjs?url"), file.arrayBuffer()]).then(async ([pdf, worker, bytes]) => {
      if (!active) return;
      library.current = pdf;
      pdf.GlobalWorkerOptions.workerSrc = worker.default;
      const task = pdf.getDocument({ data: new Uint8Array(bytes), cMapUrl: "/motores/pdfjs/cmaps/", cMapPacked: true,
        standardFontDataUrl: "/motores/pdfjs/standard_fonts/", wasmUrl: "/motores/pdfjs/wasm/",
        maxImageSize: 16 * 1024 * 1024, enableXfa: false, useWasm: true,
      });
      close = () => task.destroy();
      const doc = await task.promise;
      if (active) setDocument(doc);
    }).catch(() => { if (active) setError("PDF inválido, incompatível ou protegido por senha."); });
    return () => {
      active = false;
      search.current?.abort();
      search.current = null;
      void close?.().catch(() => undefined);
    };
  }, [file]);

  useEffect(() => {
    if (!document || !canvas.current || !layer.current || !frame.current) return;
    const target = canvas.current;
    const text = layer.current;
    const box = frame.current;
    let active = true;
    let cancel: (() => void) | undefined;
    let selection: TextLayer | undefined;
    void document.getPage(page).then(async (current) => {
      if (!active) return;
      const angle = (current.rotate + rotation) % 360;
      const base = current.getViewport({ scale: 1, rotation: angle });
      // O tamanho na tela segue o zoom; a resolução do canvas inclui a densidade da tela.
      const css = Math.min(zoom, 4096 / Math.max(base.width, base.height));
      const shown = current.getViewport({ scale: css, rotation: angle });
      const density = Math.min(Math.min(devicePixelRatio || 1, 2), 4096 / Math.max(shown.width, shown.height));
      const viewport = current.getViewport({ scale: css * density, rotation: angle });
      if (viewport.width < 1 || viewport.height < 1) throw new Error("PDF viewport");
      target.width = Math.ceil(viewport.width);
      target.height = Math.ceil(viewport.height);
      target.style.width = `${Math.floor(shown.width)}px`;
      target.style.height = `${Math.floor(shown.height)}px`;
      box.style.width = `${Math.floor(shown.width)}px`;
      box.style.height = `${Math.floor(shown.height)}px`;
      box.style.setProperty("--total-scale-factor", String(css));
      box.style.setProperty("--scale-factor", String(css));
      const task = current.render({ canvas: target, viewport });
      cancel = () => task.cancel();
      await task.promise;
      text.replaceChildren();
      const pdf = library.current;
      if (!active || !pdf) return;
      selection = new pdf.TextLayer({ textContentSource: current.streamTextContent(), container: text, viewport: shown });
      await selection.render();
    }).catch(() => { if (active) setError("Não foi possível renderizar esta página."); });
    return () => { active = false; cancel?.(); selection?.cancel(); };
  }, [document, page, zoom, rotation]);

  /** Imprime o arquivo original pelo visualizador de PDF do navegador. */
  function print() {
    const url = URL.createObjectURL(file.slice(0, file.size, "application/pdf"));
    const host = window.document.createElement("iframe");
    host.style.cssText = "position:fixed;inset:auto;width:1px;height:1px;opacity:0;border:0";
    host.title = "PDF";
    host.src = url;
    const cleanup = () => { host.remove(); URL.revokeObjectURL(url); };
    host.onload = () => {
      try { host.contentWindow?.focus(); host.contentWindow?.print(); }
      catch { window.open(url, "_blank", "noopener"); }
      setTimeout(cleanup, 60_000);
    };
    window.document.body.append(host);
  }

  function goTo(value: number) {
    setError("");
    setPage(value);
  }

  async function findText() {
    const needle = tidyText(query).trim();
    if (!document || !needle || search.current) return;
    const run = new AbortController();
    search.current = run;
    setSearching(true);
    setMatches(null);
    setSearchError("");
    try {
      const found: number[] = [];
      for (let index = 1; index <= document.numPages && !run.signal.aborted; index++) {
        const current = await document.getPage(index);
        if (!run.signal.aborted && await pageContains(current, needle, run.signal)) found.push(index);
      }
      if (!run.signal.aborted) {
        setMatches(found);
        if (found.length) goTo(found[0]);
      }
    } catch {
      if (!run.signal.aborted) setSearchError("Não foi possível buscar no PDF.");
    } finally {
      if (search.current === run) {
        search.current = null;
        setSearching(false);
      }
    }
  }

  return <div className="slt-pdf">
    {error && <p role="alert"><Texto mensagem={error} /></p>}
    <div className="slt-player-toolbar">
      <button disabled={page <= 1} onClick={() => goTo(page - 1)}><Texto mensagem="Página anterior" /></button>
      <output aria-live="polite">{document ? `${page} / ${document.numPages}` : "…"}</output>
      <button disabled={!document || page === document.numPages} onClick={() => goTo(page + 1)}><Texto mensagem="Próxima página" /></button>
      <button disabled={!document || zoom <= .5} onClick={() => setZoom(zoom - .25)}>−</button>
      <button disabled={!document || zoom >= 3} onClick={() => setZoom(zoom + .25)}>+</button>
      <button disabled={!document} onClick={() => setRotation((rotation + 90) % 360)}><Texto mensagem="Girar" /></button>
      <button disabled={!document} onClick={print}><Texto mensagem="Imprimir" /></button>
      <button disabled={!document} onClick={copySelection}><Texto mensagem="Copiar seleção" /></button>
      <button disabled={!document} onClick={selectAllText}><Texto mensagem="Selecionar tudo" /></button>
    </div>
    <form className="slt-player-toolbar" onSubmit={(event) => { event.preventDefault(); void findText(); }}>
      <label><Texto mensagem="Buscar no PDF" /><input type="search" maxLength={256} value={query} onChange={(event) => setQuery(event.target.value)} /></label>
      <button disabled={!document || !query.trim() || searching}><Texto mensagem="Buscar" /></button>
      {searching && <button type="button" onClick={() => search.current?.abort()}><Texto mensagem="Cancelar" /></button>}
      {matches !== null && (matches.length ? <label><Texto mensagem="Páginas encontradas" />
        <select value={matches.includes(page) ? page : ""} onChange={(event) => goTo(Number(event.target.value))}>
          <option value="" disabled>—</option>
          {matches.map((result) => <option key={result} value={result}>{result}</option>)}
        </select>
      </label> : <output><Texto mensagem="Nenhum resultado" /></output>)}
      {searchError && <p role="alert"><Texto mensagem={searchError} /></p>}
    </form>
    <div ref={frame} className="slt-pdf-page" hidden={!document || !!error}>
      <canvas ref={canvas} aria-label={`PDF ${page}`} />
      <div ref={layer} className="textLayer" />
      {selected && <div className="slt-pdf-selection" role="toolbar" aria-label="Texto selecionado"
        style={{ left: `${selected.x}px`, top: `${Math.max(0, selected.y - 48)}px` }}
        onPointerDown={(event) => event.preventDefault()}>
        <button type="button" onClick={copySelection}><Texto mensagem={copied ? "Copiado" : "Copiar"} /></button>
        <button type="button" onClick={selectAllText}><Texto mensagem="Selecionar tudo" /></button>
      </div>}
    </div>
  </div>;
}
