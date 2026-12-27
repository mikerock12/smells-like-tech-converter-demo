import { ALL_FORMATS, HLS, BlobSource, Input } from "mediabunny";
import type { TrackOption } from "./advanced-protocol";

/** As faixas de áudio do arquivo, para o menu da barra: o navegador não as informa na reprodução comum. */
export async function listAudioTracks(file: File): Promise<TrackOption[]> {
  const input = new Input({ formats: ALL_FORMATS.filter((format) => format !== HLS), source: new BlobSource(file) });
  try {
    const tracks = await input.getAudioTracks();
    return await Promise.all(tracks.slice(0, 64).map(async (track): Promise<TrackOption> => {
      const [name, language, codec, channels, supported] = await Promise.all([track.getName(), track.getLanguageCode(),
        track.getCodecParameterString(), track.getNumberOfChannels(), track.canDecode()]);
      return { id: track.id, number: track.number, kind: "audio", name: (name ?? "").slice(0, 96), language, codec: codec ?? "", channels, supported };
    }));
  } finally { input.dispose(); }
}
