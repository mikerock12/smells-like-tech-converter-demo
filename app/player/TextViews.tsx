"use client";

import { useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { BLOCK, RUN, textTools, type CsvWindow, type MarkdownBlock, type MarkdownRun, type Token } from "@/lib/player/text-tools";
import { Texto } from "../IdiomaDoSite";

/** Acima destes limites a camada de realce e numeração é desligada para manter a digitação fluida. */
export const HIGHLIGHT_CHARS = 512 * 1024;
export const HIGHLIGHT_LINES = 20_000;
export const CSV_PAGE = 100;
export const LARGE_PAGE = 256 * 1024;

const kinds = ["", "keyword", "string", "number", "comment", "key", "tag", "punct", "time"];

/**
 * Camada sob o `textarea`: números de linha e realce de sintaxe. Ela repete o
 * texto com a mesma fonte, largura e quebra, então cada linha fica alinhada ao
 * texto editável que está por cima.
 */
export function CodeLayer({ text, tokens, scroll, wrap, lines: count }: { text: string; tokens: Token[]; scroll: { top: number; left: number }; wrap: boolean; lines: number }) {
  const layer = useRef<HTMLPreElement>(null);
  const gutter = useRef<HTMLPreElement>(null);
  useEffect(() => {
    if (layer.current) {
      layer.current.scrollTop = scroll.top;
      layer.current.scrollLeft = scroll.left;
    }
    if (gutter.current) gutter.current.scrollTop = scroll.top;
  }, [scroll, wrap]);
  // Sem quebra, cada linha ocupa uma linha visual: a numeração fica numa coluna fixa.
  const numbers = useMemo(() => wrap ? "" : Array.from({ length: count }, (_, index) => index + 1).join("\n"), [wrap, count]);
  const lines = useMemo(() => {
    const rows: ReactNode[] = [];
    let offset = 0;
    let next = 0;
    const parts = text.split("\n");
    parts.forEach((line, index) => {
      const end = offset + line.length;
      const spans: ReactNode[] = [];
      let cursor = offset;
      while (next < tokens.length && tokens[next][1] <= offset) ++next;
      for (let i = next; i < tokens.length && tokens[i][0] < end; ++i) {
        const start = Math.max(tokens[i][0], offset);
        const stop = Math.min(tokens[i][1], end);
        if (start > cursor) spans.push(text.slice(cursor, start));
        if (stop > start) spans.push(<span key={i} className={`slt-tk-${kinds[tokens[i][2]] ?? ""}`}>{text.slice(start, stop)}</span>);
        cursor = Math.max(cursor, stop);
      }
      if (end > cursor) spans.push(text.slice(cursor, end));
      rows.push(<div key={index} className="slt-code-line" data-line={index + 1}>{spans.length ? spans : " "}</div>);
      offset = end + 1;
    });
    return rows;
  }, [text, tokens]);
  return <>
    <pre ref={layer} className="slt-code-layer" aria-hidden="true">{lines}</pre>
    {!wrap && <pre ref={gutter} className="slt-code-gutter" aria-hidden="true">{numbers}</pre>}
  </>;
}

function cells(runs: MarkdownRun[]) {
  const out: MarkdownRun[][] = [];
  for (const run of runs) {
    if (run.style & RUN.cell || !out.length) out.push([]);
    out[out.length - 1].push(run);
  }
  return out;
}

function Run({ run }: { run: MarkdownRun }) {
  let node: ReactNode = run.text;
  if (run.style & RUN.url) return <small className="slt-md-url">{run.text}</small>;
  if (run.style & RUN.code) node = <code>{node}</code>;
  if (run.style & RUN.strike) node = <del>{node}</del>;
  if (run.style & RUN.italic) node = <em>{node}</em>;
  if (run.style & RUN.bold) node = <strong>{node}</strong>;
  if (run.style & RUN.link) node = <span className="slt-md-link">{node}</span>;
  return node;
}

const runs = (list: MarkdownRun[]) => list.map((run, index) => <Run key={index} run={run} />);

/**
 * Prévia Markdown montada a partir de blocos do núcleo, nunca de HTML. HTML do
 * documento aparece como texto, imagens viram uma etiqueta e links mostram o
 * endereço sem abrir nem baixar nada.
 */
export function MarkdownPreview({ text }: { text: string }) {
  const [blocks, setBlocks] = useState<MarkdownBlock[]>();
  const [limited, setLimited] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    const timer = setTimeout(() => {
      textTools.markdown(text).then((result) => {
        if (!active) return;
        setBlocks(result.blocks);
        setLimited(result.status !== 0);
        setError("");
      }, () => { if (active) setError("Não foi possível montar a prévia."); });
    }, 200);
    return () => { active = false; clearTimeout(timer); };
  }, [text]);
  if (error) return <p className="slt-alert" role="alert"><Texto mensagem={error} /></p>;
  if (!blocks) return <p role="status">…</p>;
  const out: ReactNode[] = [];
  for (let index = 0; index < blocks.length; ++index) {
    const block = blocks[index];
    if (block.kind === BLOCK.row) {
      const rows: MarkdownBlock[] = [];
      while (index < blocks.length && blocks[index].kind === BLOCK.row) rows.push(blocks[index++]);
      --index;
      out.push(<table key={index}><tbody>{rows.map((row, r) => <tr key={r}>{cells(row.runs).map((cell, c) =>
        row.level ? <th key={c}>{runs(cell)}</th> : <td key={c}>{runs(cell)}</td>)}</tr>)}</tbody></table>);
      continue;
    }
    const content = runs(block.runs);
    const level = Math.min(6, block.level + 1);
    if (block.kind === BLOCK.heading) out.push(level === 2 ? <h2 key={index}>{content}</h2> : level === 3 ? <h3 key={index}>{content}</h3>
      : level === 4 ? <h4 key={index}>{content}</h4> : level === 5 ? <h5 key={index}>{content}</h5> : <h6 key={index}>{content}</h6>);
    else if (block.kind === BLOCK.item) out.push(<p key={index} className="slt-md-item" style={{ paddingInlineStart: `${block.level * 1.25}em` }}>{content}</p>);
    else if (block.kind === BLOCK.quote) out.push(<blockquote key={index} style={{ marginInlineStart: `${block.level}em` }}>{content}</blockquote>);
    else if (block.kind === BLOCK.code) {
      const [language, ...body] = block.runs[0]?.style & RUN.url ? block.runs : [undefined, ...block.runs];
      out.push(<pre key={index} data-language={language?.text}><code>{body.map((run) => run?.text).join("")}</code></pre>);
    } else if (block.kind === BLOCK.rule) out.push(<hr key={index} />);
    else out.push(<p key={index}>{content}</p>);
  }
  return <article className="slt-markdown" aria-label="Prévia Markdown">
    {limited && <p className="slt-alert"><Texto mensagem="O documento é grande demais para a prévia completa. Mostrando o início." /></p>}
    {out}
  </article>;
}

