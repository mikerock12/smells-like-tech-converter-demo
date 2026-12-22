export declare const ZOOM_MINIMO: number;
export declare const ZOOM_MAXIMO: number;
export declare const PASSO_DA_RODA: number;
export declare function escalaDeEncaixe(caixaLargura: number, caixaAltura: number, imagemLargura: number, imagemAltura: number,
  rotacao?: number, ampliar?: boolean): number;
export declare function fatorDaRoda(passos: number): number;
export declare function zoomNoPonto(zoom: number, panX: number, panY: number, pontoX: number, pontoY: number, fator: number,
  minimo?: number, maximo?: number): { zoom: number; panX: number; panY: number };
