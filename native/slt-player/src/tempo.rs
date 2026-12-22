//! Streaming waveform-similarity overlap-add with a windowed sinc resampler.
//! The overlap search shares grain positions across channels to preserve stereo imaging.

pub const BLOCK: usize = 2048;
const KERNEL: usize = 32;
const PHASES: usize = 128;

#[derive(Clone, Copy)]
pub enum Pitch {
    Preserve,
    FollowTempo,
    Independent(f64),
}

pub struct Tempo {
    channels: usize,
    ring: Vec<f32>,
    slots: usize,
    first: u64,
    received: u64,
    ended: bool,
    delivered: u64,
    speed: f64,
    pitch: f64,
    hop: usize,
    search: u64,
    scan: usize,
    analysis: u64,
    kernel: Vec<f32>,
    taps: usize,
    fade: Vec<f32>,
    grain: Vec<f32>,
    previous: Vec<f32>,
    cursor: usize,
}

impl Tempo {
    pub fn new(rate: u32, channels: usize, speed: f64, pitch: Pitch) -> Option<Self> {
        if !(8000..=192000).contains(&rate)
            || !(1..=8).contains(&channels)
            || !(0.25..=4.).contains(&speed)
        {
            return None;
        }
        let pitch = match pitch {
            Pitch::Preserve => 1.,
            Pitch::FollowTempo => speed,
            Pitch::Independent(semitones) if (-12.5..=12.5).contains(&semitones) => {
                2_f64.powf(semitones / 12.)
            }
            Pitch::Independent(_) => return None,
        };
        Some(Self::with_ratios::<KERNEL>(rate, channels, speed, pitch))
    }

    pub(crate) fn output_resampler(input_rate: u32, output_rate: u32, channels: usize) -> Self {
        let ratio = f64::from(input_rate) / f64::from(output_rate);
        Self::with_ratios::<128>(input_rate, channels, ratio, ratio)
    }

    fn with_ratios<const TAPS: usize>(rate: u32, channels: usize, speed: f64, pitch: f64) -> Self {
        let (hop, search) = if speed == pitch {
            (0, 0)
        } else {
            (
                (rate as usize / 50).max(64),
                (rate as u64 * 8 / 1000).max(8),
            )
        };
        let slots = (8 * hop + 4 * search as usize + BLOCK * 2 + TAPS * 2).next_power_of_two();
        let fade = (0..hop)
            .map(|i| 0.5 - 0.5 * (std::f32::consts::PI * (i as f32 + 0.5) / hop as f32).cos())
            .collect();
        Self {
            channels,
            ring: vec![0.; slots * channels],
            slots,
            first: 0,
            received: 0,
            ended: false,
            delivered: 0,
            speed,
            pitch,
            hop,
            search,
            scan: (rate as usize / 6000).max(1),
            analysis: 0,
            kernel: if pitch == 1. {
                Vec::new()
            } else {
                sinc::<TAPS>(pitch).into_flattened()
            },
            taps: TAPS,
            fade,
            grain: vec![0.; hop * channels],
            previous: vec![0.; hop * channels],
            cursor: hop,
        }
    }

    /// The caller keeps any unconsumed input and retries after reading output.
    pub fn push(&mut self, interleaved: &[f32]) -> usize {
        if self.ended || !interleaved.len().is_multiple_of(self.channels) {
            return 0;
        }
        let space = self.slots - (self.received - self.first) as usize;
        let frames = (interleaved.len() / self.channels).min(space);
        for frame in interleaved[..frames * self.channels].chunks_exact(self.channels) {
            let index = self.index(self.received, 0);
            for (slot, value) in self.ring[index..index + self.channels]
                .iter_mut()
                .zip(frame)
            {
                *slot = if value.is_finite() {
                    value.clamp(-8., 8.)
                } else {
                    0.
                };
            }
            self.received += 1;
        }
        frames
    }

    /// Flushes the tail and preserves the source duration divided by playback speed.
    pub fn finish(&mut self) {
        self.ended = true;
    }

