/** Texto de um PDF inteiro, página a página, para abrir no editor de documentos (o mesmo pdf.js do Player). */
export async function textoDoPdf(bytes: Uint8Array): Promise<string> {
  const [pdf, worker] = await Promise.all([import("pdfjs-dist/legacy/build/pdf.mjs"), import("pdfjs-dist/legacy/build/pdf.worker.min.mjs?url")]);
  pdf.GlobalWorkerOptions.workerSrc = worker.default;
  const tarefa = pdf.getDocument({ data: bytes.slice(), cMapUrl: "/motores/pdfjs/cmaps/", cMapPacked: true,
    standardFontDataUrl: "/motores/pdfjs/standard_fonts/", wasmUrl: "/motores/pdfjs/wasm/", enableXfa: false, useWasm: true });
  try {
    const doc = await tarefa.promise;
    const paginas: string[] = [];
    for (let n = 1; n <= Math.min(doc.numPages, 2000); n += 1) {
      const pagina = await doc.getPage(n);
      const conteudo = await pagina.getTextContent();
      let texto = "";
      for (const item of conteudo.items) {
        if (!("str" in item)) continue;
        texto += item.str;
        if (item.hasEOL) texto += "\n";
        else if (item.str && !item.str.endsWith(" ")) texto += " ";
      }
      paginas.push(texto.replace(/[ \t]+\n/g, "\n").trim());
      pagina.cleanup();
    }
    return paginas.join("\n\n");
  } finally {
    await tarefa.destroy();
  }
}
