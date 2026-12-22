import type { ArquivoAberto } from "./editor";

/**
 * O arquivo que o SLT Player manda ao editor de documentos, na mesma aba. Fica só na memória
 * da página (nunca em URL nem no armazenamento) e é lido uma vez.
 */
let pendente: { arquivo: ArquivoAberto; quando: number } | undefined;

export function entregarAoEditor(arquivo: ArquivoAberto) {
  pendente = { arquivo, quando: Date.now() };
}

export function pegarDoPlayer(): ArquivoAberto | undefined {
  const atual = pendente;
  pendente = undefined;
  return atual && Date.now() - atual.quando < 60_000 ? atual.arquivo : undefined;
}
