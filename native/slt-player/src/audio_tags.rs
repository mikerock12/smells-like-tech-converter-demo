pub const READ_LIMIT: usize = 1024 * 1024;

#[derive(Default)]
struct Levels {
    track: Option<f32>,
    album: Option<f32>,
    r128_track: Option<f32>,
    r128_album: Option<f32>,
}

impl Levels {
    fn tag(&mut self, name: &str, value: &str) {
        let name = name.trim_matches(char::from(0));
        let value = value.trim_matches(char::from(0)).trim();
        let (slot, gain) = if name.eq_ignore_ascii_case("REPLAYGAIN_TRACK_GAIN") {
            (&mut self.track, replay_gain(value))
        } else if name.eq_ignore_ascii_case("REPLAYGAIN_ALBUM_GAIN") {
            (&mut self.album, replay_gain(value))
        } else if name.eq_ignore_ascii_case("R128_TRACK_GAIN") {
            (&mut self.r128_track, r128(value))
        } else if name.eq_ignore_ascii_case("R128_ALBUM_GAIN") {
            (&mut self.r128_album, r128(value))
        } else {
            return;
        };
        if slot.is_none() {
            *slot = gain;
        }
    }

    fn gain(&self) -> Option<f32> {
        self.track
            .or(self.r128_track)
            .or(self.album)
            .or(self.r128_album)
    }
}

fn replay_gain(value: &str) -> Option<f32> {
    let db = value.split_ascii_whitespace().next()?.parse::<f32>().ok()?;
    db.is_finite().then(|| db.clamp(-40., 24.))
}

// A tag Opus usa ganhos Q7.8 com referência de −23 LUFS.
// Somamos 5 dB para a referência ReplayGain2 de −18 LUFS.
fn r128(value: &str) -> Option<f32> {
    Some((f32::from(value.parse::<i16>().ok()?) / 256. + 5.).clamp(-40., 24.))
}

pub fn gain_db(input: &[u8]) -> Option<f32> {
    let input = &input[..input.len().min(READ_LIMIT)];
    let mut levels = Levels::default();
    if input.starts_with(b"fLaC") {
        flac(&input[4..], &mut levels);
    } else if input.starts_with(b"OggS") {
        ogg(input, &mut levels);
    } else if input.starts_with(b"ID3") {
        id3(input, &mut levels);
    }
    levels.gain()
}

fn flac(mut input: &[u8], levels: &mut Levels) {
    while let Some(header) = input.get(..4) {
        let length = u32::from_be_bytes([0, header[1], header[2], header[3]]) as usize;
        let Some(block) = input.get(4..4 + length) else {
            return;
        };
        if header[0] & 127 == 4 {
            comments(block, levels);
        }
        if header[0] & 128 != 0 {
            return;
        }
        input = &input[4 + length..];
    }
}

fn u32_field(input: &mut &[u8]) -> Option<usize> {
    let (head, rest) = input.split_first_chunk::<4>()?;
    *input = rest;
    Some(u32::from_le_bytes(*head) as usize)
}

fn comments(mut input: &[u8], levels: &mut Levels) {
    let Some(vendor) = u32_field(&mut input) else {
        return;
    };
    let Some(rest) = input.get(vendor..) else {
        return;
    };
    input = rest;
    let Some(count) = u32_field(&mut input) else {
        return;
    };
    for _ in 0..count.min(16384) {
        let Some(length) = u32_field(&mut input) else {
            return;
        };
        let Some((value, rest)) = input.split_at_checked(length) else {
            return;
        };
        input = rest;
        if let Ok(tag) = std::str::from_utf8(value)
            && let Some((name, value)) = tag.split_once('=')
        {
            levels.tag(name, value);
        }
    }
}

fn ogg(mut input: &[u8], levels: &mut Levels) {
    let Some(id) = input.get(14..18) else { return };
    let serial = u32::from_le_bytes(id.try_into().unwrap());
    let mut packet = Vec::new();
    let mut packets = 0;
    while let Some(header) = input.get(..27) {
        if &header[..4] != b"OggS" || header[4] != 0 {
            return;
        }
        let table_end = 27 + header[26] as usize;
        let Some(table) = input.get(27..table_end) else {
            return;
        };
        let offset = table_end + table.iter().map(|&size| size as usize).sum::<usize>();
        let Some(page) = input.get(table_end..offset) else {
            return;
        };
        if header[14..18] == serial.to_le_bytes() {
            let mut data = page;
            for &size in table {
                let (part, rest) = data.split_at(size as usize);
                data = rest;
                packet.extend_from_slice(part);
                if size == 255 {
                    continue;
                }
                if let Some(tags) = packet
                    .strip_prefix(b"OpusTags")
                    .or_else(|| packet.strip_prefix(b"\x03vorbis"))
                {
                    comments(tags, levels);
                    return;
                }
                packet.clear();
                packets += 1;
                if packets == 3 {
                    return;
                }
            }
        }
        input = &input[offset..];
    }
}

