//! Dubbing rules shared by the three clients: which lines are spoken, who
//! speaks them, how a synthesized take fits the original timing and how the
//! takes replace the original voice over the untouched music and effects.
//!
//! Each client runs its own models (separation, recognition, translation and
//! speech). Everything that decides how the result sounds lives here, called
//! through `text_tools::run`. Results are `[status][payload]`; payloads with
//! audio are `[u32 json length][json][f32 little-endian samples]`.

use alloc_json::{from, to};
use serde::{Deserialize, Serialize};

use crate::tempo::{BLOCK, Pitch, Tempo};
use crate::text_tools::{STATUS_LIMIT, STATUS_OK, status};

pub const OP_LINES: u32 = 30;
pub const OP_FBANK: u32 = 31;
pub const OP_PITCH: u32 = 32;
pub const OP_SPEAKERS: u32 = 33;
pub const OP_PROMPT: u32 = 34;
pub const OP_REPLY: u32 = 35;
pub const OP_FIT: u32 = 36;
pub const OP_MIX: u32 = 37;
pub const OP_ENVELOPE: u32 = 38;
pub const OP_ALIGN: u32 = 39;
pub const OP_CHECK: u32 = 40;

const STATUS_INVALID: u8 = 6;
/// Longest line sent to a voice model: longer ones lose rhythm and memory.
const MAX_LINE: f64 = 10.;
const MAX_LINES: usize = 4000;
/// Fastest stretch that still sounds like natural speech.
const MAX_SPEED: f64 = 1.35;
const MIN_SPEED: f64 = 0.9;
/// Cosine similarity of the CAM++ embeddings above which two groups are one person.
const SAME_VOICE: f32 = 0.30;
const FEMALE_PITCH: f32 = 165.;

mod alloc_json {
    pub fn from<'a, T: serde::Deserialize<'a>>(bytes: &'a [u8]) -> Option<T> {
        serde_json::from_slice(bytes).ok()
    }
    pub fn to<T: serde::Serialize>(value: &T) -> Vec<u8> {
        serde_json::to_vec(value).unwrap_or_default()
    }
}

fn ok(payload: &[u8]) -> Vec<u8> {
    let mut out = status(STATUS_OK);
    out.extend_from_slice(payload);
    out
}

fn with_audio(header: &[u8], pcm: impl Iterator<Item = f32>) -> Vec<u8> {
    let mut out = status(STATUS_OK);
    out.extend_from_slice(&(header.len() as u32).to_le_bytes());
    out.extend_from_slice(header);
    out.extend(pcm.flat_map(f32::to_le_bytes));
    out
}

fn samples(bytes: &[u8]) -> Option<Vec<f32>> {
    if !bytes.len().is_multiple_of(4) {
        return None;
    }
    bytes
        .chunks_exact(4)
        .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
        .map(|v| v.is_finite().then_some(v))
        .collect()
}

pub fn run(op: u32, data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    Some(
        match op {
            OP_LINES => lines(data),
            OP_FBANK => fbank(data),
            OP_PITCH => pitch(data),
            OP_SPEAKERS => speakers(data, arg),
            OP_PROMPT => prompt(data),
            OP_REPLY => reply(data),
            OP_FIT => fit(data, arg),
            OP_MIX => mix(data, arg),
            OP_ENVELOPE => envelope(data),
            OP_ALIGN => align(data, arg),
            OP_CHECK => check(data),
            _ => return None,
        }
        .unwrap_or_else(|| status(STATUS_INVALID)),
    )
}

// ------------------------------------------------------------------ lines

#[derive(Clone, Serialize, Deserialize)]
struct Line {
    inicio: f64,
    fim: f64,
    texto: String,
}

/// Recognized cues to spoken lines: joins pieces of one sentence, splits the
/// long ones at punctuation and drops what is not speech (`[música]`, `♪`).
fn lines(data: &[u8]) -> Option<Vec<u8>> {
    let cues: Vec<Line> = from(data)?;
    if cues.len() > MAX_LINES {
        return Some(status(STATUS_LIMIT));
    }
    let mut out: Vec<Line> = Vec::new();
    for mut cue in cues {
        cue.texto = spoken(&cue.texto);
        if cue.texto.is_empty() || !(cue.fim > cue.inicio && cue.inicio >= 0.) {
            continue;
        }
        if let Some(last) = out.last_mut() {
            cue.inicio = cue.inicio.max(last.fim);
            if cue.fim - cue.inicio < 0.05 {
                last.texto.push(' ');
                last.texto.push_str(&cue.texto);
                last.fim = last.fim.max(cue.fim);
                continue;
            }
            let open = !last.texto.ends_with(ENDS);
            if open && cue.inicio - last.fim < 0.35 && cue.fim - last.inicio <= MAX_LINE {
                last.texto.push(' ');
                last.texto.push_str(&cue.texto);
                last.fim = cue.fim;
                continue;
            }
        }
        out.push(cue);
    }
    let out: Vec<Line> = out.into_iter().flat_map(split).collect();
    if out.len() > MAX_LINES {
        return Some(status(STATUS_LIMIT));
    }
    Some(ok(&to(&out)))
}

const ENDS: [char; 9] = ['.', '!', '?', '…', '。', '！', '？', '।', '؟'];
const PAUSES: [char; 7] = [',', ';', ':', '，', '、', '；', '،'];

fn spoken(text: &str) -> String {
    let mut depth = 0_u32;
    let mut clean = String::with_capacity(text.len());
    let mut tag = false;
    for c in text.chars() {
        match c {
            '[' | '(' | '（' | '【' => depth += 1,
            ']' | ')' | '）' | '】' => depth = depth.saturating_sub(1),
            '<' => tag = true,
            '>' if tag => tag = false,
            '♪' | '♫' | '#' | '*' | '_' => {}
            _ if depth > 0 || tag => {}
            c if c.is_control() || c.is_whitespace() => clean.push(' '),
            c => clean.push(c),
        }
    }
    let clean = clean.split_whitespace().collect::<Vec<_>>().join(" ");
    let clean = clean.trim_start_matches(['-', '–', '—', ' ']).to_owned();
    if clean.chars().any(char::is_alphanumeric) {
        clean
    } else {
        String::new()
    }
}

fn split(line: Line) -> Vec<Line> {
    let length = line.fim - line.inicio;
    if length <= MAX_LINE {
        return vec![line];
    }
    let chars: Vec<char> = line.texto.chars().collect();
    let half = chars.len() / 2;
    let cut = |marks: &dyn Fn(char) -> bool| {
        (1..chars.len())
            .filter(|&i| marks(chars[i - 1]))
            .min_by_key(|&i| i.abs_diff(half))
            .filter(|&i| i.abs_diff(half) * 5 <= chars.len() * 2)
    };
    let Some(at) = cut(&|c| ENDS.contains(&c))
        .or_else(|| cut(&|c| PAUSES.contains(&c)))
        .or_else(|| cut(&|c| c == ' '))
    else {
        return vec![line];
    };
    let middle = line.inicio + length * at as f64 / chars.len() as f64;
    let part = |chars: &[char], inicio, fim| Line {
        inicio,
        fim,
        texto: chars.iter().collect::<String>().trim().to_owned(),
    };
    let (a, b) = (
        part(&chars[..at], line.inicio, middle),
        part(&chars[at..], middle, line.fim),
    );
    if a.texto.is_empty() || b.texto.is_empty() {
        return vec![line];
    }
    split(a).into_iter().chain(split(b)).collect()
}

