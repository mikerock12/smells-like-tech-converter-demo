"use client";

import { useEffect, useState } from "react";
import { Texto } from "./IdiomaDoSite";
import { retomarSincronizacaoInterrompida } from "@/lib/cloud-sync/ao-salvar";
import {
  assinarEstadoDeRecuperacao,
  cancelarTodosAtivos,
  consumirTrabalhoRecuperavel,
  descartarTrabalhosRecuperaveis,
  descreverTrabalhos,
  destinoDeRetomada,
  interromperParaContinuarDepois,
  listarTrabalhosAtivosNaAba,
  obterTrabalhosRecuperaveis,
  resumoTrabalhosAtivosNaAba,
  type TrabalhoRecuperavel,
} from "@/lib/recuperacao";

/**
 * Proteção global do site/PWA contra perda acidental de trabalho:
 *
 * 1) Ao abrir/recarregar após fechamento abrupto ou pausa proposital, detecta processos
 *    pendentes no diário de recuperação e pergunta se deseja continuar de onde parou.
 * 2) Enquanto há processos ativos na aba, ativa `beforeunload` para fechamento da aba/janela
 *    e intercepta cliques em links internos com diálogo explícito entre:
 *    - Pausar para continuar depois e sair
 *    - Cancelar o trabalho e sair
 *    - Continuar rodando
 */
/** A sincronização do SLT Cloud não prende a saída: ela retoma sozinha na próxima abertura. */
function ativosQuePerguntam(): TrabalhoRecuperavel[] {
  return listarTrabalhosAtivosNaAba().filter((item) => item.kind !== "cloud-sync" && item.kind !== "cloud-backup");
}

