/**
 * Retoques de retrato e maquiagem do editor de imagem, sem IA generativa (o "CosmeticEngine" do
 * plano do editor): cada retoque é uma receita paramétrica que vira uma camada nova sobre a foto,
 * com máscara de pincel que começa escondida — a pessoa pinta onde quer o efeito. Tudo continua
 * editável e reversível (opacidade, ajustes, cor, mistura, máscara), e nada depende de detectar
 * rosto, gênero ou tom de pele: quem escolhe é a pessoa.
 *
 * Os três clientes leem esta mesma lista (espelhos em Engine.Image/ImageRetouch.cs e
 * imagem/RetoquesDaImagem.kt), conferidos por imagem-retoques-casos.json.
 */
import { AJUSTES_NEUTROS, LIMITES_DOS_AJUSTES, VERSAO_DO_DOCUMENTO } from "./imagem-documento.mjs";

/**
 * `origem: "copia"` duplica a foto com os ajustes; `origem: "cor"` é uma cor por cima da tela
 * inteira, limitada pela máscara. Os valores são conservadores: a intensidade vem da opacidade.
 */
export const RETOQUES = [
  { id: "pele-natural", rotulo: "Pele natural", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.55,
    ajustes: { desfoque: 6, realces: -0.1 }, dica: "Suaviza manchas e poros grandes e mantém a textura. Pinte sobre a pele, sem olhos, boca e sobrancelhas." },
  { id: "brilho-oleoso", rotulo: "Brilho oleoso", grupo: "rosto", origem: "copia", mistura: "darken", opacidade: 0.7,
    ajustes: { realces: -0.5, brancos: -0.3 }, dica: "Tira o brilho da testa, do nariz e do queixo." },
  { id: "vermelhidao", rotulo: "Vermelhidão", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.7,
    ajustes: { hsl: [{ h: 4, s: -0.35, l: 0.02 }, { h: 0, s: -0.15, l: 0 }, { h: 0, s: 0, l: 0 }, { h: 0, s: 0, l: 0 }, { h: 0, s: 0, l: 0 }, { h: 0, s: 0, l: 0 }, { h: 0, s: 0, l: 0 }, { h: 0, s: -0.2, l: 0 }] },
    dica: "Acalma manchas vermelhas e irritação." },
  { id: "olheiras", rotulo: "Olheiras", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.6,
    ajustes: { exposicao: 0.35, sombras: 0.35, saturacao: 0.85 }, dica: "Clareia a sombra debaixo dos olhos sem apagar o contorno." },
  { id: "rugas", rotulo: "Linhas finas", grupo: "rosto", origem: "copia", mistura: "lighten", opacidade: 0.5,
    ajustes: { desfoque: 3, exposicao: 0.1 }, dica: "Atenua linhas finas e marcas de expressão. Use pouco: rugas fazem parte do rosto." },
  { id: "olhos", rotulo: "Olhos", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.7,
    ajustes: { exposicao: 0.25, nitidez: 0.6, vibrance: 0.25 }, dica: "Clareia e dá nitidez à íris e aos cílios." },
  { id: "dentes", rotulo: "Dentes", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.8,
    ajustes: { saturacao: 0.55, exposicao: 0.2, temperatura: -0.1 }, dica: "Tira o amarelado sem chegar ao branco puro." },
  { id: "cabelo", rotulo: "Brilho do cabelo", grupo: "rosto", origem: "copia", mistura: "normal", opacidade: 0.6,
    ajustes: { contraste: 1.2, realces: 0.2, nitidez: 0.4 }, dica: "Dá brilho e definição aos fios." },
  { id: "base", rotulo: "Base", grupo: "maquiagem", origem: "copia", mistura: "normal", opacidade: 0.5,
    ajustes: { desfoque: 4, saturacao: 0.95 }, dica: "Uniformiza a pele como uma base leve." },
  { id: "batom", rotulo: "Batom", grupo: "maquiagem", origem: "cor", cor: "#a3243b", mistura: "color", opacidade: 0.55, dica: "Pinte só os lábios." },
  { id: "blush", rotulo: "Blush", grupo: "maquiagem", origem: "cor", cor: "#e2777a", mistura: "soft-light", opacidade: 0.45, dica: "Pinte as maçãs do rosto, com o pincel macio." },
  { id: "sombra", rotulo: "Sombra dos olhos", grupo: "maquiagem", origem: "cor", cor: "#7b5a9e", mistura: "multiply", opacidade: 0.35, dica: "Pinte a pálpebra móvel." },
  { id: "delineador", rotulo: "Delineador", grupo: "maquiagem", origem: "cor", cor: "#1b1b1f", mistura: "multiply", opacidade: 0.8, dica: "Pincel fino e duro, rente aos cílios." },
  { id: "rimel", rotulo: "Cílios", grupo: "maquiagem", origem: "cor", cor: "#141416", mistura: "multiply", opacidade: 0.6, dica: "Pinte por cima dos cílios." },
  { id: "sobrancelha", rotulo: "Sobrancelhas", grupo: "maquiagem", origem: "cor", cor: "#4a3426", mistura: "multiply", opacidade: 0.4, dica: "Preenche as falhas das sobrancelhas." },
  { id: "contorno", rotulo: "Contorno", grupo: "maquiagem", origem: "cor", cor: "#7b5a47", mistura: "multiply", opacidade: 0.3, dica: "Abaixo das maçãs do rosto e nas laterais do nariz." },
  { id: "iluminador", rotulo: "Iluminador", grupo: "maquiagem", origem: "cor", cor: "#fff0d8", mistura: "screen", opacidade: 0.35, dica: "No alto das maçãs do rosto, no nariz e no arco do cupido." },
];

