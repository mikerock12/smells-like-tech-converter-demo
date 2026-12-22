//! Text formats for the Player editor: syntax highlighting, a structured
//! Markdown preview, CSV/TSV tables with single-cell edits and multibyte legacy
//! encodings.
//!
//! These operations share the `slt_player_text_tool` entry point with
//! `text_tools`. Offsets are UTF-16 code units and integers little-endian.
//! Markdown never becomes HTML: the preview receives blocks and styled runs, so
//! scripts, raw HTML and remote images in a document cannot run or load.

use crate::text_tools::{MAX_OUTPUT_BYTES, Utf16, push, status};
use encoding_rs::Encoding;

pub const OP_HIGHLIGHT: u32 = 7;
pub const OP_MARKDOWN: u32 = 8;
pub const OP_CSV: u32 = 9;
pub const OP_CSV_SET: u32 = 10;
pub const OP_DECODE: u32 = 13;
pub const OP_ENCODE: u32 = 14;

pub const STATUS_OK: u8 = 0;
pub const STATUS_LIMIT: u8 = 2;
pub const STATUS_UNMAPPABLE: u8 = 4;
pub const STATUS_OUT_OF_RANGE: u8 = 5;

pub const LANG_PLAIN: u8 = 0;
pub const LANG_JSON: u8 = 1;
pub const LANG_MARKDOWN: u8 = 2;
pub const LANG_CSV: u8 = 3;
pub const LANG_CODE: u8 = 4;
pub const LANG_HASH: u8 = 5;
pub const LANG_MARKUP: u8 = 6;
pub const LANG_CONFIG: u8 = 7;
pub const LANG_SUBTITLE: u8 = 8;

pub const KIND_KEYWORD: u8 = 1;
pub const KIND_STRING: u8 = 2;
pub const KIND_NUMBER: u8 = 3;
pub const KIND_COMMENT: u8 = 4;
pub const KIND_KEY: u8 = 5;
pub const KIND_TAG: u8 = 6;
pub const KIND_PUNCT: u8 = 7;
pub const KIND_TIME: u8 = 8;

pub const MAX_TOKENS: usize = 200_000;
pub const MAX_BLOCKS: usize = 100_000;
pub const MAX_CSV_ROWS: usize = 10_000;
pub const MAX_LEGACY_BYTES: usize = crate::encoding::MAX_LEGACY_BYTES;

pub const BLOCK_PARAGRAPH: u8 = 1;
pub const BLOCK_HEADING: u8 = 2;
pub const BLOCK_ITEM: u8 = 3;
pub const BLOCK_QUOTE: u8 = 4;
pub const BLOCK_CODE: u8 = 5;
pub const BLOCK_RULE: u8 = 6;
pub const BLOCK_ROW: u8 = 7;

pub const STYLE_BOLD: u8 = 1;
pub const STYLE_ITALIC: u8 = 2;
pub const STYLE_CODE: u8 = 4;
pub const STYLE_LINK: u8 = 8;
pub const STYLE_STRIKE: u8 = 16;
pub const STYLE_URL: u8 = 32;
pub const STYLE_CELL: u8 = 64;

// ---------------------------------------------------------------- highlight

const CODE_WORDS: &[&str] = &[
    "abstract",
    "as",
    "async",
    "await",
    "bool",
    "break",
    "case",
    "catch",
    "char",
    "class",
    "const",
    "continue",
    "default",
    "delete",
    "do",
    "double",
    "else",
    "enum",
    "export",
    "extends",
    "false",
    "final",
    "finally",
    "float",
    "fn",
    "for",
    "fun",
    "func",
    "function",
    "go",
    "if",
    "impl",
    "implements",
    "import",
    "in",
    "instanceof",
    "int",
    "interface",
    "is",
    "let",
    "long",
    "loop",
    "match",
    "mod",
    "mut",
    "namespace",
    "new",
    "nil",
    "null",
    "object",
    "of",
    "override",
    "package",
    "private",
    "protected",
    "pub",
    "public",
    "return",
    "self",
    "static",
    "string",
    "struct",
    "super",
    "switch",
    "this",
    "throw",
    "trait",
    "true",
    "try",
    "type",
    "typeof",
    "unsafe",
    "use",
    "using",
    "val",
    "var",
    "void",
    "when",
    "where",
    "while",
    "yield",
];

const HASH_WORDS: &[&str] = &[
    "and", "as", "assert", "async", "await", "break", "case", "class", "continue", "def", "del",
    "do", "done", "elif", "else", "esac", "except", "export", "False", "fi", "finally", "for",
    "from", "function", "global", "if", "import", "in", "is", "lambda", "local", "None",
    "nonlocal", "not", "or", "pass", "raise", "return", "then", "True", "try", "while", "with",
    "yield",
];

struct Tokens<'a> {
    text: &'a str,
    window: (usize, usize),
    units: Utf16<'a>,
    out: Vec<(usize, usize, u8)>,
    full: bool,
}

impl<'a> Tokens<'a> {
    /// Records `[start, end)` in bytes. Tokens must arrive in ascending order.
    fn add(&mut self, start: usize, end: usize, kind: u8) {
        if start >= end || self.full {
            return;
        }
        let first = self.units.at(start);
        let last = self.units.at(end);
        if last <= self.window.0 || first >= self.window.1 {
            return;
        }
        if self.out.len() == MAX_TOKENS {
            self.full = true;
            return;
        }
        self.out.push((first, last, kind));
    }
}

fn is_word(c: u8) -> bool {
    c.is_ascii_alphanumeric() || c == b'_' || c >= 0x80
}

fn word_end(bytes: &[u8], mut i: usize) -> usize {
    while i < bytes.len() && is_word(bytes[i]) {
        i += 1;
    }
    i
}