export default function GuardaDeRecuperacao() {
  const [recuperaveis, setRecuperaveis] = useState<TrabalhoRecuperavel[]>([]);
  const [navegacaoPendente, setNavegacaoPendente] = useState<{ href: string; descricao: string } | null>(null);

  // 1) Verificação inicial de trabalhos interrompidos ou pausados ao abrir/recarregar a página.
  useEffect(() => {
    if (typeof window === "undefined") return;
    const params = new URLSearchParams(window.location.search);
    if (params.has("retomar")) return;

    const timer = window.setTimeout(() => {
      const todos = obterTrabalhosRecuperaveis();
      // Sincronização e backup do SLT Cloud retomam sozinhos, sem o aviso de "fechado inesperadamente".
      const nuvem = todos.filter((item) => item.kind === "cloud-sync" || item.kind === "cloud-backup");
      for (const item of nuvem) consumirTrabalhoRecuperavel(item.id);
      if (nuvem.length > 0) retomarSincronizacaoInterrompida();
      const pendentes = todos.filter((item) => !nuvem.includes(item));
      if (pendentes.length > 0) {
        setRecuperaveis(pendentes);
      }
    }, 0);
    return () => window.clearTimeout(timer);
  }, []);

  // 2) Trava nativa beforeunload + interceptação de saída por links internos enquanto houver trabalho ativo.
  useEffect(() => {
    if (typeof window === "undefined") return;

    const onBeforeUnload = (event: BeforeUnloadEvent) => {
      if (ativosQuePerguntam().length === 0) return;
      event.preventDefault();
      event.returnValue = "";
    };

    const onDocumentClick = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
        return;
      }
      if (ativosQuePerguntam().length === 0) return;

      const target = event.target instanceof Element ? event.target.closest("a[href]") : null;
      if (!(target instanceof HTMLAnchorElement)) return;
      if (target.target === "_blank" || target.hasAttribute("download")) return;

      const rawHref = target.getAttribute("href");
      if (!rawHref || rawHref.startsWith("#") || rawHref.startsWith("javascript:") || rawHref.startsWith("mailto:")) {
        return;
      }

      let destino: URL;
      try {
        destino = new URL(target.href, window.location.href);
      } catch {
        return;
      }
      if (destino.href === window.location.href) return;

      event.preventDefault();
      event.stopPropagation();
      setNavegacaoPendente({
        href: destino.href,
        descricao: resumoTrabalhosAtivosNaAba() || "processo em andamento",
      });
    };

    window.addEventListener("beforeunload", onBeforeUnload);
    document.addEventListener("click", onDocumentClick, true);
    const unsub = assinarEstadoDeRecuperacao(() => {
      if (ativosQuePerguntam().length === 0) {
        setNavegacaoPendente(null);
      }
    });

    return () => {
      window.removeEventListener("beforeunload", onBeforeUnload);
      document.removeEventListener("click", onDocumentClick, true);
      unsub();
    };
  }, []);

  if (recuperaveis.length === 0 && !navegacaoPendente) {
    return null;
  }

  const foiQueda = recuperaveis.some((r) => r.status === "running");

  return (
    <>
      {recuperaveis.length > 0 && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="slt-recovery-title"
          style={{
            position: "fixed",
            inset: 0,
            zIndex: 9999,
            background: "rgba(7, 7, 10, 0.78)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: "1rem",
          }}
        >
          <div
            style={{
              width: "100%",
              maxWidth: 480,
              background: "#16161d",
              color: "#f3f3f5",
              border: "1px solid rgba(255, 193, 7, 0.45)",
              borderRadius: 14,
              padding: "1.25rem",
              boxShadow: "0 20px 48px rgba(0, 0, 0, 0.55)",
              display: "grid",
              gap: "0.9rem",
            }}
          >
            <h2 id="slt-recovery-title" style={{ margin: 0, fontSize: "1.15rem" }}>
              <Texto
                mensagem={
                  foiQueda
                    ? "O aplicativo foi fechado inesperadamente"
                    : "Trabalho pausado para continuar depois"
                }
              />
            </h2>
            <p style={{ margin: 0, lineHeight: 1.5, color: "#d5d5de" }}>
              {foiQueda ? (
                <Texto mensagem="A página foi fechada inesperadamente enquanto executava:" />
              ) : (
                <Texto mensagem="Há um processo pausado para continuar depois:" />
              )}{" "}
              <strong>{descreverTrabalhos(recuperaveis)}</strong>.{" "}
              <Texto mensagem={foiQueda ? "Deseja continuar de onde parou?" : "Deseja retomar agora?"} />
            </p>
            <div style={{ display: "flex", gap: "0.65rem", flexWrap: "wrap", justifyContent: "flex-end" }}>
              <button
                type="button"
                className="button"
                onClick={() => {
                  descartarTrabalhosRecuperaveis();
                  setRecuperaveis([]);
                }}
              >
                <Texto mensagem="Descartar" />
              </button>
              <button
                type="button"
                className="button button--primary"
                onClick={() => {
                  const destino = destinoDeRetomada(recuperaveis);
                  const primeiro = recuperaveis[0];
                  // Para estúdios sem ?retomar=<id>, consumimos antes de redirecionar para não reexibir o alerta.
                  if (primeiro && primeiro.kind !== "conversion") {
                    consumirTrabalhoRecuperavel(primeiro.id);
                  }
                  setRecuperaveis([]);
                  window.location.assign(destino);
                }}
              >
                <Texto mensagem="Continuar agora" />
              </button>
            </div>
          </div>
        </div>
      )}

      {navegacaoPendente && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="slt-close-guard-title"
          style={{
            position: "fixed",
            inset: 0,
            zIndex: 10000,
            background: "rgba(7, 7, 10, 0.78)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: "1rem",
          }}
        >
          <div
            style={{
              width: "100%",
              maxWidth: 500,
              background: "#16161d",
              color: "#f3f3f5",
              border: "1px solid rgba(255, 122, 24, 0.55)",
              borderRadius: 14,
              padding: "1.25rem",
              boxShadow: "0 20px 48px rgba(0, 0, 0, 0.55)",
              display: "grid",
              gap: "0.9rem",
            }}
          >
            <h2 id="slt-close-guard-title" style={{ margin: 0, fontSize: "1.15rem" }}>
              <Texto mensagem="Trabalho em andamento" />
            </h2>
            <p style={{ margin: 0, lineHeight: 1.5, color: "#d5d5de" }}>
              <Texto mensagem="O aplicativo está trabalhando em segundo plano em" />{" "}
              <strong>“{navegacaoPendente.descricao}”</strong>.{" "}
              <Texto mensagem="Deseja pausar para continuar depois e sair, cancelar o trabalho e sair, ou continuar rodando?" />
            </p>
            <div style={{ display: "grid", gap: "0.55rem" }}>
              <button
                type="button"
                className="button button--primary"
                onClick={() => {
                  const href = navegacaoPendente.href;
                  interromperParaContinuarDepois();
                  setNavegacaoPendente(null);
                  window.location.assign(href);
                }}
              >
                <Texto mensagem="Pausar p/ continuar depois e sair" />
              </button>
              <button
                type="button"
                className="button"
                onClick={() => {
                  const href = navegacaoPendente.href;
                  cancelarTodosAtivos();
                  setNavegacaoPendente(null);
                  window.location.assign(href);
                }}
              >
                <Texto mensagem="Cancelar e sair" />
              </button>
              <button
                type="button"
                className="button"
                style={{ opacity: 0.9 }}
                onClick={() => setNavegacaoPendente(null)}
              >
                <Texto mensagem="Continuar rodando" />
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
