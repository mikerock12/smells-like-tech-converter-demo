#[derive(Clone, Copy)]
pub struct Fades {
    pub duration: f64,
    pub fade_in: f64,
    pub fade_out: f64,
}

impl Fades {
    pub fn apply(self, pcm: &mut [f32], channels: usize, position: f64, step: f64) {
        if !(self.fade_in > 0. || self.fade_out > 0.)
            || channels == 0
            || !position.is_finite()
            || !step.is_finite()
            || step <= 0.
            || !self.duration.is_finite()
        {
            return;
        }
        let finish = position + step * (pcm.len() / channels) as f64;
        if position >= self.fade_in
            && (self.fade_out <= 0. || finish <= self.duration - self.fade_out)
        {
            return;
        }
        for (index, frame) in pcm.chunks_exact_mut(channels).enumerate() {
            let position = position + index as f64 * step;
            let attack = if self.fade_in > 0. {
                (position / self.fade_in).clamp(0., 1.)
            } else {
                1.
            };
            let release = if self.fade_out > 0. {
                ((self.duration - position) / self.fade_out).clamp(0., 1.)
            } else {
                1.
            };
            let gain = attack.min(release) as f32;
            for sample in frame {
                *sample *= gain;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fade_respeita_tempo_da_fonte_depois_de_seek_e_mudanca_de_velocidade() {
        let fades = Fades {
            duration: 4.,
            fade_in: 1.,
            fade_out: 2.,
        };
        let mut samples = [1.; 8];
        fades.apply(&mut samples, 2, 0., 0.25);
        assert_eq!(samples, [0., 0., 0.25, 0.25, 0.5, 0.5, 0.75, 0.75]);
        let mut samples = [1.; 8];
        fades.apply(&mut samples, 2, 3., 0.5);
        assert_eq!(samples, [0.5, 0.5, 0.25, 0.25, 0., 0., 0., 0.]);
    }
}
