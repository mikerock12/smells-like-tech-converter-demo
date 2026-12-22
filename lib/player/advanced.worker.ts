import { ALL_FORMATS, HLS, AudioSampleSink, BlobSource, Input, VideoSampleSink, type InputAudioTrack, type InputVideoTrack, type VideoSample } from "mediabunny";
import { AdvancedAudio } from "./advanced-audio";
import type { DecodeEvent, DecodeRequest, TempoSettings, TrackKind, TrackOption, TrackSelection } from "./advanced-protocol";
import { playerEngine } from "./native";

let input: Input | undefined;
let soundTracks: InputAudioTrack[] = [];
let pictureTracks: InputVideoTrack[] = [];
let videoSamples: AsyncGenerator<VideoSample, void, unknown> | undefined;
let audio: AdvancedAudio | undefined;
let firstTimestamp = 0;
let effects = { center: 1, lfe: 0, fadeIn: 0, fadeOut: 0 };
let duration = 0;
let generation = 0;
let latest = 0;
let queue = Promise.resolve();

function send(message: DecodeEvent, transfer: Transferable[] = []) {
  self.postMessage(message, { transfer });
}

async function open(file: File) {
  input = new Input({ formats: ALL_FORMATS.filter((format) => format !== HLS), source: new BlobSource(file) });
  [soundTracks, pictureTracks] = await Promise.all([input.getAudioTracks(), input.getVideoTracks()]);
  const tracks = [...soundTracks, ...pictureTracks];
  if (tracks.length === 0 || tracks.length > 64) throw new Error("track limit");
  const options = await Promise.all(tracks.map(async (track): Promise<TrackOption> => {
    const [name, language, codec, supported] = await Promise.all([
      track.getName(), track.getLanguageCode(), track.getCodecParameterString(), track.canDecode(),
    ]);
    const video = track.isVideoTrack() ? await Promise.all([track.getDisplayWidth(), track.getDisplayHeight(), track.getColorSpace(),
      track.computePacketStats(40)]).then(([width, height, color, stats]) =>
        ({ width, height, color, fps: stats.averagePacketRate, bitrate: stats.averageBitrate })).catch(() => undefined) : undefined;
    const channels = track.isAudioTrack() ? await track.getNumberOfChannels() : undefined;
    return { id: track.id, number: track.number, channels, kind: track.isAudioTrack() ? "audio" : "video", name: (name ?? "").slice(0, 96), language, codec: codec ?? "", supported, video };
  }));
  const primary = await Promise.all([input.getPrimaryAudioTrack(), input.getPrimaryVideoTrack()]);
  const select = (kind: TrackKind, preferred?: number) => {
    const choices = options.filter((track) => track.kind === kind);
    if (!choices.length) return null;
    const valid = choices.filter((track) => track.supported);
    if (!valid.length) throw new Error("decoder unavailable");
    const preferences = navigator.languages.map((tag) => tag.split("-")[0]);
    const language = (code: string) => {
      try { return new Intl.Locale(code).language; }
      catch { return code; }
    };
    const match = kind === "audio" ? preferences.map((code) => valid.find((track) => language(track.language) === code)).find(Boolean) : undefined;
    return (match ?? valid.find((track) => track.id === preferred) ?? valid[0]).id;
  };
  firstTimestamp = await input.getFirstTimestamp(tracks);
  duration = (await input.computeDuration(tracks)) - firstTimestamp;
  if (!(duration > 0 && Number.isFinite(duration))) throw new Error("invalid duration");
  const selection = { audio: select("audio", primary[0]?.id), video: select("video", primary[1]?.id) };
  if (selection.audio !== null && typeof (await playerEngine()).slt_player_tempo_new !== "function") {
    throw new Error("Audio engine unavailable");
  }
  send({ type: "ready", media: { duration, tracks: options, selection } });
}

async function seek(position: number, tracks: TrackSelection, tempo: TempoSettings, outputRate: number) {
  await Promise.all([videoSamples?.return(), audio?.close()]);
  const picture = pictureTracks.find((track) => track.id === tracks.video);
  const sound = soundTracks.find((track) => track.id === tracks.audio);
  videoSamples = picture ? new VideoSampleSink(picture).samples(position + firstTimestamp) : undefined;
  audio = sound ? new AdvancedAudio(new AudioSampleSink(sound).samples(position + firstTimestamp),
    await playerEngine(), firstTimestamp, position, tempo, outputRate, duration) : undefined;
}

async function next(track: TrackKind, current: number) {
  if (track === "video") {
    const result = await videoSamples?.next();
    const sample = result?.value;
    if (!sample) return send({ type: "eof", generation: current, track });
    try {
      if (current !== latest) return;
      const frame = sample.toVideoFrame();
      try { send({ type: "video", generation: current, position: sample.timestamp - firstTimestamp, frame }, [frame]); }
      catch (error) { frame.close(); throw error; }
    } finally { sample.close(); }
    return;
  }
  const sample = await audio?.next(() => current === latest, effects);
  if (current !== latest) return;
  if (!sample) return send({ type: "eof", generation: current, track });
  send({ type: "audio", generation: current, ...sample }, sample.channels.map((channel) => channel.buffer));
}

async function step(request: Extract<DecodeRequest, { type: "step" }>) {
  const track = pictureTracks.find((entry) => entry.id === request.id);
  if (!track) return;
  const sink = new VideoSampleSink(track);
  const before = request.position + firstTimestamp;
  let sample: VideoSample | null | undefined;
  if (request.direction < 0) sample = await sink.getSample(before - .000001);
  else {
    const frames = sink.samples(before + .000001);
    try {
      const nextFrame = await frames.next();
      if (!nextFrame.done) sample = nextFrame.value;
    }
    finally { await frames.return(); }
  }
  if (!sample) return send({ type: "eof", generation: request.generation, track: "video" });
  try {
    if (latest !== request.generation) return;
    const frame = sample.toVideoFrame();
    try { send({ type: "video", generation: request.generation, position: sample.timestamp - firstTimestamp, frame, stepped: true }, [frame]); }
    catch (error) { frame.close(); throw error; }
  } finally { sample.close(); }
}

self.onmessage = ({ data }: MessageEvent<DecodeRequest>) => {
  if (data.type === "pcm") { effects = data.effects; return; }
  if (data.type === "seek" || data.type === "step") latest = data.generation;
  queue = queue.then(async () => {
    if (data.type === "open") return open(data.file);
    if (data.generation !== latest) return;
    if (data.type === "step") {
      await Promise.all([videoSamples?.return(), audio?.close()]);
      videoSamples = undefined;
      audio = undefined;
      return step(data);
    }
    if (data.type === "seek") {
      generation = data.generation;
      return seek(data.position, data.tracks, data.tempo, data.outputRate);
    }
    if (data.generation === generation) return next(data.track, generation);
  }).catch(() => {
    if (data.type === "open" || data.generation === latest) send({ type: "error", generation: data.type === "open" ? undefined : data.generation });
  });
};
