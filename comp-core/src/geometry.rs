use crate::types::{FrameView, GeometryAnalysis, ImuPose, StyleMode};

/// Orientation histogram covering `[-45.0, +45.0]` degrees at `0.5°` per bin.
const HIST_BINS: usize = 181;
const MIN_ANGLE_DEG: f32 = -45.0;
const BIN_STEP_DEG: f32 = 0.5;
const WORK_MAX_DIM: usize = 160;

/// Estimates dominant horizontal/vertical tilt via smoothed multi-pixel Sobel gradient
/// statistics and fuses the result with optional IMU pitch/roll readings.
///
/// Pre-smoothing removes binary pixel-staircase quantization so shallow tilts (2°–15°)
/// on both synthetic graphics and sharp architectural photos resolve accurately.
///
/// Tilt sign convention (matching image coordinates where `+x` is right, `+y` is down):
/// - Positive `visual_roll_deg` means dominant scene horizontals tilt downward to the right
///   (and verticals tilt clockwise).
/// - `ImuPose.roll_deg` is positive when the camera itself rolls clockwise, so the expected
///   horizon tilt in image space is `-imu.roll_deg`.
pub fn analyze_geometry(
    frame: &FrameView<'_>,
    imu: Option<ImuPose>,
    style: StyleMode,
) -> GeometryAnalysis {
    let mut h_hist = [0.0f32; HIST_BINS];
    let mut v_hist = [0.0f32; HIST_BINS];

    if frame.width < 8 || frame.height < 8 {
        return build_with_imu(0.0, 0.0, 0.0, 0.0, imu, style);
    }

    // 1. Box-area downsample to ~160px max dim (contiguous buffer, anti-aliased).
    let (ww, wh, mut work) = downsample_luma(frame, WORK_MAX_DIM);
    if ww < 6 || wh < 6 {
        return build_with_imu(0.0, 0.0, 0.0, 0.0, imu, style);
    }

    // 2. Two separable [1,2,3,2,1] smoothing passes turn staircase steps into smooth ramps.
    let mut tmp = vec![0.0f32; ww * wh];
    smooth_separable_5tap(&work, &mut tmp, ww, wh);
    work.copy_from_slice(&tmp);
    smooth_separable_5tap(&work, &mut tmp, ww, wh);
    let smooth = tmp;

    // 3. First quick pass computes mean gradient magnitude for adaptive thresholding.
    let mut mag_sum = 0.0f32;
    let mut sample_count = 0u32;
    for y in 2..(wh - 2) {
        for x in 2..(ww - 2) {
            let (gx, gy) = sobel_3x3_f32(&smooth, ww, x, y);
            mag_sum += gx.abs() + gy.abs();
            sample_count += 1;
        }
    }

    if sample_count == 0 {
        return build_with_imu(0.0, 0.0, 0.0, 0.0, imu, style);
    }

    let mean_mag = mag_sum / sample_count as f32;
    let mag_thresh = (mean_mag * 1.9).clamp(16.0, 120.0);

    let mut h_total = 0.0f32;
    let mut v_total = 0.0f32;
    let mut strong_count = 0u32;

    for y in 2..(wh - 2) {
        for x in 2..(ww - 2) {
            let (gx, gy) = sobel_3x3_f32(&smooth, ww, x, y);
            let mag = gx.abs() + gy.abs();
            if mag >= mag_thresh {
                strong_count += 1;

                if gy.abs() >= gx.abs() {
                    // Predominantly horizontal edge: flip so gy >= 0, then atan2(-gx, gy) in [-45, +45].
                    let (fx, fy) = if gy < 0.0 { (-gx, -gy) } else { (gx, gy) };
                    let deg = (-fx).atan2(fy).to_degrees();
                    if let Some(bin) = angle_to_bin(deg) {
                        h_hist[bin] += mag;
                        h_total += mag;
                    }
                } else {
                    // Predominantly vertical edge: flip so gx > 0, then atan2(gy, gx) in [-45, +45].
                    let (fx, fy) = if gx < 0.0 { (-gx, -gy) } else { (gx, gy) };
                    let deg = fy.atan2(fx).to_degrees();
                    if let Some(bin) = angle_to_bin(deg) {
                        v_hist[bin] += mag;
                        v_total += mag;
                    }
                }
            }
        }
    }

    let h_peak = extract_peak(&h_hist, h_total, sample_count);
    let v_peak = extract_peak(&v_hist, v_total, sample_count);

    let (visual_roll_deg, line_strength) =
        combine_axes(h_peak, v_peak, strong_count, sample_count);

    build_with_imu(
        visual_roll_deg,
        h_peak.confidence,
        v_peak.confidence,
        line_strength,
        imu,
        style,
    )
}

