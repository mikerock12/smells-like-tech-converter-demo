import { detectFormat, formatFromFileName, kindOf } from "@/packages/converter-core/index.mjs";
import type { FormatId } from "@/packages/converter-core/index.mjs";
import { ferramenta as buscarFerramenta } from "@/packages/converter-core/catalogo.mjs";
import { alvoValido, extensaoDoVolume } from "@/packages/converter-core/volume-igual.mjs";

import { Acompanhamento } from "@/lib/segundo-plano";
import {
  atualizarPayloadRecuperavel,
  atualizarProgressoRecuperavel,
  concluirTrabalhoRecuperavel,
  estagiarArquivosParaRecuperacao,
  limparArquivosEstagiados,
  obterTrabalhoRecuperavelPorId,
  registrarTrabalhoRecuperavel,
} from "../recuperacao";

import { type Opcoes } from "./ferramentas";
import { ConversionError, type CodificarAudioRequest, type Entrada, type IgualarVolumeRequest, type Saida, type WorkerRequest, type WorkerResponse } from "./protocol";

export type JobStatus = "pending" | "running" | "done" | "failed" | "cancelled";

export interface Resultado {
  readonly blob: Blob;
  readonly url: string;
  readonly nome: string;
  /** A pasta dele no lote ("Rock - mesmo volume/Ao vivo"), quando veio de uma pasta. */
  readonly pasta?: string;
  readonly tamanho: number;
  readonly largura?: number;
  readonly altura?: number;
  readonly duracao?: number;
  readonly paginas?: number;
}

export interface Job {
  readonly id: string;
  readonly ferramenta: string;
  readonly titulo: string;
  readonly nomes: readonly string[];
  readonly inputSize: number;
  readonly formato: FormatId | null;
  readonly status: JobStatus;
  readonly progress: number;
  readonly segundosRestantes: number | null;
  readonly etapa: string;
  readonly error: string | null;
  /** A etapa que falhou e a mensagem técnica, no "Detalhes" do erro. */
  readonly erroDetalhes?: string | null;
  readonly resultados: readonly Resultado[] | null;
  readonly nota: string | null;
  readonly startedAt: number | null;
  readonly finishedAt: number | null;
}

interface InternalJob extends Job {
  entradas: Entrada[];
  opcoes: Opcoes;
  /** A pasta de saída deste arquivo, quando ele veio de uma pasta. */
  pasta?: string;
  /** Lote grande: um registro de recuperação e um aviso só, no fim. */
  lote?: string;
}

/** Acima disto, o lote vira um registro só: centenas de arquivos não viram centenas de avisos. */
const LOTE_GRANDE = 20;

/** Ferramentas que juntam vários arquivos numa saída só. */
export const FERRAMENTAS_DE_LOTE = new Set(["pdf.juntar", "imagem.para-pdf"]);

/** Ferramentas que rodam na página, e não no worker. */
const NA_PAGINA = new Set(["audio.converter", "audio.editar", "pdf.para-imagens", "pdf.para-texto", "imagem.ocr", "voz.narrar", "audio.separar-faixas", "video.voz", "video.dublar", "audio.dublar", "audio.restaurar", "audio.normalizar"]);

const NO_JOBS: Job[] = [];

/** Lê a assinatura do arquivo; a extensão só desempata. */
export async function identificar(arquivo: File): Promise<FormatId | null> {
  const cabecalho = new Uint8Array(await arquivo.slice(0, 64).arrayBuffer());
  const assinatura = detectFormat(cabecalho);
  const extensao = formatFromFileName(arquivo.name);
  return assinatura ?? (extensao === "jxl" ? null : extensao);
}

/**
 * A oficina: fila de tarefas locais.
 *
 * Distribui o trabalho entre Web Workers (imagem, PDF, vídeo, legenda) e a própria
 * página (áudio, leitura de PDF, OCR), informa progresso de verdade e permite cancelar.
 * Nada aqui fala com a rede.
 */
export class Oficina {
  private jobs: InternalJob[] = [];
  private readonly listeners = new Set<() => void>();
  private readonly workers: Worker[] = [];
  private readonly ocupados = new Map<Worker, string>();
  private readonly naPagina = new Set<string>();
  private readonly canceladosNaPagina = new Set<string>();
  /** Porcentagem e tempo no título da aba e nas notificações, um por job em andamento. */
  private readonly acompanhamentos = new Map<string, Acompanhamento>();
  private readonly maxParallel: number;
  private snapshot: Job[] = NO_JOBS;
  private disposed = false;
  private pumping = false;

