"use client";

import type { SpeechParams } from "@wllama/wllama";

import { FORMATOS_DE_EXPORTACAO } from "@/packages/converter-core/musica-master.mjs";
import { codificar } from "@/lib/musica/exportar";
import { SeparadorNoNavegador, garantirModelo, reamostrar } from "@/lib/musica/separacao";
import { asrFingerprint } from "@/lib/player/asr-cache";
import { findSaved } from "@/lib/player/saved-subtitles";
import { adjustedCues, exportSubtitles } from "@/lib/player/subtitles";
import { baixarModelos, faltaBaixar } from "@/lib/dublagem/arquivos";
import { IDIOMAS, Relogio, chavesDe, lerOpcoes, modeloDe, ritmo, vozesDe, type ModeloDeDublagem, type OpcoesDaDublagem } from "@/lib/dublagem/catalogo";
import { VozesNoNavegador, abrirLlama, abrirPersonagens, tamanhoDe } from "@/lib/dublagem/motor";
import { Regras, semelhanca, type Elenco, type Fala } from "@/lib/dublagem/regras";
import { semVoz } from "@/lib/dublagem/sem-voz";

import { duracaoDaMidia } from "../limites";
import { ConversionError, type ContextoDoMotor, type Saida } from "../protocol";
import { juntar, lerTrilha } from "./faixas";

/**
 * Dublagem no navegador, com a mesma receita do Windows e do Android: separa a voz, entende as falas,
 * descobre quem fala, traduz, cria as vozes e mistura de volta com a música e os efeitos. Cada passo
 * pronto fica no OPFS: se a aba fechar, dublar o mesmo arquivo continua de onde parou.
 */
type Estado = { falas?: Fala[]; volumes?: number[]; elenco?: Elenco; textos: (string | null)[]; tomadas: number[]; tentativas?: number[]; notas?: number[]; escolhas?: number[]; esperando?: number[]; razoes?: number[]; legendas?: Fala[]; taxa: number; quadros: number; inicio: number };
const ISO: Record<string, string> = { pt: "por", en: "eng", es: "spa", zh: "zho", hi: "hin", ar: "ara" };
const LIMITE = 30 * 60;
const VALIDADE = 7 * 86_400_000;

/** Um trabalho guardado em disco (OPFS): o som em 16 bits, o estado e as vozes já criadas. */
class Trabalho {
  estado: Estado = { textos: [], tomadas: [], taxa: 0, quadros: 0, inicio: 0 };
  private constructor(private readonly pasta: FileSystemDirectoryHandle, private readonly raiz: FileSystemDirectoryHandle, private readonly nome: string) {}

  static async abrir(nome: string): Promise<Trabalho> {
    const raiz = await (await navigator.storage.getDirectory()).getDirectoryHandle("dublagem", { create: true });
    for await (const [antigo, pasta] of (raiz as unknown as { entries(): AsyncIterable<[string, FileSystemDirectoryHandle]> }).entries()) {
      if (antigo === nome) continue;
      const estado = await pasta.getFileHandle("estado.json").then((h) => h.getFile()).catch(() => null);
      if (!estado || Date.now() - estado.lastModified > VALIDADE) await raiz.removeEntry(antigo, { recursive: true }).catch(() => undefined);
    }
    const t = new Trabalho(await raiz.getDirectoryHandle(nome, { create: true }), raiz, nome);
    try { t.estado = JSON.parse(await (await t.ler("estado.json")).text()) as Estado; } catch { /* trabalho novo */ }
    return t;
  }
  async ler(nome: string) { return (await this.pasta.getFileHandle(nome)).getFile(); }
  async gravar(nome: string, dados: FileSystemWriteChunkType) {
    const fluxo = await (await this.pasta.getFileHandle(nome, { create: true })).createWritable();
    try { await fluxo.write(dados); await fluxo.close(); } catch (erro) { await fluxo.abort().catch(() => undefined); throw erro; }
  }
  salvar() { return this.gravar("estado.json", JSON.stringify(this.estado)); }
  apagar() { return this.raiz.removeEntry(this.nome, { recursive: true }).catch(() => undefined); }

