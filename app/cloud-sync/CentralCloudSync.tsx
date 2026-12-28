"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { AtributosTraduzidos, Texto, useTexto } from "@/app/IdiomaDoSite";
import {
  REGISTERED_MODULES,
  TRASH_RETENTION_DAYS,
  matchesProjectSearch,
  type BackupKind,
  type TrashEntry,
} from "@/packages/cloud-sync-contracts/index.mjs";
import {
  getWebCloudSyncEngine,
  type CloudSessionInfo,
  type ConverterStorageBreakdown,
  type TransferProgress,
} from "@/lib/cloud-sync/engine";
import type { DriveQuotaInfo } from "@/lib/cloud-sync/drive-transport";
import type { ClientSyncPreferences, LocalProjectRecord } from "@/lib/cloud-sync/local-store";

type Aba = "conta" | "projetos" | "lixeira" | "backup" | "preferencias";

function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes)) return "—";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GiB`;
}

function formatEta(t: ReturnType<typeof useTexto>, seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || !Number.isFinite(seconds) || seconds <= 0) {
    return t("Calculando tempo restante…");
  }
  const s = Math.ceil(seconds);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  if (h >= 1) return t("~{0}h {1} min restantes", h, m);
  if (m >= 1) return t("~{0} min {1} s restantes", m, rem);
  return t("~{0} s restantes", Math.max(1, rem));
}

function formatDatePtBr(timestampMs: number | null | undefined): string {
  if (!timestampMs || !Number.isFinite(timestampMs)) return "—";
  return new Intl.DateTimeFormat("pt-BR", {
    day: "2-digit",
    month: "2-digit",
    year: "numeric",
    timeZone: "America/Sao_Paulo",
  }).format(new Date(timestampMs));
}

function daysRemaining(t: ReturnType<typeof useTexto>, purgeAfterMs: number, nowMs: number): string {
  const diff = purgeAfterMs - nowMs;
  if (diff <= 0) return t("Vencido (aguardando limpeza)");
  const days = Math.floor(diff / (24 * 3600 * 1000));
  const hours = Math.floor((diff % (24 * 3600 * 1000)) / (3600 * 1000));
  return t("{0}d {1}h restantes", days, hours);
}

const MODULE_LABELS: Record<string, string> = {
  "music-studio": "Estúdio Musical",
  "image-editor": "Estúdio de Imagem",
  "video-studio": "Estúdio de Vídeo",
  "stickers": "Figurinhas",
  "audio-restorer": "Restaurador de Áudio",
  "transcription": "Transcrição",
  "narration-tts": "Narração / TTS",
  "subtitles": "Legendas",
  "pdf-ocr": "PDF e OCR",
  "converter-recipes": "Receitas do Conversor",
};

const SYNC_STATUS_LABELS: Record<string, string> = {
  localOnly: "Somente local",
  dirty: "Alterações pendentes",
  queued: "Na fila de envio",
  uploading: "Enviando ao Drive…",
  committing: "Confirmando revisão…",
  synced: "Sincronizado",
  remoteOnly: "Só na nuvem",
  downloading: "Baixando do Drive…",
  conflict: "Conflito preservado",
  offline: "Offline (fila local)",
  authRequired: "Reautorização necessária",
  quotaExceeded: "Espaço insuficiente no Drive",
  failedRetryable: "Falha temporária (tentar novamente)",
  failedPermanent: "Erro permanente",
  trashed: "Na lixeira",
  purged: "Excluído definitivamente",
};

export function CentralCloudSync() {
  const t = useTexto();
  const engine = useMemo(() => getWebCloudSyncEngine(), []);
  const [nowMs, setNowMs] = useState<number>(() => Date.now());
  const [aba, setAba] = useState<Aba>(() => {
    if (typeof window === "undefined") return "conta";
    const p = new URLSearchParams(window.location.search).get("aba") as Aba | null;
    return p && ["conta", "projetos", "lixeira", "backup", "preferencias"].includes(p) ? p : "conta";
  });
  const [session, setSession] = useState<CloudSessionInfo>(engine.session);
  const [quota, setQuota] = useState<DriveQuotaInfo | null>(engine.quota);
  const [breakdown, setBreakdown] = useState<ConverterStorageBreakdown | null>(null);
  const [projects, setProjects] = useState<LocalProjectRecord[]>([]);
  const [trash, setTrash] = useState<TrashEntry[]>([]);
  const [devices, setDevices] = useState<Array<{ deviceId: string; platform: string; label: string; appVersion: string; lastSeenAt: number; revoked: boolean; current: boolean }>>([]);
  const [prefs, setPrefs] = useState<ClientSyncPreferences | null>(null);
  const [transfer, setTransfer] = useState<TransferProgress | null>(null);
  const [migrationList, setMigrationList] = useState<Array<{ migrationId: string; legacyId: string; title: string; mediaCount: number; estimatedBytes: number; alreadyMigrated: boolean }>>([]);

  // Filtros
  const [filtroModulo, setFiltroModulo] = useState<string>(() => {
    if (typeof window === "undefined") return "todos";
    return new URLSearchParams(window.location.search).get("modulo") ?? "todos";
  });
  const [filtroStatus, setFiltroStatus] = useState<string>("todos");
  const [busca, setBusca] = useState<string>("");
  const [excluindo, setExcluindo] = useState<LocalProjectRecord | null>(null);
  const [selecionadosLixeira, setSelecionadosLixeira] = useState<Set<string>>(new Set());

  // Feedback e ações destrutivas
  const [mensagem, setMensagem] = useState<string | null>(() => {
    if (typeof window === "undefined") return null;
    return new URLSearchParams(window.location.search).get("connected") === "1"
      ? "Conta Google conectada ao SLT Cloud Sync."
      : null;
  });
  const [erro, setErro] = useState<string | null>(() => {
    if (typeof window === "undefined") return null;
    const authErr = new URLSearchParams(window.location.search).get("auth_error");
    if (!authErr) return null;
    if (authErr === "drive_scope_denied") {
      return "Na tela do Google, marque a caixa de acesso aos dados do aplicativo no Google Drive (ou clique em «Selecionar tudo») e tente conectar novamente.";
    }
    if (authErr === "state_expired") {
      return "A tentativa anterior de login expirou ou já foi usada. Clique em «Conectar Google Drive» para tentar novamente.";
    }
    if (authErr === "access_denied") {
      return "Autorização cancelada no Google. Seus projetos locais continuam intactos.";
    }
    return `Autenticação Google interrompida (${authErr}). Tente novamente.`;
  });
  const [ocupado, setOcupado] = useState(false);
  const [fraseApagarNuvem, setFraseApagarNuvem] = useState("");
  const [consentimentoAceito, setConsentimentoAceito] = useState(false);
  // Fluxo de exclusão da conta do SLT Cloud Sync (aviso -> código de 8 caracteres -> pendente 30 dias)
  const [etapaExclusaoConta, setEtapaExclusaoConta] = useState<"fechado" | "aviso" | "codigo">("fechado");
  const [codigoExclusaoConta, setCodigoExclusaoConta] = useState("");
  const [erroExclusaoConta, setErroExclusaoConta] = useState<string | null>(null);
  const [enviandoExclusaoConta, setEnviandoExclusaoConta] = useState(false);
  const [frequenciaBackup, setFrequenciaBackup] = useState<"manual" | "on_open" | "daily" | "weekly" | "on_change">(() => {
    if (typeof window === "undefined") return "on_open";
    const saved = window.localStorage.getItem("slt_cloud_auto_schedule");
    return saved === "manual" || saved === "on_open" || saved === "daily" || saved === "weekly" || saved === "on_change" ? saved : "on_open";
  });
  const [ultimoBackupEm, setUltimoBackupEm] = useState<string | null>(() => {
    if (typeof window === "undefined") return null;
    return window.localStorage.getItem("slt_cloud_last_backup_at");
  });

  // Assistente de backup portátil
  const [backupModo, setBackupModo] = useState<BackupKind>("full");
  const [backupIncluirVersoes, setBackupIncluirVersoes] = useState(true);
  const [backupIncluirLixeira, setBackupIncluirLixeira] = useState(false);
  const [backupCriptografar, setBackupCriptografar] = useState(false);
  const [backupSenha, setBackupSenha] = useState("");
  const [importSenha, setImportSenha] = useState("");
  const [importPolitica, setImportPolitica] = useState<"copy" | "merge" | "replace">("copy");
  const [relatorioVerificacao, setRelatorioVerificacao] = useState<string | null>(null);

  const recarregarDados = useCallback(async () => {
    const scope = engine.accountScope;
    const [pList, tList, pr, br, mig] = await Promise.all([
      engine.store.listProjects(scope),
      engine.store.listTrash(scope),
      engine.getPreferences(),
      engine.computeConverterBreakdown(),
      engine.scanMigrationCandidates(),
    ]);
    setProjects(pList.filter((p) => p.lifecycle !== "PURGED"));
    setTrash(tList.filter((t) => t.lifecycle !== "PURGED"));
    setPrefs(pr);
    if (pr.lastBackupAt && typeof window !== "undefined") {
      // Toda sincronização completa é também um backup na nuvem: mostra o horário real da última.
      const quando = new Date(pr.lastBackupAt).toLocaleString("pt-BR");
      window.localStorage.setItem("slt_cloud_last_backup_at", quando);
      setUltimoBackupEm(quando);
    }
    setBreakdown(br);
    setMigrationList(mig);
    setSession(engine.session);
    setQuota(engine.quota);
    setTransfer(engine.activeTransfer);
    setNowMs(Date.now());
    if (engine.session.authenticated) {
      const devs = await engine.listDevices();
      setDevices(devs);
    } else {
      setDevices([]);
    }
  }, [engine]);

  useEffect(() => {
    const unsub = engine.subscribe(() => {
      setSession(engine.session);
      setQuota(engine.quota);
      setTransfer(engine.activeTransfer);
    });

    void (async () => {
      const s = await engine.refreshSession();
      await engine.ingestAllLocalProjects().catch(() => 0);
      if (s.authenticated && !s.deletionPending) {
        await engine.refreshQuota();
        engine.startAdaptivePolling();
        const urlParams = typeof window !== "undefined" ? new URLSearchParams(window.location.search) : null;
        const retomar = urlParams?.get("retomar");
        if (retomar === "sync" || retomar === "backup") {
          urlParams?.delete("retomar");
          if (typeof window !== "undefined") {
            const limpa = `${window.location.pathname}${urlParams && urlParams.toString() ? `?${urlParams.toString()}` : ""}${window.location.hash}`;
            window.history.replaceState(null, "", limpa);
          }
          const res = await engine.syncNow({ mode: retomar }).catch(() => null);
          await engine.refreshQuota().catch(() => undefined);
          if (res) {
            if (retomar === "backup" && typeof window !== "undefined") {
              const agora = new Date().toLocaleString("pt-BR");
              window.localStorage.setItem("slt_cloud_last_backup_at", agora);
              setUltimoBackupEm(agora);
            }
            setMensagem(
              retomar === "backup"
                ? `Backup na nuvem retomado e concluído (${res.pushed} enviado(s), ${res.pulled} atualizado(s)).`
                : `Sincronização retomada e concluída (${res.pushed} enviado(s), ${res.pulled} atualizado(s)).`,
            );
          }
        } else {
          const sched = typeof window !== "undefined" ? window.localStorage.getItem("slt_cloud_auto_schedule") ?? "on_open" : "manual";
          const lastMs = typeof window !== "undefined" ? Number(window.localStorage.getItem("slt_cloud_last_auto_sync_ms") ?? "0") : 0;
          const elapsed = Date.now() - lastMs;
          const due =
            (sched === "on_open" && elapsed >= 5 * 60 * 1000) ||
            (sched === "daily" && elapsed >= 24 * 3600 * 1000) ||
            (sched === "weekly" && elapsed >= 7 * 24 * 3600 * 1000);
          if (due) {
            await engine.syncNow().catch(() => undefined);
            if (typeof window !== "undefined") window.localStorage.setItem("slt_cloud_last_auto_sync_ms", String(Date.now()));
          }
        }
      }
      await recarregarDados();
    })();

    return () => {
      unsub();
      engine.stopPolling();
    };
  }, [engine, recarregarDados]);

  useEffect(() => {
    if (!excluindo) return;
    const fechar = (e: KeyboardEvent) => {
      if (e.key === "Escape") setExcluindo(null);
    };
    window.addEventListener("keydown", fechar);
    return () => window.removeEventListener("keydown", fechar);
  }, [excluindo]);

  useEffect(() => {
    if (etapaExclusaoConta === "fechado") return;
    const fechar = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !enviandoExclusaoConta) {
        setEtapaExclusaoConta("fechado");
        setErroExclusaoConta(null);
      }
    };
    window.addEventListener("keydown", fechar);
    return () => window.removeEventListener("keydown", fechar);
  }, [etapaExclusaoConta, enviandoExclusaoConta]);

  const pedirCodigoExclusaoConta = async () => {
    setErroExclusaoConta(null);
    setEnviandoExclusaoConta(true);
    try {
      await engine.requestAccountDeletion();
      setCodigoExclusaoConta("");
      setEtapaExclusaoConta("codigo");
    } catch (e) {
      setErroExclusaoConta(e instanceof Error ? e.message : "Não foi possível enviar o código.");
    } finally {
      setEnviandoExclusaoConta(false);
    }
  };

  const confirmarCodigoExclusaoConta = async () => {
    setErroExclusaoConta(null);
    setEnviandoExclusaoConta(true);
    try {
      const res = await engine.confirmAccountDeletion(codigoExclusaoConta);
      const dataFinal = res.scheduledDateLabel || formatDatePtBr(res.deletionScheduledFor);
      setEtapaExclusaoConta("fechado");
      setCodigoExclusaoConta("");
      setMensagem(t("Sua conta do SLT Cloud Sync será apagada definitivamente em {0}. Até lá, você pode desfazer a exclusão em /cloud-sync ou no app.", dataFinal));
      await recarregarDados();
    } catch (e) {
      setErroExclusaoConta(e instanceof Error ? e.message : "Código incorreto ou vencido.");
    } finally {
      setEnviandoExclusaoConta(false);
    }
  };

  const executar = async (acao: () => Promise<void>) => {
    setErro(null);
    setMensagem(null);
    setOcupado(true);
    try {
      await acao();
      await recarregarDados();
    } catch (e) {
      setErro(e instanceof Error ? e.message : "Erro inesperado na operação.");
    } finally {
      setOcupado(false);
    }
  };

  const projetosAtivos = useMemo(() => {
    return projects
      .filter((p) => p.lifecycle === "ACTIVE" && p.moduleId !== "stickers")
      .filter((p) => filtroModulo === "todos" || p.moduleId === filtroModulo)
      .filter((p) => filtroStatus === "todos" || p.syncState === filtroStatus)
      .filter((p) => matchesProjectSearch(p.title, busca))
      .sort((a, b) => a.title.localeCompare(b.title, "pt-BR", { sensitivity: "base" }));
  }, [projects, filtroModulo, filtroStatus, busca]);

  const itensLixeiraFiltrados = useMemo(() => {
    return trash
      .filter((t) => t.moduleId !== "stickers")
      .filter((t) => filtroModulo === "todos" || t.moduleId === filtroModulo);
  }, [trash, filtroModulo]);

  const exportarBackupArquivo = async () => {
    await executar(async () => {
      if (backupCriptografar && backupSenha.length < 8) {
        throw new Error("Informe uma senha com pelo menos 8 caracteres para criptografar o backup.");
      }
      const res = await engine.exportPortableBackup({
        kind: backupModo,
        includeVersions: backupIncluirVersoes,
        includeTrash: backupIncluirLixeira,
        includeSettings: true,
        password: backupCriptografar ? backupSenha : null,
      });
      const ext = backupModo === "project" ? "sltproject" : "sltbackup";
      const fileName = `slt-converter-${backupModo}-${new Date().toISOString().slice(0, 10)}.${ext}`;
      const blob = new Blob([res.bytes as unknown as BlobPart], { type: "application/octet-stream" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = fileName;
      a.click();
      URL.revokeObjectURL(url);
      setMensagem(t("Backup gerado com sucesso ({0}, SHA-256 {1}…).", formatBytes(res.bytes.length), res.sha256.slice(0, 16)));
    });
  };

  const verificarOuImportarArquivo = async (file: File, importar: boolean) => {
    await executar(async () => {
      const bytes = new Uint8Array(await file.arrayBuffer());
      const pwd = importSenha.trim() || null;
      if (!importar) {
        const ver = await engine.verifyPortableBackup(bytes, pwd);
        setRelatorioVerificacao(
          t("Backup válido · Modo: {0} · Projetos: {1} · Revisões: {2} · Ativos: {3} · Configurações: {4} · Lixeira: {5} · Criptografado: {6}", ver.report.kind, ver.report.projectsCount, ver.report.revisionsCount, ver.report.assetsCount, ver.report.settingsCount, ver.report.trashCount, t(ver.report.encrypted ? "Sim" : "Não")),
        );
        setMensagem("Verificação concluída: integridade SHA-256 100% aprovada.");
      } else {
        const res = await engine.importPortableBackupChain([{ bytes, password: pwd }], {
          conflictPolicy: importPolitica,
          queueForCloud: false,
        });
        setMensagem(t("Importação concluída localmente: {0} projeto(s) e {1} configuração(ões). Nenhum dado anterior foi sobrescrito.", res.importedProjects, res.importedSettings));
      }
    });
  };

  return (
    <div className="cloud-sync-hub" style={{ maxWidth: 1080, margin: "0 auto", padding: "1.5rem 1rem" }}>
      <header className="plugin-page__topo" style={{ marginBottom: "1.5rem" }}>
        <p className="converter__eyebrow"><Texto mensagem="SLT Cloud Sync" /></p>
        <h1><Texto mensagem="Seus projetos em todos os seus aparelhos" /></h1>
        <p className="plugin-page__lead">
          <Texto mensagem="Sincronização opcional usando a pasta privada de dados do aplicativo no seu próprio Google Drive, ou backup portátil .sltbackup sem depender de conta." />
        </p>
      </header>

      {mensagem && (
        <div role="status" aria-live="polite" style={{ padding: "0.85rem 1rem", marginBottom: "1rem", borderRadius: 10, border: "1px solid #2e7d32", background: "rgba(46,125,50,0.12)" }}>
          <Texto mensagem={mensagem} />
        </div>
      )}
      {erro && (
        <div role="alert" style={{ padding: "0.85rem 1rem", marginBottom: "1rem", borderRadius: 10, border: "1px solid #d32f2f", background: "rgba(211,47,47,0.12)" }}>
          <Texto mensagem={erro} />
        </div>
      )}

      {transfer && (
        <div role="status" aria-live="polite" style={{ padding: "1rem", marginBottom: "1rem", borderRadius: 10, border: "1px solid rgba(255,152,0,0.45)", background: "rgba(255,152,0,0.08)", display: "grid", gap: 8 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
            <div>
              <strong>
                <Texto mensagem={transfer.phase ?? (transfer.direction === "upload" ? "Enviando ao Google Drive" : "Baixando do Google Drive")} />
                {transfer.totalBytes > 0 ? ` — ${Math.round(transfer.percent)}%` : ""}
              </strong>
              {transfer.detail && (
                <div style={{ fontSize: "0.9rem", opacity: 0.85 }}><Texto mensagem={transfer.detail} /></div>
              )}
            </div>
            <div style={{ display: "flex", gap: 8 }}>
              <button type="button" className="button" onClick={() => engine.pauseTransfers()}><Texto mensagem={"Pausar"} /></button>
              <button type="button" className="button" onClick={() => engine.cancelActiveTransfer()}><Texto mensagem={"Cancelar"} /></button>
            </div>
          </div>
          <progress
            max={100}
            value={transfer.totalBytes > 0 ? Math.round(transfer.percent) : undefined}
            style={{ width: "100%", height: 10 }}
          />
          <div style={{ fontSize: "0.88rem", opacity: 0.85 }}>
            {(transfer.totalBytes > 0 ? `${formatBytes(transfer.bytesTransferred)} / ${formatBytes(transfer.totalBytes)}${transfer.bytesPerSecond ? ` · ${formatBytes(transfer.bytesPerSecond)}/s` : ""} · ${formatEta(t, transfer.etaSeconds)}` : <Texto mensagem={"Operação em segundo plano — o navegador continua responsivo."} />)}
          </div>
        </div>
      )}

      <AtributosTraduzidos atributos={["aria-label"]}><div role="tablist" aria-label="Seções do SLT Cloud" style={{ display: "flex", flexWrap: "wrap", gap: 8, marginBottom: "1.5rem" }}>
        {(
          [
            ["conta", "Conta e Armazenamento"],
            ["projetos", `${t("Projetos")} (${projetosAtivos.length})`],
            ["lixeira", `${t("Lixeira")} (${trash.length})`],
            ["backup", "Backup portátil (.sltbackup)"],
            ["preferencias", "Preferências"],
          ] as [Aba, string][]
        ).map(([id, rotulo]) => (
          <button
            key={id}
            type="button"
            role="tab"
            aria-selected={aba === id}
            className={aba === id ? "button button--primary" : "button"}
            onClick={() => setAba(id)}
          >
            <Texto mensagem={rotulo} />
          </button>
        ))}
      </div></AtributosTraduzidos>

      {aba === "conta" && (
        <section className="plugin-page__secao" style={{ display: "grid", gap: "1.25rem" }}>
          <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)" }}>
            <h2 className="panel__title"><Texto mensagem="Conexão com o Google Drive pessoal" /></h2>
            {session.authenticated ? (
              <div style={{ display: "grid", gap: "0.75rem" }}>
                <p><strong><Texto mensagem={"Estado:"} /></strong> {(session.deletionPending ? <Texto mensagem={"Exclusão pendente ({0})"} partes={[String(session.emailMasked)]} /> : <Texto mensagem={"Conectado ({0})"} partes={[String(session.emailMasked)]} />)}</p>
                {session.deletionPending && (
                  <div role="alert" style={{ padding: "0.9rem 1rem", borderRadius: 10, border: "1px solid #d32f2f", background: "rgba(211,47,47,0.12)", display: "grid", gap: "0.6rem" }}>
                    <p style={{ margin: 0 }}><Texto mensagem={"Sua conta do SLT Cloud Sync será apagada definitivamente em "} /><strong>{formatDatePtBr(session.deletionScheduledFor)}</strong><Texto mensagem={". Até lá, você pode desfazer a exclusão em /cloud-sync ou no app."} /></p>
                    <p style={{ margin: 0, fontSize: "0.9rem", opacity: 0.9 }}><Texto mensagem={"Enquanto a exclusão estiver pendente, a sincronização fica pausada em todas as frentes."} /></p>
                    <div>
                      <button
                        type="button"
                        className="button button--primary"
                        disabled={ocupado}
                        onClick={() => executar(async () => {
                          await engine.cancelAccountDeletion();
                          await engine.refreshSession();
                          await engine.refreshQuota();
                          engine.startAdaptivePolling();
                          setMensagem("Exclusão desfeita. Sua conta do SLT Cloud Sync voltou ao normal e a sincronização foi reativada.");
                        })}
                      ><Texto mensagem={"Desfazer exclusão"} /></button>
                    </div>
                  </div>
                )}
                <p>
                  <strong><Texto mensagem={"Manutenção automática da lixeira (90 dias):"} /></strong>{" "}
                  {(session.deletionPending ? <Texto mensagem={"Pausada (conta em exclusão pendente)"} /> : (session.maintenanceEnabled && session.grantStatus === "active" ? <Texto mensagem={"Ativa (remove itens vencidos automaticamente mesmo com os apps fechados)"} /> : <Texto mensagem={"Pendente ({0}{1})"} partes={[String(session.grantStatus), String(session.lastGrantError ? ` · ${session.lastGrantError}` : "")]} />))}
                </p>
                <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                  <button
                    type="button"
                    className="button button--primary"
                    disabled={ocupado || session.deletionPending}
                    onClick={() => executar(async () => {
                      const res = await engine.syncNow({ mode: "backup" });
                      await engine.refreshQuota();
                      setMensagem(t("Sincronização concluída: {0} enviado(s), {1} atualizado(s).", res.pushed, res.pulled) + (res.errors.length ? t(" Avisos: {0}", res.errors.map((e) => t(e)).join("; ")) : ""));
                    })}
                  >
                    <Texto mensagem="Sincronizar agora" />
                  </button>
                  <button
                    type="button"
                    className="button button--primary"
                    disabled={ocupado || session.deletionPending}
                    onClick={() => executar(async () => {
                      const res = await engine.syncNow({ mode: "backup" });
                      await engine.refreshQuota();
                      const agora = new Date().toLocaleString("pt-BR");
                      window.localStorage.setItem("slt_cloud_last_backup_at", agora);
                      setUltimoBackupEm(agora);
                      setMensagem(
                        res.errors.length
                          ? `Backup na nuvem concluído com avisos (${res.pushed} enviado(s), ${res.pulled} atualizado(s)) em ${agora}: ${res.errors.join("; ")}`
                          : `Backup na nuvem concluído (${res.pushed} enviado(s), ${res.pulled} atualizado(s)) em ${agora}.`,
                      );
                    })}
                  >
                    <Texto mensagem="Fazer backup agora" />
                  </button>
                  <a className="button" href={engine.getLoginUrl({ forceConsent: true })}>
                    <Texto mensagem="Trocar conta / Reautorizar" />
                  </a>
                  <button
                    type="button"
                    className="button"
                    disabled={ocupado}
                    onClick={() => executar(async () => {
                      await engine.logoutThisDevice();
                      setMensagem("Sessão encerrada neste navegador. Seus dados locais e no Drive foram preservados.");
                    })}
                  >
                    <Texto mensagem="Sair deste navegador" />
                  </button>
                  <button
                    type="button"
                    className="button"
                    disabled={ocupado}
                    onClick={() => executar(async () => {
                      await engine.disconnectGoogleAccount({ deleteCloudData: false });
                      setMensagem("Autorização Google revogada. Seus projetos locais permanecem intactos.");
                    })}
                  >
                    <Texto mensagem="Desconectar Google Drive" />
                  </button>
                  {!session.deletionPending && (
                    <button
                      type="button"
                      className="button"
                      disabled={ocupado}
                      style={{ borderColor: "#d32f2f", color: "#ff8a80" }}
                      onClick={() => {
                        setErroExclusaoConta(null);
                        setCodigoExclusaoConta("");
                        setEtapaExclusaoConta("aviso");
                      }}
                    ><Texto mensagem={"Apagar minha conta do Cloud Sync"} /></button>
                  )}
                </div>

                <details style={{ marginTop: "0.5rem" }}>
                  <summary style={{ cursor: "pointer" }}><Texto mensagem="Zona destrutiva: apagar dados do Converter na nuvem" /></summary>
                  <div style={{ marginTop: "0.75rem", display: "grid", gap: "0.5rem" }}>
                    <p><Texto mensagem={"Esta ação apaga exclusivamente os objetos do SLT Converter na sua pasta privada "} /><code>appDataFolder</code><Texto mensagem={" do Google Drive e revoga a autorização. Seus arquivos locais neste dispositivo não serão apagados."} /></p>
                    <label><Texto mensagem={"Digite "} /><strong>APAGAR_NUVEM</strong><Texto mensagem={" para confirmar:"} /><input
                        type="text"
                        value={fraseApagarNuvem}
                        onChange={(e) => setFraseApagarNuvem(e.target.value)}
                        style={{ marginLeft: 8, padding: "0.35rem 0.5rem" }}
                      />
                    </label>
                    <button
                      type="button"
                      className="button"
                      disabled={ocupado || fraseApagarNuvem !== "APAGAR_NUVEM"}
                      onClick={() => executar(async () => {
                        const r = await engine.disconnectGoogleAccount({ deleteCloudData: true, confirmPhrase: fraseApagarNuvem });
                        setFraseApagarNuvem("");
                        setMensagem(t("Dados cloud removidos ({0} objeto(s)) e conta desconectada. Projetos locais preservados.", r.deletedCloudObjects));
                      })}
                    ><Texto mensagem={"Confirmar exclusão definitiva na nuvem"} /></button>
                  </div>
                </details>
              </div>
            ) : (
              <div style={{ display: "grid", gap: "0.75rem" }}>
                <p>
                  <Texto mensagem="Você está usando o Converter no modo local. Conectar ao Google Drive é totalmente opcional:" />
                </p>
                <ul style={{ marginLeft: "1.25rem", display: "grid", gap: "0.35rem" }}>
                  <li><Texto mensagem={"O aplicativo solicita acesso restrito apenas aos próprios dados ("} /><code>drive.appdata</code><Texto mensagem={"), nunca aos seus arquivos pessoais, Gmail ou Fotos."} /></li>
                  <li><Texto mensagem={"Os projetos e mídias ficam na sua própria cota do Google Drive; não armazenamos mídias em servidores próprios."} /></li>
                  <li><Texto mensagem={"A autorização offline permite limpar itens da lixeira automaticamente após "} />{TRASH_RETENTION_DAYS}<Texto mensagem={" dias, mesmo com todos os apps fechados."} /></li>
                  <li><Texto mensagem={"Você pode exportar e importar backups "} /><code>.sltbackup</code><Texto mensagem={" a qualquer momento sem conectar nenhuma conta."} /></li>
                </ul>
                <label style={{ display: "flex", alignItems: "center", gap: 8 }}>
                  <input type="checkbox" checked={consentimentoAceito} onChange={(e) => setConsentimentoAceito(e.target.checked)} />
                  <span><Texto mensagem={"Li e concordo com a "} /><a href="/privacidade" className="converter__link"><Texto mensagem={"Política de Privacidade"} /></a><Texto mensagem={" e o uso da minha cota do Google Drive."} /></span>
                </label>
                <p style={{ margin: 0, fontSize: "0.9rem", opacity: 0.85 }}><Texto mensagem={"Na tela de permissão do Google, marque a caixa "} /><strong><Texto mensagem={"dados de configuração no Google Drive"} /></strong><Texto mensagem={" (ou "} /><strong><Texto mensagem={"Selecionar tudo"} /></strong><Texto mensagem={") para concluir a conexão."} /></p>
                <div>
                  <a
                    className="button button--primary"
                    href={consentimentoAceito ? engine.getLoginUrl({ forceConsent: true }) : undefined}
                    aria-disabled={!consentimentoAceito}
                    onClick={(e) => {
                      if (!consentimentoAceito) {
                        e.preventDefault();
                        setErro("Marque a caixa de consentimento antes de conectar sua conta Google.");
                      }
                    }}
                  >
                    <Texto mensagem="Conectar Google Drive" />
                  </a>
                </div>
              </div>
            )}
          </div>

          <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)", display: "grid", gap: "0.75rem" }}>
            <h3 className="panel__title"><Texto mensagem="Backup e sincronização automática" /></h3>
            <p style={{ margin: 0, fontSize: "0.9rem", opacity: 0.85 }}><Texto mensagem={"Escolha quando o Converter sincroniza e envia backups automáticos para o seu Google Drive."} />{(ultimoBackupEm ? <Texto mensagem={" Último backup: {0}."} partes={[String(ultimoBackupEm)]} /> : "")}
            </p>
            <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
              {(
                [
                  ["manual", "Manual"],
                  ["on_open", "Ao abrir o app"],
                  ["daily", "1 vez por dia"],
                  ["weekly", "1 vez por semana"],
                  ["on_change", "A cada alteração"],
                ] as const
              ).map(([id, rotulo]) => (
                <button
                  key={id}
                  type="button"
                  className={frequenciaBackup === id ? "button button--primary" : "button"}
                  onClick={() => {
                    setFrequenciaBackup(id);
                    window.localStorage.setItem("slt_cloud_auto_schedule", id);
                    setMensagem(t("Backup automático configurado para: {0}.", t(rotulo)));
                  }}
                >
                  <Texto mensagem={rotulo} />
                </button>
              ))}
            </div>
          </div>

          <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(280px, 1fr))", gap: "1rem" }}>
            <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)" }}>
              <h3 className="panel__title"><Texto mensagem="Armazenamento da conta Google" /></h3>
              {quota && quota.available ? (
                <div style={{ display: "grid", gap: "0.4rem" }}>
                  <p><strong><Texto mensagem={"Uso total da conta Google:"} /></strong> {formatBytes(quota.usageBytes)}<Texto mensagem={" (inclui Gmail, Fotos e outros apps)"} /></p>
                  <p>
                    <strong><Texto mensagem={"Limite da conta:"} /></strong>{" "}
                    {(quota.unlimitedOrUnspecified ? <Texto mensagem={"Não informado pelo Google"} /> : formatBytes(quota.limitBytes))}
                  </p>
                  {!quota.unlimitedOrUnspecified && quota.limitBytes !== null && quota.usageBytes !== null && (
                    <p><strong><Texto mensagem={"Espaço livre estimado:"} /></strong> {formatBytes(Math.max(0, quota.limitBytes - quota.usageBytes))}</p>
                  )}
                </div>
              ) : (
                <p><Texto mensagem="Conecte sua conta Google para consultar o espaço disponível via Drive API." /></p>
              )}
            </div>

            <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)" }}>
              <h3 className="panel__title"><Texto mensagem="Estimativa do SLT Converter" /></h3>
              {breakdown ? (
                <div style={{ display: "grid", gap: "0.4rem" }}>
                  <p><strong><Texto mensagem={"Bytes únicos do Converter:"} /></strong> {formatBytes(breakdown.totalUniqueBytes)}</p>
                  <p><strong><Texto mensagem={"Espaço liberável na lixeira:"} /></strong> {formatBytes(breakdown.trashReclaimableBytes)}</p>
                  <p><strong><Texto mensagem={"Ativos compartilhados (deduplicados):"} /></strong> {breakdown.sharedAssetsCount}</p>
                </div>
              ) : (
                <p><Texto mensagem={"Calculando…"} /></p>
              )}
            </div>
          </div>

          {session.authenticated && (
            <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)" }}>
              <h3 className="panel__title"><Texto mensagem="Dispositivos conectados" /></h3>
              {devices.length === 0 ? (
                <p><Texto mensagem={"Nenhum dispositivo listado."} /></p>
              ) : (
                <ul style={{ display: "grid", gap: "0.5rem", listStyle: "none", padding: 0 }}>
                  {devices.map((d) => (
                    <li key={d.deviceId} style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, padding: "0.5rem 0", borderBottom: "1px solid rgba(255,255,255,0.08)" }}>
                      <span>
                        <strong>{d.label}</strong> ({d.platform} · v{d.appVersion}) {(d.current ? <Texto mensagem={"· Este aparelho"} /> : "")} {(d.revoked ? <Texto mensagem={"· Revogado"} /> : "")}
                      </span>
                      {!d.revoked && (
                        <button
                          type="button"
                          className="button"
                          onClick={() => executar(async () => {
                            await engine.revokeDevice(d.deviceId);
                            setMensagem(t("Dispositivo \"{0}\" revogado.", d.label));
                          })}
                        ><Texto mensagem={"Revogar"} /></button>
                      )}
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}

          {migrationList.some((m) => !m.alreadyMigrated) && (
            <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,152,0,0.4)" }}>
              <h3 className="panel__title"><Texto mensagem="Projetos locais descobertos para migração" /></h3>
              <p><Texto mensagem={"Encontramos projetos existentes neste navegador. Nada é enviado sem sua seleção explícita; os originais permanecem intactos."} /></p>
              <ul>
                {migrationList.filter((m) => !m.alreadyMigrated).map((m) => (
                  <li key={m.migrationId}>{m.title} ({m.mediaCount}<Texto mensagem={" mídia(s), "} />{formatBytes(m.estimatedBytes)})</li>
                ))}
              </ul>
            </div>
          )}
        </section>
      )}

      {aba === "projetos" && (
        <section className="plugin-page__secao" style={{ display: "grid", gap: "1rem" }}>
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center" }}>
            <AtributosTraduzidos atributos={["aria-label","placeholder"]}><input
              type="search"
              aria-label="Pesquisar projetos"
              placeholder="Pesquisar projetos pelo nome…"
              value={busca}
              onChange={(e) => setBusca(e.target.value)}
              style={{ padding: "0.45rem 0.7rem", minWidth: 220 }}
            /></AtributosTraduzidos>
            <AtributosTraduzidos atributos={["aria-label"]}><select aria-label="Filtrar por módulo" value={filtroModulo} onChange={(e) => setFiltroModulo(e.target.value)} style={{ padding: "0.45rem 0.7rem" }}>
              <option value="todos"><Texto mensagem={"Todos os módulos"} /></option>
              {Object.keys(REGISTERED_MODULES).filter((id) => id !== "stickers").map((id) => (
                <option key={id} value={id}><Texto mensagem={MODULE_LABELS[id] ?? id} /></option>
              ))}
            </select></AtributosTraduzidos>
            <AtributosTraduzidos atributos={["aria-label"]}><select aria-label="Filtrar por status" value={filtroStatus} onChange={(e) => setFiltroStatus(e.target.value)} style={{ padding: "0.45rem 0.7rem" }}>
              <option value="todos"><Texto mensagem={"Todos os status"} /></option>
              {Object.entries(SYNC_STATUS_LABELS).filter(([k]) => k !== "conflict").map(([k, v]) => (
                <option key={k} value={k}><Texto mensagem={v} /></option>
              ))}
            </select></AtributosTraduzidos>
          </div>

          {projetosAtivos.length === 0 ? (
            busca.trim()
              ? <p><Texto mensagem={"Nenhum projeto encontrado para “"} />{busca.trim()}”.</p>
              : <p><Texto mensagem="Nenhum projeto encontrado neste filtro. Salve um projeto em qualquer módulo ou importe um backup .sltbackup." /></p>
          ) : (
            <div style={{ display: "grid", gap: "0.75rem" }}>
              {projetosAtivos.map((p) => (
                <article key={p.projectId} style={{ padding: "1rem", borderRadius: 10, border: "1px solid rgba(255,255,255,0.12)", display: "flex", justifyContent: "space-between", flexWrap: "wrap", gap: 12 }}>
                  <div>
                    <strong>{p.title}</strong>
                    <div style={{ fontSize: "0.9rem", opacity: 0.8 }}>
                      <Texto mensagem={MODULE_LABELS[p.moduleId] ?? p.moduleId} /> · <Texto mensagem={SYNC_STATUS_LABELS[p.syncState] ?? p.syncState} /> · {(p.deviceRemoved ? <Texto mensagem={"Só na nuvem (removido deste navegador)"} /> : (p.localAvailable ? <Texto mensagem={"Disponível offline"} /> : <Texto mensagem={"Somente nuvem"} />))} · {formatBytes(p.estimatedBytes)}
                    </div>
                    {p.conflictHeads.length > 0 && (
                      <div style={{ color: "#ffb74d", fontSize: "0.85rem", marginTop: 4 }}><Texto mensagem={"Conflito detectado ("} />{p.conflictHeads.length}<Texto mensagem={" revisão(ões) concorrente(s) preservada(s) sem sobrescrita)."} /></div>
                    )}
                    {p.lastError && <div style={{ color: "#ef5350", fontSize: "0.85rem" }}><Texto mensagem={p.lastError} /></div>}
                  </div>
                  <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                    {p.moduleId === "music-studio" && p.localAvailable && (
                      <a className="button button--primary" href="/estudio/musica">
                        <Texto mensagem="Abrir no Estúdio Musical" />
                      </a>
                    )}
                    {p.moduleId === "video-studio" && p.localAvailable && (
                      <a className="button button--primary" href={`/estudio?projeto=${encodeURIComponent(p.projectId)}`}>
                        <Texto mensagem="Abrir no Estúdio de Vídeo" />
                      </a>
                    )}
                    {p.moduleId === "image-editor" && p.localAvailable && (
                      <a className="button button--primary" href={`/editor/imagem?projeto=${encodeURIComponent(p.projectId)}`}>
                        <Texto mensagem="Abrir no Estúdio de Imagem" />
                      </a>
                    )}
                    <button
                      type="button"
                      className="button"
                      disabled={ocupado}
                      onClick={() => executar(async () => {
                        const opened = await engine.openProjectForEditing(p.projectId);
                        setMensagem(
                          opened.readOnly
                            ? `Projeto "${opened.manifest.title}" aberto em somente leitura (faltam capacidades: ${opened.missingRequiredCapabilities.join(", ")}).`
                            : `Projeto "${opened.manifest.title}" hidratado e validado por SHA-256 (${opened.assets.length} ativo(s)).`,
                        );
                      })}
                    >
                      {(p.localAvailable ? <Texto mensagem={"Verificar / atualizar"} /> : <Texto mensagem={"Baixar e abrir"} />)}
                    </button>
                    {p.deviceRemoved && (
                      <button
                        type="button"
                        className="button button--primary"
                        disabled={ocupado}
                        onClick={() => executar(async () => {
                          await engine.downloadToDevice(p.projectId);
                          const res = await engine.syncNow();
                          setMensagem(t("\"{0}\" baixado de novo para este navegador.", p.title) + (res.errors.length ? t(" Avisos: {0}", res.errors.map((e) => t(e)).join("; ")) : ""));
                        })}
                      ><Texto mensagem={"Baixar aqui"} /></button>
                    )}
                    <button
                      type="button"
                      className="button"
                      disabled={ocupado}
                      onClick={() => setExcluindo(p)}
                    ><Texto mensagem={"Excluir"} /></button>
                  </div>
                </article>
              ))}
            </div>
          )}
          {excluindo && (() => {
            const alvo = excluindo;
            const naNuvem = Boolean(alvo.headRevisionId) && (alvo.syncState === "synced" || alvo.syncState === "remoteOnly");
            const podeSoDaqui = naNuvem && !alvo.deviceRemoved;
            return (
              <div style={{ position: "fixed", inset: 0, display: "grid", placeItems: "center", zIndex: 50, padding: 16 }}>
                <div
                  role="presentation"
                  onClick={() => setExcluindo(null)}
                  style={{ position: "absolute", inset: 0, background: "rgba(0,0,0,0.6)" }}
                />
                <div
                  role="dialog"
                  aria-modal="true"
                  aria-labelledby="slt-excluir-titulo"
                  style={{ position: "relative", background: "#1c1c22", color: "inherit", borderRadius: 12, padding: "1.25rem", maxWidth: 460, width: "100%", display: "grid", gap: "0.75rem", border: "1px solid rgba(255,255,255,0.15)" }}
                >
                  <h3 id="slt-excluir-titulo" style={{ margin: 0 }}><Texto mensagem={"Excluir “"} />{alvo.title}”?</h3>
                  {podeSoDaqui ? (
                    <>
                      <p style={{ margin: 0 }}>
                        <strong><Texto mensagem={"Só deste navegador:"} /></strong><Texto mensagem={" apaga a cópia salva aqui. O projeto continua no SLT Cloud e nos seus outros aparelhos, e você pode baixá-lo de novo quando quiser."} /></p>
                      <p style={{ margin: 0 }}>
                        <strong><Texto mensagem={"Do SLT Cloud também:"} /></strong><Texto mensagem={" vai para a Lixeira por "} />{TRASH_RETENTION_DAYS}<Texto mensagem={" dias e sai de todos os aparelhos."} /></p>
                    </>
                  ) : alvo.deviceRemoved ? (
                    <p style={{ margin: 0 }}><Texto mensagem={"Este projeto já não está neste navegador. Excluir vai mandá-lo para a Lixeira do SLT Cloud por "} />{TRASH_RETENTION_DAYS}<Texto mensagem={" dias e tirá-lo de todos os aparelhos."} /></p>
                  ) : (
                    <p style={{ margin: 0 }}><Texto mensagem={"Este projeto ainda não chegou ao SLT Cloud. Ele vai para a Lixeira por "} />{TRASH_RETENTION_DAYS}<Texto mensagem={" dias, de onde pode ser restaurado."} /></p>
                  )}
                  <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "flex-end" }}>
                    <button type="button" className="button" onClick={() => setExcluindo(null)}><Texto mensagem={"Cancelar"} /></button>
                    {podeSoDaqui && (
                      <button
                        type="button"
                        className="button"
                        disabled={ocupado}
                        onClick={() => {
                          setExcluindo(null);
                          void executar(async () => {
                            const ok = await engine.removeFromDevice(alvo.projectId);
                            setMensagem(ok
                              ? `"${alvo.title}" foi apagado deste navegador e continua no SLT Cloud.`
                              : `"${alvo.title}" ainda não terminou de sincronizar; tente de novo depois da sincronização.`);
                          });
                        }}
                      ><Texto mensagem={"Só deste navegador"} /></button>
                    )}
                    <button
                      type="button"
                      className="button button--primary"
                      disabled={ocupado}
                      onClick={() => {
                        setExcluindo(null);
                        void executar(async () => {
                          await engine.moveToTrash(alvo.projectId);
                          if (session.authenticated) await engine.syncNow().catch(() => undefined);
                          setMensagem(t("\"{0}\" foi para a Lixeira (retenção de {1} dias).", alvo.title, TRASH_RETENTION_DAYS));
                        });
                      }}
                    >
                      {(naNuvem ? <Texto mensagem={"Do SLT Cloud também"} /> : <Texto mensagem={"Mover para a Lixeira"} />)}
                    </button>
                  </div>
                </div>
              </div>
            );
          })()}
        </section>
      )}

      {aba === "lixeira" && (
        <section className="plugin-page__secao" style={{ display: "grid", gap: "1rem" }}>
          <p>
            <Texto mensagem="Itens excluídos ficam retidos por 90 dias a partir da confirmação. Após o vencimento, a limpeza automática remove os objetos na nuvem mesmo com os aplicativos fechados." />
          </p>
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center" }}>
            <AtributosTraduzidos atributos={["aria-label"]}><select aria-label="Filtrar lixeira por módulo" value={filtroModulo} onChange={(e) => setFiltroModulo(e.target.value)} style={{ padding: "0.45rem 0.7rem" }}>
              <option value="todos"><Texto mensagem={"Todos os módulos"} /></option>
              {Object.keys(REGISTERED_MODULES).map((id) => (
                <option key={id} value={id}><Texto mensagem={MODULE_LABELS[id] ?? id} /></option>
              ))}
            </select></AtributosTraduzidos>
            <button
              type="button"
              className="button"
              disabled={ocupado || selecionadosLixeira.size === 0}
              onClick={() => executar(async () => {
                await engine.restoreFromTrash([...selecionadosLixeira]);
                setSelecionadosLixeira(new Set());
                setMensagem("Itens selecionados restaurados.");
              })}
            ><Texto mensagem={"Restaurar selecionados ("} />{selecionadosLixeira.size})
            </button>
            <button
              type="button"
              className="button"
              disabled={ocupado || itensLixeiraFiltrados.length === 0}
              onClick={() => {
                const ids = itensLixeiraFiltrados.map((t) => t.projectId);
                if (!window.confirm(t("Excluir definitivamente {0} item(ns) da lixeira? Esta ação é irreversível.", ids.length))) return;
                void executar(async () => {
                  await engine.purgeFromTrash(ids);
                  setSelecionadosLixeira(new Set());
                  setMensagem(t("{0} item(ns) excluído(s) definitivamente.", ids.length));
                });
              }}
            ><Texto mensagem={"Esvaziar lixeira ("} />{itensLixeiraFiltrados.length})
            </button>
          </div>

          {itensLixeiraFiltrados.length === 0 ? (
            <p><Texto mensagem="A lixeira está vazia." /></p>
          ) : (
            <div style={{ display: "grid", gap: "0.75rem" }}>
              {itensLixeiraFiltrados.map((item) => {
                const checked = selecionadosLixeira.has(item.projectId);
                const expired = nowMs >= item.purgeAfterMs || item.lifecycle === "PURGE_PENDING";
                return (
                  <article key={item.projectId} style={{ padding: "1rem", borderRadius: 10, border: "1px solid rgba(255,255,255,0.12)", display: "flex", justifyContent: "space-between", flexWrap: "wrap", gap: 12 }}>
                    <div style={{ display: "flex", gap: 10, alignItems: "flex-start" }}>
                      <input
                        id={`trash-${item.projectId}`}
                        type="checkbox"
                        aria-label={t("Selecionar {0}", item.title ?? item.projectId)}
                        checked={checked}
                        onChange={(e) => {
                          const next = new Set(selecionadosLixeira);
                          if (e.target.checked) next.add(item.projectId);
                          else next.delete(item.projectId);
                          setSelecionadosLixeira(next);
                        }}
                      />
                      <label htmlFor={`trash-${item.projectId}`}>
                        <strong>{item.title ?? item.projectId}</strong>
                        <div style={{ fontSize: "0.9rem", opacity: 0.8 }}>
                          <Texto mensagem={MODULE_LABELS[item.moduleId] ?? item.moduleId} /> · {daysRemaining(t, item.purgeAfterMs, nowMs)} · {formatBytes(item.estimatedBytes)}
                        </div>
                      </label>
                    </div>
                    <div style={{ display: "flex", gap: 8 }}>
                      {!expired && (
                        <button
                          type="button"
                          className="button"
                          disabled={ocupado}
                          onClick={() => executar(async () => {
                            await engine.restoreFromTrash([item.projectId]);
                            setMensagem(t("\"{0}\" restaurado.", item.title ?? item.projectId));
                          })}
                        ><Texto mensagem={"Restaurar"} /></button>
                      )}
                      <button
                        type="button"
                        className="button"
                        disabled={ocupado}
                        onClick={() => {
                          if (!window.confirm(t("Excluir definitivamente \"{0}\"? Esta ação não pode ser desfeita.", item.title ?? item.projectId))) return;
                          void executar(async () => {
                            await engine.purgeFromTrash([item.projectId]);
                            setMensagem("Item excluído definitivamente.");
                          });
                        }}
                      ><Texto mensagem={"Excluir definitivamente"} /></button>
                    </div>
                  </article>
                );
              })}
            </div>
          )}
        </section>
      )}

      {aba === "backup" && (
        <section className="plugin-page__secao" style={{ display: "grid", gap: "1.25rem" }}>
          <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)", display: "grid", gap: "0.85rem" }}>
            <h2 className="panel__title"><Texto mensagem="Exportar backup portátil (.sltbackup)" /></h2>
            <p><Texto mensagem={"Funciona completamente offline e sem conta Google. O arquivo contém projetos, mídias deduplicadas, configurações sincronizáveis e checksums SHA-256."} /></p>
            <div style={{ display: "flex", flexWrap: "wrap", gap: 12, alignItems: "center" }}>
              <label><Texto mensagem={"Modo:"} />{" "}
                <select value={backupModo} onChange={(e) => setBackupModo(e.target.value as BackupKind)} style={{ padding: "0.4rem" }}>
                  <option value="full"><Texto mensagem={"Completo"} /></option>
                  <option value="project"><Texto mensagem={"Projeto individual (.sltproject)"} /></option>
                  <option value="custom"><Texto mensagem={"Personalizado"} /></option>
                  <option value="settings"><Texto mensagem={"Somente configurações e presets"} /></option>
                </select>
              </label>
              <label style={{ display: "flex", gap: 6, alignItems: "center" }}>
                <input type="checkbox" checked={backupIncluirVersoes} onChange={(e) => setBackupIncluirVersoes(e.target.checked)} /><Texto mensagem={"Incluir histórico de versões"} /></label>
              <label style={{ display: "flex", gap: 6, alignItems: "center" }}>
                <input type="checkbox" checked={backupIncluirLixeira} onChange={(e) => setBackupIncluirLixeira(e.target.checked)} /><Texto mensagem={"Incluir lixeira"} /></label>
            </div>
            <div style={{ display: "grid", gap: "0.5rem" }}>
              <label style={{ display: "flex", gap: 6, alignItems: "center" }}>
                <input type="checkbox" checked={backupCriptografar} onChange={(e) => setBackupCriptografar(e.target.checked)} /><Texto mensagem={"Proteger com senha (AES-256-GCM + PBKDF2-HMAC-SHA256)"} /></label>
              {backupCriptografar && (
                <>
                  <AtributosTraduzidos atributos={["aria-label","placeholder"]}><input
                    type="password"
                    aria-label="Senha do backup"
                    placeholder="Senha forte (mínimo 8 caracteres)"
                    value={backupSenha}
                    onChange={(e) => setBackupSenha(e.target.value)}
                    style={{ maxWidth: 340, padding: "0.45rem 0.7rem" }}
                  /></AtributosTraduzidos>
                  <small style={{ opacity: 0.85 }}><Texto mensagem={"Atenção: a senha nunca é enviada nem armazenada. Se você perder a senha, o backup não poderá ser restaurado."} /></small>
                </>
              )}
            </div>
            <div>
              <button type="button" className="button button--primary" disabled={ocupado} onClick={exportarBackupArquivo}>
                <Texto mensagem="Exportar arquivo .sltbackup" />
              </button>
            </div>
          </div>

          <div style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)", display: "grid", gap: "0.85rem" }}>
            <h2 className="panel__title"><Texto mensagem="Verificar ou importar backup (.sltbackup / .sltproject)" /></h2>
            <div style={{ display: "flex", flexWrap: "wrap", gap: 12, alignItems: "center" }}>
              <AtributosTraduzidos atributos={["aria-label","placeholder"]}><input
                type="password"
                aria-label="Senha para verificar ou importar backup"
                placeholder="Senha (se o backup for criptografado)"
                value={importSenha}
                onChange={(e) => setImportSenha(e.target.value)}
                style={{ minWidth: 260, padding: "0.45rem 0.7rem" }}
              /></AtributosTraduzidos>
              <label><Texto mensagem={"Em caso de conflito:"} />{" "}
                <select value={importPolitica} onChange={(e) => setImportPolitica(e.target.value as "copy" | "merge" | "replace")} style={{ padding: "0.4rem" }}>
                  <option value="copy"><Texto mensagem={"Preservar atual e importar como cópia (padrão)"} /></option>
                  <option value="merge"><Texto mensagem={"Mesclar"} /></option>
                  <option value="replace"><Texto mensagem={"Substituir explicitamente"} /></option>
                </select>
              </label>
            </div>
            <div style={{ display: "flex", flexWrap: "wrap", gap: 12 }}>
              <label className="button" style={{ cursor: "pointer" }}><Texto mensagem={"Verificar integridade sem importar"} /><input
                  type="file"
                  accept=".sltbackup,.sltproject"
                  style={{ display: "none" }}
                  onChange={(e) => {
                    const f = e.target.files?.[0];
                    if (f) void verificarOuImportarArquivo(f, false);
                    e.target.value = "";
                  }}
                />
              </label>
              <label className="button button--primary" style={{ cursor: "pointer" }}><Texto mensagem={"Importar backup localmente"} /><input
                  type="file"
                  accept=".sltbackup,.sltproject"
                  style={{ display: "none" }}
                  onChange={(e) => {
                    const f = e.target.files?.[0];
                    if (f) void verificarOuImportarArquivo(f, true);
                    e.target.value = "";
                  }}
                />
              </label>
            </div>
            {relatorioVerificacao && (
              <div style={{ padding: "0.75rem", borderRadius: 8, background: "rgba(255,255,255,0.05)" }}>
                <Texto mensagem={relatorioVerificacao} />
              </div>
            )}
          </div>
        </section>
      )}

      {aba === "preferencias" && prefs && (
        <section className="plugin-page__secao" style={{ padding: "1.25rem", borderRadius: 12, border: "1px solid rgba(255,255,255,0.12)", display: "grid", gap: "0.85rem" }}>
          <h2 className="panel__title"><Texto mensagem="Preferências de sincronização e cache local" /></h2>
          <label style={{ display: "flex", gap: 8, alignItems: "center" }}>
            <input
              type="checkbox"
              checked={prefs.autoSync}
              onChange={(e) => executar(async () => { await engine.updatePreferences({ autoSync: e.target.checked }); })}
            /><Texto mensagem={"Sincronização automática em segundo plano (desligar nunca apaga seus dados)"} /></label>
          <label style={{ display: "flex", gap: 8, alignItems: "center" }}>
            <input
              type="checkbox"
              checked={prefs.wifiOnly}
              onChange={(e) => executar(async () => { await engine.updatePreferences({ wifiOnly: e.target.checked }); })}
            /><Texto mensagem={"Preferir sincronização somente em Wi-Fi"} /></label>
          <label style={{ display: "flex", gap: 8, alignItems: "center" }}>
            <input
              type="checkbox"
              checked={prefs.onDemandDownload}
              onChange={(e) => executar(async () => { await engine.updatePreferences({ onDemandDownload: e.target.checked }); })}
            /><Texto mensagem={"Baixar mídias grandes sob demanda ao abrir o projeto (economiza espaço local)"} /></label>
          <label><Texto mensagem={"Retenção do histórico de versões não fixadas (dias):"} />{" "}
            <input
              type="number"
              min={7}
              max={365}
              value={prefs.versionRetentionDays}
              onChange={(e) => {
                const days = Math.max(7, Math.min(365, Number(e.target.value) || 30));
                void executar(async () => { await engine.updatePreferences({ versionRetentionDays: days }); });
              }}
              style={{ width: 80, padding: "0.35rem" }}
            />
            <small style={{ marginLeft: 8, opacity: 0.8 }}><Texto mensagem={"(a lixeira permanece sempre com retenção de "} />{TRASH_RETENTION_DAYS}<Texto mensagem={" dias)"} /></small>
          </label>
          <label><Texto mensagem={"Limite do cache local (GiB):"} />{" "}
            <input
              type="number"
              min={1}
              max={64}
              value={Math.round(prefs.cacheMaxBytes / (1024 * 1024 * 1024))}
              onChange={(e) => {
                const gb = Math.max(1, Math.min(64, Number(e.target.value) || 2));
                void executar(async () => { await engine.updatePreferences({ cacheMaxBytes: gb * 1024 * 1024 * 1024 }); });
              }}
              style={{ width: 80, padding: "0.35rem" }}
            />
          </label>
          <div>
            <button
              type="button"
              className="button"
              onClick={() => executar(async () => {
                const ok = await engine.store.requestPersistence();
                setMensagem(ok ? "Armazenamento persistente concedido pelo navegador." : "O navegador mantém o cache sob política automática; recomendamos manter backups .sltbackup ou Google Drive conectado.");
              })}
            ><Texto mensagem={"Solicitar armazenamento persistente no navegador"} /></button>
          </div>
        </section>
      )}
      {etapaExclusaoConta !== "fechado" && (
        <div style={{ position: "fixed", inset: 0, display: "grid", placeItems: "center", zIndex: 60, padding: 16 }}>
          <div
            role="presentation"
            onClick={() => {
              if (!enviandoExclusaoConta) {
                setEtapaExclusaoConta("fechado");
                setErroExclusaoConta(null);
              }
            }}
            style={{ position: "absolute", inset: 0, background: "rgba(0,0,0,0.65)" }}
          />
          <div
            role="dialog"
            aria-modal="true"
            aria-labelledby="slt-excluir-conta-titulo"
            style={{ position: "relative", background: "#1c1c22", color: "inherit", borderRadius: 12, padding: "1.25rem", maxWidth: 480, width: "100%", display: "grid", gap: "0.85rem", border: "1px solid rgba(255,255,255,0.18)" }}
          >
            {etapaExclusaoConta === "aviso" ? (
              <>
                <h3 id="slt-excluir-conta-titulo" style={{ margin: 0 }}><Texto mensagem={"Tem certeza?"} /></h3>
                <p style={{ margin: 0 }}><Texto mensagem={"Sua conta do SLT Cloud Sync e todos os dados sincronizados serão apagados. Você tem 30 dias para desfazer a exclusão. Depois desse prazo, tudo será apagado definitivamente e não poderá ser recuperado."} /></p>
                {erroExclusaoConta && (
                  <p role="alert" style={{ margin: 0, color: "#ff8a80" }}><Texto mensagem={erroExclusaoConta} /></p>
                )}
                <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "flex-end" }}>
                  <button
                    type="button"
                    className="button"
                    disabled={enviandoExclusaoConta}
                    onClick={() => {
                      setEtapaExclusaoConta("fechado");
                      setErroExclusaoConta(null);
                    }}
                  ><Texto mensagem={"Cancelar"} /></button>
                  <button
                    type="button"
                    className="button button--primary"
                    disabled={enviandoExclusaoConta}
                    onClick={() => { void pedirCodigoExclusaoConta(); }}
                  >
                    {(enviandoExclusaoConta ? <Texto mensagem={"Enviando código…"} /> : <Texto mensagem={"Continuar"} />)}
                  </button>
                </div>
              </>
            ) : (
              <>
                <h3 id="slt-excluir-conta-titulo" style={{ margin: 0 }}><Texto mensagem={"Digite o código de confirmação"} /></h3>
                <p style={{ margin: 0 }}><Texto mensagem={"Enviamos um código de 8 caracteres para o e-mail da sua conta Google ("} />{session.emailMasked}<Texto mensagem={"). Ele vale por 15 minutos."} /></p>
                <label style={{ display: "grid", gap: 6 }}>
                  <span><Texto mensagem={"Código de 8 caracteres"} /></span>
                  <AtributosTraduzidos atributos={["placeholder"]}><input
                    type="text"
                    value={codigoExclusaoConta}
                    onChange={(e) => setCodigoExclusaoConta(e.target.value.toUpperCase())}
                    placeholder="Ex.: A7K9M2P4"
                    maxLength={12}
                    autoComplete="one-time-code"
                    disabled={enviandoExclusaoConta}
                    style={{ padding: "0.55rem 0.7rem", letterSpacing: "0.14em", fontFamily: "monospace", fontSize: "1.05rem" }}
                  /></AtributosTraduzidos>
                </label>
                {erroExclusaoConta && (
                  <p role="alert" style={{ margin: 0, color: "#ff8a80" }}><Texto mensagem={erroExclusaoConta} /></p>
                )}
                <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "space-between", alignItems: "center" }}>
                  <button
                    type="button"
                    className="button"
                    disabled={enviandoExclusaoConta}
                    onClick={() => { void pedirCodigoExclusaoConta(); }}
                  ><Texto mensagem={"Pedir novo código"} /></button>
                  <div style={{ display: "flex", gap: 8 }}>
                    <button
                      type="button"
                      className="button"
                      disabled={enviandoExclusaoConta}
                      onClick={() => {
                        setEtapaExclusaoConta("fechado");
                        setErroExclusaoConta(null);
                      }}
                    ><Texto mensagem={"Cancelar"} /></button>
                    <button
                      type="button"
                      className="button button--primary"
                      disabled={enviandoExclusaoConta || codigoExclusaoConta.replace(/[\s-]+/g, "").length !== 8}
                      onClick={() => { void confirmarCodigoExclusaoConta(); }}
                    >
                      {(enviandoExclusaoConta ? <Texto mensagem={"Confirmando…"} /> : <Texto mensagem={"Confirmar exclusão"} />)}
                    </button>
                  </div>
                </div>
              </>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
