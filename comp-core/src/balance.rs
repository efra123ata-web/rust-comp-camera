use crate::luminance::LuminanceScratch;
use crate::types::{
    BalanceAnalysis, EdgeAlert, EdgeSide, GeometryAnalysis, LuminanceAnalysis, StyleMode,
};

/// Computes corner-deduplicated edge alert severity sum and max severity.
///
/// When a single corner hotspot/clutter overlaps two adjacent edges (e.g. `Top` 0%–18%
/// and `Left` 0%–18%), the weaker adjacent entry is merged so the same physical corner
/// distraction is never double-counted in the composition score penalty.
pub fn compute_effective_edge_severity(alerts: &[EdgeAlert]) -> (f32, f32) {
    if alerts.is_empty() {
        return (0.0, 0.0);
    }

    let mut by_side: [Option<&EdgeAlert>; 4] = [None; 4];
    let mut rem = [0.0f32; 4];
    let mut max_sev = 0.0f32;

    for alert in alerts {
        let idx = alert.side.index();
        if alert.severity > rem[idx] {
            by_side[idx] = Some(alert);
            rem[idx] = alert.severity;
        }
        if alert.severity > max_sev {
            max_sev = alert.severity;
        }
    }

    // (side_a, a_touches_corner, side_b, b_touches_corner) for all 4 corners
    const CORNER_PAIRS: [(EdgeSide, bool, EdgeSide, bool); 4] = [
        (EdgeSide::Top, true, EdgeSide::Left, true),      // top-left
        (EdgeSide::Top, false, EdgeSide::Right, true),    // top-right
        (EdgeSide::Bottom, true, EdgeSide::Left, false),  // bottom-left
        (EdgeSide::Bottom, false, EdgeSide::Right, false),// bottom-right
    ];

    const CORNER_ZONE: f32 = 0.18;
    const MAX_CORNER_SPAN: f32 = 0.30;

    for (sa, a_start, sb, b_start) in CORNER_PAIRS {
        let ia = sa.index();
        let ib = sb.index();
        if let (Some(aa), Some(ab)) = (by_side[ia], by_side[ib]) {
            if rem[ia] <= 0.0 || rem[ib] <= 0.0 {
                continue;
            }
            let a_hit = if a_start {
                aa.span_start <= CORNER_ZONE
            } else {
                aa.span_end >= 1.0 - CORNER_ZONE
            };
            let b_hit = if b_start {
                ab.span_start <= CORNER_ZONE
            } else {
                ab.span_end >= 1.0 - CORNER_ZONE
            };
            let a_len = aa.span_end - aa.span_start;
            let b_len = ab.span_end - ab.span_start;

            // Merge when both alerts touch the shared corner and at least one is localized there.
            if a_hit && b_hit && (a_len <= MAX_CORNER_SPAN || b_len <= MAX_CORNER_SPAN) {
                if rem[ia] <= rem[ib] {
                    rem[ia] = 0.0;
                } else {
                    rem[ib] = 0.0;
                }
            }
        }
    }

    let dedup_sum: f32 = rem.iter().sum();
    (dedup_sum, max_sev)
}

