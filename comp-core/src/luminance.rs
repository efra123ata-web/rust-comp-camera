use std::collections::VecDeque;

use crate::types::{
    EdgeAlert, EdgeSide, FrameView, LightPocket, LuminanceAnalysis, NormRect, EDGE_REASON_BRIGHT,
    EDGE_REASON_CLUTTER,
};

/// Maximum dimension of the internal block-downsampled luminance grid.
const TARGET_GRID_MAX_DIM: usize = 32;
/// Maximum number of light pockets reported per frame.
const MAX_LIGHT_POCKETS: usize = 3;
/// Number of longitudinal buckets along each 10% edge border band.
const EDGE_BUCKETS: usize = 16;
/// Number of bins in the smoothed luminance histogram exported to UI.
pub const HISTOGRAM_BINS: usize = 32;
/// Flat output length: 32 normalized bins + shadow clip ratio + highlight clip ratio.
pub const HISTOGRAM_OUTPUT_LEN: usize = HISTOGRAM_BINS + 2;

/// Converts the 256-bin raw Y histogram into a lightly smoothed 32-bin normalized
/// histogram plus shadow (`Y < 8`) and highlight (`Y >= 248`) clipping ratios.
///
/// Returns `false` if no frame has populated `hist` yet (`total == 0`).
pub fn compute_luminance_histogram(
    hist: &[u32; 256],
    out: &mut [f32; HISTOGRAM_OUTPUT_LEN],
) -> bool {
    let mut total: u64 = 0;
    for &c in hist.iter() {
        total += c as u64;
    }
    if total == 0 {
        out.fill(0.0);
        return false;
    }

    let mut raw = [0.0f32; HISTOGRAM_BINS];
    for b in 0..HISTOGRAM_BINS {
        let start = b * 8;
        let mut sum: u64 = 0;
        for &c in &hist[start..start + 8] {
            sum += c as u64;
        }
        raw[b] = sum as f32;
    }

    let mut max_val = 0.0f32;
    for i in 0..HISTOGRAM_BINS {
        let left = raw[i.saturating_sub(1)];
        let center = raw[i];
        let right = raw[(i + 1).min(HISTOGRAM_BINS - 1)];
        let smoothed = 0.25 * left + 0.5 * center + 0.25 * right;
        out[i] = smoothed;
        if smoothed > max_val {
            max_val = smoothed;
        }
    }

    if max_val > 0.0 {
        let inv_max = 1.0 / max_val;
        for v in out.iter_mut().take(HISTOGRAM_BINS) {
            *v = (*v * inv_max).clamp(0.0, 1.0);
        }
    }

    let shadow_sum: u64 = hist[0..8].iter().map(|&c| c as u64).sum();
    let highlight_sum: u64 = hist[248..256].iter().map(|&c| c as u64).sum();
    let inv_total = 1.0 / (total as f32);
    out[HISTOGRAM_BINS] = (shadow_sum as f32 * inv_total).clamp(0.0, 1.0);
    out[HISTOGRAM_BINS + 1] = (highlight_sum as f32 * inv_total).clamp(0.0, 1.0);
    true
}

/// Summary metrics for one cell of the downsampled grid.
#[derive(Debug, Clone, Copy, Default)]
pub struct GridCell {
    pub mean_luma: f32,
    pub min_luma: f32,
    pub max_luma: f32,
    pub edge_energy: f32,
}

/// Reusable scratch buffers to keep per-frame heap allocation near zero.
#[derive(Debug)]
pub struct LuminanceScratch {
    pub grid_w: usize,
    pub grid_h: usize,
    pub cells: Vec<GridCell>,
    pub hist: [u32; 256],
    visited: Vec<bool>,
    mask: Vec<bool>,
    queue: VecDeque<usize>,
}

impl Default for LuminanceScratch {
    fn default() -> Self {
        Self {
            grid_w: 0,
            grid_h: 0,
            cells: Vec::new(),
            hist: [0u32; 256],
            visited: Vec::new(),
            mask: Vec::new(),
            queue: VecDeque::new(),
        }
    }
}

impl LuminanceScratch {
    pub fn new() -> Self {
        Self::default()
    }

