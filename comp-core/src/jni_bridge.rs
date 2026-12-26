//! Zero-copy JNI bindings exported for `com.rustcomp.camera.bridge.NativeCompEngine`.
//!
//! Enabled only with `--features android`. All entry points guard against null pointers,
//! buffer overruns, invalid strides/rotations, and panics crossing the FFI boundary.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JClass, JFloatArray, JString};
use jni::sys::{jboolean, jfloat, jfloatArray, jint, jlong, jsize};
use jni::JNIEnv;

use crate::director::{ProposalStyle, SubjectBox, DIRECTOR_OUTPUT_LEN};
use crate::luminance::HISTOGRAM_OUTPUT_LEN;
use crate::lut::CubeLut;
use crate::taste::TASTE_DIM;
use crate::types::{EngineError, FrameView, ImuPose, NormRect, StyleMode, JNI_OUTPUT_LEN};
use crate::CompositionEngine;

const JNI_OK: jint = 0;
const JNI_ERR_HANDLE: jint = -1;
const JNI_ERR_BUFFER: jint = -2;
const JNI_ERR_OUTPUT: jint = -3;
const JNI_ERR_ARGS: jint = -4;
const JNI_ERR_STYLE: jint = -5;
const JNI_ERR_LUT: jint = -6;
const JNI_ERR_PANIC: jint = -99;

/// Allocates a thread-safe `CompositionEngine` instance on the Rust heap and returns its handle.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeCreateEngine(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jlong {
    let result = catch_unwind(|| {
        let engine = Mutex::new(CompositionEngine::new(StyleMode::Minimal));
        Box::into_raw(Box::new(engine)) as jlong
    });
    result.unwrap_or(0)
}

/// Frees a handle previously returned by `nativeCreateEngine`. Safe to call with `0`.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeDestroyEngine(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        drop(Box::from_raw(handle as *mut Mutex<CompositionEngine>));
    }));
}

/// Resets Kalman filters and hysteresis latches (e.g., on camera switch or scene cut).
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeResetStabilizer(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        if let Ok(mut engine) = mutex.lock() {
            engine.reset();
        }
    }));
}

