export declare const VERSAO_DO_RESTAURADOR: number;
export declare const OITAVAS: number[];
export declare const REFERENCIA_TONAL: number[];
export declare const TERCOS: number[];
export declare const CURVA_ALVO: number[];
export declare const CAMPOS_DA_MEDIDA: string[];
export declare const PARAMETROS_DA_CADEIA_PRE: string[];
export declare const RELATORIO_DA_CADEIA_PRE: string[];
export declare const PARAMETROS_DA_CADEIA_POS: string[];
export declare const RELATORIO_DA_CADEIA_POS: string[];
export declare const LOUDNESS_PADRAO: number;
export declare const TETO_DBTP: number;
export type IdDoPerfilDoRestaurador = "auto" | "lossy" | "live" | "archive" | "manual";
export declare const PERFIS_DO_RESTAURADOR: { id: IdDoPerfilDoRestaurador; rotulo: string; resumo: string }[];
export declare const ETAPAS_DO_RESTAURADOR: { id: string; rotulo: string }[];
export declare const FORMATOS_DO_RESTAURADOR: string[];
export interface OpcoesDoRestaurador {
  versao: number; perfil: IdDoPerfilDoRestaurador; intensidade: number; preservarAmbiencia: number;
  formato: string; etapas: Record<string, number>; relatorio: boolean; ia: boolean; manterVolume: boolean;
}
export type DiagnosticoDoAudio = Record<"duracao" | "picoDb" | "rmsDb" | "cristaDb" | "dc" | "recorte" | "pisoDeRuidoDb" | "zumbidoHz" | "zumbidoDb" | "bandaHz" | "estalosPorMinuto" | "correlacao" | "silencio" | "agudosDb" | "dinamicaDb" | "taxa" | "planuraDoRuido", number> & Partial<Record<string, number>>;
/** slt_audio_measure (ABI 1.5): loudness, pico verdadeiro, banda, parede, zumbido, plateia e terços. */
export type MedidaDoAudio = Record<"lufs" | "picoVerdadeiroDb" | "overs" | "bandaHz" | "quedaNaBordaDb" | "zumbidoHz" | "zumbidoDb" | "plateia", number> & Partial<Record<string, number>>;
export interface Problema { gravidade: number; confianca: number; hz?: number; parede?: boolean; desvioDb?: number }
export interface Avaliacao { problemas: Record<"recorte" | "zumbido" | "ruido" | "estalos" | "dc" | "banda" | "limitado" | "chiado" | "timbre" | "plateia", Problema>; recomendacoes: string[]; avisos: string[]; semDefeitos: boolean }
export interface CadeiaDoRestaurador {
  pre: { hpfHz: number; dehum: number; humHz: number; declip: number; ruido: number; pisoDb: number };
  pos: { eq: number; bandaHz: number; exciter: number; alvoLufs: number; tetoDbtp: number };
}
export interface PlanoDaRestauracao {
  versao: number; perfil: IdDoPerfilDoRestaurador; perfilAplicado: IdDoPerfilDoRestaurador | "leve"; etapas: { id: string; quanto: number; hz?: number }[];
  parametros: Record<string, number>; reparo: boolean; cadeia: CadeiaDoRestaurador;
  ia: { modelo: "apollo"; mistura: number; corteHz: number } | null; avisos: string[]; semMudanca: boolean; avaliacao: Avaliacao;
}
export declare function lerOpcoesDoRestaurador(entrada: unknown): OpcoesDoRestaurador;
export declare function medidaOuReserva(d: DiagnosticoDoAudio, m?: MedidaDoAudio | null): MedidaDoAudio & { real: boolean };
export declare function avaliarDiagnostico(d: DiagnosticoDoAudio, medida?: MedidaDoAudio | null): Avaliacao;
export declare function planejarRestauracao(d: DiagnosticoDoAudio, opcoes: unknown, medida?: MedidaDoAudio | null): PlanoDaRestauracao;
export declare function rotuloDaEtapa(id: string): string;
export declare function textoDoAviso(id: string): string;
export declare function resumoDoDiagnostico(d: DiagnosticoDoAudio, medida?: MedidaDoAudio | null): string;
export declare function resumoAntesEDepois(antes: DiagnosticoDoAudio, depois: DiagnosticoDoAudio, medidaAntes?: MedidaDoAudio | null, medidaDepois?: MedidaDoAudio | null): string;
export declare function textoDoQueFoiFeito(plano: PlanoDaRestauracao, pre: Record<string, number> | null, pos: Record<string, number> | null, estatisticas?: { estalos: number } | null): string;
export declare function faltouParaOVolume(plano: PlanoDaRestauracao, pos: Record<string, number> | null): number;
export declare function saidaQuaseSilenciosa(rmsEntradaDb: number, rmsSaidaDb: number): boolean;
export declare function nomeDoRestaurado(nome: string, extensao: string): string;