    fn prepare(&mut self, grid_w: usize, grid_h: usize) {
        self.grid_w = grid_w;
        self.grid_h = grid_h;
        let len = grid_w * grid_h;
        self.cells.clear();
        self.cells.resize(len, GridCell::default());
        self.visited.clear();
        self.visited.resize(len, false);
        self.mask.clear();
        self.mask.resize(len, false);
        self.queue.clear();
        self.hist = [0u32; 256];
    }
}

/// Chooses an aspect-preserving grid dimension capped at `TARGET_GRID_MAX_DIM`.
fn choose_grid_dims(width: usize, height: usize) -> (usize, usize) {
    let max_dim = width.max(height);
    if max_dim <= TARGET_GRID_MAX_DIM {
        return (width.max(1), height.max(1));
    }
    let scale = TARGET_GRID_MAX_DIM as f32 / max_dim as f32;
    let gw = ((width as f32 * scale).round() as usize).clamp(4, TARGET_GRID_MAX_DIM);
    let gh = ((height as f32 * scale).round() as usize).clamp(4, TARGET_GRID_MAX_DIM);
    (gw, gh)
}

/// Computes block-downsampled luminance stats, light pockets, and 10% border alerts.
pub fn analyze_luminance(frame: &FrameView<'_>, scratch: &mut LuminanceScratch) -> LuminanceAnalysis {
    let (grid_w, grid_h) = choose_grid_dims(frame.width, frame.height);
    scratch.prepare(grid_w, grid_h);

    let mut total_pixels: u64 = 0;
    let mut sum_luma: f64 = 0.0;
    let mut sum_sq: f64 = 0.0;

    for gy in 0..grid_h {
        let y0 = gy * frame.height / grid_h;
        let y1 = (((gy + 1) * frame.height) / grid_h).max(y0 + 1).min(frame.height);
        for gx in 0..grid_w {
            let x0 = gx * frame.width / grid_w;
            let x1 = (((gx + 1) * frame.width) / grid_w).max(x0 + 1).min(frame.width);

            let mut cell_sum: u64 = 0;
            let mut cell_min: u8 = 255;
            let mut cell_max: u8 = 0;
            let mut cell_grad: u64 = 0;
            let mut cell_count: u64 = 0;
            let mut grad_count: u64 = 0;

            for y in y0..y1 {
                let has_next_y = y + 1 < frame.height;
                for x in x0..x1 {
                    let v = frame.get(x, y);
                    scratch.hist[v as usize] += 1;
                    cell_sum += v as u64;
                    if v < cell_min {
                        cell_min = v;
                    }
                    if v > cell_max {
                        cell_max = v;
                    }
                    cell_count += 1;

                    let mut g = 0u32;
                    let mut gc = 0u32;
                    if x + 1 < frame.width {
                        let vr = frame.get(x + 1, y);
                        g += (v as i32 - vr as i32).unsigned_abs();
                        gc += 1;
                    }
                    if has_next_y {
                        let vd = frame.get(x, y + 1);
                        g += (v as i32 - vd as i32).unsigned_abs();
                        gc += 1;
                    }
                    if gc > 0 {
                        cell_grad += g as u64;
                        grad_count += gc as u64;
                    }
                }
            }

            let vf_sum = cell_sum as f64;
            sum_luma += vf_sum;
            total_pixels += cell_count;

            let idx = gy * grid_w + gx;
            scratch.cells[idx] = GridCell {
                mean_luma: if cell_count > 0 {
                    (cell_sum as f32) / (cell_count as f32)
                } else {
                    0.0
                },
                min_luma: cell_min as f32,
                max_luma: cell_max as f32,
                edge_energy: if grad_count > 0 {
                    (cell_grad as f32) / (grad_count as f32)
                } else {
                    0.0
                },
            };
        }
    }

    // Exact variance from histogram in O(256).
    let mean_luma = if total_pixels > 0 {
        (sum_luma / total_pixels as f64) as f32
    } else {
        0.0
    };
    for (bin, &count) in scratch.hist.iter().enumerate() {
        if count > 0 {
            let diff = bin as f64 - mean_luma as f64;
            sum_sq += diff * diff * count as f64;
        }
    }
    let std_luma = if total_pixels > 0 {
        (sum_sq / total_pixels as f64).sqrt() as f32
    } else {
        0.0
    };

    let p05_luma = percentile_from_hist(&scratch.hist, total_pixels, 0.05);
    let median_luma = percentile_from_hist(&scratch.hist, total_pixels, 0.50);
    let p95_luma = percentile_from_hist(&scratch.hist, total_pixels, 0.95);
    let dynamic_range = (p95_luma - p05_luma).max(0.0);

    let light_pockets = detect_light_pockets(scratch, median_luma, std_luma);
    let edge_alerts = detect_edge_alerts(frame, mean_luma, std_luma);

    LuminanceAnalysis {
        grid_w,
        grid_h,
        mean_luma,
        median_luma,
        std_luma,
        p05_luma,
        p95_luma,
        dynamic_range,
        light_pockets,
        edge_alerts,
    }
}

