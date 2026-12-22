"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { caretPosition, TextHistory } from "@/lib/player/history";
import { LANG, languageOf, SEARCH, STATUS, textTools, type TextStats, type Token } from "@/lib/player/text-tools";
import { Texto, useTexto } from "../IdiomaDoSite";
import { CodeLayer, CsvTable, HIGHLIGHT_CHARS, HIGHLIGHT_LINES, MarkdownPreview } from "./TextViews";

type Props = {
  name: string;
  text: string;
  readOnly: boolean;
  onChange(value: string): void;
  onSave(): void;
};

const jsonFile = /\.(json|geojson|webmanifest)$/i;
const SETTINGS = "slt-player-editor";
const themes = ["escuro", "claro", "contraste"] as const;
type Theme = (typeof themes)[number];
type View = "text" | "table" | "preview";

function settings(): { size: number; theme: Theme } {
  try {
    const saved = JSON.parse(localStorage.getItem(SETTINGS) ?? "{}") as { size?: number; theme?: Theme };
    return { size: Math.min(32, Math.max(10, Number(saved.size) || 15)), theme: themes.includes(saved.theme as Theme) ? saved.theme as Theme : "escuro" };
  } catch { return { size: 15, theme: "escuro" }; }
}

/**
 * Editor de texto do Player: desfazer/refazer, localizar e substituir, ir à
 * linha, contagem, JSON, numeração, realce, tabela CSV, prévia Markdown, zoom e tema.
 */
