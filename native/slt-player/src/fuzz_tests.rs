//! Harness determinístico de fuzzing para todos os parsers, DSP, sessão e FFI do núcleo (P13.1).
//!
//! Roda dentro de `cargo test --features documents,text-tools` com gerador pseudoaleatório
//! determinístico (xorshift64) sobre entradas aleatórias e sementes mutadas de cada formato,
//! garantindo ausência de panics, loops infinitos e estouro dos limites de orçamento.

use crate::dsp::StereoDsp;
use crate::encoding::Legacy;
use crate::probe;
use crate::session::Session;
use crate::tempo::{Pitch, Tempo};

struct Rng(u64);

impl Rng {
    fn new(seed: u64) -> Self {
        Self(seed.max(1))
    }

    fn next_u64(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        self.0 = x;
        x
    }

    fn next_usize(&mut self, bound: usize) -> usize {
        if bound == 0 {
            0
        } else {
            (self.next_u64() as usize) % bound
        }
    }

    fn fill_bytes(&mut self, len: usize) -> Vec<u8> {
        let mut out = Vec::with_capacity(len);
        for _ in 0..len {
            out.push((self.next_u64() & 0xFF) as u8);
        }
        out
    }

    fn mutate(&mut self, seed: &[u8]) -> Vec<u8> {
        let mut data = seed.to_vec();
        let ops = 1 + self.next_usize(6);
        for _ in 0..ops {
            match self.next_usize(5) {
                0 if !data.is_empty() => {
                    let i = self.next_usize(data.len());
                    data[i] ^= 1u8 << (self.next_usize(8) as u8);
                }
                1 if !data.is_empty() => {
                    let i = self.next_usize(data.len());
                    data[i] = (self.next_u64() & 0xFF) as u8;
                }
                2 if data.len() > 1 => {
                    let new_len = self.next_usize(data.len());
                    data.truncate(new_len);
                }
                3 => {
                    let count = self.next_usize(32);
                    let extra = self.fill_bytes(count);
                    let pos = self.next_usize(data.len() + 1);
                    data.splice(pos..pos, extra);
                }
                _ if !data.is_empty() => {
                    let i = self.next_usize(data.len());
                    data.remove(i);
                }
                _ => {}
            }
        }
        data
    }
}

#[test]
fn fuzz_probe_sem_panic_e_respeita_limites() {
    let mut rng = Rng::new(0x517_0001);
    let seeds: &[&[u8]] = &[
        b"",
        b"RIFF\x24\x00\x00\x00WAVEfmt ",
        b"\x1A\x45\xDF\xA3\x93\x42\x82\x88matroska",
        b"\x00\x00\x00\x18ftypisom\x00\x00\x02\x00",
        b"%PDF-1.7\n1 0 obj\n",
        b"PK\x03\x04\x14\x00\x00\x00\x08\x00",
        b"{\\rtf1\\ansi\\deff0 Ol\\'e1}",
        b"\xFF\x0A\x00\x00",
        b"\x00\x00\x00\x0CJXL \x0D\x0A\x87\x0A",
        b"WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nOi\n",
        b"1\n00:00:00,000 --> 00:00:01,000\nOi\n",
        b"<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>",
    ];
    for seed in seeds {
        let _ = probe::sniff(seed, true);
        let _ = probe::sniff(seed, false);
        for _ in 0..80 {
            let mutated = rng.mutate(seed);
            let _ = probe::sniff(&mutated, (rng.next_u64() & 1) == 0);
        }
    }
    for _ in 0..500 {
        let len = rng.next_usize(4096);
        let buf = rng.fill_bytes(len);
        let _ = probe::sniff(&buf, true);
    }
    // Buffer maior que o limite de 64 KiB deve ser tratado sem panic.
    let big = rng.fill_bytes(80 * 1024);
    let _ = probe::sniff(&big, false);
}

#[test]
fn fuzz_encoding_legado_roundtrip_e_entradas_hostis() {
    let mut rng = Rng::new(0x517_0002);
    for id in 0u32..8 {
        if let Some(enc) = Legacy::from_id(id) {
            for _ in 0..200 {
                let len = rng.next_usize(512);
                let raw = rng.fill_bytes(len);
                if let Some(decoded) = enc.decode(&raw) {
                    let _ = enc.encode(&decoded);
                }
            }
        }
    }
}

