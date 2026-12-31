//! Dubbing in sync with the original voice. A line is spoken in parts, one for
//! each stretch between the pauses of the original; every part gets its own
//! words, its own translation and its own take, which starts and ends with it.

use serde::{Deserialize, Serialize};

use crate::dubbing::{ENDS, Line, MAX_LINE, MAX_LINES, PAUSES, STEPS, familiar, floor_of, from, ok, samples, speed_of, split, spoken, to};
use crate::text_tools::{STATUS_LIMIT, status};

/// A silence this long (in 20 ms steps) is heard as a pause, and seen on the lips.
const PAUSE: usize = 14;
/// Shorter parts are spoken together with their neighbour.
const SHORT: f64 = 0.5;
const MOST_PARTS: usize = 6;
/// Marks the pauses in a text, for the translator and between the operations.
pub(crate) const MARK: char = '|';

#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Phrase {
    inicio: f64,
    fim: f64,
    texto: String,
    #[serde(default)]
    partes: Vec<Line>,
}

// ------------------------------------------------------------------ words

struct Word {
    from: usize,
    to: usize,
    weight: f64,
    letters: usize,
    /// 2 ends a sentence, 1 is a comma.
    mark: u8,
    cue: usize,
    at: f64,
}

fn ideograph(c: char) -> bool {
    matches!(c as u32, 0x3040..=0x30ff | 0x3400..=0x9fff)
}

/// Words and how long each one takes to say, in letters. Chinese and Japanese break anywhere.
fn words(text: &str) -> Vec<Word> {
    let mut out: Vec<Word> = Vec::new();
    let mut open = false;
    for (i, c) in text.char_indices() {
        if c.is_whitespace() {
            open = false;
            continue;
        }
        let letter = c.is_alphanumeric();
        // Punctuation never starts a word: a loose dash or "?" stays with the previous one.
        if out.is_empty() || (letter && (!open || ideograph(c))) {
            out.push(Word { from: i, to: i, weight: 0.6, letters: 0, mark: 0, cue: 0, at: 0. });
        }
        let Some(word) = out.last_mut() else { continue };
        open = !ideograph(c);
        word.to = i + c.len_utf8();
        word.letters += if ideograph(c) { 3 } else { usize::from(letter) };
        word.weight += match c {
            c if c.is_ascii_digit() => 3.,
            c if ideograph(c) => 2.6,
            c if c.is_alphanumeric() => 1.,
            _ => 0.,
        };
        if ENDS.contains(&c) {
            word.mark = 2;
        } else if PAUSES.contains(&c) {
            word.mark = 1;
        } else if letter {
            word.mark = 0;
        }
    }
    out
}

/// How badly `said` seconds of words fill a part of `length` seconds.
fn mismatch(said: f64, length: f64) -> f64 {
    let d = said - length;
    d * d / (0.4 * length + 0.15)
}

/// People pause after punctuation, hardly ever after "o", "e" or "the".
fn pause_after(word: &Word, gap: f64) -> f64 {
    let heard = (gap / 0.25).min(1.);
    match word.mark {
        2 => 1.2 * heard,
        1 => 0.6 * heard,
        _ if word.letters <= 2 => -0.25,
        _ => 0.,
    }
}

// ------------------------------------------------------------------ phrases

#[derive(Deserialize)]
struct Hear {
    falas: Vec<Line>,
    /// How far, in seconds, the recognizer may have misplaced the lines.
    #[serde(default)]
    folga: f64,
    /// Lines written by a person stay even where the separated voice is silent.
    #[serde(default)]
    manter: bool,
}

#[derive(Clone, Copy)]
struct Part {
    from: f64,
    to: f64,
    /// Words `[first, last)`.
    first: usize,
    last: usize,
}

impl Part {
    fn length(&self) -> f64 {
        self.to - self.from
    }
}

/// Stretches between audible pauses, in seconds.
fn voiced(loud: &[f32]) -> Vec<Part> {
    let Some(floor) = floor_of(loud) else {
        return Vec::new();
    };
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
            Some(last) if start - last.1 < PAUSE => last.1 = at,
            _ => found.push((start, at)),
        }
    }
    found.retain(|(a, b)| b - a >= 7);
    let mut parts = Vec::new();
    for (a, b) in found {
        breathe(loud, floor, a, b, &mut parts);
    }
    parts
        .into_iter()
        .map(|(a, b)| Part { from: a as f64 / STEPS, to: b as f64 / STEPS, first: 0, last: 0 })
        .collect()
}

/// A long stretch is held at its shorter pauses too, so the new voice never drifts away.
fn breathe(loud: &[f32], floor: f32, a: usize, b: usize, out: &mut Vec<(usize, usize)>) {
    const LONG: usize = 140;
    const SIDE: usize = 45;
    let mut best = (0, 0);
    if b - a > LONG {
        let mut at = a + SIDE;
        while at < b - SIDE {
            let start = at;
            while at < b - SIDE && loud[at] <= floor {
                at += 1;
            }
            if at - start >= 6 && at - start > best.1 - best.0 {
                best = (start, at);
            }
            at += 1;
        }
    }
    if best.1 == 0 {
        out.push((a, b));
        return;
    }
    breathe(loud, floor, a, best.0, out);
    breathe(loud, floor, best.1, b, out);
}