// ------------------------------------------------------------------ voices

const RATE: usize = 16_000;

/// 80 log-mel bins of 25 ms windows every 10 ms, as Kaldi computes them, with
/// the mean removed: the input of the CAM++ speaker model.
fn fbank(data: &[u8]) -> Option<Vec<u8>> {
    const WINDOW: usize = 400;
    const HOP: usize = 160;
    const FFT: usize = 512;
    const BINS: usize = 80;
    let pcm = samples(data)?;
    if pcm.len() < WINDOW {
        return None;
    }
    let frames = 1 + (pcm.len() - WINDOW) / HOP;
    let window: Vec<f32> = (0..WINDOW)
        .map(|i| {
            let hann = 0.5 - 0.5 * (std::f64::consts::TAU * i as f64 / (WINDOW - 1) as f64).cos();
            hann.powf(0.85) as f32
        })
        .collect();
    let mel = |hz: f64| 1127. * (1. + hz / 700.).ln();
    let (low, high) = (mel(20.), mel(RATE as f64 / 2.));
    let step = (high - low) / (BINS + 1) as f64;
    let filters: Vec<Vec<(usize, f32)>> = (0..BINS)
        .map(|b| {
            let left = low + b as f64 * step;
            (0..FFT / 2)
                .filter_map(|k| {
                    let m = mel(k as f64 * RATE as f64 / FFT as f64);
                    let weight = ((m - left) / step).min((left + 2. * step - m) / step);
                    (weight > 0.).then_some((k, weight as f32))
                })
                .collect()
        })
        .collect();
    let mut out = vec![0_f32; frames * BINS];
    let (mut re, mut im) = (vec![0_f32; FFT], vec![0_f32; FFT]);
    for frame in 0..frames {
        let source = &pcm[frame * HOP..frame * HOP + WINDOW];
        let mean = source.iter().sum::<f32>() / WINDOW as f32;
        re.fill(0.);
        im.fill(0.);
        for i in 0..WINDOW {
            let before = source[i.max(1) - 1] - mean;
            let value = if i == 0 { source[0] - mean } else { source[i] - mean };
            re[i] = (value - 0.97 * before) * 32768. * window[i];
        }
        fft(&mut re, &mut im);
        for (b, filter) in filters.iter().enumerate() {
            let energy: f32 = filter
                .iter()
                .map(|&(k, w)| w * (re[k] * re[k] + im[k] * im[k]))
                .sum();
            out[frame * BINS + b] = energy.max(f32::EPSILON).ln();
        }
    }
    for b in 0..BINS {
        let mean = (0..frames).map(|f| out[f * BINS + b]).sum::<f32>() / frames as f32;
        (0..frames).for_each(|f| out[f * BINS + b] -= mean);
    }
    let mut bytes = status(STATUS_OK);
    bytes.extend(out.iter().flat_map(|v| v.to_le_bytes()));
    Some(bytes)
}

fn fft(re: &mut [f32], im: &mut [f32]) {
    let n = re.len();
    let mut j = 0;
    for i in 1..n {
        let mut bit = n >> 1;
        while j & bit != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j |= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }
    let mut size = 2;
    while size <= n {
        let half = size / 2;
        for k in 0..half {
            let angle = -std::f64::consts::TAU * k as f64 / size as f64;
            let (c, s) = (angle.cos() as f32, angle.sin() as f32);
            for a in (k..n).step_by(size) {
                let b = a + half;
                let (x, y) = (re[b] * c - im[b] * s, re[b] * s + im[b] * c);
                (re[b], im[b]) = (re[a] - x, im[a] - y);
                re[a] += x;
                im[a] += y;
            }
        }
        size *= 2;
    }
}

#[derive(Serialize)]
struct Tone {
    f0: f32,
    rms: f32,
    sonoro: f32,
}

/// Median pitch, loudness and voiced share of a line (mono, 16 kHz).
fn pitch(data: &[u8]) -> Option<Vec<u8>> {
    let pcm = samples(data)?;
    const FRAME: usize = 640;
    let mut tones = Vec::new();
    let mut frames = 0;
    let loud = rms(&pcm);
    for frame in pcm.windows(FRAME).step_by(320) {
        frames += 1;
        let mean = frame.iter().sum::<f32>() / FRAME as f32;
        let x: Vec<f32> = frame.iter().map(|v| v - mean).collect();
        if rms(&x) < (loud * 0.3).max(1e-4) {
            continue;
        }
        let score = |lag: usize| {
            let (a, b) = (&x[..FRAME - lag], &x[lag..]);
            let (mut ab, mut aa, mut bb) = (0., 1e-9, 1e-9);
            for (p, q) in a.iter().zip(b) {
                ab += p * q;
                aa += p * p;
                bb += q * q;
            }
            ab / f32::sqrt(aa * bb)
        };
        // 70 to 400 Hz. The first lag close to the best one avoids octave errors.
        let scores: Vec<f32> = (40..=228).map(score).collect();
        let best = scores.iter().copied().fold(0., f32::max);
        if best < 0.55 {
            continue;
        }
        let at = (1..scores.len() - 1).find(|&i| {
            scores[i] >= best * 0.93 && scores[i] >= scores[i - 1] && scores[i] >= scores[i + 1]
        });
        if let Some(at) = at {
            tones.push(RATE as f32 / (at + 40) as f32);
        }
    }
    tones.sort_by(f32::total_cmp);
    let enough = tones.len() >= 4;
    Some(ok(&to(&Tone {
        f0: if enough { tones[tones.len() / 2] } else { 0. },
        rms: loud,
        sonoro: tones.len() as f32 / frames.max(1) as f32,
    })))
}

fn rms(x: &[f32]) -> f32 {
    (x.iter().map(|v| f64::from(v * v)).sum::<f64>() / x.len().max(1) as f64).sqrt() as f32
}

#[derive(Deserialize)]
struct Spoken {
    segundos: f32,
    #[serde(default)]
    f0: f32,
}

#[derive(Deserialize)]
struct Cast {
    dimensao: usize,
    falas: Vec<Spoken>,
    /// 0 lets the voices decide; otherwise the exact number of people.
    #[serde(default)]
    pessoas: usize,
    /// Voices of the light model: ids of each gender, in the order of use.
    #[serde(default)]
    femininas: Vec<i32>,
    #[serde(default)]
    masculinas: Vec<i32>,
}

#[derive(Serialize)]
struct Person {
    f0: f32,
    feminina: bool,
    voz: Option<i32>,
    segundos: f32,
    /// Lines that make the voice sample, up to 12 s.
    referencia: Vec<usize>,
}

#[derive(Serialize)]
struct People {
    /// Person of each line.
    falas: Vec<usize>,
    pessoas: Vec<Person>,
}

