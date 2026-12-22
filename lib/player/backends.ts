/**
 * Matriz de backends do Player na web (§13 / P12.2).
 *
 * Seleciona exclusivamente por feature tests (`canPlayType`, `MediaCapabilities`,
 * `VideoDecoder.isConfigSupported`, `AudioDecoder.isConfigSupported`, WebAssembly,
 * AudioWorklet, Worker) — nunca por user-agent.
 */

export type WebBackendTier = "fast-path" | "advanced-webcodecs" | "fallback-wasm";

export interface CodecProbeResult {
  id: string;
  kind: "video" | "audio";
  mime: string;
  codec: string;
  canPlayType: "" | "maybe" | "probably";
  mediaCapabilitiesSupported: boolean | null;
  mediaCapabilitiesPowerEfficient: boolean | null;
  webCodecsSupported: boolean | null;
  selectedTier: WebBackendTier;
}

export interface BrowserFeatureFlags {
  htmlMedia: boolean;
  mediaCapabilities: boolean;
  dedicatedWorker: boolean;
  webCodecsVideo: boolean;
  webCodecsAudio: boolean;
  audioWorklet: boolean;
  webAssembly: boolean;
  sharedArrayBuffer: boolean;
  crossOriginIsolated: boolean;
  mediaSession: boolean;
  pictureInPicture: boolean;
  fullscreen: boolean;
  launchQueue: boolean;
}

export interface BrowserBackendMatrix {
  detectedAt: string;
  features: BrowserFeatureFlags;
  codecs: CodecProbeResult[];
  recommendedTier: WebBackendTier;
  advancedAvailable: boolean;
  fallbackWasmAvailable: boolean;
}

interface ProbeSpec {
  id: string;
  kind: "video" | "audio";
  mime: string;
  codec: string;
  width?: number;
  height?: number;
  framerate?: number;
  bitrate?: number;
  sampleRate?: number;
  channels?: number;
}

const PROBE_SPECS: readonly ProbeSpec[] = [
  { id: "h264-avc1", kind: "video", mime: 'video/mp4; codecs="avc1.42E01E"', codec: "avc1.42E01E", width: 1280, height: 720, framerate: 30, bitrate: 2_000_000 },
  { id: "vp8-webm", kind: "video", mime: 'video/webm; codecs="vp8"', codec: "vp8", width: 1280, height: 720, framerate: 30, bitrate: 2_000_000 },
  { id: "vp9-webm", kind: "video", mime: 'video/webm; codecs="vp09.00.10.08"', codec: "vp09.00.10.08", width: 1280, height: 720, framerate: 30, bitrate: 2_000_000 },
  { id: "av1-mp4", kind: "video", mime: 'video/mp4; codecs="av01.0.04M.08"', codec: "av01.0.04M.08", width: 1280, height: 720, framerate: 30, bitrate: 2_000_000 },
  { id: "opus-webm", kind: "audio", mime: 'audio/webm; codecs="opus"', codec: "opus", sampleRate: 48_000, channels: 2, bitrate: 128_000 },
  { id: "aac-mp4", kind: "audio", mime: 'audio/mp4; codecs="mp4a.40.2"', codec: "mp4a.40.2", sampleRate: 48_000, channels: 2, bitrate: 128_000 },
  { id: "mp3", kind: "audio", mime: "audio/mpeg", codec: "mp3", sampleRate: 44_100, channels: 2, bitrate: 192_000 },
  { id: "flac", kind: "audio", mime: "audio/flac", codec: "flac", sampleRate: 48_000, channels: 2, bitrate: 900_000 },
  { id: "pcm-wav", kind: "audio", mime: 'audio/wav; codecs="1"', codec: "pcm", sampleRate: 48_000, channels: 2, bitrate: 1_536_000 },
];

export interface BackendSelectionRequest {
  kind: "audio" | "video";
  codecId?: string;
  needsIndependentPitch?: boolean;
  needsExtremeSpeed?: boolean;
  needsTrackSwitch?: boolean;
}