/// Gives each stretch of voice the words said in it: in order, with the length
/// that fits, near where the recognizer heard them and ending at punctuation.
fn share(parts: &mut [Part], words: &[Word], cues: &[Line], slack: f64, rate: f64) {
    const SKIP: f64 = 0.6;
    let sum: Vec<f64> = std::iter::once(0.)
        .chain(words.iter().scan(0., |s, w| {
            *s += w.weight;
            Some(*s)
        }))
        .collect();
    // Lines come in order; a late end or an early start cannot pull the others back.
    let mut latest = 0_f64;
    let ends: Vec<f64> = cues
        .iter()
        .map(|c| {
            latest = latest.max(c.fim + slack);
            latest
        })
        .collect();
    let mut earliest = f64::MAX;
    let mut starts: Vec<f64> = cues
        .iter()
        .rev()
        .map(|c| {
            earliest = earliest.min(c.inicio - slack);
            earliest
        })
        .collect();
    starts.reverse();
    struct Row {
        low: usize,
        cost: Vec<f64>,
        /// Words before this part (after the skipped ones) and before the skipped ones.
        back: Vec<(u32, u32)>,
    }
    let mut rows: Vec<Row> = Vec::with_capacity(parts.len());
    let (mut before_low, mut before) = (0_usize, vec![0_f64]);
    for (i, part) in parts.iter().enumerate() {
        let gap = parts.get(i + 1).map_or(1., |next| next.from - part.to);
        let low = words.partition_point(|w| ends[w.cue] <= part.from).max(before_low);
        let high = words.partition_point(|w| starts[w.cue] < part.to).max(low).max(before_low + before.len() - 1);
        let own = words.partition_point(|w| starts[w.cue] < part.to);
        // Best cost of arriving here with `j` words used, skipping the ones no voice explains.
        let mut arrive = vec![(f64::MAX, 0_usize); high - low + 1];
        let mut best = (f64::MAX, before_low);
        for j in before_low..=high {
            if best.0 < f64::MAX {
                best.0 += SKIP;
            }
            if let Some(cost) = before.get(j - before_low)
                && *cost < best.0
            {
                best = (*cost, j);
            }
            if j >= low {
                arrive[j - low] = best;
            }
        }
        let length = part.length();
        let mut row = Row { low, cost: Vec::with_capacity(high - low + 1), back: Vec::with_capacity(high - low + 1) };
        for j in low..=high {
            let (cost, origin) = arrive[j - low];
            let mut chosen = (cost + 0.9 * length + 0.2, j, origin);
            if j > low && j <= own {
                let last = &words[j - 1];
                let end = pause_after(last, gap) + if words.get(j).is_none_or(|n| n.cue != last.cue) { 0.15 } else { 0. };
                let mut far = 0.;
                for k in (low..j).rev() {
                    let word = &words[k];
                    far += (part.from - word.at - 0.4).max(word.at - part.to - 0.4).max(0.) * 0.08;
                    let said = (sum[j] - sum[k]) / rate;
                    if said > length * 3. + 1.5 {
                        break;
                    }
                    let (cost, origin) = arrive[k - low];
                    // A drawn-out answer (several voices calling out together, for
                    // example) can be much slower than the rest of the dialogue.
                    // Keep its last words on the measured tail instead of treating
                    // the tail as noise. Only relax the cost inside the ASR cue.
                    let cue = &cues[last.cue];
                    let sustained = said < length && part.from >= cue.inicio - slack
                        && part.to <= cue.fim + slack && last.at >= part.from - 0.4;
                    let duration_cost = mismatch(said, length) * if sustained { 0.45 } else { 1. };
                    let total = cost + duration_cost + far - end;
                    if total < chosen.0 {
                        chosen = (total, k, origin);
                    }
                }
            }
            row.cost.push(chosen.0);
            row.back.push((chosen.1 as u32, chosen.2 as u32));
        }
        (before_low, before) = (low, row.cost.clone());
        rows.push(row);
    }
    let Some(row) = rows.last() else { return };
    let mut at = (0..row.cost.len())
        .min_by(|a, b| {
            let left = |i: usize| row.cost[i] + (words.len() - row.low - i) as f64 * SKIP;
            left(*a).total_cmp(&left(*b))
        })
        .unwrap_or(0)
        + row.low;
    for (part, row) in parts.iter_mut().zip(&rows).rev() {
        let (first, origin) = row.back[at - row.low];
        (part.first, part.last) = (first as usize, at);
        at = origin as usize;
    }
}