export default function TextEditor({ name, text, readOnly, onChange, onSave }: Props) {
  const t = useTexto();
  const area = useRef<HTMLTextAreaElement>(null);
  const lineInput = useRef<HTMLInputElement>(null);
  const [history] = useState(() => new TextHistory(text));
  const [, setVersion] = useState(0);
  const [query, setQuery] = useState("");
  const [replacement, setReplacement] = useState("");
  const [regex, setRegex] = useState(false);
  const [ignoreCase, setIgnoreCase] = useState(true);
  const [wholeWord, setWholeWord] = useState(false);
  const [found, setRanges] = useState<[number, number][]>([]);
  const [current, setCurrent] = useState(-1);
  const [notice, setNotice] = useState<{ message: string; parts?: (string | number)[] }>();
  const [stats, setStats] = useState<TextStats>();
  const [caret, setCaret] = useState({ line: 1, column: 1 });
  const [wrap, setWrap] = useState(true);
  const [line, setLine] = useState("");
  const [look, setLook] = useState(settings);
  const [tokens, setTokens] = useState<Token[]>([]);
  const [scroll, setScroll] = useState({ top: 0, left: 0 });
  const language = languageOf(name);
  const [view, setView] = useState<View>("text");
  const lineCount = useMemo(() => { let count = 1; for (let i = text.indexOf("\n"); i >= 0; i = text.indexOf("\n", i + 1)) ++count; return count; }, [text]);
  const layered = text.length <= HIGHLIGHT_CHARS && lineCount <= HIGHLIGHT_LINES;
  const ranges = query ? found : [];
  const flags = (regex ? SEARCH.regex : 0) | (ignoreCase ? SEARCH.ignoreCase : 0) | (wholeWord ? SEARCH.wholeWord : 0);

  // Mudanças externas (como restaurar um rascunho) também entram no histórico.
  if (history.current !== text) history.record(text, 0, false);

  const change = useCallback((value: string, group: boolean) => {
    history.record(value, Date.now(), group);
    setVersion((version) => version + 1);
    onChange(value);
  }, [history, onChange]);

  const select = useCallback((start: number, end: number) => {
    const element = area.current;
    if (!element) return;
    element.blur();
    element.setSelectionRange(start, end);
    element.focus();
    setCaret(caretPosition(element.value, start));
  }, []);

  useEffect(() => {
    const timer = setTimeout(() => { void textTools.stats(text).then(setStats, () => setStats(undefined)); }, 400);
    return () => clearTimeout(timer);
  }, [text]);

  useEffect(() => { try { localStorage.setItem(SETTINGS, JSON.stringify(look)); } catch { /* armazenamento indisponível */ } }, [look]);

  useEffect(() => {
    if (!layered || language === LANG.plain) return;
    let active = true;
    const timer = setTimeout(() => {
      void textTools.highlight(text, language, 0, 0xffffffff).then((next) => { if (active) setTokens(next); }, () => { if (active) setTokens([]); });
    }, 150);
    return () => { active = false; clearTimeout(timer); };
  }, [text, language, layered]);

  const zoom = (delta: number) => setLook((value) => ({ ...value, size: delta ? Math.min(32, Math.max(10, value.size + delta)) : 15 }));

  useEffect(() => {
    if (!query) return;
    let active = true;
    const timer = setTimeout(() => {
      void textTools.find(text, query, flags).then((found) => {
        if (!active) return;
        setRanges(found.ranges);
        setCurrent(-1);
        if (found.status === STATUS.invalidPattern) setNotice({ message: "Expressão inválida. O Player aceita expressões sem retrovisores nem lookaround." });
        else if (found.status === STATUS.limit) setNotice({ message: "Mostrando as primeiras {0} ocorrências.", parts: [found.ranges.length.toLocaleString()] });
        else setNotice(undefined);
      }, (failure: unknown) => { if (active) setNotice({ message: failure instanceof Error ? failure.message : "A busca falhou." }); });
    }, 250);
    return () => { active = false; clearTimeout(timer); };
  }, [text, query, flags]);

  const go = (direction: 1 | -1) => {
    if (!ranges.length) return;
    const from = area.current?.selectionStart ?? 0;
    let next: number;
    if (direction === 1) {
      next = ranges.findIndex(([start]) => start > from || (start === from && current === -1));
      if (next < 0) next = 0;
    } else {
      next = ranges.length - 1;
      while (next >= 0 && ranges[next][0] >= from) --next;
      if (next < 0) next = ranges.length - 1;
    }
    setCurrent(next);
    select(...ranges[next]);
  };

  const replace = async (all: boolean) => {
    if (readOnly || !query) return;
    const only = all ? undefined : current;
    if (!all && (only === undefined || only < 0)) { go(1); return; }
    try {
      const result = await textTools.replace(text, query, replacement, flags, only);
      if (result.status === STATUS.invalidPattern) { setNotice({ message: "Expressão inválida. O Player aceita expressões sem retrovisores nem lookaround." }); return; }
      if (result.status === STATUS.limit || result.text === undefined) { setNotice({ message: "O resultado passaria do limite do editor e não foi aplicado." }); return; }
      change(result.text, false);
      setNotice({ message: "{0} substituições.", parts: [result.count.toLocaleString()] });
      if (!all && only !== undefined) {
        const start = ranges[only][0];
        requestAnimationFrame(() => select(start, start));
      }
    } catch (failure) { setNotice({ message: failure instanceof Error ? failure.message : "A substituição falhou." }); }
  };

  const goToLine = async () => {
    const target = Number(line);
    if (!Number.isFinite(target) || target < 1) return;
    try {
      const { offset } = await textTools.line(text, target);
      select(offset, offset);
    } catch (failure) { setNotice({ message: failure instanceof Error ? failure.message : "Não foi possível ir à linha." }); }
  };

  const json = async (format: boolean) => {
    try {
      const result = await textTools.json(text, 2);
      if (result.status === STATUS.invalidJson) {
        setNotice({ message: "JSON inválido na linha {0}, coluna {1}.", parts: [result.line ?? 0, result.column ?? 0] });
        const position = await textTools.line(text, result.line ?? 1);
        const offset = position.offset + [...text.slice(position.offset).split("\n")[0]].slice(0, (result.column ?? 1) - 1).join("").length;
        select(offset, offset);
      } else if (result.status === STATUS.limit || result.text === undefined) {
        setNotice({ message: "O resultado passaria do limite do editor e não foi aplicado." });
      } else if (format && !readOnly) {
        change(result.text, false);
        setNotice({ message: "JSON formatado." });
      } else {
        setNotice({ message: "JSON válido." });
      }
    } catch (failure) { setNotice({ message: failure instanceof Error ? failure.message : "Não foi possível ler o JSON." }); }
  };

  const restore = (value: string | undefined) => { if (value !== undefined) { setVersion((version) => version + 1); onChange(value); } };
  const undo = () => restore(history.undo());
  const redo = () => restore(history.redo());

  return <>
    <div className="slt-player-toolbar slt-text-tools">
      <button disabled={readOnly || !history.canUndo} onClick={undo}><Texto mensagem="Desfazer" /></button>
      <button disabled={readOnly || !history.canRedo} onClick={redo}><Texto mensagem="Refazer" /></button>
      <label><Texto mensagem="Localizar" /> <input type="search" value={query} onChange={(e) => setQuery(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); go(e.shiftKey ? -1 : 1); } }} /></label>
      <label><Texto mensagem="Substituir por" /> <input type="text" value={replacement} readOnly={readOnly} onChange={(e) => setReplacement(e.target.value)} /></label>
      <label><input type="checkbox" checked={regex} onChange={(e) => setRegex(e.target.checked)} /> <Texto mensagem="Expressão regular" /></label>
      <label><input type="checkbox" checked={!ignoreCase} onChange={(e) => setIgnoreCase(!e.target.checked)} /> <Texto mensagem="Diferenciar maiúsculas" /></label>
      <label><input type="checkbox" checked={wholeWord} onChange={(e) => setWholeWord(e.target.checked)} /> <Texto mensagem="Palavra inteira" /></label>
      <button disabled={!ranges.length} onClick={() => go(-1)}><Texto mensagem="Anterior" /></button>
      <button disabled={!ranges.length} onClick={() => go(1)}><Texto mensagem="Próxima" /></button>
      <button disabled={readOnly || !ranges.length} onClick={() => void replace(false)}><Texto mensagem="Substituir" /></button>
      <button disabled={readOnly || !ranges.length} onClick={() => void replace(true)}><Texto mensagem="Substituir tudo" /></button>
      {query && <output aria-label={t("Ocorrências")}>{current >= 0 ? `${current + 1} / ${ranges.length}` : ranges.length}</output>}
    </div>
    <div className="slt-player-toolbar slt-text-tools">
      <label><Texto mensagem="Ir à linha" /> <input ref={lineInput} type="number" min={1} value={line} onChange={(e) => setLine(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); void goToLine(); } }} /></label>
      <button disabled={!line} onClick={() => void goToLine()}><Texto mensagem="Ir" /></button>
      <label><input type="checkbox" checked={wrap} onChange={(e) => setWrap(e.target.checked)} /> <Texto mensagem="Quebra automática de linha" /></label>
      {jsonFile.test(name) && <>
        <button onClick={() => void json(false)}><Texto mensagem="Validar JSON" /></button>
        <button disabled={readOnly} onClick={() => void json(true)}><Texto mensagem="Formatar JSON" /></button>
      </>}
      <button aria-label={t("Diminuir fonte")} onClick={() => zoom(-1)}>A−</button>
      <output aria-label={t("Tamanho da fonte")}>{Math.round(look.size / 15 * 100)}%</output>
      <button aria-label={t("Aumentar fonte")} onClick={() => zoom(1)}>A+</button>
      <label><Texto mensagem="Tema do editor" /> <select value={look.theme} onChange={(e) => setLook({ ...look, theme: e.target.value as Theme })}>
        <option value="escuro">{t("Escuro")}</option><option value="claro">{t("Claro")}</option><option value="contraste">{t("Alto contraste")}</option>
      </select></label>
      {(language === LANG.csv || language === LANG.markdown) && <div role="group" aria-label={t("Modo de exibição")} className="slt-player-toolbar">
        <button aria-pressed={view === "text"} onClick={() => setView("text")}><Texto mensagem="Texto" /></button>
        {language === LANG.csv && <button aria-pressed={view === "table"} onClick={() => setView("table")}><Texto mensagem="Tabela" /></button>}
        {language === LANG.markdown && <button aria-pressed={view === "preview"} onClick={() => setView("preview")}><Texto mensagem="Prévia" /></button>}
      </div>}
      <output aria-label={t("Posição do cursor")}><Texto mensagem="Linha {0}, coluna {1}" partes={[caret.line, caret.column]} /></output>
      {stats && <output aria-label={t("Contagem")}><Texto mensagem="{0} linhas · {1} palavras · {2} caracteres" partes={[stats.lines.toLocaleString(), stats.words.toLocaleString(), stats.characters.toLocaleString()]} /></output>}
    </div>
    {notice && <p className="slt-alert" role="status"><Texto mensagem={notice.message} partes={notice.parts} /></p>}
    {!layered && <p className="slt-alert" role="status"><Texto mensagem="Numeração e realce desligados em textos acima de {0} linhas ou 512 KiB." partes={[HIGHLIGHT_LINES.toLocaleString()]} /></p>}
    {view === "table" && <CsvTable text={text} readOnly={readOnly} onEdit={(value) => change(value, false)} />}
    {view === "preview" && <MarkdownPreview text={text} />}
    <div className={`slt-code${layered ? " slt-code-layered" : ""}`} data-theme={look.theme} data-wrap={wrap ? "soft" : "off"} hidden={view !== "text"}
      style={{ fontSize: `${look.size}px`, ["--gutter" as string]: `${String(lineCount).length + 1}ch` }}>
      {layered && <CodeLayer text={text} tokens={language === LANG.plain ? [] : tokens} scroll={scroll} wrap={wrap} lines={lineCount} />}
      <textarea ref={area} aria-label="Texto" spellCheck={false} readOnly={readOnly} value={text} wrap={wrap ? "soft" : "off"}
        maxLength={2 * 1024 * 1024}
        onScroll={(e) => setScroll({ top: e.currentTarget.scrollTop, left: e.currentTarget.scrollLeft })}
        onChange={(e) => change(e.target.value, true)}
        onSelect={(e) => setCaret(caretPosition(e.currentTarget.value, e.currentTarget.selectionStart))}
        onKeyDown={(e) => {
          const key = e.key.toLowerCase();
          if (!(e.ctrlKey || e.metaKey)) return;
          if (key === "s") { e.preventDefault(); onSave(); }
          else if (key === "z" && !e.shiftKey && !readOnly) { e.preventDefault(); undo(); }
          else if ((key === "y" || (key === "z" && e.shiftKey)) && !readOnly) { e.preventDefault(); redo(); }
          else if (key === "g") { e.preventDefault(); lineInput.current?.focus(); }
          else if (key === "=" || key === "+") { e.preventDefault(); zoom(1); }
          else if (key === "-") { e.preventDefault(); zoom(-1); }
          else if (key === "0") { e.preventDefault(); zoom(0); }
        }} />
    </div>
  </>;
}
