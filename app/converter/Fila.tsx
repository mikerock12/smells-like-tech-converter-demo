"use client";

import { Andamento, Texto, useTexto } from "@/app/IdiomaDoSite";
import { useState } from "react";
import { useRouter } from "next/navigation";
import { canReturnPlayerSubtitle, offerPlayerFile, returnPlayerSubtitle } from "@/lib/player/handoff";
import { storeSubtitle } from "@/lib/player/asr-cache";
import { MAX_SUBTITLE_BYTES } from "@/lib/player/subtitles";
import { formatBytes, savingsPercent } from "@/packages/converter-core/index.mjs";

import type { Job, Resultado } from "@/lib/converter/queue";
import { baixarEmZip, nomeSemNumero, podeSalvarEmPasta, salvarEmPasta, type ParaBaixar } from "@/lib/converter/pacote";
import type { PluginClient } from "@/lib/plugin/cliente";
import { tempoRestante, type Trabalho } from "@/lib/plugin/protocolo";

/**
 * A fila, com as duas origens lado a lado: o que o navegador converte e o que o plugin
 * converte. Para quem usa, é uma lista só.
 */

export function duracaoLegivel(segundos: number): string {
  const inteiros = Math.round(segundos);
  const h = Math.floor(inteiros / 3600);
  const m = Math.floor((inteiros % 3600) / 60);
  const s = inteiros % 60;
  return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}` : `${m}:${String(s).padStart(2, "0")}`;
}

export interface TrabalhoDoPlugin {
  readonly id: string;
  readonly titulo: string;
  readonly nome: string;
  /** A pasta dele na saída, quando veio de uma pasta. */
  readonly pasta?: string;
  readonly bytes: number;
  readonly trabalho: Trabalho | null;
  readonly erro: string | null;
  readonly playerSource?: File;
  /** Chave do cache da legenda automática do Player (lib/player/asr-cache). */
  readonly asrKey?: string;
}

export default function Fila({
  jobs,
  trabalhosDoPlugin,
  cliente,
  onCancel,
  onRemove,
  onRetry,
  onClear,
  onCancelPlugin,
  onRemovePlugin,
}: {
  jobs: readonly Job[];
  trabalhosDoPlugin: readonly TrabalhoDoPlugin[];
  cliente: PluginClient;
  onCancel: (id: string) => void;
  onRemove: (id: string) => void;
  onRetry: (id: string) => void;
  onClear: () => void;
  onCancelPlugin: (id: string) => void;
  onRemovePlugin: (id: string) => void;
}) {
  if (jobs.length === 0 && trabalhosDoPlugin.length === 0) return null;

  const prontos = jobs.filter((job) => job.status === "done");
  const rodando = jobs.filter((job) => job.status === "running").length + trabalhosDoPlugin.filter((item) => item.trabalho && !item.trabalho.encerrado).length;
  const ocupado = rodando > 0 || jobs.some((job) => job.status === "pending") || trabalhosDoPlugin.some((item) => !item.trabalho && !item.erro);
  const totalIn = prontos.reduce((soma, job) => soma + job.inputSize, 0);
  const totalOut = prontos.reduce((soma, job) => soma + (job.resultados ?? []).reduce((s, r) => s + r.tamanho, 0), 0);
  const resultados = prontos.flatMap((job) => job.resultados ?? []);
  const paraBaixar: ParaBaixar[] = [
    ...resultados.map((r) => ({ nome: r.nome, pasta: r.pasta, bytes: r.tamanho, ler: async () => r.blob })),
    ...trabalhosDoPlugin.flatMap(({ trabalho, pasta, nome }) => (trabalho?.encerrado && !trabalho.erro ? trabalho.arquivos.map((a) => ({
      nome: nomeSemNumero(nome, a.nome), pasta, bytes: a.bytes, ler: async () => {
        const resposta = await fetch(cliente.enderecoDoArquivo(trabalho.id, a.indice, trabalho.chaveDoArquivo));
        if (!resposta.ok) throw new Error("O plugin não entregou um dos arquivos. Baixe-o pela lista.");
        return resposta.blob();
      },
    })) : [])),
  ];
  // Num lote grande aparecem primeiro os que estão rodando e os que falharam; o resto, em parte.
  const ordem = { running: 0, failed: 1, done: 2, pending: 3, cancelled: 4 } as const;
  const aVista = jobs.length > LINHAS_A_VISTA ? [...jobs].sort((a, b) => ordem[a.status] - ordem[b.status]).slice(0, LINHAS_A_VISTA) : jobs;
  const falhas = jobs.filter((job) => job.status === "failed").length;

  return (
    <section className="panel" aria-labelledby="fila-titulo">
      <div className="panel__head">
        <h2 id="fila-titulo" className="panel__title"><Texto mensagem={"Conversões"} /></h2>
        <div className="panel__actions">
          {/* "Tudo" só quando a fila acaba: antes disso o .zip sairia pela metade. */}
          {paraBaixar.length > 1 && !ocupado && <BaixarOLote itens={paraBaixar} />}
          {resultados.length > 1 && resultados.length <= 10 && !resultados.some((r) => r.pasta) && (
            <button type="button" className="button" onClick={() => baixarTodos(resultados)}><Texto mensagem={"Baixar "} />{resultados.length}<Texto mensagem={" arquivos"} /></button>
          )}
          <button type="button" className="button" onClick={onClear}><Texto mensagem={"Limpar encerrados"} /></button>
        </div>
      </div>

      {prontos.length > 0 && totalOut > 0 && (
        <p className="summary">
          {prontos.length}<Texto mensagem={" pronto(s): "} />{formatBytes(totalIn)} → {formatBytes(totalOut)}{" "}
          {totalOut < totalIn && <strong>({savingsPercent(totalIn, totalOut)}<Texto mensagem={"% menor)"} /></strong>}
        </p>
      )}

      {jobs.length > LINHAS_A_VISTA && (
        <p className="summary" role="status"><Texto mensagem={"{0} de {1} prontos"} partes={[String(prontos.length), String(jobs.length)]} />{falhas > 0 && <> · <Texto mensagem={"{0} com erro"} partes={[String(falhas)]} /></>}</p>
      )}

      <ul className="jobs">
        {aVista.map((job) => (
          <JobRow key={job.id} job={job} canOpenPlayer={!ocupado} onCancel={() => onCancel(job.id)} onRemove={() => onRemove(job.id)} onRetry={() => onRetry(job.id)} />
        ))}
        {trabalhosDoPlugin.map((item) => (
          <PluginRow key={item.id} item={item} cliente={cliente} canOpenPlayer={!ocupado} onCancel={() => onCancelPlugin(item.id)} onRemove={() => onRemovePlugin(item.id)} />
        ))}
      </ul>
      {jobs.length > aVista.length && <p className="summary summary--muted"><Texto mensagem={"E mais {0} arquivos neste lote."} partes={[String(jobs.length - aVista.length)]} /></p>}

      {rodando > 0 && (
        <p className="summary summary--muted"><Texto mensagem={"Processando no seu computador — "} />{rodando}<Texto mensagem={" em andamento. Nada está sendo enviado."} /></p>
      )}
      {jobs.some((job) => job.status === "running") && (
        <p className="summary summary--muted"><Texto mensagem={"Mantenha esta aba aberta: a tela fica acesa enquanto converte, e o andamento aparece no título da aba e nas notificações quando você troca de aba ou de app. O navegador pode desacelerar ou pausar a página em segundo plano e congela tudo com a tela bloqueada. Para converter com a tela desligada, use o app Android, o aplicativo do Windows ou o plugin."} /></p>
      )}
    </section>
  );
}

/** Linhas da fila desenhadas de uma vez; um lote pode ter milhares de arquivos. */
const LINHAS_A_VISTA = 40;

/** O lote inteiro de uma vez, com as subpastas: em .zip ou direto numa pasta (Chrome e Edge). */
function BaixarOLote({ itens }: { itens: readonly ParaBaixar[] }) {
  const [feitos, setFeitos] = useState<number | null>(null);
  const [recado, setRecado] = useState<string | null>(null);
  const rodar = async (fazer: () => Promise<boolean | void>, pronto: string) => {
    setRecado(null);
    setFeitos(0);
    try {
      if ((await fazer()) !== false) setRecado(pronto);
    } catch (erro) {
      setRecado(erro instanceof Error ? erro.message : "Não foi possível salvar o lote.");
    } finally {
      setFeitos(null);
    }
  };
  if (feitos !== null) return <span className="summary" role="status"><Texto mensagem={"Salvando {0} de {1}…"} partes={[String(feitos), String(itens.length)]} /></span>;
  return (
    <>
      {recado && <span className="summary" role="status"><Texto mensagem={recado} /></span>}
      <button type="button" className="button button--primary" onClick={() => void rodar(() => baixarEmZip(itens, setFeitos), "O .zip está nos seus downloads.")}><Texto mensagem={"Baixar tudo em .zip"} /></button>
      {podeSalvarEmPasta() && <button type="button" className="button" onClick={() => void rodar(() => salvarEmPasta(itens, setFeitos), "Tudo salvo na pasta escolhida.")}><Texto mensagem={"Salvar numa pasta"} /></button>}
    </>
  );
}

function JobRow({ job, canOpenPlayer, onCancel, onRemove, onRetry }: { job: Job; canOpenPlayer: boolean; onCancel: () => void; onRemove: () => void; onRetry: () => void }) {
  const t = useTexto();
  const router = useRouter();
  const percent = Math.round(job.progress * 100);
  const ativo = job.status === "running" || job.status === "pending";
  const nome = job.nomes.length === 1 ? job.nomes[0] : t("{0} e mais {1}", job.nomes[0], job.nomes.length - 1);

  return (
    <li className={`job job--${job.status}`}>
      <div className="job__main">
        <p className="job__name" title={job.nomes.join(", ")}>
          {nome}
        </p>
        <p className="job__meta">
          <span className="job__ferramenta"><Texto mensagem={job.titulo} /></span> · {formatBytes(job.inputSize)}
          {job.resultados && job.resultados.length === 1 && <ResumoDoResultado resultado={job.resultados[0]} entrada={job.inputSize} />}
          {job.resultados && job.resultados.length > 1 && <> → {job.resultados.length}<Texto mensagem={" arquivos"} /></>}
          {job.nota ? <> · {job.nota}</> : null}
        </p>

        {ativo && (
          <div className="progress" role="progressbar" aria-valuenow={percent} aria-valuemin={0} aria-valuemax={100}>
            <div className="progress__bar" style={{ width: `${percent}%` }} />
            <span className="progress__label">
              {(job.status === "pending" ? <Texto mensagem={"na fila"} /> : <Andamento mensagem={job.etapa} />)} {job.status === "running" ? `${percent}%` : ""}
              {job.status === "running" && job.segundosRestantes !== null ? <> · <Andamento mensagem={tempoRestante(job.segundosRestantes) ?? ""} /></> : null}
            </span>
          </div>
        )}

        {job.status === "failed" && <p className="job__error"><Texto mensagem={job.error} /></p>}
        {job.status === "failed" && job.erroDetalhes && (
          <details className="job__detalhes">
            <summary><Texto mensagem={"Detalhes"} /></summary>
            <pre>{job.erroDetalhes}</pre>
          </details>
        )}
        {job.status === "cancelled" && <p className="job__meta"><Texto mensagem={"Cancelado."} /></p>}
      </div>

      <div className="job__actions">
        {job.resultados?.map((resultado) => (
          <span key={resultado.url}>
            <a className="button button--primary" href={resultado.url} download={resultado.nome}><Texto mensagem={"Baixar"} />{job.resultados && job.resultados.length > 1 ? ` ${resultado.nome.split(".").pop()?.toUpperCase()}` : ""}</a>
            {canOpenPlayer && isPlayableResult(resultado.nome) && <button type="button" className="button" onClick={() => {
              offerPlayerFile("player", new File([resultado.blob], resultado.nome, { type: resultado.blob.type }));
              router.push("/player");
            }}><Texto mensagem="Abrir no SLT Player" /></button>}
          </span>
        ))}
        {ativo && (
          <button type="button" className="button" onClick={onCancel}><Texto mensagem={"Cancelar"} /></button>
        )}
        {job.status === "failed" && (
          <button type="button" className="button" onClick={onRetry}><Texto mensagem={"Tentar de novo"} /></button>
        )}
        {!ativo && (
          <button type="button" className="button button--ghost" onClick={onRemove} aria-label={t("Remover {0}", nome)}><Texto mensagem={"Remover"} /></button>
        )}
      </div>
    </li>
  );
}

function ResumoDoResultado({ resultado, entrada }: { resultado: Resultado; entrada: number }) {
  const dimensao =
    resultado.duracao !== undefined
      ? duracaoLegivel(resultado.duracao)
      : resultado.paginas !== undefined
        ? `${resultado.paginas} pág.`
        : resultado.largura && resultado.altura
          ? `${resultado.largura}×${resultado.altura}`
          : null;
  return (
    <>
      {" → "}
      {formatBytes(resultado.tamanho)}
      {dimensao ? ` · ${dimensao}` : ""}{" "}
      {entrada > 0 && resultado.tamanho < entrada && <strong>({savingsPercent(entrada, resultado.tamanho)}%)</strong>}
    </>
  );
}

function isPlayableResult(name: string) {
  return /\.(mp[34]|m4a|flac|wav|aiff|ogg|opus|webm|mov|mkv|avi|jpg|jpeg|png|webp|gif|avif|heic|jxl|pdf|txt|md|srt|vtt)$/i.test(name);
}

const playerResultLimit = 64 * 1024 * 1024;

function PluginRow({ item, cliente, canOpenPlayer, onCancel, onRemove }: { item: TrabalhoDoPlugin; cliente: PluginClient; canOpenPlayer: boolean; onCancel: () => void; onRemove: () => void }) {
  const router = useRouter();
  const [reading, setReading] = useState(false);
  const [previewError, setPreviewError] = useState("");
  const trabalho = item.trabalho;
  const emAndamento = trabalho !== null && !trabalho.encerrado;
  const porcento = Math.round((trabalho?.progresso ?? 0) * 100);
  const falhou = Boolean(item.erro || trabalho?.erro);
  const pronto = trabalho?.encerrado && !falhou;

  const playResult = async (address: string, name: string, useAsSubtitle: boolean) => {
    setReading(true);
    setPreviewError("");
    const limit = useAsSubtitle ? MAX_SUBTITLE_BYTES : playerResultLimit;
    try {
      const response = await fetch(address, { signal: AbortSignal.timeout(15_000) });
      if (!response.ok || !response.body) throw new Error("Preview file unavailable");
      const reader = response.body.getReader();
      const parts: Uint8Array<ArrayBuffer>[] = [];
      let size = 0;
      try {
        while (true) {
          const { value, done } = await reader.read();
          if (done) break;
          size += value.byteLength;
          if (size > limit) throw new Error("Preview file exceeds limit");
          parts.push(new Uint8Array(value));
        }
      } finally { await reader.cancel().catch(() => undefined); }
      const file = new File(parts, name, { type: response.headers.get("Content-Type") ?? "" });
      if (useAsSubtitle) {
        if (!returnPlayerSubtitle(file, item.playerSource)) {
          setPreviewError("A sessão da mídia original expirou ou o resultado não é uma legenda utilizável. Baixe a legenda para importá-la pelo Player.");
          return;
        }
        if (item.asrKey && /\.srt$/i.test(name)) await storeSubtitle(item.asrKey, await file.text()).catch(() => undefined);
      } else offerPlayerFile("player", file);
      router.push("/player");
    } catch { setPreviewError("O plugin não disponibilizou a prévia. Você pode baixar o arquivo e abri-lo no SLT Player."); }
    finally { setReading(false); }
  };

  return (
    <li className={`job job--plugin${pronto ? " job--done" : falhou ? " job--failed" : ""}`}>
      <div className="job__main">
        <p className="job__name" title={item.nome}>
          {item.nome}
        </p>
        <p className="job__meta">
          <span className="job__ferramenta"><Texto mensagem={item.titulo} /></span> · {formatBytes(item.bytes)} · <span className="job__origem"><Texto mensagem={"pelo plugin"} /></span>
          {trabalho && trabalho.bytesDeSaida > 0 && <> → {formatBytes(trabalho.bytesDeSaida)}</>}
        </p>

        {(emAndamento || (!trabalho && !item.erro)) && (
          <div className="progress" role="progressbar" aria-valuenow={porcento} aria-valuemin={0} aria-valuemax={100}>
            <div className="progress__bar" style={{ width: `${porcento}%` }} />
            <span className="progress__label">
              {(trabalho ? <><Andamento mensagem={trabalho.etapa} /> {porcento}%</> : <Texto mensagem={"enviando ao plugin"} />)}
              {trabalho?.velocidade ? ` · ${trabalho.velocidade.toFixed(1)}×` : ""}
              {tempoRestante(trabalho?.segundosRestantes) ? <> · <Andamento mensagem={tempoRestante(trabalho?.segundosRestantes) ?? ""} /></> : ""}
            </span>
          </div>
        )}

        {trabalho?.mensagem && !falhou && <p className="job__meta"><Texto mensagem={trabalho.mensagem} /></p>}
        {falhou && <p className="job__error"><Texto mensagem={item.erro ?? trabalho?.erro ?? ""} /></p>}
        {previewError && <p className="job__error" role="alert"><Texto mensagem={previewError} /></p>}
      </div>

      <div className="job__actions">
        {trabalho?.arquivos.map((produzido) => {
          const address = cliente.enderecoDoArquivo(trabalho.id, produzido.indice, trabalho.chaveDoArquivo);
          const useAsSubtitle = produzindoLegenda(produzido.nome, produzido.bytes) && canReturnPlayerSubtitle(item.playerSource);
          return <span key={produzido.indice}>
            <a className="button button--primary" href={address} download={produzido.nome}><Texto mensagem={"Baixar "} />{trabalho.arquivos.length > 1 ? produzido.nome.split(".").pop()?.toUpperCase() : ""}</a>
            {pronto && canOpenPlayer && trabalho.chaveDoArquivo && trabalho.bytesDeSaida <= playerResultLimit && isPlayableResult(produzido.nome) &&
              <button type="button" className="button" disabled={reading} onClick={() => void playResult(address, produzido.nome, useAsSubtitle)}><Texto mensagem={useAsSubtitle ? "Revisar legenda com a mídia original" : "Abrir no SLT Player"} /></button>}
          </span>;
        })}
        {emAndamento && (
          <button type="button" className="button" onClick={onCancel}><Texto mensagem={"Cancelar"} /></button>
        )}
        {!emAndamento && (
          <button type="button" className="button button--ghost" onClick={onRemove}><Texto mensagem={"Remover"} /></button>
        )}
      </div>
    </li>
  );
}

function produzindoLegenda(name: string, bytes: number) {
  return bytes > 0 && bytes <= MAX_SUBTITLE_BYTES && /\.(srt|vtt)$/i.test(name);
}

/** Baixa vários resultados em sequência, sem passar por servidor. */
function baixarTodos(resultados: readonly Resultado[]): void {
  resultados.forEach((resultado, indice) => {
    window.setTimeout(() => {
      const link = document.createElement("a");
      link.href = resultado.url;
      link.download = resultado.nome;
      document.body.appendChild(link);
      link.click();
      link.remove();
    }, indice * 150);
  });
}
