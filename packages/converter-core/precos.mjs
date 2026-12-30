/**
 * Planos, limites e preços — a única fonte da verdade.
 *
 * A página de preços, o checkout, a emissão de licenças e os limites aplicados na
 * oficina leem daqui. Mudar um preço é mudar uma linha; o resto acompanha.
 *
 * O raciocínio de cada número está em docs/precos.md. Em resumo: o processamento
 * acontece na máquina de quem usa, então o custo marginal é quase zero. Isso permite um
 * plano grátis generoso de verdade — sem marca d'água e sem cadastro — e cobrar pelo
 * que economiza tempo de quem trabalha com mídia: lote sem limite, as ferramentas de
 * voz, presets e o aplicativo completo.
 */

function deepFreeze(value) {
  if (!value || typeof value !== "object" || Object.isFrozen(value)) return value;
  for (const child of Object.values(value)) deepFreeze(child);
  return Object.freeze(value);
}

export const MOEDA = "BRL";

/** Preço em centavos, para nunca somar ponto flutuante. */
export const PLANOS = deepFreeze({
  gratis: {
    id: "gratis",
    nome: "Grátis",
    chamada: "Para quem precisa converter um arquivo agora",
    descricao:
      "Todas as conversões que rodam no navegador, sem cadastro e sem marca d'água. Com limites de volume, não de qualidade.",
    centavos: 0,
    site: true,
    app: false,
    android: false,
    cor: "neutra",
  },
  pro: {
    id: "pro",
    nome: "Pro",
    chamada: "Para quem trabalha com mídia todo dia",
    descricao:
      "Sem limites de lote, de duração ou de páginas, com as ferramentas de voz (transcrição, legenda, narração e OCR sem contador) e o estúdio sem limite de exportações. No site e no plugin.",
    centavos: 1999,
    site: true,
    app: false,
    android: false,
    cor: "laranja",
  },
  app: {
    id: "app",
    nome: "Aplicativo para Windows",
    chamada: "Licença vitalícia: pague uma vez, use para sempre",
    descricao:
      "O programa completo, com janela, fila com histórico, lote a partir de pastas e ajuste fino de cada motor. Funciona sem internet e sem o site.",
    centavos: 24900,
    site: false,
    app: true,
    android: false,
    cor: "ambar",
  },
  android: {
    id: "android",
    nome: "Aplicativo para Android",
    chamada: "O conversor completo no celular, mensal ou vitalício",
    descricao:
      "Imagem, vídeo, áudio, PDF, OCR e narração no próprio celular, sem site e sem internet. O plugin é só para Windows: no celular, é este app que faz tudo.",
    centavos: 24900,
    site: false,
    app: false,
    android: true,
    cor: "ambar",
  },
  completo: {
    id: "completo",
    nome: "Tudo, para sempre",
    chamada: "Aplicativos para Windows e Android vitalícios + 1 ano de Pro no site e no plugin",
    descricao:
      "Os dois aplicativos para sempre, sem mensalidade, e o Pro do site e do plugin por 1 ano incluído. Para quem já sabe que vai usar por anos.",
    centavos: 34900,
    site: true,
    app: true,
    android: true,
    cor: "amarela",
  },
});

/**
 * O que se compra. Cada produto vira uma licença com o plano indicado e o prazo em
 * dias (nulo = vitalício). Os ids são os `external_reference` do Mercado Pago.
 */
