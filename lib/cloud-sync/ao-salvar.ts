/**
 * "A cada alteração" do SLT Cloud na Web: cada salvamento de um estúdio (música, vídeo, imagem)
 * agenda uma sincronização em segundo plano, alguns segundos depois do último salvamento.
 *
 * Só envia o que mudou: a indexação compara a impressão digital de cada projeto e reaproveita o hash
 * das mídias que não mudaram (tamanho e data), então uma mudança de volume, efeito ou corte manda só o
 * projeto; uma faixa nova (separação por IA, restauração) é lida e enviada uma vez. Nunca bloqueia o
 * estúdio: tudo roda de forma assíncrona e o andamento aparece no indicador do SLT Cloud.
 */

export const AGENDAMENTO_STORAGE_KEY = "slt_cloud_auto_schedule";
export const ESPERA_APOS_SALVAR_MS = 4000;
/** Evento da janela com o andamento do envio automático (lido pelo indicador do SLT Cloud). */
export const EVENTO_ATIVIDADE = "slt-cloud:atividade";

export interface AtividadeDoSltCloud {
  ativo: boolean;
  fase: string;
  percentual: number | null;
  erro?: string | null;
}

function anunciar(a: AtividadeDoSltCloud): void {
  try {
    window.dispatchEvent(new CustomEvent<AtividadeDoSltCloud>(EVENTO_ATIVIDADE, { detail: a }));
  } catch {
    // ambiente sem janela
  }
}

let espera: ReturnType<typeof setTimeout> | null = null;
let pendente = false;

function agendamentoACadaAlteracao(): boolean {
  try {
    return typeof window !== "undefined" && window.localStorage.getItem(AGENDAMENTO_STORAGE_KEY) === "on_change";
  } catch {
    return false;
  }
}

/** Avisa que um projeto foi salvo. Não faz nada se o agendamento não for "A cada alteração". */
export function avisarProjetoSalvo(): void {
  if (!agendamentoACadaAlteracao()) return;
  if (espera) clearTimeout(espera);
  espera = setTimeout(() => {
    espera = null;
    void enviar();
  }, ESPERA_APOS_SALVAR_MS);
}

function agendamentoAtual(): string {
  try {
    return typeof window !== "undefined" ? window.localStorage.getItem(AGENDAMENTO_STORAGE_KEY) ?? "on_open" : "manual";
  } catch {
    return "manual";
  }
}

/**
 * Sincronização/backup ao abrir o site ("Ao abrir o app", diário ou semanal): começa alguns segundos depois
 * da página, segue em segundo plano e só aparece no selo discreto. Os detalhes ficam na Central do SLT Cloud.
 */
export function sincronizarAoAbrirSeDevido(): void {
  if (typeof window === "undefined") return;
  if (window.location.pathname.startsWith("/cloud-sync")) return; // a Central faz isso com o andamento completo
  const sched = agendamentoAtual();
  let ultimo = 0;
  try {
    ultimo = Number(window.localStorage.getItem("slt_cloud_last_auto_sync_ms") ?? "0") || 0;
  } catch {
    ultimo = 0;
  }
  const passou = Date.now() - ultimo;
  const devido =
    (sched === "on_open" && passou >= 5 * 60 * 1000) ||
    (sched === "on_change" && passou >= 5 * 60 * 1000) ||
    (sched === "daily" && passou >= 24 * 3600 * 1000) ||
    (sched === "weekly" && passou >= 7 * 24 * 3600 * 1000);
  if (!devido) return;
  setTimeout(() => {
    void enviar("Sincronizando em segundo plano", true);
  }, 3000);
}

/**
 * Sincronização ou backup que ficou pela metade (aba fechada no meio): retoma em segundo plano,
 * sem perguntar nada. O envio é idempotente: o que já subiu não sobe de novo.
 */
export function retomarSincronizacaoInterrompida(): void {
  if (typeof window === "undefined") return;
  setTimeout(() => {
    void enviar("Retomando a sincronização", true);
  }, 2000);
}

async function enviar(fase = "Enviando alterações", aoAbrir = false): Promise<void> {
  if (!aoAbrir && !agendamentoACadaAlteracao()) return;
  if (typeof navigator !== "undefined" && navigator.onLine === false) {
    // Sem rede: fica pendente até o próximo salvamento ou a próxima abertura do SLT Cloud.
    return;
  }
  // Import dinâmico: o motor também importa a persistência dos estúdios.
  const { getWebCloudSyncEngine } = await import("./engine.ts");
  const engine = getWebCloudSyncEngine();
  try {
    if (!engine.session.authenticated) {
      const s = await engine.refreshSession();
      if (!s.authenticated || s.deletionPending) return;
    } else if (engine.session.deletionPending) {
      return;
    }
    if (engine.isSyncing) {
      pendente = true;
      const parar = engine.subscribe(() => {
        if (engine.isSyncing || !pendente) return;
        parar();
        pendente = false;
        avisarProjetoSalvo();
      });
      return;
    }
    anunciar({ ativo: true, fase, percentual: null });
    const pararAndamento = engine.subscribe(() => {
      const t = engine.activeTransfer;
      if (t && t.status === "running") {
        anunciar({ ativo: true, fase: t.phase || fase, percentual: Number.isFinite(t.percent) ? t.percent : null });
      }
    });
    let res: { errors: string[] };
    try {
      res = await engine.syncNow();
    } finally {
      pararAndamento();
    }
    anunciar({
      ativo: false,
      fase: res.errors.length ? "Não foi possível sincronizar" : aoAbrir ? "Projetos em dia na nuvem" : "Alterações salvas na nuvem",
      percentual: null,
      erro: res.errors[0] ?? null,
    });
    try {
      window.localStorage.setItem("slt_cloud_last_auto_sync_ms", String(Date.now()));
    } catch {
      // armazenamento indisponível
    }
  } catch (e) {
    // Falha de rede ou de sessão: tenta de novo no próximo salvamento.
    anunciar({ ativo: false, fase: "Não foi possível enviar", percentual: null, erro: e instanceof Error ? e.message : String(e) });
  }
}
