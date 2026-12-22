"use client";

import { useEffect, useState } from "react";
import { probeBrowserBackends, type BrowserBackendMatrix } from "@/lib/player/backends";
import { PlayerBridgeClient, type PlayerBridgeStatus } from "@/lib/player/plugin-bridge";
import { detectPwaCapabilities, type PwaCapabilities } from "@/lib/player/pwa-launch";
import { Texto, useTexto } from "../IdiomaDoSite";

interface PlayerBackendsPanelProps {
  onOpenFiles: (files: File[]) => void;
}

/**
 * Diagnóstico de backends do navegador (§13 / P12.2), capacidades PWA (P12.1) e ponte do plugin (P12.3).
 */
export default function PlayerBackendsPanel({ onOpenFiles }: PlayerBackendsPanelProps) {
  const t = useTexto();
  const [open, setOpen] = useState(false);
  const [matrix, setMatrix] = useState<BrowserBackendMatrix | null>(null);
  const [pwa, setPwa] = useState<PwaCapabilities | null>(null);
  const [bridge, setBridge] = useState<PlayerBridgeStatus | null>(null);
  const [bridgeBusy, setBridgeBusy] = useState(false);
  const [bridgeMessage, setBridgeMessage] = useState("");

  useEffect(() => {
    if (!open) return;
    let active = true;
    queueMicrotask(() => {
      if (active) setPwa(detectPwaCapabilities());
    });
    void probeBrowserBackends().then((result) => {
      if (active) setMatrix(result);
    });
    const client = new PlayerBridgeClient();
    void client.consultarStatus().then((status) => {
      if (active) setBridge(status);
    });
    return () => { active = false; };
  }, [open]);

  const openFromPlugin = async () => {
    setBridgeBusy(true);
    setBridgeMessage("");
    try {
      const client = new PlayerBridgeClient();
      const chosen = await client.escolherArquivoAutorizado();
      if (!chosen) return;
      const file = await client.abrirArquivoAutorizado(chosen.escolha, chosen.nome);
      onOpenFiles([file]);
      setBridgeMessage(t("Arquivo aberto pela ponte local."));
    } catch (error) {
      setBridgeMessage(error instanceof Error ? error.message : t("Não foi possível abrir pela ponte local."));
    } finally {
      setBridgeBusy(false);
    }
  };

  return (
    <details
      className="slt-customize"
      aria-label={t("Compatibilidade e plugin")}
      onToggle={(e) => setOpen((e.currentTarget as HTMLDetailsElement).open)}
    >
      <summary><Texto mensagem="Compatibilidade e plugin" /></summary>
      {open && (
        <div className="slt-customize-grid">
          <div className="slt-customize-group">
            <h3><Texto mensagem="Motores do navegador" /></h3>
            {!matrix && <p role="status"><Texto mensagem="Verificando capacidades do navegador…" /></p>}
            {matrix && (
              <>
                <p>
                  <Texto mensagem="Caminho recomendado" />:{" "}
                  <strong>{matrix.recommendedTier}</strong>
                  {" · "}
                  WebCodecs: <strong>{matrix.advancedAvailable ? t("Disponível") : t("Indisponível")}</strong>
                  {" · "}
                  WASM: <strong>{matrix.fallbackWasmAvailable ? t("Disponível") : t("Indisponível")}</strong>
                </p>
                <div className="slt-backends-table-wrap">
                  <table className="slt-backends-table" aria-label={t("Matriz de codecs do navegador")}>
                    <thead>
                      <tr>
                        <th>Codec</th>
                        <th>canPlayType</th>
                        <th>MediaCapabilities</th>
                        <th>WebCodecs</th>
                        <th>Backend</th>
                      </tr>
                    </thead>
                    <tbody>
                      {matrix.codecs.map((codec) => (
                        <tr key={codec.id}>
                          <td>{codec.id}</td>
                          <td>{codec.canPlayType || "—"}</td>
                          <td>{codec.mediaCapabilitiesSupported === null ? "—" : codec.mediaCapabilitiesSupported ? "OK" : "Não"}</td>
                          <td>{codec.webCodecsSupported === null ? "—" : codec.webCodecsSupported ? "OK" : "Não"}</td>
                          <td>{codec.selectedTier}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}
          </div>

          <div className="slt-customize-group">
            <h3><Texto mensagem="PWA e ponte local" /></h3>
            {pwa && (
              <p>
                PWA: {pwa.standalone ? t("Instalada") : t("Navegador")}
                {" · "}launchQueue: {pwa.launchQueue ? "OK" : "—"}
                {" · "}Media Session: {pwa.mediaSession ? "OK" : "—"}
                {" · "}PiP: {pwa.pictureInPicture ? "OK" : "—"}
              </p>
            )}
            {bridge && (
              <p role="status" data-bridge-state={bridge.estado}>
                <Texto mensagem="Plugin local" />: <strong>{bridge.estado}</strong>
                {bridge.estado === "pronto"
                  ? ` · v${bridge.apresentacao.versao} · ${bridge.capacidades.comandos.join(", ")}`
                  : ` · ${bridge.motivo}`}
              </p>
            )}
            {bridge?.estado === "pronto" && (
              <div className="slt-player-toolbar">
                <button type="button" disabled={bridgeBusy} onClick={() => void openFromPlugin()}>
                  <Texto mensagem="Abrir arquivo pelo plugin" />
                </button>
              </div>
            )}
            {bridgeMessage && <p role="status">{bridgeMessage}</p>}
          </div>
        </div>
      )}
    </details>
  );
}