export const PRODUTOS = deepFreeze([
  {
    id: "unificado-mensal", plano: "completo", titulo: "Converter · 31 dias", centavos: 1999, dias: 31,
    periodo: "por 31 dias", nota: "Windows, Android, site e plugin Pro por 31 dias, sem renovação automática.",
  },
  {
    id: "unificado-anual", plano: "completo", titulo: "Converter · 366 dias", centavos: 14900, dias: 366,
    periodo: "por 366 dias", nota: "Windows, Android, site e plugin Pro por 366 dias, sem renovação automática.",
  },
  {
    id: "pro-mensal",
    plano: "pro",
    titulo: "Pro · 31 dias",
    centavos: 1999,
    dias: 31,
    periodo: "por 31 dias",
    nota: "31 dias por pagamento, sem renovação automática: não há assinatura para cancelar.",
  },
  {
    id: "pro-anual",
    plano: "pro",
    titulo: "Pro · anual",
    centavos: 14900,
    dias: 366,
    periodo: "por ano",
    nota: "366 dias por pagamento, sem renovação automática. Sai por cerca de R$ 12,42 a cada 31 dias: uns quatro meses e meio de graça em relação a 12 pagamentos de 31 dias.",
  },
  {
    id: "app-vitalicio",
    plano: "app",
    titulo: "Aplicativo para Windows · licença vitalícia",
    centavos: 24900,
    dias: null,
    periodo: "pagamento único",
    nota: "Vale em até 3 computadores seus. Todas as atualizações incluídas.",
  },
  {
    id: "app-mensal",
    plano: "app",
    titulo: "Aplicativo para Windows · 31 dias",
    centavos: 1999,
    dias: 31,
    periodo: "por 31 dias",
    nota: "31 dias por pagamento, sem renovação automática. A vitalícia custa menos que 13 pagamentos de 31 dias: se paga em pouco mais de um ano.",
  },
  {
    id: "android-mensal",
    plano: "android",
    titulo: "Aplicativo para Android · mensal",
    // O mesmo da assinatura da Google Play, que arredonda o real para ",99".
    centavos: 1999,
    dias: 31,
    periodo: "por mês",
    nota: "Pelo site, 31 dias por pagamento, sem renovação automática. Pela Google Play, assinatura mensal de R$ 19,99 que renova automaticamente pela Google Play; cancele quando quiser na Play.",
  },
  {
    id: "android-vitalicio",
    plano: "android",
    titulo: "Aplicativo para Android · licença vitalícia",
    centavos: 24900,
    dias: null,
    periodo: "pagamento único",
    nota: "Pagamento único. Vale nos celulares com a mesma conta Google. Todas as atualizações incluídas.",
  },
  {
    id: "completo-vitalicio",
    plano: "completo",
    titulo: "Tudo, para sempre",
    centavos: 34900,
    dias: null,
    periodo: "pagamento único",
    nota: "Aplicativos para Windows e Android vitalícios e 1 ano de Pro no site e no plugin. Até 3 ativações somando Windows, site e plugin; o Android vale nos celulares da mesma conta Google e não entra nessa conta.",
  },
]);

export const PRODUTOS_POR_ID = deepFreeze(Object.fromEntries(PRODUTOS.map((produto) => [produto.id, produto])));

export function produto(id) {
  return Object.hasOwn(PRODUTOS_POR_ID, id) ? PRODUTOS_POR_ID[id] : null;
}

/** Quantos computadores uma licença vitalícia do aplicativo pode ativar. */
export const MAQUINAS_POR_LICENCA = 3;

/** Dias de teste do aplicativo antes de pedir a licença. */
export const DIAS_DE_TESTE_DO_APP = 7;

/**
 * Limites do plano grátis. `null` no Pro significa sem limite.
 *
 * São limites de volume e de conveniência, nunca de qualidade: o grátis não tem marca
 * d'água, não reduz resolução e não guarda arquivo nenhum. Os contadores "por dia" são
 * do próprio navegador de quem usa (zeram à meia-noite local).
 */