  async gravarSom(nome: string, canais: Float32Array[]) {
    const n = canais[0].length;
    const fluxo = await (await this.pasta.getFileHandle(nome, { create: true })).createWritable();
    for (let em = 0; em < n; em += 1 << 19) {
      const quantos = Math.min(1 << 19, n - em);
      const bloco = new Int16Array(quantos * 2);
      for (let c = 0; c < 2; c += 1) {
        const canal = canais[Math.min(c, canais.length - 1)];
        for (let i = 0; i < quantos; i += 1) bloco[i * 2 + c] = Math.round(Math.max(-1, Math.min(1, canal[em + i])) * 32767);
      }
      await fluxo.write(bloco);
    }
    await fluxo.close();
  }
  /** Um trecho estéreo intercalado, em segundos fracionados viram quadros inteiros. */
  async som(nome: string, de: number, quantos: number) {
    return new Int16Array(await (await this.ler(nome)).slice(de * 4, (de + quantos) * 4).arrayBuffer());
  }
  async mono(de: number, ate: number) {
    const inicio = Math.max(0, Math.round(de * this.estado.taxa));
    const pares = await this.som("voz.i16", inicio, Math.max(0, Math.min(this.estado.quadros, Math.round(ate * this.estado.taxa)) - inicio));
    const saida = new Float32Array(pares.length >> 1);
    for (let i = 0; i < saida.length; i += 1) saida[i] = (pares[i * 2] + pares[i * 2 + 1]) / 65_536;
    return saida;
  }
}

function wav(pcm: Float32Array, taxa: number): ArrayBuffer {
  const saida = new ArrayBuffer(44 + pcm.length * 2);
  const v = new DataView(saida);
  const texto = (em: number, s: string) => { for (let i = 0; i < 4; i += 1) v.setUint8(em + i, s.charCodeAt(i)); };
  texto(0, "RIFF"); v.setUint32(4, 36 + pcm.length * 2, true); texto(8, "WAVE"); texto(12, "fmt "); v.setUint32(16, 16, true);
  v.setUint16(20, 1, true); v.setUint16(22, 1, true); v.setUint32(24, taxa, true); v.setUint32(28, taxa * 2, true); v.setUint16(32, 2, true); v.setUint16(34, 16, true);
  texto(36, "data"); v.setUint32(40, pcm.length * 2, true);
  for (let i = 0; i < pcm.length; i += 1) v.setInt16(44 + i * 2, Math.round(Math.max(-1, Math.min(1, pcm[i])) * 32767), true);
  return saida;
}

const pausa = () => new Promise((resolver) => setTimeout(resolver, 0));
const segundosDe = (f: Fala) => f.fim - f.inicio;
const semPrefixo = (texto: string) => texto.replace(/^language\s+\S+\s*<asr_text>/i, "").trim();
/** Quantas vezes uma voz imitada pode tentar a mesma fala até ficar clara. */
const TENTATIVAS = 4;
/** Limite da fala criada, em quadros de 80 ms: folga de sobra para uma voz lenta. */
const quadrosDaVoz = (segundos: number) => Math.min(320, Math.max(50, Math.floor((segundos * 2.5 + 3) * 12.5)));

/** Uma dublagem por vez neste navegador: duas juntas esgotariam a memória. */
let fila: Promise<unknown> = Promise.resolve();

export function dublar(contexto: ContextoDoMotor): Promise<{ saidas: Saida[]; nota: string }> {
  const vez = fila.then(() => executar(contexto));
  fila = vez.catch(() => undefined);
  return vez;
}

