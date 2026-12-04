use std::sync::Mutex;

use jni::objects::{JByteArray, JClass, JLongArray};
use jni::sys::{jbyteArray, jint, jintArray, jlong};
use jni::JNIEnv;

use crate::buffer::{BufferStatus, ExportSnapshot, RollingBuffer};
use crate::config::Config;
use crate::segment::flags::{
    BUFFER_FLAG_CODEC_CONFIG, BUFFER_FLAG_END_OF_STREAM, BUFFER_FLAG_KEY_FRAME,
};

/// Global state: the rolling buffer and active export snapshot.
///
/// Global lock invariant: never acquire `BUFFER` while holding `EXPORT`.
/// Only `begin_export_in` acquires both locks at once, strictly in the order `BUFFER` -> `EXPORT`.
static BUFFER: Mutex<Option<RollingBuffer>> = Mutex::new(None);
static EXPORT: Mutex<Option<ExportSnapshot>> = Mutex::new(None);

/// Supported MediaCodec flags accepted across the JNI boundary.
const KNOWN_MEDIA_CODEC_FLAGS: u32 =
    BUFFER_FLAG_KEY_FRAME | BUFFER_FLAG_CODEC_CONFIG | BUFFER_FLAG_END_OF_STREAM;

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

fn with_buffer<F, R>(f: F) -> R
where
    F: FnOnce(&mut RollingBuffer) -> R,
    R: Default,
{
    let mut guard = BUFFER.lock().unwrap();
    match guard.as_mut() {
        Some(buf) => f(buf),
        None => {
            log::error!("RollingBuffer not initialized");
            R::default()
        }
    }
}

fn encode_status(s: &BufferStatus) -> [i32; 4] {
    [
        s.state as i32,
        s.duration_ms.clamp(0, i32::MAX as i64) as i32,
        s.segment_count.min(i32::MAX as usize) as i32,
        s.total_bytes.min(i32::MAX as usize) as i32,
    ]
}

fn parse_jni_flags(flags: jint) -> Option<u32> {
    if flags < 0 {
        return None;
    }
    Some((flags as u32) & KNOWN_MEDIA_CODEC_FLAGS)
}

fn parse_log_level(level: jint) -> Option<log::LevelFilter> {
    match level {
        0 => Some(log::LevelFilter::Off),
        1 => Some(log::LevelFilter::Error),
        2 => Some(log::LevelFilter::Warn),
        3 => Some(log::LevelFilter::Info),
        4 => Some(log::LevelFilter::Debug),
        5 => Some(log::LevelFilter::Trace),
        _ => None,
    }
}

fn init_buffer_in(
    slot: &Mutex<Option<RollingBuffer>>,
    max_duration_sec: jint,
) -> Result<(), &'static str> {
    let config = Config::try_new(max_duration_sec)?;
    log::info!(
        "Initializing RollingBuffer: max_duration={}s",
        max_duration_sec
    );
    let mut guard = slot.lock().unwrap();
    *guard = Some(RollingBuffer::new(config));
    Ok(())
}

fn update_config_in(
    slot: &Mutex<Option<RollingBuffer>>,
    max_duration_sec: jint,
) -> Result<(), &'static str> {
    let mut guard = slot.lock().unwrap();
    let buf = guard.as_mut().ok_or("RollingBuffer not initialized")?;
    buf.try_update_config(max_duration_sec)
}

fn begin_export_in(
    buffer_slot: &Mutex<Option<RollingBuffer>>,
    export_slot: &Mutex<Option<ExportSnapshot>>,
    duration_sec: jint,
) -> Result<i32, &'static str> {
    let mut guard = buffer_slot.lock().unwrap();
    let buf = guard.as_mut().ok_or("RollingBuffer not initialized")?;

    let mut export_guard = export_slot.lock().unwrap();
    if export_guard.is_some() {
        return Err("Export already in progress");
    }

    let snapshot = buf.try_snapshot_for_export(duration_sec)?;
    let frame_count = snapshot.total_frames();
    if frame_count == 0 {
        return Err("Export requested but buffer has no video frames");
    }

    log::info!(
        "Export started: {} video frames, {} audio frames",
        frame_count,
        snapshot.total_audio_frames()
    );
    *export_guard = Some(snapshot);

    Ok(frame_count.min(i32::MAX as usize) as i32)
}

