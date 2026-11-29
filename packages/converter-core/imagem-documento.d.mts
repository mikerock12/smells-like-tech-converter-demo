export declare const VERSAO_DO_DOCUMENTO: 2;
export type TipoDeCamada = "foto" | "texto" | "forma";
export type Mistura = "normal" | "multiply" | "screen" | "overlay" | "darken" | "lighten" | "color-dodge" | "color-burn" |
  "hard-light" | "soft-light" | "difference" | "exclusion" | "hue" | "saturation" | "color" | "luminosity";
export type TipoDeForma = "retangulo" | "elipse" | "linha" | "seta" | "poligono";
export type Fonte = "sans" | "serif" | "mono" | "display";
export type Alinhamento = "esquerda" | "centro" | "direita";
export declare const TIPOS_DE_CAMADA: TipoDeCamada[];
export declare const MISTURAS: Mistura[];
export declare const ROTULOS_DAS_MISTURAS: Record<Mistura, string>;
export declare const FORMAS: TipoDeForma[];
export declare const FONTES: Fonte[];
export declare const ALINHAMENTOS: Alinhamento[];
export declare const FAIXAS_HSL: { id: string; centro: number }[];

export type Ponto = [number, number];
export interface Curvas { rgb?: Ponto[] | null; r?: Ponto[] | null; g?: Ponto[] | null; b?: Ponto[] | null }
export interface FaixaHsl { h: number; s: number; l: number }
export interface Ajustes {
  exposicao: number; brilho: number; contraste: number; saturacao: number; vibrance: number; temperatura: number; matiz: number;
  realces: number; sombras: number; brancos: number; pretos: number; gama: number;
  curvas: Curvas | null; hsl: FaixaHsl[] | null; vinheta: number; granulacao: number; nitidez: number; desfoque: number;
}
export declare const AJUSTES_NEUTROS: Ajustes;
export declare const LIMITES_DOS_AJUSTES: Record<Exclude<keyof Ajustes, "curvas" | "hsl">, [number, number]>;

export interface Traco { pontos: Ponto[]; raio: number; dureza: number; apagar: boolean }
export type Mascara =
  | { tipo: "linear"; invertida: boolean; x0: number; y0: number; x1: number; y1: number }
  | { tipo: "radial"; invertida: boolean; cx: number; cy: number; rx: number; ry: number; suavidade: number }
  | { tipo: "pincel"; invertida: boolean; tracos: Traco[] };

export interface Forma {
  tipo: TipoDeForma; largura: number; altura: number; preenchimento: string | null;
  traco: { cor: string; largura: number } | null; raio: number; pontos: Ponto[] | null;
}

export interface Camada {
  id: string; nome: string; tipo: TipoDeCamada; visivel: boolean; bloqueada: boolean; opacidade: number; mistura: Mistura; recorte: boolean;
  x: number; y: number; escala: number; angulo: number; perspectiva: number[] | null; ajustes: Ajustes; mascara: Mascara | null;
  asset?: string;
  texto?: string; cor?: string; tamanho?: number; fonte?: Fonte; negrito?: boolean; italico?: boolean; alinhamento?: Alinhamento; entrelinha?: number;
  contorno?: { cor: string; largura: number } | null; sombra?: { cor: string; x: number; y: number; desfoque: number } | null;
  forma?: Forma;
}

export interface Documento {
  schemaVersion: 2; documentId: string; title: string;
  canvas: { width: number; height: number; colorSpace: "sRGB"; pixelFormat: "RGBA8" | "RGBA16"; fundo: string | null };
  layers: Camada[];
}

export declare function camadaNova(tipo: TipoDeCamada, nome: string, id: string): Camada;
export declare function migrar(doc: unknown): Documento;
export declare function conferirDocumento(doc: unknown): Documento;
export declare function paraLinear(c: number): number;
export declare function paraSrgb(c: number): number;
export declare function curvaMonotona(pontos: Ponto[]): (x: number) => number;
export declare function tabelasTonais(a: Ajustes): Float64Array[];
export declare function ajustarCor(r: number, g: number, b: number, a: Ajustes, tabelas?: Float64Array[]): [number, number, number];
export declare function ruido(x: number, y: number, semente: number): number;
export declare function ajustesNeutros(a: Ajustes): boolean;
export declare function ajustarImagem<T extends Uint8ClampedArray | Uint8Array>(pixels: T, largura: number, altura: number, a: Ajustes, semente?: number): T;
export declare function sementeDaCamada(id: string): number;
export declare function coberturaDoGradiente(m: Mascara, x: number, y: number): number;
export declare function cantosDaPerspectiva(largura: number, altura: number, p: number[] | null): Ponto[];
export declare function homografia(largura: number, altura: number, cantos: Ponto[]): number[];
