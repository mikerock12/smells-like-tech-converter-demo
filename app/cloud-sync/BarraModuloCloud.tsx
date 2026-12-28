"use client";

import { Texto } from "@/app/IdiomaDoSite";
import { useState } from "react";
import { getWebCloudSyncEngine } from "@/lib/cloud-sync/engine";

interface BarraModuloCloudProps {
  moduleId: string;
  moduleLabel: string;
  onSaveProject?: () => Promise<{ title: string; state: Record<string, unknown>; assets?: Array<{ role: string; mime: string; bytes: Uint8Array; originalName?: string }>; projectId?: string } | null>;
}

/**
 * Barra compacta e acessível que integra qualquer módulo Web ao SLT Cloud Sync:
 * Meus projetos, Salvar, Sincronizar, Backup portátil e Lixeira filtrada do módulo.
 */
export function BarraModuloCloud({ moduleId, moduleLabel, onSaveProject }: BarraModuloCloudProps) {
  const [status, setStatus] = useState<string | null>(null);
  const [salvando, setSalvando] = useState(false);

  const salvar = async () => {
    if (!onSaveProject) return;
    setSalvando(true);
    setStatus(null);
    try {
      const payload = await onSaveProject();
      if (!payload) return;
      const engine = getWebCloudSyncEngine();
      await engine.refreshSession();
      const res = await engine.saveProjectLocal({
        projectId: payload.projectId,
        moduleId,
        title: payload.title,
        state: payload.state,
        assets: payload.assets,
      });
      if (engine.session.authenticated && !engine.session.deletionPending) {
        await engine.syncNow();
        setStatus(`"${res.project.title}" salvo e sincronizado no SLT Cloud.`);
      } else if (engine.session.deletionPending) {
        setStatus(`"${res.project.title}" salvo localmente. A sincronização está pausada porque a exclusão da conta está pendente.`);
      } else {
        setStatus(`"${res.project.title}" salvo localmente (pronto para backup .sltbackup ou Google Drive).`);
      }
    } catch (e) {
      setStatus(e instanceof Error ? e.message : "Erro ao salvar no SLT Cloud.");
    } finally {
      setSalvando(false);
    }
  };

  return (
    <div
      role="region"
      aria-label={`SLT Cloud — ${moduleLabel}`}
      style={{ display: "flex", flexWrap: "wrap", alignItems: "center", gap: 8, padding: "0.45rem 0.75rem", borderRadius: 8, border: "1px solid rgba(255,255,255,0.12)", fontSize: "0.85rem" }}
    >
      <strong><Texto mensagem={"SLT Cloud"} /></strong>
      <a className="button" href={`/cloud-sync?aba=projetos&modulo=${encodeURIComponent(moduleId)}`}><Texto mensagem={"Meus projetos"} /></a>
      {onSaveProject && (
        <button type="button" className="button" disabled={salvando} onClick={salvar}>
          {(salvando ? <Texto mensagem={"Salvando…"} /> : <Texto mensagem={"Salvar no SLT Cloud"} />)}
        </button>
      )}
      <a className="button" href={`/cloud-sync?aba=backup&modulo=${encodeURIComponent(moduleId)}`}><Texto mensagem={"Exportar backup"} /></a>
      <a className="button" href={`/cloud-sync?aba=lixeira&modulo=${encodeURIComponent(moduleId)}`}><Texto mensagem={"Lixeira (90d)"} /></a>
      {status && <span role="status" style={{ opacity: 0.9 }}><Texto mensagem={status} /></span>}
    </div>
  );
}