async function executar(contexto: ContextoDoMotor): Promise<{ saidas: Saida[]; nota: string }> {
  const opcoes = lerOpcoes(contexto.opcoes.dublagem);
  const modelo = modeloDe(opcoes.modelo);
  if (!modelo.locais.includes("web")) throw new ConversionError("modelo_grande", "Esta qualidade não cabe no navegador. Use o aplicativo ou o plugin do Windows, com a sua VPS ou o Colab.");
  if (typeof navigator.storage?.getDirectory !== "function") throw new ConversionError("sem_armazenamento", "Este navegador não guarda os modelos da dublagem. Atualize o navegador ou use o aplicativo.");
  const entrada = contexto.entradas[0];
  const controle = new AbortController();
  const vigia = setInterval(() => { if (contexto.cancelado()) controle.abort(new DOMException("Cancelado.", "AbortError")); }, 300);
  const relogio = new Relogio((texto, fracao, segundos) => contexto.progresso(texto, fracao, segundos));
  try {
    const proprias = await findSaved(entrada.arquivo as File).then((t) => t?.find((x) => x && !x.translated && x.cues.length > 0) ?? null).catch(() => null);
    const cues = proprias ? adjustedCues(proprias.cues, proprias.timing) : null;
    const assinatura = cues ? [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(cues.map((c) => [c.start, c.end, c.text])))))].slice(0, 8).map((b) => b.toString(16).padStart(2, "0")).join("") : "asr";
    const nome = await asrFingerprint(entrada.arquivo, `dublagem-6:${modelo.id}:${opcoes.pessoas}:${assinatura}`, `${opcoes.origem}>${opcoes.idioma}`);
    const trabalho = await Trabalho.abrir(nome);
    const chaves = chavesDe(modelo, opcoes.idioma).filter((c) => !proprias || modelo.clona || !c.startsWith("escuta"));
    relogio.planejar("modelos", (await faltaBaixar(chaves).catch(() => tamanhoDe(chaves))) / 6e6);
    planejar(relogio, trabalho.estado.quadros ? trabalho.estado.quadros / trabalho.estado.taxa : await duracaoDaMidia(entrada.arquivo as File).catch(() => null) ?? 60, modelo);
    relogio.comecar("modelos");
    relogio.relatar(0, "Conferindo os modelos da dublagem");
    await baixarModelos(chaves, (feito, total) => relogio.relatar(feito / total, `Baixando os modelos, só na primeira vez (${Math.round(feito / 1e6)} de ${Math.round(total / 1e6)} MB)`), controle.signal);
    const regras = await Regras.abrir();

    await separar(contexto, trabalho, relogio, controle.signal, modelo);
    await entender(trabalho, relogio, regras, opcoes, cues ? cues.map((c) => ({ inicio: c.start / 1e6, fim: c.end / 1e6, texto: c.text })) : null, modelo, controle.signal);
    if (!trabalho.estado.legendas) {
      await traduzir(trabalho, relogio, regras, opcoes, controle.signal);
      // Daqui em diante cada parte da voz original tem a sua tomada.
      const { estado } = trabalho;
      Object.assign(estado, regras.partes(estado.falas!, estado.textos, estado.volumes!, estado.elenco!));
      estado.tomadas = estado.falas!.map(() => 0);
      await trabalho.salvar();
    }
    await falar(trabalho, relogio, regras, opcoes, modelo, controle.signal);
    const saida = await terminar(contexto, trabalho, relogio, regras, opcoes);
    const { legendas, elenco } = trabalho.estado;
    await trabalho.apagar();
    const originais = semVoz(trabalho.estado.falas!, trabalho.estado.textos, trabalho.estado.tomadas).length;
    return { saidas: [saida], nota: `${legendas!.length} fala(s) · ${elenco!.pessoas.length} voz(es) · ${modelo.tecnico} · vozes criadas por IA${originais ? ` · ${originais} trecho(s) ficaram com a voz original` : ""}` };
  } catch (erro) {
    if (contexto.cancelado()) throw new ConversionError("cancelado", "Cancelado.");
    if (erro instanceof ConversionError) throw erro;
    console.error("[dublagem] falhou:", erro);
    throw new ConversionError("dublagem_falhou", erro instanceof Error ? erro.message : "A dublagem parou. Tente de novo: ela continua de onde parou.", erro instanceof Error ? `${erro.name}: ${erro.message}${erro.cause ? `\n${String(erro.cause)}` : ""}` : undefined);
  } finally { clearInterval(vigia); }
}

async function separar(contexto: ContextoDoMotor, trabalho: Trabalho, relogio: Relogio, sinal: AbortSignal, modelo: ModeloDeDublagem) {
  const { estado } = trabalho;
  if (!estado.quadros) {
    relogio.comecar("separacao");
    relogio.relatar(0, "Lendo o som do arquivo");
    const trilha = await lerTrilha(contexto.entradas[0].arquivo, { ...contexto, progresso: () => undefined });
    const segundos = trilha.canais[0].length / trilha.taxa;
    if (segundos > LIMITE) throw new ConversionError("longo_demais", "No navegador, a dublagem aceita até 30 minutos. Para arquivos maiores, use o plugin ou o aplicativo.");
    planejar(relogio, segundos, modelo);
    relogio.comecar("separacao");
    await garantirModelo((f) => relogio.relatar(f * 0.1, "Baixando o modelo de separação"), sinal);
    const [taxa, quadros] = [trilha.taxa, trilha.canais[0].length];
    await trabalho.gravarSom("audio.i16", trilha.canais);
    const separador = new SeparadorNoNavegador();
    const cancelar = () => separador.cancelar();
    sinal.addEventListener("abort", cancelar, { once: true });
    try {
      const faixas = await separador.separar(trilha.canais, taxa, "2", (etapa, f) => relogio.relatar(0.1 + f * 0.85, `Separando as vozes da música e dos efeitos · ${etapa}`));
      const voz = faixas.find((f) => f.id === "vozes");
      if (!voz) throw new Error("A separação não devolveu a voz.");
      await trabalho.gravarSom("voz.i16", voz.canais);
    } finally { sinal.removeEventListener("abort", cancelar); }
    Object.assign(estado, { taxa, quadros, inicio: trilha.inicio });
    await trabalho.salvar();
    relogio.medir("separacao", segundos);
  } else planejar(relogio, estado.quadros / estado.taxa, modelo, 0.5);
}

