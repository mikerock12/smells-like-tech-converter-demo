//! Subtitle translation shared by the Player clients (OPUS-MT / Marian models).
//!
//! The clients run the ONNX encoder and decoder with their own ONNX Runtime;
//! everything around the model lives here, so the three clients split and put
//! back the cues in the same way:
//!
//! * `OP_MT_ENCODE` splits each cue into sentences (a two-speaker dialogue
//!   becomes one sentence per line), normalises them as the SentencePiece
//!   `nmt_nfkc` rule does (the clients apply NFKC first) and segments them with
//!   the Unigram model, returning the input ids for the encoder.
//! * `OP_MT_DECODE` turns the generated ids back into text and rebuilds every
//!   cue with the same number of lines and the same dialogue dashes. Times are
//!   never touched: the clients keep them from the original cues.
//!
//! The tokenizer comes in the `SLTMT1` layout written by
//! `laboratorio/traducao/exportar_opus_mt.py`:
//! `"SLTMT1" [u32 unk][u32 eos][u32 pad][u32 n prefix][n × u32 prefix]
//! [f32 lowest score][u32 n pieces][n × (f32 score, u32 id, u16 len, UTF-8)]
//! [u32 n vocab][n × (u16 len, UTF-8)]`, the vocabulary indexed by id.

use std::collections::HashMap;

use crate::subtitles::{MAX_CUE_CHARS, MAX_CUES, STATUS_INVALID};
use crate::text_tools::{STATUS_OK, push, status};

pub const OP_MT_ENCODE: u32 = 17;
pub const OP_MT_DECODE: u32 = 18;

/// Longest encoder input, prefix and end-of-sentence included.
pub const MAX_TOKENS: usize = 256;
/// SentencePiece gives unknown characters the lowest score minus this penalty.
const UNKNOWN_PENALTY: f64 = 10.0;
const SPACE: char = '\u{2581}';

pub struct Tokenizer {
    unk: u32,
    eos: u32,
    pad: u32,
    prefix: Vec<u32>,
    unknown_score: f64,
    pieces: HashMap<String, (f64, u32)>,
    /// Longest piece, in characters.
    longest: usize,
    vocab: Vec<String>,
    /// Vocabulary by text: a run of characters the source model does not know
    /// keeps its id when the shared vocabulary has it, as MarianTokenizer does.
    ids: HashMap<String, u32>,
    /// The target is Portuguese: loose enclitics ("diga- me") are joined back.
    portuguese: bool,
}

