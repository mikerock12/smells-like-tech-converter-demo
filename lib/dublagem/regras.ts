/**
 * As regras da dublagem no núcleo Rust (`native/slt-player/src/dubbing.rs`), as mesmas do Windows e
 * do Android: quais falas dublar, quem fala, como a voz nova cabe no tempo e a mistura final.
 */
import { runTextTool, TEXT_WASM, type TextToolWasm } from "../player/text-tools";
import type { Idioma, VozesProntas } from "./catalogo";

/** `partes` são os trechos entre as pausas da voz original; `frase`, o início e o fim da frase a que uma parte pertence; `amostras`, os trechos da pessoa para imitar a voz, um por tentativa; `citacao`, um trecho longo dela com as palavras que diz. */
export type Fala = { inicio: number; fim: number; texto: string; partes?: Fala[]; frase?: [number, number]; amostras?: [number, number][]; citacao?: Fala };
/** As frases traduzidas abertas em partes: uma tomada para cada trecho da voz original. */
export type Partes = { falas: Fala[]; textos: string[]; volumes: number[]; elenco: Elenco; legendas: Fala[] };
export type Pessoa = { f0: number; feminina: boolean; voz: number | null; segundos: number; referencia: number[] };
export type Elenco = { falas: number[]; pessoas: Pessoa[] };

const OP = { fbank: 31, tom: 32, pessoas: 33, pedido: 34, resposta: 35, encaixe: 36, mistura: 37, volume: 38, alinhar: 39, conferir: 40, frases: 41, partes: 42, voz: 43 } as const;
const escrever = new TextEncoder();
const ler = new TextDecoder();
const comVoz = (f: Fala) => (f.partes?.length ? f.partes : [f]).reduce((t, p) => t + p.fim - p.inicio, 0);
const VAZIO = new Uint8Array(0);
const bytes = (f: Float32Array) => new Uint8Array(f.buffer, f.byteOffset, f.byteLength);
const json = (valor: unknown) => escrever.encode(JSON.stringify(valor));
/** O núcleo devolve um byte de estado antes dos números: copia para alinhar. */
const numeros = (b: Uint8Array) => new Float32Array(b.slice().buffer);

/** Cosseno entre duas vozes: 1 é a mesma, perto de 0 são pessoas diferentes. */
export function semelhanca(a: Float32Array, b: Float32Array): number {
  let [junto, x, y] = [0, 0, 0];
  for (let i = 0; i < Math.min(a.length, b.length); i++) { junto += a[i] * b[i]; x += a[i] ** 2; y += b[i] ** 2; }
  return x > 0 && y > 0 ? junto / Math.sqrt(x * y) : 0;
}

export class Regras {
  private constructor(private readonly nucleo: TextToolWasm) {}

  static async abrir(): Promise<Regras> {
    let resposta = await fetch(TEXT_WASM).catch(() => undefined);
    if (!resposta?.ok && typeof caches !== "undefined") resposta = await caches.match(TEXT_WASM, { ignoreSearch: true }).catch(() => undefined);
    if (!resposta?.ok) throw new Error("O núcleo da dublagem não carregou. Confira a conexão e tente de novo.");
    const { instance } = await WebAssembly.instantiate(await resposta.arrayBuffer());
    return new Regras(instance.exports as TextToolWasm);
  }

  private chamar(op: number, dados: Uint8Array, argumento: Uint8Array = VAZIO): Uint8Array {
    const saida = runTextTool(this.nucleo, op, dados, argumento);
    if (!saida || saida[0] !== 0) throw new Error("O núcleo da dublagem recusou estes dados.");
    return saida.subarray(1);
  }
  private objeto<T>(op: number, dados: Uint8Array, argumento?: Uint8Array): T { return JSON.parse(ler.decode(this.chamar(op, dados, argumento))) as T; }