function planejar(relogio: Relogio, segundos: number, modelo: ModeloDeDublagem, separacao = segundos * ritmo("separacao") + 5) {
  relogio.planejar("separacao", separacao);
  relogio.planejar("escuta", segundos * 0.6 * ritmo("escuta") + 5);
  relogio.planejar("traducao", segundos * 0.15 * ritmo("traducao") + 10);
  relogio.planejar("vozes", segundos * 0.6 * ritmo(modelo.id) + 8);
  relogio.planejar("mistura", segundos * ritmo("mistura") + 4);
}

async function entender(trabalho: Trabalho, relogio: Relogio, regras: Regras, opcoes: OpcoesDaDublagem, proprias: Fala[] | null, modelo: ModeloDeDublagem, sinal: AbortSignal) {
  const { estado } = trabalho;
  if (estado.elenco) return;
  relogio.comecar("escuta");
  relogio.relatar(0, "Entendendo as falas");
  const duracao = estado.quadros / estado.taxa;
  const [voz16] = await reamostrar([await trabalho.mono(0, duracao)], estado.taxa, 16_000);
  const trecho = (f: Fala) => voz16.slice(Math.max(0, Math.round(f.inicio * 16_000)), Math.round(f.fim * 16_000));
  if (!estado.falas) {
    const volume = new Float32Array(Math.ceil(voz16.length / 320));
    for (let em = 0; em < voz16.length; em += 960_000) volume.set(regras.volume(voz16.slice(em, em + 960_000)), em / 320);
    let falas = proprias ?? regras.trechos(volume);
    if (!proprias && falas.length) {
      const motor = await abrirLlama(["escuta", "escuta_audio"], 2048);
      try {
        const total = falas.reduce((t, f) => t + segundosDe(f), 0);
        let feito = 0;
        for (const fala of falas) {
          sinal.throwIfAborted();
          const { text } = await motor.createTranscription({ file: wav(trecho({ ...fala, inicio: fala.inicio - 0.2, fim: fala.fim + 0.2 }), 16_000), language: opcoes.origem === "auto" ? undefined : opcoes.origem, temperature: 0, max_tokens: 300 });
          fala.texto = semPrefixo(text);
          feito += segundosDe(fala);
          relogio.relatar((feito / total) * 0.9, "Entendendo as falas");
        }
        relogio.medir("escuta", total);
      } finally { await motor.exit().catch(() => undefined); }
    }
    // Os tempos recebidos são aproximados: valem os da própria voz separada.
    falas = regras.frases(volume, falas.filter((f) => f.texto), proprias ? 0.5 : 0.2, proprias !== null);
    if (!falas.length) throw new ConversionError("sem_falas", "Nenhuma fala foi reconhecida neste arquivo.");
    estado.falas = falas;
    await trabalho.salvar();
  }
  relogio.relatar(0.93, "Descobrindo quem fala");
  const personagens = await abrirPersonagens();
  try {
    const vetores: Float32Array[] = [];
    const tons: { f0: number; rms: number }[] = [];
    // Uma frase reconhecida pode conter uma pergunta e a resposta de outra pessoa.
    const partes = estado.falas.flatMap((f) => f.partes?.length ? f.partes : [f]);
    const trechos = partes.length <= 4000 ? partes : estado.falas;
    for (const fala of trechos) {
      sinal.throwIfAborted();
      const pcm = trecho(fala);
      tons.push(regras.tom(pcm));
      vetores.push(await personagens.vetor(regras.fbank(aoMenosMeioSegundo(pcm))));
    }
    estado.volumes = tons.map((t) => t.rms);
    estado.elenco = regras.pessoas(vetores, trechos.map((f, i) => ({ segundos: segundosDe(f), f0: tons[i].f0 })), opcoes.pessoas, vozesDe(modelo, opcoes.idioma));
  } finally { personagens.fechar(); }
  estado.textos = estado.falas.map(() => null);
  estado.tomadas = estado.falas.map(() => 0);
  await trabalho.salvar();
}

/** Falas curtas demais são repetidas até meio segundo, como nos outros aplicativos. */
const aoMenosMeioSegundo = (pcm: Float32Array) => pcm.length >= 8000 ? pcm : Float32Array.from({ length: 8000 }, (_, i) => pcm[i % Math.max(1, pcm.length)] ?? 0);