fn synchsafe(value: &[u8]) -> Option<usize> {
    (value.len() == 4 && value.iter().all(|&byte| byte < 128)).then(|| {
        value
            .iter()
            .fold(0, |size, &byte| size * 128 + byte as usize)
    })
}

fn id3(input: &[u8], levels: &mut Levels) {
    let Some(header) = input.get(..10) else {
        return;
    };
    let version = header[3];
    if !matches!(version, 3 | 4) || header[5] & 0x80 != 0 {
        return;
    }
    let Some(size) = synchsafe(&header[6..10]) else {
        return;
    };
    let mut cursor = 10usize;
    let end = input.len().min(10 + size);
    if header[5] & 0x40 != 0 {
        let Some(extended) = input.get(10..14) else {
            return;
        };
        let Some(offset) = (if version == 4 {
            synchsafe(extended)
        } else {
            (u32::from_be_bytes(extended.try_into().unwrap()) as usize).checked_add(4)
        }) else {
            return;
        };
        let Some(next) = cursor.checked_add(offset) else {
            return;
        };
        cursor = next;
    }
    let Some(mut tags) = input.get(cursor..end) else {
        return;
    };
    while let Some(frame) = tags.get(..10) {
        if !frame[..4]
            .iter()
            .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit())
        {
            return;
        }
        let Some(length) = (if version == 4 {
            synchsafe(&frame[4..8])
        } else {
            Some(u32::from_be_bytes(frame[4..8].try_into().unwrap()) as usize)
        }) else {
            return;
        };
        let Some(body) = tags.get(10..10usize.saturating_add(length)) else {
            return;
        };
        if &frame[..4] == b"TXXX" && frame[9] == 0 {
            user_text(body, levels);
        }
        tags = &tags[10 + length..];
    }
}

fn user_text(body: &[u8], levels: &mut Levels) {
    let Some((&encoding, bytes)) = body.split_first() else {
        return;
    };
    if bytes.len() > 4096 {
        return;
    }
    let utf16;
    let text = if matches!(encoding, 0 | 3) {
        let Ok(text) = std::str::from_utf8(bytes) else {
            return;
        };
        text
    } else if matches!(encoding, 1 | 2) {
        let little_endian = encoding == 1 && bytes.starts_with(&[255, 254]);
        let units = bytes
            .as_chunks::<2>()
            .0
            .iter()
            .map(|p| {
                if little_endian {
                    u16::from_le_bytes([p[0], p[1]])
                } else {
                    u16::from_be_bytes([p[0], p[1]])
                }
            })
            .collect::<Vec<_>>();
        let Ok(decoded) = String::from_utf16(&units) else {
            return;
        };
        utf16 = decoded;
        utf16.trim_start_matches('\u{feff}')
    } else {
        return;
    };
    if let Some((name, value)) = text.split_once('\0') {
        levels.tag(name, value.trim_start_matches('\u{feff}'));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn le_id3_e_prefere_ganho_da_faixa() {
        let mut data = b"ID3\x04\0\0\0\0\0\0".to_vec();
        for tag in [
            b"\x03replaygain_album_gain\0-8.50 dB".as_slice(),
            b"\x03REPLAYGAIN_TRACK_GAIN\0-3.00 dB",
        ] {
            data.extend_from_slice(b"TXXX\0\0\0");
            data.extend([tag.len() as u8, 0, 0]);
            data.extend(tag);
        }
        data[9] = (data.len() - 10) as u8;
        assert_eq!(gain_db(&data), Some(-3.));
        assert_eq!(gain_db(&data[..13]), None);
    }

    #[test]
    fn le_comentario_flac_e_opus_em_q78() {
        let comment = b"R128_TRACK_GAIN=-1536";
        let mut tags = [
            0u32.to_le_bytes(),
            1u32.to_le_bytes(),
            (comment.len() as u32).to_le_bytes(),
        ]
        .concat();
        tags.extend(comment);
        let mut flac = b"fLaC\x84\0\0\0".to_vec();
        flac[7] = tags.len() as u8;
        flac.extend(&tags);
        assert_eq!(gain_db(&flac), Some(-1.));

        let mut ogg = vec![0; 27];
        ogg[..4].copy_from_slice(b"OggS");
        ogg[26] = 1;
        ogg.push((8 + tags.len()) as u8);
        ogg.extend(b"OpusTags");
        ogg.extend(&tags);
        assert_eq!(gain_db(&ogg), Some(-1.));
    }
}
