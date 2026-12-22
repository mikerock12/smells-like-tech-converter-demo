/**
 * Sistema de segurança e recuperação de processos da frente Web/PWA:
 *
 * 1) Fechamento abrupto (queda de energia, travamento, fechamento forçado da aba/navegador):
 *    registra trabalhos ativos em localStorage com heartbeat da aba (`status = "running"`).
 *    Ao reabrir, identifica registros da mesma sessão recarregada ou de abas mortas
 *    (sem heartbeat recente) e oferece retomar de onde parou.
 *
 * 2) Fechamento / saída normal com trabalho em andamento ("fechar sem querer"):
 *    mantém registro em memória dos processos ativos nesta aba com callbacks de cancelamento,
 *    permite pausar para continuar depois (`status = "paused_for_resume"`, preservando o
 *    checkpoint e arquivos estagiados em OPFS) ou cancelar e descartar completamente.
 */

export type TipoTrabalhoRecuperavel =
  | "conversion"
  | "cloud-sync"
  | "cloud-backup"
  | "video-studio"
  | "music-studio"
  | "image-editor"
  | "task";

export type EstadoTrabalhoRecuperavel = "running" | "paused_for_resume";

export interface ArquivoEstagiado {
  readonly opfsName: string;
  readonly name: string;
  readonly type: string;
  readonly size: number;
}

export interface PayloadTrabalhoRecuperavel {
  readonly ferramenta?: string;
  readonly opcoes?: Record<string, unknown>;
  readonly nomes?: readonly string[];
  readonly stagedFiles?: readonly ArquivoEstagiado[];
  readonly projectId?: string;
  readonly mode?: "sync" | "backup";
}

export interface TrabalhoRecuperavel {
  readonly id: string;
  readonly kind: TipoTrabalhoRecuperavel;
  readonly title: string;
  readonly route: string;
  readonly status: EstadoTrabalhoRecuperavel;
  readonly sessionId: string;
  readonly startedAtMs: number;
  readonly heartbeatMs: number;
  readonly progressPercent?: number;
  readonly stageLabel?: string;
  readonly payload?: PayloadTrabalhoRecuperavel;
}

export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

const STORAGE_KEY = "slt_recovery_journal_v1";
const SESSION_KEY = "slt_recovery_tab_session_v1";
const DEFAULT_STALE_MS = 12_000;
const HEARTBEAT_INTERVAL_MS = 3_000;
const MAX_OPFS_STAGE_BYTES = 64 * 1024 * 1024; // 64 MiB por trabalho no navegador
const OPFS_RECOVERY_DIR = "slt-recovery";

interface RegistroAtivoMemoria {
  entry: TrabalhoRecuperavel;
  cancel: () => void;
}

