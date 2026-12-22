use crate::tempo::{BLOCK, Pitch, Tempo};

pub const OUTPUT_RATES: [u32; 4] = [44_100, 48_000, 96_000, 192_000];

/// A conversão de taxa só é criada quando a saída difere da fonte. Os buffers
/// ficam com a sessão e a cauda dos dois estágios é drenada antes de concluir.
pub struct PlaybackPcm {
    tempo: Tempo,
    ended: bool,
    rate: Option<OutputRate>,
}

struct OutputRate {
    converter: Tempo,
    scratch: Vec<f32>,
    channels: usize,
    pending: usize,
    first: usize,
    draining: bool,
}

impl PlaybackPcm {
    pub fn new(
        input_rate: u32,
        output_rate: u32,
        channels: usize,
        speed: f64,
        pitch: Pitch,
    ) -> Option<Self> {
        if output_rate != 0 && !OUTPUT_RATES.contains(&output_rate) {
            return None;
        }
        let tempo = Tempo::new(input_rate, channels, speed, pitch)?;
        let rate = if output_rate == 0 || output_rate == input_rate {
            None
        } else {
            Some(OutputRate {
                converter: Tempo::output_resampler(input_rate, output_rate, channels),
                scratch: vec![0.; BLOCK * channels],
                channels,
                pending: 0,
                first: 0,
                draining: false,
            })
        };
        Some(Self {
            tempo,
            ended: false,
            rate,
        })
    }

    pub fn push(&mut self, frames: &[f32]) -> usize {
        self.tempo.push(frames)
    }

    pub fn finish(&mut self) {
        self.ended = true;
        self.tempo.finish();
    }

    pub fn read(&mut self, output: &mut [f32]) -> usize {
        let Some(rate) = &mut self.rate else {
            return self.tempo.read(output);
        };
        let channels = rate.channels;
        loop {
            let frames = rate.converter.read(output);
            if frames > 0 || rate.draining || output.len() < channels {
                return frames;
            }
            if rate.pending == 0 {
                rate.pending = self.tempo.read(&mut rate.scratch);
                rate.first = 0;
                if rate.pending == 0 {
                    if !self.ended {
                        return 0;
                    }
                    rate.converter.finish();
                    rate.draining = true;
                    continue;
                }
            }
            let end = rate.first + rate.pending * channels;
            let accepted = rate.converter.push(&rate.scratch[rate.first..end]);
            if accepted == 0 {
                return 0;
            }
            rate.pending -= accepted;
            rate.first += accepted * channels;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn render(source: u32, target: u32, frequency: f64, speed: f64) -> Vec<[f32; 2]> {
        let mut pipe = PlaybackPcm::new(source, target, 2, speed, Pitch::Preserve).unwrap();
        let signal: Vec<[f32; 2]> = (0..source / 5)
            .map(|frame| {
                let sample = (std::f64::consts::TAU * frequency * f64::from(frame)
                    / f64::from(source))
                .sin() as f32
                    * 0.6;
                [sample, -sample * 0.5]
            })
            .collect();
        let mut output = Vec::new();
        let mut block = [[0.; 2]; 287];
        let mut position = 0;
        loop {
            let stop = (position + 471).min(signal.len());
            let accepted = pipe.push(signal[position..stop].as_flattened());
            position += accepted;
            if position == signal.len() {
                pipe.finish();
            }
            let written = pipe.read(block.as_flattened_mut());
            output.extend_from_slice(&block[..written]);
            if accepted == 0 && written == 0 {
                assert_eq!(position, signal.len());
                break;
            }
        }
        output
    }

    #[test]
    fn mantem_duracao_tom_e_relacao_estereo_nas_quatro_taxas() {
        for target in OUTPUT_RATES {
            let output = render(48_000, target, 440., 0.5);
            assert_eq!(output.len(), (target * 2 / 5) as usize);
            let section = &output[target as usize / 20..output.len() - target as usize / 20];
            let periods = section
                .windows(2)
                .filter(|pair| pair[0][0] <= 0. && pair[1][0] > 0.)
                .count();
            let hz = periods as f64 * f64::from(target) / section.len() as f64;
            assert!((435. ..=445.).contains(&hz), "{target} Hz: {hz} Hz");
            assert!(
                section
                    .iter()
                    .all(|frame| (frame[0] + frame[1] * 2.).abs() < 1e-6)
            );
        }
    }

    #[test]
    fn atenua_alias_na_saida_de_44100_a_partir_de_192000() {
        let pcm = render(192_000, 44_100, 35_000., 1.);
        let peak = pcm[200..pcm.len() - 200]
            .iter()
            .map(|frame| frame[0].abs())
            .fold(0., f32::max);
        assert!(peak < 0.004, "pico do alias: {peak}");
        assert!(PlaybackPcm::new(48_000, 11_025, 2, 1., Pitch::Preserve).is_none());
    }
}