/// Computes the style-weighted visual weight field, centroid, negative space ratio,
/// overall balance score, and camera pan nudge vector.
pub fn analyze_balance(
    scratch: &LuminanceScratch,
    luma: &LuminanceAnalysis,
    geometry: &GeometryAnalysis,
    style: StyleMode,
) -> BalanceAnalysis {
    let gw = scratch.grid_w;
    let gh = scratch.grid_h;
    if gw == 0 || gh == 0 || scratch.cells.is_empty() {
        return BalanceAnalysis {
            centroid_x: 0.5,
            centroid_y: 0.5,
            target_x: 0.5,
            target_y: 0.5,
            negative_space_ratio: 1.0,
            balance_score: 50.0,
            nudge_x: 0.0,
            nudge_y: 0.0,
        };
    }

    // Use median luminance as the dominant background reference so both high-key minimal
    // walls and low-key moody scenes isolate their subject cleanly.
    let bg_luma = luma.median_luma;

    let (w_luma, w_edge, w_local) = match style {
        StyleMode::Minimal => (0.55f32, 0.30f32, 0.15f32),
        StyleMode::Documentary => (0.35f32, 0.45f32, 0.20f32),
        StyleMode::Architecture => (0.20f32, 0.65f32, 0.15f32),
        StyleMode::Subtractive => (0.40f32, 0.40f32, 0.20f32),
    };

    let mut weight_sum = 0.0f32;
    let mut wx_sum = 0.0f32;
    let mut wy_sum = 0.0f32;
    let mut quiet_cells = 0usize;
    let mut center_active_cells = 0usize;
    let mut center_total_cells = 0usize;

    for gy in 0..gh {
        let ny = (gy as f32 + 0.5) / gh as f32;
        let in_center_y = ny >= 0.18 && ny <= 0.85;
        for gx in 0..gw {
            let nx = (gx as f32 + 0.5) / gw as f32;
            let cell = scratch.cells[gy * gw + gx];

            let luma_contrast = ((cell.mean_luma - bg_luma).abs() / 120.0).clamp(0.0, 1.8);
            let edge_weight = (cell.edge_energy / 42.0).clamp(0.0, 2.0);
            let local_contrast = ((cell.max_luma - cell.min_luma) / 150.0).clamp(0.0, 1.5);

            let raw_w = w_luma * luma_contrast + w_edge * edge_weight + w_local * local_contrast;

            if raw_w <= 0.22 {
                quiet_cells += 1;
            }
            if in_center_y && nx >= 0.22 && nx <= 0.78 {
                center_total_cells += 1;
                if raw_w > 0.22 {
                    center_active_cells += 1;
                }
            }
            // Noise floor prevents flat negative space from dragging centroid toward (0.5, 0.5).
            let w = if raw_w < 0.14 { 0.0 } else { raw_w };
            if w > 0.0 {
                weight_sum += w;
                wx_sum += w * nx;
                wy_sum += w * ny;
            }
        }
    }

    let (centroid_x, centroid_y) = if weight_sum > 1e-4 {
        (
            (wx_sum / weight_sum).clamp(0.0, 1.0),
            (wy_sum / weight_sum).clamp(0.0, 1.0),
        )
    } else {
        (0.5, 0.5)
    };

    let total_cells = gw * gh;
    let negative_space_ratio = (quiet_cells as f32 / total_cells as f32).clamp(0.0, 1.0);
    let center_fill_ratio = if center_total_cells > 0 {
        center_active_cells as f32 / center_total_cells as f32
    } else {
        0.0
    };

    let is_closeup_centered = is_closeup_centered_subject(
        centroid_x,
        centroid_y,
        negative_space_ratio,
        center_fill_ratio,
        luma,
        geometry,
    );

    let (target_x, target_y) =
        choose_target_anchor(centroid_x, centroid_y, luma, style, is_closeup_centered);

    // Camera pan convention:
    // Subject right of target (cx > tx) -> pan camera RIGHT (+nudge_x).
    // Subject below target (cy > ty) -> tilt camera DOWN (+nudge_y).
    let dx = centroid_x - target_x;
    let dy = centroid_y - target_y;
    let deadzone = match style {
        StyleMode::Subtractive => 0.14,
        StyleMode::Documentary if is_closeup_centered => 0.08,
        StyleMode::Architecture => 0.035,
        _ => 0.04,
    };
    let nudge_x = if dx.abs() < deadzone {
        0.0
    } else {
        (dx * 2.6).clamp(-1.0, 1.0)
    };
    let nudge_y = if dy.abs() < deadzone {
        0.0
    } else {
        (dy * 2.6).clamp(-1.0, 1.0)
    };

    let dist = (dx * dx + dy * dy).sqrt();
    let anchor_score = (1.0 - (dist / 0.45)).clamp(0.0, 1.0);

    let neg_space_score = match style {
        StyleMode::Minimal => range_score(negative_space_ratio, 0.52, 0.88, 0.35),
        StyleMode::Documentary => range_score(negative_space_ratio, 0.25, 0.65, 0.25),
        StyleMode::Architecture => range_score(negative_space_ratio, 0.18, 0.60, 0.25),
        StyleMode::Subtractive => 0.88,
    };

    // Corner-deduplicated edge alert penalty with smooth saturation cap so multiple
    // distractions still penalize clearly without collapsing the score to zero.
    let (dedup_edge_sum, max_edge_sev) = compute_effective_edge_severity(&luma.edge_alerts);
    let (edge_penalty_weight, edge_penalty_cap) = match style {
        StyleMode::Minimal => (34.0, 46.0),
        StyleMode::Subtractive => (34.0, 48.0),
        StyleMode::Documentary => (26.0, 45.0),
        StyleMode::Architecture => (26.0, 45.0),
    };
    let raw_edge_penalty = (dedup_edge_sum * 0.55 + max_edge_sev * 0.45) * edge_penalty_weight;
    let edge_penalty = if raw_edge_penalty <= 0.0 {
        0.0
    } else {
        edge_penalty_cap * (1.0 - (-raw_edge_penalty / edge_penalty_cap).exp())
    };

    let level_excess = match style {
        StyleMode::Architecture => (geometry.fused_roll_deg.abs() - 1.2).max(0.0),
        _ => (geometry.fused_roll_deg.abs() - 2.2).max(0.0),
    };
    let level_penalty = match style {
        StyleMode::Architecture => (level_excess * 5.2).min(45.0),
        StyleMode::Subtractive => (level_excess * 4.0).min(38.0),
        _ => (level_excess * 3.0).min(28.0),
    };

    let pocket_bonus = match (style, luma.light_pockets.first()) {
        (StyleMode::Documentary, Some(p)) => p.score * 10.0,
        (StyleMode::Minimal, Some(p)) => p.score * 4.0,
        _ => 0.0,
    };

    let base_score = match style {
        StyleMode::Minimal => 50.0 * anchor_score + 50.0 * neg_space_score,
        StyleMode::Documentary => 55.0 * anchor_score + 45.0 * neg_space_score,
        StyleMode::Architecture => 65.0 * anchor_score + 35.0 * neg_space_score,
        StyleMode::Subtractive => 96.0 * (0.30 * anchor_score + 0.70),
    };

    let balance_score = (base_score + pocket_bonus - edge_penalty - level_penalty).clamp(0.0, 100.0);

    BalanceAnalysis {
        centroid_x,
        centroid_y,
        target_x,
        target_y,
        negative_space_ratio,
        balance_score,
        nudge_x,
        nudge_y,
    }
}