fn number_end(bytes: &[u8], mut i: usize) -> usize {
    while i < bytes.len()
        && (bytes[i].is_ascii_alphanumeric() || bytes[i] == b'.' || bytes[i] == b'_')
    {
        i += 1;
    }
    i
}

fn string_end(bytes: &[u8], start: usize, quote: u8, multiline: bool) -> usize {
    let mut i = start + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' => i += 2,
            b'\n' if !multiline => return i,
            c if c == quote => return i + 1,
            _ => i += 1,
        }
    }
    bytes.len()
}

fn line_end(bytes: &[u8], i: usize) -> usize {
    bytes[i..]
        .iter()
        .position(|&c| c == b'\n')
        .map_or(bytes.len(), |p| i + p)
}

fn find_from(bytes: &[u8], start: usize, needle: &[u8]) -> usize {
    bytes[start..]
        .windows(needle.len())
        .position(|w| w == needle)
        .map_or(bytes.len(), |p| start + p + needle.len())
}

fn code_like(t: &mut Tokens, hash: bool) {
    let bytes = t.text.as_bytes();
    let words = if hash { HASH_WORDS } else { CODE_WORDS };
    let mut i = 0;
    while i < bytes.len() && !t.full {
        let c = bytes[i];
        let next = bytes.get(i + 1).copied();
        if hash && c == b'#' || !hash && c == b'/' && next == Some(b'/') {
            let end = line_end(bytes, i);
            t.add(i, end, KIND_COMMENT);
            i = end;
        } else if !hash && c == b'/' && next == Some(b'*') {
            let end = find_from(bytes, i + 2, b"*/");
            t.add(i, end, KIND_COMMENT);
            i = end;
        } else if c == b'"' || c == b'\'' || c == b'`' {
            let triple = hash && bytes[i..].starts_with(&[c, c, c]);
            let end = if triple {
                find_from(bytes, i + 3, &[c, c, c])
            } else {
                string_end(bytes, i, c, c == b'`')
            };
            t.add(i, end, KIND_STRING);
            i = end;
        } else if c.is_ascii_digit() {
            let end = number_end(bytes, i);
            t.add(i, end, KIND_NUMBER);
            i = end;
        } else if is_word(c) {
            let end = word_end(bytes, i);
            if words.contains(&&t.text[i..end]) {
                t.add(i, end, KIND_KEYWORD);
            }
            i = end;
        } else {
            i += t.text[i..].chars().next().map_or(1, char::len_utf8);
        }
    }
}

fn json_like(t: &mut Tokens) {
    let bytes = t.text.as_bytes();
    let mut i = 0;
    while i < bytes.len() && !t.full {
        let c = bytes[i];
        if c == b'"' {
            let end = string_end(bytes, i, b'"', false);
            let after = bytes[end..]
                .iter()
                .position(|b| !b.is_ascii_whitespace())
                .map(|p| bytes[end + p]);
            let kind = if after == Some(b':') {
                KIND_KEY
            } else {
                KIND_STRING
            };
            t.add(i, end, kind);
            i = end;
        } else if c == b'-' || c.is_ascii_digit() {
            let end = number_end(bytes, i + 1);
            t.add(i, end, KIND_NUMBER);
            i = end;
        } else if c.is_ascii_alphabetic() {
            let end = word_end(bytes, i);
            if matches!(&t.text[i..end], "true" | "false" | "null") {
                t.add(i, end, KIND_KEYWORD);
            }
            i = end;
        } else if b"{}[],:".contains(&c) {
            t.add(i, i + 1, KIND_PUNCT);
            i += 1;
        } else {
            i += t.text[i..].chars().next().map_or(1, char::len_utf8);
        }
    }
}

fn markup(t: &mut Tokens) {
    let bytes = t.text.as_bytes();
    let mut i = 0;
    while i < bytes.len() && !t.full {
        if bytes[i..].starts_with(b"<!--") {
            let end = find_from(bytes, i + 4, b"-->");
            t.add(i, end, KIND_COMMENT);
            i = end;
        } else if bytes[i] == b'<' {
            let close = bytes[i..]
                .iter()
                .position(|&c| c == b'>')
                .map_or(bytes.len(), |p| i + p + 1);
            let name = word_end(bytes, i + 1 + usize::from(bytes.get(i + 1) == Some(&b'/')));
            t.add(i, name.min(close), KIND_TAG);
            let mut j = name.min(close);
            while j < close && !t.full {
                let c = bytes[j];
                if c == b'"' || c == b'\'' {
                    let end = string_end(bytes, j, c, true).min(close);
                    t.add(j, end, KIND_STRING);
                    j = end;
                } else if is_word(c) {
                    let end = word_end(bytes, j);
                    t.add(j, end, KIND_KEY);
                    j = end;
                } else {
                    j += 1;
                }
            }
            t.add(close.saturating_sub(1).max(j.min(close)), close, KIND_TAG);
            i = close;
        } else if bytes[i] == b'&' {
            let end = bytes[i..]
                .iter()
                .take(12)
                .position(|&c| c == b';')
                .map_or(i + 1, |p| i + p + 1);
            t.add(i, end, KIND_KEYWORD);
            i = end;
        } else {
            i += t.text[i..].chars().next().map_or(1, char::len_utf8);
        }
    }
}