fn end_export_in(
    buffer_slot: &Mutex<Option<RollingBuffer>>,
    export_slot: &Mutex<Option<ExportSnapshot>>,
) {
    // Release EXPORT lock before acquiring BUFFER to preserve global lock order (never EXPORT -> BUFFER).
    {
        let mut export_guard = export_slot.lock().unwrap();
        *export_guard = None;
    }

    let mut guard = buffer_slot.lock().unwrap();
    if let Some(buf) = guard.as_mut() {
        buf.finish_export();
    } else {
        log::error!("RollingBuffer not initialized");
    }
}

// ---------------------------------------------------------------------------
// JNI exports
// ---------------------------------------------------------------------------

/// Initialize the native rolling buffer.
///
/// Must be called once before any other native method.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeInit(
    _env: JNIEnv,
    _class: JClass,
    max_duration_sec: jint,
) {
    // Initialize Android logger on first call.
    #[cfg(target_os = "android")]
    {
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Debug)
                .with_tag("ReplayCore"),
        );
    }

    if let Err(msg) = init_buffer_in(&BUFFER, max_duration_sec) {
        log::error!(
            "Invalid nativeInit duration ({}s): {}",
            max_duration_sec,
            msg
        );
    }
}

/// Push an encoded video frame into the rolling buffer.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativePushFrame(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
    presentation_time_us: jlong,
    flags: jint,
) {
    let Some(valid_flags) = parse_jni_flags(flags) else {
        log::warn!("Ignoring video frame with negative JNI flags: {}", flags);
        return;
    };

    // Convert Java byte array to Rust Vec<u8>.
    let data_vec = match env.convert_byte_array(&data) {
        Ok(v) => v,
        Err(e) => {
            log::error!("Failed to convert byte array: {}", e);
            return;
        }
    };

    with_buffer(|buf| {
        buf.push_frame(data_vec, presentation_time_us, valid_flags);
    });
}

/// Push an encoded audio frame (AAC) into the rolling buffer.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativePushAudioFrame(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
    presentation_time_us: jlong,
    flags: jint,
) {
    let Some(valid_flags) = parse_jni_flags(flags) else {
        log::warn!("Ignoring audio frame with negative JNI flags: {}", flags);
        return;
    };

    let data_vec = match env.convert_byte_array(&data) {
        Ok(v) => v,
        Err(e) => {
            log::error!("Failed to convert audio byte array: {}", e);
            return;
        }
    };

    with_buffer(|buf| {
        buf.push_audio_frame(data_vec, presentation_time_us, valid_flags);
    });
}

/// Get the current buffer duration in milliseconds.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetBufferDurationMs(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    with_buffer(|buf| buf.buffer_duration_ms())
}

/// Get buffer status as an int array: [state, durationMs, segmentCount, totalBytes].
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetBufferStatus(
    env: JNIEnv,
    _class: JClass,
) -> jintArray {
    let status = with_buffer(|buf| encode_status(&buf.status()));

    let result = match env.new_int_array(4) {
        Ok(arr) => arr,
        Err(e) => {
            log::error!("Failed to create int array: {}", e);
            return std::ptr::null_mut();
        }
    };
    if let Err(e) = env.set_int_array_region(&result, 0, &status) {
        log::error!("Failed to set int array region: {}", e);
        return std::ptr::null_mut();
    }
    result.into_raw()
}