/// Zero-copy analysis of an Android CameraX `YUV_420_888` Y-plane `DirectByteBuffer`.
///
/// Writes `JNI_OUTPUT_LEN` (48) floats into the caller-reused `out_floats` array to avoid
/// per-frame JVM heap allocations. Returns `0` on success or a negative error code.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeAnalyzeYPlane(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    y_buffer: JByteBuffer<'_>,
    width: jint,
    height: jint,
    row_stride: jint,
    pixel_stride: jint,
    rotation_degrees: jint,
    style_mode: jint,
    pitch_deg: jfloat,
    roll_deg: jfloat,
    out_floats: JFloatArray<'_>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return JNI_ERR_HANDLE;
        }
        if y_buffer.is_null() {
            return JNI_ERR_BUFFER;
        }
        if out_floats.is_null() {
            return JNI_ERR_OUTPUT;
        }
        if width <= 0 || height <= 0 || row_stride <= 0 || pixel_stride <= 0 {
            return JNI_ERR_ARGS;
        }
        let style = match u8::try_from(style_mode).ok().and_then(StyleMode::from_u8) {
            Some(s) => s,
            None => return JNI_ERR_STYLE,
        };

        let out_len = match env.get_array_length(&out_floats) {
            Ok(len) if len >= JNI_OUTPUT_LEN as jsize => len as usize,
            _ => return JNI_ERR_OUTPUT,
        };
        let _ = out_len;

        let ptr = match env.get_direct_buffer_address(&y_buffer) {
            Ok(p) if !p.is_null() => p,
            _ => return JNI_ERR_BUFFER,
        };
        let capacity = match env.get_direct_buffer_capacity(&y_buffer) {
            Ok(c) if c > 0 => c,
            _ => return JNI_ERR_BUFFER,
        };

        // Borrow CameraX Y-plane memory directly without copying.
        let slice = unsafe { std::slice::from_raw_parts(ptr, capacity) };
        let frame = match FrameView::new_rotated(
            slice,
            width as usize,
            height as usize,
            row_stride as usize,
            pixel_stride as usize,
            rotation_degrees,
        ) {
            Ok(v) => v,
            Err(EngineError::BufferTooSmall { .. }) => return JNI_ERR_BUFFER,
            Err(_) => return JNI_ERR_ARGS,
        };

        let imu = if pitch_deg.is_finite() && roll_deg.is_finite() {
            Some(ImuPose {
                pitch_deg,
                roll_deg,
                timestamp_ms: 0,
            })
        } else {
            None
        };

        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        let report = match mutex.lock() {
            Ok(mut engine) => {
                engine.set_style(style);
                match engine.analyze(&frame, imu) {
                    Ok(r) => r,
                    Err(EngineError::BufferTooSmall { .. }) => return JNI_ERR_BUFFER,
                    Err(_) => return JNI_ERR_ARGS,
                }
            }
            Err(_) => return JNI_ERR_HANDLE,
        };

        let mut packed = [0.0f32; JNI_OUTPUT_LEN];
        if report.write_jni_floats(&mut packed).is_err() {
            return JNI_ERR_OUTPUT;
        }
        if env.set_float_array_region(&out_floats, 0, &packed).is_err() {
            return JNI_ERR_OUTPUT;
        }
        JNI_OK
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Parses an Adobe/IRIDAS `.cube` 3D LUT from UTF-8 text via `CubeLut::parse_str`.
///
/// Returns `[size, r0, g0, b0, ...]` (`1 + size^3 * 3` floats) ready for direct upload
/// to an OpenGL ES 3.0 `GL_TEXTURE_3D`, or `null` on invalid input.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeParseCubeLut(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    lut_text: JString<'_>,
) -> jfloatArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> jfloatArray {
        if lut_text.is_null() {
            return ptr::null_mut();
        }
        let text: String = match env.get_string(&lut_text) {
            Ok(jstr) => jstr.into(),
            Err(_) => return ptr::null_mut(),
        };
        let lut = match CubeLut::parse_str(&text) {
            Ok(l) => l,
            Err(_) => return ptr::null_mut(),
        };

        let total_floats = 1 + lut.data.len() * 3;
        let mut flat = Vec::with_capacity(total_floats);
        flat.push(lut.size as f32);
        for rgb in &lut.data {
            flat.push(rgb[0]);
            flat.push(rgb[1]);
            flat.push(rgb[2]);
        }

        let arr = match env.new_float_array(total_floats as jsize) {
            Ok(a) => a,
            Err(_) => return ptr::null_mut(),
        };
        if env.set_float_array_region(&arr, 0, &flat).is_err() {
            return ptr::null_mut();
        }
        arr.into_raw()
    }));

    result.unwrap_or(ptr::null_mut())
}