/// Groups lines by voice (average linkage over the speaker embeddings).
fn speakers(data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let cast: Cast = from(arg)?;
    let count = cast.falas.len();
    if count == 0 || count > MAX_LINES || !(1..=1024).contains(&cast.dimensao) {
        return None;
    }
    let mut vectors = samples(data)?;
    if vectors.len() != count * cast.dimensao {
        return None;
    }
    for v in vectors.chunks_exact_mut(cast.dimensao) {
        let norm = v.iter().map(|x| x * x).sum::<f32>().sqrt();
        v.iter_mut().for_each(|x| *x /= norm.max(1e-9));
    }
    let vector = |i: usize| &vectors[i * cast.dimensao..(i + 1) * cast.dimensao];
    let zero = |i: usize| vector(i).iter().all(|x| *x == 0.);
    let likeness = |a: usize, b: usize| {
        let cosine: f32 = vector(a).iter().zip(vector(b)).map(|(x, y)| x * y).sum();
        let (p, q) = (cast.falas[a].f0, cast.falas[b].f0);
        // An octave apart is another person, even when the timbres are close.
        let apart = if p > 0. && q > 0. { (p / q).log2().abs() } else { 0. };
        cosine - (apart - 0.45).clamp(0., 0.55) * 0.35
    };
    // Short lines do not describe a voice: they join the closest group later.
    let long = |i: usize| cast.falas[i].segundos >= 1.2 && !zero(i);
    let mut anchors: Vec<usize> = (0..count).filter(|&i| long(i)).collect();
    if anchors.is_empty() {
        anchors = (0..count).filter(|&i| !zero(i)).collect();
    }
    if anchors.is_empty() {
        anchors.push(0);
    }
    // Average linkage is cubic: the longest lines define the voices, the rest follow.
    anchors.sort_by(|&a, &b| cast.falas[b].segundos.total_cmp(&cast.falas[a].segundos));
    anchors.truncate(400);
    anchors.sort_unstable();
    let mut groups: Vec<Vec<usize>> = anchors.iter().map(|&i| vec![i]).collect();
    let mut sums: Vec<Vec<f32>> = anchors
        .iter()
        .map(|&a| anchors.iter().map(|&b| likeness(a, b)).collect())
        .collect();
    while groups.len() > cast.pessoas.max(1) {
        let mut best = (f32::MIN, 0, 0);
        for a in 0..groups.len() {
            for b in a + 1..groups.len() {
                let mean = sums[a][b] / (groups[a].len() * groups[b].len()) as f32;
                if mean > best.0 {
                    best = (mean, a, b);
                }
            }
        }
        if cast.pessoas == 0 && best.0 < SAME_VOICE {
            break;
        }
        let (_, a, b) = best;
        let moved = groups.remove(b);
        groups[a].extend(moved);
        let row = sums.remove(b);
        for (x, y) in sums[a].iter_mut().zip(&row) {
            *x += y;
        }
        for line in &mut sums {
            let y = line.remove(b);
            line[a] += y;
        }
    }
    let mut owner = vec![usize::MAX; count];
    for (g, group) in groups.iter().enumerate() {
        group.iter().for_each(|&i| owner[i] = g);
    }
    for i in 0..count {
        if owner[i] != usize::MAX {
            continue;
        }
        owner[i] = if zero(i) {
            // Without a voice sample, the closest line in time most likely has the same speaker.
            (0..count)
                .filter(|&j| owner[j] != usize::MAX)
                .min_by_key(|&j| i.abs_diff(j))
                .map_or(0, |j| owner[j])
        } else {
            (0..groups.len())
                .max_by(|&a, &b| {
                    let mean = |g: usize| {
                        let total: f32 = groups[g].iter().map(|&j| likeness(i, j)).sum();
                        total / groups[g].len() as f32
                    };
                    mean(a).total_cmp(&mean(b))
                })
                .unwrap_or(0)
        };
    }
    // People are numbered by who speaks first.
    let mut order: Vec<usize> = Vec::new();
    for &g in &owner {
        if !order.contains(&g) {
            order.push(g);
        }
    }
    let lines: Vec<usize> = owner
        .iter()
        .map(|g| order.iter().position(|x| x == g).unwrap_or(0))
        .collect();
    let mut used = [0_usize; 2];
    let people = (0..order.len())
        .map(|p| {
            let mine: Vec<usize> = (0..count).filter(|&i| lines[i] == p).collect();
            let mut tones: Vec<f32> = mine
                .iter()
                .map(|&i| cast.falas[i].f0)
                .filter(|f| *f > 0.)
                .collect();
            tones.sort_by(f32::total_cmp);
            let f0 = tones.get(tones.len() / 2).copied().unwrap_or(0.);
            let female = f0 >= FEMALE_PITCH;
            let voices = if female { &cast.femininas } else { &cast.masculinas };
            let turn = &mut used[usize::from(female)];
            let voz = (!voices.is_empty()).then(|| voices[*turn % voices.len()]);
            *turn += 1;
            Person {
                f0,
                feminina: female,
                voz,
                segundos: mine.iter().map(|&i| cast.falas[i].segundos).sum(),
                referencia: sample(&mine, &cast.falas, likeness),
            }
        })
        .collect();
    Some(ok(&to(&People { falas: lines, pessoas: people })))
}

/// The most typical lines of a person, until there are about 10 s of voice.
fn sample(mine: &[usize], lines: &[Spoken], likeness: impl Fn(usize, usize) -> f32) -> Vec<usize> {
    let mut ranked: Vec<(f32, usize)> = mine
        .iter()
        .take(400)
        .map(|&i| {
            let typical: f32 = mine.iter().take(60).map(|&j| likeness(i, j)).sum();
            let length = lines[i].segundos.min(6.) / 6.;
            (typical / mine.len().min(60) as f32 + length, i)
        })
        .collect();
    ranked.sort_by(|a, b| b.0.total_cmp(&a.0).then(a.1.cmp(&b.1)));
    let mut total = 0.;
    let mut chosen = Vec::new();
    for (_, i) in ranked {
        if total >= 8. || (!chosen.is_empty() && total + lines[i].segundos > 12.) {
            continue;
        }
        total += lines[i].segundos;
        chosen.push(i);
    }
    chosen.sort_unstable();
    chosen
}

// ------------------------------------------------------------------ speech

/// Envelope step: 20 ms at 16 kHz.
const STEP: usize = RATE / 50;
const STEPS: f64 = 50.;

/// Loudness every 20 ms of a mono 16 kHz block, to be joined by the client.
fn envelope(data: &[u8]) -> Option<Vec<u8>> {
    let pcm = samples(data)?;
    let mut out = status(STATUS_OK);
    for block in pcm.chunks(STEP) {
        out.extend_from_slice(&rms(block).to_le_bytes());
    }
    Some(out)
}

#[derive(Deserialize)]
struct Align {
    falas: Vec<Line>,
    /// Lines written by a person stay even where the separated voice is silent.
    #[serde(default)]
    manter: bool,
    /// Breaks a stretch with several sentences, because each may be of another person.
    #[serde(default)]
    dividir: bool,
}

