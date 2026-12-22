import type { AdvancedMedia, DecodeEvent, DecodeRequest, PcmEffects, TempoSettings, TrackKind, TrackSelection } from "./advanced-protocol";
import { openStereoWorklet } from "./stereo";
import { pcmOutputRates } from "./playback";

type Status = { position: number; playing: boolean; waiting: boolean; frames: number; peak: number };
const AUDIO_AHEAD = .5;
const START_LEAD = .045;

export class AdvancedPlayback {
  private readonly worker = new Worker(new URL("./advanced.worker.ts", import.meta.url), { type: "module" });
  private readonly canvas: CanvasRenderingContext2D;
  readonly ready: Promise<AdvancedMedia>;
  private resolveReady!: (media: AdvancedMedia) => void;
  private rejectReady!: (error: Error) => void;
  private media?: AdvancedMedia;
  private tracks?: TrackSelection;
  private context?: AudioContext;
  private output?: GainNode;
  private analyser?: AnalyserNode;
  private dsp?: AudioWorkletNode;
  private dspOpening?: Promise<{ node: AudioWorkletNode; rate: number }>;
  private readonly samples = new Float32Array(512);
  private readonly scheduled = new Set<AudioBufferSourceNode>();
  private pendingFrame?: Extract<DecodeEvent, { type: "video" }>;
  private readonly waitingFor = new Set<TrackKind>();
  private readonly eof = new Set<TrackKind>();
  private generation = 0;
  private sentGeneration = -1;
  private closed = false;
  private playing = false;
  private playCall = 0;
  private frameCount = 0;
  private framePosition = 0;
  private stepping = false;
  private videoBeforeAudioOnly?: number;
  private tempo: TempoSettings = { speed: 1, pitchMode: "preserve", semitones: 0 };
  private volume = 1;
  private outputRate = 0;
  private origin = 0;
  private started = 0;
  private audioUntil = 0;
  private frameRequest = 0;
  private ticker = 0;
  private lastStatus = 0;
  private readonly openTimer: number;

  constructor(file: File, canvas: HTMLCanvasElement, private readonly status: (status: Status) => void,
    private readonly error: () => void, private readonly ended: () => void) {
    const drawing = canvas.getContext("2d", { alpha: false });
    if (!drawing) { this.worker.terminate(); throw new Error("Canvas unavailable"); }
    this.canvas = drawing;
    this.ready = new Promise((resolve, reject) => { this.resolveReady = resolve; this.rejectReady = reject; });
    this.worker.onmessage = ({ data }: MessageEvent<DecodeEvent>) => {
      try { this.consume(data); }
      catch { this.fail(); }
    };
    this.worker.onerror = () => this.fail();
    this.send({ type: "open", file });
    this.openTimer = window.setTimeout(() => this.fail(), 15_000);
  }

  get position() {
    if (!this.playing) return this.origin;
    const wanted = this.origin + Math.max(0, this.now() - this.started) * this.rate;
    const limit = this.tracks?.audio != null && !this.eof.has("audio") ? this.audioUntil : this.media?.duration ?? wanted;
    return Math.min(this.media?.duration ?? wanted, limit, wanted);
  }

  private get rate() { return this.tempo.speed; }

  async play() {
    if (!this.media || this.playing || this.closed) return;
    const call = ++this.playCall;
    if (this.tracks?.audio != null) {
      await this.audioContext().resume();
      if (this.closed || this.playing || this.playCall !== call) return;
    }
    this.playing = true;
    this.seek(this.origin >= this.media.duration ? 0 : this.origin);
    this.ticker = window.setInterval(() => {
      try { this.tick(); }
      catch { this.fail(); }
    }, 15);
  }

  pause() {
    this.playCall++;
    if (!this.playing) return;
    const position = this.position;
    this.playing = false;
    clearInterval(this.ticker);
    this.seek(position);
  }

  seek(seconds: number) {
    if (!this.media || this.closed || !Number.isFinite(seconds)) return;
    this.origin = Math.min(this.media.duration, Math.max(0, seconds));
    this.started = this.now() + START_LEAD;
    this.audioUntil = this.origin;
    this.generation++;
    this.stepping = false;
    this.waitingFor.clear();
    this.eof.clear();
    this.stopScheduled();
    this.dsp?.port.postMessage({ flush: true });
    this.pendingFrame?.frame.close();
    this.pendingFrame = undefined;
    cancelAnimationFrame(this.frameRequest);
    this.frameRequest = requestAnimationFrame(() => {
      if (!this.tracks) return;
      this.send({ type: "seek", generation: this.generation, position: this.origin, tracks: this.tracks,
        tempo: this.tempo, outputRate: this.outputRate });
      this.sentGeneration = this.generation;
      this.request("video");
      if (this.playing) this.request("audio");
    });
    this.publish();
  }

