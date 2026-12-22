//! Local, read-only RTF text extraction. No object, field instruction or picture
//! reaches the caller. The parser keeps a bounded stack and interprets no markup.

const MAX_DEPTH: usize = 128;
const MAX_GROUPS: usize = 65536;

#[derive(Clone, Copy)]
enum CodePage {
    Windows1252,
    Latin1,
    Other,
}

#[derive(Clone, Copy)]
struct Group {
    skipped: bool,
    hidden: bool,
    starred: bool,
    unicode_destination: bool,
    alternatives: u8,
    fallback_width: usize,
    code_page: CodePage,
}

impl Default for Group {
    fn default() -> Self {
        Self {
            skipped: false,
            hidden: false,
            starred: false,
            unicode_destination: false,
            alternatives: 0,
            fallback_width: 1,
            code_page: CodePage::Windows1252,
        }
    }
}

impl Group {
    fn child(&mut self) -> Self {
        let alternative = self.alternatives;
        self.alternatives = alternative.saturating_sub(1);
        Self {
            skipped: self.skipped || alternative == 2,
            unicode_destination: alternative == 1,
            alternatives: 0,
            starred: false,
            ..*self
        }
    }

    fn visible(self) -> bool {
        !self.skipped && !self.hidden && !self.starred
    }
}

pub fn preview(bytes: &[u8], text_limit: usize) -> Option<String> {
    if !bytes.starts_with(br"{\rtf1") || bytes.get(6).is_some_and(u8::is_ascii_digit) {
        return None;
    }
    let mut parser = Parser {
        bytes,
        at: 6,
        stack: vec![Group::default()],
        groups: 1,
        fallback: 0,
        units: Vec::new(),
        limit: text_limit / 2,
        truncated: false,
    };
    parser.run()?;
    if parser.truncated
        && parser
            .units
            .last()
            .is_some_and(|unit| (0xd800..=0xdbff).contains(unit))
    {
        parser.units.pop();
    }
    let mut text = String::from_utf16(&parser.units).ok()?;
    if text.len() > text_limit {
        let mut end = text_limit;
        while !text.is_char_boundary(end) {
            end -= 1;
        }
        text.truncate(end);
    }
    let trimmed = text.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_owned())
}

struct Parser<'a> {
    bytes: &'a [u8],
    at: usize,
    stack: Vec<Group>,
    groups: usize,
    fallback: usize,
    units: Vec<u16>,
    limit: usize,
    truncated: bool,
}

