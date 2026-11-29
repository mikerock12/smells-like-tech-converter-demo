/**
 * Somente pesos públicos licenciados. Nenhuma entrada de usuário chega a esta rota.
 *
 * O ZIP (321 MiB) mora no R2, em /modelos/, sem custo de saída e com Range e ETag; esta
 * rota só redireciona para lá (auditoria API-01). Fora da Cloudflare (demonstração GPL,
 * testes), segue para a release pública, que tem o mesmo arquivo e o mesmo SHA-256.
 */
const ARQUIVO = "kokoro-82m-v1-fp32.zip";
const RELEASE = `https://github.com/mikerock12/smells-like-tech-converter-demo/releases/download/kokoro-82m-ptbr-v1/${ARQUIVO}`;

type Limitador = { limit(input: { key: string }): Promise<{ success: boolean }> };
type Bucket = { head(chave: string): Promise<unknown | null> };

async function vinculos(): Promise<{ INSTALADORES?: Bucket; KOKORO_LIMITE?: Limitador }> {
  try {
    return ((await import("cloudflare:workers")) as { env: Record<string, unknown> }).env as never;
  } catch {
    return {};
  }
}

export async function GET(request: Request): Promise<Response> {
  const env = await vinculos();
  if (env.KOKORO_LIMITE) {
    const { success } = await env.KOKORO_LIMITE.limit({ key: `kokoro:${request.headers.get("CF-Connecting-IP") ?? "local"}` });
    if (!success) return new Response("Muitos downloads seguidos. Tente de novo em um minuto.", { status: 429, headers: { "Retry-After": "60" } });
  }
  if (env.INSTALADORES && (await env.INSTALADORES.head(`modelos/${ARQUIVO}`))) {
    return new Response(null, { status: 302, headers: { Location: `/modelos/${ARQUIVO}`, "Cache-Control": "public, max-age=3600" } });
  }
  const resposta = await fetch(RELEASE, { redirect: "follow" });
  if (!resposta.ok) return new Response("Modelo temporariamente indisponível. Tente novamente.", { status: 503 });
  return new Response(resposta.body, {
    headers: { "Content-Type": "application/zip", "Cache-Control": "public, max-age=31536000, immutable", "X-Content-Type-Options": "nosniff" },
  });
}