struct Reader<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl<'a> Reader<'a> {
    fn take(&mut self, count: usize) -> Option<&'a [u8]> {
        let part = self.bytes.get(self.at..self.at.checked_add(count)?)?;
        self.at += count;
        Some(part)
    }
    fn u16(&mut self) -> Option<usize> {
        Some(u16::from_le_bytes(self.take(2)?.try_into().ok()?) as usize)
    }
    fn u32(&mut self) -> Option<u32> {
        Some(u32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn f32(&mut self) -> Option<f32> {
        Some(f32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn text(&mut self, len: usize) -> Option<&'a str> {
        std::str::from_utf8(self.take(len)?).ok()
    }
}

impl Tokenizer {
    pub fn read(blob: &[u8]) -> Option<Self> {
        let mut reader = Reader { bytes: blob, at: 0 };
        if reader.take(6)? != b"SLTMT1" {
            return None;
        }
        let (unk, eos, pad) = (reader.u32()?, reader.u32()?, reader.u32()?);
        let prefixes = reader.u32()? as usize;
        if prefixes > 8 {
            return None;
        }
        let prefix = (0..prefixes)
            .map(|_| reader.u32())
            .collect::<Option<Vec<_>>>()?;
        let unknown_score = f64::from(reader.f32()?) - UNKNOWN_PENALTY;
        let count = reader.u32()? as usize;
        if count > 1_000_000 {
            return None;
        }
        let mut pieces = HashMap::with_capacity(count);
        let mut longest = 1;
        for _ in 0..count {
            let score = f64::from(reader.f32()?);
            let id = reader.u32()?;
            let len = reader.u16()?;
            let piece = reader.text(len)?;
            longest = longest.max(piece.chars().count());
            pieces.insert(piece.to_owned(), (score, id));
        }
        let size = reader.u32()? as usize;
        if size > 1_000_000 {
            return None;
        }
        let mut vocab = Vec::with_capacity(size);
        for _ in 0..size {
            let len = reader.u16()?;
            vocab.push(reader.text(len)?.to_owned());
        }
        let ids = vocab
            .iter()
            .enumerate()
            .filter(|(_, piece)| !piece.is_empty())
            .map(|(id, piece)| (piece.clone(), id as u32))
            .collect();
        let portuguese = prefix.iter().any(|&id| {
            vocab
                .get(id as usize)
                .is_some_and(|piece| piece.starts_with(">>pt"))
        });
        (reader.at == blob.len()).then_some(Self {
            unk,
            eos,
            pad,
            prefix,
            unknown_score,
            pieces,
            longest,
            vocab,
            ids,
            portuguese,
        })
    }

    /// Encoder input for one sentence: prefix, pieces and end of sentence.
    pub fn encode(&self, text: &str) -> Vec<u32> {
        let normal = normalize(text);
        let mut ids = self.prefix.clone();
        let room = MAX_TOKENS.saturating_sub(self.prefix.len() + 1);
        ids.extend(self.segment(&normal).into_iter().take(room));
        ids.push(self.eos);
        ids
    }

    /// Unigram Viterbi over the normalised text, as SentencePiece does: the best
    /// path by score; a character with no piece is unknown, and a run of unknown
    /// characters becomes one token, its vocabulary id or `<unk>`.
    fn segment(&self, normal: &str) -> Vec<u32> {
        let starts: Vec<usize> = normal
            .char_indices()
            .map(|(at, _)| at)
            .chain([normal.len()])
            .collect();
        let n = starts.len() - 1;
        let mut best = vec![f64::NEG_INFINITY; n + 1];
        let mut back: Vec<(usize, Option<u32>)> = vec![(0, None); n + 1];
        best[0] = 0.0;
        for i in 0..n {
            if best[i] == f64::NEG_INFINITY {
                continue;
            }
            let mut single = false;
            for j in i + 1..=n.min(i + self.longest) {
                if let Some(&(score, id)) = self.pieces.get(&normal[starts[i]..starts[j]]) {
                    if best[i] + score > best[j] {
                        best[j] = best[i] + score;
                        back[j] = (i, Some(id));
                    }
                    single |= j == i + 1;
                }
            }
            if !single && best[i] + self.unknown_score > best[i + 1] {
                best[i + 1] = best[i] + self.unknown_score;
                back[i + 1] = (i, None);
            }
        }
        let mut path = Vec::new();
        let mut j = n;
        while j > 0 {
            let (i, id) = back[j];
            path.push((i, id));
            j = i;
        }
        path.reverse();
        let mut ids = Vec::with_capacity(path.len());
        let mut unknown: Option<(usize, usize)> = None;
        let flush = |unknown: &mut Option<(usize, usize)>, ids: &mut Vec<u32>| {
            if let Some((from, to)) = unknown.take() {
                ids.push(
                    self.ids
                        .get(&normal[starts[from]..starts[to]])
                        .copied()
                        .unwrap_or(self.unk),
                );
            }
        };
        for (at, id) in path {
            match id {
                Some(id) => {
                    flush(&mut unknown, &mut ids);
                    ids.push(id);
                }
                None => {
                    unknown = Some((unknown.map_or(at, |(from, _)| from), at + 1));
                }
            }
        }
        flush(&mut unknown, &mut ids);
        ids
    }

    /// Text of the generated ids, without control and language tokens.
    pub fn decode(&self, ids: &[u32]) -> String {
        let mut text = String::new();
        for &id in ids {
            if id == self.pad || id == self.eos || id == self.unk || self.prefix.contains(&id) {
                continue;
            }
            let Some(piece) = self.vocab.get(id as usize) else {
                continue;
            };
            if piece.starts_with(">>") && piece.ends_with("<<") {
                continue;
            }
            text.push_str(piece);
        }
        let text = text
            .replace(SPACE, " ")
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        if self.portuguese {
            join_enclitics(&text)
        } else {
            text
        }
    }
}

const ENCLITICS: [&str; 18] = [
    "me", "te", "se", "lhe", "lhes", "nos", "vos", "o", "a", "os", "as", "lo", "la", "los", "las",
    "no", "na", "nas",
];

/// "diga- me" → "diga-me": the model sometimes leaves a space after the hyphen
/// of a Portuguese enclitic pronoun.
fn join_enclitics(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find("- ") {
        let before = rest[..at].chars().next_back();
        let after = &rest[at + 2..];
        let word: String = after.chars().take_while(|c| c.is_alphabetic()).collect();
        let joined = before.is_some_and(char::is_alphabetic) && ENCLITICS.contains(&word.as_str());
        out.push_str(&rest[..at + 1]);
        if !joined {
            out.push(' ');
        }
        rest = after;
    }
    out.push_str(rest);
    out
}

/// `nmt_nfkc` after NFKC (done by the clients): whitespace becomes one space,
/// control and invisible format characters go away, and every word starts
/// with the SentencePiece space mark.
pub fn normalize(text: &str) -> String {
    let clean: String = text
        .chars()
        .filter_map(|c| {
            if c.is_whitespace() {
                Some(' ')
            } else if c.is_control() || is_format(c) {
                None
            } else {
                Some(c)
            }
        })
        .collect();
    let words: Vec<&str> = clean.split(' ').filter(|word| !word.is_empty()).collect();
    if words.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(clean.len() + words.len() * 3);
    for word in words {
        out.push(SPACE);
        out.push_str(word);
    }
    out
}

fn is_format(c: char) -> bool {
    matches!(c, '\u{AD}' | '\u{600}'..='\u{605}' | '\u{61C}' | '\u{6DD}' | '\u{70F}' | '\u{180E}'
        | '\u{200B}'..='\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2060}'..='\u{2064}'
        | '\u{2066}'..='\u{206F}' | '\u{FEFF}' | '\u{FFF9}'..='\u{FFFB}')
}

// ------------------------------------------------------------------ cues

/// How a cue is split for translation and put back afterwards.
struct Plan {
    /// Number of non-empty lines of the cue.
    lines: usize,
    /// The whole cue is in italics (`<i>…</i>`), kept around the translation;
    /// other markup is dropped.
    italic: bool,
    /// Dash of every line when the cue is a dialogue, one segment per line.
    dashes: Option<Vec<String>>,
    /// Segments (the whole cue, or each dialogue line) split into sentences,
    /// each with whether it is translated: one with no letters (music notes,
    /// dots) is kept as it is.
    segments: Vec<Vec<(String, bool)>>,
}

impl Plan {
    fn sentences(self) -> impl Iterator<Item = (String, bool)> {
        self.segments.into_iter().flatten()
    }
}

/// Abbreviations that end with a dot without ending the sentence.
const ABBREVIATIONS: [&str; 22] = [
    "mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "sra", "srta", "dra", "av",
    "nº", "no", "sgt", "capt", "lt", "gen", "col", "rev",
];

/// Splits at `.`, `!`, `?` or `…` (closing quotes included) followed by a space
/// and a capital letter or an opening mark. Initials (U.S.A.) and the usual
/// abbreviations do not end a sentence.
fn split_sentences(text: &str) -> Vec<String> {
    let chars: Vec<char> = text.chars().collect();
    let mut out = Vec::new();
    let mut start = 0;
    let mut i = 0;
    while i < chars.len() {
        if !matches!(chars[i], '.' | '!' | '?' | '\u{2026}') {
            i += 1;
            continue;
        }
        let mut end = i + 1;
        while end < chars.len()
            && matches!(
                chars[end],
                '.' | '!'
                    | '?'
                    | '\u{2026}'
                    | '"'
                    | '\''
                    | '\u{201D}'
                    | '\u{2019}'
                    | ')'
                    | '\u{BB}'
            )
        {
            end += 1;
        }
        let mut next = end;
        while next < chars.len() && chars[next].is_whitespace() {
            next += 1;
        }
        let opens = next < chars.len()
            && next > end
            && (chars[next].is_uppercase()
                || matches!(
                    chars[next],
                    '\u{BF}' | '\u{A1}' | '"' | '\u{201C}' | '\u{AB}' | '-'
                ));
        let word: String = chars[start..i]
            .iter()
            .rev()
            .take_while(|c| c.is_alphanumeric() || **c == '.')
            .collect::<Vec<_>>()
            .into_iter()
            .rev()
            .collect();
        let last = word.rsplit('.').next().unwrap_or("").to_lowercase();
        let abbreviation = chars[i] == '.'
            && end == i + 1
            && (last.chars().count() == 1 || ABBREVIATIONS.contains(&last.as_str()));
        if opens && !abbreviation {
            out.push(
                chars[start..end]
                    .iter()
                    .collect::<String>()
                    .trim()
                    .to_owned(),
            );
            start = next;
        }
        i = end;
    }
    let rest: String = chars[start..].iter().collect::<String>().trim().to_owned();
    if !rest.is_empty() || out.is_empty() {
        out.push(rest);
    }
    out
}

fn segment(text: &str) -> Vec<(String, bool)> {
    split_sentences(text)
        .into_iter()
        .map(|sentence| {
            let ok = sentence.chars().any(char::is_alphabetic);
            (sentence, ok)
        })
        .collect()
}

fn strip_markup(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find(['<', '{']) {
        let close = if rest.as_bytes()[at] == b'<' {
            '>'
        } else {
            '}'
        };
        match rest[at..].find(close) {
            Some(end) => {
                out.push_str(&rest[..at]);
                rest = &rest[at + end + 1..];
            }
            None => break,
        }
    }
    out.push_str(rest);
    out
}

const DASHES: [char; 3] = ['-', '\u{2013}', '\u{2014}'];

fn plan(cue: &str) -> Plan {
    let trimmed = cue.trim();
    let inner = (trimmed.len() > 7)
        .then(|| {
            trimmed
                .get(..3)
                .zip(trimmed.get(trimmed.len() - 4..))
                .zip(trimmed.get(3..trimmed.len() - 4))
        })
        .flatten();
    let italic = inner.is_some_and(|((open, close), inner)| {
        open.eq_ignore_ascii_case("<i>")
            && close.eq_ignore_ascii_case("</i>")
            && !inner.to_ascii_lowercase().contains("<i>")
    });
    let clean = strip_markup(cue);
    let lines: Vec<&str> = clean
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .collect();
    if lines.len() >= 2 && lines.iter().all(|line| line.starts_with(DASHES)) {
        let mut dashes = Vec::with_capacity(lines.len());
        let mut segments = Vec::with_capacity(lines.len());
        for line in &lines {
            let dash = line.chars().next().unwrap_or('-');
            dashes.push(format!("{dash} "));
            segments.push(segment(line.trim_start_matches(DASHES).trim()));
        }
        return Plan {
            lines: lines.len(),
            italic,
            dashes: Some(dashes),
            segments,
        };
    }
    Plan {
        lines: lines.len(),
        italic,
        dashes: None,
        segments: vec![segment(&lines.join(" "))],
    }
}

/// Splits `text` into at most `count` lines of similar length, at spaces.
fn wrap(text: &str, count: usize) -> String {
    if count <= 1 {
        return text.to_owned();
    }
    let words: Vec<&str> = text.split(' ').filter(|word| !word.is_empty()).collect();
    let total = text.chars().count();
    let target = total.div_ceil(count);
    let mut lines: Vec<String> = Vec::with_capacity(count);
    let mut line = String::new();
    for word in words {
        let size = line.chars().count() + word.chars().count() + usize::from(!line.is_empty());
        if !line.is_empty() && size > target && lines.len() + 1 < count {
            lines.push(std::mem::take(&mut line));
        }
        if !line.is_empty() {
            line.push(' ');
        }
        line.push_str(word);
    }
    if !line.is_empty() {
        lines.push(line);
    }
    lines.join("\n")
}

fn read_texts(reader: &mut Reader<'_>) -> Option<Vec<String>> {
    let count = reader.u32()? as usize;
    if count > MAX_CUES {
        return None;
    }
    let mut texts = Vec::with_capacity(count);
    for _ in 0..count {
        let len = reader.u32()? as usize;
        if len > MAX_CUE_CHARS * 4 {
            return None;
        }
        texts.push(reader.text(len)?.to_owned());
    }
    Some(texts)
}

/// Input: tokenizer, and `[u32 n]` cues `n × ([u32 len][UTF-8])`, already in NFKC.
/// Output: `[status][u32 sentences]` and per sentence `[u32 n][n × u32 id]`,
/// `n = 0` for a sentence kept as it is.
pub fn encode_op(blob: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let Some(tokenizer) = Tokenizer::read(blob) else {
        return Some(status(STATUS_INVALID));
    };
    let mut reader = Reader { bytes: arg, at: 0 };
    let Some(cues) = read_texts(&mut reader) else {
        return Some(status(STATUS_INVALID));
    };
    let mut sentences = Vec::new();
    for cue in &cues {
        for (text, ok) in plan(cue).sentences() {
            sentences.push(if ok {
                tokenizer.encode(&text)
            } else {
                Vec::new()
            });
        }
    }
    let mut out = status(STATUS_OK);
    push(&mut out, sentences.len());
    for ids in sentences {
        push(&mut out, ids.len());
        for id in ids {
            out.extend_from_slice(&id.to_le_bytes());
        }
    }
    Some(out)
}

/// Input: tokenizer, the same cues given to `encode_op`, then `[u32 sentences]`
/// and per sentence `[u32 n][n × u32 generated id]`. Output: `[status][u32 n]`
/// and the translated cues `n × ([u32 len][UTF-8])`, in the original order.
pub fn decode_op(blob: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let Some(tokenizer) = Tokenizer::read(blob) else {
        return Some(status(STATUS_INVALID));
    };
    let mut reader = Reader { bytes: arg, at: 0 };
    let Some(cues) = read_texts(&mut reader) else {
        return Some(status(STATUS_INVALID));
    };
    let Some(count) = reader.u32() else {
        return Some(status(STATUS_INVALID));
    };
    let mut generated = Vec::with_capacity(count as usize);
    for _ in 0..count {
        let Some(n) = reader
            .u32()
            .map(|n| n as usize)
            .filter(|&n| n <= MAX_TOKENS * 4)
        else {
            return Some(status(STATUS_INVALID));
        };
        let Some(ids) = (0..n).map(|_| reader.u32()).collect::<Option<Vec<_>>>() else {
            return Some(status(STATUS_INVALID));
        };
        generated.push(ids);
    }
    if reader.at != arg.len() {
        return Some(status(STATUS_INVALID));
    }
    let mut next = generated.into_iter();
    let mut translated = Vec::with_capacity(cues.len());
    for cue in &cues {
        let plan = plan(cue);
        let mut parts = Vec::with_capacity(plan.segments.len());
        for segment in plan.segments {
            let mut sentences = Vec::with_capacity(segment.len());
            for (source, ok) in segment {
                let Some(ids) = next.next() else {
                    return Some(status(STATUS_INVALID));
                };
                let text = if ok {
                    tokenizer.decode(&ids)
                } else {
                    String::new()
                };
                sentences.push(if text.is_empty() { source } else { text });
            }
            parts.push(sentences.join(" "));
        }
        let text = match plan.dashes {
            Some(dashes) => dashes
                .iter()
                .zip(parts)
                .map(|(dash, part)| format!("{dash}{part}"))
                .collect::<Vec<_>>()
                .join("\n"),
            None => wrap(&parts.concat(), plan.lines),
        };
        translated.push(if plan.italic {
            format!("<i>{text}</i>")
        } else {
            text
        });
    }
    if next.next().is_some() {
        return Some(status(STATUS_INVALID));
    }
    let mut out = status(STATUS_OK);
    push(&mut out, translated.len());
    for text in translated {
        push(&mut out, text.len());
        out.extend_from_slice(text.as_bytes());
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    const EN_PT: &[u8] = include_bytes!("../../../fixtures/player/traducao/en-pt.min.bin");
    const MUL_EN: &[u8] = include_bytes!("../../../fixtures/player/traducao/mul-en.min.bin");

    /// Same ids as the original SentencePiece + vocab.json (MarianTokenizer), from
    /// `laboratorio/traducao/gerar_casos.py`, in 15 languages.
    #[test]
    fn segments_like_sentencepiece() {
        let corpus: Vec<String> = include_str!("../../../fixtures/player/traducao/corpus.txt")
            .lines()
            .map(|line| line.replace("\\t", "\t"))
            .collect();
        let tokenizers = [
            ("en-pt.min.bin", Tokenizer::read(EN_PT).unwrap()),
            ("mul-en.min.bin", Tokenizer::read(MUL_EN).unwrap()),
        ];
        let mut checked = 0;
        for line in include_str!("../../../fixtures/player/traducao/tokenizacao.tsv").lines() {
            let mut fields = line.split('\t');
            let (file, index, ids) = (
                fields.next().unwrap(),
                fields.next().unwrap(),
                fields.next().unwrap(),
            );
            let expected: Vec<u32> = ids.split(' ').map(|id| id.parse().unwrap()).collect();
            let tokenizer = &tokenizers.iter().find(|(name, _)| *name == file).unwrap().1;
            let text = &corpus[index.parse::<usize>().unwrap()];
            assert_eq!(tokenizer.encode(text), expected, "{file}: {text:?}");
            checked += 1;
        }
        assert_eq!(checked, 66);
    }

    fn cues(texts: &[&str]) -> Vec<u8> {
        let mut out = Vec::new();
        push(&mut out, texts.len());
        for text in texts {
            push(&mut out, text.len());
            out.extend_from_slice(text.as_bytes());
        }
        out
    }

    fn sentences(encoded: &[u8]) -> Vec<Vec<u32>> {
        assert_eq!(encoded[0], STATUS_OK);
        let mut reader = Reader {
            bytes: &encoded[1..],
            at: 0,
        };
        let count = reader.u32().unwrap();
        (0..count)
            .map(|_| {
                (0..reader.u32().unwrap())
                    .map(|_| reader.u32().unwrap())
                    .collect()
            })
            .collect()
    }

    fn texts(decoded: &[u8]) -> Vec<String> {
        assert_eq!(decoded[0], STATUS_OK);
        let mut reader = Reader {
            bytes: &decoded[1..],
            at: 0,
        };
        read_texts(&mut reader).unwrap()
    }

    #[test]
    fn splits_dialogues_and_rebuilds_cues() {
        let original = [
            "Hello, world!",
            "- Who's there?\n- It's me, open the door.",
            "Previously on\nthe show...",
            "\u{266A}\u{266A}",
            "<i>Wait,</i> {\\an8}she said.",
        ];
        let input = cues(&original);
        let encoded = encode_op(EN_PT, &input).unwrap();
        let generated = sentences(&encoded);
        // Five cues, six sentences: the dialogue gives one per line, music notes are kept.
        assert_eq!(generated.len(), 6);
        assert!(generated[4].is_empty());
        let tokenizer = Tokenizer::read(EN_PT).unwrap();
        assert_eq!(generated[0], tokenizer.encode("Hello, world!"));
        assert_eq!(generated[1], tokenizer.encode("Who's there?"));
        assert_eq!(generated[5], tokenizer.encode("Wait, she said."));
        // Decoding the encoder input gives back the source, which checks the rebuilding.
        let mut arg = input.clone();
        push(&mut arg, generated.len());
        for ids in &generated {
            push(&mut arg, ids.len());
            for id in ids {
                arg.extend_from_slice(&id.to_le_bytes());
            }
        }
        let rebuilt = texts(&decode_op(EN_PT, &arg).unwrap());
        assert_eq!(
            rebuilt,
            [
                "Hello, world!",
                "- Who's there?\n- It's me, open the door.",
                "Previously on\nthe show...",
                "\u{266A}\u{266A}",
                "Wait, she said."
            ]
        );
        let italic = cues(&["<i>Previously on\nthe show...</i>", "<i>a</i> b <i>c</i>"]);
        let generated = sentences(&encode_op(EN_PT, &italic).unwrap());
        let mut arg = italic.clone();
        push(&mut arg, generated.len());
        for ids in &generated {
            push(&mut arg, ids.len());
            for id in ids {
                arg.extend_from_slice(&id.to_le_bytes());
            }
        }
        assert_eq!(
            texts(&decode_op(EN_PT, &arg).unwrap()),
            ["<i>Previously on\nthe show...</i>", "a b c"]
        );
        // Multibyte text at both ends never splits a character.
        assert_eq!(
            sentences(&encode_op(EN_PT, &cues(&["これはペンです。", "。これ"])).unwrap()).len(),
            2
        );
        // A missing sentence is an error, never a shifted subtitle.
        let mut short = input;
        push(&mut short, 1);
        push(&mut short, 0);
        assert_eq!(decode_op(EN_PT, &short).unwrap(), status(STATUS_INVALID));
    }

    #[test]
    fn splits_sentences_and_joins_enclitics() {
        assert_eq!(
            split_sentences("Can you hear me? Hello?"),
            ["Can you hear me?", "Hello?"]
        );
        assert_eq!(
            split_sentences("I love you. I always have."),
            ["I love you.", "I always have."]
        );
        assert_eq!(
            split_sentences("\"Wait,\" she said. \"Don't go yet.\""),
            ["\"Wait,\" she said.", "\"Don't go yet.\""]
        );
        assert_eq!(
            split_sentences("The U.S.A. and the U.K. signed it."),
            ["The U.S.A. and the U.K. signed it."]
        );
        assert_eq!(
            split_sentences("Mr. Smith is here. Dr. Who? It's 3 p.m. now."),
            ["Mr. Smith is here.", "Dr. Who?", "It's 3 p.m. now."]
        );
        assert_eq!(split_sentences("Wait... ¿Qué?"), ["Wait...", "¿Qué?"]);
        assert_eq!(split_sentences("♪♪"), ["♪♪"]);
        assert_eq!(
            join_enclitics("Respire fundo e diga- me tudo. Ele- e ela- A casa"),
            "Respire fundo e diga-me tudo. Ele- e ela- A casa"
        );
        assert!(Tokenizer::read(EN_PT).unwrap().portuguese);
        assert!(!Tokenizer::read(MUL_EN).unwrap().portuguese);
    }

    #[test]
    fn wraps_and_rejects_bad_input() {
        assert_eq!(
            wrap("Anteriormente no programa de ontem", 2),
            "Anteriormente no\nprograma de ontem"
        );
        assert_eq!(wrap("Oi", 3), "Oi");
        assert_eq!(
            normalize("  He shouted:\tWHAT?!\u{200B}  "),
            "\u{2581}He\u{2581}shouted:\u{2581}WHAT?!"
        );
        assert_eq!(
            encode_op(b"SLTMT0", &cues(&["x"])).unwrap(),
            status(STATUS_INVALID)
        );
        assert_eq!(
            encode_op(EN_PT, b"\xff\xff").unwrap(),
            status(STATUS_INVALID)
        );
        let long = "word ".repeat(1000);
        assert_eq!(
            Tokenizer::read(EN_PT).unwrap().encode(&long).len(),
            MAX_TOKENS
        );
    }
}