/// Stretches with speech in the separated voice, in steps.
fn stretches(loud: &[f32]) -> Vec<(usize, usize)> {
    let mut sorted: Vec<f32> = loud.iter().copied().filter(|v| *v > 1e-4).collect();
    if sorted.is_empty() {
        return Vec::new();
    }
    sorted.sort_by(f32::total_cmp);
    let level = sorted[(sorted.len() - 1) * 95 / 100];
    let floor = (level * 0.1).max(1.5e-3);
    let mut found: Vec<(usize, usize)> = Vec::new();
    let mut at = 0;
    while at < loud.len() {
        if loud[at] <= floor {
            at += 1;
            continue;
        }
        let start = at;
        while at < loud.len() && loud[at] > floor {
            at += 1;
        }
        match found.last_mut() {
            // Pauses between words do not end a line.
            Some(last) if start - last.1 < 18 => last.1 = at,
            _ => found.push((start, at)),
        }
    }
    found.retain(|(a, b)| b - a >= 8);
    found
}

/// Moves recognized lines to where the voice really is. Without lines, returns
/// the stretches of speech (up to 12 s) with an empty text, ready to be recognized.
fn align(data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let ask: Align = from(arg)?;
    let loud = samples(data)?;
    if ask.dividir {
        return Some(ok(&to(&familiar(ask.falas).into_iter().flat_map(|line| sentences(line, &loud)).collect::<Vec<_>>())));
    }
    let speech = stretches(&loud);
    let second = |step: usize| step as f64 / STEPS;
    if ask.falas.is_empty() {
        let mut out: Vec<Line> = Vec::new();
        for (mut a, b) in speech {
            while b - a > 600 {
                // The quietest instant between 4 and 12 seconds is the best place to cut.
                let cut = (a + 200..a + 600).min_by(|x, y| loud[*x].total_cmp(&loud[*y]))?;
                out.push(Line { inicio: second(a), fim: second(cut), texto: String::new() });
                a = cut;
            }
            // Short pieces are easier to understand together with their neighbour.
            match out.last_mut() {
                Some(last) if second(a) - last.fim < 0.8 && second(b) - last.inicio < 8. => last.fim = second(b),
                _ => out.push(Line { inicio: second(a), fim: second(b), texto: String::new() }),
            }
        }
        return Some(ok(&to(&out)));
    }
    let mut out: Vec<Line> = Vec::new();
    let mut waiting = String::new();
    for mut line in ask.falas {
        let (from, until) = ((line.inicio * STEPS) as usize, (line.fim * STEPS).ceil() as usize);
        let inside: Vec<(usize, usize)> = speech
            .iter()
            .map(|(a, b)| ((*a).max(from), (*b).min(until)))
            .filter(|(a, b)| *b >= a + 6)
            .collect();
        if let (Some(first), Some(last)) = (inside.first(), inside.last()) {
            line.inicio = second(first.0).max(line.inicio);
            line.fim = second(last.1).min(line.fim);
            if !waiting.is_empty() {
                line.texto = format!("{} {}", std::mem::take(&mut waiting), line.texto.trim());
            }
            out.push(line);
        } else if ask.manter {
            out.push(line);
        } else if !line.texto.trim_end().ends_with(ENDS) {
            // The start of a sentence recognized over the silence before it.
            waiting = format!("{waiting} {}", line.texto.trim()).trim().to_owned();
        }
    }
    Some(ok(&to(&out)))
}

/// Alphabet of a letter: Latin, Cyrillic, Arabic, Devanagari, Chinese and Japanese, Korean.
fn alphabet(c: char) -> Option<usize> {
    Some(match c as u32 {
        _ if !c.is_alphabetic() => return None,
        0x0400..=0x052f => 1,
        0x0600..=0x077f | 0x08a0..=0x08ff => 2,
        0x0900..=0x097f => 3,
        0x3040..=0x30ff | 0x3400..=0x9fff => 4,
        0xac00..=0xd7af | 0x1100..=0x11ff => 5,
        _ => 0,
    })
}

/// Drops the short grunts recognized as another language: they stay in the original voice.
fn familiar(lines: Vec<Line>) -> Vec<Line> {
    let mut letters = [0_usize; 6];
    lines.iter().flat_map(|l| l.texto.chars()).filter_map(alphabet).for_each(|a| letters[a] += 1);
    let main = (0..6).max_by_key(|a| letters[*a]).unwrap_or(0);
    lines
        .into_iter()
        .filter(|l| l.fim - l.inicio >= 1.5 || l.texto.chars().any(|c| alphabet(c) == Some(main)))
        .collect()
}

/// One line per sentence, cut at the quietest instant near where each one should end.
fn sentences(line: Line, loud: &[f32]) -> Vec<Line> {
    let letters: Vec<char> = line.texto.trim().chars().collect();
    let mut parts: Vec<String> = Vec::new();
    let mut part = String::new();
    for (i, c) in letters.iter().enumerate() {
        part.push(*c);
        let next = letters.get(i + 1);
        let wide = matches!(c, '。' | '！' | '？');
        if ENDS.contains(c) && next.is_some_and(|n| wide && !ENDS.contains(n) || n.is_whitespace()) {
            // "Oh." or "Mr." alone goes with the next sentence.
            if part.trim().chars().count() >= if wide { 4 } else { 9 } {
                parts.push(std::mem::take(&mut part).trim().to_owned());
            }
        }
    }
    match parts.last_mut() {
        Some(last) if part.trim().chars().count() < 4 => last.push_str(&part),
        _ => parts.push(part.trim().to_owned()),
    }
    let total: usize = parts.iter().map(|p| p.chars().count()).sum();
    let length = line.fim - line.inicio;
    if parts.len() < 2 || length < 1.2 {
        return vec![line];
    }
    let mut out = Vec::new();
    let (mut start, mut said) = (line.inicio, 0);
    let last = parts.len() - 1;
    for (i, texto) in parts.into_iter().enumerate() {
        let share = texto.chars().count() as f64 / total as f64 * length;
        said += texto.chars().count();
        let fim = if i == last {
            line.fim
        } else {
            let guess = line.inicio + length * said as f64 / total as f64;
            let reach = (share * 0.45).clamp(0.3, 1.2);
            let (a, b) = ((start + 0.3).max(guess - reach), (line.fim - 0.3).min(guess + reach));
            let (a, b) = ((a * STEPS) as usize + 2, ((b * STEPS) as usize).min(loud.len().saturating_sub(3)));
            (a..b)
                .min_by(|x, y| {
                    let around = |s: usize| loud[s - 2..=s + 2].iter().sum::<f32>();
                    around(*x).total_cmp(&around(*y))
                })
                .map_or(guess, |s| s as f64 / STEPS)
        };
        if fim > start {
            out.push(Line { inicio: start, fim, texto });
            start = fim;
        }
    }
    out
}

// ------------------------------------------------------------------ text

#[derive(Deserialize)]
struct Ask {
    idioma: String,
    texto: String,
    /// Seconds available for the line; asks for a shorter text when it is tight.
    #[serde(default)]
    segundos: f64,
    /// Previous translation that did not fit.
    #[serde(default)]
    longa: String,
}

#[derive(Serialize)]
struct Asked {
    pedido: String,
}

fn language(code: &str) -> Option<(&'static str, f64)> {
    // Name for the translator and characters per second of natural speech.
    Some(match code {
        "pt" => ("Brazilian Portuguese", 15.5),
        "en" => ("English", 15.5),
        "es" => ("Latin American Spanish", 16.),
        "zh" => ("Simplified Chinese", 4.8),
        "hi" => ("Hindi", 13.5),
        "ar" => ("Modern Standard Arabic", 13.),
        _ => return None,
    })
}