/** Tabela CSV/TSV paginada. Cada célula editada troca só os bytes daquela célula no texto. */
export function CsvTable({ text, readOnly, onEdit }: { text: string; readOnly: boolean; onEdit(value: string): void }) {
  const [first, setFirst] = useState(0);
  const [page, setPage] = useState<CsvWindow>();
  const [notice, setNotice] = useState("");
  useEffect(() => {
    let active = true;
    textTools.csv(text, 0, first, CSV_PAGE).then((result) => {
      if (!active) return;
      setPage(result);
      setNotice(result.status === 0 ? "" : "A tabela é grande demais para esta página.");
    }, () => { if (active) setNotice("Não foi possível ler a tabela."); });
    return () => { active = false; };
  }, [text, first]);
  const commit = async (row: number, column: number, value: string, before: string) => {
    if (readOnly || value === before || !page) return;
    const result = await textTools.csvSet(text, page.delimiter, row, column, value).catch(() => undefined);
    if (result?.text !== undefined) onEdit(result.text);
    else setNotice("Não foi possível alterar a célula.");
  };
  if (!page) return <p role="status">…</p>;
  const columns = Array.from({ length: page.columns }, (_, index) => index);
  const delimiter = page.delimiter === 9 ? "TAB" : String.fromCharCode(page.delimiter);
  return <div className="slt-csv">
    <div className="slt-player-toolbar">
      <button disabled={first === 0} onClick={() => setFirst(Math.max(0, first - CSV_PAGE))}><Texto mensagem="Linhas anteriores" /></button>
      <output><Texto mensagem="Linhas {0}–{1} de {2}" partes={[page.total ? first + 1 : 0, first + page.rows.length, page.total]} /></output>
      <button disabled={first + CSV_PAGE >= page.total} onClick={() => setFirst(first + CSV_PAGE)}><Texto mensagem="Próximas linhas" /></button>
      <output><Texto mensagem="Separador: {0}" partes={[delimiter]} /></output>
    </div>
    {notice && <p className="slt-alert" role="status"><Texto mensagem={notice} /></p>}
    <div className="slt-csv-scroll"><table>
      <thead><tr><th scope="col">#</th>{columns.map((column) => <th key={column} scope="col">{column + 1}</th>)}</tr></thead>
      <tbody>{page.rows.map((row, r) => <tr key={first + r}><th scope="row">{first + r + 1}</th>{columns.map((column) => {
        const value = row[column] ?? "";
        return <td key={`${first + r}:${column}:${value}`}>{readOnly ? value
          : <input aria-label={`${first + r + 1}:${column + 1}`} defaultValue={value}
            onBlur={(event) => void commit(first + r, column, event.currentTarget.value, value)}
            onKeyDown={(event) => { if (event.key === "Enter") event.currentTarget.blur(); if (event.key === "Escape") { event.currentTarget.value = value; event.currentTarget.blur(); } }} />}</td>;
      })}</tr>)}</tbody>
    </table></div>
  </div>;
}