export function detectBrowserFeatures(env?: {
  window?: Record<string, unknown>;
  navigator?: Record<string, unknown>;
  document?: Record<string, unknown>;
}): BrowserFeatureFlags {
  const g = (env?.window ?? (typeof globalThis !== "undefined" ? (globalThis as Record<string, unknown>) : {})) as Record<string, unknown>;
  const nav = (env?.navigator ?? (typeof navigator !== "undefined" ? (navigator as unknown as Record<string, unknown>) : {})) as Record<string, unknown>;
  const doc = (env?.document ?? (typeof document !== "undefined" ? (document as unknown as Record<string, unknown>) : {})) as Record<string, unknown>;

  const hasVideoEl = typeof doc.createElement === "function";
  const mediaCapabilities = Boolean(nav.mediaCapabilities && typeof (nav.mediaCapabilities as { decodingInfo?: unknown }).decodingInfo === "function");
  const dedicatedWorker = typeof g.Worker === "function";
  const webCodecsVideo = typeof g.VideoDecoder === "function" && typeof (g.VideoDecoder as { isConfigSupported?: unknown }).isConfigSupported === "function";
  const webCodecsAudio = typeof g.AudioDecoder === "function" && typeof (g.AudioDecoder as { isConfigSupported?: unknown }).isConfigSupported === "function";
  const audioWorklet = typeof g.AudioWorkletNode === "function";
  const webAssembly = typeof g.WebAssembly === "object" && g.WebAssembly !== null;
  const crossOriginIsolated = Boolean(g.crossOriginIsolated);
  const sharedArrayBuffer = typeof g.SharedArrayBuffer === "function" && crossOriginIsolated;
  const mediaSession = Boolean(nav.mediaSession);
  const pictureInPicture = Boolean(doc.pictureInPictureEnabled);
  const fullscreen = Boolean(doc.fullscreenEnabled);
  const launchQueue = Boolean(g.launchQueue && typeof (g.launchQueue as { setConsumer?: unknown }).setConsumer === "function");

  return {
    htmlMedia: hasVideoEl,
    mediaCapabilities,
    dedicatedWorker,
    webCodecsVideo,
    webCodecsAudio,
    audioWorklet,
    webAssembly,
    sharedArrayBuffer,
    crossOriginIsolated,
    mediaSession,
    pictureInPicture,
    fullscreen,
    launchQueue,
  };
}

export function selectCodecTier(
  probe: Pick<CodecProbeResult, "canPlayType" | "mediaCapabilitiesSupported" | "webCodecsSupported">,
  features: Pick<BrowserFeatureFlags, "dedicatedWorker" | "webAssembly">,
  needsAdvanced = false,
): WebBackendTier {
  const fastCapable = probe.canPlayType === "probably" || probe.canPlayType === "maybe" || probe.mediaCapabilitiesSupported === true;
  const advancedCapable = features.dedicatedWorker && probe.webCodecsSupported === true;

  if (needsAdvanced) {
    if (advancedCapable) return "advanced-webcodecs";
    if (features.webAssembly) return "fallback-wasm";
    return "fast-path";
  }
  if (fastCapable) return "fast-path";
  if (advancedCapable) return "advanced-webcodecs";
  return "fallback-wasm";
}

export function selectPlaybackBackend(
  matrix: Pick<BrowserBackendMatrix, "features" | "codecs">,
  request: BackendSelectionRequest,
): { tier: WebBackendTier; reason: string } {
  const needsAdvanced = Boolean(
    request.needsIndependentPitch || request.needsExtremeSpeed || request.needsTrackSwitch,
  );
  const advancedReady =
    matrix.features.dedicatedWorker &&
    (request.kind === "video" ? matrix.features.webCodecsVideo : matrix.features.webCodecsAudio);

  if (request.codecId) {
    const codec = matrix.codecs.find((item) => item.id === request.codecId);
    if (codec) {
      const tier = selectCodecTier(codec, matrix.features, needsAdvanced);
      const reason =
        tier === "advanced-webcodecs"
          ? "WebCodecs + Worker selecionados por feature test efetivo."
          : tier === "fast-path"
            ? "Elemento nativo do navegador (fast path) selecionado por canPlayType/MediaCapabilities."
            : "Fallback WASM/nativo selecionado porque o codec não passou nos testes nativos.";
      return { tier, reason };
    }
  }

  if (needsAdvanced) {
    if (advancedReady) {
      return { tier: "advanced-webcodecs", reason: "Modo avançado exigido para pitch independente, velocidade extrema ou troca de trilha." };
    }
    return {
      tier: matrix.features.webAssembly ? "fallback-wasm" : "fast-path",
      reason: "WebCodecs indisponível neste navegador; usando fallback seguro.",
    };
  }

  if (matrix.features.htmlMedia) {
    return { tier: "fast-path", reason: "Reprodução nativa do navegador (fast path) disponível." };
  }
  return { tier: "fallback-wasm", reason: "Elemento HTMLMediaElement indisponível; usando fallback WASM." };
}

