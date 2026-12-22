use crate::sound::Sound;

pub const BANDS: [f32; 10] = [
    31., 62., 125., 250., 500., 1000., 2000., 4000., 8000., 16000.,
];

#[derive(Clone, Copy, Default)]
struct Filter {
    coefficients: [f32; 5],
    state: [[f32; 2]; 2],
}

impl Filter {
    fn process(&mut self, input: f32, channel: usize) -> f32 {
        let [b0, b1, b2, a1, a2] = self.coefficients;
        let [s1, s2] = self.state[channel];
        let output = b0 * input + s1;
        self.state[channel] = [b1 * input - a1 * output + s2, b2 * input - a2 * output];
        output
    }
}

/// Stereo playback EQ, balance, gain, linked sample-peak protection and meters.
/// No allocation or locking on the audio path. Mix-in ramps hide coefficient
/// changes; continuous gain and balance changes use independent smoothing.
pub struct StereoDsp {
    rate: f32,
    smoothing: f32,
    release: f32,
    gain: [f32; 2],
    target: [f32; 2],
    limiter: f32,
    sound: Sound,
    enabled: bool,
    filters: [Filter; 10],
    bands: [f32; 10],
    mix: [f32; 10],
    next_band: [Option<f32>; 10],
}

impl StereoDsp {
    pub fn new(sample_rate: u32) -> Option<Self> {
        if !(8000..=192000).contains(&sample_rate) {
            return None;
        }
        let rate = sample_rate as f32;
        Some(Self {
            rate,
            smoothing: 1. - (-1. / (0.01 * rate)).exp(),
            release: 1. - (-1. / (0.08 * rate)).exp(),
            gain: [1.; 2],
            target: [1.; 2],
            limiter: 1.,
            sound: Sound::new(rate),
            enabled: true,
            filters: [Filter::default(); 10],
            bands: [0.; 10],
            mix: [0.; 10],
            next_band: [None; 10],
        })
    }

    pub fn set_band(&mut self, band: usize, db: f32) -> bool {
        if band >= BANDS.len() || !(-12. ..=12.).contains(&db) || BANDS[band] >= self.rate * 0.5 {
            return false;
        }
        self.next_band[band] = (db != self.bands[band]).then_some(db);
        true
    }

    pub fn set_gain(&mut self, db: f32, balance: f32) -> bool {
        if !(-60. ..=12.).contains(&db) || !(-1. ..=1.).contains(&balance) {
            return false;
        }
        let gain = 10_f32.powf(db / 20.);
        self.target = [gain * (1. - balance.max(0.)), gain * (1. + balance.min(0.))];
        true
    }

    pub fn options(
        &mut self,
        route: u32,
        width: f32,
        compression: f32,
        crossfeed: f32,
        enabled: bool,
    ) -> bool {
        if !self.sound.configure(route, width, compression, crossfeed) {
            return false;
        }
        if enabled && !self.enabled {
            self.flush();
        }
        self.enabled = enabled;
        true
    }

    pub fn flush(&mut self) {
        self.sound.flush();
        self.limiter = 1.;
        self.gain = self.target;
        for filter in &mut self.filters {
            filter.state = [[0.; 2]; 2];
        }
    }

    /// Returns peak and RMS in linear amplitude over the processed frames.
    pub fn process(&mut self, frames: &mut [[f32; 2]]) -> [f32; 2] {
        if !self.enabled {
            return [0.; 2];
        }
        let mut peak = 0_f32;
        let mut energy = 0.;
        for frame in frames.iter_mut() {
            for sample in frame.iter_mut() {
                *sample = if sample.is_finite() {
                    sample.clamp(-8., 8.)
                } else {
                    0.
                };
            }
            for (band, frequency) in BANDS.iter().enumerate() {
                if let Some(db) = self.next_band[band] {
                    self.mix[band] = (self.mix[band] - self.smoothing).max(0.);
                    if self.mix[band] == 0. {
                        self.bands[band] = db;
                        self.filters[band] = Filter {
                            coefficients: coefficients(self.rate, *frequency, db),
                            ..Filter::default()
                        };
                        self.next_band[band] = None;
                    }
                } else if self.bands[band] != 0. {
                    self.mix[band] = (self.mix[band] + self.smoothing).min(1.);
                }
                if self.mix[band] != 0. {
                    for (channel, sample) in frame.iter_mut().enumerate() {
                        let wet = self.filters[band].process(*sample, channel);
                        *sample += (wet - *sample) * self.mix[band];
                    }
                }
            }
            self.sound.process(frame);
            for (channel, sample) in frame.iter_mut().enumerate() {
                self.gain[channel] += (self.target[channel] - self.gain[channel]) * self.smoothing;
                *sample *= self.gain[channel];
            }
            let amplitude = frame[0].abs().max(frame[1].abs());
            self.limiter = (self.limiter + (1. - self.limiter) * self.release)
                .min(0.999 / amplitude.max(0.999));
            for sample in frame.iter_mut() {
                *sample *= self.limiter;
                peak = peak.max(sample.abs());
                energy += *sample * *sample;
            }
        }
        [peak, (energy / (frames.len().max(1) as f32 * 2.)).sqrt()]
    }
}

fn coefficients(rate: f32, frequency: f32, db: f32) -> [f32; 5] {
    let a = 10_f32.powf(db / 40.);
    let (sin, cos) = (std::f32::consts::TAU * frequency / rate).sin_cos();
    let alpha = sin / (2. * 1.4);
    let a0 = 1. + alpha / a;
    let b1 = -2. * cos / a0;
    [
        (1. + alpha * a) / a0,
        b1,
        (1. - alpha * a) / a0,
        b1,
        (1. - alpha / a) / a0,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn boosting_center_band_and_balancing_channels_is_measurable() {
        let mut dsp = StereoDsp::new(48000).unwrap();
        assert!(dsp.set_band(5, 6.));
        assert!(dsp.set_gain(0., 1.));
        let mut frames: Vec<_> = (0..48000)
            .map(|i| [0.2 * (i as f32 * std::f32::consts::TAU / 48.).sin(); 2])
            .collect();
        let [peak, _] = dsp.process(&mut frames);
        assert!((0.39..0.41).contains(&peak));
        assert!(frames[24000..].iter().all(|frame| frame[0].abs() < 0.001));
    }

    #[test]
    fn protects_linked_output_and_checks_parameters() {
        for rate in [8000, 44100, 48000, 96000, 192000] {
            let mut dsp = StereoDsp::new(rate).unwrap();
            assert!(!dsp.set_band(0, f32::NAN));
            assert!(!dsp.set_gain(0., f32::INFINITY));
            assert!(dsp.set_gain(12., 0.));
            dsp.flush();
            let mut frames = [[1., 0.5]; 128];
            let [peak, rms] = dsp.process(&mut frames);
            assert!((0.998..=1.).contains(&peak));
            assert!((0.78..0.80).contains(&rms));
            assert!((frames[70][0] / frames[70][1] - 2.).abs() < 1e-6);
        }
    }
}