fn config(t: &mut Tokens) {
    let text = t.text;
    let mut start = 0;
    for line in text.split_inclusive('\n') {
        if t.full {
            return;
        }
        let body = line.trim_end_matches(['\r', '\n']);
        let indent = body.len() - body.trim_start().len();
        let trimmed = body.trim_start();
        let at = start + indent;
        if trimmed.starts_with('#') || trimmed.starts_with(';') {
            t.add(at, start + body.len(), KIND_COMMENT);
        } else if trimmed.starts_with('[') {
            t.add(at, start + body.len(), KIND_TAG);
        } else if let Some(sep) = trimmed.find(['=', ':']) {
            let key = trimmed[..sep].trim_end();
            t.add(at, at + key.len(), KIND_KEY);
            t.add(at + sep, at + sep + 1, KIND_PUNCT);
            let value = &trimmed[sep + 1..];
            let lead = value.len() - value.trim_start().len();
            let v_at = at + sep + 1 + lead;
            let value = value.trim();
            let kind = if value.starts_with(['"', '\'']) {
                KIND_STRING
            } else if value.parse::<f64>().is_ok() {
                KIND_NUMBER
            } else if matches!(
                value,
                "true" | "false" | "yes" | "no" | "on" | "off" | "null"
            ) {
                KIND_KEYWORD
            } else {
                0
            };
            if kind != 0 {
                t.add(v_at, v_at + value.len(), kind);
            }
        } else if trimmed.starts_with("- ") {
            t.add(at, at + 1, KIND_PUNCT);
        }
        start += line.len();
    }
}

fn subtitles(t: &mut Tokens) {
    let mut start = 0;
    for line in t.text.split_inclusive('\n') {
        if t.full {
            return;
        }
        let body = line.trim_end_matches(['\r', '\n']);
        if body.contains("-->") {
            t.add(start, start + body.len(), KIND_TIME);
        } else if !body.is_empty() && body.bytes().all(|c| c.is_ascii_digit()) {
            t.add(start, start + body.len(), KIND_NUMBER);
        } else if body.starts_with("WEBVTT") || body.starts_with("NOTE") {
            t.add(start, start + body.len(), KIND_KEYWORD);
        } else {
            let bytes = body.as_bytes();
            let mut i = 0;
            while i < bytes.len() {
                if bytes[i] == b'<' || bytes[i] == b'{' {
                    let close = if bytes[i] == b'<' { b'>' } else { b'}' };
                    let end = bytes[i..]
                        .iter()
                        .position(|&c| c == close)
                        .map_or(bytes.len(), |p| i + p + 1);
                    t.add(start + i, start + end, KIND_TAG);
                    i = end;
                } else {
                    i += 1;
                }
            }
        }
        start += line.len();
    }
}

fn markdown_lines(t: &mut Tokens) {
    let mut start = 0;
    let mut fenced = false;
    for line in t.text.split_inclusive('\n') {
        if t.full {
            return;
        }
        let body = line.trim_end_matches(['\r', '\n']);
        let trimmed = body.trim_start();
        let at = start + body.len() - trimmed.len();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            fenced = !fenced;
            t.add(at, start + body.len(), KIND_STRING);
        } else if fenced {
            t.add(start, start + body.len(), KIND_STRING);
        } else if trimmed.starts_with('#') {
            t.add(at, start + body.len(), KIND_PUNCT);
        } else if trimmed.starts_with('>') {
            t.add(at, start + body.len(), KIND_COMMENT);
        } else {
            let marker = ["- ", "* ", "+ "]
                .iter()
                .find(|m| trimmed.starts_with(**m))
                .map(|_| 1)
                .or_else(|| {
                    let digits = trimmed.bytes().take_while(u8::is_ascii_digit).count();
                    (digits > 0 && trimmed[digits..].starts_with(". ")).then_some(digits + 1)
                });
            if let Some(length) = marker {
                t.add(at, at + length, KIND_KEYWORD);
            }
            let bytes = body.as_bytes();
            let mut i = body.len() - trimmed.len() + marker.unwrap_or(0);
            while i < bytes.len() {
                match bytes[i] {
                    b'`' => {
                        let end = bytes[i + 1..]
                            .iter()
                            .position(|&c| c == b'`')
                            .map_or(bytes.len(), |p| i + p + 2);
                        t.add(start + i, start + end, KIND_STRING);
                        i = end;
                    }
                    b'[' => {
                        let end = bytes[i..]
                            .iter()
                            .position(|&c| c == b')')
                            .filter(|&p| bytes[i..i + p].contains(&b']'))
                            .map_or(i + 1, |p| i + p + 1);
                        if end > i + 1 {
                            t.add(start + i, start + end, KIND_TAG);
                        }
                        i = end;
                    }
                    b'*' | b'_' => {
                        t.add(start + i, start + i + 1, KIND_KEY);
                        i += 1;
                    }
                    _ => i += 1,
                }
            }
        }
        start += line.len();
    }
}

fn csv_tokens(t: &mut Tokens) {
    let delimiter = detect_delimiter(t.text);
    let bytes = t.text.as_bytes();
    let mut i = 0;
    let mut column = 0usize;
    while i < bytes.len() && !t.full {
        let c = bytes[i];
        if c == b'"' {
            let mut end = i + 1;
            while end < bytes.len() {
                if bytes[end] == b'"' {
                    if bytes.get(end + 1) == Some(&b'"') {
                        end += 2;
                        continue;
                    }
                    end += 1;
                    break;
                }
                end += 1;
            }
            t.add(i, end, KIND_STRING);
            i = end;
        } else if c == delimiter {
            t.add(i, i + 1, KIND_PUNCT);
            column += 1;
            i += 1;
        } else if c == b'\n' {
            column = 0;
            i += 1;
        } else {
            let end = bytes[i..]
                .iter()
                .position(|&b| b == delimiter || b == b'\n' || b == b'\r')
                .map_or(bytes.len(), |p| i + p);
            let cell = t.text[i..end].trim();
            if !cell.is_empty() && cell.parse::<f64>().is_ok() {
                t.add(i, end, KIND_NUMBER);
            } else if column % 2 == 1 {
                t.add(i, end, KIND_KEY);
            }
            i = end.max(i + 1);
        }
    }
}