fn percentile_from_hist(hist: &[u32; 256], total: u64, q: f32) -> f32 {
    if total == 0 {
        return 0.0;
    }
    let target = ((total as f32) * q.clamp(0.0, 1.0)).ceil() as u64;
    let mut acc: u64 = 0;
    for (i, &c) in hist.iter().enumerate() {
        acc += c as u64;
        if acc >= target {
            return i as f32;
        }
    }
    255.0
}

/// Detects localized "light pockets" (光影口袋) significantly brighter than ambient tone.
fn detect_light_pockets(
    scratch: &mut LuminanceScratch,
    median_luma: f32,
    std_luma: f32,
) -> Vec<LightPocket> {
    let gw = scratch.grid_w;
    let gh = scratch.grid_h;
    let total_cells = gw * gh;
    if total_cells < 16 || std_luma < 10.0 {
        return Vec::new();
    }

    // Pocket must stand clearly above ambient median and actually read as lit.
    let delta = (std_luma * 0.85).clamp(28.0, 82.0);
    let threshold = (median_luma + delta).max(95.0).min(238.0);

    for i in 0..total_cells {
        scratch.mask[i] = scratch.cells[i].mean_luma >= threshold;
        scratch.visited[i] = false;
    }

    let mut pockets = Vec::new();

    for start in 0..total_cells {
        if !scratch.mask[start] || scratch.visited[start] {
            continue;
        }
        scratch.visited[start] = true;
        scratch.queue.clear();
        scratch.queue.push_back(start);

        let mut min_x = gw;
        let mut max_x = 0usize;
        let mut min_y = gh;
        let mut max_y = 0usize;
        let mut count = 0usize;
        let mut sum_luma = 0.0f32;
        let mut peak_luma = 0.0f32;
        let mut border_cells = 0usize;

        while let Some(idx) = scratch.queue.pop_front() {
            let x = idx % gw;
            let y = idx / gw;
            let cell = scratch.cells[idx];
            min_x = min_x.min(x);
            max_x = max_x.max(x);
            min_y = min_y.min(y);
            max_y = max_y.max(y);
            count += 1;
            sum_luma += cell.mean_luma;
            if cell.max_luma > peak_luma {
                peak_luma = cell.max_luma;
            }
            if x == 0 || y == 0 || x + 1 == gw || y + 1 == gh {
                border_cells += 1;
            }

            if x > 0 {
                let n = idx - 1;
                if scratch.mask[n] && !scratch.visited[n] {
                    scratch.visited[n] = true;
                    scratch.queue.push_back(n);
                }
            }
            if x + 1 < gw {
                let n = idx + 1;
                if scratch.mask[n] && !scratch.visited[n] {
                    scratch.visited[n] = true;
                    scratch.queue.push_back(n);
                }
            }
            if y > 0 {
                let n = idx - gw;
                if scratch.mask[n] && !scratch.visited[n] {
                    scratch.visited[n] = true;
                    scratch.queue.push_back(n);
                }
            }
            if y + 1 < gh {
                let n = idx + gw;
                if scratch.mask[n] && !scratch.visited[n] {
                    scratch.visited[n] = true;
                    scratch.queue.push_back(n);
                }
            }
        }

        let area_ratio = count as f32 / total_cells as f32;
        // Ignore tiny specular specs and huge bright skies/backgrounds.
        if !(0.015..=0.42).contains(&area_ratio) {
            continue;
        }
        // Reject tiny border-hugging glare strips (those belong to EdgeAlert).
        let border_ratio = border_cells as f32 / count as f32;
        if border_ratio > 0.55 && area_ratio < 0.08 {
            continue;
        }

        let mean_pocket = sum_luma / count as f32;

        // Compute mean luma in the 1-cell ring immediately outside the bounding box.
        let rx0 = min_x.saturating_sub(1);
        let ry0 = min_y.saturating_sub(1);
        let rx1 = (max_x + 1).min(gw - 1);
        let ry1 = (max_y + 1).min(gh - 1);
        let mut ring_sum = 0.0f32;
        let mut ring_count = 0usize;
        for ry in ry0..=ry1 {
            for rx in rx0..=rx1 {
                let inside_box = rx >= min_x && rx <= max_x && ry >= min_y && ry <= max_y;
                if inside_box {
                    continue;
                }
                let idx = ry * gw + rx;
                if !scratch.mask[idx] {
                    ring_sum += scratch.cells[idx].mean_luma;
                    ring_count += 1;
                }
            }
        }
        let ring_mean = if ring_count > 0 {
            ring_sum / ring_count as f32
        } else {
            median_luma
        };

        let local_diff = mean_pocket - ring_mean;
        if local_diff < 28.0 {
            continue;
        }

        let contrast_ratio = (mean_pocket / ring_mean.max(8.0)).clamp(1.0, 20.0);
        // True light pockets pop noticeably above their surrounding tone (filters bright
        // walls/buildings and subtle edge glare spill).
        if contrast_ratio < 1.65 {
            continue;
        }

        // Score favors crisp contrast, sweet-spot size (~5%-20%), and interior positioning.
        let contrast_score = ((local_diff - 20.0) / 110.0).clamp(0.0, 1.0);
        let area_score = if area_ratio < 0.05 {
            (area_ratio / 0.05).clamp(0.2, 1.0)
        } else if area_ratio <= 0.22 {
            1.0
        } else {
            (1.0 - (area_ratio - 0.22) / 0.24).clamp(0.2, 1.0)
        };

        let rect = NormRect::new(
            min_x as f32 / gw as f32,
            min_y as f32 / gh as f32,
            (max_x - min_x + 1) as f32 / gw as f32,
            (max_y - min_y + 1) as f32 / gh as f32,
        );
        // Reject broad facades/regions and glare blobs centered in the outer 10% border band.
        let bbox_area = rect.w * rect.h;
        let pcx = rect.center_x();
        let pcy = rect.center_y();
        if bbox_area > 0.48 || pcx < 0.10 || pcx > 0.90 || pcy < 0.10 || pcy > 0.90 {
            continue;
        }
        let cx_dist = (pcx - 0.5).abs();
        let cy_dist = (pcy - 0.5).abs();
        let interior_bonus = (1.0 - (cx_dist + cy_dist) * 0.45).clamp(0.6, 1.0);

        let score = (0.50 * contrast_score + 0.30 * area_score + 0.20 * interior_bonus)
            .clamp(0.0, 1.0);

        pockets.push(LightPocket {
            rect,
            peak_luma,
            mean_luma: mean_pocket,
            contrast_ratio,
            score,
        });
    }

    pockets.sort_by(|a, b| b.score.partial_cmp(&a.score).unwrap_or(std::cmp::Ordering::Equal));
    pockets.truncate(MAX_LIGHT_POCKETS);
    pockets
}

