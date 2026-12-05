import legado from "./musica-catalogo/roformer-legado.json" with { type: "json" };
import rockPrecision from "./musica-catalogo/roformer-rock-precision.json" with { type: "json" };

export const PERFIL_ROCK_PRECISION = "rock-precision-v1";
export const PERFIL_ROCK_PRECISION_ULTRA = "rock-precision-ultra-v1";

const pais = ["vozes", "bateria", "baixo", "guitarra", "piano"];
const vozes = ["voz_principal", "backing_vocal"];
const evidencia = ["kick", "snare", "hh", "toms"];
const rotulos = { vozes: "Voz", bateria: "Bateria", baixo: "Baixo", guitarra: "Guitarra", piano: "Piano",
  voz_principal: "Voz principal", backing_vocal: "Backing vocal", outros: "Outros (resíduo)" };
const hash = /^[a-f\d]{64}$/;
const id = /^[a-z\d][a-z\d_-]{0,79}$/;
const upstream = ["vocal", "drums", "bass", "guitar", "piano", "lead-vocal", "back-vocal"];

export function validarManifestoRoFormer(m) {
  const erro = () => { throw new Error("Manifesto RoFormer inválido ou incompatível."); };
  if (m?.schemaVersion !== 1 || !["6", PERFIL_ROCK_PRECISION].includes(m.profile) || m.architecture !== "bs-roformer" ||
      !["experimental", "laboratorio", "homologado"].includes(m.status) || !hash.test(m.sourceCheckpointSha256) ||
      !hash.test(m.sourceConfigSha256) || m.license?.code !== "MIT" || m.license?.weights !== "MIT" ||
      m.license?.evidence !== "https://github.com/ZFTurbo/Music-Source-Separation-Training/issues/245" ||
      m.sampleRate !== 44100 || m.channels !== 2 || m.dtype !== "float32") erro();
  const s = m.stft;
  if (s?.fft !== 2048 || s.hop !== 512 || !Number.isInteger(s.windowSamples) || s.windowSamples < 44100 ||
      s.windowSamples > 882000 || s.windowSamples % 2 || s.overlap !== 0.5 || !s.center || s.padding !== "reflect" ||
      s.window !== "hann-periodic" || s.normalized !== false || s.layout !== "bin-channel-complex" || s.zeroDc !== true) erro();
  const rock = m.profile === PERFIL_ROCK_PRECISION;
  const ordem = rock ? [...pais, ...vozes] : pais;
  if (!Array.isArray(m.heads) || m.heads.length < ordem.length || m.heads.length > ordem.length + (rock ? 4 : 0)) erro();
  const ids = new Set();
  for (const [i, h] of m.heads.entries()) {
    const papel = i < 5 ? "parent" : i < 7 ? "voice-evidence" : "drum-evidence";
    if (h?.index !== i || ids.has(h.id) || h.role !== papel || (i < ordem.length
      ? h.id !== ordem[i] || h.upstream !== upstream[i] : !evidencia.includes(h.id) || h.upstream !== h.id)) erro();
    ids.add(h.id);
  }
  const quadros = Math.floor(s.windowSamples / s.hop) + 1;
  const bins = (s.fft / 2 + 1) * 4;
  const tensor = (t, nome, shape) => t?.name === nome && Array.isArray(t.shape) && t.shape.length === shape.length && shape.every((n, i) => t.shape[i] === n);
  if (!tensor(m.input, "espectro", [1, quadros, bins]) || !tensor(m.output, "mascaras", [1, m.heads.length, quadros, bins])) erro();
  for (const [plataforma, precisao] of [["windows", "fp32"], ["compact", "int8-dynamic"]]) {
    const v = m.variants?.[plataforma];
    if (!v || typeof v.id !== "string" || !id.test(v.id) || typeof v.file !== "string" || !/^[a-z\d][a-z\d_-]+\.onnx$/.test(v.file) ||
        v.precision !== precisao || !Number.isSafeInteger(v.bytes) || v.bytes <= 0 || v.bytes >= 2 ** 30 || !hash.test(v.sha256) ||
        typeof v.minimumRuntime !== "string" || !/^\d+\.\d+\.\d+$/.test(v.minimumRuntime)) erro();
  }
  return m;
}

export const ROFORMER_LEGADO = validarManifestoRoFormer(legado);
export const ROFORMER_ROCK_PRECISION = validarManifestoRoFormer(rockPrecision);

export function folhasRoFormer(manifesto, dividirVoz = true, dividirGuitarra = false) {
  const nomes = manifesto.profile === "6" ? [...pais, "outros"] : [
    ...(dividirVoz ? vozes : ["vozes"]), ...(dividirGuitarra ? ["guitarra_base", "guitarra_solo"] : ["guitarra"]), "baixo", "bateria", "piano", "outros",
  ];
  return nomes.map((id) => ({ id, rotulo: rotulos[id] ?? (id === "guitarra_base" ? "Guitarra base" : "Guitarra solo"), indice: manifesto.heads.findIndex((h) => h.id === id) }));
}

export function modeloRoFormer(manifesto, plataforma) {
  const v = manifesto.variants[plataforma];
  return { id: v.id, arquivo: v.file, bytes: v.bytes, sha256: v.sha256,
    url: `https://converter.smellsliketech.com.br/modelos/${v.file}` };
}