/// Payload: token count and `(start, end, kind)` triples in UTF-16 units for
/// tokens that overlap `[start, end)`. Lexing starts at the beginning of the
/// text so that comments and strings opened before the window stay correct.
pub fn highlight(text: &str, arg: &[u8]) -> Option<Vec<u8>> {
    let lang = *arg.first()?;
    let start = u32::from_le_bytes(arg.get(1..5)?.try_into().ok()?) as usize;
    let end = u32::from_le_bytes(arg.get(5..9)?.try_into().ok()?) as usize;
    if start > end {
        return None;
    }
    let mut tokens = Tokens {
        text,
        window: (start, end),
        units: Utf16::new(text),
        out: Vec::new(),
        full: false,
    };
    match lang {
        LANG_PLAIN => {}
        LANG_JSON => json_like(&mut tokens),
        LANG_MARKDOWN => markdown_lines(&mut tokens),
        LANG_CSV => csv_tokens(&mut tokens),
        LANG_CODE => code_like(&mut tokens, false),
        LANG_HASH => code_like(&mut tokens, true),
        LANG_MARKUP => markup(&mut tokens),
        LANG_CONFIG => config(&mut tokens),
        LANG_SUBTITLE => subtitles(&mut tokens),
        _ => return None,
    }
    let mut out = status(if tokens.full { STATUS_LIMIT } else { STATUS_OK });
    push(&mut out, tokens.out.len());
    for (first, last, kind) in tokens.out {
        push(&mut out, first);
        push(&mut out, last);
        out.push(kind);
    }
    Some(out)
}

// ---------------------------------------------------------------- markdown

struct Block {
    kind: u8,
    level: u8,
    runs: Vec<(u8, String)>,
}

struct Preview {
    blocks: Vec<Block>,
    current: Option<Block>,
    bytes: usize,
    full: bool,
}

impl Preview {
    fn open(&mut self, kind: u8, level: u8) {
        self.close();
        self.current = Some(Block {
            kind,
            level,
            runs: Vec::new(),
        });
    }

    fn close(&mut self) {
        if let Some(block) = self.current.take()
            && (block.kind == BLOCK_RULE || block.kind == BLOCK_ROW || !block.runs.is_empty())
        {
            if self.blocks.len() == MAX_BLOCKS {
                self.full = true;
            } else {
                self.blocks.push(block);
            }
        }
    }

    fn text(&mut self, style: u8, value: &str, quote: u8) {
        if self.full || value.is_empty() && style & STYLE_CELL == 0 {
            return;
        }
        if self.bytes + value.len() > MAX_OUTPUT_BYTES / 2 {
            self.full = true;
            return;
        }
        self.bytes += value.len();
        let block = self.current.get_or_insert_with(|| Block {
            kind: if quote > 0 {
                BLOCK_QUOTE
            } else {
                BLOCK_PARAGRAPH
            },
            level: quote,
            runs: Vec::new(),
        });
        match block.runs.last_mut() {
            Some((last, run)) if *last == style && style & STYLE_CELL == 0 => run.push_str(value),
            _ => block.runs.push((style, value.to_owned())),
        }
    }
}