fn downsample_luma(frame: &FrameView<'_>, max_dim: usize) -> (usize, usize, Vec<f32>) {
    let src_max = frame.width.max(frame.height);
    if src_max <= max_dim {
        let mut out = Vec::with_capacity(frame.width * frame.height);
        for y in 0..frame.height {
            for x in 0..frame.width {
                out.push(frame.get(x, y) as f32);
            }
        }
        return (frame.width, frame.height, out);
    }
    let scale = max_dim as f32 / src_max as f32;
    let dw = ((frame.width as f32 * scale).round() as usize).max(6);
    let dh = ((frame.height as f32 * scale).round() as usize).max(6);
    let mut out = vec![0.0f32; dw * dh];

    for dy in 0..dh {
        let y0 = dy * frame.height / dh;
        let y1 = (((dy + 1) * frame.height) / dh).max(y0 + 1).min(frame.height);
        for dx in 0..dw {
            let x0 = dx * frame.width / dw;
            let x1 = (((dx + 1) * frame.width) / dw).max(x0 + 1).min(frame.width);
            let mut sum = 0u32;
            let mut cnt = 0u32;
            for sy in y0..y1 {
                for sx in x0..x1 {
                    sum += frame.get(sx, sy) as u32;
                    cnt += 1;
                }
            }
            out[dy * dw + dx] = sum as f32 / cnt.max(1) as f32;
        }
    }
    (dw, dh, out)
}

fn smooth_separable_5tap(src: &[f32], dst: &mut [f32], w: usize, h: usize) {
    let mut horiz = vec![0.0f32; w * h];
    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let xm2 = x.saturating_sub(2);
            let xm1 = x.saturating_sub(1);
            let xp1 = (x + 1).min(w - 1);
            let xp2 = (x + 2).min(w - 1);
            horiz[row + x] = (src[row + xm2]
                + 2.0 * src[row + xm1]
                + 3.0 * src[row + x]
                + 2.0 * src[row + xp1]
                + src[row + xp2])
                * (1.0 / 9.0);
        }
    }
    for y in 0..h {
        let ym2 = y.saturating_sub(2) * w;
        let ym1 = y.saturating_sub(1) * w;
        let y0 = y * w;
        let yp1 = (y + 1).min(h - 1) * w;
        let yp2 = (y + 2).min(h - 1) * w;
        for x in 0..w {
            dst[y0 + x] = (horiz[ym2 + x]
                + 2.0 * horiz[ym1 + x]
                + 3.0 * horiz[y0 + x]
                + 2.0 * horiz[yp1 + x]
                + horiz[yp2 + x])
                * (1.0 / 9.0);
        }
    }
}

#[derive(Debug, Clone, Copy, Default)]
struct AxisPeak {
    angle_deg: f32,
    confidence: f32,
    total_weight: f32,
}

fn extract_peak(hist: &[f32; HIST_BINS], total: f32, sample_count: u32) -> AxisPeak {
    if total < 1.0 || sample_count == 0 {
        return AxisPeak::default();
    }

    // 5-tap smoothing [1, 2, 3, 2, 1] suppresses quantization jitter.
    let mut smooth = [0.0f32; HIST_BINS];
    for i in 0..HIST_BINS {
        let mut s = 0.0f32;
        let mut w_sum = 0.0f32;
        let offsets: [(isize, f32); 5] = [(-2, 1.0), (-1, 2.0), (0, 3.0), (1, 2.0), (2, 1.0)];
        for (off, w) in offsets {
            let idx = i as isize + off;
            if idx >= 0 && (idx as usize) < HIST_BINS {
                s += hist[idx as usize] * w;
                w_sum += w;
            }
        }
        smooth[i] = s / w_sum;
    }

    let mut best_bin = HIST_BINS / 2;
    let mut best_val = 0.0f32;
    for (i, &val) in smooth.iter().enumerate() {
        if val > best_val {
            best_val = val;
            best_bin = i;
        }
    }

    if best_val <= 1.0 {
        return AxisPeak::default();
    }

    // Weighted centroid within ±2.5° (5 bins) around the dominant peak for sub-degree accuracy.
    let lo = best_bin.saturating_sub(5);
    let hi = (best_bin + 5).min(HIST_BINS - 1);
    let mut num = 0.0f32;
    let mut den = 0.0f32;
    let mut peak_mass = 0.0f32;
    for i in lo..=hi {
        let w = hist[i];
        let a = MIN_ANGLE_DEG + i as f32 * BIN_STEP_DEG;
        num += a * w;
        den += w;
        peak_mass += w;
    }
    let angle_deg = if den > 1e-4 {
        (num / den).clamp(-45.0, 45.0)
    } else {
        MIN_ANGLE_DEG + best_bin as f32 * BIN_STEP_DEG
    };

    // Confidence reflects both peak sharpness (fraction of mass near peak) and edge presence.
    let concentration = (peak_mass / total).clamp(0.0, 1.0);
    let mean_edge_density = (total / (sample_count as f32 * 110.0)).clamp(0.0, 1.0);
    let sharpness = ((concentration - 0.14) / 0.56).clamp(0.0, 1.0);
    let confidence = (sharpness * (0.40 + 0.60 * mean_edge_density)).clamp(0.0, 1.0);

    AxisPeak {
        angle_deg,
        confidence,
        total_weight: total,
    }
}

