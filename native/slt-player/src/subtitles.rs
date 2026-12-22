//! Subtitle reader and writer shared by the Player clients.
//!
//! `parse` reads SRT, WebVTT, ASS/SSA and TTML (bytes in UTF-8, UTF-16 with BOM
//! or a legacy encoding chosen by the user) and returns cues with times in
//! microseconds. `write` serialises cues back to SRT, WebVTT or ASS. Nothing in
//! a subtitle file is executed or fetched: ASS override tags and drawings are
//! dropped, TTML is parsed without DTDs and markup is reduced to plain text.

use crate::text_tools::{STATUS_LIMIT, STATUS_OK, push, status};

pub const OP_SUB_PARSE: u32 = 15;
pub const OP_SUB_WRITE: u32 = 16;

pub const FORMAT_SRT: u8 = 1;
pub const FORMAT_VTT: u8 = 2;
pub const FORMAT_ASS: u8 = 3;
pub const FORMAT_TTML: u8 = 4;

/// The bytes are not valid in the chosen encoding, or nothing in them is a cue.
pub const STATUS_INVALID: u8 = 6;
/// A cue cannot be written in the requested format without changing it.
pub const STATUS_UNREPRESENTABLE: u8 = 4;

pub const MAX_SUBTITLE_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_CUES: usize = 12_000;
pub const MAX_CUE_CHARS: usize = 16_384;
/// Last representable instant, just under 1000 hours.
pub const MAX_TIME_US: u64 = 3_600_000_000_000 - 1000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cue {
    pub start: u64,
    pub end: u64,
    pub text: String,
}

// ------------------------------------------------------------------ entry points

/// `[status][u8 format][u32 n]` and `n × ([u64 start][u64 end][u32 len][UTF-8])`.
pub fn parse_op(bytes: &[u8], arg: &[u8]) -> Vec<u8> {
    if bytes.len() > MAX_SUBTITLE_BYTES {
        return status(STATUS_LIMIT);
    }
    let Some(text) = decode(bytes, arg.first().copied().unwrap_or(0)) else {
        return status(STATUS_INVALID);
    };
    match parse(&text) {
        Err(code) => status(code),
        Ok((format, cues)) => {
            let mut out = status(STATUS_OK);
            out.push(format);
            push(&mut out, cues.len());
            for cue in &cues {
                out.extend_from_slice(&cue.start.to_le_bytes());
                out.extend_from_slice(&cue.end.to_le_bytes());
                push(&mut out, cue.text.len());
                out.extend_from_slice(cue.text.as_bytes());
            }
            out
        }
    }
}

/// Input: the cue list in the layout `parse_op` returns, without status and
/// format (`[u32 n]` and the cues). Output: `[status][UTF-8 text]`.
pub fn write_op(blob: &[u8], arg: &[u8]) -> Option<Vec<u8>> {
    let format = *arg.first()?;
    let cues = read_cues(blob)?;
    Some(match write(&cues, format) {
        Ok(text) => {
            let mut out = status(STATUS_OK);
            out.extend_from_slice(text.as_bytes());
            out
        }
        Err(code) => status(code),
    })
}

fn read_cues(blob: &[u8]) -> Option<Vec<Cue>> {
    let mut at = 0usize;
    let mut take = |count: usize| -> Option<&[u8]> {
        let part = blob.get(at..at.checked_add(count)?)?;
        at += count;
        Some(part)
    };
    let n = u32::from_le_bytes(take(4)?.try_into().ok()?) as usize;
    if n > MAX_CUES {
        return None;
    }
    let mut cues = Vec::with_capacity(n);
    for _ in 0..n {
        let start = u64::from_le_bytes(take(8)?.try_into().ok()?);
        let end = u64::from_le_bytes(take(8)?.try_into().ok()?);
        let len = u32::from_le_bytes(take(4)?.try_into().ok()?) as usize;
        let text = std::str::from_utf8(take(len)?).ok()?.to_owned();
        cues.push(Cue { start, end, text });
    }
    Some(cues)
}

