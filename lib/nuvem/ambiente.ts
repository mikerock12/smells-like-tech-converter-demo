/** Vínculos comerciais indisponíveis no demo público. */
export async function ambiente(): Promise<{
  TURNSTILE_SITE_KEY?: string;
  INSTALADORES?: { head(chave: string): Promise<unknown | null> };
}> {
  return {};
}