/// In-place RGBA8888 3D LUT baking via tetrahedral interpolation on a `DirectByteBuffer`.
///
/// Matches Android `Bitmap.Config.ARGB_8888` byte order (`R, G, B, A` in memory).
/// Blends graded RGB with original RGB by `intensity.clamp(0.0, 1.0)` and preserves alpha.
/// Returns `0` on success or a negative error code.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeApplyCubeLutRgba(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    rgba_buffer: JByteBuffer<'_>,
    width: jint,
    height: jint,
    lut_rgb: JFloatArray<'_>,
    lut_size: jint,
    intensity: jfloat,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if rgba_buffer.is_null() {
            return JNI_ERR_BUFFER;
        }
        if lut_rgb.is_null() || lut_size < 2 || lut_size > 65 {
            return JNI_ERR_LUT;
        }
        if width <= 0 || height <= 0 || !intensity.is_finite() {
            return JNI_ERR_ARGS;
        }

        let required = match (width as usize)
            .checked_mul(height as usize)
            .and_then(|px| px.checked_mul(4))
        {
            Some(n) => n,
            None => return JNI_ERR_ARGS,
        };

        let ptr = match env.get_direct_buffer_address(&rgba_buffer) {
            Ok(p) if !p.is_null() => p,
            _ => return JNI_ERR_BUFFER,
        };
        let capacity = match env.get_direct_buffer_capacity(&rgba_buffer) {
            Ok(c) if c >= required => c,
            _ => return JNI_ERR_BUFFER,
        };

        let size = lut_size as usize;
        let expected_floats = match size
            .checked_mul(size)
            .and_then(|s| s.checked_mul(size))
            .and_then(|n| n.checked_mul(3))
        {
            Some(n) => n,
            None => return JNI_ERR_LUT,
        };

        let arr_len = match env.get_array_length(&lut_rgb) {
            Ok(n) if n as usize == expected_floats => n as usize,
            _ => return JNI_ERR_LUT,
        };

        let mut lut_flat = vec![0.0f32; arr_len];
        if env.get_float_array_region(&lut_rgb, 0, &mut lut_flat).is_err() {
            return JNI_ERR_LUT;
        }
        let lut = match CubeLut::from_raw_rgb(size, &lut_flat) {
            Ok(l) => l,
            Err(_) => return JNI_ERR_LUT,
        };

        let rgba_slice = unsafe { std::slice::from_raw_parts_mut(ptr, required.min(capacity)) };
        lut.apply_rgba_buffer_tetrahedral_in_place(rgba_slice, intensity);
        JNI_OK
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Informs the engine whether a monochrome film LUT is active so Auto-EV can deepen contrast.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeSetMonochromeLut(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    enabled: jboolean,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        if let Ok(mut engine) = mutex.lock() {
            engine.set_monochrome_lut(enabled != 0);
        }
    }));
}

/// Resets Composition 3.0 director smoothing state (e.g., on style switch or relock).
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeResetDirector(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        if let Ok(mut engine) = mutex.lock() {
            engine.reset_director();
        }
    }));
}

