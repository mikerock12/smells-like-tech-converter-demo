"use client";

import { useState } from "react";
import { playerCapabilities } from "@/lib/player/protocol";
import { fetchRemoteFile, validateRemoteUrl } from "@/lib/player/remote";
import type { LocalPlayerMetrics } from "@/lib/player/metrics";
import { PluginClient } from "@/lib/plugin/cliente";
import { Texto, useTexto } from "../IdiomaDoSite";

type Capability = { state: string; reason?: string };
type CapabilityMap = Record<string, Capability>;
type CapabilitySet = { platform: string; backend: string; [group: string]: string | CapabilityMap };

function CapabilityDetails({ origin, set }: { origin: string; set: CapabilitySet }) {
  return <details>
    <summary>{origin}</summary>
    {Object.entries(set).filter(([key]) => !["platform", "backend"].includes(key)).map(([group, entries]) => {
      if (typeof entries === "string") return null;
      return <section key={group}>
        <strong>{group}</strong>
        <ul>{Object.entries(entries).map(([name, capability]) => <li key={name}><code>{name}</code>: {capability.state}{capability.reason ? ` — ${capability.reason}` : ""}</li>)}</ul>
      </section>;
    })}
  </details>;
}

export default function PlayerTechnical({ onOpen, metrics }: { onOpen: (file: File) => void; metrics: LocalPlayerMetrics }) {
  const t = useTexto();
  const [open, setOpen] = useState(false);
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [capabilities, setCapabilities] = useState<{ local: CapabilitySet; plugin?: CapabilitySet }>();
  const [, refresh] = useState(0);

  const showCapabilities = async () => {
    const local = await playerCapabilities<CapabilitySet>("web", "html-media");
    const plugin = new PluginClient();
    const status = await plugin.procurar();
    const bridge = status.situacao === "ligado" && status.apresentacao.player?.capabilities
      ? await plugin.playerCapabilities().then((value) => value as unknown as CapabilitySet).catch(() => undefined) : undefined;
    setCapabilities({ local, plugin: bridge });
  };

  const openRemote = async () => {
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      validateRemoteUrl(url.trim());
      let file: File;
      try { file = await fetchRemoteFile(url.trim()); }
      catch (failure) {
        if (!(failure instanceof Error) || !failure.message.startsWith("CapabilityUnavailable")) throw failure;
        const plugin = new PluginClient();
        const status = await plugin.procurar();
        if (status.situacao !== "ligado" || !status.apresentacao.player?.fontesRemotas) {
          throw new Error("Para abrir um domínio remoto com DNS validado, vincule o plugin. Um IP público pode ser aberto diretamente quando o CORS permitir.");
        }
        file = await plugin.playerRemote(url.trim());
      }
      onOpen(file);
      setUrl("");
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : "Não foi possível abrir a URL remota.");
    } finally { setBusy(false); }
  };

  const exportDiagnostic = () => {
    const blob = new Blob([JSON.stringify(metrics.diagnostic(), null, 2)], { type: "application/json" });
    const href = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = href;
    anchor.download = "slt-player-diagnostico.json";
    anchor.click();
    setTimeout(() => URL.revokeObjectURL(href), 1000);
  };

  return <section className="slt-technical" aria-label={t("Informações técnicas")}>
    <button aria-expanded={open} onClick={() => { const next = !open; setOpen(next); if (next) { refresh((value) => value + 1); void showCapabilities().catch((failure) => setError(failure instanceof Error ? failure.message : "Erro ao consultar capabilities.")); } }}>
      <Texto mensagem="Informações técnicas" />
    </button>
    {open && <div className="slt-technical-panel">
      <form onSubmit={(event) => { event.preventDefault(); void openRemote(); }}>
        <label><Texto mensagem="Abrir URL HTTP(S) pública" />
          <input type="url" value={url} maxLength={2048} placeholder="https://exemplo.com/midia" onChange={(event) => setUrl(event.target.value)} />
        </label>
        <button type="submit" disabled={busy || !url.trim()}><Texto mensagem={busy ? "Baixando…" : "Abrir URL"} /></button>
      </form>
      <small><Texto mensagem="Sem cookies nem abertura automática. Redes locais e privadas são bloqueadas; cada redirect e DNS é revalidado." /></small>
      {error && <p role="alert"><Texto mensagem={error} /></p>}
      <div className="slt-metrics">
        <strong><Texto mensagem="Métricas locais" /></strong>
        {(["openUs", "lastSeekUs", "droppedFrames", "bufferedBytes", "estimatedMemoryBytes"] as const).map((key) => <span key={key}><code>{key}</code>: {metrics.snapshot()[key] ?? "—"}</span>)}
        <div>
          <button onClick={() => refresh((value) => value + 1)}><Texto mensagem="Atualizar métricas" /></button>
          <button onClick={exportDiagnostic}><Texto mensagem="Exportar diagnóstico" /></button>
        </div>
      </div>
      {capabilities && <div className="slt-capabilities">
        <CapabilityDetails origin="Web · HTMLMediaElement" set={capabilities.local} />
        {capabilities.plugin && <CapabilityDetails origin="Plugin · Windows" set={capabilities.plugin} />}
      </div>}
    </div>}
  </section>;
}