// --------------------------------------------------------------------- decoding

fn decode(bytes: &[u8], encoding: u8) -> Option<String> {
    let text = if let Some(rest) = bytes.strip_prefix(b"\xEF\xBB\xBF") {
        String::from_utf8(rest.to_vec()).ok()?
    } else if let Some(rest) = bytes.strip_prefix(b"\xFF\xFE") {
        utf16(rest, false)?
    } else if let Some(rest) = bytes.strip_prefix(b"\xFE\xFF") {
        utf16(rest, true)?
    } else if encoding == 0 {
        String::from_utf8(bytes.to_vec()).ok()?
    } else if let Some(legacy) = crate::encoding::Legacy::from_id(u32::from(encoding)) {
        legacy.decode(bytes)?
    } else {
        crate::text_formats::encoding(encoding)?
            .decode_without_bom_handling_and_without_replacement(bytes)?
            .into_owned()
    };
    Some(text.replace("\r\n", "\n").replace('\r', "\n"))
}

fn utf16(bytes: &[u8], big_endian: bool) -> Option<String> {
    let (pairs, rest) = bytes.as_chunks::<2>();
    if !rest.is_empty() {
        return None;
    }
    let units = pairs.iter().map(|&pair| {
        if big_endian {
            u16::from_be_bytes(pair)
        } else {
            u16::from_le_bytes(pair)
        }
    });
    char::decode_utf16(units)
        .collect::<Result<String, _>>()
        .ok()
}

// ---------------------------------------------------------------------- parsing

/// Detects the format and reads the cues, sorted by start. Cues without text or
/// with an end not after the start are skipped.
pub fn parse(text: &str) -> Result<(u8, Vec<Cue>), u8> {
    let head = text.trim_start_matches(['\u{feff}', ' ', '\t', '\n']);
    let lower: String = head
        .chars()
        .take(4096)
        .collect::<String>()
        .to_ascii_lowercase();
    let (format, mut cues) = if head.starts_with("WEBVTT") {
        (FORMAT_VTT, timed_blocks(text)?)
    } else if lower.contains("[script info]")
        || lower.contains("[events]")
        || lower.contains("[v4+ styles]")
        || lower.contains("[v4 styles]")
    {
        (FORMAT_ASS, ass(text)?)
    } else if head.starts_with('<') && lower.contains("<tt") {
        (FORMAT_TTML, ttml(text)?)
    } else {
        (FORMAT_SRT, timed_blocks(text)?)
    };
    if cues.is_empty() {
        return Err(STATUS_INVALID);
    }
    cues.sort_by_key(|cue| cue.start);
    Ok((format, cues))
}

fn accept(cues: &mut Vec<Cue>, start: u64, end: u64, text: String) -> Result<(), u8> {
    let text = text.trim().to_owned();
    if end <= start || end > MAX_TIME_US || text.is_empty() {
        return Ok(());
    }
    if text.chars().count() > MAX_CUE_CHARS || cues.len() >= MAX_CUES {
        return Err(STATUS_LIMIT);
    }
    cues.push(Cue { start, end, text });
    Ok(())
}

/// `[h:]mm:ss[,.]fff` with up to four digits of hours.
fn clock(value: &str) -> Option<u64> {
    let (whole, fraction) = value.split_once([',', '.'])?;
    if fraction.len() != 3 || !fraction.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let parts: Vec<&str> = whole.split(':').collect();
    let (hours, minutes, seconds) = match parts.as_slice() {
        [m, s] => ("0", *m, *s),
        [h, m, s] if (1..=4).contains(&h.len()) => (*h, *m, *s),
        _ => return None,
    };
    if minutes.len() != 2 || seconds.len() != 2 {
        return None;
    }
    let number = |part: &str| {
        part.bytes()
            .all(|b| b.is_ascii_digit())
            .then(|| part.parse::<u64>().ok())
            .flatten()
    };
    let (h, m, s, ms) = (
        number(hours)?,
        number(minutes)?,
        number(seconds)?,
        number(fraction)?,
    );
    if m > 59 || s > 59 {
        return None;
    }
    Some((((h * 60 + m) * 60 + s) * 1000 + ms) * 1000)
}

