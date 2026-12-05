export type ManifestoRoFormer = {
  profile: "6" | "rock-precision-v1";
  status: "experimental" | "laboratorio" | "homologado";
  stft: { fft: number; hop: number; windowSamples: number; overlap: number; zeroDc: boolean };
  input: { name: "espectro"; shape: number[] };
  output: { name: "mascaras"; shape: number[] };
  heads: { id: string; index: number }[];
};
export const PERFIL_ROCK_PRECISION: "rock-precision-v1";
export const PERFIL_ROCK_PRECISION_ULTRA: "rock-precision-ultra-v1";
export const ROFORMER_LEGADO: ManifestoRoFormer;
export const ROFORMER_ROCK_PRECISION: ManifestoRoFormer;
export function validarManifestoRoFormer(m: unknown): ManifestoRoFormer;
export function folhasRoFormer(m: ManifestoRoFormer, dividirVoz?: boolean, dividirGuitarra?: boolean): { id: string; rotulo: string; indice: number }[];
export function modeloRoFormer(m: ManifestoRoFormer, plataforma: "windows" | "compact"): { id: string; arquivo: string; bytes: number; sha256: string; url: string };