/// Payload: block count, then per block `[kind][level][u32 runs]` and per run
/// `[style][u32 length][UTF-8]`. Raw HTML stays literal text, images become a
/// textual placeholder with the alt text and link targets are shown, never
/// fetched.
pub fn markdown(text: &str) -> Vec<u8> {
    use pulldown_cmark::{CodeBlockKind, Event, Options, Parser, Tag, TagEnd};
    let options =
        Options::ENABLE_TABLES | Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TASKLISTS;
    let mut preview = Preview {
        blocks: Vec::new(),
        current: None,
        bytes: 0,
        full: false,
    };
    let mut style = 0u8;
    let mut quote = 0u8;
    let mut lists: Vec<Option<u64>> = Vec::new();
    let mut links: Vec<String> = Vec::new();
    let mut cell_start = false;
    for event in Parser::new_ext(text, options) {
        if preview.full {
            break;
        }
        match event {
            Event::Start(tag) => match tag {
                Tag::Paragraph => {
                    let in_item = preview
                        .current
                        .as_ref()
                        .is_some_and(|b| b.kind == BLOCK_ITEM && b.runs.len() <= 1);
                    if !in_item {
                        let kind = if quote > 0 {
                            BLOCK_QUOTE
                        } else {
                            BLOCK_PARAGRAPH
                        };
                        preview.open(kind, quote);
                    }
                }
                Tag::Heading { level, .. } => preview.open(BLOCK_HEADING, level as u8),
                Tag::BlockQuote(_) => {
                    preview.close();
                    quote = quote.saturating_add(1);
                }
                Tag::CodeBlock(kind) => {
                    preview.open(BLOCK_CODE, 0);
                    if let CodeBlockKind::Fenced(language) = kind
                        && !language.is_empty()
                    {
                        preview.text(STYLE_URL, &language, quote);
                    }
                }
                Tag::List(first) => {
                    preview.close();
                    lists.push(first);
                }
                Tag::Item => {
                    let depth = u8::try_from(lists.len()).unwrap_or(u8::MAX);
                    preview.open(BLOCK_ITEM, depth);
                    let marker = match lists.last_mut() {
                        Some(Some(n)) => {
                            let marker = format!("{n}. ");
                            *n += 1;
                            marker
                        }
                        _ => "• ".to_owned(),
                    };
                    preview.text(0, &marker, quote);
                }
                Tag::Table(_) => preview.close(),
                Tag::TableHead => preview.open(BLOCK_ROW, 1),
                Tag::TableRow => preview.open(BLOCK_ROW, 0),
                Tag::TableCell => cell_start = true,
                Tag::Emphasis => style |= STYLE_ITALIC,
                Tag::Strong => style |= STYLE_BOLD,
                Tag::Strikethrough => style |= STYLE_STRIKE,
                Tag::Link { dest_url, .. } => {
                    style |= STYLE_LINK;
                    links.push(dest_url.into_string());
                }
                Tag::Image { .. } => preview.text(style, "[imagem: ", quote),
                _ => {}
            },
            Event::End(tag) => match tag {
                TagEnd::Paragraph | TagEnd::Heading(_) | TagEnd::CodeBlock => preview.close(),
                TagEnd::Item => preview.close(),
                TagEnd::BlockQuote(_) => {
                    preview.close();
                    quote = quote.saturating_sub(1);
                }
                TagEnd::List(_) => {
                    preview.close();
                    lists.pop();
                }
                TagEnd::TableHead | TagEnd::TableRow => preview.close(),
                TagEnd::TableCell => {
                    if cell_start {
                        preview.text(STYLE_CELL, "", quote);
                        cell_start = false;
                    }
                }
                TagEnd::Emphasis => style &= !STYLE_ITALIC,
                TagEnd::Strong => style &= !STYLE_BOLD,
                TagEnd::Strikethrough => style &= !STYLE_STRIKE,
                TagEnd::Link => {
                    style &= !STYLE_LINK;
                    if let Some(url) = links.pop()
                        && !url.is_empty()
                    {
                        preview.text(STYLE_URL, &format!(" <{url}>"), quote);
                    }
                }
                TagEnd::Image => preview.text(style, "]", quote),
                _ => {}
            },
            Event::Text(value) | Event::Html(value) | Event::InlineHtml(value) => {
                let code = preview
                    .current
                    .as_ref()
                    .is_some_and(|b| b.kind == BLOCK_CODE);
                let mut run = style | if code { STYLE_CODE } else { 0 };
                if std::mem::take(&mut cell_start) {
                    run |= STYLE_CELL;
                }
                preview.text(run, &value, quote);
            }
            Event::Code(value) | Event::InlineMath(value) | Event::DisplayMath(value) => {
                let mut run = style | STYLE_CODE;
                if std::mem::take(&mut cell_start) {
                    run |= STYLE_CELL;
                }
                preview.text(run, &value, quote);
            }
            Event::FootnoteReference(value) => preview.text(style, &format!("[{value}]"), quote),
            Event::SoftBreak => preview.text(style, " ", quote),
            Event::HardBreak => preview.text(style, "\n", quote),
            Event::Rule => {
                preview.open(BLOCK_RULE, 0);
                preview.close();
            }
            Event::TaskListMarker(done) => {
                // The checkbox replaces the bullet of the item.
                if let Some(block) = preview.current.as_mut()
                    && block.runs.last().is_some_and(|run| run.1 == "• ")
                {
                    block.runs.pop();
                }
                preview.text(0, if done { "[x] " } else { "[ ] " }, quote);
            }
        }
    }
    preview.close();
    let mut out = status(if preview.full {
        STATUS_LIMIT
    } else {
        STATUS_OK
    });
    push(&mut out, preview.blocks.len());
    for block in preview.blocks {
        out.push(block.kind);
        out.push(block.level);
        push(&mut out, block.runs.len());
        for (style, run) in block.runs {
            out.push(style);
            push(&mut out, run.len());
            out.extend_from_slice(run.as_bytes());
        }
    }
    out
}

// ---------------------------------------------------------------- csv

/// Picks the delimiter that appears most often outside quotes in the first
/// line, preferring tab, then semicolon, comma and pipe on ties.
pub fn detect_delimiter(text: &str) -> u8 {
    let mut counts = [(b'\t', 0usize), (b';', 0), (b',', 0), (b'|', 0)];
    let mut quoted = false;
    for c in text.bytes().take(64 * 1024) {
        match c {
            b'"' => quoted = !quoted,
            b'\n' if !quoted => break,
            _ if !quoted => {
                if let Some(entry) = counts.iter_mut().find(|(d, _)| *d == c) {
                    entry.1 += 1;
                }
            }
            _ => {}
        }
    }
    counts
        .iter()
        .fold(
            (b',', 0),
            |best, &(d, n)| if n > best.1 { (d, n) } else { best },
        )
        .0
}

struct Cell {
    start: usize,
    end: usize,
    quoted: bool,
}

struct Row {
    cells: Vec<Cell>,
    /// Byte offset where the row content ends, before its line ending.
    end: usize,
}

/// Splits RFC 4180 text. Quoted fields may span lines; `""` is a quote.
fn rows(text: &str, delimiter: u8) -> Vec<Row> {
    let bytes = text.as_bytes();
    let mut rows = Vec::new();
    let mut cells = Vec::new();
    let mut i = 0;
    let mut start = 0;
    let mut quoted = false;
    let mut in_quotes = false;
    while i < bytes.len() {
        let c = bytes[i];
        if in_quotes {
            if c == b'"' {
                if bytes.get(i + 1) == Some(&b'"') {
                    i += 2;
                    continue;
                }
                in_quotes = false;
            }
            i += 1;
            continue;
        }
        if c == b'"' && i == start {
            in_quotes = true;
            quoted = true;
            i += 1;
        } else if c == delimiter {
            cells.push(Cell {
                start,
                end: i,
                quoted,
            });
            i += 1;
            start = i;
            quoted = false;
        } else if c == b'\n' || c == b'\r' {
            let end = i;
            cells.push(Cell { start, end, quoted });
            rows.push(Row {
                cells: std::mem::take(&mut cells),
                end,
            });
            i += if c == b'\r' && bytes.get(i + 1) == Some(&b'\n') {
                2
            } else {
                1
            };
            start = i;
            quoted = false;
        } else {
            i += 1;
        }
    }
    if start < bytes.len() || !cells.is_empty() {
        cells.push(Cell {
            start,
            end: bytes.len(),
            quoted,
        });
        rows.push(Row {
            cells,
            end: bytes.len(),
        });
    }
    rows
}

