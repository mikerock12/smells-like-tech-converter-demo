"use client";

import { Texto, AtributosTraduzidos, useTexto } from "@/app/IdiomaDoSite";
import { useEffect, useState } from "react";
import { matchesProjectSearch } from "@/packages/cloud-sync-contracts/index.mjs";

/** Pesquisa de projetos dos estúdios: sem acentos nem maiúsculas, todas as palavras (a mesma regra do SLT Cloud). */
export function PesquisaDeProjetos({ valor, mudar }: { valor: string; mudar: (v: string) => void }) {
  return (
    <AtributosTraduzidos atributos={["placeholder","aria-label"]}><input
      type="search"
      className="estudio__pesquisa"
      placeholder="Pesquisar projetos"
      aria-label="Pesquisar projetos"
      value={valor}
      onChange={(e) => mudar(e.target.value)}
      style={{ inlineSize: "100%", maxInlineSize: 420, marginBlockEnd: 8 }}
    /></AtributosTraduzidos>
  );
}

export const combinaComAPesquisa = (titulo: string, pesquisa: string): boolean => matchesProjectSearch(titulo, pesquisa);

type Alvo = { id: string; titulo: string };

/**
 * Excluir pela lista de um estúdio, vinculado ao SLT Cloud: "Só deste navegador" (o projeto continua na nuvem e
 * nos outros aparelhos) ou "Do SLT Cloud também" (Lixeira de 90 dias, sai de todos os aparelhos). Projeto que
 * nunca chegou à nuvem só sai deste navegador.
 */
export function DialogoDeExclusaoNoEstudio({ alvo, apagarLocal, aoConcluir, cancelar }: {
  alvo: Alvo;
  apagarLocal: () => Promise<void>;
  aoConcluir: (mensagem: string) => void;
  cancelar: () => void;
}) {
  const t = useTexto();
  const [estado, setEstado] = useState<{ naNuvem: boolean; conhecido: boolean; conectado: boolean } | null>(null);
  const [ocupado, setOcupado] = useState(false);

  useEffect(() => {
    let vivo = true;
    void (async () => {
      try {
        const { getWebCloudSyncEngine, CloudSyncEngine } = await import("@/lib/cloud-sync/engine");
        const engine = getWebCloudSyncEngine();
        const p = await engine.findActiveProject(alvo.id);
        if (vivo) setEstado({ naNuvem: Boolean(p && CloudSyncEngine.isInCloud(p)), conhecido: Boolean(p), conectado: engine.session.authenticated });
      } catch {
        if (vivo) setEstado({ naNuvem: false, conhecido: false, conectado: false });
      }
    })();
    const fechar = (e: KeyboardEvent) => { if (e.key === "Escape") cancelar(); };
    window.addEventListener("keydown", fechar);
    return () => { vivo = false; window.removeEventListener("keydown", fechar); };
  }, [alvo.id, cancelar]);

  if (!estado) return null;

  const agir = async (modo: "aqui" | "nuvem" | "local") => {
    setOcupado(true);
    try {
      const { getWebCloudSyncEngine } = await import("@/lib/cloud-sync/engine");
      const engine = getWebCloudSyncEngine();
      if (modo === "aqui") {
        if (!(await engine.removeFromDevice(alvo.id))) {
          aoConcluir(`“${alvo.titulo}” ainda tem alterações sem enviar. Sincronize antes de tirar só deste navegador.`);
          return;
        }
        await apagarLocal().catch(() => undefined);
        aoConcluir(`“${alvo.titulo}” saiu deste navegador e continua guardado no SLT Cloud.`);
      } else if (modo === "nuvem") {
        await engine.moveToTrashAndRemoveLocal(alvo.id);
        await apagarLocal().catch(() => undefined);
        if (estado.conectado) void engine.syncNow().catch(() => undefined);
        aoConcluir(`“${alvo.titulo}” foi para a Lixeira do SLT Cloud (90 dias) e sai de todos os aparelhos.`);
      } else {
        if (estado.conhecido) await engine.moveToTrashAndRemoveLocal(alvo.id).catch(() => undefined);
        await apagarLocal();
        aoConcluir(`“${alvo.titulo}” foi apagado deste navegador.`);
      }
    } catch (e) {
      aoConcluir(t("Não foi possível excluir: {0}", t(e instanceof Error ? e.message : String(e))));
    } finally {
      setOcupado(false);
    }
  };

  return (
    <div style={{ position: "fixed", inset: 0, display: "grid", placeItems: "center", zIndex: 60, padding: 16 }}>
      <div role="presentation" onClick={cancelar} style={{ position: "absolute", inset: 0, background: "rgba(0,0,0,0.6)" }} />
      <div role="dialog" aria-modal="true" aria-labelledby="slt-excluir-estudio"
        style={{ position: "relative", background: "#1c1c22", color: "inherit", borderRadius: 12, padding: "1.25rem", maxWidth: 460, width: "100%", display: "grid", gap: "0.75rem", border: "1px solid rgba(255,255,255,0.15)" }}>
        <h3 id="slt-excluir-estudio" style={{ margin: 0 }}><Texto mensagem={"Excluir “"} />{alvo.titulo}”?</h3>
        {estado.naNuvem ? (
          <>
            <p style={{ margin: 0 }}><strong><Texto mensagem={"Só deste navegador:"} /></strong><Texto mensagem={" apaga a cópia salva aqui. O projeto continua no SLT Cloud e nos seus outros aparelhos."} /></p>
            <p style={{ margin: 0 }}><strong><Texto mensagem={"Do SLT Cloud também:"} /></strong><Texto mensagem={" vai para a Lixeira por 90 dias e sai de todos os aparelhos."} /></p>
          </>
        ) : (
          <p style={{ margin: 0 }}><Texto mensagem={"Este projeto ainda não está no SLT Cloud. Ele será apagado deste navegador, com as gravações dele."} /></p>
        )}
        <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "flex-end" }}>
          <button type="button" className="button" onClick={cancelar} disabled={ocupado}><Texto mensagem={"Cancelar"} /></button>
          {estado.naNuvem ? (
            <>
              <button type="button" className="button" disabled={ocupado} onClick={() => void agir("aqui")}><Texto mensagem={"Só deste navegador"} /></button>
              <button type="button" className="button button--primary" disabled={ocupado} onClick={() => void agir("nuvem")}><Texto mensagem={"Do SLT Cloud também"} /></button>
            </>
          ) : (
            <button type="button" className="button button--primary" disabled={ocupado} onClick={() => void agir("local")}><Texto mensagem={"Excluir deste navegador"} /></button>
          )}
        </div>
      </div>
    </div>
  );
}