  constructor(maxParallel?: number) {
    const cores = typeof navigator !== "undefined" ? navigator.hardwareConcurrency || 2 : 2;
    this.maxParallel = Math.max(1, Math.min(maxParallel ?? cores - 1, 3));
  }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  getSnapshot = (): Job[] => this.snapshot;

  /**
   * Coloca arquivos na fila para uma ferramenta. Ferramentas de lote viram um job só;
   * as outras, um job por arquivo. Devolve os ids criados. `pastas` diz onde cada arquivo
   * fica na saída, na mesma ordem.
   */
  async add(ferramentaId: string, arquivos: readonly File[], opcoes: Opcoes, pastas: readonly (string | undefined)[] = []): Promise<string[]> {
    const ferramenta = buscarFerramenta(ferramentaId);
    if (!ferramenta) throw new Error(`Ferramenta desconhecida: ${ferramentaId}`);

    const entradas: Entrada[] = [];
    for (const arquivo of arquivos) {
      const formato = await identificar(arquivo);
      entradas.push({ nome: arquivo.name, arquivo, formato });
    }

    const grupos = FERRAMENTAS_DE_LOTE.has(ferramentaId) ? [entradas] : entradas.map((entrada) => [entrada]);
    const ids: string[] = [];
    const lote = grupos.length > LOTE_GRANDE ? `lote-${crypto.randomUUID()}` : undefined;
    const novos: InternalJob[] = [];

    for (const [indice, grupo] of grupos.entries()) {
      const aceito = grupo.every((entrada) => entrada.formato !== null && ferramenta.entradas.includes(kindOf(entrada.formato) as never));
      const id = crypto.randomUUID();
      ids.push(id);
      const nomes = grupo.map((entrada) => entrada.nome);
      novos.push(
        {
          id,
          pasta: grupos.length === entradas.length ? pastas[indice] : undefined,
          lote,
          ferramenta: ferramentaId,
          titulo: ferramenta.titulo,
          nomes,
          inputSize: grupo.reduce((soma, entrada) => soma + entrada.arquivo.size, 0),
          formato: grupo[0]?.formato ?? null,
          status: aceito ? "pending" : "failed",
          progress: 0,
          segundosRestantes: null,
          etapa: "",
          error: aceito ? null : `“${ferramenta.titulo}” não aceita ${nomes.join(", ")}.`,
          resultados: null,
          nota: null,
          startedAt: null,
          finishedAt: null,
          entradas: grupo,
          opcoes: { ...opcoes },
        },
      );

      if (!lote && aceito && typeof window !== "undefined") {
        const resumoNome = nomes.length > 1 ? `${nomes.length} arquivos (${nomes[0]})` : (nomes[0] ?? "");
        const titulo = resumoNome ? `${ferramenta.titulo} · ${resumoNome}` : ferramenta.titulo;
        registrarTrabalhoRecuperavel({
          id,
          kind: "conversion",
          title: titulo,
          route: "/converter",
          payload: {
            ferramenta: ferramentaId,
            opcoes: { ...opcoes } as Record<string, unknown>,
            nomes,
          },
          onCancel: () => this.cancel(id),
        });
        void estagiarArquivosParaRecuperacao(
          id,
          grupo.map((entrada) => ({ blob: entrada.arquivo, name: entrada.nome, type: entrada.arquivo.type })),
        ).then((stagedFiles) => {
          if (stagedFiles.length > 0) {
            atualizarPayloadRecuperavel(id, { stagedFiles });
          }
        });
      }
    }

    this.jobs = [...this.jobs, ...novos];
    if (lote && typeof window !== "undefined" && novos.some((job) => job.status === "pending")) {
      registrarTrabalhoRecuperavel({
        id: lote,
        kind: "conversion",
        title: `${ferramenta.titulo} · ${novos.length} arquivos (${novos[0].nomes[0]})`,
        route: "/converter",
        payload: { ferramenta: ferramentaId, opcoes: { ...opcoes } as Record<string, unknown>, nomes: novos.slice(0, 5).map((job) => job.nomes[0]) },
        onCancel: () => { for (const job of this.jobs.filter((item) => item.lote === lote)) this.cancel(job.id); },
      });
    }
    this.publish();
    this.pump();
    return ids;
  }