/// Expected length of a text in natural speech.
fn expected(text: &str, code: &str) -> Option<f64> {
    let speech = text.chars().filter(|c| !PAUSES.contains(c) && !ENDS.contains(c)).count();
    let pauses = text.chars().filter(|c| PAUSES.contains(c) || ENDS.contains(c)).count();
    Some(speech as f64 / language(code)?.1 + pauses.saturating_sub(1) as f64 * 0.18 + 0.15)
}

/// Whisper sometimes writes a site address the way it was read aloud.
fn written(text: &str) -> String {
    const ALOUD: &str = " com ponto br";
    let small = text.to_ascii_lowercase();
    match small.find(ALOUD) {
        Some(at) => {
            let name = small[..at].strip_suffix(" ponto").map_or(at, str::len);
            format!("{}.com.br{}", &text[..name], &text[at + ALOUD.len()..])
        }
        None => text.to_owned(),
    }
}

/// Site and e-mail addresses, as byte ranges.
fn addresses(text: &str) -> Vec<std::ops::Range<usize>> {
    let inside = |c: char| c.is_ascii_alphanumeric() || "._-@/:".contains(c);
    let mut found = Vec::new();
    let mut at = 0;
    for piece in text.split(|c| !inside(c)) {
        let start = text[at..].find(piece).map_or(at, |i| at + i);
        at = start + piece.len();
        let word = piece.trim_matches(|c: char| !c.is_ascii_alphanumeric());
        let host = word.split('/').find(|p| p.contains('.')).unwrap_or("");
        let end = host.rsplit('.').next().unwrap_or("");
        if host.len() >= 5 && end.len() >= 2 && end.chars().all(|c| c.is_ascii_alphabetic()) {
            let from = start + piece.find(word).unwrap_or(0);
            found.push(from..from + word.len());
        }
    }
    found
}

/// The translator misspells addresses now and then: the original ones win.
fn keep_addresses(text: &str, original: &str) -> String {
    let (theirs, ours) = (addresses(text), addresses(original));
    if ours.is_empty() || theirs.len() != ours.len() {
        return text.to_owned();
    }
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    for (t, o) in theirs.into_iter().zip(ours) {
        out.push_str(&text[at..t.start]);
        out.push_str(&original[o]);
        at = t.end;
    }
    out + &text[at..]
}

/// The Hy-MT3 instruction for one line of dialogue. The previous line is not
/// sent as context: this small model then answers with that line instead.
fn prompt(data: &[u8]) -> Option<Vec<u8>> {
    let ask: Ask = from(data)?;
    let (name, _) = language(&ask.idioma)?;
    let mut text = format!(
        "Translate the following text into {name}. Note that you should **only output the translated result without any additional explanation**. It is spoken dialogue for dubbing: keep it natural"
    );
    if !ask.longa.is_empty() {
        let limit = (ask.segundos * language(&ask.idioma)?.1 * 1.1).max(6.) as usize;
        text.push_str(&format!(
            ", and much shorter than \"{}\", with at most {limit} characters, keeping the main meaning",
            ask.longa
        ));
    }
    if matches!(ask.idioma.as_str(), "hi" | "ar") {
        text.push_str(", and write every number in words");
    }
    text.push_str(&format!(":\n\n{}", written(&ask.texto)));
    Some(ok(&to(&Asked { pedido: text })))
}

#[derive(Deserialize)]
struct Answer {
    idioma: String,
    resposta: String,
    segundos: f64,
    /// The line that was translated.
    #[serde(default)]
    original: String,
}

#[derive(Serialize)]
struct Translation {
    texto: String,
    previsto: f64,
    /// The text would need more than the fastest natural speech.
    longa: bool,
}

/// Cleans the translator's answer and tells whether it fits the line.
fn reply(data: &[u8]) -> Option<Vec<u8>> {
    let answer: Answer = from(data)?;
    let body = answer.resposta.rsplit("</think>").next()?.trim();
    let text = spoken(body.lines().find(|l| !l.trim().is_empty()).unwrap_or(""));
    let pairs = [('"', '"'), ('“', '”'), ('«', '»'), ('「', '」'), ('\'', '\'')];
    let mut text = text.as_str();
    for (open, close) in pairs {
        if let Some(inner) = text.strip_prefix(open).and_then(|t| t.strip_suffix(close))
            && !inner.contains(open)
        {
            text = inner.trim();
        }
    }
    let texto = keep_addresses(text, &written(&answer.original));
    let previsto = expected(&texto, &answer.idioma)?;
    Some(ok(&to(&Translation {
        texto,
        previsto,
        longa: previsto > answer.segundos * MAX_SPEED + 0.2,
    })))
}

// ------------------------------------------------------------------ takes

#[derive(Deserialize)]
struct Fit {
    taxa: u32,
    saida: u32,
    idioma: String,
    texto: String,
    /// Length of the original line.
    alvo: f64,
    /// Time until the next line starts (or the video ends).
    maximo: f64,
    /// Loudness of the original line, 0 to keep the take as it came.
    #[serde(default)]
    rms: f32,
}

#[derive(Serialize)]
struct Fitted {
    velocidade: f64,
    segundos: f64,
    /// The voice model stumbled (silence, repetition or cut): try another seed.
    refazer: bool,
}

/// Trims, times, resamples and levels one synthesized line.
fn fit(data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let fit: Fit = from(arg)?;
    let pcm = samples(data)?;
    if !(8000..=192_000).contains(&fit.taxa)
        || !(8000..=192_000).contains(&fit.saida)
        || !(fit.maximo > 0. && fit.maximo.is_finite() && fit.alvo > 0. && fit.alvo.is_finite())
    {
        return None;
    }
    let rate = f64::from(fit.taxa);
    let window = (fit.taxa / 100) as usize;
    let peak = pcm.chunks(window).map(rms).fold(0., f32::max);
    let floor = (peak * 0.02).max(2e-4);
    let spoken = |chunk: &[f32]| rms(chunk) > floor;
    let first = pcm.chunks(window).position(spoken);
    let last = pcm.chunks(window).rposition(spoken);
    let (Some(first), Some(last)) = (first, last) else {
        return Some(with_audio(
            &to(&Fitted { velocidade: 1., segundos: 0., refazer: true }),
            std::iter::empty(),
        ));
    };
    let start = (first * window).saturating_sub(window * 2);
    let end = ((last + 1) * window + window * 5).min(pcm.len());
    let take = &pcm[start..end];
    let length = take.len() as f64 / rate;
    let expected = expected(&fit.texto, &fit.idioma)?;
    // Lines may run a little past the original, never over the next one.
    let room = fit.maximo.min(fit.alvo * 1.25 + 0.4).max(fit.alvo.min(fit.maximo));
    let speed = if length > room {
        (length / room).min(MAX_SPEED.max(length / fit.maximo).min(2.))
    } else if length < fit.alvo * 0.85 {
        (length / fit.alvo).max(MIN_SPEED)
    } else {
        1.
    };
    let mut audio = take.to_vec();
    if (speed - 1.).abs() > 0.01 {
        audio = stretch(Tempo::new(fit.taxa, 1, speed, Pitch::Preserve)?, &audio, length / speed * rate);
    }
    if fit.taxa != fit.saida {
        let frames = audio.len() as f64 * f64::from(fit.saida) / rate;
        audio = stretch(Tempo::output_resampler(fit.taxa, fit.saida, 1), &audio, frames);
    }
    let out = f64::from(fit.saida);
    audio.truncate((fit.maximo * out) as usize);
    let fade = ((out * 0.012) as usize).min(audio.len() / 2);
    let total = audio.len();
    for i in 0..fade {
        let gain = (i as f32 + 0.5) / fade as f32;
        audio[i] *= gain;
        audio[total - 1 - i] *= gain;
    }
    let level = active(&audio, fit.saida);
    let mut gain = if fit.rms > 1e-4 && level > 1e-5 {
        (fit.rms / level).clamp(0.12, 6.)
    } else {
        1.
    };
    let top = audio.iter().fold(0_f32, |m, v| m.max(v.abs()));
    gain = gain.min(0.95 / top.max(1e-6));
    let header = to(&Fitted {
        velocidade: speed,
        segundos: total as f64 / out,
        refazer: length > expected * 2.4 + 1.5 || length < expected * 0.3,
    });
    Some(with_audio(&header, audio.into_iter().map(|v| v * gain)))
}

