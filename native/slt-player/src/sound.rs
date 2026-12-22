/// Controles contínuos da matriz estéreo e da dinâmica. Valores fixos durante cada quadro.
pub struct Sound {
    ramp: f32,
    release: f32,
    lowpass: f32,
    matrix: [f32; 4],
    wanted: [f32; 4],
    crossfeed: f32,
    target_crossfeed: f32,
    low: [f32; 2],
    compression: f32,
    target_compression: f32,
    envelope: f32,
}

impl Sound {
    pub fn new(rate: f32) -> Self {
        let matrix = [1., 0., 0., 1.];
        Self {
            ramp: 1. - (-1. / (0.02 * rate)).exp(),
            release: 1. - (-1. / (0.12 * rate)).exp(),
            lowpass: 1. - (-std::f32::consts::TAU * 650. / rate).exp(),
            matrix,
            wanted: matrix,
            crossfeed: 0.,
            target_crossfeed: 0.,
            low: [0.; 2],
            compression: 0.,
            target_compression: 0.,
            envelope: 0.,
        }
    }

    pub fn configure(&mut self, route: u32, width: f32, compression: f32, crossfeed: f32) -> bool {
        if !(0. ..=2.).contains(&width)
            || !(0. ..=1.).contains(&compression)
            || !(0. ..=0.5).contains(&crossfeed)
        {
            return false;
        }
        let mid = (1. + width) * 0.5;
        let side = (1. - width) * 0.5;
        self.wanted = match route {
            0 => [mid, side, side, mid],
            1 => [0.5; 4],
            2 => [1., 0., 1., 0.],
            3 => [0., 1., 0., 1.],
            4 => [side, mid, mid, side],
            _ => return false,
        };
        self.target_compression = compression;
        self.target_crossfeed = crossfeed;
        true
    }

    pub fn flush(&mut self) {
        self.matrix = self.wanted;
        self.crossfeed = self.target_crossfeed;
        self.compression = self.target_compression;
        self.low = [0.; 2];
        self.envelope = 0.;
    }

    pub fn process(&mut self, frame: &mut [f32; 2]) {
        for (value, target) in self.matrix.iter_mut().zip(self.wanted) {
            *value += (target - *value) * self.ramp;
        }
        let [l, r] = *frame;
        let [ll, lr, rl, rr] = self.matrix;
        *frame = [l * ll + r * lr, l * rl + r * rr];

        self.crossfeed += (self.target_crossfeed - self.crossfeed) * self.ramp;
        if self.crossfeed > 0.0001 {
            for (low, sample) in self.low.iter_mut().zip(*frame) {
                *low += (sample - *low) * self.lowpass;
            }
            frame[0] += self.crossfeed * (self.low[1] - self.low[0]);
            frame[1] += self.crossfeed * (self.low[0] - self.low[1]);
        }
        self.compression += (self.target_compression - self.compression) * self.ramp;
        if self.compression > 0.0001 {
            let peak = frame[0].abs().max(frame[1].abs());
            let step = if peak > self.envelope {
                self.ramp
            } else {
                self.release
            };
            self.envelope += (peak - self.envelope) * step;
            // Limiar de -18 dBFS com curva de 4:1 e detector estéreo vinculado.
            const THRESHOLD: f32 = 0.125_892_54;
            if self.envelope > THRESHOLD {
                let gain = (THRESHOLD / self.envelope).powf(0.75);
                let mixed = 1. + (gain - 1.) * self.compression;
                frame[0] *= mixed;
                frame[1] *= mixed;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn troca_estreita_e_comprime_sem_alterar_silencio() {
        let mut sound = Sound::new(48_000.);
        assert!(sound.configure(4, 1., 0., 0.));
        sound.flush();
        let mut sample = [0.25, -0.5];
        sound.process(&mut sample);
        assert_eq!(sample, [-0.5, 0.25]);
        assert!(sound.configure(0, 0., 1., 0.2));
        sound.flush();
        for _ in 0..48_000 {
            sample = [1., 0.6];
            sound.process(&mut sample);
        }
        assert!((0.18..0.21).contains(&sample[0]));
        assert_eq!(sample[0], sample[1]);
        sound.flush();
        sample = [0., 0.];
        sound.process(&mut sample);
        assert_eq!(sample, [0., 0.]);
        assert!(!sound.configure(1, f32::NAN, 0., 0.));
    }
}
