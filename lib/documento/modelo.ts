// Tipos do documento do editor (slt.documento v1), sobre o núcleo em JavaScript
// packages/converter-core/documento-editor.mjs, que é a referência das três plataformas.

export type Trecho = {
  texto: string;
  negrito?: boolean;
  italico?: boolean;
  sublinhado?: boolean;
  tachado?: boolean;
  fonte?: string;
  tamanho?: number;
  cor?: string;
  realce?: string;
};
export type Marca = Exclude<keyof Trecho, "texto">;
export type Formato = Partial<Omit<Trecho, "texto">>;
export type Alinhamento = "esquerda" | "centro" | "direita" | "justificado";
export type Lado = "esquerda" | "centro" | "direita";

export type Paragrafo = {
  id: string;
  tipo: "paragrafo";
  estilo: "normal" | "titulo1" | "titulo2" | "titulo3" | "citacao";
  alinhamento: Alinhamento;
  lista: "marcadores" | "numerada" | null;
  nivel: number;
  trechos: Trecho[];
};
export type Imagem = { id: string; tipo: "imagem"; midia: string; largura: number; altura: number; alinhamento: Lado; legenda: string };
export type Tabela = { id: string; tipo: "tabela"; celulas: string[][]; cabecalho: boolean };
export type Forma = {
  id: string; tipo: "forma"; forma: string; largura: number; altura: number;
  preenchimento: string | null; contorno: string; espessura: number; alinhamento: Lado;
};
export type Grafico = {
  id: string; tipo: "grafico"; grafico: "colunas" | "barras" | "linhas" | "pizza"; titulo: string;
  rotulos: string[]; series: { nome: string; valores: number[] }[]; largura: number; altura: number; alinhamento: Lado;
};
export type Quebra = { id: string; tipo: "quebra" };
export type Divisor = { id: string; tipo: "divisor" };
export type Bloco = Paragrafo | Imagem | Tabela | Forma | Grafico | Quebra | Divisor;

export type Documento = {
  formato: "slt.documento";
  versao: number;
  titulo: string;
  pagina: { tamanho: "A4" | "Carta" | "Oficio"; orientacao: "retrato" | "paisagem"; margens: { topo: number; direita: number; baixo: number; esquerda: number } };
  estilo: { fonte: string; tamanho: number; entrelinhas: number };
  cabecalho: { texto: string; alinhamento: Lado };
  rodape: { texto: string; alinhamento: Lado; numeroDePagina: boolean };
  midias: Record<string, { tipo: string; dados: string }>;
  blocos: Bloco[];
};
