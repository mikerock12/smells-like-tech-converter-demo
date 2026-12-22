pub const WINDOW: usize = 512;
pub const BANDS: usize = 32;

/// Janela Hann com FFT radix-2. As barras representam níveis de -72 a 0 dBFS.
/// Analisa os canais separadamente para conservar energia do estéreo em oposição de fase.
pub fn spectrum(stereo: &[[f32; 2]]) -> [f32; BANDS] {
    let mut bars = [0_f32; BANDS];
    let Some(window) = stereo.get(stereo.len().saturating_sub(WINDOW)..) else {
        return bars;
    };
    if window.len() != WINDOW {
        return bars;
    }

    for channel in 0..2 {
        let mut values = [[0_f32; 2]; WINDOW];
        for (index, frame) in window.iter().enumerate() {
            let position = index.reverse_bits() >> (usize::BITS - WINDOW.ilog2());
            let taper = 0.5 - 0.5 * (std::f32::consts::TAU * index as f32 / WINDOW as f32).cos();
            if frame[channel].is_finite() {
                values[position][0] = frame[channel].clamp(-1., 1.) * taper;
            }
        }

        let mut span = 2;
        while span <= WINDOW {
            let half = span / 2;
            let (sin, cos) = (-std::f32::consts::TAU / span as f32).sin_cos();
            for part in values.chunks_exact_mut(span) {
                let (even, odd) = part.split_at_mut(half);
                let (mut wr, mut wi) = (1., 0.);
                for (a, b) in even.iter_mut().zip(odd) {
                    let re = b[0] * wr - b[1] * wi;
                    let im = b[0] * wi + b[1] * wr;
                    *b = [a[0] - re, a[1] - im];
                    *a = [a[0] + re, a[1] + im];
                    (wr, wi) = (wr * cos - wi * sin, wr * sin + wi * cos);
                }
            }
            span *= 2;
        }

        // As primeiras quatro barras mantêm resolução nos bins graves;
        // as demais agrupam em escala aproximadamente logarítmica.
        let mut start = 1;
        for (band, level) in bars.iter_mut().enumerate() {
            let end = if band < 4 {
                start + 1
            } else {
                (5. * (51.2_f32).powf((band + 1 - 4) as f32 / (BANDS - 4) as f32)).round() as usize
            };
            for [re, im] in &values[start..end.min(WINDOW / 2 + 1)] {
                let amplitude = (re * re + im * im).sqrt() * (4. / WINDOW as f32);
                *level = level.max(amplitude);
            }
            start = end.min(WINDOW / 2 + 1);
        }
    }

    bars.map(|amplitude| ((20. * amplitude.max(1e-9).log10() + 72.) / 72.).clamp(0., 1.))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separa_grave_e_agudo_sem_apagar_oposicao_de_fase() {
        let mut pcm = [[0.; 2]; WINDOW];
        assert_eq!(spectrum(&pcm), [0.; BANDS]);
        fn tone(pcm: &mut [[f32; 2]], bin: usize) -> usize {
            for (index, frame) in pcm.iter_mut().enumerate() {
                let value = (std::f32::consts::TAU * (index * bin) as f32 / WINDOW as f32).sin();
                *frame = [value, -value];
            }
            let bars = spectrum(pcm);
            let (index, value) = bars
                .iter()
                .enumerate()
                .max_by(|a, b| a.1.total_cmp(b.1))
                .unwrap();
            assert!(*value > 0.99);
            index
        }
        assert_eq!(tone(&mut pcm, 3), 2);
        assert!(tone(&mut pcm, 120) > 20);
    }
}