fn cell_value(text: &str, cell: &Cell) -> String {
    let raw = &text[cell.start..cell.end];
    if cell.quoted {
        let inner = raw.strip_prefix('"').unwrap_or(raw);
        let inner = inner.strip_suffix('"').unwrap_or(inner);
        inner.replace("\"\"", "\"")
    } else {
        raw.to_owned()
    }
}

fn delimiter_of(text: &str, value: u8) -> u8 {
    if value == 0 {
        detect_delimiter(text)
    } else {
        value
    }
}

/// Payload: `[u32 total rows][u32 max columns][u8 delimiter][u32 rows]`, then
/// per row `[u32 cells]` and per cell `[u32 length][UTF-8]`.
pub fn csv_window(text: &str, arg: &[u8]) -> Option<Vec<u8>> {
    let delimiter = delimiter_of(text, *arg.first()?);
    let first = u32::from_le_bytes(arg.get(1..5)?.try_into().ok()?) as usize;
    let count = (u32::from_le_bytes(arg.get(5..9)?.try_into().ok()?) as usize).min(MAX_CSV_ROWS);
    let all = rows(text, delimiter);
    let columns = all.iter().map(|r| r.cells.len()).max().unwrap_or(0);
    let window = all.get(first.min(all.len())..(first.saturating_add(count)).min(all.len()))?;
    let mut out = status(STATUS_OK);
    push(&mut out, all.len());
    push(&mut out, columns);
    out.push(delimiter);
    push(&mut out, window.len());
    for row in window {
        push(&mut out, row.cells.len());
        for cell in &row.cells {
            let value = cell_value(text, cell);
            push(&mut out, value.len());
            out.extend_from_slice(value.as_bytes());
            if out.len() > MAX_OUTPUT_BYTES {
                return Some(status(STATUS_LIMIT));
            }
        }
    }
    Some(out)
}

fn quote_cell(value: &str, delimiter: u8) -> String {
    let needs = value
        .bytes()
        .any(|c| c == delimiter || c == b'"' || c == b'\n' || c == b'\r');
    if needs {
        format!("\"{}\"", value.replace('"', "\"\""))
    } else {
        value.to_owned()
    }
}

/// Replaces one cell and returns `[status][new text]`. Only the bytes of that
/// cell change; missing cells in the row are added as empty ones and a row
/// equal to the row count appends a new line with the file's line ending.
pub fn csv_set(text: &str, arg: &[u8]) -> Option<Vec<u8>> {
    let delimiter = delimiter_of(text, *arg.first()?);
    let row = u32::from_le_bytes(arg.get(1..5)?.try_into().ok()?) as usize;
    let column = u32::from_le_bytes(arg.get(5..9)?.try_into().ok()?) as usize;
    let value = std::str::from_utf8(arg.get(9..)?).ok()?;
    if column >= 4096 {
        return Some(status(STATUS_OUT_OF_RANGE));
    }
    let all = rows(text, delimiter);
    let separator = char::from(delimiter).to_string();
    let quoted = quote_cell(value, delimiter);
    let mut result = String::with_capacity(text.len() + quoted.len() + column);
    if let Some(target) = all.get(row) {
        if let Some(cell) = target.cells.get(column) {
            result.push_str(&text[..cell.start]);
            result.push_str(&quoted);
            result.push_str(&text[cell.end..]);
        } else {
            let missing = column - target.cells.len();
            result.push_str(&text[..target.end]);
            for _ in 0..=missing {
                result.push_str(&separator);
            }
            result.push_str(&quoted);
            result.push_str(&text[target.end..]);
        }
    } else if row == all.len() {
        let ending = if text.contains("\r\n") { "\r\n" } else { "\n" };
        result.push_str(text);
        if !text.is_empty() && !text.ends_with('\n') && !text.ends_with('\r') {
            result.push_str(ending);
        }
        for _ in 0..column {
            result.push_str(&separator);
        }
        result.push_str(&quoted);
        if text.ends_with('\n') || text.ends_with('\r') {
            result.push_str(ending);
        }
    } else {
        return Some(status(STATUS_OUT_OF_RANGE));
    }
    if result.len() > MAX_OUTPUT_BYTES {
        return Some(status(STATUS_LIMIT));
    }
    let mut out = status(STATUS_OK);
    out.extend_from_slice(result.as_bytes());
    Some(out)
}

// ---------------------------------------------------------------- encodings

/// Stable identifiers for the encodings beyond the single-byte trio of
/// `encoding.rs` (ids 1–3, also accepted here).
pub fn encoding(id: u8) -> Option<&'static Encoding> {
    use encoding_rs::*;
    Some(match id {
        10 => SHIFT_JIS,
        11 => EUC_JP,
        12 => ISO_2022_JP,
        13 => GBK,
        14 => GB18030,
        15 => BIG5,
        16 => EUC_KR,
        17 => KOI8_R,
        18 => KOI8_U,
        19 => WINDOWS_1251,
        20 => WINDOWS_1250,
        21 => WINDOWS_1253,
        22 => WINDOWS_1254,
        23 => WINDOWS_1255,
        24 => WINDOWS_1256,
        25 => WINDOWS_1257,
        26 => WINDOWS_1258,
        27 => WINDOWS_874,
        28 => ISO_8859_2,
        29 => ISO_8859_5,
        30 => ISO_8859_7,
        31 => IBM866,
        32 => MACINTOSH,
        _ => return None,
    })
}

fn allowed(text: &str) -> bool {
    text.chars().all(|c| {
        matches!(c, '\t' | '\n' | '\x0c' | '\r')
            || !matches!(u32::from(c), 0x00..=0x1f | 0x7f..=0x9f)
    })
}

