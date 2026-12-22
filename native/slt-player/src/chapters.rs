use std::io::Write;

pub const WINDOW: usize = 2 * 1024 * 1024;
const LIMIT: usize = 128;

#[derive(Debug, PartialEq)]
struct Chapter {
    micros: u64,
    title: String,
}

fn chapter(micros: u64, bytes: &[u8]) -> Chapter {
    let title = String::from_utf8_lossy(bytes)
        .chars()
        .filter(|ch| !ch.is_control())
        .take(240)
        .collect();
    Chapter { micros, title }
}

/// Registros UTF-8 separados por linha. Cada linha leva microssegundos, TAB e título.
pub fn read(bytes: &[u8], matroska: bool) -> Vec<u8> {
    if bytes.len() > WINDOW {
        return Vec::new();
    }
    let mut entries = if matroska { mkv(bytes) } else { mp4(bytes) };
    entries.retain(|entry| entry.micros <= 86_400_000_000 * 30);
    entries.sort_by_key(|entry| entry.micros);
    entries.dedup_by_key(|entry| entry.micros);
    let mut output = Vec::new();
    for entry in entries {
        let _ = writeln!(output, "{}\t{}", entry.micros, entry.title);
    }
    output
}

pub(crate) fn atom(bytes: &[u8]) -> Option<(&[u8], &[u8], &[u8])> {
    let header = bytes.get(..8)?;
    let size = u32::from_be_bytes(header[..4].try_into().ok()?);
    let (length, offset) = match size {
        0 => (bytes.len(), 8),
        1 => (
            usize::try_from(u64::from_be_bytes(bytes.get(8..16)?.try_into().ok()?)).ok()?,
            16,
        ),
        size => (size as usize, 8),
    };
    Some((
        &header[4..],
        bytes.get(offset..length)?,
        bytes.get(length..)?,
    ))
}

pub(crate) fn child<'a>(mut bytes: &'a [u8], kind: &[u8; 4]) -> Option<&'a [u8]> {
    for _ in 0..4096 {
        let (tag, body, tail) = atom(bytes)?;
        if tag == kind {
            return Some(body);
        }
        bytes = tail;
    }
    None
}

fn mp4(bytes: &[u8]) -> Vec<Chapter> {
    let mut budget = 64;
    for (index, tag) in bytes.windows(4).enumerate().rev() {
        if tag != b"moov" || index < 4 {
            continue;
        }
        budget -= 1;
        let movie = atom(&bytes[index - 4..]).map(|(_, body, _)| body);
        if let Some(list) = movie
            .and_then(|movie| child(movie, b"udta"))
            .and_then(|user| child(user, b"chpl"))
            .and_then(nero)
        {
            return list;
        }
        if budget == 0 {
            break;
        }
    }
    Vec::new()
}

fn nero(bytes: &[u8]) -> Option<Vec<Chapter>> {
    let version = *bytes.first()?;
    let count_at = match version {
        0 => 4,
        1 => 8,
        _ => return None,
    };
    let count = usize::from(*bytes.get(count_at)?);
    let mut rest = bytes.get(count_at + 1..)?;
    let mut entries = Vec::new();
    for _ in 0..count.min(LIMIT) {
        let time = u64::from_be_bytes(rest.get(..8)?.try_into().ok()?) / 10;
        let end = 9 + usize::from(*rest.get(8)?);
        entries.push(chapter(time, rest.get(9..end)?));
        rest = rest.get(end..)?;
    }
    Some(entries)
}

fn vint(bytes: &[u8], id: bool) -> Option<(u64, usize, bool)> {
    let first = *bytes.first()?;
    let width = 1 + first.leading_zeros() as usize;
    if width > if id { 4 } else { 8 } {
        return None;
    }
    let marker = 0x80 >> (width - 1);
    let mut value = u64::from(if id { first } else { first & (marker - 1) });
    for byte in &bytes.get(..width)?[1..] {
        value = (value << 8) | u64::from(*byte);
    }
    Some((value, width, !id && value == (1 << (7 * width)) - 1))
}