/// SRT and WebVTT: blocks separated by blank lines, the timing in one of the
/// first two lines and the text after it.
fn timed_blocks(text: &str) -> Result<Vec<Cue>, u8> {
    fn flush(block: &mut Vec<&str>, cues: &mut Vec<Cue>) -> Result<(), u8> {
        let lines = std::mem::take(block);
        let Some(first) = lines.first() else {
            return Ok(());
        };
        if ["WEBVTT", "NOTE", "STYLE", "REGION"].iter().any(|word| {
            first
                .strip_prefix(word)
                .is_some_and(|rest| rest.is_empty() || rest.starts_with([' ', '\t']))
        }) {
            return Ok(());
        }
        let Some(index) = lines.iter().take(2).position(|line| line.contains("-->")) else {
            return Ok(());
        };
        let (left, right) = lines[index].split_once("-->").unwrap_or_default();
        let (Some(start), Some(end)) = (
            left.split_whitespace().last().and_then(clock),
            right.split_whitespace().next().and_then(clock),
        ) else {
            return Ok(());
        };
        accept(cues, start, end, lines[index + 1..].join("\n"))
    }
    let mut cues = Vec::new();
    let mut block: Vec<&str> = Vec::new();
    for line in text.split('\n') {
        if line.trim().is_empty() {
            flush(&mut block, &mut cues)?;
        } else {
            block.push(line);
        }
    }
    flush(&mut block, &mut cues)?;
    Ok(cues)
}

/// `h:mm:ss.cc` (centiseconds); milliseconds are accepted too.
fn ass_time(value: &str) -> Option<u64> {
    let value = value.trim();
    let (whole, fraction) = value.split_once('.')?;
    let mut parts = whole.split(':');
    let (h, m, s) = (parts.next()?, parts.next()?, parts.next()?);
    if parts.next().is_some()
        || !(1..=4).contains(&h.len())
        || m.len() != 2
        || s.len() != 2
        || !(2..=3).contains(&fraction.len())
    {
        return None;
    }
    let digits = |part: &str| {
        part.bytes()
            .all(|b| b.is_ascii_digit())
            .then(|| part.parse::<u64>().ok())
            .flatten()
    };
    let (h, m, s, f) = (digits(h)?, digits(m)?, digits(s)?, digits(fraction)?);
    if m > 59 || s > 59 {
        return None;
    }
    let ms = if fraction.len() == 2 { f * 10 } else { f };
    Some((((h * 60 + m) * 60 + s) * 1000 + ms) * 1000)
}

/// Text of an ASS dialogue: override blocks and drawings removed, `\N` and `\n`
/// as line breaks and `\h` as a non-breaking space.
fn ass_text(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut drawing = false;
    let mut rest = raw;
    while !rest.is_empty() {
        if let Some((after, close)) = rest
            .strip_prefix('{')
            .and_then(|after| Some((after, after.find('}')?)))
        {
            let tags = &after[..close];
            if let Some(level) = tags
                .split('\\')
                .filter_map(|tag| tag.strip_prefix('p'))
                .find(|v| !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()))
            {
                drawing = level != "0";
            }
            rest = &after[close + 1..];
            continue;
        }
        let mut chars = rest.chars();
        let c = chars.next().unwrap_or_default();
        if c == '\\' {
            match chars.next() {
                Some('N') | Some('n') => {
                    if !drawing {
                        out.push('\n')
                    }
                    rest = &rest[2..];
                    continue;
                }
                Some('h') => {
                    if !drawing {
                        out.push('\u{a0}')
                    }
                    rest = &rest[2..];
                    continue;
                }
                _ => {}
            }
        }
        if !drawing {
            out.push(c);
        }
        rest = &rest[c.len_utf8()..];
    }
    out.lines()
        .map(str::trim_end)
        .collect::<Vec<_>>()
        .join("\n")
}