#[test]
fn fuzz_sessao_transicoes_e_geracoes_concorrentes() {
    let mut rng = Rng::new(0x517_0003);
    let mut session = Session::default();
    let mut gens = Vec::new();
    for _ in 0..2000 {
        if (gens.is_empty() || rng.next_usize(16) == 0)
            && let Some(g) = session.open()
        {
            gens.push(g);
        }
        let op = (rng.next_u64() % 14) as u32;
        let generation = if rng.next_usize(4) == 0 {
            (rng.next_u64() % 10) as u32
        } else {
            *gens.last().unwrap_or(&0)
        };
        let value = (rng.next_u64() as i64).wrapping_sub(i64::MAX / 2);
        let _ = session.command(op, generation, value);
        let _ = session.state();
        let _ = session.position();
    }
}

#[test]
fn fuzz_dsp_e_tempo_parametros_extremos() {
    let mut rng = Rng::new(0x517_0004);
    for rate in [0u32, 1, 8000, 44100, 48000, 96000, 384000, u32::MAX] {
        if let Some(mut dsp) = StereoDsp::new(rate) {
            for _ in 0..64 {
                let band = rng.next_usize(16);
                let db = f32::from_bits(rng.next_u64() as u32);
                let bal = f32::from_bits((rng.next_u64() >> 32) as u32);
                let _ = dsp.set_band(band, db);
                let _ = dsp.set_gain(db, bal);
            }
            let mut frames = vec![
                [f32::NAN, f32::INFINITY],
                [f32::NEG_INFINITY, -0.0],
                [1.5, -1.5],
            ];
            let _ = dsp.process(&mut frames);
            dsp.flush();
        }
    }

    let pitches = [
        Pitch::Preserve,
        Pitch::FollowTempo,
        Pitch::Independent(-12.0),
        Pitch::Independent(12.0),
        Pitch::Independent(f64::NAN),
        Pitch::Independent(999.0),
    ];
    for rate in [0u32, 8000, 48000, 192000] {
        for channels in [0usize, 1, 2, 8] {
            for speed in [-1.0, 0.0, 0.25, 1.0, 4.0, 100.0, f64::NAN] {
                for pitch in pitches {
                    if let Some(mut t) = Tempo::new(rate, channels, speed, pitch) {
                        let input = vec![0.1f32; channels.max(1) * 128];
                        let _ = t.push(&input);
                        t.finish();
                        let mut out = vec![0.0f32; channels.max(1) * 256];
                        let _ = t.read(&mut out);
                    }
                }
            }
        }
    }
}

#[cfg(feature = "documents")]
#[test]
fn fuzz_documentos_zip_xml_e_rtf_hostis() {
    let mut rng = Rng::new(0x517_0005);
    let rtf_seeds: &[&[u8]] = &[
        b"{\\rtf1\\ansi\\deff0 {\\fonttbl{\\f0 Arial;}} Ol\\'e1 \\u233? \\par}",
        b"{\\rtf1{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}",
        b"{\\rtf1\\bin999999999 texto}",
        b"{\\rtf1\\pict\\pngblip 89504e470d0a1a0a}",
    ];
    for seed in rtf_seeds {
        let _ = crate::rtf::preview(seed, 64 * 1024);
        for _ in 0..120 {
            let mutated = rng.mutate(seed);
            let _ = crate::rtf::preview(&mutated, 64 * 1024);
            let _ = crate::document::preview(&mutated);
        }
    }
    let zip_seeds: &[&[u8]] = &[
        b"PK\x03\x04\x14\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00",
        b"PK\x05\x06\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00",
    ];
    for seed in zip_seeds {
        for _ in 0..120 {
            let mutated = rng.mutate(seed);
            let _ = crate::document::preview(&mutated);
        }
    }
    for _ in 0..300 {
        let len = rng.next_usize(2048);
        let buf = rng.fill_bytes(len);
        let _ = crate::document::preview(&buf);
    }
}

