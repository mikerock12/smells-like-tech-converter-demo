pub const MAX_PROBE_BYTES: usize = 64 * 1024;

/// The high byte is the preview family. The low byte identifies a signature,
/// never a claim that the caller has a decoder for a particular codec.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u16)]
pub enum Format {
    Unknown = 0,
    Wave = 0x101,
    Flac = 0x102,
    MpegAudio = 0x103,
    Aiff = 0x104,
    OggAudio = 0x105,
    Aac = 0x106,
    Mp4Audio = 0x107,
    DsDiff = 0x108,
    Dsf = 0x109,
    Midi = 0x10a,
    Ac3 = 0x10b,
    Dts = 0x10c,
    Amr = 0x10d,
    Ape = 0x10e,
    WavPack = 0x10f,
    Musepack = 0x110,
    Tta = 0x111,
    Caf = 0x112,
    SunAu = 0x113,
    Voc = 0x114,
    Mp4 = 0x201,
    Ebml = 0x202,
    Avi = 0x203,
    MpegVideo = 0x204,
    TransportStream = 0x205,
    Flv = 0x206,
    OggVideo = 0x207,
    Asf = 0x208,
    QuickTime = 0x209,
    RealMedia = 0x20a,
    Mxf = 0x20b,
    Wtv = 0x20c,
    Ivf = 0x20d,
    Nut = 0x20e,
    Bink = 0x20f,
    Jpeg = 0x301,
    Png = 0x302,
    WebP = 0x303,
    Gif = 0x304,
    JpegXl = 0x305,
    Avif = 0x306,
    Heif = 0x307,
    Tiff = 0x308,
    Bmp = 0x309,
    Ico = 0x30a,
    Svg = 0x30b,
    Psd = 0x30c,
    Exr = 0x30d,
    Radiance = 0x30e,
    Dds = 0x30f,
    Utf8 = 0x401,
    Utf8Bom = 0x402,
    Utf16Le = 0x403,
    Utf16Be = 0x404,
    Utf32Le = 0x405,
    Utf32Be = 0x406,
    Pdf = 0x501,
    Zip = 0x601,
    Rtf = 0x602,
    Executable = 0x701,
}

fn at(data: &[u8], offset: usize, magic: &[u8]) -> bool {
    data.get(offset..)
        .is_some_and(|tail| tail.starts_with(magic))
}