fn is_closeup_centered_subject(
    cx: f32,
    cy: f32,
    negative_space_ratio: f32,
    center_fill_ratio: f32,
    luma: &LuminanceAnalysis,
    geometry: &GeometryAnalysis,
) -> bool {
    let dist_center = ((cx - 0.5).powi(2) + (cy - 0.5).powi(2)).sqrt();
    dist_center <= 0.14
        && center_fill_ratio >= 0.35
        && negative_space_ratio <= 0.68
        && luma.std_luma >= 24.0
        && geometry.line_strength < 0.35
}

fn choose_target_anchor(
    cx: f32,
    cy: f32,
    luma: &LuminanceAnalysis,
    style: StyleMode,
    is_closeup_centered: bool,
) -> (f32, f32) {
    match style {
        StyleMode::Minimal => nearest_thirds(cx, cy),
        StyleMode::Documentary => {
            if let Some(pocket) = luma.light_pockets.first() {
                if pocket.score >= 0.45 {
                    let (tx, ty) = nearest_thirds(cx, cy);
                    return (
                        tx * 0.62 + pocket.rect.center_x() * 0.38,
                        ty * 0.62 + pocket.rect.center_y() * 0.38,
                    );
                }
            }
            if is_closeup_centered {
                return (0.5, 0.5);
            }
            nearest_thirds(cx, cy)
        }
        StyleMode::Architecture => (0.5, 0.5),
        StyleMode::Subtractive => (0.5, 0.5),
    }
}

fn nearest_thirds(cx: f32, cy: f32) -> (f32, f32) {
    const THIRDS: [f32; 2] = [1.0 / 3.0, 2.0 / 3.0];
    let tx = if (cx - THIRDS[0]).abs() <= (cx - THIRDS[1]).abs() {
        THIRDS[0]
    } else {
        THIRDS[1]
    };
    let ty = if (cy - THIRDS[0]).abs() <= (cy - THIRDS[1]).abs() {
        THIRDS[0]
    } else {
        THIRDS[1]
    };
    (tx, ty)
}

/// Returns `1.0` inside `[lo, hi]`, fading smoothly to `0.0` outside over `falloff`.
fn range_score(val: f32, lo: f32, hi: f32, falloff: f32) -> f32 {
    if val >= lo && val <= hi {
        1.0
    } else if val < lo {
        (1.0 - (lo - val) / falloff.max(1e-3)).clamp(0.0, 1.0)
    } else {
        (1.0 - (val - hi) / falloff.max(1e-3)).clamp(0.0, 1.0)
    }
}