#[derive(Deserialize)]
struct Heard {
    texto: String,
    ouvido: String,
}

#[derive(Serialize)]
struct Checked {
    /// 0 to 1: how much of the line a listener understands.
    nota: f64,
    /// Good enough to stop trying other seeds.
    clara: bool,
}

/// Compares the line with what the speech recognizer heard in the take. Cloned
/// voices sometimes come out as gibberish of the right length, which only
/// listening reveals.
fn check(data: &[u8]) -> Option<Vec<u8>> {
    let heard: Heard = from(data)?;
    if heard.texto.len().max(heard.ouvido.len()) > 20_000 {
        return Some(status(STATUS_LIMIT));
    }
    let (want, got) = (letters(&heard.texto), letters(&heard.ouvido));
    if want.is_empty() {
        return Some(ok(&to(&Checked { nota: 1., clara: true })));
    }
    // A recognizer that loops must not cost more than the line itself.
    let got = &got[..got.len().min(want.len() * 3)];
    let mut row: Vec<usize> = (0..=got.len()).collect();
    for (i, a) in want.iter().enumerate() {
        let mut diagonal = row[0];
        row[0] = i + 1;
        for (j, b) in got.iter().enumerate() {
            let cost = (diagonal + usize::from(a != b)).min(row[j] + 1).min(row[j + 1] + 1);
            diagonal = std::mem::replace(&mut row[j + 1], cost);
        }
    }
    let nota = 1. - row[got.len()] as f64 / want.len().max(got.len()) as f64;
    // Very short lines ("Oi!") are easily misheard.
    Some(ok(&to(&Checked { nota, clara: nota >= if want.len() < 8 { 0.5 } else { 0.75 } })))
}

/// Letters and digits only, without case nor Latin accents.
fn letters(text: &str) -> Vec<char> {
    text.chars()
        .flat_map(char::to_lowercase)
        .filter(|c| c.is_alphanumeric())
        .map(|c| match c {
            'á' | 'à' | 'â' | 'ã' | 'ä' => 'a',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'í' | 'ì' | 'î' | 'ï' => 'i',
            'ó' | 'ò' | 'ô' | 'õ' | 'ö' => 'o',
            'ú' | 'ù' | 'û' | 'ü' => 'u',
            'ç' => 'c',
            'ñ' => 'n',
            'أ' | 'إ' | 'آ' => 'ا',
            'ى' => 'ي',
            'ة' => 'ه',
            c => c,
        })
        .collect()
}

/// Loudness of the parts with speech, so pauses do not raise the volume.
fn active(pcm: &[f32], rate: u32) -> f32 {
    let mut parts: Vec<f32> = pcm.chunks((rate / 50) as usize).map(rms).collect();
    let peak = parts.iter().copied().fold(0., f32::max);
    parts.retain(|v| *v > peak * 0.1);
    let energy: f32 = parts.iter().map(|v| v * v).sum();
    (energy / parts.len().max(1) as f32).sqrt()
}

fn stretch(mut tempo: Tempo, input: &[f32], frames: f64) -> Vec<f32> {
    let frames = frames.round() as usize;
    let mut out = Vec::with_capacity(frames + BLOCK);
    let mut block = [0_f32; BLOCK];
    let mut rest = input;
    let mut ended = false;
    loop {
        if !rest.is_empty() {
            let taken = tempo.push(&rest[..rest.len().min(BLOCK)]);
            rest = &rest[taken..];
        } else if !ended {
            tempo.finish();
            ended = true;
        }
        let read = tempo.read(&mut block);
        out.extend_from_slice(&block[..read]);
        if (ended && read == 0) || out.len() >= frames + BLOCK {
            break;
        }
    }
    out.resize(frames.max(1), 0.);
    out
}

// ------------------------------------------------------------------ mix

#[derive(Deserialize)]
struct Mix {
    taxa: u32,
    /// First frame of this block.
    inicio: u64,
    /// `[start, end]` in seconds of the lines that were dubbed.
    falas: Vec<[f64; 2]>,
    /// Volume of the music and effects, 1 as recorded.
    fundo: f32,
}

/// One block of the final sound: `background`, `original voice` (interleaved
/// stereo) and `takes` (mono) in; interleaved stereo out. Outside the dubbed
/// lines the original voice stays, with its laughs, breaths and shouts.
fn mix(data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let mix: Mix = from(arg)?;
    let input = samples(data)?;
    if !input.len().is_multiple_of(5) || mix.taxa == 0 || !(0. ..=2.).contains(&mix.fundo) {
        return None;
    }
    let frames = input.len() / 5;
    let (background, rest) = input.split_at(frames * 2);
    let (voice, takes) = rest.split_at(frames * 2);
    let rate = f64::from(mix.taxa);
    let fade = 0.05;
    let near: Vec<[f64; 2]> = mix
        .falas
        .iter()
        .copied()
        .filter(|[a, b]| {
            *b + 1. > mix.inicio as f64 / rate
                && *a - 1. < (mix.inicio + frames as u64) as f64 / rate
        })
        .collect();
    let mut out = status(STATUS_OK);
    out.reserve(frames * 8);
    for i in 0..frames {
        let t = (mix.inicio + i as u64) as f64 / rate;
        let mut keep = 1_f64;
        for [a, b] in &near {
            // The mask opens a little earlier and closes later than the recognized words.
            let distance = (a - 0.12 - t).max(t - b - 0.18);
            keep = keep.min((distance / fade).clamp(0., 1.));
        }
        for c in 0..2 {
            let value = background[i * 2 + c] * mix.fundo
                + voice[i * 2 + c] * keep as f32
                + takes[i];
            out.extend_from_slice(&soft(value).to_le_bytes());
        }
    }
    Some(out)
}

/// Transparent up to 0.9; above it the peaks round off instead of clipping.
fn soft(x: f32) -> f32 {
    let size = x.abs();
    if size <= 0.9 { x } else { x.signum() * (0.9 + 0.09 * ((size - 0.9) / 0.09).tanh()) }
}