  cancel(id: string): void {
    const job = this.jobs.find((item) => item.id === id);
    if (!job || job.status === "done" || job.status === "failed" || job.status === "cancelled") return;

    for (const [worker, jobId] of this.ocupados) {
      if (jobId === id) {
        worker.postMessage({ type: "cancel", jobId: id } satisfies WorkerRequest);
        this.ocupados.delete(worker);
      }
    }
    if (this.naPagina.has(id)) this.canceladosNaPagina.add(id);

    this.update(id, { status: "cancelled", etapa: "", progress: 0, finishedAt: Date.now() });
    this.pump();
  }

  remove(id: string): void {
    const job = this.jobs.find((item) => item.id === id);
    for (const resultado of job?.resultados ?? []) URL.revokeObjectURL(resultado.url);
    this.jobs = this.jobs.filter((item) => item.id !== id);
    this.publish();
  }

  clearFinished(): void {
    for (const job of this.jobs) {
      if (job.status !== "pending" && job.status !== "running") {
        for (const resultado of job.resultados ?? []) URL.revokeObjectURL(resultado.url);
      }
    }
    this.jobs = this.jobs.filter((job) => job.status === "pending" || job.status === "running");
    this.publish();
  }

  /** Reprocessa um job que terminou (ou falhou) com opções novas. */
  retry(id: string, opcoes?: Opcoes): void {
    this.jobs = this.jobs.map((job) => {
      if (job.id !== id || job.status === "running") return job;
      for (const resultado of job.resultados ?? []) URL.revokeObjectURL(resultado.url);
      return {
        ...job,
        status: "pending",
        progress: 0,
        segundosRestantes: null,
        etapa: "",
        resultados: null,
        nota: null,
        error: null,
        startedAt: null,
        finishedAt: null,
        opcoes: opcoes ? { ...opcoes } : job.opcoes,
      };
    });
    this.publish();
    this.pump();
  }

  dispose(): void {
    this.disposed = true;
    for (const job of this.jobs) {
      if (job.status === "pending" || job.status === "running") {
        concluirTrabalhoRecuperavel(job.id);
      }
    }
    for (const acompanhamento of this.acompanhamentos.values()) acompanhamento.terminar();
    this.acompanhamentos.clear();
    for (const worker of this.workers) worker.terminate();
    this.workers.length = 0;
    this.ocupados.clear();
    for (const job of this.jobs) for (const resultado of job.resultados ?? []) URL.revokeObjectURL(resultado.url);
    this.jobs = [];
    this.publish();
  }

  // ==================== execução ====================

  private pump(): void {
    if (this.disposed || this.pumping) return;
    this.pumping = true;
    void this.drain().finally(() => {
      this.pumping = false;
    });
  }

  private async drain(): Promise<void> {
    while (!this.disposed) {
      const emAndamento = this.ocupados.size + this.naPagina.size;
      if (emAndamento >= this.maxParallel) return;

      const next = this.jobs.find((job) => job.status === "pending");
      if (!next) return;

      this.update(next.id, { status: "running", etapa: "preparando", startedAt: Date.now() });

      if (NA_PAGINA.has(next.ferramenta)) {
        this.naPagina.add(next.id);
        void this.executarNaPagina(next.id);
        continue;
      }

      let worker: Worker | null;
      try {
        worker = await this.acquireWorker();
      } catch {
        this.update(next.id, { status: "failed", error: "O motor não carregou. Aguarde a preparação do modo offline ou reconecte para baixar os recursos; depois tente novamente.", etapa: "", finishedAt: Date.now() });
        continue;
      }
      if (!worker) {
        this.update(next.id, { status: "pending", etapa: "", startedAt: null });
        return;
      }
      this.ocupados.set(worker, next.id);
      worker.postMessage({
        type: "tarefa",
        jobId: next.id,
        ferramenta: next.ferramenta,
        entradas: next.entradas,
        opcoes: next.opcoes,
      } satisfies WorkerRequest);
    }
  }

  private async acquireWorker(): Promise<Worker | null> {
    const livre = this.workers.find((worker) => !this.ocupados.has(worker));
    if (livre) return livre;
    if (this.workers.length >= this.maxParallel) return null;

    // Importado sob demanda e só no navegador: durante a renderização no servidor não
    // existe Worker, e o empacotador precisa resolver a URL do lado do cliente.
    const { default: Fabrica } = await import("@/workers/media.worker?worker");
    const worker = new Fabrica({ name: `oficina-${this.workers.length + 1}` });

    worker.addEventListener("message", (event: MessageEvent<WorkerResponse>) => this.handleMessage(worker, event.data));
    worker.addEventListener("error", () => {
      const jobId = this.ocupados.get(worker);
      if (jobId) {
        this.update(jobId, { status: "failed", error: "O conversor parou de responder.", etapa: "", finishedAt: Date.now() });
        this.ocupados.delete(worker);
        this.pump();
      }
    });

    this.workers.push(worker);
    return worker;
  }

