"use client";

import { useSyncExternalStore } from "react";
import { MODELO_DE_SEPARACAO } from "@/packages/converter-core/musica-separacao.mjs";
import { ROFORMER_COMPACTO } from "@/packages/converter-core/musica-modelos.mjs";
import { modeloRoFormer, PERFIL_ROCK_PRECISION, ROFORMER_ROCK_PRECISION } from "@/packages/converter-core/roformer-manifesto.mjs";
import { APOLLO } from "@/packages/converter-core/apollo.mjs";
import especialistas from "@/packages/converter-core/musica-catalogo/roformer-especialistas-local.json";
import type { Pedido } from "./separacao.worker";

/** Qual modelo: Spleeter (false), RoFormer (true) ou o Apollo do restaurador. */
export type QualModelo = boolean | "apollo" | typeof PERFIL_ROCK_PRECISION | keyof typeof especialistas;
const ROCK_COMPACTO = modeloRoFormer(ROFORMER_ROCK_PRECISION, "compact");
export function rockLocalDisponivel() {
  return typeof navigator !== "undefined" && typeof navigator.storage?.getDirectory === "function";
}

// O ambiente e o endereço permanecem fixos enquanto a página está aberta.
const observarAmbiente = () => () => {};
export function useRockLocalDisponivel() {
  return useSyncExternalStore(observarAmbiente, rockLocalDisponivel, () => false);
}

export type PerfilDeMascara = "classica" | "refinada";

/**
 * Separação de faixas no site: baixa o modelo uma vez (78 MB, conferido pelo SHA-256 e
 * guardado no navegador), converte o áudio para 44,1 kHz, separa no worker e devolve as
 * faixas na taxa do projeto. O áudio nunca sai do aparelho; só o modelo vem da rede.
 */

export type PresencaDaFaixa = "likely_absent" | "uncertain" | "present";
export type FaixaSeparada = { id: string; rotulo: string; canais: Float32Array[]; presenca?: PresencaDaFaixa };

export async function restaurarFaixa(canais: Float32Array[], taxa: number, perfil: string, intensidade: number) {
  const { default: Fabrica } = await import("./separacao.worker?worker");
  const worker = new Fabrica({ name: "restauracao-de-faixa" });
  const entrada = canais.map((c) => c.slice());
  try {
    return await new Promise<{ canais: Float32Array[]; ganho: number; versao: number }>((resolver, rejeitar) => {
      worker.onmessage = (evento) => {
        if (evento.data.tipo === "restaurado") resolver(evento.data);
        if (evento.data.tipo === "erro") rejeitar(new Error(evento.data.mensagem));
      };
      worker.onerror = (evento) => rejeitar(new Error(evento.message || "A restauração parou com um erro."));
      worker.postMessage({ tipo: "restaurar", canais: entrada, taxa, perfil, intensidade }, entrada.map((c) => c.buffer));
    });
  } finally {
    worker.terminate();
  }
}

const dadosDoModelo = (qual: QualModelo) => qual === "apollo" ? APOLLO : qual === PERFIL_ROCK_PRECISION ? ROCK_COMPACTO
  : qual === "dueto" || qual === "guitarra" ? { ...especialistas[qual], arquivo: especialistas[qual].file, url: `https://converter.smellsliketech.com.br/modelos/${especialistas[qual].file}` }
  : qual ? ROFORMER_COMPACTO : MODELO_DE_SEPARACAO;

async function pastaDosModelos() {
  return (await navigator.storage.getDirectory()).getDirectoryHandle("modelos", { create: true });
}

export async function modeloBaixado(roformer: QualModelo = false, verificar = false): Promise<boolean> {
  const modelo = dadosDoModelo(roformer);
  try {
    const arquivo = await (await (await pastaDosModelos()).getFileHandle(modelo.arquivo)).getFile();
    return arquivo.size === modelo.bytes &&
      (!verificar || hex(await crypto.subtle.digest("SHA-256", await arquivo.arrayBuffer())) === modelo.sha256);
  } catch {
    return false;
  }
}

export async function apagarModelo(roformer: QualModelo = false): Promise<void> {
  try { await (await pastaDosModelos()).removeEntry(dadosDoModelo(roformer).arquivo); }
  catch (erro) { if (!(erro instanceof DOMException) || erro.name !== "NotFoundError") throw erro; }
}