  /** Volume a cada 20 ms de um trecho mono a 16 kHz. */
  volume(pcm: Float32Array) { return numeros(this.chamar(OP.volume, bytes(pcm))); }
  /** Os trechos com voz, sem texto, prontos para o reconhecedor. */
  trechos(volume: Float32Array) { return this.objeto<Fala[]>(OP.alinhar, bytes(volume)); }
  /**
   * Leva o texto reconhecido ao instante em que a voz separada realmente soa: uma fala por frase, com as partes entre
   * as pausas. `folga` é o quanto, em segundos, os tempos recebidos podem estar errados.
   */
  frases(volume: Float32Array, falas: Fala[], folga: number, manter: boolean) { return this.objeto<Fala[]>(OP.frases, bytes(volume), json({ falas, folga, manter })); }
  /** Abre as frases traduzidas nas partes que as vozes vão dizer. */
  partes(falas: Fala[], textos: (string | null)[], volumes: number[], elenco: Elenco) { return this.objeto<Partes>(OP.partes, json({ falas, textos, volumes, elenco })); }
  tom(pcm: Float32Array) { return this.objeto<{ f0: number; rms: number; sonoro: number }>(OP.tom, bytes(pcm)); }
  /** Banco de filtros do CAM++: quadros × 80. */
  fbank(pcm: Float32Array) { return numeros(this.chamar(OP.fbank, bytes(pcm))); }
  pessoas(vetores: Float32Array[], falas: { segundos: number; f0: number }[], pessoas: number, vozes?: VozesProntas) {
    const dimensao = vetores[0].length;
    const tudo = new Float32Array(vetores.length * dimensao);
    vetores.forEach((v, i) => tudo.set(v, i * dimensao));
    return this.objeto<Elenco>(OP.pessoas, bytes(tudo), json({ dimensao, falas, pessoas, femininas: vozes?.femininas ?? [], masculinas: vozes?.masculinas ?? [] }));
  }
  pedido(idioma: Idioma, fala: Fala, longa = "") {
    return this.objeto<{ pedido: string }>(OP.pedido, json({ idioma, texto: fala.texto, segundos: comVoz(fala), longa, partes: fala.partes ?? [] })).pedido;
  }
  /** A tradução limpa. Com várias partes, as palavras de cada uma vêm separadas por " | ". */
  resposta(idioma: Idioma, resposta: string, fala: Fala) {
    return this.objeto<{ texto: string; previsto: number; longa: boolean }>(OP.resposta, json({ idioma, resposta, original: fala.texto, segundos: comVoz(fala), partes: fala.partes ?? [] }));
  }
  /**
   * Quanto da fala se entende na tomada, comparando o texto com o que o reconhecedor ouviu. `semelhanca` é o quanto a voz
   * parece a da pessoa; fica a tomada de maior `escolha`: entre as claras, a mais parecida.
   */
  conferir(texto: string, ouvido: string, razao = 0, idioma = "", semelhanca?: number, tentativa = 0) {
    return this.objeto<{ nota: number; clara: boolean; escolha: number }>(OP.conferir, json({ texto, ouvido, razao, idioma, semelhanca, tentativa }));
  }
  /** Leva um som mono aos 16 kHz que o modelo de quem fala escuta. */
  voz(pcm: Float32Array, taxa: number) { return numeros(this.chamar(OP.voz, bytes(pcm), json({ taxa }))); }
  /** `razao`: duração natural da tomada sobre a da voz original; `ritmo`: o que pedir a uma voz que aceita ritmo, 1 quando já está perto. */
  encaixar(pcm: Float32Array, pedido: { taxa: number; saida: number; idioma: Idioma; texto: string; alvo: number; maximo: number; rms: number; f0?: number }) {
    // Uma voz imitada pode não parar de falar. O excesso nunca caberia na fala, e o núcleo recusa áudio longo demais.
    const saida = this.chamar(OP.encaixe, bytes(pcm.subarray(0, 30 * pedido.taxa)), json(pedido));
    const tamanho = new DataView(saida.buffer, saida.byteOffset).getUint32(0, true);
    return { ...(JSON.parse(ler.decode(saida.subarray(4, 4 + tamanho))) as { velocidade: number; segundos: number; refazer: boolean; razao: number; ritmo: number }), pcm: numeros(saida.subarray(4 + tamanho)) };
  }
  /** Fundo e voz originais (estéreo intercalado) seguidos das vozes novas (mono); devolve estéreo intercalado. A voz original só volta em `originais`, em segundos. */
  misturar(dados: Float32Array, taxa: number, inicio: number, originais: [number, number][], fundo: number) {
    return numeros(this.chamar(OP.mistura, bytes(dados), json({ taxa, inicio, originais, fundo })));
  }
}
