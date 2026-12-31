/**
 * Os modelos da dublagem e o que cada um exige. O mesmo arquivo serve ao Windows
 * (`DubbingCatalog.cs`) e ao Android (`CatalogoDaDublagem.kt`).
 */
import dados from "../../packages/converter-core/dublagem/dublagem-modelos.json" with { type: "json" };

export type ArquivoDoModelo = { nome: string; bytes: number; sha256: string; url?: string };
export type VozesProntas = { arquivos: string[]; femininas: number[]; masculinas: number[] };
export type ModeloDeDublagem = {
  id: string; rotulo: string; resumo: string; tecnico: string; clona: boolean; arquivos?: string[]; vozes?: Record<string, VozesProntas>;
  passos?: number; memoriaMb: number; memoriaDeVideoMb?: number; locais: string[]; idiomas?: string[];
};
export type Idioma = "pt" | "en" | "es" | "zh" | "hi" | "ar";

export const IDIOMAS = dados.idiomas as { id: Idioma; rotulo: string }[];
export const MODELOS = dados.modelos as unknown as ModeloDeDublagem[];
/** `web`: os mesmos pesos em BF16. O WebAssembly soma F32 com instruções vetoriais e F16 não, e a voz sai na metade do tempo. */
export const ARQUIVOS = Object.fromEntries(Object.entries(dados.arquivos as Record<string, ArquivoDoModelo & { web?: ArquivoDoModelo }>)
  .map(([chave, { web, ...arquivo }]) => [chave, web ?? arquivo])) as Record<string, ArquivoDoModelo>;
const COMUNS = dados.comuns as Record<string, string[]>;

export type OpcoesDaDublagem = {
  idioma: Idioma;
  modelo: string;
  origem: string;
  escuta: string;
  pessoas: number;
  fundo: number;
  manterOriginal: boolean;
  legenda: boolean;
};
export const PADRAO: OpcoesDaDublagem = { idioma: "pt", modelo: "voz", origem: "auto", escuta: "small", pessoas: 0, fundo: 100, manterOriginal: true, legenda: false };

export function lerOpcoes(texto: unknown): OpcoesDaDublagem {
  try {
    const lidas = JSON.parse(String(texto || "{}")) as Partial<OpcoesDaDublagem>;
    const juntas = { ...PADRAO, ...lidas };
    if (!IDIOMAS.some((i) => i.id === juntas.idioma)) juntas.idioma = PADRAO.idioma;
    if (!MODELOS.some((m) => m.id === juntas.modelo && m.id !== "canto")) juntas.modelo = PADRAO.modelo;
    if (!falaEm(modeloDe(juntas.modelo), juntas.idioma)) juntas.modelo = "rapida";
    juntas.pessoas = Math.max(0, Math.min(20, Math.trunc(Number(juntas.pessoas) || 0)));
    juntas.fundo = Math.max(0, Math.min(200, Number.isFinite(Number(juntas.fundo)) ? Number(juntas.fundo) : 100));
    return juntas;
  } catch { return { ...PADRAO }; }
}

/** Imitar a voz não funciona em todo idioma: o catálogo só libera os que passaram na medição. */
export const falaEm = (modelo: ModeloDeDublagem, idioma: string) => !modelo.idiomas || modelo.idiomas.includes(idioma);
export const modeloDe = (id: string) => MODELOS.find((m) => m.id === id)!;
export const vozesDe = (modelo: ModeloDeDublagem, idioma: Idioma) => modelo.vozes && (modelo.vozes[idioma] ?? modelo.vozes.padrao);

/** O que precisa estar neste navegador: tradutor, ouvido, identificador de vozes e a voz escolhida. */
export function chavesDe(modelo: ModeloDeDublagem, idioma: Idioma): string[] {
  return [...COMUNS.personagens, ...COMUNS.escuta, ...COMUNS.traducao, ...(vozesDe(modelo, idioma)?.arquivos ?? modelo.arquivos ?? [])];
}

// ------------------------------------------------------------------ ritmo e tempo restante

const RITMO = dados.ritmo as unknown as Record<string, number>;
/** No navegador tudo é mais lento que no PC de referência até ele medir a própria velocidade. */
const FOLGA: Record<string, number> = { separacao: 3, escuta: 6, traducao: 2, rapida: 4, voz: 2.25 };
const CHAVE = "dublagem:ritmos";

function ritmos(): Record<string, number> {
  try { return JSON.parse(localStorage.getItem(CHAVE) || "{}") as Record<string, number>; } catch { return {}; }
}
export function ritmo(etapa: string): number {
  const medido = ritmos()[etapa];
  return medido > 0 && medido < 1000 ? medido : (RITMO[etapa] ?? 1) * (FOLGA[etapa] ?? 1);
}
export function aprender(etapa: string, segundos: number, unidades: number) {
  if (unidades < 1 || !(segundos > 0)) return;
  const todos = ritmos();
  const medido = segundos / unidades;
  todos[etapa] = todos[etapa] > 0 ? (todos[etapa] + medido) / 2 : medido;
  try { localStorage.setItem(CHAVE, JSON.stringify(todos)); } catch { /* sem armazenamento: a próxima estimativa usa o padrão */ }
}
/** Falas em uns 60% do tempo, uma a cada 4 segundos, como no Windows. */
export function estimar(segundos: number, modelo: string) {
  return 15 + segundos * (ritmo("separacao") + 0.6 * ritmo("escuta") + ritmo("mistura") + 0.6 * ritmo(modelo)) + (segundos * 0.6) / 4 * ritmo("traducao");
}

/** Porcentagem e tempo restante: cada etapa pesa os segundos que deve levar, e a barra só avança. */
export class Relogio {
  private readonly plano: { etapa: string; segundos: number }[] = [];
  private atual = "";
  private de = 0;
  private inicio = 0;
  private topo = 0;
  constructor(private readonly avisar: (texto: string, fracao: number, segundos: number) => void) {}

  planejar(etapa: string, segundos: number) {
    const item = this.plano.find((p) => p.etapa === etapa);
    if (item) item.segundos = Math.max(0.5, segundos);
    else this.plano.push({ etapa, segundos: Math.max(0.5, segundos) });
  }
  comecar(etapa: string, de = 0) { this.atual = etapa; this.de = de; this.inicio = performance.now(); }
  relatar(fracao: number, texto: string) {
    const f = Math.max(0, Math.min(1, fracao));
    const i = Math.max(0, this.plano.findIndex((p) => p.etapa === this.atual));
    const soma = (lista: { segundos: number }[]) => lista.reduce((t, p) => t + p.segundos, 0);
    const antes = soma(this.plano.slice(0, i));
    const agora = this.plano[i]?.segundos ?? 1;
    const passou = (performance.now() - this.inicio) / 1000;
    const feito = f - this.de;
    const falta = feito > 0.03 && passou > 3 ? (passou / feito) * (1 - f) : agora * (1 - f);
    this.topo = Math.max(this.topo, Math.min(0.995, (antes + agora * f) / Math.max(0.001, soma(this.plano))));
    this.avisar(texto, this.topo, Math.max(1, falta + soma(this.plano.slice(i + 1))));
  }
  medir(etapa: string, unidades: number) { if (this.de === 0) aprender(etapa, (performance.now() - this.inicio) / 1000, unidades); }
}