/// Splits a part where a sentence ends without a pause, at the quietest instant near it.
fn sentences(part: Part, words: &[Word], loud: &[f32], out: &mut Vec<Part>) {
    let weight = |a: usize, b: usize| words[a..b].iter().map(|w| w.weight).sum::<f64>();
    let total = weight(part.first, part.last);
    let cut = (part.first + 1..part.last)
        .filter(|&i| words[i - 1].mark == 2)
        // "Oh." or "Mr." alone goes with the next sentence.
        .filter(|&i| weight(part.first, i) >= 7. && weight(i, part.last) >= 5.)
        .find_map(|i| {
            let share = weight(part.first, i) / total;
            let guess = part.from + part.length() * share;
            let reach = (part.length() * share.min(1. - share) * 0.45).clamp(0.25, 1.);
            let (a, b) = ((part.from + 0.45).max(guess - reach), (part.to - 0.45).min(guess + reach));
            let (a, b) = ((a * STEPS) as usize + 2, ((b * STEPS) as usize).min(loud.len().saturating_sub(3)));
            (a..b)
                .min_by(|x, y| {
                    // A tie goes to the instant nearest to where the words should end.
                    let score = |s: usize| f64::from(loud[s - 2..=s + 2].iter().sum::<f32>()) * (1. + (s as f64 / STEPS - guess).abs());
                    score(*x).total_cmp(&score(*y))
                })
                .map(|s| (i, s as f64 / STEPS))
        });
    match cut {
        Some((i, at)) => {
            out.push(Part { to: at, last: i, ..part });
            sentences(Part { from: at, first: i, ..part }, words, loud, out);
        }
        None => out.push(part),
    }
}

/// Parts of one sentence that a voice model can say and a translator can keep together.
fn group(parts: &[Part], words: &[Word], out: &mut Vec<Vec<Part>>) {
    let [first, .., last] = parts else {
        out.push(parts.to_vec());
        return;
    };
    let gap = |i: usize| parts[i].from - parts[i - 1].to;
    let ends = |i: usize| words[parts[i].first - 1].mark;
    let long = last.to - first.from > MAX_LINE || parts.len() > MOST_PARTS;
    let at = (1..parts.len()).find(|&i| ends(i) == 2 || gap(i) >= 0.75).or_else(|| {
        long.then(|| {
            (1..parts.len()).max_by(|a, b| {
                let score = |i: usize| {
                    let middle = (i as f64 / parts.len() as f64 - 0.5).abs();
                    gap(i).min(1.) + if ends(i) > 0 { 0.6 } else { 0. } - middle
                };
                score(*a).total_cmp(&score(*b))
            })
        })?
    });
    match at {
        Some(i) => {
            group(&parts[..i], words, out);
            group(&parts[i..], words, out);
        }
        None => out.push(parts.to_vec()),
    }
}

/// Recognized lines to phrases, each with the parts between its pauses.
pub(crate) fn phrases(data: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let ask: Hear = from(arg)?;
    let loud = samples(data)?;
    if ask.falas.len() > MAX_LINES || !(0. ..=10.).contains(&ask.folga) {
        return Some(status(STATUS_LIMIT));
    }
    let mut cues: Vec<Line> = ask
        .falas
        .into_iter()
        .map(|l| Line { texto: spoken(&l.texto), ..l })
        .filter(|l| !l.texto.is_empty() && l.fim > l.inicio && l.inicio >= 0.)
        .collect();
    cues.sort_by(|a, b| a.inicio.total_cmp(&b.inicio));
    let mut text = String::new();
    let mut list: Vec<Word> = Vec::new();
    for (i, cue) in cues.iter().enumerate() {
        if !text.is_empty() {
            text.push(' ');
        }
        let base = text.len();
        text.push_str(&cue.texto);
        let mut mine = words(&cue.texto);
        let total: f64 = mine.iter().map(|w| w.weight).sum();
        let mut said = 0.;
        for word in &mut mine {
            word.at = cue.inicio + (cue.fim - cue.inicio) * (said + word.weight / 2.) / total;
            said += word.weight;
            (word.from, word.to, word.cue) = (word.from + base, word.to + base, i);
        }
        list.append(&mut mine);
    }
    let mut parts = voiced(&loud);
    if parts.len() > MAX_LINES * 4 {
        return Some(status(STATUS_LIMIT));
    }
    // The first round finds the pace of the speech, without the laughs and the noises.
    let mut rate = 15.;
    for _ in 0..3 {
        share(&mut parts, &list, &cues, ask.folga, rate);
        let used = parts.iter().filter(|p| p.last > p.first);
        let (mut letters, mut seconds) = (0., 0.);
        for p in used {
            letters += list[p.first..p.last].iter().map(|w| w.weight).sum::<f64>();
            seconds += p.length();
        }
        if seconds > 0. {
            rate = (letters / seconds).clamp(7., 26.);
        }
    }
    let mut whole: Vec<Part> = Vec::new();
    for part in parts.into_iter().filter(|p| p.last > p.first) {
        match whole.last_mut() {
            // A brief catch in the middle of an expression is not worth a cut in the new voice.
            Some(last)
                if part.from - last.to < 0.24 && list[part.first - 1].mark == 0 && part.length().min(last.length()) < 1.3 =>
            {
                (last.to, last.last) = (part.to, part.last);
            }
            _ => whole.push(part),
        }
    }
    let mut cut: Vec<Part> = Vec::new();
    for part in whole {
        sentences(part, &list, &loud, &mut cut);
    }
    let mut groups = Vec::new();
    if !cut.is_empty() {
        group(&cut, &list, &mut groups);
    }
    let mut out: Vec<Phrase> = Vec::new();
    for mut group in groups {
        while let Some(i) = (0..group.len()).find(|&i| group.len() > 1 && group[i].length() < SHORT) {
            let gap = |i: usize| group[i].from - group[i - 1].to;
            let next = match (i > 0, i + 1 < group.len()) {
                (true, true) if gap(i) <= gap(i + 1) => i,
                (_, true) => i + 1,
                _ => i,
            };
            let gone = group.remove(next);
            (group[next - 1].to, group[next - 1].last) = (gone.to, gone.last);
        }
        let line = |a: &Part, b: &Part| Line { inicio: a.from, fim: b.to, texto: text[list[a.first].from..list[b.last - 1].to].to_owned() };
        let (first, last) = (group.first()?, group.last()?);
        let whole = line(first, last);
        if group.len() == 1 && whole.fim - whole.inicio > MAX_LINE {
            out.extend(split(whole).into_iter().map(single));
            continue;
        }
        out.push(Phrase { inicio: whole.inicio, fim: whole.fim, texto: whole.texto, partes: group.iter().map(|p| line(p, p)).collect() });
    }
    if ask.manter {
        let mut heard = vec![false; cues.len()];
        for part in &cut {
            list[part.first..part.last].iter().for_each(|w| heard[w.cue] = true);
        }
        out.extend(cues.into_iter().zip(heard).filter(|(_, heard)| !heard).map(|(cue, _)| single(cue)));
        out.sort_by(|a, b| a.inicio.total_cmp(&b.inicio));
    }
    if out.len() > MAX_LINES {
        return Some(status(STATUS_LIMIT));
    }
    Some(ok(&to(&familiar(out))))
}