async function traduzir(trabalho: Trabalho, relogio: Relogio, regras: Regras, opcoes: OpcoesDaDublagem, sinal: AbortSignal) {
  const { estado } = trabalho;
  const falas = estado.falas!;
  const faltam = falas.map((_, i) => i).filter((i) => estado.textos[i] === null);
  if (!faltam.length) return;
  const de = 1 - faltam.length / falas.length;
  relogio.planejar("traducao", faltam.length * ritmo("traducao") + 5);
  relogio.comecar("traducao", de);
  relogio.relatar(de, "Traduzindo as falas");
  const motor = await abrirLlama(["traducao"], 2048);
  try {
    const pedir = async (i: number, longa: string) => {
      sinal.throwIfAborted();
      const resposta = await motor.createChatCompletion({ messages: [{ role: "user", content: regras.pedido(opcoes.idioma, falas[i], longa) }], temperature: 0, max_tokens: 400 });
      return regras.resposta(opcoes.idioma, String(resposta.choices[0]?.message.content ?? ""), falas[i]);
    };
    for (const [k, i] of faltam.entries()) {
      const primeira = await pedir(i, "");
      let texto = primeira.texto;
      if (!texto.trim()) {
        // Se nem a segunda vier no idioma certo, só esta frase fica com a voz original.
        texto = (await pedir(i, "|")).texto;
      } else if (primeira.longa) {
        // Não cabe na fala original: pede uma versão mais curta e fica com a menor.
        const curta = await pedir(i, primeira.texto);
        if (curta.texto && curta.previsto < primeira.previsto) texto = curta.texto;
      }
      estado.textos[i] = texto;
      if (k % 5 === 4) await trabalho.salvar();
      relogio.relatar(de + (1 - de) * ((k + 1) / faltam.length), "Traduzindo as falas");
    }
  } finally { await motor.exit().catch(() => undefined); }
  await trabalho.salvar();
  if (estado.textos.every((t) => !t?.trim())) throw new ConversionError("traducao_falhou", "Não foi possível traduzir as falas deste arquivo.");
  relogio.medir("traducao", faltam.length);
}

