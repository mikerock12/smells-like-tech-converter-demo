/**
 * Somente pesos públicos licenciados. Nenhuma entrada de usuário chega a esta rota.
 *
 * O ZIP (321 MiB) mora no R2, em /modelos/, sem custo de saída e com Range e ETag; esta
 * rota só redireciona para lá (auditoria API-01). Fora da Cloudflare (demonstração GPL,
 * testes), segue para a release pública, que tem o mesmo arquivo e o mesmo SHA-256.
 */
const ARQUIVO = "kokoro-82m-v1-fp32.zip";
const RELEASE = `https://github.com/mikerock12/smells-like-tech-converter-demo/releases/download/kokoro-82m-ptbr-v1/${ARQUIVO}`;

import { ambiente } from "@/lib/nuvem/ambiente";

export async function GET(): Promise<Response> {
  const { INSTALADORES } = await ambiente();
  const caminho = `modelos/${ARQUIVO}`;
  const destino = INSTALADORES && (await INSTALADORES.head(caminho)) ? `/${caminho}` : RELEASE;
  return new Response(null, { status: 302, headers: { Location: destino, "Cache-Control": "no-store" } });
}