fn single(line: Line) -> Phrase {
    Phrase { inicio: line.inicio, fim: line.fim, texto: line.texto.clone(), partes: vec![line] }
}

impl crate::dubbing::Said for Phrase {
    fn said(&self) -> (&str, f64) {
        (&self.texto, self.fim - self.inicio)
    }
}

// ------------------------------------------------------------------ translation

/// The translated text shared by the parts of the original, joined by [`MARK`].
/// The marks kept by the translator say which words belong to which part; they
/// only move when a part would have to be said too fast or too slowly.
pub(crate) fn allot(answer: &str, parts: &[Line], code: &str) -> Option<String> {
    let rate = speed_of(code)?;
    let pieces: Vec<&str> = answer.split(MARK).map(str::trim).filter(|p| !p.is_empty()).collect();
    let whole = pieces.join(" ");
    if parts.len() < 2 {
        return Some(whole);
    }
    let list = words(&whole);
    let n = list.len();
    // Where the translator put each pause, in words.
    let marks: Option<Vec<usize>> = (pieces.len() == parts.len()).then(|| {
        let mut end = 0;
        pieces
            .iter()
            .map(|p| {
                end += p.len();
                let at = list.partition_point(|w| w.from < end);
                end += 1;
                at
            })
            .collect()
    });
    let scale = letters_per_weight(&list, &whole);
    let sum: Vec<f64> = std::iter::once(0.)
        .chain(list.iter().scan(0., |s, w| {
            *s += w.weight * scale / rate;
            Some(*s)
        }))
        .collect();
    let mut cost = vec![vec![f64::MAX; n + 1]; parts.len() + 1];
    let mut back = vec![vec![0_usize; n + 1]; parts.len() + 1];
    cost[0][0] = 0.;
    for (i, part) in parts.iter().enumerate() {
        let length = part.fim - part.inicio;
        for j in 0..=n {
            let moved = marks.as_ref().map_or(0., |m| m[i].abs_diff(j) as f64 * 0.5);
            let end = if j > 0 && j < n { pause_after(&list[j - 1], parts.get(i + 1).map_or(1., |n| n.inicio - part.fim)) } else { 0. };
            for k in 0..=j {
                if cost[i][k] == f64::MAX {
                    continue;
                }
                let own = if k == j { 4. } else { mismatch(sum[j] - sum[k], length) + moved - end };
                if cost[i][k] + own < cost[i + 1][j] {
                    (cost[i + 1][j], back[i + 1][j]) = (cost[i][k] + own, k);
                }
            }
        }
    }
    let mut at = n;
    let mut out = Vec::new();
    for i in (1..=parts.len()).rev() {
        let k = back[i][at];
        out.push(if k == at { "" } else { &whole[list[k].from..list[at - 1].to] });
        at = k;
    }
    out.reverse();
    Some(out.join(" | "))
}

/// Characters, as counted by the pace of each language, for one unit of weight.
fn letters_per_weight(list: &[Word], text: &str) -> f64 {
    let weight: f64 = list.iter().map(|w| w.weight).sum();
    let letters = text.chars().filter(|c| !PAUSES.contains(c) && !ENDS.contains(c)).count();
    if weight > 0. { letters as f64 / weight } else { 1. }
}

// ------------------------------------------------------------------ parts

#[derive(Serialize, Deserialize)]
struct Cast {
    falas: Vec<usize>,
    pessoas: Vec<serde_json::Map<String, serde_json::Value>>,
}

#[derive(Deserialize)]
struct Open {
    falas: Vec<Phrase>,
    textos: Vec<Option<String>>,
    volumes: Vec<f64>,
    elenco: Cast,
}

/// One part to be spoken, with the phrase it belongs to.
#[derive(Serialize)]
struct Piece {
    inicio: f64,
    fim: f64,
    texto: String,
    frase: [f64; 2],
    /// Voice samples to imitate, one per attempt in turn: a single stretch of the person each.
    amostras: [[f64; 2]; 2],
    /// A longer uninterrupted stretch of the person with the words it says: models that take both
    /// come closer to the timbre. Absent when nobody spoke long enough.
    #[serde(skip_serializing_if = "Option::is_none")]
    citacao: Option<Line>,
}

