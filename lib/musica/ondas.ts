import { Misturador, type FonteDeAudio } from "@/packages/converter-core/musica-mixer.mjs";
import { chaveDaFonteDoClipe } from "@/packages/converter-core/musica-transformacao.mjs";
import type { Faixa, ProjetoMusical } from "@/packages/converter-core/musica.mjs";

/** Quadros da linha do tempo por coluna da onda de cada faixa. */
export const QUADROS_POR_ONDA = 1024;

/** O que muda a onda de uma faixa (nome, cor, solo, gravar e monitorar não mudam). */
export function assinaturaDaOnda(projeto: ProjetoMusical, faixa: Faixa, prontas: Set<string>, carregadas: Set<string>): string {
  const resto: Record<string, unknown> = { ...faixa };
  for (const chave of ["nome", "cor", "gravar", "monitorar", "solo", "mudo", "oculta"]) delete resto[chave];
  const barramento = projeto.barramentos.find((b) => b.id === faixa.saida) ?? null;
  const chaves = faixa.clipes.map((c) => chaveDaFonteDoClipe(c)).filter((k) => prontas.has(k));
  return JSON.stringify([resto, barramento, chaves, faixa.clipes.map((c) => carregadas.has(c.midia)), projeto.taxa]);
}

/**
 * A onda da faixa como ela soa: depois do ganho dos clipes, do volume, do pan e dos efeitos.
 * Mínimo e máximo por coluna, o canal mais alto conta. Cede a vez ao navegador a cada pedaço,
 * para a página não travar; devolve null se [cancelado] ficar verdadeiro no meio.
 */
export async function calcularOndaDaFaixa(projeto: ProjetoMusical, faixa: Faixa, fontes: Map<string, FonteDeAudio>, cancelado: () => boolean): Promise<Float32Array | null> {
  if (faixa.clipes.length === 0) return null;
  const fim = Math.max(...faixa.clipes.map((c) => c.inicio + c.duracao));
  const colunas = Math.ceil(fim / QUADROS_POR_ONDA);
  if (colunas <= 0 || colunas > 4_000_000) return null;
  const misturador = new Misturador(projeto.taxa);
  for (const [id, fonte] of fontes) misturador.definirFonte(id, fonte);
  misturador.definirProjeto(projeto);
  const bloco = QUADROS_POR_ONDA * 4;
  const e = new Float32Array(bloco);
  const d = new Float32Array(bloco);
  const onda = new Float32Array(colunas * 2);
  let fatia = performance.now();
  for (let coluna = 0; coluna < colunas; coluna += 4) {
    if (performance.now() - fatia > 12) {
      await new Promise((r) => setTimeout(r, 0));
      if (cancelado()) return null;
      fatia = performance.now();
    }
    misturador.processar(coluna * QUADROS_POR_ONDA, bloco, e, d, { somente: faixa.id, semMaster: true });
    for (let k = 0; k < 4 && coluna + k < colunas; k += 1) {
      let min = 0;
      let max = 0;
      for (let i = k * QUADROS_POR_ONDA; i < (k + 1) * QUADROS_POR_ONDA; i += 1) {
        const a = e[i];
        const b = d[i];
        if (a < min) min = a;
        if (a > max) max = a;
        if (b < min) min = b;
        if (b > max) max = b;
      }
      onda[(coluna + k) * 2] = min;
      onda[(coluna + k) * 2 + 1] = max;
    }
  }
  return cancelado() ? null : onda;
}