/// Payload: `[u8 exact][UTF-8]`. `exact` is 1 when encoding the decoded text
/// gives back the same bytes; otherwise saving would change the file and the
/// editor opens it read-only.
pub fn decode(bytes: &[u8], id: u8) -> Option<Vec<u8>> {
    if bytes.len() > MAX_LEGACY_BYTES {
        return Some(status(STATUS_LIMIT));
    }
    let text = if let Some(legacy) = crate::encoding::Legacy::from_id(u32::from(id)) {
        match legacy.decode(bytes) {
            Some(text) => text,
            None => return Some(status(STATUS_UNMAPPABLE)),
        }
    } else {
        let encoding = encoding(id)?;
        match encoding.decode_without_bom_handling_and_without_replacement(bytes) {
            Some(text) if allowed(&text) => text.into_owned(),
            _ => return Some(status(STATUS_UNMAPPABLE)),
        }
    };
    let exact = encode_bytes(&text, id).is_some_and(|again| again == bytes);
    let mut out = status(STATUS_OK);
    out.push(u8::from(exact));
    out.extend_from_slice(text.as_bytes());
    Some(out)
}

fn encode_bytes(text: &str, id: u8) -> Option<Vec<u8>> {
    if let Some(legacy) = crate::encoding::Legacy::from_id(u32::from(id)) {
        return legacy.encode(text);
    }
    let encoding = encoding(id)?;
    if !allowed(text) {
        return None;
    }
    let (bytes, used, errors) = encoding.encode(text);
    (!errors && used == encoding && bytes.len() <= MAX_LEGACY_BYTES).then(|| bytes.into_owned())
}