fn ass(text: &str) -> Result<Vec<Cue>, u8> {
    let mut cues = Vec::new();
    let mut in_events = false;
    let mut fields: Vec<String> = Vec::new();
    for line in text.split('\n') {
        let line = line.trim_start();
        if line.starts_with('[') {
            in_events = line.trim_end().eq_ignore_ascii_case("[events]");
            continue;
        }
        if !in_events {
            continue;
        }
        let Some((kind, value)) = line.split_once(':') else {
            continue;
        };
        if kind.eq_ignore_ascii_case("format") {
            fields = value
                .split(',')
                .map(|field| field.trim().to_ascii_lowercase())
                .collect();
        } else if kind.eq_ignore_ascii_case("dialogue") {
            if fields.is_empty() {
                fields = [
                    "layer", "start", "end", "style", "name", "marginl", "marginr", "marginv",
                    "effect", "text",
                ]
                .map(String::from)
                .to_vec();
            }
            let values: Vec<&str> = value.trim_start().splitn(fields.len(), ',').collect();
            if values.len() != fields.len() {
                continue;
            }
            let get = |name: &str| {
                fields
                    .iter()
                    .position(|field| field == name)
                    .map(|i| values[i])
            };
            let (Some(start), Some(end), Some(body)) = (
                get("start").and_then(ass_time),
                get("end").and_then(ass_time),
                get("text"),
            ) else {
                continue;
            };
            accept(&mut cues, start, end, ass_text(body))?;
        }
    }
    Ok(cues)
}

// ------------------------------------------------------------------------- TTML

struct Rates {
    frame: f64,
    tick: f64,
}

fn ttml_time(value: &str, rates: &Rates) -> Option<f64> {
    let value = value.trim();
    if value.contains(':') {
        let parts: Vec<&str> = value.split(':').collect();
        let number = |part: &str| {
            part.parse::<f64>()
                .ok()
                .filter(|v| v.is_finite() && *v >= 0.0)
        };
        let seconds = match parts.as_slice() {
            [h, m, s] => number(h)? * 3600.0 + number(m)? * 60.0 + number(s)?,
            [h, m, s, f] => {
                number(h)? * 3600.0 + number(m)? * 60.0 + number(s)? + number(f)? / rates.frame
            }
            _ => return None,
        };
        return Some(seconds);
    }
    let split = value.find(|c: char| c.is_ascii_alphabetic())?;
    let (number, unit) = value.split_at(split);
    let number = number
        .parse::<f64>()
        .ok()
        .filter(|v| v.is_finite() && *v >= 0.0)?;
    Some(match unit {
        "h" => number * 3600.0,
        "m" => number * 60.0,
        "s" => number,
        "ms" => number / 1000.0,
        "f" => number / rates.frame,
        "t" => number / rates.tick,
        _ => return None,
    })
}

fn ttml_text(node: roxmltree::Node, out: &mut String) {
    for child in node.children() {
        if child.is_text() {
            let mut last_space = out.ends_with([' ', '\n']) || out.is_empty();
            for c in child.text().unwrap_or_default().chars() {
                if c.is_whitespace() {
                    if !last_space {
                        out.push(' ');
                    }
                    last_space = true;
                } else {
                    out.push(c);
                    last_space = false;
                }
            }
        } else if child.is_element() {
            if child.tag_name().name() == "br" {
                while out.ends_with(' ') {
                    out.pop();
                }
                out.push('\n');
            } else {
                ttml_text(child, out);
            }
        }
    }
}

