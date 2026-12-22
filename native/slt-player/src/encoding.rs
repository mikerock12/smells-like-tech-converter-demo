//! Legacy single-byte text encodings chosen explicitly by the user.
//!
//! Decoding rejects bytes that the encoding leaves undefined and control
//! characters other than tab, line feed, form feed and carriage return.
//! Encoding rejects any character the encoding cannot represent, so a save
//! never replaces characters silently.

/// Stable identifiers shared by the C ABI, JNI and WebAssembly callers.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Legacy {
    Windows1252 = 1,
    Iso8859_1 = 2,
    Iso8859_15 = 3,
}

/// Largest legacy text accepted by the editors, matching the UTF editors.
pub const MAX_LEGACY_BYTES: usize = 2 * 1024 * 1024;

impl Legacy {
    pub fn from_id(id: u32) -> Option<Self> {
        match id {
            1 => Some(Self::Windows1252),
            2 => Some(Self::Iso8859_1),
            3 => Some(Self::Iso8859_15),
            _ => None,
        }
    }

    fn char_of(self, byte: u8) -> Option<char> {
        let unit = match (self, byte) {
            (Self::Windows1252, 0x80..=0x9f) => WINDOWS_1252[usize::from(byte - 0x80)],
            (Self::Iso8859_15, _) => ISO_8859_15
                .iter()
                .find_map(|&(b, c)| (b == byte).then_some(c))
                .unwrap_or(u16::from(byte)),
            _ => u16::from(byte),
        };
        let allowed = match unit {
            0x09 | 0x0a | 0x0c | 0x0d => true,
            0x00..=0x1f | 0x7f..=0x9f => false,
            _ => true,
        };
        allowed.then(|| char::from_u32(u32::from(unit))).flatten()
    }

    fn byte_of(self, value: char) -> Option<u8> {
        let code = u32::from(value);
        let direct = u8::try_from(code)
            .ok()
            .filter(|&b| self.char_of(b) == Some(value));
        direct.or_else(|| match self {
            Self::Windows1252 => (0x80u8..=0x9f).find(|&b| self.char_of(b) == Some(value)),
            Self::Iso8859_15 => ISO_8859_15
                .iter()
                .find_map(|&(b, c)| (u32::from(c) == code).then_some(b)),
            Self::Iso8859_1 => None,
        })
    }

    pub fn decode(self, bytes: &[u8]) -> Option<String> {
        if bytes.len() > MAX_LEGACY_BYTES {
            return None;
        }
        bytes.iter().map(|&b| self.char_of(b)).collect()
    }

    pub fn encode(self, text: &str) -> Option<Vec<u8>> {
        if text.len() > MAX_LEGACY_BYTES * 3 {
            return None;
        }
        let bytes: Option<Vec<u8>> = text.chars().map(|c| self.byte_of(c)).collect();
        bytes.filter(|bytes| bytes.len() <= MAX_LEGACY_BYTES)
    }
}

/// Windows-1252 0x80–0x9F. Undefined positions keep their C1 control value,
/// which `char_of` rejects.
pub(crate) const WINDOWS_1252: [u16; 32] = [
    0x20ac, 0x0081, 0x201a, 0x0192, 0x201e, 0x2026, 0x2020, 0x2021, 0x02c6, 0x2030, 0x0160, 0x2039,
    0x0152, 0x008d, 0x017d, 0x008f, 0x0090, 0x2018, 0x2019, 0x201c, 0x201d, 0x2022, 0x2013, 0x2014,
    0x02dc, 0x2122, 0x0161, 0x203a, 0x0153, 0x009d, 0x017e, 0x0178,
];

/// The eight positions where ISO-8859-15 differs from ISO-8859-1.
const ISO_8859_15: [(u8, u16); 8] = [
    (0xa4, 0x20ac),
    (0xa6, 0x0160),
    (0xa8, 0x0161),
    (0xb4, 0x017d),
    (0xb8, 0x017e),
    (0xbc, 0x0152),
    (0xbd, 0x0153),
    (0xbe, 0x0178),
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips_every_defined_byte_and_keeps_line_endings() {
        for encoding in [Legacy::Windows1252, Legacy::Iso8859_1, Legacy::Iso8859_15] {
            let defined: Vec<u8> = (0u8..=255)
                .filter(|&b| encoding.char_of(b).is_some())
                .collect();
            let text = encoding.decode(&defined).expect("defined bytes decode");
            assert_eq!(encoding.encode(&text).as_deref(), Some(defined.as_slice()));
        }
        let crlf = b"linha \xe1\r\nsegunda\n";
        let text = Legacy::Windows1252.decode(crlf).unwrap();
        assert_eq!(text, "linha á\r\nsegunda\n");
        assert_eq!(Legacy::Windows1252.encode(&text).unwrap(), crlf);
    }

    #[test]
    fn maps_the_differences_between_the_three_encodings() {
        assert_eq!(Legacy::Windows1252.decode(b"\x80\x96\x94").unwrap(), "€–”");
        assert_eq!(Legacy::Iso8859_15.decode(b"\xa4\xbd").unwrap(), "€œ");
        assert_eq!(Legacy::Iso8859_1.decode(b"\xa4\xbd").unwrap(), "¤½");
        assert_eq!(Legacy::Iso8859_15.encode("€").unwrap(), [0xa4]);
        assert_eq!(Legacy::Windows1252.encode("€").unwrap(), [0x80]);
    }

    #[test]
    fn rejects_undefined_bytes_controls_and_unrepresentable_characters() {
        for undefined in [0x81u8, 0x8d, 0x8f, 0x90, 0x9d] {
            assert_eq!(Legacy::Windows1252.decode(&[b'a', undefined]), None);
        }
        assert_eq!(Legacy::Iso8859_1.decode(b"\x85"), None);
        assert_eq!(Legacy::Iso8859_1.decode(b"a\x00b"), None);
        assert_eq!(Legacy::Iso8859_1.encode("€"), None);
        assert_eq!(Legacy::Iso8859_15.encode("¤"), None);
        assert_eq!(Legacy::Windows1252.encode("世"), None);
        assert_eq!(Legacy::from_id(0), None);
        assert_eq!(Legacy::from_id(4), None);
        assert_eq!(
            Legacy::Windows1252.decode(&vec![b'a'; MAX_LEGACY_BYTES + 1]),
            None
        );
    }
}
