use crate::{
    dsp::StereoDsp,
    mixdown,
    tempo::{BLOCK, Pitch, Tempo},
};

#[test]
fn sinais_sinteticos_voz_bateria_silencio_e_estereo_em_tres_tempos() {
    let rate = 16_000;
    let cases = ["voz", "bateria", "silêncio", "5.1 correlacionado"];
    for name in cases {
        let start = std::time::Instant::now();
        let mut raw = Vec::new();
        for n in 0..rate {
            let t = n as f32 / rate as f32;
            let phase = std::f32::consts::TAU * t;
            let sample = match name {
                "voz" => {
                    ((170. * phase).sin()
                        + (340. * phase).sin() * 0.4
                        + (510. * phase).sin() * 0.15)
                        * (0.5 - (phase * 4.).cos() * 0.5)
                }
                "bateria" => {
                    let beat = (t * 8.).fract();
                    1.3 * (-beat * 15.).exp() * (58. * phase).sin()
                        + 0.25 * (-beat * 75.).exp() * (2173. * phase).sin()
                }
                "silêncio" => 0.,
                _ => (220. * phase).sin() * 0.75,
            };
            raw.extend_from_slice(&[sample, sample, sample, sample, sample, sample]);
        }
        let mut stereo = vec![[0.; 2]; rate as usize];
        assert!(mixdown::stereo(&raw, 6, &mut stereo));
        for speed in [0.25, 1., 4.] {
            let mut tempo = Tempo::new(rate, 2, speed, Pitch::Preserve).unwrap();
            let mut effects = StereoDsp::new(rate).unwrap();
            assert!(effects.set_gain(6., 0.));
            let mut input = stereo.as_flattened();
            let mut output = [[0.; 2]; BLOCK];
            let mut count = 0;
            let mut peak: f32 = 0.;
            let mut consumed = 0;
            let mut latency = None;
            loop {
                let written = tempo.push(&input[..input.len().min(640)]);
                consumed += written;
                input = &input[written * 2..];
                if input.is_empty() {
                    tempo.finish();
                }
                let frames = tempo.read(output.as_flattened_mut());
                if frames == 0 && input.is_empty() {
                    break;
                }
                assert!(written > 0 || frames > 0);
                if frames > 0 {
                    latency.get_or_insert(consumed as f64 / f64::from(rate) * 1000.);
                    count += frames;
                    peak = peak.max(effects.process(&mut output[..frames])[0]);
                }
            }
            assert_eq!(count, (f64::from(rate) / speed).round() as usize);
            assert!(peak <= 0.999_01);
            if name == "silêncio" {
                assert_eq!(peak, 0.);
            } else {
                assert!(peak > 0.05);
            }
            println!(
                "{name} {speed}x: {count} quadros, pico {peak:.4}, primeiro bloco após {:.1} ms de fonte, {:.1?} CPU acumulada",
                latency.unwrap(),
                start.elapsed()
            );
        }
    }
}
