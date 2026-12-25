//! Editor tools shared by the Player clients: search and replace, statistics,
//! go to line, JSON formatting and the diff shown before saving.
//!
//! Every client calls `run` with its own text representation, so offsets are
//! returned in UTF-16 code units, the unit of JavaScript, .NET and Kotlin
//! strings. Results are `[status][payload]` with little-endian integers.
//!
//! Regular expressions use the `regex` crate, whose matching is linear in the
//! input. Patterns that would need backtracking (look-around, back-references)
//! are rejected, and compiled programs are size-limited, so a hostile pattern
//! cannot freeze the editor.

use regex::{Regex, RegexBuilder};

pub const OP_FIND: u32 = 1;
pub const OP_REPLACE: u32 = 2;
pub const OP_STATS: u32 = 3;
pub const OP_JSON: u32 = 4;
pub const OP_DIFF: u32 = 5;
pub const OP_LINE: u32 = 6;

pub const FLAG_REGEX: u8 = 1;
pub const FLAG_IGNORE_CASE: u8 = 2;
pub const FLAG_WHOLE_WORD: u8 = 4;

pub const STATUS_OK: u8 = 0;
pub const STATUS_INVALID_PATTERN: u8 = 1;
pub const STATUS_LIMIT: u8 = 2;
pub const STATUS_INVALID_JSON: u8 = 3;

pub const MAX_TEXT_BYTES: usize = 6 * 1024 * 1024;
pub const MAX_PATTERN_CHARS: usize = 1000;
pub const MAX_MATCHES: usize = 10_000;
pub const MAX_OUTPUT_BYTES: usize = 8 * 1024 * 1024;
pub const MAX_JSON_DEPTH: usize = 256;
pub const MAX_DIFF_LINES: usize = 2000;
const DIFF_CELLS: usize = 4_000_000;
/// Error position meaning the formatted output passed `MAX_OUTPUT_BYTES`.
const TOO_LARGE: usize = usize::MAX;
const CONTEXT: usize = 3;

/// Runs `op`. Returns None for unknown operations, malformed arguments or text
/// that is not UTF-8.
pub fn run(op: u32, text: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    if text.len() > MAX_TEXT_BYTES || arg.len() > MAX_TEXT_BYTES {
        return None;
    }
    match op {
        crate::text_formats::OP_DECODE => return crate::text_formats::decode(text, *arg.first()?),
        crate::subtitles::OP_SUB_PARSE => return Some(crate::subtitles::parse_op(text, arg)),
        crate::subtitles::OP_SUB_WRITE => return crate::subtitles::write_op(text, arg),
        crate::translation::OP_MT_ENCODE => return crate::translation::encode_op(text, arg),
        crate::translation::OP_MT_DECODE => return crate::translation::decode_op(text, arg),
        crate::dubbing::OP_LINES..=crate::dubbing::OP_CHECK => {
            return crate::dubbing::run(op, text, arg);
        }
        crate::text_formats::OP_ENCODE => {
            return crate::text_formats::encode(std::str::from_utf8(text).ok()?, *arg.first()?);
        }
        _ => {}
    }
    let text = std::str::from_utf8(text).ok()?;
    match op {
        crate::text_formats::OP_HIGHLIGHT => crate::text_formats::highlight(text, arg),
        crate::text_formats::OP_MARKDOWN => Some(crate::text_formats::markdown(text)),
        crate::text_formats::OP_CSV => crate::text_formats::csv_window(text, arg),
        crate::text_formats::OP_CSV_SET => crate::text_formats::csv_set(text, arg),
        OP_FIND => {
            let (&flags, pattern) = arg.split_first()?;
            Some(find(text, std::str::from_utf8(pattern).ok()?, flags))
        }
        OP_REPLACE => {
            let (&flags, rest) = arg.split_first()?;
            let only = u32::from_le_bytes(rest.get(..4)?.try_into().ok()?);
            let length = u32::from_le_bytes(rest.get(4..8)?.try_into().ok()?) as usize;
            let pattern = std::str::from_utf8(rest.get(8..8_usize.checked_add(length)?)?).ok()?;
            let replacement = std::str::from_utf8(rest.get(8 + length..)?).ok()?;
            let only = (only != u32::MAX).then_some(only as usize);
            Some(replace(text, pattern, replacement, flags, only))
        }
        OP_STATS => Some(stats(text)),
        OP_JSON => Some(json(text, usize::from(*arg.first()?))),
        OP_DIFF => Some(diff(std::str::from_utf8(arg).ok()?, text)),
        OP_LINE => {
            let line = u32::from_le_bytes(arg.get(..4)?.try_into().ok()?);
            Some(line_start(text, line))
        }
        _ => None,
    }
}