  setTempo(settings: TempoSettings) {
    const { speed, pitchMode, semitones } = settings;
    if (!Number.isFinite(speed) || speed < .25 || speed > 4 || !Number.isFinite(semitones)
      || semitones < -12.5 || semitones > 12.5 || (speed === this.rate && pitchMode === this.tempo.pitchMode
        && semitones === this.tempo.semitones)) return;
    const position = this.position;
    this.tempo = settings;
    if (this.playing) this.seek(position);
  }

  analyse(bins: Uint8Array<ArrayBuffer>, pcm: Float32Array<ArrayBuffer>) {
    if (!this.analyser) return false;
    this.analyser.getByteFrequencyData(bins);
    this.analyser.getFloatTimeDomainData(pcm);
    return true;
  }

  setPcmEffects(effects: PcmEffects) {
    this.send({ type: "pcm", effects });
  }

  setOutputRate(rate: number) {
    if (rate === this.outputRate || rate !== 0 && !pcmOutputRates.some((supported) => supported === rate)) return;
    const position = this.position;
    this.outputRate = rate;
    if (this.playing) this.seek(position);
  }

  setVolume(volume: number) {
    this.volume = Math.max(0, Math.min(1, volume));
    if (this.context && this.output) this.output.gain.setTargetAtTime(this.volume, this.context.currentTime, .01);
  }

  audioOnly(enabled: boolean) {
    if (!this.tracks || this.tracks.audio === null) return this.tracks;
    if (enabled && this.tracks.video !== null) {
      this.videoBeforeAudioOnly = this.tracks.video;
      const position = this.position;
      this.tracks = { ...this.tracks, video: null };
      this.seek(position);
    } else if (!enabled && this.videoBeforeAudioOnly !== undefined) {
      this.selectTrack("video", this.videoBeforeAudioOnly);
      this.videoBeforeAudioOnly = undefined;
    }
    return this.tracks;
  }

  stepFrame(direction: number) {
    const id = this.tracks?.video;
    if (id == null || this.closed || this.stepping) return;
    const position = this.framePosition;
    this.pause();
    cancelAnimationFrame(this.frameRequest);
    this.generation++;
    this.stepping = true;
    this.send({ type: "step", generation: this.generation, id, position, direction });
  }

  selectTrack(kind: TrackKind, id: number) {
    if (!this.tracks || !this.media?.tracks.some((track) => track.kind === kind && track.id === id && track.supported)) return false;
    if (this.tracks[kind] === id) return true;
    const position = this.position;
    this.tracks = { ...this.tracks, [kind]: id };
    this.seek(position);
    return true;
  }

  equalizer(onFailure: () => void) {
    return this.dspOpening ??= this.connectEqualizer(onFailure).finally(() => { this.dspOpening = undefined; });
  }

  private async connectEqualizer(onFailure: () => void) {
    if (this.closed || this.tracks?.audio == null) throw new Error("Audio track unavailable");
    if (this.context && this.dsp) return { node: this.dsp, rate: this.context.sampleRate };
    const context = this.audioContext();
    await context.resume();
    const node = await openStereoWorklet(context);
    const output = this.output;
    const analyser = this.analyser;
    if (this.closed || !output || !analyser) {
      node.port.postMessage({ close: true });
      throw new Error("Audio context closed");
    }
    node.onprocessorerror = () => {
      if (this.closed) return;
      output.disconnect();
      node.disconnect();
      output.connect(analyser);
      this.dsp = undefined;
      onFailure();
    };
    output.disconnect();
    output.connect(node).connect(analyser);
    this.dsp = node;
    return { node, rate: context.sampleRate };
  }