/// Runs the Composition 3.0 multi-style optimal crop & camera-motion planner against the
/// latest analyzed frame cached inside the engine. Writes `DIRECTOR_OUTPUT_LEN` (24) floats
/// into the caller-reused `out_floats` array.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativePlanComposition(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    has_subject: jint,
    subj_x: jfloat,
    subj_y: jfloat,
    subj_w: jfloat,
    subj_h: jfloat,
    current_zoom: jfloat,
    min_zoom: jfloat,
    max_zoom: jfloat,
    proposal_style: jint,
    out_floats: JFloatArray<'_>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return JNI_ERR_HANDLE;
        }
        if out_floats.is_null() {
            return JNI_ERR_OUTPUT;
        }
        match env.get_array_length(&out_floats) {
            Ok(len) if len >= DIRECTOR_OUTPUT_LEN as jsize => {}
            _ => return JNI_ERR_OUTPUT,
        }
        let style = match u8::try_from(proposal_style)
            .ok()
            .and_then(ProposalStyle::from_u8)
        {
            Some(s) => s,
            None => return JNI_ERR_STYLE,
        };
        if !current_zoom.is_finite() || !min_zoom.is_finite() || !max_zoom.is_finite() {
            return JNI_ERR_ARGS;
        }

        let subject = if has_subject != 0
            && subj_x.is_finite()
            && subj_y.is_finite()
            && subj_w.is_finite()
            && subj_h.is_finite()
            && subj_w > 0.02
            && subj_h > 0.02
        {
            Some(SubjectBox {
                rect: NormRect::new(subj_x, subj_y, subj_w, subj_h),
            })
        } else {
            None
        };

        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        let plan = match mutex.lock() {
            Ok(mut engine) => {
                engine.plan_composition(subject, current_zoom, min_zoom, max_zoom, style)
            }
            Err(_) => return JNI_ERR_HANDLE,
        };

        let mut packed = [0.0f32; DIRECTOR_OUTPUT_LEN];
        if plan.write_floats(&mut packed).is_err() {
            return JNI_ERR_OUTPUT;
        }
        if env.set_float_array_region(&out_floats, 0, &packed).is_err() {
            return JNI_ERR_OUTPUT;
        }
        JNI_OK
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Restores persisted 8D taste weights and sample count into the Rust engine.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeSetTasteProfile(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    weights: JFloatArray<'_>,
    sample_count: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return JNI_ERR_HANDLE;
        }
        if weights.is_null() {
            return JNI_ERR_OUTPUT;
        }
        let len = match env.get_array_length(&weights) {
            Ok(l) if l >= TASTE_DIM as jsize => TASTE_DIM,
            _ => return JNI_ERR_OUTPUT,
        };
        let mut buf = [0.0f32; TASTE_DIM];
        if env.get_float_array_region(&weights, 0, &mut buf[..len]).is_err() {
            return JNI_ERR_OUTPUT;
        }
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        match mutex.lock() {
            Ok(mut engine) => {
                engine.set_taste_profile(&buf, sample_count.max(0) as u32);
                JNI_OK
            }
            Err(_) => JNI_ERR_HANDLE,
        }
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Records positive/negative user feedback and writes updated 8D weights into `out_weights`.
/// Returns the updated `sample_count` (>= 0) on success or a negative error code.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeRecordTasteFeedback(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    signal: jfloat,
    use_current_viewport: jint,
    current_zoom: jfloat,
    out_weights: JFloatArray<'_>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return JNI_ERR_HANDLE;
        }
        if out_weights.is_null() {
            return JNI_ERR_OUTPUT;
        }
        match env.get_array_length(&out_weights) {
            Ok(l) if l >= TASTE_DIM as jsize => {}
            _ => return JNI_ERR_OUTPUT,
        }
        if !signal.is_finite() {
            return JNI_ERR_ARGS;
        }

        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        let profile = match mutex.lock() {
            Ok(mut engine) => {
                engine.record_taste_feedback(signal, use_current_viewport != 0, current_zoom)
            }
            Err(_) => return JNI_ERR_HANDLE,
        };
        if env
            .set_float_array_region(&out_weights, 0, &profile.weights)
            .is_err()
        {
            return JNI_ERR_OUTPUT;
        }
        profile.sample_count.min(i32::MAX as u32) as jint
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Resets learned 8D aesthetic memory back to neutral zeros.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeResetTasteProfile(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return JNI_ERR_HANDLE;
        }
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        match mutex.lock() {
            Ok(mut engine) => {
                engine.reset_taste_profile();
                JNI_OK
            }
            Err(_) => JNI_ERR_HANDLE,
        }
    }));

    result.unwrap_or(JNI_ERR_PANIC)
}

/// Exports the smoothed 32-bin normalized luminance histogram (`[0..32]`), shadow clipping
/// ratio (`[32]`), and highlight clipping ratio (`[33]`) from the latest analyzed frame.
///
/// Returns `HISTOGRAM_OUTPUT_LEN` (34) on success, or `0` if unavailable / not yet analyzed.
#[no_mangle]
pub extern "system" fn Java_com_rustcomp_camera_bridge_NativeCompEngine_nativeGetLuminanceHistogram(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    out_floats: JFloatArray<'_>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 || out_floats.is_null() {
            return 0;
        }
        match env.get_array_length(&out_floats) {
            Ok(len) if len >= HISTOGRAM_OUTPUT_LEN as jsize => {}
            _ => return 0,
        }
        let mut buf = [0.0f32; HISTOGRAM_OUTPUT_LEN];
        let mutex = unsafe { &*(handle as *const Mutex<CompositionEngine>) };
        let ok = match mutex.lock() {
            Ok(engine) => engine.luminance_histogram(&mut buf),
            Err(_) => return 0,
        };
        if !ok {
            return 0;
        }
        if env.set_float_array_region(&out_floats, 0, &buf).is_err() {
            return 0;
        }
        HISTOGRAM_OUTPUT_LEN as jint
    }));

    result.unwrap_or(0)
}
