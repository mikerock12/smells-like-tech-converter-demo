/// <reference lib="webworker" />

import {
  ALL_FORMATS, AdtsOutputFormat, AudioSample, AudioSampleSource, BlobSource, BufferSource, BufferTarget, EncodedAudioPacketSource, EncodedPacketSink,
  FlacOutputFormat, Input, Mp3OutputFormat, Mp4OutputFormat, OggOutputFormat, Output, WavOutputFormat, canEncodeAudio,
  type AudioCodec, type MetadataTags, type OutputFormat,
} from "mediabunny";

import { igualarVolume, taxaDeBits } from "@/packages/converter-core/volume-igual.mjs";

import { garantirAac } from "../aac";
import type { IgualarVolumeRequest, Saida } from "../protocol";
import { codificarMp3 } from "./audio-codificar";

/**
 * "Mesmo volume": mede, aplica o ganho e grava no formato da música, tudo fora da thread da
 * tela. Título, artista e capa vêm do arquivo original; o ReplayGain antigo sai, senão o
 * tocador mudaria o volume de novo.
 */

const GANHO_ANTIGO = /^(replaygain|r128_|itunnorm)/i;
/** Quadros de volume do ID3 e capas em bruto, que já voltam em `images`. */
const SO_DO_ARQUIVO = new Set(["RVA2", "RVAD", "RGAD", "APIC", "PIC", "covr"]);

const EXTENSAO: Record<string, { codec: AudioCodec; mime: string; formato: () => OutputFormat }> = {
  mp3: { codec: "mp3", mime: "audio/mpeg", formato: () => new Mp3OutputFormat() },
  wav: { codec: "pcm-s16", mime: "audio/wav", formato: () => new WavOutputFormat() },
  flac: { codec: "flac", mime: "audio/flac", formato: () => new FlacOutputFormat() },
  m4a: { codec: "aac", mime: "audio/mp4", formato: () => new Mp4OutputFormat({ fastStart: "in-memory" }) },
  aac: { codec: "aac", mime: "audio/aac", formato: () => new AdtsOutputFormat() },
  opus: { codec: "opus", mime: "audio/ogg", formato: () => new OggOutputFormat() },
};

/** As etiquetas da música, sem o ganho antigo. Só valem em bruto quando o formato é o mesmo. */
export function limparEtiquetas(etiquetas: MetadataTags, mesmoFormato: boolean): MetadataTags {
  const { raw, ...limpas } = etiquetas;
  if (!mesmoFormato || !raw) return limpas;
  const bruto: NonNullable<MetadataTags["raw"]> = {};
  for (const [chave, valor] of Object.entries(raw)) {
    if (GANHO_ANTIGO.test(chave) || SO_DO_ARQUIVO.has(chave)) continue;
    bruto[chave] = chave === "TXXX" && valor && typeof valor === "object" && !(valor instanceof Uint8Array)
      ? Object.fromEntries(Object.entries(valor as Record<string, string>).filter(([nome]) => !GANHO_ANTIGO.test(nome)))
      : valor;
  }
  return { ...limpas, raw: bruto };
}

interface Original {
  readonly etiquetas: MetadataTags;
  readonly mime: string;
  readonly codec: AudioCodec | null;
}

async function lerOriginal(arquivo: Blob): Promise<Original> {
  const entrada = new Input({ source: new BlobSource(arquivo), formats: ALL_FORMATS });
  try {
    const [etiquetas, formato, trilha] = await Promise.all([entrada.getMetadataTags(), entrada.getFormat(), entrada.getPrimaryAudioTrack()]);
    return { etiquetas, mime: formato.mimeType, codec: trilha?.codec ?? null };
  } catch {
    // Etiqueta estragada não impede a música de sair.
    return { etiquetas: {}, mime: "", codec: null };
  } finally {
    entrada.dispose();
  }
}

/** FLAC de 24 bits e WAV acima de 16 continuam com a profundidade maior. */
function maisDe16Bits(cabecalho: Uint8Array, codec: AudioCodec | null): boolean {
  if (codec === "flac" && String.fromCharCode(...cabecalho.subarray(0, 4)) === "fLaC") return (((cabecalho[20] & 1) << 4) | (cabecalho[21] >> 4)) + 1 > 16;
  return /^pcm-(s24|s32|f32|f64)/.test(codec ?? "");
}