pub(crate) fn status(code: u8) -> Vec<u8> {
    vec![code]
}

pub(crate) fn push(out: &mut Vec<u8>, value: usize) {
    out.extend_from_slice(&u32::try_from(value).unwrap_or(u32::MAX).to_le_bytes());
}

/// Compiles the search. Literal text is escaped; the whole-word flag wraps
/// the expression in word boundaries.
pub fn search(pattern: &str, flags: u8) -> Option<Regex> {
    if pattern.is_empty() || pattern.chars().count() > MAX_PATTERN_CHARS {
        return None;
    }
    let mut source = if flags & FLAG_REGEX != 0 {
        pattern.to_owned()
    } else {
        regex::escape(pattern)
    };
    if flags & FLAG_WHOLE_WORD != 0 {
        source = format!(r"\b(?:{source})\b");
    }
    RegexBuilder::new(&source)
        .case_insensitive(flags & FLAG_IGNORE_CASE != 0)
        .multi_line(true)
        .crlf(true)
        .size_limit(1 << 20)
        .dfa_size_limit(4 << 20)
        .nest_limit(64)
        .build()
        .ok()
}

/// Converts ascending byte offsets into UTF-16 offsets in one pass.
pub(crate) struct Utf16<'a> {
    text: &'a str,
    byte: usize,
    unit: usize,
}

impl<'a> Utf16<'a> {
    pub(crate) fn new(text: &'a str) -> Self {
        Self {
            text,
            byte: 0,
            unit: 0,
        }
    }

    pub(crate) fn at(&mut self, byte: usize) -> usize {
        self.unit += self.text[self.byte..byte]
            .chars()
            .map(char::len_utf16)
            .sum::<usize>();
        self.byte = byte;
        self.unit
    }
}

/// Payload: match count followed by `[start, end)` pairs in UTF-16 units.
fn find(text: &str, pattern: &str, flags: u8) -> Vec<u8> {
    let Some(regex) = search(pattern, flags) else {
        return status(STATUS_INVALID_PATTERN);
    };
    let mut offsets = Utf16::new(text);
    let mut pairs = Vec::new();
    let mut limited = false;
    for found in regex.find_iter(text) {
        if pairs.len() == MAX_MATCHES {
            limited = true;
            break;
        }
        let start = offsets.at(found.start());
        pairs.push((start, offsets.at(found.end())));
    }
    let mut out = status(if limited { STATUS_LIMIT } else { STATUS_OK });
    push(&mut out, pairs.len());
    for (start, end) in pairs {
        push(&mut out, start);
        push(&mut out, end);
    }
    out
}

/// Payload: replacement count followed by the new text. In regex mode `$1` and
/// `${name}` expand capture groups; in literal mode the replacement is verbatim.
/// `only` replaces just that match (0-based), as found by `find`.
fn replace(
    text: &str,
    pattern: &str,
    replacement: &str,
    flags: u8,
    only: Option<usize>,
) -> Vec<u8> {
    let Some(regex) = search(pattern, flags) else {
        return status(STATUS_INVALID_PATTERN);
    };
    let mut result = String::with_capacity(text.len());
    let mut count = 0;
    let mut last = 0;
    let mut seen = 0;
    let mut add = |result: &mut String, start: usize, end: usize, value: &dyn Fn(&mut String)| {
        seen += 1;
        if only.is_some_and(|only| only != seen - 1) {
            // Stop scanning once the requested match is behind us.
            return only.is_some_and(|only| only >= seen);
        }
        result.push_str(&text[last..start]);
        value(result);
        last = end;
        count += 1;
        // Stop after the requested match or when the output passes the limit.
        only.is_none() && result.len() <= MAX_OUTPUT_BYTES
    };
    if flags & FLAG_REGEX != 0 {
        for captures in regex.captures_iter(text) {
            let whole = captures.get(0).expect("group 0 always matches");
            let expand = |out: &mut String| captures.expand(replacement, out);
            if !add(&mut result, whole.start(), whole.end(), &expand) {
                break;
            }
        }
    } else {
        for found in regex.find_iter(text) {
            let literal = |out: &mut String| out.push_str(replacement);
            if !add(&mut result, found.start(), found.end(), &literal) {
                break;
            }
        }
    }
    result.push_str(&text[last..]);
    if result.len() > MAX_OUTPUT_BYTES {
        return status(STATUS_LIMIT);
    }
    let mut out = status(STATUS_OK);
    push(&mut out, count);
    out.extend_from_slice(result.as_bytes());
    out
}

