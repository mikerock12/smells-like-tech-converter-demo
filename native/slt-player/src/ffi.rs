use crate::{
    dsp::StereoDsp,
    encoding::{Legacy, MAX_LEGACY_BYTES},
    handoff::{MAX_HANDOFF_BYTES, validation_response},
    playback_pcm::PlaybackPcm,
    probe::{MAX_PROBE_BYTES, sniff},
    protocol::{MAX_PROTOCOL_BYTES, Protocol},
    session::{REJECTED, Session},
    tempo::{BLOCK, Pitch},
};
use std::{
    panic::{AssertUnwindSafe, catch_unwind},
    slice,
};

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_av_chapters(input: *const Vec<u8>, matroska: u32) -> *mut Vec<u8> {
    boundary(|| {
        // O adaptador mantém o buffer em leitura até o retorno.
        let Some(bytes) = (unsafe { input.as_ref() }) else {
            return std::ptr::null_mut();
        };
        Box::into_raw(Box::new(crate::chapters::read(bytes, matroska != 0)))
    })
}

fn boundary<T: Default>(call: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(call)).unwrap_or_default()
}

struct TempoHandle {
    tempo: PlaybackPcm,
    input: Vec<f32>,
    output: Vec<f32>,
    channels: usize,
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_tempo_new(
    rate: u32,
    channels: usize,
    speed: f64,
    mode: u32,
    semitones: f64,
) -> *mut TempoHandle {
    create_pcm(rate, 0, channels, speed, mode, semitones)
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_dsp_pcm_new(
    input_rate: u32,
    output_rate: u32,
    channels: usize,
    speed: f64,
    mode: u32,
    semitones: f64,
) -> *mut TempoHandle {
    create_pcm(input_rate, output_rate, channels, speed, mode, semitones)
}

fn create_pcm(
    rate: u32,
    output_rate: u32,
    channels: usize,
    speed: f64,
    mode: u32,
    semitones: f64,
) -> *mut TempoHandle {
    boundary(|| {
        let pitch = match mode {
            0 => Pitch::Preserve,
            1 => Pitch::FollowTempo,
            2 => Pitch::Independent(semitones),
            _ => return std::ptr::null_mut(),
        };
        PlaybackPcm::new(rate, output_rate, channels, speed, pitch).map_or(
            std::ptr::null_mut(),
            |tempo| {
                Box::into_raw(Box::new(TempoHandle {
                    tempo,
                    input: vec![0.; BLOCK * channels],
                    output: vec![0.; BLOCK * channels],
                    channels,
                }))
            },
        )
    })
}

/// The adapter writes up to BLOCK interleaved frames. The handle owns this buffer.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_input(handle: *mut TempoHandle) -> *mut f32 {
    unsafe { handle.as_mut() }.map_or(std::ptr::null_mut(), |handle| handle.input.as_mut_ptr())
}

/// The adapter reads only the number of frames returned by the last read call.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_output(handle: *const TempoHandle) -> *const f32 {
    unsafe { handle.as_ref() }.map_or(std::ptr::null(), |handle| handle.output.as_ptr())
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_push(handle: *mut TempoHandle, frames: usize) -> usize {
    boundary(|| {
        if frames > BLOCK {
            return 0;
        }
        unsafe { handle.as_mut() }.map_or(0, |handle| {
            handle.tempo.push(&handle.input[..frames * handle.channels])
        })
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_finish(handle: *mut TempoHandle) {
    boundary(|| {
        if let Some(handle) = unsafe { handle.as_mut() } {
            handle.tempo.finish();
        }
    });
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_read(handle: *mut TempoHandle) -> usize {
    boundary(|| {
        unsafe { handle.as_mut() }.map_or(0, |handle| handle.tempo.read(&mut handle.output))
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_tempo_drop(handle: *mut TempoHandle) {
    boundary(|| {
        if !handle.is_null() {
            // The serialized adapter transfers ownership of the handle back to Rust.
            drop(unsafe { Box::from_raw(handle) });
        }
    });
}

#[cfg(feature = "documents")]
mod documents {
    use super::*;
    use crate::document::{MAX_INPUT_BYTES, preview};
    use std::ptr::{null, null_mut};

    #[cfg(target_arch = "wasm32")]
    #[unsafe(no_mangle)]
    extern "C" fn slt_player_document_alloc(len: usize) -> *mut u8 {
        boundary(|| {
            if !(1..=MAX_INPUT_BYTES).contains(&len) {
                return null_mut();
            }
            Box::into_raw(vec![0u8; len].into_boxed_slice()).cast()
        })
    }

    #[cfg(target_arch = "wasm32")]
    #[unsafe(no_mangle)]
    unsafe extern "C" fn slt_player_document_free(bytes: *mut u8, len: usize) {
        boundary(|| {
            if !bytes.is_null() && (1..=MAX_INPUT_BYTES).contains(&len) {
                // SAFETY: the caller uses the pointer and exact size of its unique allocation.
                drop(unsafe { Box::from_raw(std::ptr::slice_from_raw_parts_mut(bytes, len)) });
            }
        });
    }

    #[unsafe(no_mangle)]
    unsafe extern "C" fn slt_player_document_open(bytes: *const u8, len: usize) -> *mut String {
        boundary(|| {
            if bytes.is_null() || !(1..=MAX_INPUT_BYTES).contains(&len) {
                return null_mut();
            }
            // SAFETY: the caller supplies a readable allocation of `len` bytes for this call.
            let input = unsafe { slice::from_raw_parts(bytes, len) };
            preview(input).map_or_else(null_mut, |text| Box::into_raw(Box::new(text)))
        })
    }

    // The result is immutable. The byte pointer lives only until the owner drops the document.
    #[unsafe(no_mangle)]
    unsafe extern "C" fn slt_player_document_bytes(document: *const String) -> *const u8 {
        // SAFETY: the caller keeps the document alive for the call and owns the returned view.
        unsafe { document.as_ref() }.map_or_else(null, |text| text.as_ptr())
    }

    #[unsafe(no_mangle)]
    unsafe extern "C" fn slt_player_document_length(document: *const String) -> usize {
        // SAFETY: the caller keeps the document alive for the call.
        unsafe { document.as_ref() }.map_or(0, String::len)
    }

    #[unsafe(no_mangle)]
    unsafe extern "C" fn slt_player_document_drop(document: *mut String) {
        if !document.is_null() {
            // SAFETY: ownership of the unique handle returned by `open` transfers back here.
            drop(unsafe { Box::from_raw(document) });
        }
    }
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_abi() -> u32 {
    1
}

/// Valida um handoff sem mídia e devolve o lease ou um erro estável em JSON.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_handoff_validate(
    input: *const u8,
    len: usize,
    now_ms: u64,
) -> *mut Vec<u8> {
    boundary(|| {
        if input.is_null() || len > MAX_HANDOFF_BYTES {
            return std::ptr::null_mut();
        }
        // SAFETY: o chamador mantém os bytes legíveis durante esta chamada.
        let input = unsafe { slice::from_raw_parts(input, len) };
        Box::into_raw(Box::new(validation_response(input, now_ms)))
    })
}

/// Caller provides a readable allocation of `len` bytes for this call.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_probe(bytes: *const u8, len: usize, complete: u32) -> u32 {
    boundary(|| {
        if len > MAX_PROBE_BYTES || bytes.is_null() {
            return 0;
        }
        // SAFETY: the caller owns the buffer and keeps it readable during this call.
        sniff(unsafe { slice::from_raw_parts(bytes, len) }, complete == 1) as u32
    })
}

/// Owned byte buffer for text up to the editor limit. The caller writes the
/// input through `slt_player_text_bytes`, passes the handle to a transform and
/// drops every handle it receives exactly once.
#[unsafe(no_mangle)]
extern "C" fn slt_player_text_new(len: usize) -> *mut Vec<u8> {
    boundary(|| {
        if !(1..=MAX_LEGACY_BYTES * 3).contains(&len) {
            return std::ptr::null_mut();
        }
        Box::into_raw(Box::new(vec![0; len]))
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_text_bytes(text: *mut Vec<u8>) -> *mut u8 {
    // SAFETY: the caller keeps the handle alive and does not share it across threads.
    unsafe { text.as_mut() }.map_or(std::ptr::null_mut(), |bytes| bytes.as_mut_ptr())
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_text_length(text: *const Vec<u8>) -> usize {
    // SAFETY: the caller keeps the handle alive for the call.
    unsafe { text.as_ref() }.map_or(0, Vec::len)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_text_drop(text: *mut Vec<u8>) {
    if !text.is_null() {
        // SAFETY: ownership of a unique handle returned by this module transfers back here.
        drop(unsafe { Box::from_raw(text) });
    }
}

/// Decode legacy bytes into a new UTF-8 handle, or null when a byte is undefined.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_legacy_decode(
    encoding: u32,
    input: *const Vec<u8>,
) -> *mut Vec<u8> {
    boundary(|| {
        // SAFETY: the caller keeps the input handle alive for the call.
        let (Some(encoding), Some(input)) = (Legacy::from_id(encoding), unsafe { input.as_ref() })
        else {
            return std::ptr::null_mut();
        };
        encoding.decode(input).map_or(std::ptr::null_mut(), |text| {
            Box::into_raw(Box::new(text.into_bytes()))
        })
    })
}

/// Encode UTF-8 into a new legacy handle, or null when a character has no byte.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_legacy_encode(
    encoding: u32,
    input: *const Vec<u8>,
) -> *mut Vec<u8> {
    boundary(|| {
        // SAFETY: the caller keeps the input handle alive for the call.
        let (Some(encoding), Some(input)) = (Legacy::from_id(encoding), unsafe { input.as_ref() })
        else {
            return std::ptr::null_mut();
        };
        std::str::from_utf8(input)
            .ok()
            .and_then(|text| encoding.encode(text))
            .map_or(std::ptr::null_mut(), |bytes| Box::into_raw(Box::new(bytes)))
    })
}

#[cfg(feature = "text-tools")]
/// Run an editor tool (`crate::text_tools`) on the UTF-8 `text` handle with
/// the operation's `arg` handle. Either handle may be null for empty input.
/// Returns a new `[status][payload]` handle, or null for an unknown
/// operation, malformed argument or non-UTF-8 text.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_text_tool(
    op: u32,
    text: *const Vec<u8>,
    arg: *const Vec<u8>,
) -> *mut Vec<u8> {
    boundary(|| {
        // SAFETY: the caller keeps both handles alive for the call.
        let (text, arg) = unsafe { (text.as_ref(), arg.as_ref()) };
        crate::text_tools::run(
            op,
            text.map_or(&[], Vec::as_slice),
            arg.map_or(&[], Vec::as_slice),
        )
        .map_or(std::ptr::null_mut(), |result| {
            Box::into_raw(Box::new(result))
        })
    })
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_alloc(len: usize) -> *mut u8 {
    boundary(|| {
        if !(1..=MAX_PROBE_BYTES).contains(&len) {
            return std::ptr::null_mut();
        }
        let buffer = vec![0_u64; len.div_ceil(8)].into_boxed_slice();
        Box::into_raw(buffer).cast()
    })
}

/// Release a buffer allocated by this instance, exactly once, with its original size.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_free(bytes: *mut u8, len: usize) {
    boundary(|| {
        if bytes.is_null() || !(1..=MAX_PROBE_BYTES).contains(&len) {
            return;
        }
        // SAFETY: pointer and length are the original allocation, transferred to Rust.
        drop(unsafe {
            Box::from_raw(std::ptr::slice_from_raw_parts_mut(
                bytes.cast::<u64>(),
                len.div_ceil(8),
            ))
        });
    });
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_dsp_new(rate: u32) -> *mut StereoDsp {
    boundary(|| {
        StereoDsp::new(rate).map_or(std::ptr::null_mut(), |dsp| Box::into_raw(Box::new(dsp)))
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_options(
    dsp: *mut StereoDsp,
    route: u32,
    width: f32,
    compression: f32,
    crossfeed: f32,
    enabled: u32,
) -> u32 {
    boundary(|| {
        unsafe { dsp.as_mut() }
            .is_some_and(|dsp| dsp.options(route, width, compression, crossfeed, enabled != 0))
            as u32
    })
}

/// Mede frames estéreo fora do callback. O chamador fornece 32 valores para a saída.
/// O buffer contém PCM intercalado em ordem SMPTE e comporta pelo menos
/// `frames * max(channels, 2)` amostras. A saída estéreo ocupa o início.
/// Grava primárias, transferência, matriz, faixa e metadados estáticos da trilha pedida.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_av_color(
    bytes: *const u8,
    size: usize,
    track: usize,
    output: *mut [u32; 5],
) -> u32 {
    boundary(|| {
        if bytes.is_null()
            || output.is_null()
            || size == 0
            || size > crate::video_color::READ_LIMIT
            || track >= 64
        {
            return 0;
        }
        let source = unsafe { slice::from_raw_parts(bytes, size) };
        let Some(color) = crate::video_color::read(source, track) else {
            return 0;
        };
        unsafe { output.write(color) };
        1
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_tag_gain(bytes: *const u8, size: usize) -> f32 {
    if bytes.is_null() || size == 0 || size > crate::audio_tags::READ_LIMIT {
        return f32::NAN;
    }
    std::panic::catch_unwind(|| {
        crate::audio_tags::gain_db(unsafe { slice::from_raw_parts(bytes, size) })
    })
    .ok()
    .flatten()
    .unwrap_or(f32::NAN)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_mixdown(
    buffer: *mut f32,
    frames: usize,
    channels: usize,
    center: f32,
    lfe: f32,
) -> u32 {
    boundary(|| {
        let Some(mix) = crate::mixdown::StereoMix::new(channels, center, lfe) else {
            return 0;
        };
        if buffer.is_null() || frames == 0 || frames > crate::tempo::BLOCK {
            return 0;
        }
        let samples = unsafe { slice::from_raw_parts_mut(buffer, frames * channels.max(2)) };
        mix.in_place(samples, frames) as u32
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_fade(
    pcm: *mut f32,
    frames: usize,
    channels: usize,
    position: f64,
    step: f64,
    duration: f64,
    fade_in: f64,
    fade_out: f64,
) {
    if !pcm.is_null() && frames <= crate::tempo::BLOCK && (1..=8).contains(&channels) {
        let pcm = unsafe { slice::from_raw_parts_mut(pcm, frames * channels) };
        crate::audio_fade::Fades {
            duration,
            fade_in,
            fade_out,
        }
        .apply(pcm, channels, position, step);
    }
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_spectrum(
    frames: *const [f32; 2],
    count: usize,
    output: *mut f32,
) -> u32 {
    boundary(|| {
        if !(crate::meters::WINDOW..=BLOCK).contains(&count)
            || frames.is_null()
            || !frames.is_aligned()
            || output.is_null()
            || !output.is_aligned()
        {
            return 0;
        }
        let values = crate::meters::spectrum(unsafe { slice::from_raw_parts(frames, count) });
        unsafe { std::ptr::copy_nonoverlapping(values.as_ptr(), output, values.len()) };
        1
    })
}

// DSP handles are exclusive to one serialized caller until dropped.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_band(dsp: *mut StereoDsp, band: usize, db: f32) -> u32 {
    boundary(|| unsafe { dsp.as_mut() }.is_some_and(|dsp| dsp.set_band(band, db)) as u32)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_gain(dsp: *mut StereoDsp, db: f32, balance: f32) -> u32 {
    boundary(|| unsafe { dsp.as_mut() }.is_some_and(|dsp| dsp.set_gain(db, balance)) as u32)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_flush(dsp: *mut StereoDsp) {
    boundary(|| {
        if let Some(dsp) = unsafe { dsp.as_mut() } {
            dsp.flush();
        }
    });
}

/// The caller provides `count` writable stereo frames, then two writable meter floats.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_process(
    dsp: *mut StereoDsp,
    frames: *mut [f32; 2],
    count: usize,
) -> u32 {
    boundary(|| {
        let Some(dsp) = (unsafe { dsp.as_mut() }) else {
            return 0;
        };
        if !(1..=8191).contains(&count) || frames.is_null() || !frames.is_aligned() {
            return 0;
        }
        // SAFETY: the frame allocation is exclusive, aligned and followed by space for the meters.
        let buffer = unsafe { slice::from_raw_parts_mut(frames, count + 1) };
        let (audio, meters) = buffer.split_at_mut(count);
        meters[0] = dsp.process(audio);
        1
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_dsp_drop(dsp: *mut StereoDsp) {
    boundary(|| {
        if !dsp.is_null() {
            // SAFETY: the caller transfers its unique live handle and does not use it again.
            drop(unsafe { Box::from_raw(dsp) });
        }
    });
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_session_new() -> *mut Session {
    boundary(|| Box::into_raw(Box::new(Session::default())))
}

/// The session is owned by a serialized adapter. Its handle must be live for this call.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_session_command(
    session: *mut Session,
    operation: u32,
    generation: u32,
    value: i64,
) -> i64 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: the adapter serializes access and owns the live handle.
        unsafe { session.as_mut() }.map_or(REJECTED, |session| {
            session.command(operation, generation, value)
        })
    }))
    .unwrap_or(REJECTED)
}

/// Release the unique handle once, with no commands in flight.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_session_drop(session: *mut Session) {
    boundary(|| {
        if !session.is_null() {
            // SAFETY: the adapter transfers ownership of the original handle.
            drop(unsafe { Box::from_raw(session) });
        }
    });
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_proto_new() -> *mut Protocol {
    boundary(|| Box::into_raw(Box::new(Protocol::default())))
}

/// Executes one bounded JSON request and returns an owned UTF-8 response.
#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_proto_request(
    protocol: *mut Protocol,
    input: *const u8,
    len: usize,
) -> *mut Vec<u8> {
    boundary(|| {
        if input.is_null() || len > MAX_PROTOCOL_BYTES {
            return std::ptr::null_mut();
        }
        let Some(protocol) = (unsafe { protocol.as_mut() }) else {
            return std::ptr::null_mut();
        };
        // SAFETY: the adapter keeps the input readable and the protocol handle exclusive.
        let input = unsafe { slice::from_raw_parts(input, len) };
        Box::into_raw(Box::new(protocol.execute(input).into_bytes()))
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_proto_response_bytes(response: *const Vec<u8>) -> *const u8 {
    // SAFETY: the caller keeps the unique response alive during this call.
    unsafe { response.as_ref() }.map_or(std::ptr::null(), |response| response.as_ptr())
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_proto_response_length(response: *const Vec<u8>) -> usize {
    // SAFETY: the caller keeps the unique response alive during this call.
    unsafe { response.as_ref() }.map_or(0, Vec::len)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_proto_response_drop(response: *mut Vec<u8>) {
    if !response.is_null() {
        // SAFETY: ownership of the response transfers back exactly once.
        drop(unsafe { Box::from_raw(response) });
    }
}

#[unsafe(no_mangle)]
extern "C" fn slt_player_proto_capabilities(platform: u32, backend: u32) -> *mut Vec<u8> {
    boundary(|| {
        let platform = match platform {
            1 => "windows",
            2 => "android",
            3 => "web",
            4 => "plugin",
            _ => return std::ptr::null_mut(),
        };
        let backend = match backend {
            1 => "system",
            2 => "media-foundation",
            3 => "media-codec",
            4 => "html-media",
            5 => "webcodecs",
            6 => "native",
            _ => return std::ptr::null_mut(),
        };
        crate::capabilities::capabilities(platform, backend).map_or(std::ptr::null_mut(), |set| {
            serde_json::to_vec(&set)
                .map_or(std::ptr::null_mut(), |json| Box::into_raw(Box::new(json)))
        })
    })
}

#[unsafe(no_mangle)]
unsafe extern "C" fn slt_player_proto_drop(protocol: *mut Protocol) {
    boundary(|| {
        if !protocol.is_null() {
            // SAFETY: the adapter releases its unique protocol handle after cancelling requests.
            drop(unsafe { Box::from_raw(protocol) });
        }
    });
}

#[cfg(target_os = "android")]
mod android {
    use super::*;

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_readChapters(
        env: JNIEnv,
        _class: JClass,
        bytes: JByteArray,
        matroska: jni::sys::jboolean,
    ) -> jni::sys::jbyteArray {
        boundary(|| {
            if !matches!(env.get_array_length(&bytes), Ok(length) if length >= 0 && length as usize <= crate::chapters::WINDOW)
            {
                return std::ptr::null_mut();
            }
            env.convert_byte_array(bytes)
                .ok()
                .and_then(|bytes| {
                    env.byte_array_from_slice(&crate::chapters::read(&bytes, matroska != 0))
                        .ok()
                })
                .map_or(std::ptr::null_mut(), JByteArray::into_raw)
        })
    }
    use jni::{
        JNIEnv,
        objects::{JByteArray, JClass},
        sys::{jboolean, jint, jlong},
    };

    #[cfg(feature = "documents")]
    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_documentPreview(
        env: JNIEnv,
        _class: JClass,
        bytes: JByteArray,
    ) -> jni::sys::jstring {
        boundary(|| {
            use crate::document::{MAX_INPUT_BYTES, preview};
            let text = (|| {
                let length = usize::try_from(env.get_array_length(&bytes).ok()?).ok()?;
                if !(1..=MAX_INPUT_BYTES).contains(&length) {
                    return None;
                }
                preview(&env.convert_byte_array(&bytes).ok()?)
            })();
            text.and_then(|text| env.new_string(text).ok())
                .map_or(std::ptr::null_mut(), |value| value.into_raw())
        })
    }

    #[cfg(feature = "text-tools")]
    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_textTool(
        env: JNIEnv,
        _class: JClass,
        op: jint,
        text: JByteArray,
        arg: JByteArray,
    ) -> jni::sys::jbyteArray {
        boundary(|| {
            use crate::text_tools::{MAX_TEXT_BYTES, run};
            let result = (|| {
                for array in [&text, &arg] {
                    let length = usize::try_from(env.get_array_length(array).ok()?).ok()?;
                    if length > MAX_TEXT_BYTES {
                        return None;
                    }
                }
                run(
                    u32::try_from(op).ok()?,
                    &env.convert_byte_array(&text).ok()?,
                    &env.convert_byte_array(&arg).ok()?,
                )
            })();
            result
                .and_then(|bytes| env.byte_array_from_slice(&bytes).ok())
                .map_or(std::ptr::null_mut(), |array| array.into_raw())
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_legacyDecode(
        env: JNIEnv,
        _class: JClass,
        encoding: jint,
        bytes: JByteArray,
    ) -> jni::sys::jstring {
        boundary(|| {
            use crate::encoding::{Legacy, MAX_LEGACY_BYTES};
            let text = (|| {
                let encoding = Legacy::from_id(u32::try_from(encoding).ok()?)?;
                let length = usize::try_from(env.get_array_length(&bytes).ok()?).ok()?;
                if length > MAX_LEGACY_BYTES {
                    return None;
                }
                encoding.decode(&env.convert_byte_array(&bytes).ok()?)
            })();
            text.and_then(|text| env.new_string(text).ok())
                .map_or(std::ptr::null_mut(), |value| value.into_raw())
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_legacyEncode(
        mut env: JNIEnv,
        _class: JClass,
        encoding: jint,
        text: jni::objects::JString,
    ) -> jni::sys::jbyteArray {
        boundary(|| {
            use crate::encoding::Legacy;
            let bytes = (|| {
                let encoding = Legacy::from_id(u32::try_from(encoding).ok()?)?;
                let text: String = env.get_string(&text).ok()?.into();
                encoding.encode(&text)
            })();
            bytes
                .and_then(|bytes| env.byte_array_from_slice(&bytes).ok())
                .map_or(std::ptr::null_mut(), |array| array.into_raw())
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_probe(
        env: JNIEnv,
        _class: JClass,
        bytes: JByteArray,
        complete: jboolean,
    ) -> jint {
        boundary(|| {
            let Ok(length) = env.get_array_length(&bytes) else {
                return 0;
            };
            if length as usize > MAX_PROBE_BYTES {
                return 0;
            }
            env.convert_byte_array(bytes)
                .map_or(0, |bytes| sniff(&bytes, complete != 0) as jint)
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_sessionCreate(
        _env: JNIEnv,
        _class: JClass,
    ) -> jlong {
        slt_player_session_new() as usize as jlong
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_sessionCommand(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
        operation: jint,
        generation: jlong,
        value: jlong,
    ) -> jlong {
        let Ok(generation) = u32::try_from(generation) else {
            return REJECTED;
        };
        // SAFETY: Kotlin owns the handle on the service's main looper.
        unsafe {
            slt_player_session_command(
                handle as usize as *mut Session,
                operation as u32,
                generation,
                value,
            )
        }
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_sessionDestroy(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
    ) {
        // SAFETY: the service releases its unique handle after cancelling callbacks.
        unsafe { slt_player_session_drop(handle as usize as *mut Session) };
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_protocolCreate(
        _env: JNIEnv,
        _class: JClass,
    ) -> jlong {
        slt_player_proto_new() as usize as jlong
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_protocolExecute(
        mut env: JNIEnv,
        _class: JClass,
        handle: jlong,
        request: jni::objects::JString,
    ) -> jni::sys::jstring {
        boundary(|| {
            let result = (|| {
                let request: String = env.get_string(&request).ok()?.into();
                if request.len() > MAX_PROTOCOL_BYTES {
                    return None;
                }
                // SAFETY: Kotlin serializes access to this live handle.
                let response = unsafe {
                    slt_player_proto_request(
                        handle as usize as *mut Protocol,
                        request.as_ptr(),
                        request.len(),
                    )
                };
                if response.is_null() {
                    return None;
                }
                // SAFETY: this function owns the returned response until copied and dropped.
                unsafe {
                    let bytes = slice::from_raw_parts(
                        slt_player_proto_response_bytes(response),
                        slt_player_proto_response_length(response),
                    );
                    let text = std::str::from_utf8(bytes).ok()?.to_owned();
                    slt_player_proto_response_drop(response);
                    Some(text)
                }
            })();
            result
                .and_then(|text| env.new_string(text).ok())
                .map_or(std::ptr::null_mut(), |value| value.into_raw())
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_protocolCapabilities(
        env: JNIEnv,
        _class: JClass,
        platform: jint,
        backend: jint,
    ) -> jni::sys::jstring {
        boundary(|| {
            let response = slt_player_proto_capabilities(platform as u32, backend as u32);
            if response.is_null() {
                return std::ptr::null_mut();
            }
            // SAFETY: this function owns the response until copied and dropped.
            let text = unsafe {
                let bytes = slice::from_raw_parts(
                    slt_player_proto_response_bytes(response),
                    slt_player_proto_response_length(response),
                );
                let text = std::str::from_utf8(bytes).ok().map(str::to_owned);
                slt_player_proto_response_drop(response);
                text
            };
            text.and_then(|text| env.new_string(text).ok())
                .map_or(std::ptr::null_mut(), |value| value.into_raw())
        })
    }

    #[unsafe(no_mangle)]
    extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_protocolDestroy(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
    ) {
        // SAFETY: Kotlin releases the unique handle after cancelling requests.
        unsafe { slt_player_proto_drop(handle as usize as *mut Protocol) };
    }
}