#[cfg(test)]
mod tests {
    #[test]
    fn lines_move_to_where_the_voice_is() {
        // Speech at 5–6.5 s and 8–9 s, silence elsewhere.
        let mut pcm = vec![0_f32; RATE * 12];
        for (a, b) in [(5., 6.5), (8., 9.)] {
            for i in (a * RATE as f64) as usize..(b * RATE as f64) as usize {
                pcm[i] = (i as f32 * 0.08).sin() * 0.2;
            }
        }
        let loud = run(OP_ENVELOPE, &bytes(&pcm), &[]).unwrap();
        assert_eq!(loud.len(), 1 + 600 * 4);
        let ask = json!({"falas": [
            {"inicio": 0.5, "fim": 4., "texto": "I heard you"},
            {"inicio": 4., "fim": 7.5, "texto": "talking last night."},
            {"inicio": 7.5, "fim": 11., "texto": "Really?"},
            {"inicio": 11., "fim": 12., "texto": "Thank you."}]});
        let out: Value = serde_json::from_slice(&run(OP_ALIGN, &loud[1..], &to(&ask)).unwrap()[1..]).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 2);
        assert_eq!(out[0]["texto"], "I heard you talking last night.");
        assert!((out[0]["inicio"].as_f64().unwrap() - 5.).abs() < 0.05);
        assert!((out[0]["fim"].as_f64().unwrap() - 6.5).abs() < 0.05);
        assert!((out[1]["inicio"].as_f64().unwrap() - 8.).abs() < 0.05);
        let found: Value = serde_json::from_slice(&run(OP_ALIGN, &loud[1..], br#"{"falas":[]}"#).unwrap()[1..]).unwrap();
        assert_eq!(found.as_array().unwrap().len(), 2);
        let kept: Value = serde_json::from_slice(
            &run(OP_ALIGN, &loud[1..], &to(&json!({"manter": true, "falas": [{"inicio": 1., "fim": 2., "texto": "Oi"}]}))).unwrap()[1..],
        )
        .unwrap();
        assert_eq!(kept[0]["inicio"], 1.);
    }

    use super::*;
    use serde_json::{Value, json};

    #[test]
    fn a_stretch_is_split_at_the_pause_between_sentences() {
        // One stretch of 1–5 s with a short pause at 2.9 s.
        let mut loud = vec![0_f32; 300];
        loud[50..250].fill(0.2);
        loud[142..149].fill(0.01);
        let bytes: Vec<u8> = loud.iter().flat_map(|v| v.to_le_bytes()).collect();
        let ask = |texto: &str| json!({"dividir": true, "falas": [{"inicio": 1., "fim": 5., "texto": texto}]});
        let split = |texto: &str| -> Value { serde_json::from_slice(&run(OP_ALIGN, &bytes, &to(&ask(texto))).unwrap()[1..]).unwrap() };
        let out = split("You are a jerk, Tom. Look, Celia, we have to go.");
        assert_eq!(out.as_array().unwrap().len(), 2);
        assert_eq!(out[0]["texto"], "You are a jerk, Tom.");
        assert!((out[0]["fim"].as_f64().unwrap() - 2.9).abs() < 0.1);
        assert_eq!(out[1]["fim"], 5.);
        assert_eq!(split("Mr. Smith is here, isn't he?").as_array().unwrap().len(), 1);
        assert_eq!(split("你好，很高兴见到你。你叫什么名字？").as_array().unwrap().len(), 2);
        let line = |inicio: f64, texto: &str| json!({"inicio": inicio, "fim": inicio + 0.4, "texto": texto});
        let mixed = json!({"dividir": true, "falas": [line(1., "This is pretty freaky."), line(2., "嗯。")]});
        let out: Value = serde_json::from_slice(&run(OP_ALIGN, &bytes, &to(&mixed)).unwrap()[1..]).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 1);
    }

    fn bytes(x: &[f32]) -> Vec<u8> {
        x.iter().flat_map(|v| v.to_le_bytes()).collect()
    }
    fn call(op: u32, data: &[u8], arg: &Value) -> Vec<u8> {
        let out = run(op, data, arg.to_string().as_bytes()).unwrap();
        assert_eq!(out[0], STATUS_OK);
        out[1..].to_vec()
    }
    fn value(out: &[u8]) -> Value {
        serde_json::from_slice(out).unwrap()
    }
    fn audio(out: &[u8]) -> (Value, Vec<f32>) {
        let n = u32::from_le_bytes(out[..4].try_into().unwrap()) as usize;
        (value(&out[4..4 + n]), samples(&out[4 + n..]).unwrap())
    }
    fn tone(rate: usize, hz: f64, seconds: f64, gain: f32) -> Vec<f32> {
        (0..(rate as f64 * seconds) as usize)
            .map(|i| {
                let t = i as f64 / rate as f64;
                let wave: f64 = (1..6)
                    .map(|k| (std::f64::consts::TAU * hz * f64::from(k) * t).sin() / f64::from(k))
                    .sum();
                wave as f32 * gain
            })
            .collect()
    }

    #[test]
    fn lines_join_sentences_split_long_ones_and_drop_sounds() {
        let input = json!([
            {"inicio": 0.0, "fim": 1.0, "texto": "- Eu não"},
            {"inicio": 1.1, "fim": 2.0, "texto": "acredito."},
            {"inicio": 3.0, "fim": 4.0, "texto": "[música]"},
            {"inicio": 4.0, "fim": 5.0, "texto": "♪ ♪"},
            {"inicio": 6.0, "fim": 20.0, "texto": "Uma frase muito longa que passa do limite. Outra frase também longa que continua depois."},
        ]);
        let out = value(&call(OP_LINES, input.to_string().as_bytes(), &json!({})));
        let out = out.as_array().unwrap();
        assert_eq!(out.len(), 3);
        assert_eq!(out[0]["texto"], "Eu não acredito.");
        assert_eq!(out[1]["texto"], "Uma frase muito longa que passa do limite.");
        assert_eq!(out[1]["fim"], out[2]["inicio"]);
        assert_eq!(out[2]["fim"], 20.0);
    }

    #[test]
    fn pitch_finds_the_voice_without_octave_errors() {
        for hz in [95., 130., 210., 310.] {
            let out = value(&call(OP_PITCH, &bytes(&tone(RATE, hz, 0.6, 0.2)), &json!({})));
            let f0 = out["f0"].as_f64().unwrap();
            assert!((f0 / hz - 1.).abs() < 0.03, "{hz} -> {f0}");
        }
        assert_eq!(value(&call(OP_PITCH, &bytes(&[0.; 9000]), &json!({})))["f0"], 0.0);
    }