/** Os conjuntos de maquiagem: cada um põe os retoques da lista com a cor e a opacidade dele. */
export const MAQUIAGENS = [
  { id: "natural", rotulo: "Natural", itens: [{ id: "base", opacidade: 0.4 }, { id: "blush", cor: "#e59a8f", opacidade: 0.3 }, { id: "batom", cor: "#c26a6a", opacidade: 0.35 }] },
  { id: "diurna", rotulo: "Leve / diurna", itens: [{ id: "base", opacidade: 0.45 }, { id: "blush", cor: "#e98a86", opacidade: 0.4 }, { id: "rimel", opacidade: 0.5 }, { id: "batom", cor: "#c9566a", opacidade: 0.45 }] },
  { id: "noite", rotulo: "Noite", itens: [{ id: "base", opacidade: 0.5 }, { id: "sombra", cor: "#4b3a5c", opacidade: 0.45 }, { id: "delineador", opacidade: 0.85 }, { id: "rimel", opacidade: 0.7 }, { id: "contorno", opacidade: 0.35 }, { id: "batom", cor: "#7d1730", opacidade: 0.6 }] },
  { id: "glamour", rotulo: "Glamour", itens: [{ id: "base", opacidade: 0.55 }, { id: "sombra", cor: "#8a6a3c", opacidade: 0.4 }, { id: "delineador", opacidade: 0.9 }, { id: "rimel", opacidade: 0.75 }, { id: "iluminador", opacidade: 0.45 }, { id: "contorno", opacidade: 0.35 }, { id: "batom", cor: "#b01f3c", opacidade: 0.6 }] },
  { id: "anos-90", rotulo: "Vintage / anos 90", itens: [{ id: "base", opacidade: 0.45 }, { id: "sombra", cor: "#8c6b5a", opacidade: 0.35 }, { id: "contorno", cor: "#6e4c3d", opacidade: 0.4 }, { id: "batom", cor: "#8a4b44", opacidade: 0.55 }, { id: "sobrancelha", opacidade: 0.45 }] },
  { id: "editorial", rotulo: "Editorial", itens: [{ id: "base", opacidade: 0.5 }, { id: "sombra", cor: "#2f6f8f", opacidade: 0.45 }, { id: "delineador", opacidade: 0.9 }, { id: "iluminador", opacidade: 0.5 }, { id: "batom", cor: "#d14b2f", opacidade: 0.5 }] },
  { id: "festa", rotulo: "Festa", itens: [{ id: "base", opacidade: 0.5 }, { id: "sombra", cor: "#b23a8a", opacidade: 0.45 }, { id: "delineador", opacidade: 0.85 }, { id: "rimel", opacidade: 0.75 }, { id: "iluminador", cor: "#ffe6f0", opacidade: 0.5 }, { id: "blush", cor: "#e0607e", opacidade: 0.45 }, { id: "batom", cor: "#c0186b", opacidade: 0.6 }] },
];