fn combine_axes(
    h: AxisPeak,
    v: AxisPeak,
    strong_count: u32,
    sample_count: u32,
) -> (f32, f32) {
    let wh = h.confidence * (h.total_weight + 1.0).sqrt();
    let wv = v.confidence * (v.total_weight + 1.0).sqrt();
    let strength = h.confidence.max(v.confidence);
    if (wh + wv) < 1e-3 || strong_count * 100 < sample_count {
        return (0.0, 0.0);
    }

    // If both strong axes agree within 6°, blend them cleanly.
    // Otherwise prefer an axis within realistic camera-tilt range (±18°) so diagonal
    // light shafts or staircases do not trigger false horizon-leveling alerts.
    let h_in_range = h.angle_deg.abs() <= 18.0 && h.confidence >= 0.15;
    let v_in_range = v.angle_deg.abs() <= 18.0 && v.confidence >= 0.15;
    let angle = if h.confidence >= 0.30
        && v.confidence >= 0.30
        && (h.angle_deg - v.angle_deg).abs() <= 6.0
    {
        (h.angle_deg * wh + v.angle_deg * wv) / (wh + wv)
    } else if h_in_range && !v_in_range {
        h.angle_deg
    } else if v_in_range && !h_in_range {
        v.angle_deg
    } else if wh >= wv {
        h.angle_deg
    } else {
        v.angle_deg
    };

    if angle.abs() > 18.0 {
        return (0.0, strength * 0.35);
    }
    (angle.clamp(-45.0, 45.0), strength)
}

fn build_with_imu(
    visual_roll_deg: f32,
    horizontal_confidence: f32,
    vertical_confidence: f32,
    line_strength: f32,
    imu: Option<ImuPose>,
    style: StyleMode,
) -> GeometryAnalysis {
    let (fused_roll_deg, pitch_deg) = match imu {
        None => (visual_roll_deg, 0.0),
        Some(pose) => {
            let imu_world_tilt = (-pose.roll_deg).clamp(-45.0, 45.0);
            let diff = (visual_roll_deg - imu_world_tilt).abs();
            // Confidence-weighted visual/IMU fusion with conflict guard against slanted roofs.
            let mut w_vis = if line_strength >= 0.65 {
                0.78
            } else if line_strength >= 0.35 {
                0.52
            } else {
                0.20
            };
            if diff > 15.0 {
                w_vis *= 0.45;
            }
            let fused = visual_roll_deg * w_vis + imu_world_tilt * (1.0 - w_vis);
            (fused.clamp(-45.0, 45.0), pose.pitch_deg)
        }
    };

    let level_tol = match style {
        StyleMode::Architecture => 1.5,
        _ => 2.5,
    };
    let is_level = fused_roll_deg.abs() <= level_tol;

    GeometryAnalysis {
        visual_roll_deg,
        fused_roll_deg,
        pitch_deg,
        horizontal_confidence,
        vertical_confidence,
        line_strength,
        is_level,
    }
}

#[inline]
fn angle_to_bin(deg: f32) -> Option<usize> {
    if !(-45.0..=45.0).contains(&deg) {
        return None;
    }
    let idx = ((deg - MIN_ANGLE_DEG) / BIN_STEP_DEG).round() as isize;
    if idx >= 0 && (idx as usize) < HIST_BINS {
        Some(idx as usize)
    } else {
        None
    }
}

#[inline]
fn sobel_3x3_f32(buf: &[f32], w: usize, x: usize, y: usize) -> (f32, f32) {
    let r0 = (y - 1) * w;
    let r1 = y * w;
    let r2 = (y + 1) * w;
    let p00 = buf[r0 + x - 1];
    let p10 = buf[r0 + x];
    let p20 = buf[r0 + x + 1];
    let p01 = buf[r1 + x - 1];
    let p21 = buf[r1 + x + 1];
    let p02 = buf[r2 + x - 1];
    let p12 = buf[r2 + x];
    let p22 = buf[r2 + x + 1];

    let gx = -p00 + p20 - 2.0 * p01 + 2.0 * p21 - p02 + p22;
    let gy = -p00 - 2.0 * p10 - p20 + p02 + 2.0 * p12 + p22;
    (gx, gy)
}