fn ttml(text: &str) -> Result<Vec<Cue>, u8> {
    const PARAMETER: &str = "http://www.w3.org/ns/ttml#parameter";
    let options = roxmltree::ParsingOptions {
        allow_dtd: false,
        nodes_limit: 2_000_000,
        ..Default::default()
    };
    let document =
        roxmltree::Document::parse_with_options(text, options).map_err(|_| STATUS_INVALID)?;
    let root = document.root_element();
    if root.tag_name().name() != "tt" {
        return Err(STATUS_INVALID);
    }
    let attribute = |name: &str| {
        root.attribute((PARAMETER, name))
            .and_then(|v| v.trim().parse::<f64>().ok())
    };
    let frame = attribute("frameRate")
        .filter(|v| *v > 0.0 && *v <= 1000.0)
        .unwrap_or(30.0)
        * root
            .attribute((PARAMETER, "frameRateMultiplier"))
            .and_then(|v| v.split_once(' '))
            .and_then(|(a, b)| Some(a.parse::<f64>().ok()? / b.parse::<f64>().ok()?))
            .filter(|v| v.is_finite() && *v > 0.0)
            .unwrap_or(1.0);
    let tick = attribute("tickRate")
        .filter(|v| *v > 0.0)
        .unwrap_or(frame.max(1.0));
    let rates = Rates { frame, tick };
    let mut cues = Vec::new();
    // Each element's begin is relative to its parent's; `end` falls back to the parent's end.
    let mut stack = vec![(root, 0.0_f64, f64::INFINITY)];
    while let Some((node, parent_begin, parent_end)) = stack.pop() {
        for child in node
            .children()
            .filter(roxmltree::Node::is_element)
            .collect::<Vec<_>>()
            .into_iter()
            .rev()
        {
            let begin = child
                .attribute("begin")
                .and_then(|v| ttml_time(v, &rates))
                .unwrap_or(0.0)
                + parent_begin;
            let end = match (child.attribute("end"), child.attribute("dur")) {
                (Some(end), _) => ttml_time(end, &rates).map(|v| v + parent_begin),
                (None, Some(dur)) => ttml_time(dur, &rates).map(|v| v + begin),
                _ => None,
            }
            .unwrap_or(parent_end)
            .min(parent_end);
            if child.tag_name().name() == "p" {
                if end.is_finite() {
                    let mut body = String::new();
                    ttml_text(child, &mut body);
                    let body = body.lines().map(str::trim).collect::<Vec<_>>().join("\n");
                    let micros = |seconds: f64| {
                        (seconds * 1_000_000.0)
                            .round()
                            .clamp(0.0, MAX_TIME_US as f64 + 1.0) as u64
                    };
                    accept(&mut cues, micros(begin), micros(end), body)?;
                }
            } else {
                stack.push((child, begin, end));
            }
        }
    }
    Ok(cues)
}

// ---------------------------------------------------------------------- writing

fn stamp(micros: u64, separator: char) -> String {
    let ms = micros.div_ceil(1000).min(MAX_TIME_US / 1000);
    format!(
        "{:02}:{:02}:{:02}{separator}{:03}",
        ms / 3_600_000,
        ms / 60_000 % 60,
        ms / 1000 % 60,
        ms % 1000
    )
}