  private handleMessage(worker: Worker, message: WorkerResponse): void {
    const job = this.jobs.find((item) => item.id === message.jobId);
    if (!job || job.status === "cancelled") return;

    if (message.type === "progress") {
      this.update(message.jobId, { etapa: message.etapa, progress: message.fraction });
      return;
    }

    this.ocupados.delete(worker);
    if (message.type === "failed") this.falhar(message.jobId, message.message, message.detalhes);
    else this.concluir(message.jobId, message.saidas, message.nota);
    this.pump();
  }

  /** Áudio, leitura de PDF e OCR rodam aqui, com a mesma cara para a interface. */
  private async executarNaPagina(jobId: string): Promise<void> {
    const job = this.jobs.find((item) => item.id === jobId);
    if (!job) return;

    const contexto = {
      jobId,
      ferramenta: job.ferramenta,
      entradas: job.entradas,
      opcoes: job.opcoes,
      progresso: (etapa: string, fraction: number, segundosRestantes: number | null = null) =>
        this.update(jobId, { etapa, progress: Math.max(0, Math.min(1, fraction)), segundosRestantes }),
      cancelado: () => this.disposed || this.canceladosNaPagina.has(jobId),
    };

    try {
      let resultado: { saidas: Saida[]; nota?: string };
      if (job.ferramenta === "audio.converter" || job.ferramenta === "audio.editar") {
        resultado = await this.converterAudio(jobId, job);
      } else if (job.ferramenta === "audio.normalizar") {
        resultado = await this.igualarVolume(jobId, job);
      } else if (job.ferramenta === "pdf.para-imagens") {
        resultado = await (await import("./pagina/pdfjs")).pdfParaImagens(contexto);
      } else if (job.ferramenta === "pdf.para-texto") {
        resultado = await (await import("./pagina/pdfjs")).pdfParaTexto(contexto);
      } else if (job.ferramenta === "imagem.ocr") {
        resultado = await (await import("./pagina/ocr")).reconhecerTexto(contexto);
      } else if (job.ferramenta === "audio.separar-faixas") {
        resultado = await (await import("./pagina/faixas")).separarEmPacote(contexto);
      } else if (job.ferramenta === "audio.restaurar") {
        resultado = await (await import("./pagina/restaurar")).restaurar(contexto);
      } else if (job.ferramenta === "video.voz") {
        resultado = await (await import("./pagina/faixas")).vozDoVideo(contexto);
      } else if (job.ferramenta === "video.dublar" || job.ferramenta === "audio.dublar") {
        resultado = await (await import("./pagina/dublagem")).dublar(contexto);
      } else if (job.ferramenta === "voz.narrar") {
        resultado = await (await import("./pagina/narracao")).narrar(contexto);
      } else {
        throw new ConversionError("ferramenta_desconhecida", "Esta ferramenta não roda na página.");
      }

      if (this.canceladosNaPagina.has(jobId)) return;
      if (resultado.saidas.length === 0) throw new ConversionError("sem_saida", "A conversão terminou sem produzir arquivo.");
      this.concluir(jobId, resultado.saidas, resultado.nota);
    } catch (erro) {
      if (!this.canceladosNaPagina.has(jobId)) {
        const detalhes = erro instanceof ConversionError ? erro.detalhes : erro instanceof Error ? `${erro.name}: ${erro.message}` : undefined;
        if (!(erro instanceof ConversionError)) console.error(`[${job.ferramenta}] falhou:`, erro);
        this.falhar(jobId, erro instanceof Error ? erro.message : "Não foi possível converter.", detalhes);
      }
    } finally {
      this.naPagina.delete(jobId);
      this.canceladosNaPagina.delete(jobId);
      this.pump();
    }
  }