fn element(bytes: &[u8], segment: bool) -> Option<(u64, &[u8], &[u8])> {
    let (tag, id_len, _) = vint(bytes, true)?;
    let (length, size_len, unknown) = vint(bytes.get(id_len..)?, false)?;
    let tail = bytes.get(id_len + size_len..)?;
    if tag == 0x1853_8067 && segment {
        let end = if unknown {
            tail.len()
        } else {
            usize::try_from(length).ok()?.min(tail.len())
        };
        return Some((tag, &tail[..end], &[]));
    }
    if unknown {
        return None;
    }
    let len = usize::try_from(length).ok()?;
    Some((tag, tail.get(..len)?, tail.get(len..)?))
}

pub(crate) fn elements(mut bytes: &[u8], segment: bool) -> impl Iterator<Item = (u64, &[u8])> {
    std::iter::from_fn(move || {
        let (tag, body, tail) = element(bytes, segment)?;
        bytes = tail;
        Some((tag, body))
    })
    .take(4096)
}

pub(crate) fn field(bytes: &[u8], tag: u64) -> Option<&[u8]> {
    elements(bytes, false).find_map(|(id, body)| (id == tag).then_some(body))
}

pub(crate) fn integer(bytes: &[u8]) -> Option<u64> {
    (1..=8).contains(&bytes.len()).then(|| {
        bytes
            .iter()
            .fold(0, |sum, byte| (sum << 8) | u64::from(*byte))
    })
}

fn mkv(bytes: &[u8]) -> Vec<Chapter> {
    let mut root = elements(bytes, true);
    if !matches!(root.next(), Some((0x1a45_dfa3, _))) {
        return Vec::new();
    }
    let Some(segment) = root.find_map(|(id, body)| (id == 0x1853_8067).then_some(body)) else {
        return Vec::new();
    };
    let Some(entries) = field(segment, 0x1043_a770) else {
        return Vec::new();
    };
    let Some(edition) = field(entries, 0x45b9) else {
        return Vec::new();
    };
    elements(edition, false)
        .filter(|(id, _)| *id == 0xb6)
        .filter_map(|(_, atom)| {
            if field(atom, 0x98).and_then(integer) == Some(1)
                || field(atom, 0x4598).and_then(integer) == Some(0)
            {
                return None;
            }
            let micros = integer(field(atom, 0x91)?)? / 1000;
            let title = field(atom, 0x80)
                .and_then(|display| field(display, 0x85))
                .unwrap_or_default();
            Some(chapter(micros, title))
        })
        .take(LIMIT)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn le_nero_com_titulo_utf8_e_rejeita_truncamento() {
        let mut bytes = vec![1, 0, 0, 0, 0, 0, 0, 0, 1];
        bytes.extend(12_500_000_u64.to_be_bytes());
        bytes.push(4);
        bytes.extend("Olá".as_bytes());
        assert_eq!(
            nero(&bytes),
            Some(vec![Chapter {
                micros: 1_250_000,
                title: "Olá".into()
            }])
        );
        assert_eq!(nero(&bytes[..bytes.len() - 1]), None);
    }

    #[test]
    fn le_capitulo_matroska_em_segmento_de_tamanho_desconhecido() {
        let bytes = [
            0x1a, 0x45, 0xdf, 0xa3, 0x80, 0x18, 0x53, 0x80, 0x67, 0xff, 0x10, 0x43, 0xa7, 0x70,
            0x8f, 0x45, 0xb9, 0x8c, 0xb6, 0x8a, 0x91, 0x82, 0x03, 0xe8, 0x80, 0x84, 0x85, 0x82,
            b'O', b'i',
        ];
        assert_eq!(read(&bytes, true), b"1\tOi\n");
        for len in 0..bytes.len() {
            assert!(read(&bytes[..len], true).is_empty());
        }
    }
}
