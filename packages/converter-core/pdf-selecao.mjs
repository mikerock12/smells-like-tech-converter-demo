// Seleção de texto sobre a página do PDF, igual nos três clientes (espelhos em
// PdfTextSelection.cs e SelecaoDoPdf.kt, conferidos por pdf-selecao-casos.json).
//
// A página vira uma lista de glifos na ordem de leitura, com a caixa de cada um em
// coordenadas da página normalizadas (0 a 1, origem no canto de cima à esquerda):
//   { t: "a", x, y, w, h }
// A seleção é um intervalo de índices [inicio, fim], inclusivo, em qualquer ordem.

/** Mesma linha: os centros verticais estão a menos de meia altura um do outro. */
export function mesmaLinha(a, b) {
  const altura = Math.max(a.h, b.h, 1e-6);
  return Math.abs(a.y + a.h / 2 - (b.y + b.h / 2)) < altura / 2;
}

/** O que vai entre dois glifos seguidos ao copiar: nada, espaço ou quebra de linha. */
export function separador(anterior, atual) {
  if (!mesmaLinha(anterior, atual)) return "\n";
  if (/\s/u.test(anterior.t) || /\s/u.test(atual.t)) return "";
  const vao = atual.x - (anterior.x + anterior.w);
  return vao > Math.max(anterior.h, atual.h) * 0.25 ? " " : "";
}

/** Texto do intervalo, com os espaços e quebras que a página mostra. */
export function textoDaSelecao(glifos, inicio, fim) {
  if (!glifos.length) return "";
  const a = Math.max(0, Math.min(inicio, fim));
  const b = Math.min(glifos.length - 1, Math.max(inicio, fim));
  let texto = "";
  for (let i = a; i <= b; i += 1) {
    if (i > a) texto += separador(glifos[i - 1], glifos[i]);
    texto += glifos[i].t;
  }
  return texto;
}

/**
 * Glifo sob o ponto (ou o mais perto dele). Escolhe primeiro a linha mais próxima na
 * vertical e, dentro dela, o glifo mais próximo na horizontal. Sem glifos, -1.
 */
export function glifoNoPonto(glifos, x, y) {
  let melhor = -1;
  let melhorLinha = Infinity;
  let melhorColuna = Infinity;
  for (let i = 0; i < glifos.length; i += 1) {
    const g = glifos[i];
    const dy = y < g.y ? g.y - y : y > g.y + g.h ? y - (g.y + g.h) : 0;
    const dx = x < g.x ? g.x - x : x > g.x + g.w ? x - (g.x + g.w) : 0;
    // Arredonda a distância vertical para que glifos da mesma linha empatem nela.
    const linha = Math.round(dy * 1e6);
    if (linha < melhorLinha || (linha === melhorLinha && dx < melhorColuna)) {
      melhor = i;
      melhorLinha = linha;
      melhorColuna = dx;
    }
  }
  return melhor;
}

/** Palavra que contém o glifo: vai até um espaço, um vão ou o fim da linha. */
export function palavraEm(glifos, indice) {
  if (indice < 0 || indice >= glifos.length) return [-1, -1];
  if (/\s/u.test(glifos[indice].t)) return [indice, indice];
  let a = indice;
  while (a > 0 && !/\s/u.test(glifos[a - 1].t) && separador(glifos[a - 1], glifos[a]) === "") a -= 1;
  let b = indice;
  while (b < glifos.length - 1 && !/\s/u.test(glifos[b + 1].t) && separador(glifos[b], glifos[b + 1]) === "") b += 1;
  return [a, b];
}

/**
 * Retângulos para destacar o intervalo: um por linha, do primeiro ao último glifo
 * selecionados nela.
 */
export function retangulosDaSelecao(glifos, inicio, fim) {
  if (!glifos.length) return [];
  const a = Math.max(0, Math.min(inicio, fim));
  const b = Math.min(glifos.length - 1, Math.max(inicio, fim));
  const caixas = [];
  let atual = null;
  for (let i = a; i <= b; i += 1) {
    const g = glifos[i];
    if (atual && mesmaLinha(glifos[i - 1], g)) {
      const direita = Math.max(atual.x + atual.w, g.x + g.w);
      const baixo = Math.max(atual.y + atual.h, g.y + g.h);
      atual.x = Math.min(atual.x, g.x);
      atual.y = Math.min(atual.y, g.y);
      atual.w = direita - atual.x;
      atual.h = baixo - atual.y;
    } else {
      atual = { x: g.x, y: g.y, w: g.w, h: g.h };
      caixas.push(atual);
    }
  }
  return caixas;
}