/// Begin an export: snapshot the buffer and return the number of video frames.
///
/// Returns -1 if the buffer is empty, uninitialized, an export is active, or duration is invalid.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeBeginExport(
    _env: JNIEnv,
    _class: JClass,
    duration_sec: jint,
) -> jint {
    match begin_export_in(&BUFFER, &EXPORT, duration_sec) {
        Ok(count) => count,
        Err(msg) => {
            log::warn!("nativeBeginExport({}) rejected: {}", duration_sec, msg);
            -1
        }
    }
}

/// Get a single export video frame by index.
///
/// `out_info` is a long array of length 2: [presentationTimeUs, flags].
/// Returns the frame data as a byte array, or null if index is out of bounds.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetExportFrame(
    env: JNIEnv,
    _class: JClass,
    index: jint,
    out_info: JLongArray,
) -> jbyteArray {
    if index < 0 {
        log::warn!("Negative export frame index {}", index);
        return std::ptr::null_mut();
    }

    let export_guard = EXPORT.lock().unwrap();
    let snapshot = match export_guard.as_ref() {
        Some(s) => s,
        None => {
            log::error!("No active export");
            return std::ptr::null_mut();
        }
    };

    match snapshot.get_frame(index as usize) {
        Some((data, pts_us, flags)) => {
            let info = [pts_us, flags as i64];
            if let Err(e) = env.set_long_array_region(&out_info, 0, &info) {
                log::error!("Failed to write out_info: {}", e);
                return std::ptr::null_mut();
            }

            match env.byte_array_from_slice(data) {
                Ok(arr) => arr.into_raw(),
                Err(e) => {
                    log::error!("Failed to create byte array: {}", e);
                    std::ptr::null_mut()
                }
            }
        }
        None => {
            log::warn!("Export frame index {} out of bounds", index);
            std::ptr::null_mut()
        }
    }
}

/// Get the video codec config data (SPS/PPS) for the export.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetExportCodecConfig(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let export_guard = EXPORT.lock().unwrap();
    let snapshot = match export_guard.as_ref() {
        Some(s) => s,
        None => {
            log::error!("No active export");
            return std::ptr::null_mut();
        }
    };

    match snapshot.codec_config() {
        Some(data) => match env.byte_array_from_slice(data) {
            Ok(arr) => arr.into_raw(),
            Err(e) => {
                log::error!("Failed to create codec config byte array: {}", e);
                std::ptr::null_mut()
            }
        },
        None => {
            log::warn!("No codec config available");
            std::ptr::null_mut()
        }
    }
}

/// Get the number of audio frames in the active export snapshot.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetExportAudioFrameCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    let export_guard = EXPORT.lock().unwrap();
    match export_guard.as_ref() {
        Some(s) => s.total_audio_frames().min(i32::MAX as usize) as jint,
        None => 0,
    }
}

/// Get a single export audio frame by index.
///
/// `out_info` is a long array of length 2: [presentationTimeUs, flags].
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetExportAudioFrame(
    env: JNIEnv,
    _class: JClass,
    index: jint,
    out_info: JLongArray,
) -> jbyteArray {
    if index < 0 {
        log::warn!("Negative export audio frame index {}", index);
        return std::ptr::null_mut();
    }

    let export_guard = EXPORT.lock().unwrap();
    let snapshot = match export_guard.as_ref() {
        Some(s) => s,
        None => {
            log::error!("No active export");
            return std::ptr::null_mut();
        }
    };

    match snapshot.get_audio_frame(index as usize) {
        Some((data, pts_us, flags)) => {
            let info = [pts_us, flags as i64];
            if let Err(e) = env.set_long_array_region(&out_info, 0, &info) {
                log::error!("Failed to write audio out_info: {}", e);
                return std::ptr::null_mut();
            }

            match env.byte_array_from_slice(data) {
                Ok(arr) => arr.into_raw(),
                Err(e) => {
                    log::error!("Failed to create audio byte array: {}", e);
                    std::ptr::null_mut()
                }
            }
        }
        None => {
            log::warn!("Export audio frame index {} out of bounds", index);
            std::ptr::null_mut()
        }
    }
}