/// Scans the outer 10% border band along each side and compares against the
/// adjacent inner band (10%–22%) so uniform minimal walls/skies never false-alarm.
fn detect_edge_alerts(frame: &FrameView<'_>, global_mean: f32, global_std: f32) -> Vec<EdgeAlert> {
    if frame.width < 12 || frame.height < 12 {
        return Vec::new();
    }

    let band_y = ((frame.height as f32 * 0.10).round() as usize).max(2);
    let band_x = ((frame.width as f32 * 0.10).round() as usize).max(2);
    let inner_y = ((frame.height as f32 * 0.22).round() as usize).max(band_y + 2).min(frame.height);
    let inner_x = ((frame.width as f32 * 0.22).round() as usize).max(band_x + 2).min(frame.width);

    let mut alerts = Vec::with_capacity(4);
    for side in [EdgeSide::Top, EdgeSide::Bottom, EdgeSide::Left, EdgeSide::Right] {
        if let Some(alert) = analyze_edge_side(
            frame,
            side,
            band_x,
            band_y,
            inner_x,
            inner_y,
            global_mean,
            global_std,
        ) {
            alerts.push(alert);
        }
    }

    alerts.sort_by(|a, b| {
        b.severity
            .partial_cmp(&a.severity)
            .unwrap_or(std::cmp::Ordering::Equal)
    });
    alerts
}