async function falar(trabalho: Trabalho, relogio: Relogio, regras: Regras, opcoes: OpcoesDaDublagem, modelo: ModeloDeDublagem, sinal: AbortSignal) {
  const { estado } = trabalho;
  const falas = estado.falas!;
  const elenco = estado.elenco!;
  const fim = estado.quadros / estado.taxa;
  const faltam = falas.map((_, i) => i).filter((i) => estado.textos[i]?.trim() &&
    (!(estado.tomadas[i] > 0) || (modelo.clona && (estado.tentativas?.[i] ?? 0) < TENTATIVAS)));
  if (!faltam.length) return;
  const todas = falas.reduce((t, f) => t + segundosDe(f), 0);
  const pendentes = faltam.reduce((t, i) => t + segundosDe(falas[i]), 0);
  const de = 1 - pendentes / todas;
  relogio.planejar("vozes", pendentes * ritmo(modelo.id) + 5);
  relogio.comecar("vozes", de);
  let prontas = falas.length - faltam.length;
  let feito = 0;
  const avisar = () => relogio.relatar(de + (1 - de) * (feito / pendentes), `Criando as vozes · fala ${Math.min(prontas + 1, falas.length)} de ${falas.length}`);
  avisar();
  const encaixar = (i: number, pcm: Float32Array, taxa: number) => {
    const proxima = falas[i + 1]?.inicio ?? fim;
    const maximo = Math.max(segundosDe(falas[i]), proxima - falas[i].inicio - 0.05);
    return regras.encaixar(pcm, { taxa, saida: estado.taxa, idioma: opcoes.idioma, texto: estado.textos[i]!, alvo: segundosDe(falas[i]), maximo, rms: estado.volumes![i],
      f0: modelo.clona ? elenco.pessoas[elenco.falas[i]].f0 : 0 });
  };
  if (!modelo.clona) {
    const vozes = await VozesNoNavegador.abrir(modelo, opcoes.idioma);
    const parar = () => vozes.fechar();
    sinal.addEventListener("abort", parar, { once: true });
    try {
      for (const i of faltam) {
        sinal.throwIfAborted();
        const dizer = async (ritmo: number) => {
          const som = await vozes.falar(estado.textos[i]!, elenco.pessoas[elenco.falas[i]].voz ?? 0, ritmo);
          return encaixar(i, som.pcm, som.taxa);
        };
        const longe = (t: { razao: number }) => Math.abs(Math.log(t.razao + 1e-3));
        let tomada = await dizer(1);
        // Falar mais rápido ou mais devagar soa melhor que esticar o som pronto.
        if (!tomada.pcm.length) tomada = await dizer(0.85);
        else if (tomada.ritmo !== 1) { const outra = await dizer(tomada.ritmo); if (outra.pcm.length && longe(outra) < longe(tomada)) tomada = outra; }
        const { pcm } = tomada;
        if (pcm.length) {
          await trabalho.gravar(`tomada-${i}.f32`, pcm as Float32Array<ArrayBuffer>);
          estado.tomadas[i] = pcm.length / estado.taxa;
          await trabalho.salvar();
        }
        prontas += 1; feito += segundosDe(falas[i]); avisar();
      }
    } finally { sinal.removeEventListener("abort", parar); vozes.fechar(); }
  } else {
    const trechosDe = (i: number) => elenco.pessoas[elenco.falas[i]].referencia.map((k) => falas[k]).filter(Boolean);
    /** Trechos da mesma pessoa, com uma pausa curta entre eles, até doze segundos. */
    const juntar = async (trechos: Fala[]) => {
      const [saida, pausa] = [new Float32Array(estado.taxa * 12), Math.round(estado.taxa / 10)];
      let em = 0;
      for (const f of trechos) { const pcm = await trabalho.mono(f.inicio, f.fim); saida.set(pcm.subarray(0, Math.max(0, saida.length - em)), Math.min(em, saida.length)); em += pcm.length + pausa; }
      return saida.subarray(0, Math.min(em, saida.length));
    };
    const amostra = async (i: number): Promise<{ speaker_ref: ArrayBuffer; speaker_ref_text?: string }> => {
      // Um trecho longo com a transcrição dele imita melhor o timbre; se não ficar claro, a tentativa seguinte usa só o som.
      const { citacao } = falas[i];
      if (citacao && tentativas[i] % 2 === 0 && tentativas[i] < TENTATIVAS) return { speaker_ref: wav(await trabalho.mono(citacao.inicio, citacao.fim), estado.taxa), speaker_ref_text: citacao.texto };
      if (tentativas[i] >= TENTATIVAS && tentativas[i] % 2 === 0) {
        // Uma voz já conferida no idioma de destino, sempre da mesma pessoa.
        let melhor = -1;
        estado.tomadas.forEach((duracao, k) => {
          if (k !== i && elenco.falas[k] === elenco.falas[i] && notas[k] >= 0.75 && duracao >= 1 && duracao <= 12 &&
            (melhor < 0 || duracao > estado.tomadas[melhor])) melhor = k;
        });
        if (melhor >= 0) return { speaker_ref: wav(new Float32Array(await (await trabalho.ler(`tomada-${melhor}.f32`)).arrayBuffer()), estado.taxa) };
      }
      // O timbre fica mais fiel com vários trechos da pessoa do que com um só, quase sempre curto.
      if ((citacao || tentativas[i] % 2 === 0) && trechosDe(i).length > 1) return { speaker_ref: wav(await juntar(trechosDe(i)), estado.taxa) };
      const { inicio, fim, amostras = [[inicio, fim]] } = falas[i];
      const [a, b] = amostras[Math.floor(tentativas[i] / 2) % amostras.length];
      return { speaker_ref: wav(await trabalho.mono(a, Math.min(b, a + 12)), estado.taxa) };
    };
    // Vozes imitadas às vezes saem ininteligíveis ou com outro timbre: cada tomada é ouvida, e as ruins ganham outra chance.
    estado.tentativas ??= falas.map(() => 0);
    estado.notas ??= falas.map(() => -1);
    estado.escolhas ??= [...estado.notas];
    estado.esperando ??= falas.map(() => 0);
    estado.razoes ??= falas.map(() => 0);
    const { tentativas, notas, escolhas, esperando, razoes } = estado;
    const pessoas = new Map<number, Float32Array>();
    // Na retomada, manter a sequência de sementes. Só tentar mais duas vezes se ainda faltar áudio.
    const limites = tentativas.map((n) => Math.max(TENTATIVAS, n - n % 2) + 2);
    const somar = (lista: number[]) => lista.reduce((t, i) => t + segundosDe(falas[i]), 0);
    let base = 0;
    for (;;) {
      const ouvir = faltam.filter((i) => tentativas[i] < TENTATIVAS || (!(estado.tomadas[i] > 0) && tentativas[i] < limites[i]));
      const gerar = ouvir.filter((i) => !(esperando[i] > 0));
      if (!ouvir.length) break;
      const parte = (1 - base) * 0.65;
      const andar = (texto: string, f: number) => relogio.relatar(de + (1 - de) * (base + parte * f), texto);
      if (gerar.length) {
        const total = somar(gerar);
        let feito = 0;
        let motor = await abrirLlama(modelo.arquivos!, 2048);
        let gasto = false;
        const reabrir = async () => { await motor.exit().catch(() => undefined); motor = await abrirLlama(modelo.arquivos!, 2048); gasto = false; };
        // O motor tem no máximo 4 GB no navegador e não devolve tudo depois de uma fala: a seguinte pode não caber.
        // Aberto de novo, ele a diz; sem isso, uma só falha estragaria todas as que vêm depois.
        const dizer = async (pedido: SpeechParams & { speaker_ref: ArrayBuffer }) => {
          for (let vez = gasto ? 1 : 0; ; vez += 1) {
            sinal.throwIfAborted();
            if (gasto) await reabrir();
            // A amostra vai em cópia: o motor pode ficar com a que recebe, e a segunda vez precisa dela.
            try { return await motor.createSpeech({ ...pedido, speaker_ref: pedido.speaker_ref.slice(0), stream: false }); } catch (erro) {
              gasto = true;
              if (vez) { console.warn("[dublagem] fala recusada:", erro); return null; }
            }
          }
        };
        try {
          for (const [k, i] of gerar.entries()) {
            sinal.throwIfAborted();
            andar(base ? "Refazendo as falas que não ficaram claras" : `Criando as vozes · fala ${falas.length - gerar.length + k + 1} de ${falas.length}`, (feito / total) * 0.85);
            const som = await dizer({ input: estado.textos[i]!, lang: opcoes.idioma, seed: 7 + tentativas[i], n_predict: quadrosDaVoz(segundosDe(falas[i])), ...(await amostra(i)), response_format: "pcm" });
            const tomada = som && encaixar(i, new Float32Array(som.audio), som.sample_rate);
            if (tomada?.pcm.length) { await trabalho.gravar(`nova-${i}.f32`, tomada.pcm as Float32Array<ArrayBuffer>); esperando[i] = tomada.pcm.length / estado.taxa; razoes[i] = tomada.razao; }
            else tentativas[i] += 1;
            await trabalho.salvar();
            feito += segundosDe(falas[i]);
          }
        } finally { await motor.exit().catch(() => undefined); }
      }
      const conferir = faltam.filter((i) => esperando[i] > 0);
      if (conferir.length) {
        const personagens = await abrirPersonagens();
        const vetor = (pcm: Float32Array) => personagens.vetor(regras.fbank(aoMenosMeioSegundo(regras.voz(pcm, estado.taxa))));
        const motor = await abrirLlama(["escuta", "escuta_audio"], 2048).catch((erro) => { personagens.fechar(); throw erro; });
        try {
          for (const [k, i] of conferir.entries()) {
            sinal.throwIfAborted();
            andar("Conferindo se as vozes ficaram claras", 0.85 + (k / conferir.length) * 0.15);
            const pcm = new Float32Array(await (await trabalho.ler(`nova-${i}.f32`)).arrayBuffer());
            const { text } = await motor.createTranscription({ file: wav(pcm, estado.taxa), language: opcoes.idioma, temperature: 0, max_tokens: 300 });
            const quem = elenco.falas[i];
            // A voz original da pessoa, para medir o quanto a tomada se parece com ela.
            if (!pessoas.has(quem)) pessoas.set(quem, await vetor(await juntar(trechosDe(i).length ? trechosDe(i) : [falas[i]])));
            const { nota, clara, escolha } = regras.conferir(estado.textos[i]!, semPrefixo(text), razoes[i], opcoes.idioma, semelhanca(pessoas.get(quem)!, await vetor(pcm)), tentativas[i]);
            if (escolha > escolhas[i]) {
              await trabalho.gravar(`tomada-${i}.f32`, pcm);
              estado.tomadas[i] = esperando[i];
              notas[i] = nota;
              escolhas[i] = escolha;
            }
            esperando[i] = 0;
            tentativas[i] = clara ? TENTATIVAS : tentativas[i] + 1;
            await trabalho.salvar();
          }
        } finally { personagens.fechar(); await motor.exit().catch(() => undefined); }
      }
      base += parte;
    }
  }
  // Uma fala que nenhuma tentativa resolveu fica com a voz original: ela não derruba a dublagem inteira.
  if (!estado.tomadas.some((t) => t > 0)) throw new ConversionError("dublagem_falhou", "Não foi possível criar as vozes deste arquivo. Tente novamente ou escolha outra qualidade.");
  relogio.medir(modelo.id, pendentes);
}