export const LIMITES = deepFreeze({
  gratis: {
    lote: 5,
    video: 10,
    pdf: 50,
    pesado: 5,
    transcricao: 3,
    narracao: 1500,
    ocr: 5,
    /** Estúdio: exportações por dia e duração do projeto, em segundos. */
    estudio: 3,
    estudioDuracao: 60,
    /** Criação musical: projetos novos por semana (seg–dom, horário de Brasília). Reabrir não conta. */
    musica: 1,
    /** Separação de faixas (ferramenta avulsa e dentro do projeto musical): por dia e segundos por música. */
    separacao: 2,
    separacaoDuracao: 60,
    /** Estúdio de imagem: exportações por dia, contador próprio (antes dividia com o estúdio de vídeo). */
    editor: 3,
  },
  pro: {
    lote: null,
    video: null,
    pdf: null,
    pesado: null,
    transcricao: null,
    narracao: null,
    ocr: null,
    estudio: null,
    estudioDuracao: null,
    musica: null,
    separacao: null,
    separacaoDuracao: null,
    editor: null,
  },
});

/** Como cada limite aparece para a pessoa. */
export const ROTULOS_DOS_LIMITES = deepFreeze({
  lote: { titulo: "Arquivos por vez", unidade: "arquivos", periodo: null },
  video: { titulo: "Vídeo no navegador", unidade: "minutos por arquivo", periodo: null },
  pdf: { titulo: "Páginas de PDF", unidade: "páginas por arquivo", periodo: null },
  pesado: { titulo: "Conversões pelo plugin", unidade: "por dia", periodo: "dia" },
  transcricao: { titulo: "Transcrição", unidade: "minutos por dia", periodo: "dia" },
  narracao: { titulo: "Narração", unidade: "caracteres por dia", periodo: "dia" },
  ocr: { titulo: "Reconhecimento de texto", unidade: "páginas por dia", periodo: "dia" },
  estudio: { titulo: "Exportações do estúdio", unidade: "por dia", periodo: "dia" },
  estudioDuracao: { titulo: "Duração do projeto no estúdio", unidade: "segundos por projeto", periodo: null },
  musica: { titulo: "Criação musical", unidade: "projeto novo por semana", periodo: "semana" },
  separacao: { titulo: "Separação de faixas", unidade: "por dia", periodo: "dia" },
  separacaoDuracao: { titulo: "Duração da música na separação", unidade: "segundos por música", periodo: null },
  editor: { titulo: "Exportações do estúdio de imagem", unidade: "por dia", periodo: "dia" },
});

/** Quadro comparativo da página de preços, na ordem em que aparece. */
export const COMPARATIVO = deepFreeze([
  { item: "Conversões no navegador (imagem, áudio, vídeo, PDF)", gratis: "Ilimitadas", pro: "Ilimitadas" },
  { item: "Marca d'água", gratis: "Nunca", pro: "Nunca" },
  { item: "Cadastro para usar", gratis: "Não", pro: "Não (só a chave)" },
  { item: "Arquivos por vez", gratis: "5", pro: "Sem limite" },
  { item: "Vídeo no navegador", gratis: "Até 10 min por arquivo", pro: "Sem limite" },
  { item: "PDF", gratis: "Até 50 páginas por arquivo", pro: "Sem limite" },
  { item: "Conversões pesadas pelo plugin", gratis: "5 por dia", pro: "Sem limite" },
  { item: "Transcrição e legenda (Whisper local)", gratis: "3 minutos por dia, para testar", pro: "Sem limite" },
  { item: "Narração (texto → voz)", gratis: "1.500 caracteres por dia", pro: "Sem limite" },
  { item: "Foto e PDF escaneado → texto (OCR)", gratis: "5 páginas por dia", pro: "Sem limite" },
  { item: "Estúdio de Vídeo: exportações", gratis: "3 por dia", pro: "Sem limite" },
  { item: "Estúdio de Imagem: exportações", gratis: "3 por dia (contador separado do Estúdio de Vídeo)", pro: "Sem limite" },
  { item: "Estúdio de Vídeo: duração do projeto", gratis: "Até 1 min (Stories, Status, Reels curtos)", pro: "Sem limite" },
  { item: "Estúdio de Vídeo: remoção de fundo", gratis: "Fotos, stickers e GIFs", pro: "Também em vídeo, quadro a quadro" },
  { item: "Estúdio Musical: gravação multipista e mixer", gratis: "1 projeto novo por semana (reabrir e exportar à vontade; a exportação musical não entra no contador do Estúdio de Vídeo)", pro: "Sem limite" },
  { item: "Separação de faixas por IA (ferramenta e projeto musical)", gratis: "2 por dia, músicas de até 60 s", pro: "Sem limite" },
  { item: "PDF → Word editável", gratis: "—", pro: "Incluído" },
  { item: "Presets salvos e fila prioritária", gratis: "—", pro: "Incluído" },
  { item: "Suporte", gratis: "Comunidade", pro: "E-mail em até 1 dia útil" },
]);

