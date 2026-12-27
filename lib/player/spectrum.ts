import { ALL_FORMATS, HLS, AudioSampleSink, BlobSource, Input, type AudioSample } from "mediabunny";

const SIZE = 1024;
const FLOOR = -72;

/** FFT de potência de dois, no lugar. */
export function fft(re: Float32Array, im: Float32Array) {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) { [re[i], re[j]] = [re[j], re[i]]; [im[i], im[j]] = [im[j], im[i]]; }
  }
  for (let size = 2; size <= n; size <<= 1) {
    const angle = -2 * Math.PI / size;
    for (let start = 0; start < n; start += size) {
      for (let k = 0; k < size / 2; k++) {
        const cos = Math.cos(angle * k), sin = Math.sin(angle * k);
        const a = start + k, b = a + size / 2;
        const x = re[b] * cos - im[b] * sin, y = re[b] * sin + im[b] * cos;
        re[b] = re[a] - x; im[b] = im[a] - y;
        re[a] += x; im[a] += y;
      }
    }
  }
}

/** Barras de 0 a 1, em escala logarítmica de 40 Hz a 16 kHz, de uma janela de som mono. */
export function spectrumBars(window: Float32Array, rate: number, bars: Float32Array) {
  const n = window.length;
  const re = new Float32Array(n), im = new Float32Array(n);
  for (let i = 0; i < n; i++) re[i] = window[i] * (.5 - .5 * Math.cos(2 * Math.PI * i / (n - 1)));
  fft(re, im);
  const top = Math.min(16000, rate / 2);
  const edge = (band: number) => 40 * (top / 40) ** (band / bars.length) * n / rate;
  for (let band = 0; band < bars.length; band++) {
    const from = Math.max(1, Math.floor(edge(band))), to = Math.min(n / 2, Math.max(from + 1, Math.ceil(edge(band + 1))));
    let peak = 0;
    for (let bin = from; bin < to; bin++) peak = Math.max(peak, Math.hypot(re[bin], im[bin]));
    const db = 20 * Math.log10(peak * 4 / n + 1e-9);
    bars[band] = Math.min(1, Math.max(0, 1 - db / FLOOR));
  }
}

/**
 * O som real do arquivo na posição que está tocando, por uma segunda leitura à parte. A reprodução
 * não passa pelo Web Audio: nada muda no som, nem na tela apagada, e não depende de um toque antes.
 */
export class SpectrumFollower {
  #input: Input;
  #samples?: AsyncGenerator<AudioSample, void, unknown>;
  #blocks: { at: number; end: number; rate: number; pcm: Float32Array }[] = [];
  #first = 0;
  #position = 0;
  #ended = false;
  #closed = false;
  #wake?: () => void;

  constructor(file: File) {
    this.#input = new Input({ formats: ALL_FORMATS.filter((format) => format !== HLS), source: new BlobSource(file) });
  }

  /** Falso quando este navegador não decodifica o som do arquivo. */
  async open(track?: number): Promise<boolean> {
    try {
      const tracks = await this.#input.getAudioTracks();
      const chosen = tracks.find((entry) => entry.id === track) ?? await this.#input.getPrimaryAudioTrack();
      if (!chosen || !await chosen.canDecode() || this.#closed) return false;
      this.#first = await chosen.getFirstTimestamp();
      void this.#follow(new AudioSampleSink(chosen)).catch(() => { this.#ended = true; });
      return true;
    } catch { return false; }
  }

  async #follow(sink: AudioSampleSink) {
    while (!this.#closed) {
      const last = this.#blocks.at(-1);
      const away = last ? this.#position < this.#blocks[0].at - .05 || this.#position > last.end + 1.5 : true;
      if (away) {
        await this.#samples?.return();
        this.#blocks = [];
        this.#ended = false;
        this.#samples = sink.samples(this.#first + this.#position);
      } else if (this.#ended || last!.end > this.#position + 1) {
        await new Promise<void>((resolve) => { this.#wake = resolve; });
        continue;
      }
      const { value: sample, done } = await this.#samples!.next();
      if (done || !sample) {
        this.#ended = true;
        if (!this.#blocks.length) this.#blocks.push({ at: this.#position, end: this.#position, rate: 48000, pcm: new Float32Array(0) });
        continue;
      }
      try {
        const pcm = new Float32Array(sample.numberOfFrames);
        const channel = new Float32Array(sample.numberOfFrames);
        const channels = Math.min(2, sample.numberOfChannels);
        for (let index = 0; index < channels; index++) {
          sample.copyTo(channel, { planeIndex: index, format: "f32-planar" });
          for (let i = 0; i < pcm.length; i++) pcm[i] += channel[i] / channels;
        }
        const at = sample.timestamp - this.#first;
        this.#blocks.push({ at, end: at + sample.duration, rate: sample.sampleRate, pcm });
      } finally { sample.close(); }
      while (this.#blocks.length > 1 && this.#blocks[0].end < this.#position - .5) this.#blocks.shift();
    }
    await this.#samples?.return();
  }

  /** Preenche as barras com o som na posição; falso enquanto o trecho ainda não chegou. */
  read(position: number, bars: Float32Array): boolean {
    this.#position = Math.max(0, position);
    this.#wake?.();
    this.#wake = undefined;
    const index = this.#blocks.findIndex((block) => block.pcm.length > 0 && block.at <= position && block.end > position);
    if (index < 0) return false;
    const { rate, at } = this.#blocks[index];
    const window = new Float32Array(SIZE);
    let offset = Math.floor((position - at) * rate), filled = 0;
    for (let i = index; i < this.#blocks.length && filled < SIZE; i++) {
      const part = this.#blocks[i].pcm.subarray(offset, offset + SIZE - filled);
      window.set(part, filled);
      filled += part.length;
      offset = 0;
    }
    spectrumBars(window, rate, bars);
    return true;
  }

  close() {
    this.#closed = true;
    this.#wake?.();
    this.#input.dispose();
  }
}