    pub fn read(&mut self, output: &mut [f32]) -> usize {
        let remaining = (self.received as f64 / self.speed).round() as u64 - self.delivered;
        let frames = (output.len() / self.channels).min(remaining as usize);
        if self.pitch == self.speed {
            return self.read_resampled(output, frames);
        }
        let mut written = 0;
        while written < frames {
            if self.cursor == self.hop && !self.next_grain() {
                break;
            }
            let count = (frames - written).min(self.hop - self.cursor);
            let source = self.cursor * self.channels;
            let destination = written * self.channels;
            let samples = count * self.channels;
            output[destination..destination + samples]
                .copy_from_slice(&self.grain[source..source + samples]);
            self.cursor += count;
            written += count;
            self.delivered += count as u64;
        }
        written
    }

    fn read_resampled(&mut self, output: &mut [f32], frames: usize) -> usize {
        let mut written = 0;
        while written < frames && self.ready(self.delivered) {
            let start = written * self.channels;
            self.resample(self.delivered, &mut output[start..start + self.channels]);
            written += 1;
            self.delivered += 1;
        }
        self.discard_before(self.delivered);
        written
    }

    fn next_grain(&mut self) -> bool {
        let expected = self.analysis_position();
        let width = (2 * self.hop) as u64;
        let extent = if self.analysis == 0 { 0 } else { self.search };
        let reachable = (self.received as f64 / self.pitch).ceil() as u64;
        let last = reachable.saturating_sub(width);
        let candidate_end = expected + extent;
        if !self.ended && !self.ready(candidate_end + width - 1) {
            return false;
        }
        let low = expected.saturating_sub(extent).min(last);
        let high = candidate_end.min(last);
        let preferred = expected.clamp(low, high);
        let chosen = if self.analysis == 0 {
            preferred
        } else {
            self.align(low, high, preferred)
        };
        let mut frame = [0.; 8];
        for i in 0..self.hop {
            self.resample(chosen + i as u64, &mut frame[..self.channels]);
            let offset = i * self.channels;
            let mix = if self.analysis == 0 { 1. } else { self.fade[i] };
            for (channel, sample) in frame[..self.channels].iter().enumerate() {
                let previous = self.previous[offset + channel];
                self.grain[offset + channel] = previous + (sample - previous) * mix;
            }
            self.resample(chosen + (i + self.hop) as u64, &mut frame[..self.channels]);
            self.previous[offset..offset + self.channels].copy_from_slice(&frame[..self.channels]);
        }
        self.analysis += self.hop as u64;
        self.cursor = 0;
        let keep = self
            .analysis_position()
            .saturating_sub(self.search)
            .min(last);
        self.discard_before(keep);
        true
    }

    fn analysis_position(&self) -> u64 {
        (self.analysis as f64 * (self.speed / self.pitch)).round() as u64
    }

    fn align(&self, low: u64, high: u64, preferred: u64) -> u64 {
        let mut best = (f64::NEG_INFINITY, preferred);
        let step = (self.scan / 2).max(1);
        let score = |best: &mut (f64, u64), candidate: u64| {
            let (mut dot, mut a, mut b) = (0_f64, 1e-12, 1e-12);
            for i in (0..self.hop).step_by(self.scan) {
                let input = (candidate + i as u64) as f64 * self.pitch;
                let index = input.floor() as i64;
                let fraction = input.fract() as f32;
                for channel in 0..self.channels {
                    let x = self.previous[i * self.channels + channel] as f64;
                    let p = self.sample(index, channel);
                    let q = self.sample(index + 1, channel);
                    let y = (p + (q - p) * fraction) as f64;
                    dot += x * y;
                    a += x * x;
                    b += y * y;
                }
            }
            let value = dot / (a * b).sqrt() - candidate.abs_diff(preferred) as f64 * 0.000_001;
            if value > best.0 {
                *best = (value, candidate);
            }
        };
        for candidate in (low..=high).step_by(step) {
            score(&mut best, candidate);
        }
        score(&mut best, preferred);
        let around = best.1;
        // Refine between coarse steps at high sample rates.
        if step > 1 {
            let start = around.saturating_sub(step as u64 - 1).max(low);
            let end = (around + step as u64 - 1).min(high);
            for candidate in start..=end {
                score(&mut best, candidate);
            }
        }
        best.1
    }

