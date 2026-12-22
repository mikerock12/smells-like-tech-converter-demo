import {
  ALL_FORMATS,
  BlobSource,
  BufferTarget,
  Conversion,
  Input,
  Mp4OutputFormat,
  Output,
  WavOutputFormat,
  WebMOutputFormat,
} from "mediabunny";

import { PluginClient } from "@/lib/plugin/cliente";

/**
 * Núcleo de reserva do SLT Player no site, na mesma ideia do LAV no MPC-HC. Quando o
 * <video>/<audio> do navegador recusa um arquivo (MKV no Safari, MOV no Firefox, FLAC de
 * 192 kHz, TS...), o mediabunny lê o contêiner e o remonta (ou decodifica pelo WebCodecs)
 * num formato que o navegador toca. O que o navegador não decodifica de jeito nenhum (WMV,
 * AC3, AMR, RealMedia...) vai ao FFmpeg do PC pelo plugin, quando ele está ligado.
 */
export type EtapaDaReserva = { origem: "navegador" | "plugin"; fracao: number };

/** Mais que isso o navegador não segura na memória para tocar. */
const LIMITE_EM_MEMORIA = 1536 * 1024 * 1024;

export async function prepararReserva(
  arquivo: File,
  aoAvancar: (etapa: EtapaDaReserva) => void,
  sinal: AbortSignal,
): Promise<{ url: string; soAudio: boolean; origem: EtapaDaReserva["origem"] }> {
  try {
    const pronto = await pelaBiblioteca(arquivo, (fracao) => aoAvancar({ origem: "navegador", fracao }), sinal);
    if (pronto) return { ...pronto, origem: "navegador" };
  } catch (erro) {
    if (sinal.aborted) throw erro;
  }
  const pelo = await peloPlugin(arquivo, (fracao) => aoAvancar({ origem: "plugin", fracao }), sinal);
  if (pelo) return { ...pelo, origem: "plugin" };
  throw new Error("Nem o navegador nem o plugin conseguiram ler este arquivo.");
}

async function pelaBiblioteca(arquivo: File, aoAvancar: (fracao: number) => void, sinal: AbortSignal) {
  if (arquivo.size > LIMITE_EM_MEMORIA) return null;
  const input = new Input({ formats: ALL_FORMATS, source: new BlobSource(arquivo) });
  try {
    const video = await input.getPrimaryVideoTrack();
    const audio = await input.getPrimaryAudioTrack();
    if (!video && !audio) return null;
    const soAudio = !video;
    // Só som: WAV em PCM não precisa de codificador e toca em qualquer navegador.
    const formatos = soAudio ? [new WavOutputFormat()] : [new Mp4OutputFormat({ fastStart: "in-memory" }), new WebMOutputFormat()];
    for (const formato of formatos) {
      if (sinal.aborted) throw sinal.reason;
      const target = new BufferTarget();
      const output = new Output({ format: formato, target });
      const conversao = await Conversion.init({ input, output, showWarnings: false });
      if (!conversao.isValid) continue;
      // Sem a imagem ou sem o som, não é a mesma mídia: tenta o próximo formato ou o plugin.
      if (conversao.discardedTracks.some((d) => d.track.type === "video" || d.track.type === "audio" && !!audio)) continue;
      conversao.onProgress = aoAvancar;
      const cancelar = () => void conversao.cancel();
      sinal.addEventListener("abort", cancelar, { once: true });
      try {
        await conversao.execute();
      } finally {
        sinal.removeEventListener("abort", cancelar);
      }
      if (!target.buffer) continue;
      const tipo = soAudio ? "audio/wav" : formato instanceof WebMOutputFormat ? "video/webm" : "video/mp4";
      return { url: URL.createObjectURL(new Blob([target.buffer], { type: tipo })), soAudio };
    }
    return null;
  } finally {
    input.dispose?.();
  }
}

async function peloPlugin(arquivo: File, aoAvancar: (fracao: number) => void, sinal: AbortSignal) {
  const plugin = new PluginClient();
  const estado = await plugin.procurar();
  if (estado.situacao !== "ligado") return null;
  // O plugin decide pelo FFmpeg do PC: vídeo vira MP4 (H.264/AAC), som vira FLAC sem perdas.
  const video = /^video\//.test(arquivo.type) || /\.(asf|wmv|rm|rmvb|flv|f4v|avi|mpg|mpeg|vob|ts|m2ts|mts|mxf|3gp|3g2|ogv|mkv|mov|divx|xvid|nut|ivf|bik|wtv|dv)$/i.test(arquivo.name);
  const opcoes = video
    ? { operation: "video.convert", OutputFormat: "mp4", Quality: 78, Audio: 0, VideoCodec: 0 }
    : { operation: "audio.convert", OutputFormat: "flac" };
  let trabalho = await plugin.converterArquivo(arquivo, opcoes);
  const parar = () => void plugin.cancelar(trabalho.id);
  sinal.addEventListener("abort", parar, { once: true });
  try {
    trabalho = await new Promise((resolva) => {
      const desligar = plugin.acompanhar(trabalho.id, (atual) => {
        if (typeof atual.progresso === "number") aoAvancar(atual.progresso > 1 ? atual.progresso / 100 : atual.progresso);
        if (atual.encerrado) { desligar(); resolva(atual); }
      });
    });
  } finally {
    sinal.removeEventListener("abort", parar);
  }
  if (trabalho.erro || trabalho.arquivos.length === 0) return null;
  const resposta = await fetch(plugin.enderecoDoArquivo(trabalho.id, trabalho.arquivos[0].indice, trabalho.chaveDoArquivo), { signal: sinal });
  if (!resposta.ok) return null;
  const blob = await resposta.blob();
  return { url: URL.createObjectURL(new Blob([blob], { type: video ? "video/mp4" : "audio/flac" })), soAudio: !video };
}
