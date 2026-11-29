/** O mínimo do módulo da Cloudflare para o tsc da demonstração (sem banco nem segredos). */
declare module "cloudflare:workers" {
  export const env: Record<string, unknown>;
}