/// Payload: the encoded bytes. Unrepresentable characters fail the whole call
/// with `STATUS_UNMAPPABLE`, so nothing is replaced silently.
pub fn encode(text: &str, id: u8) -> Option<Vec<u8>> {
    if crate::encoding::Legacy::from_id(u32::from(id)).is_none() {
        encoding(id)?;
    }
    Some(match encode_bytes(text, id) {
        Some(bytes) => {
            let mut out = status(STATUS_OK);
            out.extend_from_slice(&bytes);
            out
        }
        None => status(STATUS_UNMAPPABLE),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn read(out: &[u8], at: &mut usize) -> usize {
        let value = u32::from_le_bytes(out[*at..*at + 4].try_into().unwrap()) as usize;
        *at += 4;
        value
    }

    fn tokens(text: &str, lang: u8, start: u32, end: u32) -> Vec<(usize, usize, u8)> {
        let mut arg = vec![lang];
        arg.extend_from_slice(&start.to_le_bytes());
        arg.extend_from_slice(&end.to_le_bytes());
        let out = highlight(text, &arg).unwrap();
        assert_eq!(out[0], STATUS_OK);
        let mut at = 1;
        let count = read(&out, &mut at);
        (0..count)
            .map(|_| {
                let s = read(&out, &mut at);
                let e = read(&out, &mut at);
                let k = out[at];
                at += 1;
                (s, e, k)
            })
            .collect()
    }

    #[test]
    fn highlights_json_keys_values_and_utf16_offsets() {
        let text = "{\"ç😀\": 12, \"b\": true}";
        let found = tokens(text, LANG_JSON, 0, u32::MAX);
        assert!(found.contains(&(1, 6, KIND_KEY)), "{found:?}");
        assert!(found.contains(&(8, 10, KIND_NUMBER)));
        assert!(found.iter().any(|&(_, _, k)| k == KIND_KEYWORD));
    }

    #[test]
    fn highlight_window_keeps_block_comment_state() {
        let text = "a /* um\ndois\ntres */ if x";
        let found = tokens(text, LANG_CODE, 10, 30);
        assert_eq!(found[0].2, KIND_COMMENT);
        assert!(
            found
                .iter()
                .any(|&(s, e, k)| k == KIND_KEYWORD && &text[s..e] == "if")
        );
        let python = tokens("def f():\n    # nota\n    return 1", LANG_HASH, 0, 99);
        assert!(python.iter().any(|&(_, _, k)| k == KIND_COMMENT));
        assert_eq!(python[0], (0, 3, KIND_KEYWORD));
    }

    #[test]
    fn highlights_markup_config_subtitles_markdown_and_csv() {
        assert!(
            tokens("<a href=\"x\">t</a><!-- c -->", LANG_MARKUP, 0, 99)
                .iter()
                .any(|&(_, _, k)| k == KIND_COMMENT)
        );
        assert!(tokens("[s]\nkey = 1\n# n", LANG_CONFIG, 0, 99).contains(&(4, 7, KIND_KEY)));
        assert!(
            tokens("1\n00:00:01,000 --> 00:00:02,000\nOi", LANG_SUBTITLE, 0, 99)
                .contains(&(2, 31, KIND_TIME))
        );
        assert!(
            tokens("# Título\n- item `x`", LANG_MARKDOWN, 0, 99)
                .iter()
                .any(|&(_, _, k)| k == KIND_STRING)
        );
        assert!(tokens("a;\"b;c\";3\n", LANG_CSV, 0, 99).contains(&(2, 7, KIND_STRING)));
        assert!(highlight("x", &[99, 0, 0, 0, 0, 1, 0, 0, 0]).is_none());
    }

    type Parsed = Vec<(u8, u8, Vec<(u8, String)>)>;

    fn blocks(text: &str) -> Parsed {
        let out = markdown(text);
        assert_eq!(out[0], STATUS_OK);
        let mut at = 1;
        let count = read(&out, &mut at);
        (0..count)
            .map(|_| {
                let kind = out[at];
                let level = out[at + 1];
                at += 2;
                let runs = read(&out, &mut at);
                let runs = (0..runs)
                    .map(|_| {
                        let style = out[at];
                        at += 1;
                        let length = read(&out, &mut at);
                        let text = String::from_utf8(out[at..at + length].to_vec()).unwrap();
                        at += length;
                        (style, text)
                    })
                    .collect();
                (kind, level, runs)
            })
            .collect()
    }

    #[test]
    fn markdown_becomes_inert_structured_blocks() {
        let found = blocks(
            "# Título\n\nTexto **forte** e [link](https://x.y).\n\n<script>alert(1)</script>\n\n![foto](http://h/i.png)\n\n- [x] feito\n\n> citação\n\n```js\nlet a\n```\n\n---\n\n| A | B |\n|---|---|\n| 1 | 2 |\n",
        );
        assert_eq!((found[0].0, found[0].1), (BLOCK_HEADING, 1));
        let paragraph = &found[1].2;
        assert!(paragraph.contains(&(STYLE_BOLD, "forte".into())));
        assert!(paragraph.contains(&(STYLE_LINK, "link".into())));
        assert!(paragraph.contains(&(STYLE_URL, " <https://x.y>".into())));
        assert!(
            found
                .iter()
                .any(|b| b.2.iter().any(|r| r.1.contains("<script>")))
        );
        assert!(
            found
                .iter()
                .any(|b| b.2.iter().any(|r| r.1 == "[imagem: foto]"))
        );
        assert!(
            found
                .iter()
                .any(|b| b.0 == BLOCK_ITEM && b.2[0].1 == "[x] feito")
        );
        assert!(found.iter().any(|b| b.0 == BLOCK_QUOTE && b.1 == 1));
        assert!(
            found
                .iter()
                .any(|b| b.0 == BLOCK_CODE && b.2[1].0 & STYLE_CODE != 0)
        );
        assert!(found.iter().any(|b| b.0 == BLOCK_RULE));
        let rows: Vec<_> = found.iter().filter(|b| b.0 == BLOCK_ROW).collect();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].1, 1);
        assert_eq!(
            rows[1].2.iter().filter(|r| r.0 & STYLE_CELL != 0).count(),
            2
        );
    }

    #[test]
    fn csv_reads_windows_with_quotes_and_multiline_cells() {
        let text = "nome;obs\r\n\"Ana\";\"diz \"\"oi\"\"\r\nfim\"\r\nBia;2\r\n";
        assert_eq!(detect_delimiter(text), b';');
        let mut arg = vec![0];
        arg.extend_from_slice(&1u32.to_le_bytes());
        arg.extend_from_slice(&5u32.to_le_bytes());
        let out = csv_window(text, &arg).unwrap();
        let mut at = 1;
        assert_eq!(read(&out, &mut at), 3);
        assert_eq!(read(&out, &mut at), 2);
        assert_eq!(out[at], b';');
        at += 1;
        assert_eq!(read(&out, &mut at), 2);
        assert_eq!(read(&out, &mut at), 2);
        let length = read(&out, &mut at);
        assert_eq!(&out[at..at + length], b"Ana");
        at += length;
        let length = read(&out, &mut at);
        assert_eq!(
            std::str::from_utf8(&out[at..at + length]).unwrap(),
            "diz \"oi\"\r\nfim"
        );
    }

    fn set(text: &str, row: u32, column: u32, value: &str) -> Vec<u8> {
        let mut arg = vec![0];
        arg.extend_from_slice(&row.to_le_bytes());
        arg.extend_from_slice(&column.to_le_bytes());
        arg.extend_from_slice(value.as_bytes());
        csv_set(text, &arg).unwrap()
    }

    #[test]
    fn csv_edits_touch_only_one_cell() {
        let text = "a,b\r\n1,2\r\n";
        assert_eq!(&set(text, 1, 1, "x,y")[1..], b"a,b\r\n1,\"x,y\"\r\n");
        assert_eq!(&set(text, 0, 3, "z")[1..], b"a,b,,z\r\n1,2\r\n");
        assert_eq!(&set(text, 2, 1, "n")[1..], b"a,b\r\n1,2\r\n,n\r\n");
        assert_eq!(&set("a,b", 1, 0, "c")[1..], b"a,b\nc");
        assert_eq!(set(text, 9, 0, "x"), vec![STATUS_OUT_OF_RANGE]);
    }

    #[test]
    fn multibyte_encodings_round_trip_or_refuse() {
        let japanese = "日本語のテキスト\r\n";
        let shift = encode(japanese, 10).unwrap();
        assert_eq!(shift[0], STATUS_OK);
        let decoded = decode(&shift[1..], 10).unwrap();
        assert_eq!(decoded[..2], [STATUS_OK, 1]);
        assert_eq!(std::str::from_utf8(&decoded[2..]).unwrap(), japanese);
        for id in [11u8, 13, 14, 15, 16] {
            let text = if id == 16 {
                "한국어"
            } else if id == 15 {
                "繁體中文"
            } else {
                "中文字"
            };
            let text = if id == 11 { "日本語" } else { text };
            let bytes = encode(text, id).unwrap();
            assert_eq!(bytes[0], STATUS_OK, "{id}");
            assert_eq!(
                decode(&bytes[1..], id).unwrap()[..2],
                [STATUS_OK, 1],
                "{id}"
            );
        }
        let russian = encode("Привет", 19).unwrap();
        assert_eq!(
            &decode(&russian[1..], 19).unwrap()[2..],
            "Привет".as_bytes()
        );
        assert_eq!(encode("😀", 10).unwrap(), vec![STATUS_UNMAPPABLE]);
        assert_eq!(decode(&[0x82], 10).unwrap(), vec![STATUS_UNMAPPABLE]);
        assert_eq!(decode(b"a\x01b", 19).unwrap(), vec![STATUS_UNMAPPABLE]);
        assert_eq!(decode(&[0xe9], 1).unwrap(), [STATUS_OK, 1, 0xc3, 0xa9]);
        assert!(decode(b"x", 99).is_none());
    }
}