function gerarId(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return `rec-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export class GerenciadorDeRecuperacao {
  private readonly storage: StorageLike | null;
  private readonly sessionId: string;
  private readonly now: () => number;
  private readonly staleMs: number;
  private readonly ativosNaAba = new Map<string, RegistroAtivoMemoria>();
  private readonly listeners = new Set<() => void>();
  private heartbeatTimer: ReturnType<typeof setInterval> | null = null;

  constructor(options?: {
    storage?: StorageLike | null;
    sessionStorage?: StorageLike | null;
    sessionId?: string;
    now?: () => number;
    staleMs?: number;
  }) {
    this.storage = options?.storage !== undefined
      ? options.storage
      : (typeof window !== "undefined" ? safeStorage(() => window.localStorage) : null);
    this.now = options?.now ?? (() => Date.now());
    this.staleMs = options?.staleMs ?? DEFAULT_STALE_MS;

    if (options?.sessionId) {
      this.sessionId = options.sessionId;
    } else {
      const ss = options?.sessionStorage !== undefined
        ? options.sessionStorage
        : (typeof window !== "undefined" ? safeStorage(() => window.sessionStorage) : null);
      let existing: string | null = null;
      try {
        existing = ss?.getItem(SESSION_KEY) ?? null;
      } catch {
        existing = null;
      }
      if (existing) {
        this.sessionId = existing;
      } else {
        this.sessionId = gerarId();
        try {
          ss?.setItem(SESSION_KEY, this.sessionId);
        } catch {
          // Modo privado restrito: mantém sessionId só em memória.
        }
      }
    }
  }

  get currentSessionId(): string {
    return this.sessionId;
  }

  assinar(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  registrar(params: {
    id: string;
    kind: TipoTrabalhoRecuperavel;
    title: string;
    route: string;
    payload?: PayloadTrabalhoRecuperavel;
    onCancel: () => void;
  }): () => void {
    const agora = this.now();
    const entry: TrabalhoRecuperavel = {
      id: params.id,
      kind: params.kind,
      title: params.title,
      route: params.route,
      status: "running",
      sessionId: this.sessionId,
      startedAtMs: agora,
      heartbeatMs: agora,
      progressPercent: 0,
      payload: params.payload,
    };

    this.ativosNaAba.set(params.id, { entry, cancel: params.onCancel });
    this.upsertJournal(entry);
    this.iniciarHeartbeat();
    this.emitir();

    return () => {
      this.concluir(params.id);
    };
  }

  atualizarProgresso(id: string, progressPercent?: number, stageLabel?: string): void {
    const ativo = this.ativosNaAba.get(id);
    if (!ativo || ativo.entry.status === "paused_for_resume") return;

    const clamped = typeof progressPercent === "number" && Number.isFinite(progressPercent)
      ? Math.max(0, Math.min(100, Math.round(progressPercent)))
      : ativo.entry.progressPercent;
    const stage = stageLabel && stageLabel.trim() ? stageLabel.trim() : ativo.entry.stageLabel;

    const pctChanged = clamped !== ativo.entry.progressPercent
      && (ativo.entry.progressPercent === undefined || clamped === undefined || Math.abs(clamped - ativo.entry.progressPercent) >= 5);
    const stageChanged = stage !== ativo.entry.stageLabel;
    if (!pctChanged && !stageChanged) return;

    const atualizado: TrabalhoRecuperavel = {
      ...ativo.entry,
      progressPercent: clamped,
      stageLabel: stage,
      heartbeatMs: this.now(),
    };
    ativo.entry = atualizado;
    this.upsertJournal(atualizado);
  }

  atualizarPayload(id: string, patch: Partial<PayloadTrabalhoRecuperavel>): void {
    const ativo = this.ativosNaAba.get(id);
    if (!ativo) {
      const entries = this.lerJournal();
      const idx = entries.findIndex((e) => e.id === id);
      if (idx < 0) return;
      entries[idx] = { ...entries[idx], payload: { ...entries[idx].payload, ...patch } };
      this.gravarJournal(entries);
      return;
    }

    const atualizado: TrabalhoRecuperavel = {
      ...ativo.entry,
      payload: { ...ativo.entry.payload, ...patch },
      heartbeatMs: this.now(),
    };
    ativo.entry = atualizado;
    this.upsertJournal(atualizado);
  }

  /**
   * Conclui um trabalho em memória e remove do diário persistido — EXCETO se ele foi
   * explicitamente marcado como `paused_for_resume` antes de encerrar os workers.
   */
  concluir(id: string): void {
    const existia = this.ativosNaAba.delete(id);
    this.pararHeartbeatSeVazio();

    const entries = this.lerJournal();
    const existente = entries.find((e) => e.id === id);
    if (existente && existente.status !== "paused_for_resume") {
      this.gravarJournal(entries.filter((e) => e.id !== id));
    }

    if (existia) this.emitir();
  }

  listarAtivosNaAba(): TrabalhoRecuperavel[] {
    return [...this.ativosNaAba.values()].map((item) => item.entry);
  }

  resumoAtivosNaAba(): string {
    return descreverTrabalhos(this.listarAtivosNaAba());
  }

  /**
   * Marca todos os trabalhos ativos desta aba como `paused_for_resume` no diário
   * e então interrompe os workers de forma segura sem apagar o checkpoint.
   */
  interromperParaContinuarDepois(): number {
    const ativos = [...this.ativosNaAba.values()];
    if (ativos.length === 0) return 0;

    const agora = this.now();
    const ids = new Set(ativos.map((a) => a.entry.id));
    const entries = this.lerJournal();
    const byId = new Map(entries.map((e) => [e.id, e]));

    for (const ativo of ativos) {
      const paused: TrabalhoRecuperavel = {
        ...ativo.entry,
        status: "paused_for_resume",
        heartbeatMs: agora,
      };
      ativo.entry = paused;
      byId.set(paused.id, paused);
    }

    this.gravarJournal([...byId.values()]);

    for (const ativo of ativos) {
      try {
        ativo.cancel();
      } catch {
        // Ignora erro ao encerrar worker durante pausa controlada.
      }
      this.ativosNaAba.delete(ativo.entry.id);
    }

    this.pararHeartbeatSeVazio();
    this.emitir();
    return ids.size;
  }

  /** Cancela todos os trabalhos ativos nesta aba e apaga seus checkpoints do diário. */
  cancelarTodosAtivos(): number {
    const ativos = [...this.ativosNaAba.values()];
    if (ativos.length === 0) return 0;

    const ids = new Set(ativos.map((a) => a.entry.id));
    for (const ativo of ativos) {
      this.ativosNaAba.delete(ativo.entry.id);
      try {
        ativo.cancel();
      } catch {
        // Ignora erro de cancelamento.
      }
    }

    const restantes = this.lerJournal().filter((e) => !ids.has(e.id));
    this.gravarJournal(restantes);
    this.pararHeartbeatSeVazio();
    this.emitir();

    for (const id of ids) {
      void limparArquivosEstagiados(id);
    }
    return ids.size;
  }

  /**
   * Retorna trabalhos pendentes que podem ser retomados nesta abertura:
   * - qualquer registro `paused_for_resume` que não esteja rodando agora nesta aba;
   * - qualquer registro `running` da mesma sessão (recarregamento/crash da aba);
   * - qualquer registro `running` de outra aba cujo heartbeat expirou (fechamento abrupto/queda).
   */
  obterRecuperaveis(): TrabalhoRecuperavel[] {
    const agora = this.now();
    const entries = this.lerJournal();
    return entries.filter((entry) => {
      if (this.ativosNaAba.has(entry.id)) return false;
      if (entry.status === "paused_for_resume") return true;
      if (entry.sessionId === this.sessionId) return true;
      return agora - entry.heartbeatMs > this.staleMs;
    });
  }

  obterPorId(id: string): TrabalhoRecuperavel | null {
    return this.lerJournal().find((e) => e.id === id) ?? null;
  }

  consumir(id: string): void {
    const entries = this.lerJournal();
    const filtrados = entries.filter((e) => e.id !== id);
    if (filtrados.length !== entries.length) {
      this.gravarJournal(filtrados);
      this.emitir();
    }
  }

  descartarTodos(): void {
    const recuperaveis = this.obterRecuperaveis();
    if (recuperaveis.length === 0) return;
    const descartarIds = new Set(recuperaveis.map((r) => r.id));
    const restantes = this.lerJournal().filter((e) => !descartarIds.has(e.id));
    this.gravarJournal(restantes);
    this.emitir();

    for (const id of descartarIds) {
      void limparArquivosEstagiados(id);
    }
  }

  pulsarHeartbeat(): void {
    if (this.ativosNaAba.size === 0) return;
    const agora = this.now();
    const entries = this.lerJournal();
    let mudou = false;
    const atualizados = entries.map((e) => {
      const ativo = this.ativosNaAba.get(e.id);
      if (!ativo || e.status === "paused_for_resume") return e;
      ativo.entry = { ...ativo.entry, heartbeatMs: agora };
      mudou = true;
      return ativo.entry;
    });
    if (mudou) this.gravarJournal(atualizados);
  }

  destruir(): void {
    this.ativosNaAba.clear();
    this.pararHeartbeatSeVazio();
  }

  private iniciarHeartbeat(): void {
    if (this.heartbeatTimer !== null || typeof setInterval !== "function") return;
    const timer = setInterval(() => this.pulsarHeartbeat(), HEARTBEAT_INTERVAL_MS);
    if (timer && typeof timer === "object" && "unref" in timer && typeof (timer as { unref: unknown }).unref === "function") {
      (timer as { unref(): void }).unref();
    }
    this.heartbeatTimer = timer;
  }

  private pararHeartbeatSeVazio(): void {
    if (this.ativosNaAba.size > 0 || this.heartbeatTimer === null) return;
    clearInterval(this.heartbeatTimer);
    this.heartbeatTimer = null;
  }

  private upsertJournal(entry: TrabalhoRecuperavel): void {
    const entries = this.lerJournal();
    const idx = entries.findIndex((e) => e.id === entry.id);
    if (idx >= 0) entries[idx] = entry;
    else entries.push(entry);
    this.gravarJournal(entries);
  }

  private lerJournal(): TrabalhoRecuperavel[] {
    if (!this.storage) return [];
    try {
      const raw = this.storage.getItem(STORAGE_KEY);
      if (!raw) return [];
      const parsed = JSON.parse(raw) as { entries?: unknown };
      if (!parsed || !Array.isArray(parsed.entries)) return [];
      return parsed.entries.filter((item): item is TrabalhoRecuperavel => {
        if (!item || typeof item !== "object") return false;
        const r = item as Record<string, unknown>;
        return typeof r.id === "string" && typeof r.title === "string" && typeof r.kind === "string";
      });
    } catch {
      return [];
    }
  }

  private gravarJournal(entries: TrabalhoRecuperavel[]): void {
    if (!this.storage) return;
    try {
      if (entries.length === 0) {
        this.storage.removeItem(STORAGE_KEY);
      } else {
        this.storage.setItem(STORAGE_KEY, JSON.stringify({ schemaVersion: 1, entries }));
      }
    } catch {
      // Quota excedida ou armazenamento bloqueado: não quebra o processamento.
    }
  }

  private emitir(): void {
    for (const listener of this.listeners) {
      try {
        listener();
      } catch {
        // Ignora erro em ouvinte de UI.
      }
    }
  }
}

function safeStorage(getter: () => Storage): StorageLike | null {
  try {
    return getter();
  } catch {
    return null;
  }
}

export function descreverTrabalhos(itens: readonly TrabalhoRecuperavel[]): string {
  if (itens.length === 0) return "";
  if (itens.length === 1) {
    const item = itens[0];
    const prog = typeof item.progressPercent === "number" && item.progressPercent > 0 && item.progressPercent < 100
      ? ` (${item.progressPercent}%${item.stageLabel ? ` · ${item.stageLabel}` : ""})`
      : "";
    return `${item.title}${prog}`;
  }
  const previa = itens.slice(0, 2).map((i) => i.title).join(", ");
  const extra = itens.length > 2 ? ` e mais ${itens.length - 2}` : "";
  return `${itens.length} processos (${previa}${extra})`;
}

export function destinoDeRetomada(itens: readonly TrabalhoRecuperavel[]): string {
  const primeiro = itens[0];
  if (!primeiro) return "/";
  if (primeiro.kind === "cloud-backup") return "/cloud-sync?retomar=backup";
  if (primeiro.kind === "cloud-sync") return "/cloud-sync?retomar=sync";
  if (primeiro.kind === "conversion") return `/converter?retomar=${encodeURIComponent(primeiro.id)}`;
  if (primeiro.kind === "video-studio") {
    return primeiro.payload?.projectId
      ? `/estudio?projeto=${encodeURIComponent(primeiro.payload.projectId)}`
      : "/estudio";
  }
  if (primeiro.kind === "music-studio") return "/estudio/musica";
  if (primeiro.kind === "image-editor") {
    return primeiro.payload?.projectId
      ? `/editor/imagem?projeto=${encodeURIComponent(primeiro.payload.projectId)}`
      : "/editor/imagem";
  }
  return primeiro.route || "/";
}

// ==================== Staging best-effort em OPFS para conversões do navegador ====================

export type EntradaParaEstagiar = File | { readonly blob: Blob; readonly name: string; readonly type?: string };

export async function estagiarArquivosParaRecuperacao(
  jobId: string,
  files: readonly EntradaParaEstagiar[],
): Promise<ArquivoEstagiado[]> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory || files.length === 0) {
    return [];
  }
  const normalizados = files.map((item) => (
    "blob" in item
      ? { blob: item.blob, name: item.name, type: item.type ?? item.blob.type }
      : { blob: item, name: item.name, type: item.type }
  ));
  const totalBytes = normalizados.reduce((soma, f) => soma + f.blob.size, 0);
  if (totalBytes <= 0 || totalBytes > MAX_OPFS_STAGE_BYTES) return [];

  try {
    const root = await navigator.storage.getDirectory();
    const recDir = await root.getDirectoryHandle(OPFS_RECOVERY_DIR, { create: true });
    const jobDir = await recDir.getDirectoryHandle(jobId, { create: true });
    const staged: ArquivoEstagiado[] = [];
    for (let i = 0; i < normalizados.length; i++) {
      const f = normalizados[i];
      const opfsName = `${String(i).padStart(3, "0")}.bin`;
      const handle = await jobDir.getFileHandle(opfsName, { create: true });
      const writable = await handle.createWritable();
      await writable.write(await f.blob.arrayBuffer());
      await writable.close();
      staged.push({ opfsName, name: f.name, type: f.type, size: f.blob.size });
    }
    return staged;
  } catch {
    return [];
  }
}

export async function lerArquivosEstagiados(
  jobId: string,
  staged: readonly ArquivoEstagiado[],
): Promise<File[]> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory || staged.length === 0) {
    return [];
  }
  try {
    const root = await navigator.storage.getDirectory();
    const recDir = await root.getDirectoryHandle(OPFS_RECOVERY_DIR);
    const jobDir = await recDir.getDirectoryHandle(jobId);
    const files: File[] = [];
    for (const meta of staged) {
      const handle = await jobDir.getFileHandle(meta.opfsName);
      const raw = await handle.getFile();
      files.push(new File([await raw.arrayBuffer()], meta.name, { type: meta.type || raw.type }));
    }
    return files;
  } catch {
    return [];
  }
}

export async function limparArquivosEstagiados(jobId: string): Promise<void> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return;
  try {
    const root = await navigator.storage.getDirectory();
    const recDir = await root.getDirectoryHandle(OPFS_RECOVERY_DIR);
    await recDir.removeEntry(jobId, { recursive: true });
  } catch {
    // Pasta já removida ou inexistente.
  }
}

// ==================== Singleton de navegador ====================

let singleton: GerenciadorDeRecuperacao | null = null;

export function obterGerenciadorDeRecuperacao(): GerenciadorDeRecuperacao {
  singleton ??= new GerenciadorDeRecuperacao();
  return singleton;
}

export function registrarTrabalhoRecuperavel(params: {
  id: string;
  kind: TipoTrabalhoRecuperavel;
  title: string;
  route: string;
  payload?: PayloadTrabalhoRecuperavel;
  onCancel: () => void;
}): () => void {
  return obterGerenciadorDeRecuperacao().registrar(params);
}

export function atualizarProgressoRecuperavel(id: string, progressPercent?: number, stageLabel?: string): void {
  obterGerenciadorDeRecuperacao().atualizarProgresso(id, progressPercent, stageLabel);
}

export function atualizarPayloadRecuperavel(id: string, patch: Partial<PayloadTrabalhoRecuperavel>): void {
  obterGerenciadorDeRecuperacao().atualizarPayload(id, patch);
}

export function concluirTrabalhoRecuperavel(id: string): void {
  obterGerenciadorDeRecuperacao().concluir(id);
}

export function listarTrabalhosAtivosNaAba(): TrabalhoRecuperavel[] {
  return obterGerenciadorDeRecuperacao().listarAtivosNaAba();
}

export function resumoTrabalhosAtivosNaAba(): string {
  return obterGerenciadorDeRecuperacao().resumoAtivosNaAba();
}

export function interromperParaContinuarDepois(): number {
  return obterGerenciadorDeRecuperacao().interromperParaContinuarDepois();
}

export function cancelarTodosAtivos(): number {
  return obterGerenciadorDeRecuperacao().cancelarTodosAtivos();
}

export function obterTrabalhosRecuperaveis(): TrabalhoRecuperavel[] {
  return obterGerenciadorDeRecuperacao().obterRecuperaveis();
}

export function obterTrabalhoRecuperavelPorId(id: string): TrabalhoRecuperavel | null {
  return obterGerenciadorDeRecuperacao().obterPorId(id);
}

export function consumirTrabalhoRecuperavel(id: string): void {
  obterGerenciadorDeRecuperacao().consumir(id);
}

export function descartarTrabalhosRecuperaveis(): void {
  obterGerenciadorDeRecuperacao().descartarTodos();
}

export function assinarEstadoDeRecuperacao(listener: () => void): () => void {
  return obterGerenciadorDeRecuperacao().assinar(listener);
}
