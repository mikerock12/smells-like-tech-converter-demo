import type { Ajustes, Camada, Documento } from "./imagem-documento.mjs";

export interface Retoque {
  id: string; rotulo: string; grupo: "rosto" | "maquiagem"; origem: "copia" | "cor"; mistura: Camada["mistura"]; opacidade: number;
  ajustes?: Partial<Ajustes>; cor?: string; dica: string;
}
export interface ItemDeMaquiagem { id: string; cor?: string; opacidade?: number }
export interface Maquiagem { id: string; rotulo: string; itens: ItemDeMaquiagem[] }
export declare const RETOQUES: Retoque[];
export declare const MAQUIAGENS: Maquiagem[];
export declare function somarAjustes(daFoto: Ajustes, doRetoque: Partial<Ajustes> | undefined): Ajustes;
export declare function camadaDoRetoque(id: string, base: Camada, canvas: Documento["canvas"], novoId: string, troca?: { cor?: string; opacidade?: number }): Camada;
export declare function camadasDaMaquiagem(idDoConjunto: string, base: Camada, canvas: Documento["canvas"], novosIds: string[]): Camada[];
export declare function apagarNaMascara(esconder: boolean, invertida: boolean): boolean;
export declare const VERSAO_DO_DOCUMENTO: number;