/// Splits on `\r\n`, `\r` and `\n`, without the terminators. An empty text
/// has one empty line.
fn lines(text: &str) -> Vec<&str> {
    let mut lines = Vec::new();
    let bytes = text.as_bytes();
    let (mut start, mut index) = (0, 0);
    while index < bytes.len() {
        match bytes[index] {
            b'\n' => {
                lines.push(&text[start..index]);
                start = index + 1;
            }
            b'\r' => {
                lines.push(&text[start..index]);
                if bytes.get(index + 1) == Some(&b'\n') {
                    index += 1;
                }
                start = index + 1;
            }
            _ => {}
        }
        index += 1;
    }
    lines.push(&text[start..]);
    lines
}

/// Payload: lines, words, characters (code points) and UTF-8 bytes.
fn stats(text: &str) -> Vec<u8> {
    let mut out = status(STATUS_OK);
    push(&mut out, lines(text).len());
    push(&mut out, text.split_whitespace().count());
    push(&mut out, text.chars().count());
    push(&mut out, text.len());
    out
}

/// Payload: UTF-16 offset where `line` (1-based, clamped) starts and the line
/// actually used.
fn line_start(text: &str, line: u32) -> Vec<u8> {
    let all = lines(text);
    let target = (line.max(1) as usize).min(all.len());
    let byte = all[target - 1].as_ptr() as usize - text.as_ptr() as usize;
    let mut out = status(STATUS_OK);
    push(&mut out, Utf16::new(text).at(byte));
    push(&mut out, target);
    out
}

/// 1-based line and column (in characters) of a byte position.
fn position(text: &str, byte: usize) -> (usize, usize) {
    let before = &text[..byte];
    let all = lines(before);
    (
        all.len(),
        all.last().map_or(0, |line| line.chars().count()) + 1,
    )
}

/// Payload: the document re-indented with `indent` spaces (0 is compact) and
/// `\n` line breaks. Strings and numbers are copied exactly, so escapes,
/// precision and key order are preserved. Invalid JSON returns its line and
/// column.
fn json(text: &str, indent: usize) -> Vec<u8> {
    let mut writer = Json {
        text: text.as_bytes(),
        index: usize::from(text.starts_with('\u{feff}')) * 3,
        out: String::with_capacity(text.len()),
        indent: indent.min(8),
    };
    let result = writer.value(0).and_then(|()| {
        writer.space();
        if writer.index == writer.text.len() {
            Ok(())
        } else {
            Err(writer.index)
        }
    });
    match result {
        Ok(()) if writer.out.len() > MAX_OUTPUT_BYTES => status(STATUS_LIMIT),
        Err(TOO_LARGE) => status(STATUS_LIMIT),
        Ok(()) => {
            let mut out = status(STATUS_OK);
            out.extend_from_slice(writer.out.as_bytes());
            out
        }
        Err(byte) => {
            let mut byte = byte.min(text.len());
            while !text.is_char_boundary(byte) {
                byte -= 1;
            }
            let (line, column) = position(text, byte);
            let mut out = status(STATUS_INVALID_JSON);
            push(&mut out, line);
            push(&mut out, column);
            out
        }
    }
}

