const BLEND: f32 = std::f32::consts::FRAC_1_SQRT_2;

#[derive(Clone, Copy)]
pub struct StereoMix {
    channels: usize,
    center: f32,
    lfe: f32,
    headroom: f32,
}

impl StereoMix {
    pub fn new(channels: usize, center: f32, lfe: f32) -> Option<Self> {
        if !matches!(channels, 1 | 2 | 3 | 4 | 5 | 6 | 8) || !center.is_finite() || !lfe.is_finite()
        {
            return None;
        }
        let center = center.clamp(0., 2.);
        let lfe = if matches!(channels, 6 | 8) {
            lfe.clamp(0., 1.) * 0.5
        } else {
            0.
        };
        let extra = match channels {
            1 | 2 => 0.,
            3 => center.max(1.),
            4 => 1.,
            5 | 6 => 1. + center.max(1.),
            8 => 2. + center.max(1.),
            _ => unreachable!(),
        };
        Some(Self {
            channels,
            center,
            lfe,
            headroom: 1. / (1. + extra * BLEND + lfe),
        })
    }

    // PCM em ordem SMPTE. Centro e canais de ambiente entram a −3 dB e
    // o LFE a −6 dB quando habilitado. A folga é fixa para sinal correlacionado.
    fn frame(self, samples: &[f32]) -> [f32; 2] {
        let get = |i: usize| {
            let value = samples[i];
            if value.is_finite() { value } else { 0. }
        };
        let (center, l, r, lfe) = match self.channels {
            1 => return [get(0); 2],
            2 => return [get(0), get(1)],
            3 => (get(2), 0., 0., 0.),
            4 => (0., get(2), get(3), 0.),
            5 => (get(2), get(3), get(4), 0.),
            6 => (get(2), get(4), get(5), get(3)),
            8 => (get(2), get(4) + get(6), get(5) + get(7), get(3)),
            _ => unreachable!(),
        };
        let common = BLEND * self.center * center + self.lfe * lfe;
        [
            (get(0) + BLEND * l + common) * self.headroom,
            (get(1) + BLEND * r + common) * self.headroom,
        ]
    }

    pub fn write(self, input: &[f32], output: &mut [[f32; 2]]) -> bool {
        if input.len() != output.len().saturating_mul(self.channels) {
            return false;
        }
        for (source, target) in input.chunks_exact(self.channels).zip(output) {
            *target = self.frame(source);
        }
        true
    }

    pub fn in_place(self, buffer: &mut [f32], frames: usize) -> bool {
        if buffer.len() < frames.saturating_mul(self.channels.max(2)) {
            return false;
        }
        if self.channels == 1 {
            for index in (0..frames).rev() {
                let frame = self.frame(&buffer[index..index + 1]);
                buffer[index * 2..index * 2 + 2].copy_from_slice(&frame);
            }
        } else {
            for index in 0..frames {
                let offset = index * self.channels;
                let frame = self.frame(&buffer[offset..offset + self.channels]);
                buffer[index * 2..index * 2 + 2].copy_from_slice(&frame);
            }
        }
        true
    }
}

#[cfg(test)]
pub fn stereo(input: &[f32], channels: usize, output: &mut [[f32; 2]]) -> bool {
    StereoMix::new(channels, 1., 0.).is_some_and(|mix| mix.write(input, output))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn downmix_51_em_pcm_correlacionado_com_folga_e_lfe_isolado() {
        let mut result = [[0.; 2]; 3];
        assert!(stereo(
            &[
                1., 1., 1., 1., 1., 1., 0., 0., 0., 1., 0., 0., 0., 0., 0., 0., 1., 0.,
            ],
            6,
            &mut result,
        ));
        assert!((result[0][0] - 1.).abs() < 1e-6);
        assert_eq!(result[1], [0.; 2]);
        assert!(result[2][0] > 0.29 && result[2][1] == 0.);
    }

    #[test]
    fn regula_centro_e_lfe_reais_em_pcm_intercalado() {
        let input = [0., 0., 1., 0., 0., 0., 0., 0., 0., 1., 0., 0.];
        let mut output = input;
        assert!(StereoMix::new(6, 0., 1.).unwrap().in_place(&mut output, 2));
        assert_eq!(output[..2], [0., 0.]);
        assert!((output[2] - 0.5 / (1.5 + 2. * BLEND)).abs() < 1e-6);
        assert_eq!(output[2], output[3]);
        assert!(
            StereoMix::new(6, 2., 0.)
                .unwrap()
                .write(&input, &mut [[0.; 2]; 2])
        );

        let mut mono = [0.3, -0.5, 0., 0.];
        assert!(StereoMix::new(1, 1., 0.).unwrap().in_place(&mut mono, 2));
        assert_eq!(mono, [0.3, 0.3, -0.5, -0.5]);
    }
}
