// Enquadramento e zoom das imagens no SLT Player (web, Windows e Android usam as mesmas contas).
// Espelhos: desktop/src/SmellsLikeTech.Converter.Core/Player/PlayerImageZoom.cs e
// android/.../player/ZoomDaImagem.kt. Casos em player-zoom-casos.json (node scripts/player-zoom-casos.mjs).

export const ZOOM_MINIMO = 0.05;
export const ZOOM_MAXIMO = 16;
/** Cada passo da roda do mouse (120 unidades no Windows, uma linha no navegador) multiplica o zoom por isto. */
export const PASSO_DA_RODA = 1.15;

/**
 * Escala que faz a imagem caber inteira na caixa, já considerando o giro de 90° ou 270°
 * (quando largura e altura trocam de lugar). Sem `ampliar`, imagem menor que a caixa fica em 100%.
 */
export function escalaDeEncaixe(caixaLargura, caixaAltura, imagemLargura, imagemAltura, rotacao = 0, ampliar = false) {
  if (!(caixaLargura > 0 && caixaAltura > 0 && imagemLargura > 0 && imagemAltura > 0)) return 1;
  const girada = Math.abs(Math.round(rotacao)) % 180 === 90;
  const largura = girada ? imagemAltura : imagemLargura;
  const altura = girada ? imagemLargura : imagemAltura;
  const escala = Math.min(caixaLargura / largura, caixaAltura / altura);
  return ampliar ? escala : Math.min(1, escala);
}

/** Fator de zoom de um giro da roda: passos positivos aproximam, negativos afastam (até 5 passos por evento). */
export function fatorDaRoda(passos) {
  if (!Number.isFinite(passos) || passos === 0) return 1;
  return PASSO_DA_RODA ** Math.max(-5, Math.min(5, passos));
}

/**
 * Zoom em torno de um ponto (o cursor ou o centro da pinça), sem que o ponto saia de baixo do dedo.
 * `pan` e `ponto` são medidos a partir do centro da área da imagem, em pixels de tela; o zoom vale
 * sobre o tamanho em que a imagem cabe inteira (1 = inteira).
 */
export function zoomNoPonto(zoom, panX, panY, pontoX, pontoY, fator, minimo = ZOOM_MINIMO, maximo = ZOOM_MAXIMO) {
  const novo = Math.max(minimo, Math.min(maximo, zoom * fator));
  const razao = novo / zoom;
  if (novo <= 1) return { zoom: novo, panX: 0, panY: 0 };
  return { zoom: novo, panX: pontoX - (pontoX - panX) * razao, panY: pontoY - (pontoY - panY) * razao };
}