pub fn sniff(data: &[u8], complete: bool) -> Format {
    use Format::*;

    let data = &data[..data.len().min(MAX_PROBE_BYTES)];
    let brands = data.get(8..12).filter(|_| at(data, 4, b"ftyp"));
    if let Some(brand) = brands {
        return match brand {
            b"avif" | b"avis" => Avif,
            b"heic" | b"heix" | b"hevc" | b"mif1" | b"msf1" => Heif,
            b"M4A " | b"M4B " | b"F4A " => Mp4Audio,
            _ => Mp4,
        };
    }
    // QuickTime antigo (.mov sem "ftyp"): a primeira caixa já é um átomo conhecido.
    if data.len() >= 8
        && matches!(&data[4..8], b"moov" | b"mdat" | b"wide" | b"free" | b"skip" | b"pnot" | b"PICT")
        && data[0] < 0x20
        && u32::from_be_bytes([data[0], data[1], data[2], data[3]]) >= 8
    {
        return QuickTime;
    }
    if data.starts_with(b"RIFF") {
        return match data.get(8..12) {
            Some(b"WAVE") => Wave,
            Some(b"AVI ") => Avi,
            Some(b"WEBP") => WebP,
            _ => Unknown,
        };
    }
    if data.starts_with(b"FORM") {
        return match data.get(8..12) {
            Some(b"AIFF" | b"AIFC") => Aiff,
            Some(b"DSD ") => DsDiff,
            _ => Unknown,
        };
    }
    if data.starts_with(b"OggS\0") {
        let theora = data.windows(7).any(|part| part == b"\x80theora");
        return if theora { OggVideo } else { OggAudio };
    }

    const SIGNATURES: &[(&[u8], Format)] = &[
        (b"MZ", Executable),
        (b"\x7fELF", Executable),
        (b"PK\x03\x04", Zip),
        (b"PK\x05\x06", Zip),
        (br"{\rtf1", Rtf),
        (b"fLaC", Flac),
        (b"DSD ", Dsf),
        (b"MThd\0\0\0\x06", Midi),
        (b"\x1a\x45\xdf\xa3", Ebml),
        (b"\0\0\x01\xba", MpegVideo),
        (b"\0\0\x01\xb3", MpegVideo),
        (b"FLV\x01", Flv),
        (b"\x30\x26\xb2\x75\x8e\x66\xcf\x11\xa6\xd9\x00\xaa\x00\x62\xce\x6c", Asf),
        (b"\xb7\xd8\x00\x20\x37\x49\xda\x11\xa6\x4e\x00\x07\xe9\x5e\xad\x8d", Wtv),
        (b".RMF", RealMedia),
        (b"\x06\x0e\x2b\x34\x02\x05\x01\x01", Mxf),
        (b"DKIF\0\0", Ivf),
        (b"nut/multimedia container", Nut),
        (b"BIKi", Bink),
        (b"BIKb", Bink),
        (b"#!AMR", Amr),
        (b"wvpk", WavPack),
        (b"MPCK", Musepack),
        (b"TTA1", Tta),
        (b".snd", SunAu),
        (b"Creative Voice File\x1a", Voc),
        (b"\x7f\xfe\x80\x01", Dts),
        (b"\xfe\x7f\x01\x80", Dts),
        (b"\xff\xd8\xff", Jpeg),
        (b"\x89PNG\r\n\x1a\n", Png),
        (b"GIF87a", Gif),
        (b"GIF89a", Gif),
        (b"\xff\x0a", JpegXl),
        (b"\0\0\0\x0cJXL \r\n\x87\n", JpegXl),
        (b"II*\0", Tiff),
        (b"MM\0*", Tiff),
        (b"BM", Bmp),
        (b"\0\0\x01\0", Ico),
        (b"8BPS", Psd),
        (b"\x76\x2f\x31\x01", Exr),
        (b"#?RADIANCE", Radiance),
        (b"#?RGBE", Radiance),
        (b"DDS ", Dds),
        (b"%PDF-", Pdf),
        (b"\xff\xfe\0\0", Utf32Le),
        (b"\0\0\xfe\xff", Utf32Be),
        (b"\xff\xfe", Utf16Le),
        (b"\xfe\xff", Utf16Be),
        (b"\xef\xbb\xbf", Utf8Bom),
    ];
    // Two-byte ASCII magic (BMP, MZ) also occurs in ordinary text. BMP has
    // reserved zero fields, and an executable has an occupied DOS header.
    for &(magic, format) in SIGNATURES {
        let matches = match format {
            Bmp => at(data, 6, &[0; 4]),
            Executable if magic == b"MZ" => {
                data.len() >= 64 && at(data, 2, b"\x90\0")
                    || data.len() >= 64 && data[..64].contains(&0)
            }
            _ => true,
        };
        if matches && data.starts_with(magic) {
            return format;
        }
    }
    // Monkey's Audio e CAF: a assinatura em ASCII só vale com a versão binária logo depois.
    if data.len() >= 6 && data.starts_with(b"MAC ") && (3800..=4200).contains(&u16::from_le_bytes([data[4], data[5]])) {
        return Ape;
    }
    if data.len() >= 6 && data.starts_with(b"caff") && data[4..6] == [0, 1] {
        return Caf;
    }
    // AC3 e E-AC3: palavra de sincronismo 0x0B77 seguida de um código de taxa válido.
    if data.len() >= 6 && data.starts_with(b"\x0b\x77") && data[4] >> 6 != 3 {
        return Ac3;
    }
    if (0..3).all(|packet| data.get(packet * 188) == Some(&0x47))
        || (0..3).all(|packet| data.get(4 + packet * 192) == Some(&0x47))
    {
        return TransportStream;
    }
    if data.starts_with(b"ID3")
        && data.get(3..10).is_some_and(|h| {
            (2..=4).contains(&h[0]) && h[1] != 0xff && h[3..].iter().all(|byte| byte < &128)
        })
    {
        return MpegAudio;
    }
    if let [0xff, second, third, fourth, ..] = data {
        if second & 0xf6 == 0xf0 && (third >> 2) & 0xf < 13 && data.len() >= 7 {
            return Aac;
        }
        if second & 0xe0 == 0xe0
            && second & 0x18 != 0x08
            && second & 6 != 0
            && (1..=14).contains(&(third >> 4))
            && third & 0xc != 0xc
            && fourth & 3 != 2
        {
            return MpegAudio;
        }
    }
    let text = match std::str::from_utf8(data) {
        Ok(text) => Some(text),
        Err(error) if !complete && error.error_len().is_none() => {
            std::str::from_utf8(&data[..error.valid_up_to()]).ok()
        }
        Err(_) => None,
    };
    if text.is_some_and(|text| {
        text.chars()
            .all(|c| !c.is_control() || matches!(c, '\r' | '\n' | '\t' | '\u{c}'))
    }) {
        if text.is_some_and(|text| {
            let start = text.trim_start();
            start.starts_with("<svg")
                || start.starts_with("<?xml")
                    && start.get(..4096).is_some_and(|head| head.contains("<svg"))
        }) {
            Svg
        } else {
            Utf8
        }
    } else {
        Unknown
    }
}