#[derive(Serialize)]
struct Opened {
    falas: Vec<Piece>,
    textos: Vec<String>,
    volumes: Vec<f64>,
    elenco: Cast,
    /// The translated phrases, for the subtitles.
    legendas: Vec<Line>,
}

/// Translated phrases to the parts the voice models will say, one take each.
pub(crate) fn parts(data: &[u8]) -> Option<Vec<u8>> {
    let mut open: Open = from(data)?;
    let n = open.falas.len();
    // A question and its answer may be translated together but spoken by different
    // people. Older saved jobs have one speaker per phrase instead of per part.
    let count = open.elenco.falas.len();
    let per_part = count != n;
    if open.textos.len() != n || open.volumes.len() != count
        || (per_part && open.falas.iter().map(|f| f.partes.len().max(1)).sum::<usize>() != count) {
        return None;
    }
    let mut out = Opened { falas: Vec::new(), textos: Vec::new(), volumes: Vec::new(), elenco: Cast { falas: Vec::new(), pessoas: Vec::new() }, legendas: Vec::new() };
    let mut places: Vec<Vec<usize>> = vec![Vec::new(); count];
    let mut offset = 0;
    for (i, phrase) in open.falas.into_iter().enumerate() {
        let first = offset;
        offset += if per_part { phrase.partes.len().max(1) } else { 1 };
        let mixed = open.elenco.falas[first..offset].iter().any(|&who| who != open.elenco.falas[first]);
        let text = open.textos[i].take().unwrap_or_default();
        let pieces: Vec<&str> = text.split(MARK).map(str::trim).collect();
        let whole = pieces.iter().filter(|p| !p.is_empty()).copied().collect::<Vec<_>>().join(" ");
        let frase = [phrase.inicio, phrase.fim];
        let mut say = |line: Line, text: &str, k: usize| {
            let index = if per_part { first + k } else { first };
            places[index].push(out.falas.len());
            // No reference (including the full-phrase fallback) may include the other speaker.
            let frase = if mixed { [line.inicio, line.fim] } else { frase };
            out.falas.push(Piece { inicio: line.inicio, fim: line.fim, texto: line.texto, frase, amostras: [frase; 2], citacao: None });
            out.textos.push(text.to_owned());
            out.volumes.push(open.volumes[index]);
            out.elenco.falas.push(open.elenco.falas[index]);
        };
        if phrase.partes.len() > 1 && pieces.len() == phrase.partes.len() {
            for (k, (line, text)) in phrase.partes.into_iter().zip(&pieces).enumerate() {
                say(line, text, k);
            }
        } else if mixed {
            return None;
        } else {
            say(Line { inicio: phrase.inicio, fim: phrase.fim, texto: phrase.texto }, &whole, 0);
        }
        if !whole.is_empty() {
            out.legendas.push(Line { inicio: frase[0], fim: frase[1], texto: whole });
        }
    }
    for mut person in open.elenco.pessoas {
        if let Some(list) = person.get("referencia").and_then(|r| serde_json::from_value::<Vec<usize>>(r.clone()).ok()) {
            let list: Vec<usize> = list.into_iter().filter_map(|i| places.get(i)).flatten().copied().collect();
            person.insert("referencia".into(), list.into());
        }
        out.elenco.pessoas.push(person);
    }
    choose_samples(&mut out);
    Some(ok(&to(&out)))
}

/// The voice model copies the pace and the pauses of its sample. Several stretches glued together make it
/// ramble. Alternate between two uninterrupted stretches of the same speaker if possible.
fn choose_samples(out: &mut Opened) {
    let longest = |all: &mut dyn Iterator<Item = [f64; 2]>| {
        all.filter(|s| s[1] - s[0] <= 12.).max_by(|a, b| (a[1] - a[0]).total_cmp(&(b[1] - b[0])))
    };
    let samples: Vec<Option<[[f64; 2]; 2]>> = out.elenco.pessoas.iter().map(|person| {
        let list: Vec<usize> = serde_json::from_value(person.get("referencia")?.clone()).ok()?;
        let mine = || list.iter().filter_map(|&i| out.falas.get(i));
        let parts = || mine().map(|l| [l.inicio, l.fim]);
        let part = longest(&mut parts())?;
        if part[1] - part[0] < 1.3 {
            return Some([longest(&mut mine().map(|l| l.frase)).unwrap_or(part), part]);
        }
        let other = longest(&mut parts().filter(|s| *s != part && s[1] - s[0] >= 1.3));
        Some([part, other.unwrap_or(part)])
    }).collect();
    let quotes: Vec<Option<Line>> = (0..out.elenco.pessoas.len()).map(|person| quote(out, person)).collect();
    for (line, &person) in out.falas.iter_mut().zip(&out.elenco.falas) {
        if let Some(Some(pair)) = samples.get(person) {
            line.amostras = *pair;
        }
        line.citacao = quotes.get(person).and_then(|q| q.as_ref()).map(|q| Line { inicio: q.inicio, fim: q.fim, texto: q.texto.clone() });
    }
}

