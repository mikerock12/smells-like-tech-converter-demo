export type TrackKind = "audio" | "video";
export type TrackSelection = Record<TrackKind, number | null>;
export type PitchMode = "preserve" | "follow" | "independent";
export type TempoSettings = { speed: number; pitchMode: PitchMode; semitones: number };
export type PcmEffects = { center: number; lfe: number; fadeIn: number; fadeOut: number };
export type TrackOption = {
  id: number;
  number: number;
  kind: TrackKind;
  name: string;
  language: string;
  codec: string;
  supported: boolean;
  channels?: number;
  video?: { width: number; height: number; fps: number; bitrate: number; color: VideoColorSpaceInit };
};

export type AdvancedMedia = {
  duration: number;
  tracks: TrackOption[];
  selection: TrackSelection;
};

export type DecodeRequest =
  | { type: "open"; file: File }
  | { type: "pcm"; effects: PcmEffects }
  | { type: "seek"; generation: number; position: number; tracks: TrackSelection; tempo: TempoSettings; outputRate: number }
  | { type: "next"; generation: number; track: TrackKind }
  | { type: "step"; generation: number; id: number; position: number; direction: number };

export type DecodeEvent =
  | { type: "ready"; media: AdvancedMedia }
  | { type: "error"; generation?: number }
  | { type: "eof"; generation: number; track: TrackKind }
  | { type: "audio"; generation: number; position: number; sourceDuration: number; sampleRate: number; channels: Float32Array<ArrayBuffer>[] }
  | { type: "video"; generation: number; position: number; frame: VideoFrame; stepped?: true };