/// Writes the cues in start order. SRT and WebVTT keep milliseconds; ASS keeps
/// centiseconds, and text with `{`/`}` is refused because ASS would read it as
/// override tags.
pub fn write(cues: &[Cue], format: u8) -> Result<String, u8> {
    if cues.len() > MAX_CUES {
        return Err(STATUS_LIMIT);
    }
    let mut sorted: Vec<&Cue> = cues.iter().collect();
    sorted.sort_by_key(|cue| cue.start);
    for cue in &sorted {
        let blank = cue.text.split('\n').any(|line| line.trim().is_empty());
        if cue.end <= cue.start
            || cue.end > MAX_TIME_US
            || cue.text.trim().is_empty()
            || blank
            || cue.text.contains('\r')
        {
            return Err(STATUS_UNREPRESENTABLE);
        }
    }
    let mut out = String::new();
    match format {
        FORMAT_SRT => {
            for (index, cue) in sorted.iter().enumerate() {
                out.push_str(&format!(
                    "{}\n{} --> {}\n{}\n\n",
                    index + 1,
                    stamp(cue.start, ','),
                    stamp(cue.end.max(cue.start + 1000), ','),
                    cue.text
                ));
            }
        }
        FORMAT_VTT => {
            out.push_str("WEBVTT\n\n");
            for cue in &sorted {
                let text = cue.text.replace("-->", "--&gt;");
                out.push_str(&format!(
                    "{} --> {}\n{}\n\n",
                    stamp(cue.start, '.'),
                    stamp(cue.end.max(cue.start + 1000), '.'),
                    text
                ));
            }
        }
        FORMAT_ASS => {
            out.push_str("[Script Info]\nScriptType: v4.00+\nPlayResX: 1920\nPlayResY: 1080\nWrapStyle: 0\n\n");
            out.push_str("[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n");
            out.push_str("Style: Default,Arial,64,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,3,1,2,60,60,50,1\n\n");
            out.push_str("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
            let centi = |micros: u64, up: bool| {
                let cs = if up {
                    micros.div_ceil(10_000)
                } else {
                    micros / 10_000
                };
                format!(
                    "{}:{:02}:{:02}.{:02}",
                    cs / 360_000,
                    cs / 6000 % 60,
                    cs / 100 % 60,
                    cs % 100
                )
            };
            for cue in &sorted {
                if cue.text.contains(['{', '}'])
                    || cue.text.contains("\\N")
                    || cue.text.contains("\\n")
                    || cue.text.contains("\\h")
                {
                    return Err(STATUS_UNREPRESENTABLE);
                }
                let end = cue.end.max(cue.start + 10_000);
                out.push_str(&format!(
                    "Dialogue: 0,{},{},Default,,0,0,0,,{}\n",
                    centi(cue.start, false),
                    centi(end, true),
                    cue.text.replace('\n', "\\N")
                ));
            }
        }
        _ => return Err(STATUS_INVALID),
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cue(start: u64, end: u64, text: &str) -> Cue {
        Cue {
            start,
            end,
            text: text.into(),
        }
    }

    #[test]
    fn reads_srt_and_vtt() {
        let (format, cues) = parse("1\n00:00:01,000 --> 00:00:02,500\nOlá\nmundo\n\n2\n00:00:03,000 --> 00:00:02,000\nignorado\n").unwrap();
        assert_eq!(format, FORMAT_SRT);
        assert_eq!(cues, vec![cue(1_000_000, 2_500_000, "Olá\nmundo")]);
        let (format, cues) = parse("WEBVTT\n\nNOTE comentário\n\nintro\n01:02.003 --> 01:03.000 align:start\n<v Ana>Oi</v>\n").unwrap();
        assert_eq!(format, FORMAT_VTT);
        assert_eq!(cues, vec![cue(62_003_000, 63_000_000, "<v Ana>Oi</v>")]);
        assert_eq!(parse("sem legendas").unwrap_err(), STATUS_INVALID);
    }

    #[test]
    fn reads_ass_and_ssa_without_tags_or_drawings() {
        let ass = "[Script Info]\nTitle: x\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n\
            Comment: 0,0:00:00.00,0:00:09.00,Default,,0,0,0,,não\n\
            Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,{\\b1}Olá{\\b0}, mundo\\Nlinha 2\n\
            Dialogue: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,{\\p1}m 0 0 l 10 10{\\p0}visível\n";
        let (format, cues) = parse(ass).unwrap();
        assert_eq!(format, FORMAT_ASS);
        assert_eq!(
            cues,
            vec![
                cue(1_500_000, 3_000_000, "Olá, mundo\nlinha 2"),
                cue(4_000_000, 5_000_000, "visível")
            ]
        );
        let ssa = "[Script Info]\n[Events]\nFormat: Marked, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: Marked=0,0:00:01.00,0:00:02.00,*Default,NTP,0000,0000,0000,,a, b\n";
        assert_eq!(
            parse(ssa).unwrap().1,
            vec![cue(1_000_000, 2_000_000, "a, b")]
        );
    }

    #[test]
    fn reads_ttml_with_offsets_frames_and_ticks() {
        let ttml = r#"<?xml version="1.0"?>
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttp="http://www.w3.org/ns/ttml#parameter" ttp:frameRate="25" ttp:tickRate="10000000">
 <body><div begin="10s">
  <p begin="00:00:01.500" end="00:00:03:05">Primeira <span>linha</span><br/>  segunda</p>
  <p begin="20000000t" dur="500ms">ticks</p>
 </div></body></tt>"#;
        let (format, cues) = parse(ttml).unwrap();
        assert_eq!(format, FORMAT_TTML);
        assert_eq!(
            cues,
            vec![
                cue(11_500_000, 13_200_000, "Primeira linha\nsegunda"),
                cue(12_000_000, 12_500_000, "ticks")
            ]
        );
        assert_eq!(
            parse("<!DOCTYPE tt [<!ENTITY a \"b\">]><tt><body/></tt>").unwrap_err(),
            STATUS_INVALID
        );
    }

    #[test]
    fn decodes_boms_and_legacy_encodings() {
        let mut bytes = vec![0xFF, 0xFE];
        for unit in "1\n00:00:01,000 --> 00:00:02,000\nAção\n".encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let out = parse_op(&bytes, &[0]);
        assert_eq!(out[0], STATUS_OK);
        let latin = b"1\r\n00:00:01,000 --> 00:00:02,000\r\nA\xe7\xe3o\r\n";
        assert_eq!(parse_op(latin, &[0])[0], STATUS_INVALID);
        let out = parse_op(latin, &[1]);
        assert_eq!(out[0], STATUS_OK);
        assert!(String::from_utf8_lossy(&out).contains("Ação"));
    }

    #[test]
    fn writes_and_reads_back_the_same_cues() {
        let cues = vec![
            cue(61_001_000, 62_500_000, "Olá --> mundo\nfim"),
            cue(1_000_000, 2_000_000, "um"),
        ];
        let srt = write(&cues, FORMAT_SRT).unwrap();
        assert!(srt.starts_with("1\n00:00:01,000 --> 00:00:02,000\num\n\n2\n00:01:01,001"));
        let mut sorted = cues.clone();
        sorted.sort_by_key(|c| c.start);
        assert_eq!(parse(&srt).unwrap().1, sorted);
        let vtt = write(&cues, FORMAT_VTT).unwrap();
        assert!(vtt.contains("Olá --&gt; mundo"));
        let ass = write(&[cue(1_000_000, 2_000_000, "a\nb")], FORMAT_ASS).unwrap();
        assert_eq!(
            parse(&ass).unwrap().1,
            vec![cue(1_000_000, 2_000_000, "a\nb")]
        );
        assert_eq!(
            write(&[cue(0, 1000, "{x}")], FORMAT_ASS).unwrap_err(),
            STATUS_UNREPRESENTABLE
        );
        let mut blob = Vec::new();
        push(&mut blob, 1);
        blob.extend_from_slice(&1_000_000u64.to_le_bytes());
        blob.extend_from_slice(&2_000_000u64.to_le_bytes());
        push(&mut blob, 2);
        blob.extend_from_slice(b"um");
        assert_eq!(
            write_op(&blob, &[FORMAT_SRT]).unwrap(),
            [
                &[STATUS_OK][..],
                b"1\n00:00:01,000 --> 00:00:02,000\num\n\n"
            ]
            .concat()
        );
    }

    #[test]
    fn mutated_inputs_never_panic() {
        let seeds: [&[u8]; 3] = [
            b"1\n00:00:01,000 --> 00:00:02,000\nx\n",
            b"[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,D,,0,0,0,,{\\p1}x\n",
            b"<tt xmlns:ttp=\"http://www.w3.org/ns/ttml#parameter\"><body><p begin=\"1s\" end=\"2s\">x</p></body></tt>",
        ];
        let mut state = 0x9e37_79b9_u32;
        for seed in seeds {
            for _ in 0..3000 {
                let mut data = seed.to_vec();
                for _ in 0..4 {
                    state ^= state << 13;
                    state ^= state >> 17;
                    state ^= state << 5;
                    let at = state as usize % data.len();
                    data[at] = (state >> 8) as u8;
                }
                let _ = parse_op(&data, &[(state % 3) as u8]);
            }
        }
    }
}