  private audioContext() {
    this.context ??= new AudioContext();
    if (!this.output) {
      this.output = this.context.createGain();
      this.output.gain.value = this.volume;
      this.analyser = this.context.createAnalyser();
      this.analyser.fftSize = this.samples.length;
      this.analyser.minDecibels = -72;
      this.analyser.maxDecibels = 0;
      this.output.connect(this.analyser).connect(this.context.destination);
    }
    return this.context;
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.openTimer);
    clearInterval(this.ticker);
    cancelAnimationFrame(this.frameRequest);
    this.stopScheduled();
    this.pendingFrame?.frame.close();
    this.pendingFrame = undefined;
    this.worker.terminate();
    this.dsp?.port.postMessage({ close: true });
    void this.context?.close().catch(() => undefined);
    if (!this.media) this.rejectReady(new Error("closed"));
  }

  private now() { return this.context?.currentTime ?? performance.now() / 1000; }
  private send(request: DecodeRequest) { this.worker.postMessage(request); }

  private request(track: TrackKind) {
    if (this.tracks?.[track] == null || this.sentGeneration !== this.generation || this.waitingFor.has(track) || this.eof.has(track) || this.closed) return;
    this.waitingFor.add(track);
    this.send({ type: "next", generation: this.generation, track });
  }

  private consume(data: DecodeEvent) {
    if (this.closed || "generation" in data && data.generation !== undefined && data.generation !== this.generation) {
      if (data.type === "video") data.frame.close();
      return;
    }
    if (data.type === "ready") {
      clearTimeout(this.openTimer);
      this.media = data.media;
      this.tracks = data.media.selection;
      this.resolveReady(data.media);
      return;
    }
    if (data.type === "error") { this.fail(); return; }
    this.waitingFor.delete(data.type === "eof" ? data.track : data.type);
    if (data.type === "eof") { this.eof.add(data.track); this.stepping = false; }
    if (data.type === "audio") this.scheduleAudio(data);
    if (data.type === "video") {
      if (data.stepped) { this.origin = Math.max(0, data.position); this.stepping = false; }
      this.pendingFrame = data;
      this.present();
      if (data.stepped) this.publish();
    }
  }

  private scheduleAudio(data: Extract<DecodeEvent, { type: "audio" }>) {
    const context = this.context;
    if (!context || !this.output || !this.playing) return;
    const frameCount = data.channels[0].length;
    if (!frameCount) { this.request("audio"); return; }
    const now = context.currentTime;
    if (this.origin + (now - this.started) * this.rate > this.audioUntil + .012) {
      this.origin = this.audioUntil;
      this.started = now + START_LEAD;
    }
    const startAt = Math.max(this.origin, data.position, this.audioUntil);
    const offset = (startAt - data.position) / this.rate;
    if (offset < frameCount / data.sampleRate) {
      const buffer = context.createBuffer(data.channels.length, frameCount, data.sampleRate);
      data.channels.forEach((channel, index) => buffer.copyToChannel(channel, index));
      const source = context.createBufferSource();
      source.buffer = buffer;
      source.connect(this.output);
      source.onended = () => { this.scheduled.delete(source); source.disconnect(); };
      this.scheduled.add(source);
      source.start(Math.max(now, this.started + (startAt - this.origin) / this.rate), offset);
      this.audioUntil = data.position + data.sourceDuration;
    }
    this.fillAudio();
  }

  private fillAudio() {
    if (this.playing && (this.audioUntil - this.position) / this.rate < AUDIO_AHEAD && this.scheduled.size < 64) this.request("audio");
  }

  private present() {
    const next = this.pendingFrame;
    if (next && (!this.playing || next.position <= this.position + .025)) {
      this.pendingFrame = undefined;
      const { frame } = next;
      try {
        const target = this.canvas.canvas;
        const scale = Math.min(1, 4096 / Math.max(frame.displayWidth, frame.displayHeight));
        const width = Math.max(1, Math.round(frame.displayWidth * scale));
        const height = Math.max(1, Math.round(frame.displayHeight * scale));
        if (target.width !== width) target.width = width;
        if (target.height !== height) target.height = height;
        this.canvas.drawImage(frame, 0, 0, width, height);
        this.frameCount++;
        this.framePosition = next.position;
      } finally { frame.close(); }
    }
    if (this.playing && !this.pendingFrame) this.request("video");
  }

  private tick() {
    if (!this.playing || !this.media) return;
    this.present();
    this.fillAudio();
    if (this.position >= this.media.duration - .0001) {
      this.pause();
      this.ended();
    } else this.publish();
  }

  private publish() {
    const now = performance.now();
    if (this.playing && now - this.lastStatus < 50) return;
    this.lastStatus = now;
    let peak = 0;
    if (this.playing && this.analyser) {
      this.analyser.getFloatTimeDomainData(this.samples);
      for (const sample of this.samples) peak = Math.max(peak, Math.abs(sample));
    }
    this.status({ position: this.position, playing: this.playing,
      waiting: this.tracks?.audio != null && this.playing && !this.eof.has("audio") && this.position >= this.audioUntil,
      frames: this.frameCount, peak: Math.min(peak, 1) });
  }

  private stopScheduled() {
    this.scheduled.forEach((node) => { node.onended = null; node.stop(); node.disconnect(); });
    this.scheduled.clear();
  }

  private fail() {
    if (this.media) this.error();
    else this.rejectReady(new Error("Decoder unavailable"));
    this.close();
  }
}
