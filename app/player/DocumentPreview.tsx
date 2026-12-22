"use client";

import { useMemo, useState } from "react";
import { Texto, useTexto } from "../IdiomaDoSite";

const pageSize = 12000;

function splitPages(text: string) {
  const pages: string[] = [];
  for (let start = 0; start < text.length;) {
    let end = Math.min(start + pageSize, text.length);
    if (end < text.length) {
      const lineEnd = text.lastIndexOf("\n", end - 1);
      if (lineEnd >= start + pageSize / 2) end = lineEnd + 1;
      else if ((text.charCodeAt(end) & 0xfc00) === 0xdc00) --end;
    }
    pages.push(text.slice(start, end));
    start = end;
  }
  return pages;
}

export default function DocumentPreview({ text }: { text: string }) {
  const pages = useMemo(() => splitPages(text), [text]);
  const [index, setIndex] = useState(0);
  const traduz = useTexto();
  return <section className="slt-document">
    <p><Texto mensagem="Prévia de texto. A apresentação pode diferir do documento original." /></p>
    {pages.length > 1 && <div className="slt-player-toolbar">
      <button disabled={index === 0} onClick={() => setIndex(index - 1)}><Texto mensagem="Página anterior" /></button>
      <output aria-live="polite">{index + 1} / {pages.length}</output>
      <button disabled={index + 1 >= pages.length} onClick={() => setIndex(index + 1)}><Texto mensagem="Próxima página" /></button>
    </div>}
    <textarea aria-label={traduz("Texto do documento")} readOnly spellCheck={false} value={pages[index]} rows={14} />
  </section>;
}