struct Json<'a> {
    text: &'a [u8],
    index: usize,
    out: String,
    indent: usize,
}

impl Json<'_> {
    fn space(&mut self) {
        while matches!(
            self.text.get(self.index),
            Some(b' ' | b'\t' | b'\n' | b'\r')
        ) {
            self.index += 1;
        }
    }

    fn newline(&mut self, level: usize) {
        if self.indent > 0 {
            self.out.push('\n');
            self.out
                .extend(std::iter::repeat_n(' ', self.indent * level));
        }
    }

    fn copy(&mut self, start: usize) {
        // The source is a `&str` and every token boundary is ASCII.
        self.out
            .push_str(std::str::from_utf8(&self.text[start..self.index]).unwrap_or_default());
    }

    fn value(&mut self, level: usize) -> Result<(), usize> {
        if level > MAX_JSON_DEPTH {
            return Err(self.index);
        }
        self.space();
        match self.text.get(self.index) {
            Some(b'{') => self.container(level, b'}', true),
            Some(b'[') => self.container(level, b']', false),
            Some(b'"') => self.string(),
            Some(b'-' | b'0'..=b'9') => self.number(),
            Some(b't') => self.word("true"),
            Some(b'f') => self.word("false"),
            Some(b'n') => self.word("null"),
            _ => Err(self.index),
        }
    }

    fn container(&mut self, level: usize, close: u8, object: bool) -> Result<(), usize> {
        self.out.push(char::from(self.text[self.index]));
        self.index += 1;
        self.space();
        if self.text.get(self.index) == Some(&close) {
            self.index += 1;
            self.out.push(char::from(close));
            return Ok(());
        }
        loop {
            self.newline(level + 1);
            if object {
                self.space();
                if self.text.get(self.index) != Some(&b'"') {
                    return Err(self.index);
                }
                self.string()?;
                self.space();
                if self.text.get(self.index) != Some(&b':') {
                    return Err(self.index);
                }
                self.index += 1;
                self.out.push_str(if self.indent > 0 { ": " } else { ":" });
            }
            self.value(level + 1)?;
            self.space();
            match self.text.get(self.index) {
                Some(b',') => {
                    self.index += 1;
                    self.out.push(',');
                }
                Some(&found) if found == close => {
                    self.index += 1;
                    self.newline(level);
                    self.out.push(char::from(close));
                    return Ok(());
                }
                _ => return Err(self.index),
            }
            if self.out.len() > MAX_OUTPUT_BYTES {
                return Err(TOO_LARGE);
            }
        }
    }

    fn string(&mut self) -> Result<(), usize> {
        let start = self.index;
        self.index += 1;
        loop {
            match self.text.get(self.index) {
                Some(b'"') => {
                    self.index += 1;
                    self.copy(start);
                    return Ok(());
                }
                Some(b'\\') => match self.text.get(self.index + 1) {
                    Some(b'"' | b'\\' | b'/' | b'b' | b'f' | b'n' | b'r' | b't') => {
                        self.index += 2;
                    }
                    Some(b'u') => {
                        let hex = self.text.get(self.index + 2..self.index + 6);
                        if !hex.is_some_and(|hex| hex.iter().all(u8::is_ascii_hexdigit)) {
                            return Err(self.index);
                        }
                        self.index += 6;
                    }
                    _ => return Err(self.index),
                },
                Some(&byte) if byte >= 0x20 => self.index += 1,
                _ => return Err(self.index),
            }
        }
    }

    fn digits(&mut self) -> usize {
        let start = self.index;
        while self.text.get(self.index).is_some_and(u8::is_ascii_digit) {
            self.index += 1;
        }
        self.index - start
    }

    fn number(&mut self) -> Result<(), usize> {
        let start = self.index;
        if self.text[self.index] == b'-' {
            self.index += 1;
        }
        match self.text.get(self.index) {
            Some(b'0') => self.index += 1,
            Some(b'1'..=b'9') => {
                self.digits();
            }
            _ => return Err(self.index),
        }
        if self.text.get(self.index) == Some(&b'.') {
            self.index += 1;
            if self.digits() == 0 {
                return Err(self.index);
            }
        }
        if matches!(self.text.get(self.index), Some(b'e' | b'E')) {
            self.index += 1;
            if matches!(self.text.get(self.index), Some(b'+' | b'-')) {
                self.index += 1;
            }
            if self.digits() == 0 {
                return Err(self.index);
            }
        }
        self.copy(start);
        Ok(())
    }

    fn word(&mut self, word: &str) -> Result<(), usize> {
        if self.text[self.index..].starts_with(word.as_bytes()) {
            self.index += word.len();
            self.out.push_str(word);
            Ok(())
        } else {
            Err(self.index)
        }
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Edit {
    Same,
    Removed,
    Added,
}

/// Payload: unified diff of `before` → `after` with three lines of context,
/// empty when the lines are equal. Truncated to `MAX_DIFF_LINES` lines with
/// `STATUS_LIMIT`.
fn diff(before: &str, after: &str) -> Vec<u8> {
    let old = lines(before);
    let new = lines(after);
    let prefix = old.iter().zip(&new).take_while(|(a, b)| a == b).count();
    let suffix = old[prefix..]
        .iter()
        .rev()
        .zip(new[prefix..].iter().rev())
        .take_while(|(a, b)| a == b)
        .count();
    if prefix == old.len() && prefix == new.len() {
        return status(STATUS_OK);
    }
    let a = &old[prefix..old.len() - suffix];
    let b = &new[prefix..new.len() - suffix];
    let lead = prefix.min(CONTEXT);
    let mut edits: Vec<(Edit, &str)> = old[prefix - lead..prefix]
        .iter()
        .map(|line| (Edit::Same, *line))
        .collect();
    edits.extend(middle(a, b));
    edits.extend(
        old[old.len() - suffix..]
            .iter()
            .take(CONTEXT)
            .map(|line| (Edit::Same, *line)),
    );

    // Hunks: changes closer than 2 × CONTEXT equal lines share one hunk.
    let changed: Vec<usize> = (0..edits.len())
        .filter(|&index| edits[index].0 != Edit::Same)
        .collect();
    let mut text = String::new();
    let mut count = 0;
    let mut limited = false;
    let (mut old_line, mut new_line) = (prefix - lead + 1, prefix - lead + 1);
    let mut cursor = 0;
    let mut group = 0;
    while group < changed.len() {
        let mut last = group;
        while last + 1 < changed.len() && changed[last + 1] - changed[last] <= 2 * CONTEXT + 1 {
            last += 1;
        }
        let start = changed[group].saturating_sub(CONTEXT);
        let end = (changed[last] + CONTEXT + 1).min(edits.len());
        for (edit, _) in &edits[cursor..start] {
            old_line += usize::from(*edit != Edit::Added);
            new_line += usize::from(*edit != Edit::Removed);
        }
        let span = &edits[start..end];
        let old_count = span.iter().filter(|(edit, _)| *edit != Edit::Added).count();
        let new_count = span
            .iter()
            .filter(|(edit, _)| *edit != Edit::Removed)
            .count();
        let header = |line: usize, count: usize| if count == 0 { line - 1 } else { line };
        text.push_str(&format!(
            "@@ -{},{} +{},{} @@\n",
            header(old_line, old_count),
            old_count,
            header(new_line, new_count),
            new_count
        ));
        count += 1;
        for (edit, line) in span {
            if count >= MAX_DIFF_LINES {
                limited = true;
                break;
            }
            text.push(match edit {
                Edit::Same => ' ',
                Edit::Removed => '-',
                Edit::Added => '+',
            });
            text.push_str(line);
            text.push('\n');
            count += 1;
        }
        if limited {
            break;
        }
        old_line += old_count;
        new_line += new_count;
        cursor = end;
        group = last + 1;
    }
    let mut out = status(if limited { STATUS_LIMIT } else { STATUS_OK });
    out.extend_from_slice(text.as_bytes());
    out
}

/// Line edits for the changed middle: a longest-common-subsequence table when
/// it fits the budget, otherwise every old line removed and every new line added.
fn middle<'a>(a: &[&'a str], b: &[&'a str]) -> Vec<(Edit, &'a str)> {
    let width = b.len() + 1;
    if (a.len() + 1).saturating_mul(width) > DIFF_CELLS {
        return a
            .iter()
            .map(|line| (Edit::Removed, *line))
            .chain(b.iter().map(|line| (Edit::Added, *line)))
            .collect();
    }
    // Within the budget the shorter side has at most 2000 lines, so u16 holds the length.
    let mut table = vec![0_u16; (a.len() + 1) * width];
    for i in (0..a.len()).rev() {
        for j in (0..b.len()).rev() {
            table[i * width + j] = if a[i] == b[j] {
                table[(i + 1) * width + j + 1] + 1
            } else {
                table[(i + 1) * width + j].max(table[i * width + j + 1])
            };
        }
    }
    let (mut i, mut j) = (0, 0);
    let mut edits = Vec::with_capacity(a.len() + b.len());
    while i < a.len() || j < b.len() {
        if i < a.len() && j < b.len() && a[i] == b[j] {
            edits.push((Edit::Same, a[i]));
            i += 1;
            j += 1;
        } else if i < a.len()
            && (j == b.len() || table[(i + 1) * width + j] >= table[i * width + j + 1])
        {
            edits.push((Edit::Removed, a[i]));
            i += 1;
        } else {
            edits.push((Edit::Added, b[j]));
            j += 1;
        }
    }
    edits
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(out: &[u8]) -> Vec<u32> {
        out[1..]
            .as_chunks::<4>()
            .0
            .iter()
            .map(|chunk| u32::from_le_bytes(*chunk))
            .collect()
    }

    fn find_arg(flags: u8, pattern: &str) -> Vec<u8> {
        [&[flags][..], pattern.as_bytes()].concat()
    }

    fn replace_arg(flags: u8, pattern: &str, replacement: &str) -> Vec<u8> {
        replace_one(flags, u32::MAX, pattern, replacement)
    }

    fn replace_one(flags: u8, only: u32, pattern: &str, replacement: &str) -> Vec<u8> {
        let mut arg = vec![flags];
        arg.extend_from_slice(&only.to_le_bytes());
        arg.extend_from_slice(&(pattern.len() as u32).to_le_bytes());
        arg.extend_from_slice(pattern.as_bytes());
        arg.extend_from_slice(replacement.as_bytes());
        arg
    }

    #[test]
    fn find_reports_utf16_offsets() {
        let text = "😀 café Café\ncafé";
        let out = run(
            OP_FIND,
            text.as_bytes(),
            &find_arg(FLAG_IGNORE_CASE, "café"),
        )
        .unwrap();
        assert_eq!(out[0], STATUS_OK);
        // The emoji takes two UTF-16 units.
        assert_eq!(words(&out), [3, 3, 7, 8, 12, 13, 17]);
        let literal = run(OP_FIND, b"a.b axb", &find_arg(0, "a.b")).unwrap();
        assert_eq!(words(&literal), [1, 0, 3]);
        let regex = run(OP_FIND, b"a.b axb", &find_arg(FLAG_REGEX, "a.b")).unwrap();
        assert_eq!(words(&regex), [2, 0, 3, 4, 7]);
        let whole = run(
            OP_FIND,
            b"cat catalog cat",
            &find_arg(FLAG_WHOLE_WORD, "cat"),
        )
        .unwrap();
        assert_eq!(words(&whole), [2, 0, 3, 12, 15]);
    }

    #[test]
    fn hostile_patterns_are_rejected_or_linear() {
        for pattern in ["(a", "(?=a)", r"(a)\1", ""] {
            let out = run(OP_FIND, b"aaa", &find_arg(FLAG_REGEX, pattern)).unwrap();
            assert_eq!(out, [STATUS_INVALID_PATTERN], "{pattern}");
        }
        let long = "a".repeat(MAX_PATTERN_CHARS + 1);
        assert_eq!(
            run(OP_FIND, b"a", &find_arg(0, &long)).unwrap(),
            [STATUS_INVALID_PATTERN]
        );
        let huge = "a{1000}{1000}";
        assert_eq!(
            run(OP_FIND, b"a", &find_arg(FLAG_REGEX, huge)).unwrap(),
            [STATUS_INVALID_PATTERN]
        );
        // The classic catastrophic-backtracking case finishes in linear time.
        let text = format!("{}!", "a".repeat(200_000));
        let started = std::time::Instant::now();
        let out = run(OP_FIND, text.as_bytes(), &find_arg(FLAG_REGEX, "(a+)+$")).unwrap();
        assert_eq!(words(&out), [0]);
        assert!(started.elapsed().as_secs() < 5);
        let many = run(
            OP_FIND,
            "x".repeat(MAX_MATCHES + 5).as_bytes(),
            &find_arg(0, "x"),
        )
        .unwrap();
        assert_eq!(many[0], STATUS_LIMIT);
        assert_eq!(words(&many)[0] as usize, MAX_MATCHES);
    }

    #[test]
    fn replace_expands_groups_only_in_regex_mode() {
        let out = run(
            OP_REPLACE,
            b"2026-12-11",
            &replace_arg(FLAG_REGEX, r"(\d+)-(\d+)-(\d+)", "$3/$2/$1"),
        )
        .unwrap();
        assert_eq!(out[0], STATUS_OK);
        assert_eq!(&out[1..5], 1_u32.to_le_bytes());
        assert_eq!(&out[5..], b"11/12/2026");
        let literal = run(OP_REPLACE, b"a.b a.b", &replace_arg(0, "a.b", "$1")).unwrap();
        assert_eq!(&literal[1..5], 2_u32.to_le_bytes());
        assert_eq!(&literal[5..], b"$1 $1");
        let second = run(
            OP_REPLACE,
            b"a1 a2 a3",
            &replace_one(FLAG_REGEX, 1, r"a(\d)", "<$1>"),
        )
        .unwrap();
        assert_eq!(&second[1..5], 1_u32.to_le_bytes());
        assert_eq!(&second[5..], b"a1 <2> a3");
        let missing = run(OP_REPLACE, b"a1", &replace_one(0, 4, "a", "b")).unwrap();
        assert_eq!(&missing[1..], [0, 0, 0, 0, b'a', b'1']);
        let none = run(OP_REPLACE, b"abc", &replace_arg(0, "z", "y")).unwrap();
        assert_eq!(&none[1..], [0, 0, 0, 0, b'a', b'b', b'c']);
        let big = "x".repeat(1024 * 1024);
        let blow = run(
            OP_REPLACE,
            big.as_bytes(),
            &replace_arg(0, "x", &"y".repeat(16)),
        )
        .unwrap();
        assert_eq!(blow, [STATUS_LIMIT]);
    }

    #[test]
    fn stats_and_lines_follow_every_line_break() {
        let out = run(OP_STATS, "um dois\r\ntrês\rquatro\n".as_bytes(), &[]).unwrap();
        assert_eq!(words(&out), [4, 4, 21, 22]);
        assert_eq!(words(&run(OP_STATS, b"", &[]).unwrap()), [1, 0, 0, 0]);
        let text = "😀a\nb\r\nc";
        let line = |n: u32| words(&run(OP_LINE, text.as_bytes(), &n.to_le_bytes()).unwrap());
        assert_eq!(line(1), [0, 1]);
        assert_eq!(line(2), [4, 2]);
        assert_eq!(line(3), [7, 3]);
        assert_eq!(line(99), [7, 3]);
        assert_eq!(line(0), [0, 1]);
    }

    #[test]
    fn json_is_reindented_exactly_or_located() {
        let source = "\u{feff}{\"b\":[1,2.50e+3,{}],\"a\":\"\\u00e9\\n\",\"z\":[]}";
        let out = run(OP_JSON, source.as_bytes(), &[2]).unwrap();
        assert_eq!(out[0], STATUS_OK);
        assert_eq!(
            std::str::from_utf8(&out[1..]).unwrap(),
            "{\n  \"b\": [\n    1,\n    2.50e+3,\n    {}\n  ],\n  \"a\": \"\\u00e9\\n\",\n  \"z\": []\n}"
        );
        let compact = run(OP_JSON, &out[1..], &[0]).unwrap();
        assert_eq!(
            &compact[1..],
            br#"{"b":[1,2.50e+3,{}],"a":"\u00e9\n","z":[]}"#
        );
        for (bad, line, column) in [
            ("{\n  \"a\": 01\n}", 2, 9),
            ("[1,]", 1, 4),
            ("{\"é\": tru}", 1, 7),
            ("\"\u{1}\"", 1, 2),
            ("[1] x", 1, 5),
            ("", 1, 1),
        ] {
            let out = run(OP_JSON, bad.as_bytes(), &[2]).unwrap();
            assert_eq!(out[0], STATUS_INVALID_JSON, "{bad}");
            assert_eq!(words(&out), [line, column], "{bad}");
        }
        let wide = format!("{}{}{}", "[".repeat(200), "1,".repeat(2_000_000), "1]");
        assert_eq!(run(OP_JSON, wide.as_bytes(), &[8]).unwrap(), [STATUS_LIMIT]);
        let deep = format!(
            "{}{}",
            "[".repeat(MAX_JSON_DEPTH + 2),
            "]".repeat(MAX_JSON_DEPTH + 2)
        );
        assert_eq!(
            run(OP_JSON, deep.as_bytes(), &[2]).unwrap()[0],
            STATUS_INVALID_JSON
        );
    }

    #[test]
    fn diff_is_unified_with_context() {
        let before = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12";
        let after = "1\n2\n3\n4\n5\nseis\n7\n8\n9\n10\n11\n12\n13";
        let out = run(OP_DIFF, after.as_bytes(), before.as_bytes()).unwrap();
        assert_eq!(out[0], STATUS_OK);
        assert_eq!(
            std::str::from_utf8(&out[1..]).unwrap(),
            "@@ -3,10 +3,11 @@\n 3\n 4\n 5\n-6\n+seis\n 7\n 8\n 9\n 10\n 11\n 12\n+13\n"
        );
        let before = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12";
        let after = "1\ndois\n3\n4\n5\n6\n7\n8\n9\n10\nonze\n12";
        let out = run(OP_DIFF, after.as_bytes(), before.as_bytes()).unwrap();
        assert_eq!(
            std::str::from_utf8(&out[1..]).unwrap(),
            "@@ -1,5 +1,5 @@\n 1\n-2\n+dois\n 3\n 4\n 5\n@@ -8,5 +8,5 @@\n 8\n 9\n 10\n-11\n+onze\n 12\n"
        );
        assert_eq!(run(OP_DIFF, b"a\nb", b"a\nb").unwrap(), [STATUS_OK]);
        let inserted = run(OP_DIFF, b"novo\na", b"a").unwrap();
        assert_eq!(&inserted[1..], b"@@ -1,1 +1,2 @@\n+novo\n a\n");
        let removed = run(OP_DIFF, b"a\nc", b"a\nb\nc").unwrap();
        assert_eq!(&removed[1..], b"@@ -1,3 +1,2 @@\n a\n-b\n c\n");
        // Past the table budget the middle is shown as one replacement.
        let old: String = (0..3000).map(|n| format!("{n}\n")).collect();
        let new: String = (0..3000).map(|n| format!("{}\n", n * 7)).collect();
        let big = run(OP_DIFF, new.as_bytes(), old.as_bytes()).unwrap();
        assert_eq!(big[0], STATUS_LIMIT);
        assert_eq!(
            std::str::from_utf8(&big[1..]).unwrap().lines().count(),
            MAX_DIFF_LINES
        );
    }

    #[test]
    fn malformed_calls_are_refused() {
        assert!(run(99, b"a", b"a").is_none());
        assert!(run(OP_FIND, b"a", b"").is_none());
        assert!(run(OP_FIND, &[0xff], b"\0a").is_none());
        assert!(run(OP_REPLACE, b"a", &[0, 255, 255, 255, 255, 9, 0, 0, 0, b'a']).is_none());
        assert!(
            run(
                OP_REPLACE,
                b"a",
                &[0, 255, 255, 255, 255, 255, 255, 255, 255]
            )
            .is_none()
        );
        assert!(run(OP_LINE, b"a", &[1]).is_none());
        assert!(run(OP_JSON, b"a", b"").is_none());
    }
}