  /** Decodifica e edita na página, codifica no worker. */
  private async converterAudio(jobId: string, job: InternalJob): Promise<{ saidas: Saida[] }> {
    const { decodificarAudio, editarPcm, nomeDeSaidaDeAudio } = await import("./pagina/audio");
    const entrada = job.entradas[0];

    this.update(jobId, { etapa: "lendo", progress: 0.05 });
    let pcm = await decodificarAudio(entrada.arquivo, entrada.formato);
    if (this.canceladosNaPagina.has(jobId)) return { saidas: [] };

    if (job.ferramenta === "audio.editar") {
      this.update(jobId, { etapa: "editando", progress: 0.3 });
      pcm = editarPcm(pcm, job.opcoes);
    }

    const formato = String(job.opcoes.formato ?? "mp3") === "wav" ? "wav" : "mp3";
    const nome = nomeDeSaidaDeAudio(entrada.nome, job.opcoes, job.ferramenta === "audio.editar" ? "-editado" : "");

    return this.noWorker(jobId, {
      type: "codificarAudio",
      jobId,
      nome,
      canais: pcm.canais,
      sampleRate: pcm.sampleRate,
      formato,
      bitrate: Number(job.opcoes.bitrate ?? 192) || 192,
    }, pcm.canais);
  }

  /** "Mesmo volume": decodifica aqui; o worker mede, ajusta e grava no formato da música. */
  private async igualarVolume(jobId: string, job: InternalJob): Promise<{ saidas: Saida[]; nota?: string }> {
    const { decodificarAudio, emAteDoisCanais } = await import("./pagina/audio");
    const entrada = job.entradas[0];
    const propria = entrada.nome.split(".").pop() ?? "";
    const extensao = extensaoDoVolume(String(job.opcoes.formato ?? "original"), propria);
    // O navegador não grava Vorbis: a música em OGG sai em Opus.
    const formato = (extensao === "ogg" ? "opus" : extensao) as "mp3" | "wav" | "flac" | "m4a" | "aac" | "opus";

    this.update(jobId, { etapa: "lendo", progress: 0.02 });
    const pcm = emAteDoisCanais(await decodificarAudio(entrada.arquivo, entrada.formato, (origem) => {
      if (formato === "opus") return 48000;
      if (formato === "wav" || formato === "flac") return origem ?? 48000;
      return origem && origem <= 48000 ? origem : 48000;
    }));
    if (this.canceladosNaPagina.has(jobId)) return { saidas: [] };
    if (!pcm.canais[0]?.length) throw new ConversionError("sem_audio", "O arquivo não tem áudio.");

    const base = entrada.nome.replace(/\.[^./\\]+$/, "");
    return this.noWorker(jobId, {
      type: "igualarVolume",
      jobId,
      nome: job.pasta ? `${base}.${formato}` : `${base}-mesmo-volume.${formato}`,
      canais: pcm.canais,
      sampleRate: pcm.sampleRate,
      alvo: alvoValido(job.opcoes.alvo),
      formato,
      arquivo: entrada.arquivo,
    }, pcm.canais, 0.1);
  }

  /** Manda o PCM a um worker livre e espera o arquivo pronto; `inicio` é a parte da barra que já passou. */
  private async noWorker(jobId: string, pedido: CodificarAudioRequest | IgualarVolumeRequest, canais: readonly Float32Array[], inicio = 0.35): Promise<{ saidas: Saida[]; nota?: string }> {
    let worker = await this.acquireWorker();
    while (!worker) {
      // Todos ocupados: espera um vagar, sem perder a vez.
      await new Promise((resolva) => setTimeout(resolva, 200));
      if (this.disposed || this.canceladosNaPagina.has(jobId)) return { saidas: [] };
      worker = await this.acquireWorker();
    }
    const livre = worker;

    return new Promise<{ saidas: Saida[]; nota?: string }>((resolva, rejeita) => {
      const ouvinte = (event: MessageEvent<WorkerResponse>) => {
        const mensagem = event.data;
        if (mensagem.jobId !== jobId) return;
        if (mensagem.type === "progress") {
          this.update(jobId, { etapa: mensagem.etapa, progress: inicio + mensagem.fraction * (1 - inicio) });
          return;
        }
        livre.removeEventListener("message", ouvinte);
        this.ocupados.delete(livre);
        if (mensagem.type === "failed") rejeita(new ConversionError(mensagem.code, mensagem.message));
        else resolva({ saidas: [...mensagem.saidas], nota: mensagem.nota });
      };
      livre.addEventListener("message", ouvinte);
      this.ocupados.set(livre, jobId);
      livre.postMessage(pedido satisfies WorkerRequest, canais.map((canal) => canal.buffer));
    });
  }