#[derive(Debug, Clone, Copy, Default)]
struct BucketStats {
    severity: f32,
    peak_luma: f32,
    clutter: f32,
    reason: u8,
}

#[allow(clippy::too_many_arguments)]
fn analyze_edge_side(
    frame: &FrameView<'_>,
    side: EdgeSide,
    band_x: usize,
    band_y: usize,
    inner_x: usize,
    inner_y: usize,
    global_mean: f32,
    global_std: f32,
) -> Option<EdgeAlert> {
    let along_len = match side {
        EdgeSide::Top | EdgeSide::Bottom => frame.width,
        EdgeSide::Left | EdgeSide::Right => frame.height,
    };
    let n_buckets = EDGE_BUCKETS.min(along_len).max(4);
    let mut buckets = [BucketStats::default(); EDGE_BUCKETS];

    for b in 0..n_buckets {
        let s0 = b * along_len / n_buckets;
        let s1 = (((b + 1) * along_len) / n_buckets).max(s0 + 1).min(along_len);

        let (ox0, oy0, ox1, oy1, ix0, iy0, ix1, iy1) = match side {
            EdgeSide::Top => (s0, 0, s1, band_y, s0, band_y, s1, inner_y),
            EdgeSide::Bottom => (
                s0,
                frame.height - band_y,
                s1,
                frame.height,
                s0,
                frame.height - inner_y,
                s1,
                frame.height - band_y,
            ),
            EdgeSide::Left => (0, s0, band_x, s1, band_x, s0, inner_x, s1),
            EdgeSide::Right => (
                frame.width - band_x,
                s0,
                frame.width,
                s1,
                frame.width - inner_x,
                s0,
                frame.width - band_x,
                s1,
            ),
        };

        let (o_mean, o_peak, o_hot_frac, o_grad) = region_stats(frame, ox0, oy0, ox1, oy1);
        let (i_mean, _i_peak, _i_hot_frac, i_grad) = region_stats(frame, ix0, iy0, ix1, iy1);

        // 1) Bright hotspot distraction check (relative to adjacent inner band & global frame).
        let bright_diff = o_mean - i_mean;
        let peak_diff = o_peak - i_mean;
        let mut bright_hit = (o_hot_frac >= 0.06 && peak_diff >= 42.0 && o_peak >= 225.0)
            || (o_mean >= (global_mean + 52.0).max(198.0) && bright_diff >= 32.0);

        // Soft foreground garments / table edges entering across bottom-center (20%–80%)
        // are bright and continuous without clipped glare peaks or sharp cut-off gradients.
        if bright_hit && side == EdgeSide::Bottom {
            let bucket_center = (b as f32 + 0.5) / n_buckets as f32;
            let in_bottom_center = (0.20..=0.80).contains(&bucket_center);
            let is_soft_continuous = o_peak < 238.0 && o_grad < 18.0;
            if in_bottom_center && is_soft_continuous {
                bright_hit = false;
            }
        }

        let bright_sev = if bright_hit {
            let s_peak = ((peak_diff - 35.0) / 110.0).clamp(0.0, 1.0);
            let s_area = (o_hot_frac / 0.35).clamp(0.25, 1.0);
            let s_diff = (bright_diff / 85.0).clamp(0.0, 1.0);
            (0.45 * s_peak + 0.30 * s_area + 0.25 * s_diff).clamp(0.0, 1.0)
        } else {
            0.0
        };

        // 2) Edge clutter / cut-off object intrusion check (strong edge & contrast jump vs inner band).
        let grad_excess = o_grad - i_grad * 1.15;
        let luma_jump = (o_mean - i_mean).abs();
        let clutter_score = (((grad_excess - 5.0) / 26.0).clamp(0.0, 1.0) * 0.65
            + ((luma_jump - 18.0) / 75.0).clamp(0.0, 1.0) * 0.35)
            .clamp(0.0, 1.0);
        // Slightly desensitize clutter in super-uniform frames unless there is clear contrast.
        let clutter_gate = if global_std < 18.0 { 0.34 } else { 0.42 };
        let clutter_sev = if clutter_score >= clutter_gate && (o_grad >= 11.0 || luma_jump >= 42.0) {
            clutter_score
        } else {
            0.0
        };

        let mut reason = 0u8;
        if bright_sev >= 0.28 {
            reason |= EDGE_REASON_BRIGHT;
        }
        if clutter_sev >= 0.30 {
            reason |= EDGE_REASON_CLUTTER;
        }
        let sev = bright_sev.max(clutter_sev);
        if reason != 0 && sev >= 0.28 {
            buckets[b] = BucketStats {
                severity: sev,
                peak_luma: o_peak,
                clutter: clutter_score,
                reason,
            };
        }
    }

    // Merge contiguous anomalous buckets and pick the strongest span.
    let mut best: Option<EdgeAlert> = None;
    let mut i = 0usize;
    while i < n_buckets {
        if buckets[i].reason == 0 {
            i += 1;
            continue;
        }
        let start = i;
        let mut max_sev = 0.0f32;
        let mut peak_luma = 0.0f32;
        let mut max_clutter = 0.0f32;
        let mut reason = 0u8;
        while i < n_buckets && buckets[i].reason != 0 {
            if buckets[i].severity > max_sev {
                max_sev = buckets[i].severity;
            }
            if buckets[i].peak_luma > peak_luma {
                peak_luma = buckets[i].peak_luma;
            }
            if buckets[i].clutter > max_clutter {
                max_clutter = buckets[i].clutter;
            }
            reason |= buckets[i].reason;
            i += 1;
        }
        let end = i;

        let candidate = EdgeAlert {
            side,
            severity: max_sev,
            span_start: start as f32 / n_buckets as f32,
            span_end: end as f32 / n_buckets as f32,
            peak_luma,
            clutter_score: max_clutter,
            reason_code: reason,
        };
        let replace = match best {
            None => true,
            Some(prev) => candidate.severity > prev.severity,
        };
        if replace {
            best = Some(candidate);
        }
    }

    best
}