/// The longest stretch, from 3 to 10 seconds, that one person says without interruption, with its words.
/// One that ends a sentence comes first: after half of one, the model tends to go on with it. When there is
/// no other, the full stop it lacks is added, and listening to the take sorts out the rest.
fn quote(out: &Opened, person: usize) -> Option<Line> {
    let mut best: Option<(bool, Line)> = None;
    let mut i = 0;
    while i < out.falas.len() {
        // The parts of a phrase are neighbours; phrases shared by two people were already split.
        let mut j = i + 1;
        while j < out.falas.len() && out.falas[j].frase == out.falas[i].frase {
            j += 1;
        }
        if out.elenco.falas[i..j].iter().all(|&who| who == person) {
            for (a, b) in std::iter::once((i, j)).chain((i..j).map(|k| (k, k + 1))) {
                let part = &out.falas[a..b];
                let (inicio, fim) = (part[0].inicio, part[part.len() - 1].fim);
                let mut texto = part.iter().map(|l| l.texto.trim()).filter(|t| !t.is_empty()).collect::<Vec<_>>().join(" ");
                let whole = texto.ends_with(ENDS);
                if texto.is_empty() || !(3. ..=10.).contains(&(fim - inicio)) {
                    continue;
                }
                if best.as_ref().is_none_or(|(ends, q)| (whole, fim - inicio) > (*ends, q.fim - q.inicio)) {
                    if !whole {
                        texto.truncate(texto.trim_end_matches(PAUSES).len());
                        texto.push('.');
                    }
                    best = Some((whole, Line { inicio, fim, texto }));
                }
            }
        }
        i = j;
    }
    best.map(|(_, line)| line)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dubbing::{OP_PARTS, OP_PHRASES, OP_PROMPT, OP_REPLY, run};
    use serde_json::{Value, json};

    fn voice(seconds: f64, spoken: &[(f64, f64)]) -> Vec<u8> {
        let mut loud = vec![0_f32; (seconds * STEPS) as usize];
        for (a, b) in spoken {
            loud[(a * STEPS).round() as usize..(b * STEPS).round() as usize].fill(0.2);
        }
        loud.iter().flat_map(|v| v.to_le_bytes()).collect()
    }
    fn hear(loud: &[u8], arg: Value) -> Vec<Value> {
        let out = run(OP_PHRASES, loud, &to(&arg)).unwrap();
        assert_eq!(out[0], 0);
        serde_json::from_slice(&out[1..]).unwrap()
    }
    fn near(value: &Value, to: f64) {
        assert!((value.as_f64().unwrap() - to).abs() < 0.03, "{value} {to}");
    }

    #[test]
    fn words_go_to_the_stretch_where_they_were_said() {
        // The recognizer rounded the times to whole seconds and joined both sentences.
        let loud = voice(12., &[(1., 2.9), (3.4, 5.1), (6.6, 9.)]);
        let out = hear(&loud, json!({"folga": 1.5, "falas": [
            {"inicio": 0., "fim": 5., "texto": "A tela do seu iPhone quebrou, parou de responder ao toque."},
            {"inicio": 5., "fim": 9., "texto": "Fale com a nossa equipe e faça o orçamento."}]}));
        assert_eq!(out.len(), 2);
        let parts = out[0]["partes"].as_array().unwrap();
        assert_eq!(parts.len(), 2);
        assert_eq!(parts[0]["texto"], "A tela do seu iPhone quebrou,");
        assert_eq!(parts[1]["texto"], "parou de responder ao toque.");
        near(&parts[0]["fim"], 2.9);
        near(&parts[1]["inicio"], 3.4);
        near(&out[1]["inicio"], 6.6);
        near(&out[1]["fim"], 9.);
    }

    #[test]
    fn a_slow_reply_keeps_the_last_group_of_words_on_the_final_stretch() {
        let loud = voice(12., &[(0.4, 5.2), (5.94, 9.04), (9.22, 10.92)]);
        let out = hear(&loud, json!({"folga": 0.2, "falas": [
            {"inicio": 0.4, "fim": 5.2, "texto": "Hoje estamos todos reunidos para conversar e passar um tempo com os amigos."},
            {"inicio": 5.94, "fim": 10.92, "texto": "Boa noite, pessoal, boa noite!"}]}));
        let last = out.last().unwrap();
        near(&last["fim"], 10.92);
        let parts = last["partes"].as_array().unwrap();
        near(&parts.last().unwrap()["inicio"], 9.22);
        assert!(parts.last().unwrap()["texto"].as_str().unwrap().ends_with("noite!"));
    }

    #[test]
    fn long_stretches_are_held_at_their_shorter_pauses() {
        // Eight seconds with pauses of 0.16 s, too short to notice in a brief line.
        let loud = voice(12., &[(1., 3.5), (3.66, 6.2), (6.36, 9.)]);
        let out = hear(&loud, json!({"folga": 0.3, "falas": [{"inicio": 1., "fim": 9., "texto": "Realizamos a troca de tela do aparelho, a substituição da bateria que não dura e os reparos completos com peças boas."}]}));
        let parts = out[0]["partes"].as_array().unwrap();
        assert_eq!(parts.len(), 3, "{parts:?}");
        assert_eq!(parts[0]["texto"], "Realizamos a troca de tela do aparelho,");
        assert_eq!(parts[2]["texto"], "e os reparos completos com peças boas.");
        near(&parts[1]["inicio"], 3.66);
    }

    #[test]
    fn invented_lines_are_dropped_and_written_ones_kept() {
        let loud = voice(20., &[(5., 6.5), (8., 9.)]);
        let falas = json!([
            {"inicio": 3.5, "fim": 7.5, "texto": "I heard you talking last night."},
            {"inicio": 7.5, "fim": 10., "texto": "Really? You did?"},
            {"inicio": 14., "fim": 16., "texto": "Thank you."}]);
        let out = hear(&loud, json!({"folga": 1.5, "falas": falas}));
        assert_eq!(out.len(), 2, "{out:?}");
        near(&out[0]["inicio"], 5.);
        assert_eq!(out[1]["texto"], "Really? You did?");
        let kept = hear(&loud, json!({"folga": 0.5, "manter": true, "falas": falas}));
        assert_eq!(kept.len(), 3);
        near(&kept[2]["inicio"], 14.);
    }

    #[test]
    fn sentences_without_a_pause_are_cut_at_the_quietest_instant() {
        let mut loud = vec![0_f32; 300];
        loud[50..250].fill(0.2);
        loud[142..149].fill(0.05);
        let loud: Vec<u8> = loud.iter().flat_map(|v| v.to_le_bytes()).collect();
        let ask = |texto: &str| json!({"folga": 0.2, "falas": [{"inicio": 1., "fim": 5., "texto": texto}]});
        let out = hear(&loud, ask("You are a jerk, Tom. Look, Celia, we have to go."));
        assert_eq!(out.len(), 2);
        assert_eq!(out[0]["texto"], "You are a jerk, Tom.");
        assert!((out[0]["fim"].as_f64().unwrap() - 2.9).abs() < 0.1);
        assert_eq!(hear(&loud, ask("Mr. Smith is here, isn't he?")).len(), 1);
        assert_eq!(hear(&loud, ask("你好，很高兴见到你。你叫什么名字？")).len(), 2);
        let line = |inicio: f64, texto: &str| json!({"inicio": inicio, "fim": inicio + 0.4, "texto": texto});
        let quiet = voice(6., &[(1., 2.6), (4., 4.4)]);
        assert_eq!(hear(&quiet, json!({"folga": 0.2, "falas": [line(1., "This is pretty freaky."), line(4., "嗯。")]})).len(), 1);
    }

    #[test]
    fn long_speech_becomes_phrases_a_model_can_say() {
        let spoken: Vec<(f64, f64)> = (0..12).map(|i| (1. + 2.5 * f64::from(i), 3. + 2.5 * f64::from(i))).collect();
        let texto = (0..12).map(|_| "palavras sem ponto que seguem").collect::<Vec<_>>().join(" ");
        let out = hear(&voice(40., &spoken), json!({"folga": 0.3, "falas": [{"inicio": 1., "fim": 31., "texto": texto}]}));
        for phrase in &out {
            assert!(phrase["fim"].as_f64().unwrap() - phrase["inicio"].as_f64().unwrap() <= MAX_LINE);
            for part in phrase["partes"].as_array().unwrap() {
                assert_eq!(part["texto"], "palavras sem ponto que seguem");
            }
        }
        // One endless stretch, without a pause to hold on to.
        let out = hear(&voice(40., &[(1., 31.)]), json!({"folga": 0.3, "falas": [{"inicio": 1., "fim": 31., "texto": texto}]}));
        assert!(out.len() >= 3 && out.iter().all(|p| p["fim"].as_f64().unwrap() - p["inicio"].as_f64().unwrap() <= MAX_LINE));
    }

    #[test]
    fn the_translation_follows_the_parts() {
        let partes = json!([{"inicio": 0., "fim": 1.4, "texto": "Why don't you just admit"}, {"inicio": 1.8, "fim": 3.2, "texto": "that you're freaked out"}, {"inicio": 3.6, "fim": 4.8, "texto": "by my robot hand?"}]);
        let ask = |v: Value, op: u32| -> Value { serde_json::from_slice(&run(op, &to(&v), b"").unwrap()[1..]).unwrap() };
        let prompt = ask(json!({"idioma": "pt", "texto": "x", "partes": partes}), OP_PROMPT);
        let prompt = prompt["pedido"].as_str().unwrap();
        assert!(prompt.ends_with("Why don't you just admit | that you're freaked out | by my robot hand?") && prompt.contains("marks |"));
        let reply = |answer: &str| ask(json!({"idioma": "pt", "resposta": answer, "segundos": 4., "partes": partes}), OP_REPLY);
        let kept = reply("Por que você não admite | que está apavorado | com a minha mão robótica?");
        assert_eq!(kept["texto"], "Por que você não admite | que está apavorado | com a minha mão robótica?");
        assert_eq!(kept["longa"], false);
        // Without the marks, the words are shared by the time each part has.
        let lost = reply("Por que você não admite que está apavorado com a minha mão robótica?");
        assert_eq!(lost["texto"].as_str().unwrap().split(" | ").count(), 3);
        assert_eq!(lost["texto"].as_str().unwrap().replace(" | ", " "), "Por que você não admite que está apavorado com a minha mão robótica?");
        assert_eq!(reply("Por | que | você não admite que está apavorado com a minha mão robótica?")["texto"].as_str().unwrap().split(" | ").next().unwrap().split(' ').count() > 2, true);
        assert_eq!(reply("Sim.")["texto"].as_str().unwrap().split('|').filter(|p| p.trim() == "Sim.").count(), 1);
    }

    #[test]
    fn question_and_answer_can_share_a_translation_but_not_a_voice_sample() {
        let mut input = json!({
            "falas": [
                {"inicio": 0., "fim": 2., "texto": "a b", "partes": [
                    {"inicio": 0., "fim": 0.8, "texto": "a"}, {"inicio": 1., "fim": 2., "texto": "b"}]},
                {"inicio": 3., "fim": 5., "texto": "c"}],
            "textos": ["Ok? | Yes.", "Good."], "volumes": [0.1, 0.2, 0.3],
            "elenco": {"falas": [0, 1, 0], "pessoas": [{"referencia": [0, 2]}, {"referencia": [1]}]}});
        let out: Value = serde_json::from_slice(&run(OP_PARTS, &to(&input), b"").unwrap()[1..]).unwrap();
        assert_eq!(out["legendas"][0]["texto"], "Ok? Yes.");
        assert_eq!(out["elenco"]["falas"], json!([0, 1, 0]));
        assert_eq!(out["volumes"], input["volumes"]);
        assert_eq!(out["falas"][0]["amostras"][0], json!([3., 5.]));
        assert_eq!(out["falas"][1]["amostras"], json!([[1., 2.], [1., 2.]]));
        assert!(out["falas"][1].get("citacao").is_none());
        assert_eq!(out["falas"][0]["frase"], json!([0., 0.8]));
        input["elenco"]["falas"] = json!([0, 1, 0, 1]);
        assert_eq!(run(OP_PARTS, &to(&input), b"").unwrap()[0], 6);
    }

    #[test]
    fn retry_uses_a_different_continuous_sample_from_the_same_speaker() {
        let input = json!({
            "falas": [
                {"inicio": 0., "fim": 5., "texto": "a b", "partes": [
                    {"inicio": 0., "fim": 2., "texto": "a"}, {"inicio": 2.5, "fim": 5., "texto": "b."}]},
                {"inicio": 6., "fim": 9., "texto": "c", "partes": [{"inicio": 6., "fim": 9., "texto": "c"}]}],
            "textos": ["um | dois", "três"], "volumes": [0.1, 0.2],
            "elenco": {"falas": [0, 1], "pessoas": [{"referencia": [0]}, {"referencia": [1]}]}});
        let out: Value = serde_json::from_slice(&run(OP_PARTS, &to(&input), b"").unwrap()[1..]).unwrap();
        assert_eq!(out["falas"][0]["amostras"], json!([[2.5, 5.], [0., 2.]]));
        assert_eq!(out["falas"][1]["amostras"], out["falas"][0]["amostras"]);
        assert_eq!(out["falas"][2]["amostras"], json!([[6., 9.], [6., 9.]]));
        // The whole phrase, with its words, is the longest stretch of the first person.
        assert_eq!(out["falas"][1]["citacao"], json!({"inicio": 0., "fim": 5., "texto": "a b."}));
        // The second one never ends a sentence: the words get the full stop they lack.
        assert_eq!(out["falas"][2]["citacao"], json!({"inicio": 6., "fim": 9., "texto": "c."}));
    }

    #[test]
    fn each_part_keeps_its_person_and_its_phrase() {
        let falas = json!([
            {"inicio": 0., "fim": 3., "texto": "a b", "partes": [{"inicio": 0., "fim": 1., "texto": "a"}, {"inicio": 2., "fim": 3., "texto": "b"}]},
            {"inicio": 4., "fim": 5., "texto": "c", "partes": [{"inicio": 4., "fim": 5., "texto": "c"}]}]);
        let input = json!({"falas": falas, "textos": ["um | dois", "três"], "volumes": [0.1, 0.2],
            "elenco": {"falas": [1, 0], "pessoas": [{"voz": 3, "referencia": [1]}, {"voz": 4, "referencia": [0]}]}});
        let out: Value = serde_json::from_slice(&run(OP_PARTS, &to(&input), b"").unwrap()[1..]).unwrap();
        assert_eq!(out["textos"], json!(["um", "dois", "três"]));
        assert_eq!(out["elenco"]["falas"], json!([1, 1, 0]));
        assert_eq!(out["elenco"]["pessoas"][1]["referencia"], json!([0, 1]));
        assert_eq!(out["elenco"]["pessoas"][0]["voz"], 3);
        assert_eq!(out["falas"][1]["frase"], json!([0., 3.]));
        assert_eq!(out["legendas"][0]["texto"], "um dois");
        // Short lines start from the part without pauses.
        assert_eq!(out["falas"][0]["amostras"], json!([[0., 3.], [2., 3.]]));
        assert_eq!(out["falas"][2]["amostras"], json!([[4., 5.], [4., 5.]]));
        assert_eq!(run(OP_PARTS, br#"{"falas":[],"textos":["a"],"volumes":[],"elenco":{"falas":[],"pessoas":[]}}"#, b"").unwrap()[0], 6);
    }
}
