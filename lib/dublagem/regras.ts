/**
 * As regras da dublagem no núcleo Rust (`native/slt-player/src/dubbing.rs`), as mesmas do Windows e
 * do Android: quais falas dublar, quem fala, como a voz nova cabe no tempo e a mistura final.
 */
import { runTextTool, TEXT_WASM, type TextToolWasm } from "../player/text-tools";
import type { Idioma, VozesProntas } from "./catalogo";

export type Fala = { inicio: number; fim: number; texto: string };
export type Pessoa = { f0: number; feminina: boolean; voz: number | null; segundos: number; referencia: number[] };
export type Elenco = { falas: number[]; pessoas: Pessoa[] };

const OP = { falas: 30, fbank: 31, tom: 32, pessoas: 33, pedido: 34, resposta: 35, encaixe: 36, mistura: 37, volume: 38, alinhar: 39, conferir: 40 } as const;
const escrever = new TextEncoder();
const ler = new TextDecoder();
const VAZIO = new Uint8Array(0);
const bytes = (f: Float32Array) => new Uint8Array(f.buffer, f.byteOffset, f.byteLength);
const json = (valor: unknown) => escrever.encode(JSON.stringify(valor));
/** O núcleo devolve um byte de estado antes dos números: copia para alinhar. */
const numeros = (b: Uint8Array) => new Float32Array(b.slice().buffer);

export class Regras {
  private constructor(private readonly nucleo: TextToolWasm) {}

  static async abrir(): Promise<Regras> {
    let resposta = await fetch(TEXT_WASM).catch(() => undefined);
    if (!resposta?.ok && typeof caches !== "undefined") resposta = await caches.match(TEXT_WASM).catch(() => undefined);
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

  falas(lista: Fala[]) { return this.objeto<Fala[]>(OP.falas, json(lista)); }
  /** Volume a cada 20 ms de um trecho mono a 16 kHz. */
  volume(pcm: Float32Array) { return numeros(this.chamar(OP.volume, bytes(pcm))); }
  /** Sem falas, devolve os trechos com voz; com falas, leva cada uma ao instante certo. */
  alinhar(volume: Float32Array, falas: Fala[], manter = false) { return this.objeto<Fala[]>(OP.alinhar, bytes(volume), json({ falas, manter })); }
  /** Um trecho com várias frases vira uma fala por frase: cada uma pode ser de outra pessoa. */
  dividir(volume: Float32Array, falas: Fala[]) { return this.objeto<Fala[]>(OP.alinhar, bytes(volume), json({ falas, dividir: true })); }
  tom(pcm: Float32Array) { return this.objeto<{ f0: number; rms: number; sonoro: number }>(OP.tom, bytes(pcm)); }
  /** Banco de filtros do CAM++: quadros × 80. */
  fbank(pcm: Float32Array) { return numeros(this.chamar(OP.fbank, bytes(pcm))); }
  pessoas(vetores: Float32Array[], falas: { segundos: number; f0: number }[], pessoas: number, vozes?: VozesProntas) {
    const dimensao = vetores[0].length;
    const tudo = new Float32Array(vetores.length * dimensao);
    vetores.forEach((v, i) => tudo.set(v, i * dimensao));
    return this.objeto<Elenco>(OP.pessoas, bytes(tudo), json({ dimensao, falas, pessoas, femininas: vozes?.femininas ?? [], masculinas: vozes?.masculinas ?? [] }));
  }
  pedido(idioma: Idioma, texto: string, segundos: number, longa = "") {
    return this.objeto<{ pedido: string }>(OP.pedido, json({ idioma, texto, segundos, longa })).pedido;
  }
  resposta(idioma: Idioma, resposta: string, original: string, segundos: number) {
    return this.objeto<{ texto: string; previsto: number; longa: boolean }>(OP.resposta, json({ idioma, resposta, original, segundos }));
  }
  /** Quanto da fala se entende na tomada, comparando o texto com o que o reconhecedor ouviu. */
  conferir(texto: string, ouvido: string) {
    return this.objeto<{ nota: number; clara: boolean }>(OP.conferir, json({ texto, ouvido }));
  }
  encaixar(pcm: Float32Array, pedido: { taxa: number; saida: number; idioma: Idioma; texto: string; alvo: number; maximo: number; rms: number }) {
    // Uma voz imitada pode não parar de falar. O excesso nunca caberia na fala, e o núcleo recusa áudio longo demais.
    const saida = this.chamar(OP.encaixe, bytes(pcm.subarray(0, 30 * pedido.taxa)), json(pedido));
    const tamanho = new DataView(saida.buffer, saida.byteOffset).getUint32(0, true);
    return { ...(JSON.parse(ler.decode(saida.subarray(4, 4 + tamanho))) as { velocidade: number; segundos: number; refazer: boolean }), pcm: numeros(saida.subarray(4 + tamanho)) };
  }
  /** Fundo e voz originais (estéreo intercalado) seguidos das vozes novas (mono); devolve estéreo intercalado. */
  misturar(dados: Float32Array, taxa: number, inicio: number, falas: [number, number][], fundo: number) {
    return numeros(this.chamar(OP.mistura, bytes(dados), json({ taxa, inicio, falas, fundo })));
  }
}