    fn discard_before(&mut self, shifted: u64) {
        let input = (shifted as f64 * self.pitch).floor() as u64;
        self.first = self.first.max(
            input
                .saturating_sub((self.taps / 2) as u64)
                .min(self.received),
        );
    }

    fn ready(&self, shifted: u64) -> bool {
        self.ended
            || (shifted as f64 * self.pitch).floor() as u64 + (self.taps / 2) as u64
                <= self.received.saturating_sub(1)
    }

    fn resample(&self, shifted: u64, frame: &mut [f32]) {
        if self.pitch == 1. {
            for (channel, sample) in frame.iter_mut().enumerate() {
                *sample = self.sample(shifted as i64, channel);
            }
            return;
        }
        let position = shifted as f64 * self.pitch;
        let start = position.floor() as i64 - (self.taps / 2 - 1) as i64;
        let phase = (position.fract() * PHASES as f64) as usize;
        frame.fill(0.);
        for (tap, coefficient) in self.kernel[phase * self.taps..][..self.taps]
            .iter()
            .enumerate()
        {
            for (channel, value) in frame.iter_mut().enumerate() {
                *value += self.sample(start + tap as i64, channel) * coefficient;
            }
        }
    }

    #[inline]
    fn index(&self, frame: u64, channel: usize) -> usize {
        (frame as usize & (self.slots - 1)) * self.channels + channel
    }

    #[inline]
    fn sample(&self, frame: i64, channel: usize) -> f32 {
        let valid = frame.max(0) as u64;
        debug_assert!(valid >= self.first, "tempo input history discarded early");
        self.ring[self.index(valid.min(self.received - 1), channel)]
    }
}