impl Parser<'_> {
    fn next(&mut self) -> Option<u8> {
        let byte = *self.bytes.get(self.at)?;
        self.at += 1;
        Some(byte)
    }

    fn run(&mut self) -> Option<()> {
        loop {
            let byte = self.next()?;
            let group = self.stack.last_mut()?;
            match byte {
                b'{' => {
                    self.groups += 1;
                    if self.groups > MAX_GROUPS || self.stack.len() >= MAX_DEPTH {
                        return None;
                    }
                    let child = self.stack.last_mut()?.child();
                    self.stack.push(child);
                    self.fallback = 0;
                }
                b'}' => {
                    self.stack.pop();
                    self.fallback = 0;
                    if self.stack.is_empty() {
                        return self.bytes[self.at..]
                            .iter()
                            .all(u8::is_ascii_whitespace)
                            .then_some(());
                    }
                }
                b'\\' => self.control()?,
                b'\r' | b'\n' => {}
                _ => {
                    let state = *group;
                    self.raw_byte(byte, state)?;
                }
            }
        }
    }

    fn control(&mut self) -> Option<()> {
        let symbol = self.next()?;
        if !symbol.is_ascii_alphabetic() {
            let state = *self.stack.last()?;
            return match symbol {
                b'\'' => {
                    let high = char::from(self.next()?).to_digit(16)?;
                    let low = char::from(self.next()?).to_digit(16)?;
                    self.raw_byte((high * 16 + low) as u8, state)
                }
                _ if self.skip_fallback() => Some(()),
                b'*' => {
                    self.stack.last_mut()?.starred = true;
                    Some(())
                }
                b'\\' | b'{' | b'}' => self.put(symbol as u16, state),
                b'~' => self.put(0x00a0, state),
                b'_' => self.put(0x2011, state),
                b'\n' | b'\r' => self.put(b'\n' as u16, state),
                _ => Some(()),
            };
        }
        let start = self.at - 1;
        while self.bytes.get(self.at).is_some_and(u8::is_ascii_alphabetic) {
            self.at += 1;
        }
        if self.at - start > 32 {
            return None;
        }
        let word = &self.bytes[start..self.at];
        let number_start = self.at;
        if self.bytes.get(self.at) == Some(&b'-')
            && self.bytes.get(self.at + 1).is_some_and(u8::is_ascii_digit)
        {
            self.at += 1;
        }
        while self.bytes.get(self.at).is_some_and(u8::is_ascii_digit) {
            self.at += 1;
        }
        let parameter: Option<i32> = if number_start == self.at {
            None
        } else {
            Some(
                str::from_utf8(&self.bytes[number_start..self.at])
                    .ok()?
                    .parse()
                    .ok()?,
            )
        };
        if self.bytes.get(self.at) == Some(&b' ') {
            self.at += 1;
        }
        if word == b"bin" {
            self.at = self.at.checked_add(usize::try_from(parameter?).ok()?)?;
            if self.at > self.bytes.len() {
                return None;
            }
            self.skip_fallback();
            return Some(());
        }
        if self.skip_fallback() {
            return Some(());
        }
        let group = self.stack.last_mut()?;
        if group.starred && !(word == b"ud" && group.unicode_destination) {
            group.skipped = true;
        }
        group.starred = false;
        if ignored(word) {
            group.skipped = true;
        }
        if group.skipped {
            return Some(());
        }
        match word {
            b"u" => {
                let value = parameter?;
                if !(-32768..=65535).contains(&value) {
                    return None;
                }
                let state = *group;
                self.fallback = state.fallback_width;
                return self.put(value as u16, state);
            }
            b"uc" => {
                group.fallback_width = usize::try_from(parameter?).ok()?;
                if group.fallback_width > 16 {
                    return None;
                }
            }
            b"upr" => group.alternatives = 2,
            b"v" => group.hidden = parameter != Some(0),
            b"plain" => group.hidden = false,
            b"ansi" => group.code_page = CodePage::Windows1252,
            b"mac" | b"pc" | b"pca" => group.code_page = CodePage::Other,
            b"ansicpg" => {
                group.code_page = match parameter? {
                    1252 => CodePage::Windows1252,
                    28591 => CodePage::Latin1,
                    _ => CodePage::Other,
                };
            }
            _ => {
                let state = *group;
                if let Some(unit) = match word {
                    b"par" | b"line" | b"page" | b"sect" | b"row" => Some(b'\n' as u16),
                    b"tab" | b"cell" => Some(b'\t' as u16),
                    b"emdash" => Some(0x2014),
                    b"endash" => Some(0x2013),
                    b"bullet" => Some(0x2022),
                    b"lquote" => Some(0x2018),
                    b"rquote" => Some(0x2019),
                    b"ldblquote" => Some(0x201c),
                    b"rdblquote" => Some(0x201d),
                    b"enspace" => Some(0x2002),
                    b"emspace" => Some(0x2003),
                    _ => None,
                } {
                    self.put(unit, state)?;
                }
            }
        }
        Some(())
    }

    fn skip_fallback(&mut self) -> bool {
        let skip = self.fallback > 0;
        self.fallback = self.fallback.saturating_sub(1);
        skip
    }

    fn raw_byte(&mut self, byte: u8, group: Group) -> Option<()> {
        if self.skip_fallback() || !group.visible() {
            return Some(());
        }
        if byte == 0 || byte < b'\t' {
            return None;
        }
        let unit = match (group.code_page, byte) {
            (CodePage::Windows1252, 0x80..=0x9f) => WINDOWS_1252[(byte - 0x80) as usize],
            (CodePage::Other, 0x80..=0xff) => return None,
            _ => u16::from(byte),
        };
        self.put(unit, group)
    }

    fn put(&mut self, unit: u16, group: Group) -> Option<()> {
        if group.visible() {
            if unit == 0 {
                return None;
            }
            if self.units.len() < self.limit {
                self.units.push(unit);
            } else {
                self.truncated = true;
            }
        }
        Some(())
    }
}

fn ignored(word: &[u8]) -> bool {
    matches!(
        word,
        b"fonttbl"
            | b"filetbl"
            | b"stylesheet"
            | b"listtable"
            | b"listoverridetable"
            | b"colortbl"
            | b"info"
            | b"pict"
            | b"object"
            | b"objdata"
            | b"shppict"
            | b"nonshppict"
            | b"fldinst"
            | b"header"
            | b"headerl"
            | b"headerr"
            | b"headerf"
            | b"footer"
            | b"footerl"
            | b"footerr"
            | b"footerf"
            | b"annotation"
            | b"datastore"
            | b"themedata"
            | b"xmlnstbl"
            | b"tc"
            | b"xe"
            | b"comment"
            | b"generator"
            | b"htmltag"
            | b"mhtmltag"
            | b"shp"
            | b"shpinst"
            | b"pntext"
    )
}

use crate::encoding::WINDOWS_1252;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uses_scoped_unicode_and_does_not_show_hidden_instructions() {
        let file =
            br"{\rtf1\ansi\ansicpg1252{\fonttbl{\f0 Debug}}{\*\unknown Secret}{\pict\bin4 {}\\}
Ol\'e1!\par \uc1\u-10179?\u-8704?\tab {\upr{fallback}{\*\ud\u19990?}}
 {\field{\*\fldinst INCLUDEPICTURE https://example.invalid}{\fldrslt Local}}\v hidden\v0.}";
        assert_eq!(preview(file, 1024).as_deref(), Some("Olá!\n😀\t世 Local."));
    }

    #[test]
    fn rejects_invalid_braces_binary_length_and_unrepresentable_code_pages() {
        for input in [
            br"{\rtf1 texto".as_slice(),
            br"{\rtf1\bin200 none}",
            br"{\rtf1\ansi\ansicpg932 \'a1}",
            br"{\rtf1\ansi\uc-1 text}",
            br"{\rtf10 unknown version}",
            br"{\rtf1 text} trailing",
        ] {
            assert!(preview(input, 1024).is_none(), "{input:?}");
        }
        let mut deep = br"{\rtf1 ".to_vec();
        deep.extend(std::iter::repeat_n(b'{', MAX_DEPTH));
        assert!(preview(&deep, 1024).is_none());
    }
}
