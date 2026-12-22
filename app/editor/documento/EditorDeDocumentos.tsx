"use client";

import { useEffect, useRef } from "react";

import { Texto, useTexto } from "@/app/IdiomaDoSite";
import type { ControleDoEditor } from "@/lib/documento/editor";

/** O editor de documentos no site: o mesmo código que os apps carregam na WebView. */
export default function EditorDeDocumentos() {
  const raiz = useRef<HTMLDivElement>(null);
  const t = useTexto();
  const traduz = useRef(t);
  useEffect(() => { traduz.current = t; }, [t]);

  useEffect(() => {
    let controle: ControleDoEditor | undefined;
    let cancelado = false;
    void Promise.all([import("@/lib/documento/editor"), import("@/lib/documento/entrega")]).then(([{ montarEditor }, { pegarDoPlayer }]) => {
      if (cancelado || !raiz.current) return;
      controle = montarEditor(raiz.current, {
        traduz: (s) => traduz.current(s),
        arquivo: pegarDoPlayer(),
        ponte: {
          async salvar(nome, tipo, bytes) {
            const blob = new Blob([bytes as Uint8Array<ArrayBuffer>], { type: tipo });
            const janela = window as unknown as { showSaveFilePicker?: (o: unknown) => Promise<{ createWritable(): Promise<{ write(b: Blob): Promise<void>; close(): Promise<void> }> }> };
            if (janela.showSaveFilePicker) {
              const destino = await janela.showSaveFilePicker({ suggestedName: nome });
              const escrita = await destino.createWritable();
              await escrita.write(blob);
              await escrita.close();
              return;
            }
            const url = URL.createObjectURL(blob);
            const a = document.createElement("a");
            a.href = url;
            a.download = nome;
            a.click();
            setTimeout(() => URL.revokeObjectURL(url), 30_000);
          },
        },
      });
    });
    return () => { cancelado = true; controle?.desmontar(); };
  }, []);

  return (
    <main className="editor-documento">
      <h1 className="editor-documento__titulo"><Texto mensagem={"Editor de documentos"} /></h1>
      <p className="editor-documento__dica"><Texto mensagem={"Tudo fica neste aparelho: nada é enviado. Salve o projeto (.sltdoc) para continuar depois, ou exporte para Word, PDF e HTML."} /></p>
      <div ref={raiz} />
    </main>
  );
}