/** "R$ 19,99". */
export function formatarReais(centavos) {
  const valor = Number(centavos) || 0;
  const inteiro = Math.floor(valor / 100);
  const resto = String(valor % 100).padStart(2, "0");
  return `R$ ${inteiro.toLocaleString("pt-BR")},${resto}`;
}

/** "19,99" sem o símbolo, para o Mercado Pago (que quer número, não texto). */
export function emReais(centavos) {
  return Math.round(Number(centavos) || 0) / 100;
}

/** Quanto o anual economiza sobre doze mensais, em porcentagem inteira. */
export function economiaDoAnual() {
  const mensal = produto("pro-mensal").centavos * 12;
  const anual = produto("pro-anual").centavos;
  return Math.round(((mensal - anual) / mensal) * 100);
}

/** Um plano de licença libera o site (e o plugin) e/ou o aplicativo. */
export function alcanceDoPlano(plano) {
  const definicao = PLANOS[plano];
  return definicao ? { site: definicao.site, app: definicao.app, android: definicao.android } : { site: false, app: false, android: false };
}

/**
 * O plano efetivo de quem está usando o site: "pro" quando existe licença válida com
 * alcance no site; "gratis" caso contrário. É a única regra que a oficina consulta.
 */
export function planoDoSite(licenca, agora = Date.now()) {
  if (!licenca) return "gratis";
  if (!alcanceDoPlano(licenca.plano).site) return "gratis";
  if (licenca.expira && Date.parse(licenca.expira) < agora) return "gratis";
  const ate = proDoPacoteAte(licenca);
  if (ate && Date.parse(ate) < agora) return "gratis";
  return "pro";
}

/**
 * O Pro é Pro, vitalício é vitalício (decisão do titular em 17/12/2026). As chaves do
 * "Tudo, para sempre" emitidas a partir desta data levam os dois aplicativos para sempre e o
 * Pro do site e do plugin por 366 dias, contados da emissão. As chaves anteriores mantêm o Pro
 * sem vencimento, como foram vendidas. A carga assinada não muda: a regra lê a data de emissão,
 * e os aplicativos já instalados continuam aceitando as chaves novas.
 */
export const PRO_DO_PACOTE_POR_UM_ANO_DESDE = "2026-12-18T00:00:00.000Z";
export const DIAS_DE_PRO_NO_PACOTE = 366;

/** Até quando o Pro de uma chave do pacote vale (ISO), ou nulo quando não vence. */
export function proDoPacoteAte(licenca) {
  if (!licenca || licenca.plano !== "completo") return null;
  const emitida = Date.parse(licenca.emitida ?? "");
  if (!Number.isFinite(emitida) || emitida < Date.parse(PRO_DO_PACOTE_POR_UM_ANO_DESDE)) return null;
  return new Date(emitida + DIAS_DE_PRO_NO_PACOTE * 24 * 60 * 60 * 1000).toISOString();
}

/** Limite de um contador para o plano: número ou null (sem limite). */
export function limite(plano, contador) {
  const tabela = LIMITES[plano === "pro" ? "pro" : "gratis"];
  return tabela ? (tabela[contador] ?? null) : null;
}

/** Uma ferramenta Pro só abre com plano Pro; as grátis abrem para todos. */
export function ferramentaLiberada(ferramenta, plano) {
  return ferramenta.plano === "gratis" || plano === "pro";
}