/** A voz separada fica fora da trilha dublada inclusive nas pausas; só volta nas falas que nenhuma voz conseguiu dizer. */
async function misturar(trabalho: Trabalho, regras: Regras, fundo: number, avisar: (f: number) => void) {
  const { estado } = trabalho;
  const { taxa, quadros } = estado;
  const novas = estado.falas!.map((f, i) => ({ i, inicio: Math.floor(f.inicio * taxa), quadros: Math.round(estado.tomadas[i] * taxa) })).filter((t) => t.quadros > 0);
  const originais = semVoz(estado.falas!, estado.textos, estado.tomadas).map((i): [number, number] => [estado.falas![i].inicio, estado.falas![i].fim]);
  const esq = new Float32Array(quadros);
  const dir = new Float32Array(quadros);
  const bloco = taxa * 5;
  for (let em = 0; em < quadros; em += bloco) {
    const n = Math.min(bloco, quadros - em);
    const [audio, voz] = [await trabalho.som("audio.i16", em, n), await trabalho.som("voz.i16", em, n)];
    const dados = new Float32Array(n * 5);
    for (let i = 0; i < n * 2; i += 1) { dados[i] = (audio[i] - voz[i]) / 32768; dados[n * 2 + i] = voz[i] / 32768; }
    for (const nova of novas) {
      if (nova.inicio >= em + n || nova.inicio + nova.quadros <= em) continue;
      const pular = Math.max(0, em - nova.inicio);
      const para = Math.max(0, nova.inicio - em);
      const pcm = new Float32Array(await (await trabalho.ler(`tomada-${nova.i}.f32`)).slice(pular * 4, (pular + Math.min(nova.quadros - pular, n - para)) * 4).arrayBuffer());
      for (let i = 0; i < pcm.length; i += 1) dados[n * 4 + para + i] += pcm[i];
    }
    const perto = originais.filter(([a, b]) => b > em / taxa - 1 && a < (em + n) / taxa + 1);
    const pronta = regras.misturar(dados, taxa, em, perto, fundo);
    for (let i = 0; i < n; i += 1) { esq[em + i] = pronta[i * 2]; dir[em + i] = pronta[i * 2 + 1]; }
    avisar((em + n) / quadros);
    await pausa();
  }
  return { esq, dir };
}

