import type { AudioSample } from "mediabunny";
import type { DecodeEvent, PcmEffects, TempoSettings } from "./advanced-protocol";
import type { PlayerWasm } from "./native";

const BLOCK = 2048;
type Audio = Omit<Extract<DecodeEvent, { type: "audio" }>, "type" | "generation">;
const pitchModes = { preserve: 0, follow: 1, independent: 2 };

class PcmSegment {
  private readonly handle: number;
  private readonly input: number;
  private readonly output: number;
  private acceptedFrames = 0;
  private deliveredFrames = 0;
  private readonly pcmRate: number;
  finished = false;

  constructor(private readonly wasm: PlayerWasm, readonly rate: number, readonly channels: number,
    private readonly start: number, private readonly tempo: TempoSettings, outputRate: number) {
    this.pcmRate = outputRate || rate;
    this.handle = outputRate
      ? wasm.slt_player_dsp_pcm_new(rate, outputRate, channels, tempo.speed, pitchModes[tempo.pitchMode], tempo.semitones)
      : wasm.slt_player_tempo_new(rate, channels, tempo.speed, pitchModes[tempo.pitchMode], tempo.semitones);
    if (!this.handle) throw new Error("Unsupported PCM or tempo");
    this.input = wasm.slt_player_tempo_input(this.handle);
    this.output = wasm.slt_player_tempo_output(this.handle);
  }

  get sourceEnd() { return this.start + this.acceptedFrames / this.rate; }

  write(sample: AudioSample, offset: number) {
    const frames = Math.min(BLOCK, sample.numberOfFrames - offset);
    const target = new Float32Array(this.wasm.memory.buffer, this.input, frames * this.channels);
    sample.copyTo(target, { planeIndex: 0, frameOffset: offset, frameCount: frames, format: "f32" });
    const consumed = this.wasm.slt_player_tempo_push(this.handle, frames);
    this.acceptedFrames += consumed;
    return consumed;
  }

  read(effects: PcmEffects, duration: number): Audio | undefined {
    const frames = this.wasm.slt_player_tempo_read(this.handle);
    if (!frames) return;
    if (frames < 0 || frames > BLOCK) throw new Error("Invalid PCM block");
    const downmix = [3, 4, 5, 6, 8].includes(this.channels);
    if (downmix && !this.wasm.slt_player_dsp_mixdown(this.output, frames, this.channels, effects.center, effects.lfe)) {
      throw new Error("Matriz de áudio indisponível");
    }
    const count = downmix ? 2 : this.channels;
    const step = this.tempo.speed / this.pcmRate;
    const position = this.start + this.deliveredFrames * step;
    if (effects.fadeIn > 0 || effects.fadeOut > 0) {
      this.wasm.slt_player_dsp_fade(this.output, frames, count, position, step, duration, effects.fadeIn, effects.fadeOut);
    }
    const pcm = new Float32Array(this.wasm.memory.buffer, this.output, frames * count);
    const channels = Array.from({ length: count }, (_, channel) => {
      const plane = new Float32Array(frames);
      for (let frame = 0; frame < frames; frame++) plane[frame] = pcm[frame * count + channel];
      return plane;
    });
    this.deliveredFrames += frames;
    return { position, sourceDuration: frames * step, sampleRate: this.pcmRate, channels };
  }

  finish() {
    this.finished = true;
    this.wasm.slt_player_tempo_finish(this.handle);
  }

  close() { this.wasm.slt_player_tempo_drop(this.handle); }
}

/** Pulls PCM on demand and retains only one decoder packet plus the Rust window. */
export class AdvancedAudio {
  private segment?: PcmSegment;
  private sample?: AudioSample;
  private offset = 0;
  private eof = false;

  constructor(private readonly samples: AsyncGenerator<AudioSample, void, unknown>,
    private readonly wasm: PlayerWasm, private readonly origin: number, private readonly seek: number,
    private readonly tempo: TempoSettings, private readonly outputRate: number, private readonly duration: number) {}

  async next(current: () => boolean, effects: PcmEffects): Promise<Audio | undefined> {
    for (let attempts = 0; attempts < 512 && current(); attempts++) {
      const output = this.segment?.read(effects, this.duration);
      if (output) return output;
      if (this.segment?.finished) {
        this.segment.close();
        this.segment = undefined;
      }
      if (this.eof) return;
      if (!this.sample) {
        const sample = (await this.samples.next()).value;
        if (!current()) { sample?.close(); return; }
        if (!sample) {
          this.eof = true;
          this.segment?.finish();
          continue;
        }
        this.sample = sample;
        const { numberOfFrames, numberOfChannels, sampleRate, timestamp } = sample;
        if (numberOfChannels < 1 || numberOfChannels > 8 || numberOfFrames * numberOfChannels > 2_097_152
          || sampleRate < 8000 || sampleRate > 192000 || !Number.isFinite(timestamp)) {
          throw new Error("Audio packet exceeds resource limits");
        }
        const position = timestamp - this.origin;
        const expected = this.segment?.sourceEnd ?? this.seek;
        // Container rounding may shift packet boundaries by one timestamp tick.
        const tolerance = Math.max(.002, 2 / sampleRate);
        this.offset = Math.max(0, Math.round((Math.max(this.seek, expected) - position) * sampleRate));
        if (this.segment && position >= this.seek && Math.abs(position - expected) <= tolerance) this.offset = 0;
        if (this.offset >= numberOfFrames) {
          this.releaseSample();
          continue;
        }
        if (this.segment && (position - expected > tolerance || this.segment.rate !== sampleRate
          || this.segment.channels !== numberOfChannels)) {
          this.segment.finish();
          continue;
        }
      }
      const sample = this.sample;
      this.segment ??= new PcmSegment(this.wasm, sample.sampleRate, sample.numberOfChannels,
        Math.max(this.seek, sample.timestamp - this.origin + this.offset / sample.sampleRate), this.tempo, this.outputRate);
      const consumed = this.segment.write(sample, this.offset);
      if (!consumed) throw new Error("PCM pipeline stalled");
      this.offset += consumed;
      if (this.offset === sample.numberOfFrames) this.releaseSample();
    }
    if (current()) throw new Error("Audio stream produced no usable samples");
  }

  async close() {
    this.releaseSample();
    this.segment?.close();
    this.segment = undefined;
    await this.samples.return();
  }

  private releaseSample() {
    this.sample?.close();
    this.sample = undefined;
    this.offset = 0;
  }
}