#[cfg(feature = "text-tools")]
#[test]
fn fuzz_legendas_ferramentas_texto_e_formatos() {
    let mut rng = Rng::new(0x517_0006);
    let sub_seeds: &[&[u8]] = &[
        b"1\n00:00:01,000 --> 00:00:02,500\nOla <b>mundo</b>\n\n",
        b"WEBVTT\n\n00:00:00.000 --> 00:00:03.000 align:start\nLinha 1\n",
        b"[Script Info]\nTitle: Teste\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,Oi\\NQuebra\n",
        b"<?xml version=\"1.0\"?><tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"00:00:01.0\" end=\"00:00:02.0\">Texto</p></div></body></tt>",
        b"<!DOCTYPE x [<!ENTITY a \"aaaaaaaaaa\">]><tt>&a;</tt>",
    ];
    for seed in sub_seeds {
        for _ in 0..80 {
            let mutated = rng.mutate(seed);
            let _ = crate::subtitles::parse_op(&mutated, &[0, 0, 0, 0]);
            if let Ok(s) = std::str::from_utf8(&mutated)
                && let Ok((fmt, cues)) = crate::subtitles::parse(s)
            {
                let _ = crate::subtitles::write(&cues, fmt);
            }
        }
    }
    for _ in 0..200 {
        let blob_len = rng.next_usize(512);
        let blob = rng.fill_bytes(blob_len);
        let arg_len = rng.next_usize(16);
        let arg = rng.fill_bytes(arg_len);
        let _ = crate::subtitles::write_op(&blob, &arg);
    }

    let text_seeds: &[&[u8]] = &[
        b"{\"a\": [1, 2, true, null], \"b\": \"texto\"}",
        b"# Titulo\n\n<script>alert(1)</script>\n[link](javascript:alert(1))\n- item\n",
        b"col1,col2,col3\n\"a,b\",2,3\n4,\"5\"\"6\",7\n",
        b"fn main() { let x = \"ola\"; /* comentario */ println!(\"{}\", x); }",
    ];
    for seed in text_seeds {
        for _ in 0..40 {
            let mutated = rng.mutate(seed);
            let arg_len = rng.next_usize(64);
            let arg = rng.fill_bytes(arg_len);
            for op in 0u32..18 {
                let _ = crate::text_tools::run(op, &mutated, &arg);
            }
            if let Ok(s) = std::str::from_utf8(&mutated) {
                let _ = crate::text_formats::markdown(s);
                let _ = crate::text_formats::detect_delimiter(s);
                let _ = crate::text_formats::highlight(s, &arg);
                let _ = crate::text_formats::csv_window(s, &arg);
                let _ = crate::text_formats::csv_set(s, &arg);
                let _ = crate::text_tools::search(s, (rng.next_u64() & 0xFF) as u8);
            }
        }
    }
    for enc_id in 0u8..=30 {
        let raw_len = rng.next_usize(256);
        let raw = rng.fill_bytes(raw_len);
        let _ = crate::text_formats::decode(&raw, enc_id);
        let _ = crate::text_formats::encode("Texto de teste com acentuação 123", enc_id);
    }
}

#[test]
fn fuzz_ffi_ponteiros_nulos_e_tamanhos_zero() {
    use std::ffi::c_void;
    unsafe extern "C" {
        fn slt_player_abi() -> u32;
        fn slt_player_probe(bytes: *const u8, len: usize, complete: u32) -> u32;
        fn slt_player_dsp_new(rate: u32) -> *mut c_void;
        fn slt_player_dsp_band(dsp: *mut c_void, band: usize, db: f32) -> u32;
        fn slt_player_dsp_gain(dsp: *mut c_void, db: f32, balance: f32) -> u32;
        fn slt_player_dsp_flush(dsp: *mut c_void);
        fn slt_player_dsp_process(
            dsp: *mut c_void,
            frames: *mut f32,
            count: usize,
            peaks: *mut f32,
        ) -> usize;
        fn slt_player_dsp_drop(dsp: *mut c_void);
        fn slt_player_session_command(
            session: *mut c_void,
            operation: u32,
            generation: u32,
            value: i64,
        ) -> i64;
        fn slt_player_session_drop(session: *mut c_void);
        fn slt_player_text_drop(text: *mut c_void);
        fn slt_player_legacy_decode(bytes: *const u8, len: usize, encoding: u32) -> *mut c_void;
        fn slt_player_legacy_encode(bytes: *const u8, len: usize, encoding: u32) -> *mut c_void;
    }

    unsafe {
        assert!(slt_player_abi() >= 1);
        assert_eq!(slt_player_probe(std::ptr::null(), 0, 1), 0);
        assert_eq!(slt_player_probe(std::ptr::null(), 1024, 1), 0);
        assert!(slt_player_dsp_new(0).is_null());
        assert_eq!(slt_player_dsp_band(std::ptr::null_mut(), 0, 0.0), 0);
        assert_eq!(slt_player_dsp_gain(std::ptr::null_mut(), 0.0, 0.0), 0);
        slt_player_dsp_flush(std::ptr::null_mut());
        assert_eq!(
            slt_player_dsp_process(
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                0,
                std::ptr::null_mut(),
            ),
            0
        );
        slt_player_dsp_drop(std::ptr::null_mut());
        assert_eq!(
            slt_player_session_command(std::ptr::null_mut(), 0, 0, 0),
            -1
        );
        slt_player_session_drop(std::ptr::null_mut());
        slt_player_text_drop(std::ptr::null_mut());
        assert!(slt_player_legacy_decode(std::ptr::null(), 0, 99).is_null());
        assert!(slt_player_legacy_encode(std::ptr::null(), 0, 99).is_null());
    }
}
