/**
 * JPEG XL: o contrato comum dos perfis de saída e das capacidades por ambiente
 * (SLT_Converter_Plano_Estrutural_Implementacao_JPEG_XL_JXL_v1.0.md, seções 4.2 e 4.3).
 *
 * A libjxl fala em `distance` (0 = sem perdas dos pixels; 1 ≈ visualmente sem perdas; maior =
 * menor arquivo) e `effort` (1 a 9: tempo de codificação). Os motores dos clientes expõem
 * `quality` (0 a 100); `qualidadeDaDistancia` é a inversa de JxlEncoderDistanceFromQuality,
 * a mesma conta da libjxl, para os três clientes chegarem ao mesmo arquivo.
 *
 * Espelhos: Core/Media/JpegXlProfiles.cs (Windows/plugin) e conversao/PerfisJxl.kt (Android),
 * conferidos por jxl-casos.json.
 */

/** Perfis de teste do plano (seção 4.3), não valores comerciais definitivos. */
export const PERFIS_JXL = [
  { id: "qualidade", rotulo: "Pela barra de qualidade", distancia: null, esforco: 7 },
  { id: "sem-perdas", rotulo: "Sem perdas dos pixels", distancia: 0, esforco: 7 },
  { id: "fidelidade", rotulo: "Fidelidade máxima", distancia: 0.5, esforco: 7 },
  { id: "alta", rotulo: "Alta qualidade", distancia: 1, esforco: 7 },
  { id: "compacto", rotulo: "Compacto", distancia: 2, esforco: 7 },
];

/** Profundidades de saída: 8 bits em todo lugar; 16 bits só no motor de alta fidelidade. */
export const PROFUNDIDADES_JXL = [
  { id: "8", rotulo: "8 bits (compatível)", bits: 8 },
  { id: "16", rotulo: "16 bits (alta fidelidade)", bits: 16 },
];

const limitar = (v, a, b) => Math.min(b, Math.max(a, v));
const arredondar = (v) => Math.round(v * 1e4) / 1e4;

/** JxlEncoderDistanceFromQuality (libjxl, encode.cc): quality 0–100 → distance. */
export function distanciaDaQualidade(qualidade) {
  const q = limitar(Number(qualidade) || 0, 0, 100);
  if (q >= 100) return 0;
  if (q >= 30) return arredondar(0.1 + (100 - q) * 0.09);
  return arredondar(53 / 3000 * q * q - 23 / 20 * q + 25);
}

/** A inversa: distance → quality (para os motores que só aceitam quality). */
export function qualidadeDaDistancia(distancia) {
  const d = Math.max(0, Number(distancia) || 0);
  if (d === 0) return 100;
  if (d <= 6.4) return arredondar(limitar(100 - (d - 0.1) / 0.09, 30, 99.9999));
  // Ramo de qualidade abaixo de 30: a parábola da libjxl, resolvida para q.
  const a = 53 / 3000;
  const b = -23 / 20;
  const c = 25 - d;
  const q = (-b - Math.sqrt(Math.max(0, b * b - 4 * a * c))) / (2 * a);
  return arredondar(limitar(q, 0, 30));
}

/**
 * Os parâmetros do codificador para um pedido: { perfil, qualidade, esforco?, bits? } →
 * { distancia, qualidade, esforco, semPerdas, bits }. Sem perdas é distância 0 (e qualidade 100).
 */
export function parametrosJxl(pedido = {}) {
  const perfil = PERFIS_JXL.find((p) => p.id === pedido.perfil) ?? PERFIS_JXL[0];
  const qualidade = limitar(Math.round(Number(pedido.qualidade ?? 90)), 1, 100);
  const distancia = perfil.distancia ?? distanciaDaQualidade(qualidade);
  const esforco = limitar(Math.round(Number(pedido.esforco ?? perfil.esforco)), 1, 9);
  const bits = Number(pedido.bits) === 16 ? 16 : 8;
  return { perfil: perfil.id, distancia, qualidade: qualidadeDaDistancia(distancia), esforco, semPerdas: distancia === 0, bits };
}

/**
 * O que cada ambiente faz de verdade com JXL (seção 4.2). A interface só oferece o que o
 * caminho ativo suporta: exibir não é codificar.
 */
export const CAPACIDADES_JXL = {
  // @jsquash/jxl 1.3: RGBA de 8 bits por ImageData, quadro único.
  navegador: { decodeStatic: true, encodeStatic: true, encodeLosslessPixels: true, preserveAlpha: true, preserveIcc: false, preserveMetadata: false,
    highBitDepth: false, hdr: false, decodeAnimation: false, encodeAnimation: false, reconstructOriginalJpeg: false },
  // Windows e plugin: Magick.NET no caminho comum e libjxl (cjxl/djxl) no de alta fidelidade.
  windows: { decodeStatic: true, encodeStatic: true, encodeLosslessPixels: true, preserveAlpha: true, preserveIcc: true, preserveMetadata: true,
    highBitDepth: true, hdr: true, decodeAnimation: true, encodeAnimation: true, reconstructOriginalJpeg: true },
  // Android: jxl-coder 2.6 (libjxl): Bitmap RGBA_8888 ou RGBA_F16, animação por quadros e JPEG
  // reversível (Convenience.construct / reconstructJPEG).
  android: { decodeStatic: true, encodeStatic: true, encodeLosslessPixels: true, preserveAlpha: true, preserveIcc: false, preserveMetadata: false,
    highBitDepth: true, hdr: true, decodeAnimation: true, encodeAnimation: true, reconstructOriginalJpeg: true },
};

/** O ambiente pode atender este pedido? Devolve o motivo da recusa (para a mensagem) ou null. */
export function recusaJxl(ambiente, pedido = {}) {
  const c = CAPACIDADES_JXL[ambiente];
  if (!c) return "jxl_codec_unavailable";
  if (pedido.bits === 16 && !c.highBitDepth) return "jxl_unsupported_feature";
  if (pedido.reconstruirJpeg && !c.reconstructOriginalJpeg) return "jxl_unsupported_feature";
  if (pedido.animado && !c.encodeAnimation) return "jxl_unsupported_feature";
  return null;
}