/// Get the audio codec config data (AAC AudioSpecificConfig / csd-0).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeGetExportAudioCodecConfig(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let export_guard = EXPORT.lock().unwrap();
    let snapshot = match export_guard.as_ref() {
        Some(s) => s,
        None => {
            log::error!("No active export");
            return std::ptr::null_mut();
        }
    };

    match snapshot.audio_codec_config() {
        Some(data) => match env.byte_array_from_slice(data) {
            Ok(arr) => arr.into_raw(),
            Err(e) => {
                log::error!("Failed to create audio codec config byte array: {}", e);
                std::ptr::null_mut()
            }
        },
        None => std::ptr::null_mut(),
    }
}

/// End the current export and free the snapshot.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeEndExport(
    _env: JNIEnv,
    _class: JClass,
) {
    end_export_in(&BUFFER, &EXPORT);
    log::info!("Export completed");
}

/// Update the maximum replay duration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeUpdateConfig(
    _env: JNIEnv,
    _class: JClass,
    max_duration_sec: jint,
) {
    match update_config_in(&BUFFER, max_duration_sec) {
        Ok(()) => log::info!("Config updated: max_duration={}s", max_duration_sec),
        Err(msg) => log::error!("nativeUpdateConfig({}) rejected: {}", max_duration_sec, msg),
    }
}

/// Destroy the native buffer and free all memory.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
) {
    let mut export_guard = EXPORT.lock().unwrap();
    *export_guard = None;
    drop(export_guard);

    let mut guard = BUFFER.lock().unwrap();
    *guard = None;

    log::info!("Native buffer destroyed");
}