/** Começo seguro de uma página UTF-8: pula bytes de continuação no início. */
function utf8Start(bytes: Uint8Array) {
  let start = 0;
  while (start < Math.min(3, bytes.length) && (bytes[start] & 0xc0) === 0x80) ++start;
  return start;
}

/**
 * Leitura paginada de textos grandes demais para o editor. Cada página lê só
 * uma fatia do arquivo, então o tamanho total não pesa na memória.
 */
export function LargeText({ file, format }: { file: Blob; format: number }) {
  const pages = Math.max(1, Math.ceil(file.size / LARGE_PAGE));
  const [page, setPage] = useState(0);
  const [content, setContent] = useState("");
  const [target, setTarget] = useState("");
  const [error, setError] = useState("");
  const wide = format === 0x403 || format === 0x404 ? 2 : format >= 0x405 ? 4 : 1;
  useEffect(() => {
    let active = true;
    const begin = page * LARGE_PAGE - (page * LARGE_PAGE) % wide;
    const end = Math.min(file.size, begin + LARGE_PAGE + 4);
    file.slice(begin, end).arrayBuffer().then((buffer) => {
      if (!active) return;
      let bytes = new Uint8Array(buffer);
      if (wide === 1) {
        bytes = bytes.subarray(utf8Start(bytes));
        // Corta antes de um caractere incompleto no fim da página.
        let stop = Math.min(bytes.length, LARGE_PAGE);
        while (stop < bytes.length && (bytes[stop] & 0xc0) === 0x80) ++stop;
        bytes = bytes.subarray(0, stop);
      } else {
        bytes = bytes.subarray(0, Math.min(bytes.length, LARGE_PAGE) - (Math.min(bytes.length, LARGE_PAGE) % wide));
      }
      const label = format === 0x403 ? "utf-16le" : format === 0x404 ? "utf-16be" : "utf-8";
      if (wide === 4) {
        const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
        const points: number[] = [];
        for (let offset = 0; offset < view.byteLength; offset += 4) {
          const point = view.getUint32(offset, format === 0x405);
          points.push(point <= 0x10ffff && (point < 0xd800 || point > 0xdfff) ? point : 0xfffd);
        }
        setContent(points.map((point) => String.fromCodePoint(point)).join(""));
      } else setContent(new TextDecoder(label).decode(bytes));
      setError("");
    }, () => { if (active) setError("Não foi possível ler esta parte do arquivo."); });
    return () => { active = false; };
  }, [file, page, format, wide]);
  const go = (value: number) => setPage(Math.max(0, Math.min(pages - 1, value)));
  return <div className="slt-large">
    <p><Texto mensagem="Arquivo grande aberto em modo de leitura, uma parte por vez." /></p>
    <div className="slt-player-toolbar">
      <button disabled={page === 0} onClick={() => go(0)}><Texto mensagem="Início" /></button>
      <button disabled={page === 0} onClick={() => go(page - 1)}><Texto mensagem="Parte anterior" /></button>
      <output aria-live="polite"><Texto mensagem="Parte {0} de {1}" partes={[(page + 1).toLocaleString(), pages.toLocaleString()]} /></output>
      <button disabled={page >= pages - 1} onClick={() => go(page + 1)}><Texto mensagem="Próxima parte" /></button>
      <button disabled={page >= pages - 1} onClick={() => go(pages - 1)}><Texto mensagem="Fim" /></button>
      <label><Texto mensagem="Ir à parte" /> <input type="number" min={1} max={pages} value={target} onChange={(event) => setTarget(event.target.value)}
        onKeyDown={(event) => { if (event.key === "Enter") go(Number(target) - 1); }} /></label>
    </div>
    {error && <p className="slt-alert" role="alert"><Texto mensagem={error} /></p>}
    <textarea aria-label="Texto" readOnly value={content} wrap="off" spellCheck={false} />
  </div>;
}