const POR_ID = new Map(RETOQUES.map((r) => [r.id, r]));
const MULTIPLICAM = new Set(["contraste", "saturacao", "gama"]);

/**
 * Os ajustes da cópia: os da foto com os do retoque por cima. Contraste, saturação e gama se
 * multiplicam; os outros números se somam (sempre dentro dos limites); o HSL do retoque vale
 * no lugar do da foto, se houver.
 */
export function somarAjustes(daFoto, doRetoque) {
  const saida = { ...AJUSTES_NEUTROS, ...structuredClone(daFoto) };
  for (const [k, v] of Object.entries(doRetoque ?? {})) {
    if (k === "hsl" || k === "curvas") { saida[k] = structuredClone(v); continue; }
    const [min, max] = LIMITES_DOS_AJUSTES[k];
    const r = MULTIPLICAM.has(k) ? saida[k] * v : saida[k] + v;
    saida[k] = Math.round(Math.min(max, Math.max(min, r)) * 1e6) / 1e6;
  }
  return saida;
}

/**
 * A camada nova do retoque sobre a foto `base` (uma camada do documento). A máscara de pincel
 * começa invertida e sem pinceladas: a camada fica escondida até a pessoa pintar.
 */
export function camadaDoRetoque(id, base, canvas, novoId, troca = {}) {
  const r = POR_ID.get(id);
  if (!r) throw new Error(`Retoque desconhecido: ${id}.`);
  if (!base || base.tipo !== "foto") throw new Error("Os retoques partem de uma camada de foto.");
  const cor = troca.cor ?? r.cor;
  const opacidade = troca.opacidade ?? r.opacidade;
  const comum = { id: novoId, nome: r.rotulo, visivel: true, bloqueada: false, opacidade, mistura: r.mistura, perspectiva: null,
    mascara: { tipo: "pincel", invertida: true, tracos: [] } };
  if (r.origem === "copia") {
    return { ...structuredClone(base), ...comum, recorte: false, ajustes: somarAjustes(base.ajustes, r.ajustes),
      perspectiva: base.perspectiva ? [...base.perspectiva] : null };
  }
  return {
    // Sem recorte: a máscara já limita a cor ao que foi pintado (a base de um recorte seria a
    // cópia logo abaixo, que também começa escondida).
    ...comum, tipo: "forma", recorte: false, x: 0, y: 0, escala: 1, angulo: 0, cor: "#ffffff", ajustes: { ...AJUSTES_NEUTROS },
    forma: { tipo: "retangulo", largura: canvas.width, altura: canvas.height, preenchimento: cor, traco: null, raio: 0, pontos: null },
  };
}

/** As camadas de um conjunto de maquiagem, na ordem de aplicação (de baixo para cima). */
export function camadasDaMaquiagem(idDoConjunto, base, canvas, novosIds) {
  const conjunto = MAQUIAGENS.find((m) => m.id === idDoConjunto);
  if (!conjunto) throw new Error(`Maquiagem desconhecida: ${idDoConjunto}.`);
  return conjunto.itens.map((item, i) => {
    const c = camadaDoRetoque(item.id, base, canvas, novosIds[i], item);
    return { ...c, nome: `${conjunto.rotulo}: ${c.nome}` };
  });
}

/**
 * O pincel numa máscara invertida pinta ao contrário. A interface pergunta "revelar" ou
 * "esconder" o efeito; esta é a pincelada que faz isso na máscara.
 */
export const apagarNaMascara = (esconder, invertida) => esconder !== invertida;

export { VERSAO_DO_DOCUMENTO };