/// Set the native log level. 0=Off, 1=Error, 2=Warn, 3=Info, 4=Debug, 5=Trace.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ccchanged_instantreplay_bridge_NativeBridge_nativeSetLogLevel(
    _env: JNIEnv,
    _class: JClass,
    level: jint,
) {
    match parse_log_level(level) {
        Some(filter) => {
            log::set_max_level(filter);
            log::info!("Native log level set to: {:?}", filter);
        }
        None => {
            log::warn!("Ignoring out-of-range native log level: {}", level);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::buffer::BufferState;
    use std::sync::Arc;
    use std::thread;

    fn setup_populated_buffer(slot: &Mutex<Option<RollingBuffer>>) {
        init_buffer_in(slot, 60).unwrap();
        let mut guard = slot.lock().unwrap();
        let buf = guard.as_mut().unwrap();
        buf.push_frame(vec![0xAA; 1024], 0, BUFFER_FLAG_KEY_FRAME);
        buf.push_frame(vec![0xBB; 512], 33_333, 0);
    }

    #[test]
    fn test_encode_status_clamps_overflowing_fields() {
        let status = BufferStatus {
            state: BufferState::Recording,
            duration_ms: i64::MAX,
            segment_count: usize::MAX,
            total_bytes: usize::MAX,
        };
        assert_eq!(
            encode_status(&status),
            [BufferState::Recording as i32, i32::MAX, i32::MAX, i32::MAX]
        );

        let negative_duration = BufferStatus {
            state: BufferState::Idle,
            duration_ms: -42,
            segment_count: 0,
            total_bytes: 0,
        };
        assert_eq!(
            encode_status(&negative_duration),
            [BufferState::Idle as i32, 0, 0, 0]
        );
    }

    #[test]
    fn test_parse_jni_flags_validation() {
        assert_eq!(parse_jni_flags(-1), None);
        assert_eq!(parse_jni_flags(i32::MIN), None);
        assert_eq!(parse_jni_flags(0), Some(0));
        assert_eq!(
            parse_jni_flags((BUFFER_FLAG_KEY_FRAME | BUFFER_FLAG_CODEC_CONFIG) as i32),
            Some(BUFFER_FLAG_KEY_FRAME | BUFFER_FLAG_CODEC_CONFIG)
        );
        assert_eq!(parse_jni_flags(i32::MAX), Some(KNOWN_MEDIA_CODEC_FLAGS));
    }

    #[test]
    fn test_parse_log_level_rejects_out_of_range() {
        assert_eq!(parse_log_level(0), Some(log::LevelFilter::Off));
        assert_eq!(parse_log_level(1), Some(log::LevelFilter::Error));
        assert_eq!(parse_log_level(2), Some(log::LevelFilter::Warn));
        assert_eq!(parse_log_level(3), Some(log::LevelFilter::Info));
        assert_eq!(parse_log_level(4), Some(log::LevelFilter::Debug));
        assert_eq!(parse_log_level(5), Some(log::LevelFilter::Trace));
        assert_eq!(parse_log_level(-1), None);
        assert_eq!(parse_log_level(i32::MIN), None);
        assert_eq!(parse_log_level(6), None);
        assert_eq!(parse_log_level(i32::MAX), None);
    }

    #[test]
    fn test_jni_duration_validation() {
        let buf_slot: Mutex<Option<RollingBuffer>> = Mutex::new(None);
        let export_slot: Mutex<Option<ExportSnapshot>> = Mutex::new(None);

        assert!(init_buffer_in(&buf_slot, 0).is_err());
        assert!(init_buffer_in(&buf_slot, -10).is_err());
        assert!(init_buffer_in(&buf_slot, 3601).is_err());
        assert!(buf_slot.lock().unwrap().is_none());

        setup_populated_buffer(&buf_slot);
        assert!(update_config_in(&buf_slot, 0).is_err());
        assert!(update_config_in(&buf_slot, -5).is_err());
        assert!(update_config_in(&buf_slot, 3601).is_err());
        assert!(update_config_in(&buf_slot, 1).is_ok());
        assert!(update_config_in(&buf_slot, 3600).is_ok());

        assert!(begin_export_in(&buf_slot, &export_slot, 0).is_err());
        assert!(begin_export_in(&buf_slot, &export_slot, -1).is_err());
        assert!(export_slot.lock().unwrap().is_none());
    }

    #[test]
    fn test_second_begin_export_rejected_while_active() {
        let buf_slot: Mutex<Option<RollingBuffer>> = Mutex::new(None);
        let export_slot: Mutex<Option<ExportSnapshot>> = Mutex::new(None);
        setup_populated_buffer(&buf_slot);

        let first = begin_export_in(&buf_slot, &export_slot, 60).unwrap();
        assert_eq!(first, 2);

        // Push another segment while export is active; overlapping begin_export must fail.
        {
            let mut guard = buf_slot.lock().unwrap();
            guard
                .as_mut()
                .unwrap()
                .push_frame(vec![0xAA; 1024], 1_000_000, BUFFER_FLAG_KEY_FRAME);
        }
        assert!(begin_export_in(&buf_slot, &export_slot, 60).is_err());
        assert_eq!(export_slot.lock().unwrap().as_ref().unwrap().total_frames(), 2);

        end_export_in(&buf_slot, &export_slot);
        assert!(export_slot.lock().unwrap().is_none());

        // A new export succeeds once the previous export ends.
        let second = begin_export_in(&buf_slot, &export_slot, 60).unwrap();
        assert_eq!(second, 3);
    }

    #[test]
    fn test_concurrent_begin_and_end_export_no_deadlock() {
        let buf_slot = Arc::new(Mutex::new(None));
        let export_slot = Arc::new(Mutex::new(None));
        setup_populated_buffer(&buf_slot);

        let b1 = Arc::clone(&buf_slot);
        let e1 = Arc::clone(&export_slot);
        let t1 = thread::spawn(move || {
            for _ in 0..500 {
                let _ = begin_export_in(&b1, &e1, 60);
            }
        });

        let b2 = Arc::clone(&buf_slot);
        let e2 = Arc::clone(&export_slot);
        let t2 = thread::spawn(move || {
            for _ in 0..500 {
                end_export_in(&b2, &e2);
            }
        });

        t1.join().expect("begin thread panicked");
        t2.join().expect("end thread panicked");
        end_export_in(&buf_slot, &export_slot);
    }
}