function hex(buffer: ArrayBuffer) {
  return [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Baixa o modelo se ainda não estiver aqui, conferindo o SHA-256 antes de guardar. */
export async function garantirModelo(progresso: (fracao: number) => void, sinal?: AbortSignal, roformer: QualModelo = false): Promise<void> {
  if (roformer === PERFIL_ROCK_PRECISION && !rockLocalDisponivel()) throw new Error("O navegador não oferece armazenamento local para o Rock Precision.");
  const modelo = dadosDoModelo(roformer);
  if (await modeloBaixado(roformer, true)) return;
  if (!modelo.url) throw new Error("Este modelo está indisponível para download.");
  const resposta = await fetch(new URL(modelo.url).pathname, { signal: sinal });
  if (!resposta.ok || !resposta.body) throw new Error(`Não foi possível baixar o modelo ${roformer === "apollo" ? "de restauração" : "de separação"}. Confira a conexão e tente de novo.`);
  const total = Number(resposta.headers.get("Content-Length")) || modelo.bytes;
  const leitor = resposta.body.getReader();
  const bytes = new Uint8Array(modelo.bytes);
  let recebido = 0;
  for (;;) {
    const { done, value } = await leitor.read();
    if (done) break;
    if (recebido + value.length > modelo.bytes) {
      await leitor.cancel();
      throw new Error("O modelo baixado é maior que o esperado.");
    }
    bytes.set(value, recebido);
    recebido += value.length;
    progresso(Math.min(1, recebido / total));
  }
  if (recebido !== modelo.bytes) throw new Error("O modelo baixado está incompleto.");
  const soma = hex(await crypto.subtle.digest("SHA-256", bytes));
  if (recebido !== modelo.bytes || soma !== modelo.sha256) throw new Error("O modelo baixado não confere e foi descartado.");
  sinal?.throwIfAborted();
  const arquivo = await (await pastaDosModelos()).getFileHandle(modelo.arquivo, { create: true });
  const fluxo = await arquivo.createWritable();
  try {
    await fluxo.write(bytes);
    await fluxo.close();
  } catch (erro) {
    await fluxo.abort().catch(() => undefined);
    throw erro;
  }
}

/** Troca a taxa de amostragem com o reamostrador do próprio navegador. */
export async function reamostrar(canais: Float32Array[], de: number, para: number): Promise<Float32Array[]> {
  if (de === para) return canais;
  const quadros = Math.ceil((canais[0].length * para) / de);
  const contexto = new OfflineAudioContext(canais.length, quadros, para);
  const buffer = contexto.createBuffer(canais.length, canais[0].length, de);
  canais.forEach((c, i) => buffer.copyToChannel(c as Float32Array<ArrayBuffer>, i));
  const fonte = contexto.createBufferSource();
  fonte.buffer = buffer;
  fonte.connect(contexto.destination);
  fonte.start();
  const pronto = await contexto.startRendering();
  return Array.from({ length: pronto.numberOfChannels }, (_, i) => pronto.getChannelData(i).slice());
}

const CHAVE_DA_PLACA = "aceleracao:placa-de-video";

/**
 * A separação na placa de vídeo (WebGPU) é opcional e começa desligada: numa Intel HD 530
 * integrada o Spleeter levou 10,8 s contra 6,6 s no processador, com o mesmo resultado
 * (diferença máxima de 3,6e-7). Placas dedicadas tendem a ganhar, mas não foram medidas.
 * A volta para o processador é automática se o driver recusar ou o runtime não baixar.
 */
export function usarPlacaDeVideo(): boolean {
  try { return localStorage.getItem(CHAVE_DA_PLACA) === "1"; } catch { return false; }
}

/** Se este navegador oferece WebGPU (não garante que o driver aceite o modelo). */
export function temPlacaDeVideo(): boolean {
  return typeof navigator !== "undefined" && "gpu" in navigator;
}

export function definirPlacaDeVideo(ligada: boolean) {
  try { localStorage.setItem(CHAVE_DA_PLACA, ligada ? "1" : "0"); } catch { /* armazenamento bloqueado */ }
}

export class SeparadorNoNavegador {
  /** Se a última separação rodou na placa de vídeo (WebGPU). */
  naPlacaDeVideo = false;
  private abortar = new AbortController();

  /**
   * `extras.refinarAgudos`: no RoFormer, refino de Wiener acima de 8 kHz (no Spleeter, use a
   * máscara "refinada").
   */
  async separar(canais: Float32Array[], taxa: number, modo: string, progresso: (etapa: string, fracao: number) => void,
                mascara: PerfilDeMascara = "classica", extras: { refinarAgudos?: boolean; gpu?: boolean; recuperarBateria?: number; dividirVoz?: boolean; dividirGuitarra?: boolean; usarDueto?: boolean } = {}): Promise<FaixaSeparada[]> {
    if (modo === PERFIL_ROCK_PRECISION && !rockLocalDisponivel()) throw new Error("O navegador não oferece armazenamento local para o Rock Precision.");
    progresso("Preparando o áudio", 0);
    // O comprimento sai antes: na taxa do modelo (44,1 kHz) a entrada é a própria `canais`,
    // e transferir para o worker esvazia esses buffers.
    const comprimento = canais[0].length;
    const entrada = await reamostrar(canais, taxa, MODELO_DE_SEPARACAO.taxa);
    let nativo = false;
    try { nativo = localStorage.getItem("criacao-musical:motor-wasm") === "1"; } catch { /* preferência indisponível */ }
    const { gpu, usarDueto, dividirGuitarra, refinarAgudos, ...resto } = extras;
    const etapas: (keyof typeof especialistas)[] = [];
    if (modo === PERFIL_ROCK_PRECISION && usarDueto && resto.dividirVoz !== false) etapas.push("dueto");
    if (modo === PERFIL_ROCK_PRECISION && dividirGuitarra) etapas.push("guitarra");
    const limiteRoFormer = etapas.length ? 0.55 : 1;
    let faixas = await this.executar({ tipo: "separar", canais: entrada, modo, mascara, nativo, gpu: gpu ?? usarPlacaDeVideo(),
      refinarAgudos: refinarAgudos && etapas.length === 0, ...resto },
      (etapa, f) => progresso(etapa, f * limiteRoFormer));
    for (const [indice, modelo] of etapas.entries()) {
      const voz = modelo === "dueto";
      const i = faixas.findIndex((f) => f.id === (voz ? "voz_principal" : "guitarra"));
      const guia = voz ? faixas[i].canais : undefined;
      const pai = guia ? guia.map((c, k) => c.map((v, j) => v + faixas[i + 1].canais[k][j])) : faixas[i].canais;
      // O heap do WebAssembly só é devolvido ao navegador quando o worker termina.
      try {
        const partes = await this.executar({ tipo: "especialista", modelo, canais: pai, guia }, (etapa, f) =>
          progresso(etapa, limiteRoFormer + (1 - limiteRoFormer) * (indice + f) / etapas.length));
        faixas.splice(i, voz ? 2 : 1, ...partes);
      } catch (erro) {
        if (erro instanceof Error && /bad_alloc|out of memory/i.test(erro.message))
          throw new Error("O navegador não teve memória para o Dry Paint. Use o plugin local do Windows para estas divisões.");
        throw erro;
      }
    }
    if (etapas.length) faixas = await this.executar({ tipo: "finalizarRock", faixas, refinarAgudos }, (etapa) => progresso(etapa, 1));
    progresso("Voltando à taxa do projeto", 1);
    const resultado: FaixaSeparada[] = [];
    for (const faixa of faixas) resultado.push({ ...faixa, canais: (await reamostrar(faixa.canais, MODELO_DE_SEPARACAO.taxa, taxa)).map((c) => c.subarray(0, comprimento)) });
    return resultado;
  }

  private async executar(pedido: Extract<Pedido, { tipo: "separar" | "especialista" | "finalizarRock" }>,
                         progresso: (etapa: string, fracao: number) => void): Promise<FaixaSeparada[]> {
    const { default: Fabrica } = await import("./separacao.worker?worker");
    const sinal = this.abortar.signal;
    sinal.throwIfAborted();
    const worker = new Fabrica({ name: "separacao-de-faixas" });
    let cancelar: (() => void) | undefined;
    let etapaAtual = "";
    return new Promise<FaixaSeparada[]>((resolver, rejeitar) => {
      cancelar = () => rejeitar(new Error("Separação cancelada."));
      sinal.addEventListener("abort", cancelar, { once: true });
      worker.onmessage = (evento: MessageEvent<{ tipo: string; fracao?: number; faixas?: FaixaSeparada[]; mensagem?: string }>) => {
        const m = evento.data;
        if (m.tipo === "acelerador") {
          const a = m as { gpu?: boolean; motivo?: string };
          this.naPlacaDeVideo = a.gpu === true;
          if (a.motivo) console.info("Separação no processador; a placa de vídeo não pôde ser usada:", a.motivo);
        }
        else if (m.tipo === "etapa") etapaAtual = (m as { etapa?: string }).etapa ?? "";
        else if (m.tipo === "progresso") progresso(etapaAtual || (this.naPlacaDeVideo ? "Separando as faixas na placa de vídeo" : "Separando as faixas"), m.fracao ?? 0);
        else if (m.tipo === "pronto") resolver(m.faixas ?? []);
        else if (m.tipo === "erro") rejeitar(new Error(m.mensagem));
      };
      worker.onerror = (e) => rejeitar(new Error(e.message || "A separação parou com um erro."));
      const transferir = pedido.tipo === "finalizarRock" ? pedido.faixas.flatMap((f) => f.canais)
        : pedido.tipo === "especialista" ? [...pedido.canais, ...(pedido.guia ?? [])] : pedido.canais;
      worker.postMessage(pedido, [...new Set(transferir.map((c) => c.buffer as ArrayBuffer))]);
    }).finally(() => {
      if (cancelar) sinal.removeEventListener("abort", cancelar);
      worker.terminate();
    });
  }

  cancelar() {
    this.abortar.abort(new Error("Separação cancelada."));
  }
}
