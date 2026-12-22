/* global AudioWorkletProcessor, registerProcessor, sampleRate */

const frames = 2048;
const bytes = (frames + 1) * 8;

class SltStereo extends AudioWorkletProcessor {
  constructor({ processorOptions }) {
    super();
    this.api = new WebAssembly.Instance(processorOptions.module).exports;
    if (this.api.slt_player_abi() !== 1) throw new Error("SLT Player ABI");
    this.state = this.api.slt_player_dsp_new(sampleRate);
    this.buffer = this.api.slt_player_alloc(bytes);
    if (!this.state || !this.buffer) throw new Error("SLT Player DSP allocation");
    this.samples = new Float32Array(this.api.memory.buffer, this.buffer, bytes / 4);
    this.tick = 0;
    this.enabled = true;
    this.meters = true;
    this.port.onmessage = ({ data }) => {
      if (!this.state) return;
      if (data.close) {
        this.api.slt_player_dsp_drop(this.state);
        this.api.slt_player_free(this.buffer, bytes);
        this.state = 0;
      } else if (data.flush) {
        this.api.slt_player_dsp_flush(this.state);
      } else if (data.sound) {
        const { route, width, compression, crossfeed, gain, balance, enabled, meters } = data.sound;
        if (this.api.slt_player_dsp_options(this.state, route, width, compression, crossfeed, Number(enabled))) {
          this.enabled = enabled;
          this.meters = meters;
          this.api.slt_player_dsp_gain(this.state, gain, balance);
        }
      } else if (data.band !== undefined) {
        this.api.slt_player_dsp_band(this.state, data.band, data.db);
      } else {
        this.api.slt_player_dsp_gain(this.state, data.gain, data.balance);
      }
    };
    this.port.postMessage({ ready: true });
  }

  process(inputs, outputs) {
    if (!this.state) return false;
    const [left, right = left] = inputs[0];
    const [outLeft, outRight] = outputs[0];
    const count = outLeft.length;
    if (!left) return true;
    if (!this.enabled || count > frames) {
      outLeft.set(left);
      outRight.set(right);
      return true;
    }
    for (let i = 0; i < count; ++i) {
      this.samples[i * 2] = left[i];
      this.samples[i * 2 + 1] = right[i];
    }
    if (this.api.slt_player_dsp_process(this.state, this.buffer, count) !== 1) return true;
    for (let i = 0; i < count; ++i) {
      outLeft[i] = this.samples[i * 2];
      outRight[i] = this.samples[i * 2 + 1];
    }
    this.tick += count;
    if (this.meters && this.tick >= sampleRate / 12) {
      this.tick = 0;
      this.port.postMessage({ peak: this.samples[count * 2], rms: this.samples[count * 2 + 1] });
    }
    return true;
  }
}

registerProcessor("slt-player-stereo", SltStereo);
