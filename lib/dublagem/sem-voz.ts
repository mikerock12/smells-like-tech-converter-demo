import type { Fala } from "./regras";

/**
 * As falas que nenhuma voz conseguiu dizer e as frases que ficaram sem tradução: nelas a voz original permanece.
 * Uma parte sem palavras não conta quando as outras partes da mesma frase já dizem a tradução.
 */
export function semVoz(falas: Fala[], textos: (string | null)[], tomadas: number[]): number[] {
  const frase = (f: Fala) => (f.frase ?? [f.inicio, f.fim]).join();
  const ditas = new Set(falas.filter((_, i) => textos[i]?.trim()).map(frase));
  return falas.flatMap((f, i) => (!(tomadas[i] > 0) && (textos[i]?.trim() || !ditas.has(frase(f))) ? [i] : []));
}