  private concluir(jobId: string, saidas: readonly Saida[], nota?: string): void {
    const pasta = this.jobs.find((job) => job.id === jobId)?.pasta;
    const resultados: Resultado[] = saidas.map((saida) => {
      const blob = new Blob([saida.bytes], { type: saida.mime });
      return {
        blob,
        url: URL.createObjectURL(blob),
        nome: saida.nome,
        pasta,
        tamanho: blob.size,
        largura: saida.largura,
        altura: saida.altura,
        duracao: saida.duracao,
        paginas: saida.paginas,
      };
    });
    this.update(jobId, { status: "done", etapa: "", progress: 1, finishedAt: Date.now(), resultados, nota: nota || null });
  }

  private falhar(jobId: string, mensagem: string, detalhes?: string): void {
    this.update(jobId, { status: "failed", etapa: "", error: mensagem, erroDetalhes: detalhes ?? null, finishedAt: Date.now() });
  }

  private update(id: string, patch: Partial<InternalJob>): void {
    if (patch.status && patch.status !== "running") patch = { ...patch, segundosRestantes: null };
    patch = this.acompanhar(id, patch);
    this.jobs = this.jobs.map((job) => {
      if (job.id !== id) return job;
      const updated = { ...job, ...patch };
      return updated.status === "running" ? updated : { ...updated, segundosRestantes: null };
    });
    this.publish();
  }

  /**
   * Mantém o acompanhamento do job: começa quando ele passa a rodar, estima o tempo que falta
   * quando o motor não informa e termina (com aviso, se a aba estiver escondida) no fim.
   */
  private acompanhar(id: string, patch: Partial<InternalJob>): Partial<InternalJob> {
    const job = this.jobs.find((item) => item.id === id);
    if (!job || typeof window === "undefined") return patch;
    const status = patch.status ?? job.status;
    let acompanhamento = this.acompanhamentos.get(id);
    if (status === "running") {
      if (!acompanhamento) {
        acompanhamento = new Acompanhamento(`${job.titulo}: ${job.nomes[0] ?? ""}`, { registrarRecuperacao: false });
        this.acompanhamentos.set(id, acompanhamento);
      }
      const pct = Math.round((patch.progress ?? job.progress) * 100);
      atualizarProgressoRecuperavel(id, pct, patch.etapa ?? job.etapa);
      if (patch.progress === undefined && patch.etapa === undefined) return patch;
      const andamento = acompanhamento.atualizar(patch.etapa ?? job.etapa, patch.progress ?? job.progress, patch.segundosRestantes ?? null);
      return { ...patch, segundosRestantes: andamento.segundos };
    }
    if (status === "done" || status === "failed" || status === "cancelled") {
      concluirTrabalhoRecuperavel(id);
      const salvo = obterTrabalhoRecuperavelPorId(id);
      if (!salvo || salvo.status !== "paused_for_resume") {
        void limparArquivosEstagiados(id);
      }
    }
    const restantes = job.lote ? this.jobs.filter((item) => item.lote === job.lote && item.id !== id && (item.status === "pending" || item.status === "running")).length : 0;
    const terminou = status === "done" || status === "failed" || status === "cancelled";
    if (job.lote && terminou && !restantes) concluirTrabalhoRecuperavel(job.lote);
    if (acompanhamento && job.lote) {
      this.acompanhamentos.delete(id);
      acompanhamento.terminar(restantes || status === "cancelled" ? undefined : `${job.titulo}: o lote terminou. Toque para baixar.`);
    } else if (acompanhamento) {
      this.acompanhamentos.delete(id);
      acompanhamento.terminar(status === "done" ? `${job.nomes[0] ?? job.titulo} está pronto. Toque para baixar.` : status === "failed" ? `${job.titulo} não terminou: ${patch.error ?? job.error ?? "erro"}` : `${job.titulo} cancelado.`);
    }
    return patch;
  }

  private publish(): void {
    // O retrato para a interface não carrega os File nem as opções.
    this.snapshot = this.jobs.map((job) => ({
      id: job.id,
      ferramenta: job.ferramenta,
      titulo: job.titulo,
      nomes: job.nomes,
      inputSize: job.inputSize,
      formato: job.formato,
      status: job.status,
      progress: job.progress,
      segundosRestantes: job.segundosRestantes,
      etapa: job.etapa,
      error: job.error,
      erroDetalhes: job.erroDetalhes ?? null,
      resultados: job.resultados,
      nota: job.nota,
      startedAt: job.startedAt,
      finishedAt: job.finishedAt,
    }));
    for (const listener of this.listeners) listener();
  }
}