async function gravar(pedido: IgualarVolumeRequest, original: Original, fundo: boolean, progresso: (f: number) => void, cancelado: () => boolean): Promise<ArrayBuffer | null> {
  const { canais, sampleRate, formato } = pedido;
  const alvo = EXTENSAO[formato];
  const formatoDeSaida = alvo.formato();
  const saida = new Output({ format: formatoDeSaida, target: new BufferTarget() });
  saida.setMetadataTags(limparEtiquetas(original.etiquetas, original.mime === formatoDeSaida.mimeType));

  const quadros = canais[0].length;
  const origemKbps = (pedido.arquivo.size * 8) / (quadros / sampleRate) / 1000;
  const semPerda = original.codec === "flac" || Boolean(original.codec?.startsWith("pcm"));
  const kbps = semPerda ? 320 : taxaDeBits(origemKbps);

  if (formato === "mp3") {
    const quadrosDeMp3 = codificarMp3(canais, sampleRate, kbps, progresso, cancelado);
    if (!quadrosDeMp3) return null;
    // Os quadros do MP3 entram inteiros num arquivo com as etiquetas da música.
    const lido = new Input({ source: new BufferSource(quadrosDeMp3), formats: ALL_FORMATS });
    const trilha = await lido.getPrimaryAudioTrack();
    if (!trilha) throw new Error("O MP3 não pôde ser gravado.");
    const fonte = new EncodedAudioPacketSource("mp3");
    saida.addAudioTrack(fonte);
    await saida.start();
    const config = await trilha.getDecoderConfig();
    for await (const pacote of new EncodedPacketSink(trilha).packets()) await fonte.add(pacote, { decoderConfig: config ?? undefined });
    fonte.close();
    lido.dispose();
  } else {
    const config = { numberOfChannels: canais.length, sampleRate, bitrate: kbps * 1000 };
    if (alvo.codec === "aac") await garantirAac(config);
    if (alvo.codec === "flac" && !(await canEncodeAudio("flac", config).catch(() => false))) (await import("@mediabunny/flac-encoder")).registerFlacEncoder();
    const codec = formato === "wav" && fundo ? "pcm-s24" : alvo.codec;
    const comPerda = codec === "aac" || codec === "opus";
    if (comPerda && !(await canEncodeAudio(codec, config))) throw new Error("Este navegador não grava este formato. Escolha MP3 ou WAV, ou use o plugin.");
    const fonte = new AudioSampleSource({ codec, ...(comPerda ? { bitrate: kbps * 1000 } : {}) });
    saida.addAudioTrack(fonte);
    await saida.start();
    const n = canais.length;
    for (let i = 0; i < quadros; i += sampleRate) {
      if (cancelado()) { await saida.cancel(); return null; }
      const quantos = Math.min(sampleRate, quadros - i);
      const em16 = formato === "flac" && !fundo;
      // O codificador FLAC escolhe 16 ou 24 bits pelo tipo da amostra.
      const dados = em16 ? new Int16Array(quantos * n) : new Float32Array(quantos * n);
      for (let c = 0; c < n; c += 1) for (let k = 0; k < quantos; k += 1) {
        const x = canais[c][i + k];
        dados[k * n + c] = em16 ? Math.max(-32768, Math.min(32767, Math.round(x * 32767))) : x;
      }
      const amostra = new AudioSample({ data: dados, format: em16 ? "s16" : "f32", numberOfChannels: n, sampleRate, timestamp: i / sampleRate });
      await fonte.add(amostra);
      amostra.close();
      progresso(Math.min(1, (i + quantos) / quadros));
    }
    fonte.close();
  }
  await saida.finalize();
  return (saida.target as BufferTarget).buffer;
}

const comVirgula = (n: number) => n.toFixed(1).replace("-", "−").replace(".", ",");

export async function igualar(pedido: IgualarVolumeRequest, progresso: (etapa: string, f: number) => void, cancelado: () => boolean): Promise<{ saida: Saida; nota: string } | null> {
  const { canais, sampleRate } = pedido;
  progresso("Medindo o volume", 0);
  const cabecalho = new Uint8Array(await pedido.arquivo.slice(0, 64).arrayBuffer());
  const original = await lerOriginal(pedido.arquivo);
  const feito = igualarVolume(canais, sampleRate, pedido.alvo, (f) => progresso("Medindo o volume", f * 0.6));
  if (cancelado()) return null;
  progresso("Gravando a música", 0.6);
  const bytes = await gravar(pedido, original, maisDe16Bits(cabecalho, original.codec), (f) => progresso("Gravando a música", 0.6 + f * 0.4), cancelado);
  if (!bytes) return null;
  return {
    saida: { nome: pedido.nome, mime: EXTENSAO[pedido.formato].mime, bytes, duracao: canais[0].length / sampleRate },
    nota: feito ? `${comVirgula(feito.antes)} → ${comVirgula(feito.depois)} LUFS` : "sem som",
  };
}
