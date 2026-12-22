use crate::chapters::{atom, child, elements, field, integer};

pub const READ_LIMIT: usize = 2 * 1024 * 1024;

/// Primárias, transferência, matriz, faixa Matroska e presença de metadados de masterização.
pub fn read(bytes: &[u8], video_index: usize) -> Option<[u32; 5]> {
    let bytes = &bytes[..bytes.len().min(READ_LIMIT)];
    if bytes.starts_with(b"\x1a\x45\xdf\xa3") {
        return matroska(bytes, video_index);
    }

    // Também aceita a janela final de MP4 com o moov depois dos dados.
    let movies = bytes
        .windows(4)
        .enumerate()
        .rev()
        .filter(|(index, tag)| *index >= 4 && *tag == b"moov")
        .take(64);
    for (index, _) in movies {
        let Some((_, movie, _)) = atom(&bytes[index - 4..]) else {
            continue;
        };
        if let Some(color) = mp4(movie, video_index) {
            return Some(color);
        }
    }
    None
}

fn matroska(bytes: &[u8], video: usize) -> Option<[u32; 5]> {
    let segment =
        elements(bytes, true).find_map(|(id, body)| (id == 0x1853_8067).then_some(body))?;
    let tracks = field(segment, 0x1654_ae6b)?;
    let track = elements(tracks, false)
        .filter_map(|(id, body)| {
            (id == 0xae && field(body, 0x83).and_then(integer) == Some(1)).then_some(body)
        })
        .nth(video)?;
    let colour = field(field(track, 0xe0)?, 0x55b0)?;
    let value = |tag| {
        field(colour, tag)
            .and_then(integer)
            .and_then(|n| u32::try_from(n).ok())
            .unwrap_or(0)
    };
    Some([
        value(0x55bb),
        value(0x55ba),
        value(0x55b1),
        value(0x55b9),
        u32::from(field(colour, 0x55d0).is_some() || field(colour, 0x55bc).is_some()),
    ])
}

fn mp4(movie: &[u8], video: usize) -> Option<[u32; 5]> {
    let mut rest = movie;
    let mut videos = 0;
    for _ in 0..4096 {
        let (kind, part, left) = atom(rest)?;
        rest = left;
        if kind != b"trak" {
            continue;
        }
        let Some(media) = child(part, b"mdia") else {
            continue;
        };
        if child(media, b"hdlr").and_then(|h| h.get(8..12)) != Some(b"vide") {
            continue;
        }
        if videos != video {
            videos += 1;
            continue;
        }
        let table = child(child(media, b"minf")?, b"stbl")?;
        let descriptions = child(table, b"stsd")?.get(8..)?;
        let (_, sample, _) = atom(descriptions)?;
        let options = sample.get(78..)?;
        let colour = child(options, b"colr")?;
        if !matches!(colour.get(..4)?, b"nclx" | b"nclc") || colour.len() < 10 {
            return None;
        }
        let pair = |start| u16::from_be_bytes([colour[start], colour[start + 1]]) as u32;
        return Some([
            pair(4),
            pair(6),
            pair(8),
            colour
                .get(10)
                .map_or(0, |b| if b & 128 == 0 { 1 } else { 2 }),
            u32::from(child(options, b"mdcv").is_some() || child(options, b"clli").is_some()),
        ]);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserva_bt2020_faixa_limitada_e_transferencia_nas_rampas_hdr() {
        let fixtures = [
            (
                include_bytes!("../../../fixtures/player/av/hdr-pq.webm").as_slice(),
                16,
            ),
            (
                include_bytes!("../../../fixtures/player/av/hdr-hlg.webm").as_slice(),
                18,
            ),
        ];
        for (input, transfer) in fixtures {
            assert_eq!(read(input, 0), Some([9, transfer, 9, 1, 0]));
            assert_eq!(read(input, 1), None);
            assert_eq!(read(&input[..16], 0), None);
        }
    }
}