async function terminar(contexto: ContextoDoMotor, trabalho: Trabalho, relogio: Relogio, regras: Regras, opcoes: OpcoesDaDublagem): Promise<Saida> {
  const { estado } = trabalho;
  relogio.comecar("mistura");
  const { esq, dir } = await misturar(trabalho, regras, opcoes.fundo / 100, (f) => relogio.relatar(f * 0.5, "Misturando as vozes com a música e os efeitos"));
  relogio.relatar(0.5, "Gravando o arquivo dublado");
  const entrada = contexto.entradas[0];
  const nome = `${entrada.nome.replace(/\.[^.]+$/, "") || "video"}-dublado-${opcoes.idioma}`;
  const pedido = String(contexto.opcoes.formato || "mp4");
  const duracao = estado.quadros / estado.taxa;
  const so = FORMATOS_DE_EXPORTACAO.find((f) => f.extensao === pedido && f.id !== "wav-24");
  if (so) {
    const blob = await codificar(so.id, esq, dir, estado.taxa);
    return { nome: `${nome}.${so.extensao}`, mime: blob.type || "application/octet-stream", bytes: await blob.arrayBuffer(), duracao };
  }
  const extensao = pedido === "webm" || pedido === "mkv" ? pedido : "mp4";
  const rotulo = IDIOMAS.find((i) => i.id === opcoes.idioma)!.rotulo;
  const legenda = opcoes.legenda ? exportSubtitles(estado.legendas!.map((f) => ({ start: Math.round((f.inicio + estado.inicio) * 1e6), end: Math.round((f.fim + estado.inicio) * 1e6), text: f.texto })), { offsetUs: 0, scale: 1 }, "vtt") : undefined;
  const { bytes } = await juntar(entrada.arquivo, extensao, esq, dir, estado.taxa, estado.inicio, (f) => relogio.relatar(0.5 + f * 0.5, "Gravando o arquivo dublado"), contexto.cancelado,
    { idioma: ISO[opcoes.idioma], titulo: `${rotulo} (dublagem por IA)`, comentario: "Dublagem criada por IA com o Smells Like Tech Converter", original: opcoes.manterOriginal, legenda });
  return { nome: `${nome}.${extensao}`, mime: extensao === "webm" ? "video/webm" : extensao === "mkv" ? "video/x-matroska" : "video/mp4", bytes, duracao };
}