    #[test]
    fn people_are_grouped_numbered_and_receive_voices() {
        // Two voices; the short line has a weak embedding and the last one none.
        let vectors = [[1., 0., 0.1], [0., 1., 0.], [0.9, 0.2, 0.], [0.1, 0.8, 0.3], [0.5, 0.3, 0.2], [0., 0., 0.]];
        let arg = json!({"dimensao": 3, "femininas": [6, 7], "masculinas": [1, 2], "falas": [
            {"segundos": 3.0, "f0": 110.0}, {"segundos": 2.0, "f0": 220.0}, {"segundos": 5.0, "f0": 118.0},
            {"segundos": 4.0, "f0": 230.0}, {"segundos": 0.5}, {"segundos": 0.2}]});
        let out = value(&call(OP_SPEAKERS, &bytes(&vectors.concat()), &arg));
        assert_eq!(out["falas"], json!([0, 1, 0, 1, 0, 0]));
        assert_eq!(out["pessoas"][0]["voz"], 1);
        assert_eq!(out["pessoas"][1]["voz"], 6);
        assert_eq!(out["pessoas"][1]["referencia"], json!([1, 3]));
        let one = json!({"dimensao": 3, "pessoas": 1, "falas": arg["falas"]});
        let out = value(&call(OP_SPEAKERS, &bytes(&vectors.concat()), &one));
        assert_eq!(out["pessoas"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn prompts_name_the_language_and_answers_are_cleaned() {
        let ask = json!({"idioma": "hi", "texto": "Run!"});
        let text = value(&call(OP_PROMPT, ask.to_string().as_bytes(), &json!({})));
        let text = text["pedido"].as_str().unwrap();
        assert!(text.contains("into Hindi") && text.contains("numbers") | text.contains("number"));
        assert!(text.ends_with("Run!"));
        let answer = json!({"idioma": "pt", "resposta": "\"Corra, agora!\"\n\n(Nota: tradução)", "segundos": 1.0});
        let out = value(&call(OP_REPLY, answer.to_string().as_bytes(), &json!({})));
        assert_eq!(out["texto"], "Corra, agora!");
        assert_eq!(out["longa"], false);
        for (from, to, right) in [
            ("Acesse smellsliketech.com.br ou ligue.", "Visit acesssmelliketech.com.br or call.", "Visit smellsliketech.com.br or call."),
            ("Visite Loja ponto com ponto BR hoje.", "访问loja.com.br吧。", "访问Loja.com.br吧。"),
            ("Visite Loja com ponto BR.", "Visit Loja.com.br.", "Visit Loja.com.br."),
            ("Escreva para a@b.com.", "Write to me.", "Write to me."),
            ("Vamos. Agora", "Let's go.Now", "Let's go.Now"),
        ] {
            let answer = json!({"idioma": "en", "resposta": to, "original": from, "segundos": 9.0});
            assert_eq!(value(&call(OP_REPLY, answer.to_string().as_bytes(), &json!({})))["texto"], right);
        }
        let answer = json!({"idioma": "zh", "resposta": "我不敢相信过了这么久你又回来了。", "segundos": 1.0});
        assert_eq!(value(&call(OP_REPLY, answer.to_string().as_bytes(), &json!({})))["longa"], true);
        assert_eq!(run(OP_PROMPT, br#"{"idioma":"xx","texto":"a"}"#, b"").unwrap()[0], STATUS_INVALID);
    }

    #[test]
    fn takes_fit_the_line_keep_the_pitch_and_the_level() {
        let mut take = vec![0.; 22_050];
        take.extend(tone(44_100, 200., 3., 0.4));
        take.extend(vec![0.; 44_100]);
        let arg = json!({"taxa": 44100, "saida": 48000, "idioma": "pt", "texto": "Uma frase com tamanho de três segundos falada.",
            "alvo": 2.0, "maximo": 2.6, "rms": 0.1});
        let (head, pcm) = audio(&call(OP_FIT, &bytes(&take), &arg));
        assert!(head["segundos"].as_f64().unwrap() <= 2.6);
        assert!((1.1..1.4).contains(&head["velocidade"].as_f64().unwrap()), "{head}");
        assert_eq!(head["refazer"], false);
        assert!((active(&pcm, 48000) - 0.1).abs() < 0.015);
        let middle: Vec<f32> = pcm[20_000..90_000].chunks_exact(3).map(|c| c.iter().sum::<f32>() / 3.).collect();
        let f0 = value(&call(OP_PITCH, &bytes(&middle), &json!({})))["f0"].as_f64().unwrap();
        assert!((f0 - 200.).abs() < 8., "{f0}");
        let (head, pcm) = audio(&call(OP_FIT, &bytes(&[0.; 5000]), &arg));
        assert!(head["refazer"].as_bool().unwrap() && pcm.is_empty());
    }

    #[test]
    fn mix_replaces_only_the_dubbed_lines_across_blocks() {
        let frames = 4000;
        let block = |inicio: u64| {
            let mut data = vec![0.1; frames * 2];
            data.extend(vec![0.2; frames * 2]);
            data.extend(vec![0.05; frames]);
            let out = call(OP_MIX, &bytes(&data), &json!({"taxa": 1000, "inicio": inicio, "fundo": 1.0, "falas": [[3.0, 5.0]]}));
            samples(&out).unwrap()
        };
        let (a, b) = (block(0), block(4000));
        assert!((a[0] - 0.35).abs() < 1e-6);
        assert!((a[3500 * 2] - 0.15).abs() < 1e-6);
        assert!((b[500 * 2] - 0.15).abs() < 1e-6);
        assert!((b[1500 * 2] - 0.35).abs() < 1e-6);
        assert!(soft(3.) < 1. && soft(0.5) == 0.5);
    }

    #[test]
    fn fbank_has_the_shape_and_no_mean() {
        let out = call(OP_FBANK, &bytes(&tone(RATE, 220., 1., 0.3)), &json!({}));
        let bank = samples(&out).unwrap();
        assert_eq!(bank.len(), 98 * 80);
        let mean: f32 = (0..98).map(|f| bank[f * 80 + 7]).sum::<f32>() / 98.;
        assert!(mean.abs() < 1e-3);
    }

    #[test]
    fn takes_are_checked_by_what_was_heard() {
        let check = |texto: &str, ouvido: &str| value(&call(OP_CHECK, json!({"texto": texto, "ouvido": ouvido}).to_string().as_bytes(), &json!({})));
        assert_eq!(check("Não estou assustado, mas é...", "nao estou assustado mas e")["nota"], 1.);
        assert_eq!(check("Olha, Celia, temos que seguir nossas paixões.", "Olha a Célia, temos que seguir nossas paixões")["clara"], true);
        assert_eq!(check("Por que você não admite?", "Nur shredum cor")["clara"], false);
        assert_eq!(check("我们必须追随自己的热情。", "我们必须追随自己的热情")["nota"], 1.);
        assert_eq!(check("Tudo bem.", "")["nota"], 0.);
        assert_eq!(check("Não.", &"não ".repeat(500))["clara"], false);
        // Every operation has to pass through the shared entry point of the three apps.
        for op in OP_LINES..=OP_CHECK {
            assert!(crate::text_tools::run(op, b"{}", b"{}").is_some(), "op {op}");
        }
    }

    #[test]
    fn hostile_calls_are_refused_without_panics() {
        for op in OP_LINES..=OP_CHECK {
            for data in [&b""[..], b"{}", b"[1]", &[255; 7], &[0; 4096]] {
                for arg in [&b""[..], b"{}", br#"{"taxa":0,"inicio":0,"falas":[],"fundo":1}"#,
                    br#"{"dimensao":1024,"falas":[]}"#, br#"{"taxa":44100,"saida":44100,"idioma":"pt","texto":"","alvo":1e-9,"maximo":1e-9}"#] {
                    let _ = run(op, data, arg);
                }
            }
        }
    }
}
