export interface PerfilJxl { id: string; rotulo: string; distancia: number | null; esforco: number }
export declare const PERFIS_JXL: PerfilJxl[];
export declare const PROFUNDIDADES_JXL: { id: string; rotulo: string; bits: 8 | 16 }[];
export interface CapacidadesJxl {
  decodeStatic: boolean; encodeStatic: boolean; encodeLosslessPixels: boolean; preserveAlpha: boolean; preserveIcc: boolean; preserveMetadata: boolean;
  highBitDepth: boolean; hdr: boolean; decodeAnimation: boolean; encodeAnimation: boolean; reconstructOriginalJpeg: boolean;
}
export declare const CAPACIDADES_JXL: Record<"navegador" | "windows" | "android", CapacidadesJxl>;
export interface ParametrosJxl { perfil: string; distancia: number; qualidade: number; esforco: number; semPerdas: boolean; bits: 8 | 16 }
export declare function distanciaDaQualidade(qualidade: number): number;
export declare function qualidadeDaDistancia(distancia: number): number;
export declare function parametrosJxl(pedido?: { perfil?: string; qualidade?: number; esforco?: number; bits?: number }): ParametrosJxl;
export declare function recusaJxl(ambiente: string, pedido?: { bits?: number; reconstruirJpeg?: boolean; animado?: boolean }): string | null;