fn region_stats(
    frame: &FrameView<'_>,
    x0: usize,
    y0: usize,
    x1: usize,
    y1: usize,
) -> (f32, f32, f32, f32) {
    if x1 <= x0 || y1 <= y0 {
        return (0.0, 0.0, 0.0, 0.0);
    }
    let mut sum = 0u64;
    let mut peak = 0u8;
    let mut hot = 0u64;
    let mut grad_sum = 0u64;
    let mut grad_cnt = 0u64;
    let mut count = 0u64;

    for y in y0..y1 {
        for x in x0..x1 {
            let v = frame.get(x, y);
            sum += v as u64;
            if v > peak {
                peak = v;
            }
            if v >= 228 {
                hot += 1;
            }
            count += 1;
            if x + 1 < x1 {
                let vr = frame.get(x + 1, y);
                grad_sum += (v as i32 - vr as i32).unsigned_abs() as u64;
                grad_cnt += 1;
            }
            if y + 1 < y1 {
                let vd = frame.get(x, y + 1);
                grad_sum += (v as i32 - vd as i32).unsigned_abs() as u64;
                grad_cnt += 1;
            }
        }
    }

    let mean = sum as f32 / count as f32;
    let hot_frac = hot as f32 / count as f32;
    let mean_grad = if grad_cnt > 0 {
        grad_sum as f32 / grad_cnt as f32
    } else {
        0.0
    };
    (mean, peak as f32, hot_frac, mean_grad)
}