#[cfg(test)]
mod tests {
    use super::{Format, sniff};

    #[test]
    fn signatures_override_text_and_distinguish_shared_containers() {
        for (bytes, format) in [
            (&b"RIFF\0\0\0\0WAVE"[..], Format::Wave),
            (b"RIFF\0\0\0\0WEBP", Format::WebP),
            (b"\0\0\0\x18ftypavif", Format::Avif),
            (b"\0\0\0\x18ftypM4A ", Format::Mp4Audio),
            (b"\0\0\0\x0cJXL \r\n\x87\n", Format::JpegXl),
            (b"\xff\x0a", Format::JpegXl),
            (b"%PDF-1.7", Format::Pdf),
            (b"\xff\xfe\0\0", Format::Utf32Le),
            (b"BMP format notes", Format::Utf8),
            (b"MZ, text", Format::Utf8),
            (b"PK\x03\x04", Format::Zip),
            (br"{\rtf1\ansi", Format::Rtf),
            (b"8BPS\0\x01", Format::Psd),
            (b"<svg xmlns=\"http://www.w3.org/2000/svg\"/>", Format::Svg),
            (b"DDS \0\0\0", Format::Dds),
            (b"\x30\x26\xb2\x75\x8e\x66\xcf\x11\xa6\xd9\x00\xaa\x00\x62\xce\x6c\0\0", Format::Asf),
            (b"\0\0\0\x08wide\0\0\0\0mdat", Format::QuickTime),
            (b"\0\0\x10\0moov", Format::QuickTime),
            (b"The free software", Format::Utf8),
            (b"\x0b\x77\x12\x34\x14\x40", Format::Ac3),
            (b"\x7f\xfe\x80\x01\0\0", Format::Dts),
            (b"#!AMR\n", Format::Amr),
            (b"MAC \x8c\x0f", Format::Ape),
            (b"MAC address list", Format::Utf8),
            (b"wvpk\0\0\0\0", Format::WavPack),
            (b"MPCK\0", Format::Musepack),
            (b"TTA1\x01\0", Format::Tta),
            (b"caff\0\x01\0\0", Format::Caf),
            (b".snd\0\0\0\x18", Format::SunAu),
            (b".RMF\0\0\0\x12", Format::RealMedia),
            (b"\x06\x0e\x2b\x34\x02\x05\x01\x01\x0d", Format::Mxf),
            (b"DKIF\0\0\x20\0", Format::Ivf),
            (b"BIKi\0", Format::Bink),
        ] {
            assert_eq!(sniff(bytes, true), format);
            for end in 0..bytes.len() {
                let _ = sniff(&bytes[..end], false);
            }
        }
    }

    #[test]
    fn rejects_non_text_and_accepts_a_split_codepoint_only_for_a_partial_read() {
        assert_eq!(sniff(b"<script>\0</script>", true), Format::Unknown);
        assert_eq!(sniff(b"cafe\xc3", false), Format::Utf8);
        assert_eq!(sniff(b"cafe\xc3", true), Format::Unknown);
        assert_eq!(sniff("Olá, 世界\r\n".as_bytes(), true), Format::Utf8);
    }

    #[test]
    fn partial_probe_only_relaxes_text_validation_at_a_split_codepoint() {
        let mut seed = 0x9e37_79b9u32;
        let mut buffer = [0u8; 513];
        for round in 0..4096 {
            for byte in &mut buffer {
                seed ^= seed << 13;
                seed ^= seed >> 17;
                seed ^= seed << 5;
                *byte = seed as u8;
            }
            let bytes = &buffer[..(round % buffer.len())];
            let partial = sniff(bytes, false);
            let complete = sniff(bytes, true);
            if partial != complete {
                assert_eq!((partial, complete), (Format::Utf8, Format::Unknown));
                let error = std::str::from_utf8(bytes).expect_err("partial codepoint");
                assert!(error.error_len().is_none());
            }
        }
    }
}
