"use client";

import { useEffect, useRef, useState } from "react";
import { EVENTO_ATIVIDADE, sincronizarAoAbrirSeDevido, type AtividadeDoSltCloud } from "@/lib/cloud-sync/ao-salvar";

/**
 * Selo discreto no canto da tela enquanto o SLT Cloud trabalha em segundo plano: a sincronização ao
 * abrir o site (conforme o agendamento) e o envio das alterações salvas num estúdio ("A cada
 * alteração"). Não bloqueia nada: só informa; tocar no selo abre a Central do SLT Cloud.
 */
export default function IndicadorSltCloud() {
  const [atividade, setAtividade] = useState<AtividadeDoSltCloud | null>(null);
  const sumir = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    sincronizarAoAbrirSeDevido();
  }, []);

  useEffect(() => {
    const ouvir = (e: Event) => {
      const a = (e as CustomEvent<AtividadeDoSltCloud>).detail;
      if (!a) return;
      if (sumir.current) clearTimeout(sumir.current);
      setAtividade(a);
      if (!a.ativo) sumir.current = setTimeout(() => setAtividade(null), a.erro ? 8000 : 3500);
    };
    window.addEventListener(EVENTO_ATIVIDADE, ouvir);
    return () => {
      window.removeEventListener(EVENTO_ATIVIDADE, ouvir);
      if (sumir.current) clearTimeout(sumir.current);
    };
  }, []);

  if (!atividade) return null;
  const pct = atividade.percentual;
  return (
    <div
      role="status"
      aria-live="polite"
      style={{
        position: "fixed",
        insetInlineEnd: 16,
        insetBlockEnd: 16,
        zIndex: 9000,
        maxInlineSize: 320,
        padding: "8px 12px",
        borderRadius: 10,
        background: "#16161d",
        color: "#f3f3f5",
        border: `1px solid ${atividade.erro ? "rgba(255, 99, 99, 0.6)" : "rgba(255, 140, 0, 0.45)"}`,
        boxShadow: "0 8px 24px rgba(0, 0, 0, 0.45)",
        font: "600 12px/1.4 system-ui, sans-serif",
      }}
    >
      <a href="/cloud-sync" title="Abrir o SLT Cloud" style={{ color: "inherit", textDecoration: "none", display: "block" }}>
        SLT Cloud: {atividade.fase}
        {atividade.ativo && pct !== null ? ` · ${Math.round(pct)}%` : atividade.ativo ? "…" : ""}
      </a>
      {atividade.ativo ? (
        <progress
          max={100}
          value={pct ?? undefined}
          aria-label="Andamento do envio ao SLT Cloud"
          style={{ inlineSize: "100%", blockSize: 4, marginBlockStart: 4 }}
        />
      ) : null}
    </div>
  );
}