fn sinc<const TAPS: usize>(pitch: f64) -> Vec<[f32; TAPS]> {
    let cutoff = 0.92 / pitch.max(1.);
    (0..PHASES)
        .map(|phase| {
            let fraction = phase as f64 / PHASES as f64;
            let mut weights = [0.; TAPS];
            let mut sum = 0.;
            for (i, weight) in weights.iter_mut().enumerate() {
                let x = i as f64 - (TAPS / 2 - 1) as f64 - fraction;
                let arg = std::f64::consts::PI * cutoff * x;
                let window_arg = std::f64::consts::TAU * x / TAPS as f64;
                let window = 0.42 + 0.5 * window_arg.cos() + 0.08 * (2. * window_arg).cos();
                let value = cutoff
                    * if arg.abs() < 1e-9 {
                        1.
                    } else {
                        arg.sin() / arg
                    }
                    * window;
                *weight = value as f32;
                sum += value;
            }
            weights.iter_mut().for_each(|weight| *weight /= sum as f32);
            weights
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stream(rate: u32, speed: f64, pitch: Pitch, frames: usize, frequency: f64) -> Vec<f32> {
        let mut engine = Tempo::new(rate, 2, speed, pitch).unwrap();
        let mut source = [0.; 2 * 997];
        let mut output = [0.; 2 * 773];
        let mut finished = Vec::new();
        let mut at = 0;
        loop {
            let batch = (frames - at).min(source.len() / 2);
            for (i, pair) in source[..batch * 2]
                .as_chunks_mut::<2>()
                .0
                .iter_mut()
                .enumerate()
            {
                let wave =
                    (std::f64::consts::TAU * frequency * (at + i) as f64 / rate as f64).sin();
                pair[0] = (0.7 * wave) as f32;
                pair[1] = -pair[0];
            }
            let consumed = engine.push(&source[..batch * 2]);
            at += consumed;
            if at == frames {
                engine.finish();
            }
            let produced = engine.read(&mut output);
            for pair in output[..produced * 2].as_chunks::<2>().0 {
                assert!(pair[0].is_finite() && (pair[0] + pair[1]).abs() < 1e-5);
                finished.push(pair[0]);
            }
            if at == frames && produced == 0 {
                break;
            }
            assert!(consumed > 0 || produced > 0, "stream stalled at {at}");
        }
        assert_eq!(finished.len(), (frames as f64 / speed).round() as usize);
        finished
    }

    /// The FFT of the center of the signal excludes startup and tail transients.
    fn peak(samples: &[f32], rate: u32) -> f64 {
        let size = 8192;
        let middle = samples.len() / 2 - size / 2;
        let mut bins = vec![(0_f64, 0_f64); size];
        for (i, sample) in samples[middle..middle + size].iter().enumerate() {
            let boxcar = (std::f64::consts::TAU * i as f64 / size as f64).cos();
            let target = i.reverse_bits() >> (usize::BITS - size.ilog2());
            bins[target].0 = *sample as f64 * (0.5 - 0.5 * boxcar);
        }
        let mut length = 2;
        while length <= size {
            for block in bins.chunks_exact_mut(length) {
                let (even, odd) = block.split_at_mut(length / 2);
                for (i, (a, b)) in even.iter_mut().zip(odd).enumerate() {
                    let angle = -std::f64::consts::TAU * i as f64 / length as f64;
                    let (sin, cos) = angle.sin_cos();
                    let t = (b.0 * cos - b.1 * sin, b.0 * sin + b.1 * cos);
                    *b = (a.0 - t.0, a.1 - t.1);
                    *a = (a.0 + t.0, a.1 + t.1);
                }
            }
            length *= 2;
        }
        let power = |i: usize| bins[i].0.hypot(bins[i].1).max(1e-12).ln();
        let bin = (1..size / 2)
            .max_by(|a, b| power(*a).total_cmp(&power(*b)))
            .unwrap();
        let (left, top, right) = (power(bin - 1), power(bin), power(bin + 1));
        let adjust = 0.5 * (left - right) / (left - 2. * top + right);
        (bin as f64 + adjust) * rate as f64 / size as f64
    }

    #[test]
    fn measures_pitch_and_duration_at_the_requested_rates() {
        for (rate, mode, frequency) in [
            (1., Pitch::Independent(12.), 880.),
            (1., Pitch::Independent(-12.), 220.),
            (0.5, Pitch::Preserve, 440.),
            (0.25, Pitch::Preserve, 440.),
            (2., Pitch::Preserve, 440.),
            (3., Pitch::Preserve, 440.),
            (4., Pitch::Preserve, 440.),
            (0.5, Pitch::FollowTempo, 220.),
            (2., Pitch::FollowTempo, 880.),
            (0.5, Pitch::Independent(12.), 880.),
        ] {
            // Debug runs exercise the same streaming boundaries on a shorter fixture.
            let seconds = if cfg!(debug_assertions) { 2 } else { 40 };
            let expected = stream(48000, rate, mode, 48000 * seconds, 440.);
            let measured = peak(&expected, 48000);
            assert!(
                (frequency * 0.99..=frequency * 1.01).contains(&measured),
                "speed {rate}: {measured} Hz, wanted {frequency} Hz"
            );
        }
    }

    #[test]
    fn short_and_empty_sources_finish_without_overrunning() {
        for speed in [0.25, 0.93, 1., 4.] {
            for length in [0, 1, 15, 1027, 2047] {
                stream(8000, speed, Pitch::Independent(7.3), length, 490.);
            }
        }
        assert!(Tempo::new(48000, 0, 1., Pitch::Preserve).is_none());
        assert!(Tempo::new(48000, 2, f64::NAN, Pitch::Preserve).is_none());
        assert!(Tempo::new(48000, 2, 1., Pitch::Independent(f64::INFINITY)).is_none());
    }
}