export async function probeBrowserBackends(): Promise<BrowserBackendMatrix> {
  const features = detectBrowserFeatures();
  const videoEl = typeof document !== "undefined" ? document.createElement("video") : null;
  const audioEl = typeof document !== "undefined" ? document.createElement("audio") : null;
  const mediaCaps = typeof navigator !== "undefined" ? navigator.mediaCapabilities : undefined;

  const codecs: CodecProbeResult[] = [];
  for (const spec of PROBE_SPECS) {
    const el = spec.kind === "video" ? videoEl : audioEl;
    const canPlayType = (el ? el.canPlayType(spec.mime) : "") as "" | "maybe" | "probably";

    let mediaCapabilitiesSupported: boolean | null = null;
    let mediaCapabilitiesPowerEfficient: boolean | null = null;
    if (mediaCaps && typeof mediaCaps.decodingInfo === "function") {
      try {
        const config: MediaDecodingConfiguration =
          spec.kind === "video"
            ? {
                type: "file",
                video: {
                  contentType: spec.mime,
                  width: spec.width ?? 1280,
                  height: spec.height ?? 720,
                  framerate: spec.framerate ?? 30,
                  bitrate: spec.bitrate ?? 2_000_000,
                },
              }
            : {
                type: "file",
                audio: {
                  contentType: spec.mime,
                  samplerate: spec.sampleRate ?? 48_000,
                  channels: String(spec.channels ?? 2),
                  bitrate: spec.bitrate ?? 128_000,
                },
              };
        const info = await mediaCaps.decodingInfo(config);
        mediaCapabilitiesSupported = Boolean(info.supported);
        mediaCapabilitiesPowerEfficient = Boolean(info.powerEfficient);
      } catch {
        mediaCapabilitiesSupported = false;
        mediaCapabilitiesPowerEfficient = false;
      }
    }

    let webCodecsSupported: boolean | null = null;
    if (spec.kind === "video" && features.webCodecsVideo) {
      try {
        const support = await VideoDecoder.isConfigSupported({
          codec: spec.codec,
          codedWidth: spec.width ?? 1280,
          codedHeight: spec.height ?? 720,
        });
        webCodecsSupported = Boolean(support.supported);
      } catch {
        webCodecsSupported = false;
      }
    } else if (spec.kind === "audio" && features.webCodecsAudio && spec.codec !== "pcm") {
      try {
        const support = await AudioDecoder.isConfigSupported({
          codec: spec.codec,
          sampleRate: spec.sampleRate ?? 48_000,
          numberOfChannels: spec.channels ?? 2,
        });
        webCodecsSupported = Boolean(support.supported);
      } catch {
        webCodecsSupported = false;
      }
    }

    const selectedTier = selectCodecTier(
      { canPlayType, mediaCapabilitiesSupported, webCodecsSupported },
      features,
      false,
    );

    codecs.push({
      id: spec.id,
      kind: spec.kind,
      mime: spec.mime,
      codec: spec.codec,
      canPlayType,
      mediaCapabilitiesSupported,
      mediaCapabilitiesPowerEfficient,
      webCodecsSupported,
      selectedTier,
    });
  }

  const advancedAvailable =
    features.dedicatedWorker &&
    (codecs.some((c) => c.kind === "video" && c.webCodecsSupported) ||
      codecs.some((c) => c.kind === "audio" && c.webCodecsSupported));

  const recommendedTier: WebBackendTier = features.htmlMedia
    ? "fast-path"
    : advancedAvailable
      ? "advanced-webcodecs"
      : "fallback-wasm";

  return {
    detectedAt: new Date().toISOString(),
    features,
    codecs,
    recommendedTier,
    advancedAvailable,
    fallbackWasmAvailable: features.webAssembly,
  };
}
