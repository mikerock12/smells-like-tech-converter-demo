use crate::{
    dsp::StereoDsp,
    mixdown::StereoMix,
    playback_pcm::PlaybackPcm,
    tempo::{BLOCK, Pitch},
};
use jni::objects::JByteArray;
use jni::{
    JNIEnv,
    objects::{JByteBuffer, JClass},
    sys::{jfloat, jint, jlong},
};
use std::slice;

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioSpectrum(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
) -> jni::sys::jfloatArray {
    let (Ok(address), Ok(capacity)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) else {
        return std::ptr::null_mut();
    };
    const FRAMES: usize = crate::meters::WINDOW;
    if capacity < FRAMES * 4 {
        return std::ptr::null_mut();
    }
    let input = unsafe { slice::from_raw_parts(address, FRAMES * 4) };
    let mut stereo = [[0.; 2]; FRAMES];
    for (frame, bytes) in stereo.iter_mut().zip(input.chunks_exact(4)) {
        frame[0] = f32::from(i16::from_ne_bytes([bytes[0], bytes[1]])) / 32768.;
        frame[1] = f32::from(i16::from_ne_bytes([bytes[2], bytes[3]])) / 32768.;
    }
    let values = crate::meters::spectrum(&stereo);
    let Ok(output) = env.new_float_array(values.len() as jint) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&output, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    output.into_raw()
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioTagGain(
    env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jfloat {
    if !env
        .get_array_length(&bytes)
        .is_ok_and(|length| length as usize <= crate::audio_tags::READ_LIMIT)
    {
        return f32::NAN;
    }
    env.convert_byte_array(&bytes)
        .ok()
        .and_then(|bytes| crate::audio_tags::gain_db(&bytes))
        .unwrap_or(f32::NAN)
}

struct Audio {
    tempo: PlaybackPcm,
    dsp: StereoDsp,
    channels: usize,
    mix: StereoMix,
    source: Vec<f32>,
    stereo: Vec<[f32; 2]>,
    output: Vec<[f32; 2]>,
    render: Vec<f32>,
    meters: [f32; 2],
}

fn audio(handle: jlong) -> Option<&'static mut Audio> {
    // Cada instância pertence exclusivamente à fila serial do AudioProcessor.
    unsafe { (handle as *mut Audio).as_mut() }
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioCreate(
    _env: JNIEnv,
    _class: JClass,
    rate: jint,
    output_rate: jint,
    channels: jint,
    speed: jfloat,
    pitch: jfloat,
) -> jlong {
    if !matches!(channels, 1 | 2 | 3 | 4 | 5 | 6 | 8)
        || !(0.25..=4.).contains(&speed)
        || !pitch.is_finite()
        || pitch <= 0.
    {
        return 0;
    }
    let pitch = if pitch == 1. {
        Pitch::Preserve
    } else if (pitch - speed).abs() < 1e-6 {
        Pitch::FollowTempo
    } else {
        Pitch::Independent(12. * f64::from(pitch).log2().clamp(-12.5 / 12., 12.5 / 12.))
    };
    let Some(tempo) = PlaybackPcm::new(rate as u32, output_rate as u32, 2, f64::from(speed), pitch)
    else {
        return 0;
    };
    let sample_rate = if output_rate == 0 { rate } else { output_rate };
    let Some(dsp) = StereoDsp::new(sample_rate as u32) else {
        return 0;
    };
    let channels = channels as usize;
    Box::into_raw(Box::new(Audio {
        tempo,
        dsp,
        channels,
        mix: StereoMix::new(channels, 1., 0.).unwrap(),
        source: vec![0.; BLOCK * channels],
        stereo: vec![[0.; 2]; BLOCK],
        output: vec![[0.; 2]; BLOCK],
        render: vec![0.; BLOCK * 2],
        meters: [0.; 2],
    })) as jlong
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioPush(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    buffer: JByteBuffer,
    offset: jint,
    frames: jint,
) -> jint {
    let Some(audio) = audio(handle) else { return 0 };
    if offset < 0 || !(1..=BLOCK as i32).contains(&frames) {
        return 0;
    }
    let frames = frames as usize;
    let length = frames * audio.channels * 2;
    let (Ok(address), Ok(capacity)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) else {
        return 0;
    };
    if offset as usize + length > capacity {
        return 0;
    }
    // O buffer de entrada do Media3 continua com o chamador durante a cópia.
    let bytes = unsafe { slice::from_raw_parts(address.add(offset as usize), length) };
    for (sample, bytes) in audio.source.iter_mut().zip(bytes.chunks_exact(2)) {
        *sample = f32::from(i16::from_ne_bytes([bytes[0], bytes[1]])) / 32768.;
    }
    if !audio.mix.write(
        &audio.source[..frames * audio.channels],
        &mut audio.stereo[..frames],
    ) {
        return 0;
    }
    for (to, sample) in audio
        .render
        .chunks_exact_mut(2)
        .zip(audio.stereo[..frames].iter())
    {
        to.copy_from_slice(sample);
    }
    audio.tempo.push(&audio.render[..frames * 2]) as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioRead(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    buffer: JByteBuffer,
    position: f64,
    step: f64,
    duration: f64,
    fade_in: f64,
    fade_out: f64,
) -> jint {
    let Some(audio) = audio(handle) else { return 0 };
    let (Ok(address), Ok(capacity)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) else {
        return 0;
    };
    if capacity < BLOCK * 4 {
        return 0;
    }
    let frames = audio.tempo.read(&mut audio.render);
    if frames == 0 {
        return 0;
    }
    for (to, sample) in audio
        .output
        .iter_mut()
        .zip(audio.render[..frames * 2].chunks_exact(2))
    {
        to.copy_from_slice(sample);
    }
    let output = &mut audio.output[..frames];
    audio.meters = audio.dsp.process(output);
    crate::audio_fade::Fades {
        duration,
        fade_in,
        fade_out,
    }
    .apply(output.as_flattened_mut(), 2, position, step);
    let bytes = unsafe { slice::from_raw_parts_mut(address, frames * 4) };
    for (to, sample) in bytes
        .chunks_exact_mut(2)
        .zip(audio.output[..frames].iter().flatten())
    {
        to.copy_from_slice(
            &((sample * 32768.).round().clamp(-32768., 32767.) as i16).to_ne_bytes(),
        );
    }
    frames as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioConfigure(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    route: jint,
    width: jfloat,
    compressor: jfloat,
    crossfeed: jfloat,
    gain: jfloat,
    balance: jfloat,
    enabled: jni::sys::jboolean,
) {
    if let Some(audio) = audio(handle) {
        audio
            .dsp
            .options(route as u32, width, compressor, crossfeed, enabled != 0);
        audio.dsp.set_gain(gain, balance);
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioMix(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    center: jfloat,
    lfe: jfloat,
) {
    if let Some(audio) = audio(handle)
        && let Some(mix) = StereoMix::new(audio.channels, center, lfe)
    {
        audio.mix = mix;
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioBand(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    band: jint,
    gain: jfloat,
) {
    if let Some(audio) = audio(handle) {
        audio.dsp.set_band(band as usize, gain);
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioMeters(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    meter: jint,
) -> jfloat {
    audio(handle)
        .and_then(|audio| audio.meters.get(meter as usize))
        .copied()
        .unwrap_or_default()
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioFinish(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(audio) = audio(handle) {
        audio.tempo.finish();
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_br_com_smellsliketech_converter_player_PlayerNative_audioDrop(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Audio) });
    }
}
