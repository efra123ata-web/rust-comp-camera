use comp_core::{CompositionReport, EdgeAlert, EdgeSide};

use crate::bitmap::RgbBuf;

const COLOR_CORAL: [u8; 3] = [245, 92, 84];
const COLOR_AMBER: [u8; 3] = [244, 182, 72];
const COLOR_MINT: [u8; 3] = [94, 218, 152];
const COLOR_WHITE: [u8; 3] = [246, 248, 250];
const COLOR_SLATE: [u8; 3] = [18, 20, 24];

/// Computes proportional HUD scale anchored at 480px short edge (`640x480` -> 1.0x, `1440x1920` -> 3.0x).
#[inline]
fn hud_scale(width: usize, height: usize) -> f32 {
    (width.min(height) as f32 / 480.0).clamp(1.0, 4.0)
}

/// Picks the largest integer bitmap font scale that fits `text` within `avail_width`.
#[inline]
fn fit_font_scale(text: &str, desired: i32, avail_width: i32) -> i32 {
    let mut fs = desired.clamp(1, 4);
    while fs > 1 && (text.len() as i32) * 6 * fs > avail_width {
        fs -= 1;
    }
    fs
}

/// Renders the non-intrusive, resolution-adaptive AI Composition 2.0 HUD onto a clone of `src`.
pub fn render_hud(src: &RgbBuf, report: &CompositionReport) -> RgbBuf {
    let mut canvas = src.clone();
    let w = canvas.width as f32;
    let h = canvas.height as f32;
    let cw = canvas.width as i32;
    let ch = canvas.height as i32;
    let scale = hud_scale(canvas.width, canvas.height);
    let font_scale = (scale.round() as i32).clamp(1, 4);
    let stroke_thin = (scale * 0.85).round().max(1.0) as i32;
    let stroke_med = (scale * 1.6).round().max(2.0) as i32;
    let opacity = report.hud_opacity.clamp(0.35, 1.0);

    let top_h = (26.0 * scale).round() as i32;
    let bot_h = (26.0 * scale).round() as i32;

    // 1. Subtle rule-of-thirds corner ticks
    draw_subtle_thirds_ticks(&mut canvas, 0.28 * opacity, scale, stroke_thin);

    // 2. Outer 10% edge distraction soft coral-red glow
    for alert in &report.luminance.edge_alerts {
        draw_edge_alert_glow(&mut canvas, alert, opacity, stroke_med);
    }

    // 3. Amber dashed rectangles around detected Light Pockets
    let dash = (8.0 * scale).round().max(4.0) as i32;
    let gap = (5.0 * scale).round().max(3.0) as i32;
    let bracket_len = (10.0 * scale).round().max(6.0) as i32;
    for (idx, pocket) in report.luminance.light_pockets.iter().enumerate() {
        let x0 = (pocket.rect.x * w).round() as i32;
        let y0 = (pocket.rect.y * h).round() as i32;
        let x1 = ((pocket.rect.x + pocket.rect.w) * w).round() as i32;
        let y1 = ((pocket.rect.y + pocket.rect.h) * h).round() as i32;
        let alpha = (if idx == 0 { 0.88 } else { 0.56 }) * opacity;
        draw_dashed_rect(&mut canvas, x0, y0, x1, y1, COLOR_AMBER, alpha, dash, gap, stroke_med);
        draw_corner_brackets(&mut canvas, x0, y0, x1, y1, COLOR_AMBER, alpha, bracket_len, stroke_med);
        let tag = format!("POCKET {} {:.1}X", idx + 1, pocket.contrast_ratio);
        let tag_h = 7 * font_scale + (6.0 * scale).round() as i32;
        draw_badge(
            &mut canvas,
            x0,
            (y0 - tag_h - (3.0 * scale).round() as i32).max(top_h + (4.0 * scale).round() as i32),
            &tag,
            COLOR_AMBER,
            0.84 * opacity,
            scale,
            font_scale,
        );
    }

    // 4. Horizon / vertical level indicator bar centered in the frame
    draw_horizon_indicator(
        &mut canvas,
        report.geometry.fused_roll_deg,
        report.geometry.is_level,
        opacity,
        scale,
        stroke_thin,
        stroke_med,
    );

    // 5. Visual centroid crosshair, target anchor ring & nudge vector arrow
    let cx = (report.balance.centroid_x * w).round() as i32;
    let cy = (report.balance.centroid_y * h).round() as i32;
    let tx = (report.balance.target_x * w).round() as i32;
    let ty = (report.balance.target_y * h).round() as i32;

    let ring_r = (13.0 * scale).round() as i32;
    let dot_r = (2.2 * scale).round().max(2.0) as i32;
    draw_circle_ring(&mut canvas, tx, ty, ring_r, COLOR_MINT, 0.64 * opacity, stroke_thin);
    draw_circle_filled(&mut canvas, tx, ty, dot_r, COLOR_MINT, 0.76 * opacity);

    // Connecting balance vector + arrow when offset is meaningful
    let dx = tx - cx;
    let dy = ty - cy;
    let dist = ((dx * dx + dy * dy) as f32).sqrt();
    if dist > 16.0 * scale {
        draw_dashed_line(
            &mut canvas,
            cx,
            cy,
            tx,
            ty,
            COLOR_WHITE,
            0.68 * opacity,
            (6.0 * scale).round().max(4.0) as i32,
            (4.0 * scale).round().max(3.0) as i32,
            stroke_thin,
        );
        let nudge_len = 36.0 * scale;
        let nx = report.balance.nudge_x;
        let ny = report.balance.nudge_y;
        let nmag = (nx * nx + ny * ny).sqrt();
        if nmag > 0.12 {
            let ax = cx + ((nx / nmag) * nudge_len * nmag.min(1.0)).round() as i32;
            let ay = cy + ((ny / nmag) * nudge_len * nmag.min(1.0)).round() as i32;
            draw_arrow(&mut canvas, cx, cy, ax, ay, COLOR_WHITE, 0.92 * opacity, stroke_med, 8.0 * scale);
        }
    }

    let cross_sz = (10.0 * scale).round() as i32;
    let cross_gap = (3.0 * scale).round() as i32;
    draw_crosshair(&mut canvas, cx, cy, cross_sz, cross_gap, COLOR_WHITE, 0.95 * opacity, stroke_med);

    // 6. Sleek translucent top telemetry pill + bottom coaching hint bar (resolution-adaptive)
    let pad_x = (12.0 * scale).round() as i32;
    fill_rect_alpha(&mut canvas, 0, 0, cw, top_h, COLOR_SLATE, 0.68);
    let top_text = format!(
        "{}  SCORE {:4.1}  NEG {:2.0}%  TILT {:+4.1}D  {:.2}MS",
        report.style.label_ascii(),
        report.score,
        report.balance.negative_space_ratio * 100.0,
        report.geometry.fused_roll_deg,
        report.processing_us as f32 / 1000.0
    );
    let top_fs = fit_font_scale(&top_text, font_scale, (cw - pad_x * 2).max(40));
    let top_ty = (top_h - 7 * top_fs) / 2;
    draw_text(&mut canvas, pad_x, top_ty, &top_text, COLOR_WHITE, 0.96, top_fs);

    let bot_y = ch - bot_h;
    fill_rect_alpha(&mut canvas, 0, bot_y, cw, ch, COLOR_SLATE, 0.68);
    let accent = if report.geometry.is_level && report.luminance.edge_alerts.is_empty() {
        COLOR_MINT
    } else if !report.luminance.edge_alerts.is_empty() {
        COLOR_CORAL
    } else {
        COLOR_AMBER
    };
    let bar_w = (6.0 * scale).round().max(4.0) as i32;
    let bar_pad_y = (6.0 * scale).round().max(4.0) as i32;
    fill_rect_alpha(
        &mut canvas,
        pad_x,
        bot_y + bar_pad_y,
        pad_x + bar_w,
        ch - bar_pad_y,
        accent,
        0.94,
    );
    let bot_text = format!(
        "{}  |  {}  HUD {:2.0}%",
        report.hud_state.name_ascii(),
        report.primary_hint.label_ascii(),
        report.hud_opacity * 100.0
    );
    let text_x = pad_x + bar_w + (8.0 * scale).round() as i32;
    let bot_fs = fit_font_scale(&bot_text, font_scale, (cw - text_x - pad_x).max(40));
    let bot_ty = bot_y + (bot_h - 7 * bot_fs) / 2;
    draw_text(&mut canvas, text_x, bot_ty, &bot_text, COLOR_WHITE, 0.96, bot_fs);

    canvas
}

/// Composes a side-by-side comparison card (`left | divider | right`) with scaled headers.
pub fn compose_side_by_side(
    left: &RgbBuf,
    left_label: &str,
    right: &RgbBuf,
    right_label: &str,
) -> RgbBuf {
    let scale = hud_scale(left.width, left.height);
    let font_scale = (scale.round() as i32).clamp(1, 4);
    let divider = (4.0 * scale).round().max(3.0) as usize;
    let h = left.height.max(right.height);
    let w = left.width + divider + right.width;
    let mut out = RgbBuf::new(w, h, [22, 24, 28]);

    blit(&mut out, left, 0, 0);
    blit(&mut out, right, left.width + divider, 0);

    let pad_x = (10.0 * scale).round() as i32;
    let badge_y = (32.0 * scale).round() as i32;
    draw_badge(&mut out, pad_x, badge_y, left_label, COLOR_MINT, 0.88, scale, font_scale);
    draw_badge(
        &mut out,
        (left.width + divider) as i32 + pad_x,
        badge_y,
        right_label,
        COLOR_AMBER,
        0.88,
        scale,
        font_scale,
    );
    out
}

fn blit(dst: &mut RgbBuf, src: &RgbBuf, ox: usize, oy: usize) {
    for y in 0..src.height {
        if oy + y >= dst.height {
            break;
        }
        for x in 0..src.width {
            if ox + x >= dst.width {
                break;
            }
            dst.set(ox + x, oy + y, src.get(x, y));
        }
    }
}

fn draw_subtle_thirds_ticks(canvas: &mut RgbBuf, alpha: f32, scale: f32, thickness: i32) {
    let w = canvas.width as f32;
    let h = canvas.height as f32;
    let arm = (9.0 * scale).round() as i32;
    let xs = [(w / 3.0).round() as i32, (2.0 * w / 3.0).round() as i32];
    let ys = [(h / 3.0).round() as i32, (2.0 * h / 3.0).round() as i32];
    for &x in &xs {
        for &y in &ys {
            draw_line(canvas, x - arm, y, x + arm, y, COLOR_WHITE, alpha, thickness);
            draw_line(canvas, x, y - arm, x, y + arm, COLOR_WHITE, alpha, thickness);
        }
    }
}

fn draw_edge_alert_glow(canvas: &mut RgbBuf, alert: &EdgeAlert, opacity: f32, line_thickness: i32) {
    let w = canvas.width;
    let h = canvas.height;
    let band_y = ((h as f32 * 0.10).round() as usize).max(10);
    let band_x = ((w as f32 * 0.10).round() as usize).max(10);
    let peak_alpha = (0.28 + 0.36 * alert.severity).clamp(0.0, 0.65) * opacity;
    let edge_inset = (line_thickness / 2).max(1);

    match alert.side {
        EdgeSide::Top => {
            let x0 = (alert.span_start * w as f32).floor() as usize;
            let x1 = ((alert.span_end * w as f32).ceil() as usize).min(w);
            for y in 0..band_y.min(h) {
                let falloff = (1.0 - y as f32 / band_y as f32).powf(1.6);
                let a = peak_alpha * falloff;
                for x in x0..x1 {
                    blend_px(canvas, x as i32, y as i32, COLOR_CORAL, a);
                }
            }
            draw_line(canvas, x0 as i32, edge_inset, x1 as i32, edge_inset, COLOR_CORAL, 0.85 * opacity, line_thickness);
        }
        EdgeSide::Bottom => {
            let x0 = (alert.span_start * w as f32).floor() as usize;
            let x1 = ((alert.span_end * w as f32).ceil() as usize).min(w);
            for d in 0..band_y.min(h) {
                let y = h - 1 - d;
                let falloff = (1.0 - d as f32 / band_y as f32).powf(1.6);
                let a = peak_alpha * falloff;
                for x in x0..x1 {
                    blend_px(canvas, x as i32, y as i32, COLOR_CORAL, a);
                }
            }
            let by = (h as i32 - 1 - edge_inset).max(0);
            draw_line(canvas, x0 as i32, by, x1 as i32, by, COLOR_CORAL, 0.85 * opacity, line_thickness);
        }
        EdgeSide::Left => {
            let y0 = (alert.span_start * h as f32).floor() as usize;
            let y1 = ((alert.span_end * h as f32).ceil() as usize).min(h);
            for x in 0..band_x.min(w) {
                let falloff = (1.0 - x as f32 / band_x as f32).powf(1.6);
                let a = peak_alpha * falloff;
                for y in y0..y1 {
                    blend_px(canvas, x as i32, y as i32, COLOR_CORAL, a);
                }
            }
            draw_line(canvas, edge_inset, y0 as i32, edge_inset, y1 as i32, COLOR_CORAL, 0.85 * opacity, line_thickness);
        }
        EdgeSide::Right => {
            let y0 = (alert.span_start * h as f32).floor() as usize;
            let y1 = ((alert.span_end * h as f32).ceil() as usize).min(h);
            for d in 0..band_x.min(w) {
                let x = w - 1 - d;
                let falloff = (1.0 - d as f32 / band_x as f32).powf(1.6);
                let a = peak_alpha * falloff;
                for y in y0..y1 {
                    blend_px(canvas, x as i32, y as i32, COLOR_CORAL, a);
                }
            }
            let rx = (w as i32 - 1 - edge_inset).max(0);
            draw_line(canvas, rx, y0 as i32, rx, y1 as i32, COLOR_CORAL, 0.85 * opacity, line_thickness);
        }
    }
}

fn draw_horizon_indicator(
    canvas: &mut RgbBuf,
    roll_deg: f32,
    is_level: bool,
    opacity: f32,
    scale: f32,
    thin: i32,
    med: i32,
) {
    let cx = (canvas.width / 2) as f32;
    let cy = (canvas.height / 2) as f32;
    let color = if is_level { COLOR_MINT } else { COLOR_AMBER };

    // Fixed horizontal reference wing ticks on left & right
    let ref_in = 78.0 * scale;
    let ref_out = 96.0 * scale;
    draw_line(canvas, (cx - ref_out) as i32, cy as i32, (cx - ref_in) as i32, cy as i32, COLOR_WHITE, 0.55 * opacity, thin);
    draw_line(canvas, (cx + ref_in) as i32, cy as i32, (cx + ref_out) as i32, cy as i32, COLOR_WHITE, 0.55 * opacity, thin);

    // Tilted horizon bar matching detected roll angle
    let rad = roll_deg.to_radians();
    let dx = rad.cos();
    let dy = rad.sin();
    let inner = 16.0 * scale;
    let outer = 68.0 * scale;
    draw_line(
        canvas,
        (cx - dx * outer).round() as i32,
        (cy - dy * outer).round() as i32,
        (cx - dx * inner).round() as i32,
        (cy - dy * inner).round() as i32,
        color,
        0.92 * opacity,
        med,
    );
    draw_line(
        canvas,
        (cx + dx * inner).round() as i32,
        (cy + dy * inner).round() as i32,
        (cx + dx * outer).round() as i32,
        (cy + dy * outer).round() as i32,
        color,
        0.92 * opacity,
        med,
    );
    draw_circle_ring(canvas, cx as i32, cy as i32, (4.0 * scale).round() as i32, color, 0.78 * opacity, thin);
}

#[inline]
fn blend_px(canvas: &mut RgbBuf, x: i32, y: i32, color: [u8; 3], alpha: f32) {
    if x < 0 || y < 0 {
        return;
    }
    let ux = x as usize;
    let uy = y as usize;
    if ux >= canvas.width || uy >= canvas.height {
        return;
    }
    let a = alpha.clamp(0.0, 1.0);
    let inv = 1.0 - a;
    let off = (uy * canvas.width + ux) * 3;
    canvas.data[off] = (canvas.data[off] as f32 * inv + color[0] as f32 * a).round() as u8;
    canvas.data[off + 1] = (canvas.data[off + 1] as f32 * inv + color[1] as f32 * a).round() as u8;
    canvas.data[off + 2] = (canvas.data[off + 2] as f32 * inv + color[2] as f32 * a).round() as u8;
}

fn fill_rect_alpha(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
) {
    let max_x = canvas.width as i32;
    let max_y = canvas.height as i32;
    for y in y0.max(0)..y1.min(max_y) {
        for x in x0.max(0)..x1.min(max_x) {
            blend_px(canvas, x, y, color, alpha);
        }
    }
}

fn draw_line(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
    thickness: i32,
) {
    let dx = (x1 - x0) as f32;
    let dy = (y1 - y0) as f32;
    let steps = dx.abs().max(dy.abs()).ceil() as i32;
    if steps == 0 {
        blend_px(canvas, x0, y0, color, alpha);
        return;
    }
    let r = (thickness - 1) / 2;
    for s in 0..=steps {
        let t = s as f32 / steps as f32;
        let px = (x0 as f32 + dx * t).round() as i32;
        let py = (y0 as f32 + dy * t).round() as i32;
        for oy in -r..=r {
            for ox in -r..=r {
                blend_px(canvas, px + ox, py + oy, color, alpha);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_dashed_line(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
    dash: i32,
    gap: i32,
    thickness: i32,
) {
    let dx = (x1 - x0) as f32;
    let dy = (y1 - y0) as f32;
    let steps = dx.abs().max(dy.abs()).ceil() as i32;
    if steps == 0 {
        return;
    }
    let period = (dash + gap).max(1);
    let r = (thickness - 1) / 2;
    for s in 0..=steps {
        if s % period < dash {
            let t = s as f32 / steps as f32;
            let px = (x0 as f32 + dx * t).round() as i32;
            let py = (y0 as f32 + dy * t).round() as i32;
            for oy in -r..=r {
                for ox in -r..=r {
                    blend_px(canvas, px + ox, py + oy, color, alpha);
                }
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_dashed_rect(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
    dash: i32,
    gap: i32,
    thickness: i32,
) {
    let period = (dash + gap).max(1);
    let r = (thickness - 1) / 2;
    for x in x0..=x1 {
        if (x - x0) % period < dash {
            for o in -r..=r {
                blend_px(canvas, x, y0 + o, color, alpha);
                blend_px(canvas, x, y1 + o, color, alpha);
            }
        }
    }
    for y in y0..=y1 {
        if (y - y0) % period < dash {
            for o in -r..=r {
                blend_px(canvas, x0 + o, y, color, alpha);
                blend_px(canvas, x1 + o, y, color, alpha);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_corner_brackets(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
    len: i32,
    thickness: i32,
) {
    let l = len.min((x1 - x0) / 3).min((y1 - y0) / 3).max(4);
    draw_line(canvas, x0, y0, x0 + l, y0, color, alpha, thickness);
    draw_line(canvas, x0, y0, x0, y0 + l, color, alpha, thickness);
    draw_line(canvas, x1, y0, x1 - l, y0, color, alpha, thickness);
    draw_line(canvas, x1, y0, x1, y0 + l, color, alpha, thickness);
    draw_line(canvas, x0, y1, x0 + l, y1, color, alpha, thickness);
    draw_line(canvas, x0, y1, x0, y1 - l, color, alpha, thickness);
    draw_line(canvas, x1, y1, x1 - l, y1, color, alpha, thickness);
    draw_line(canvas, x1, y1, x1, y1 - l, color, alpha, thickness);
}

fn draw_circle_ring(
    canvas: &mut RgbBuf,
    cx: i32,
    cy: i32,
    radius: i32,
    color: [u8; 3],
    alpha: f32,
    thickness: i32,
) {
    let r_min = (radius as f32 - thickness as f32 * 0.65).max(0.0);
    let r_max = radius as f32 + thickness as f32 * 0.65;
    let bound = radius + thickness + 1;
    for dy in -bound..=bound {
        for dx in -bound..=bound {
            let d = ((dx * dx + dy * dy) as f32).sqrt();
            if d >= r_min && d <= r_max {
                blend_px(canvas, cx + dx, cy + dy, color, alpha);
            }
        }
    }
}

fn draw_circle_filled(
    canvas: &mut RgbBuf,
    cx: i32,
    cy: i32,
    radius: i32,
    color: [u8; 3],
    alpha: f32,
) {
    let r2 = radius * radius;
    for dy in -radius..=radius {
        for dx in -radius..=radius {
            if dx * dx + dy * dy <= r2 {
                blend_px(canvas, cx + dx, cy + dy, color, alpha);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_crosshair(
    canvas: &mut RgbBuf,
    cx: i32,
    cy: i32,
    size: i32,
    gap: i32,
    color: [u8; 3],
    alpha: f32,
    thickness: i32,
) {
    draw_line(canvas, cx - size, cy, cx - gap, cy, color, alpha, thickness);
    draw_line(canvas, cx + gap, cy, cx + size, cy, color, alpha, thickness);
    draw_line(canvas, cx, cy - size, cx, cy - gap, color, alpha, thickness);
    draw_line(canvas, cx, cy + gap, cx, cy + size, color, alpha, thickness);
    draw_circle_filled(canvas, cx, cy, (thickness / 2).max(1), color, alpha);
}

#[allow(clippy::too_many_arguments)]
fn draw_arrow(
    canvas: &mut RgbBuf,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
    color: [u8; 3],
    alpha: f32,
    thickness: i32,
    head: f32,
) {
    draw_line(canvas, x0, y0, x1, y1, color, alpha, thickness);
    let ang = ((y1 - y0) as f32).atan2((x1 - x0) as f32);
    let a1 = ang + 2.55;
    let a2 = ang - 2.55;
    draw_line(
        canvas,
        x1,
        y1,
        (x1 as f32 + head * a1.cos()).round() as i32,
        (y1 as f32 + head * a1.sin()).round() as i32,
        color,
        alpha,
        thickness,
    );
    draw_line(
        canvas,
        x1,
        y1,
        (x1 as f32 + head * a2.cos()).round() as i32,
        (y1 as f32 + head * a2.sin()).round() as i32,
        color,
        alpha,
        thickness,
    );
}

#[allow(clippy::too_many_arguments)]
fn draw_badge(
    canvas: &mut RgbBuf,
    x: i32,
    y: i32,
    text: &str,
    accent: [u8; 3],
    alpha: f32,
    scale: f32,
    font_scale: i32,
) {
    let cw = canvas.width as i32;
    let ch = canvas.height as i32;
    let pad_x = (5.0 * scale).round() as i32;
    let pad_y = (3.0 * scale).round() as i32;
    let bar_w = (2.5 * scale).round().max(2.0) as i32;
    let fs = fit_font_scale(text, font_scale, (cw - pad_x * 2 - bar_w - 4).max(24));
    let text_w = (text.len() as i32) * 6 * fs;
    let badge_w = text_w + pad_x * 2 + bar_w;
    let badge_h = 7 * fs + pad_y * 2;
    let bx = x.clamp(2, (cw - badge_w - 2).max(2));
    let by = y.clamp(2, (ch - badge_h - 2).max(2));
    fill_rect_alpha(canvas, bx, by, bx + badge_w, by + badge_h, COLOR_SLATE, 0.74 * alpha);
    fill_rect_alpha(canvas, bx, by, bx + bar_w, by + badge_h, accent, 0.96 * alpha);
    draw_text(canvas, bx + bar_w + pad_x, by + pad_y, text, COLOR_WHITE, 0.96 * alpha, fs);
}

fn draw_text(
    canvas: &mut RgbBuf,
    x: i32,
    y: i32,
    text: &str,
    color: [u8; 3],
    alpha: f32,
    scale: i32,
) {
    let mut cx = x;
    for ch in text.chars() {
        let rows = glyph_5x7(ch.to_ascii_uppercase());
        for (ry, bits) in rows.iter().enumerate() {
            for rx in 0..5 {
                if (bits >> (4 - rx)) & 1 == 1 {
                    for sy in 0..scale {
                        for sx in 0..scale {
                            blend_px(
                                canvas,
                                cx + rx * scale + sx,
                                y + (ry as i32) * scale + sy,
                                color,
                                alpha,
                            );
                        }
                    }
                }
            }
        }
        cx += 6 * scale;
    }
}

/// Compact 5x7 uppercase ASCII bitmap font (zero external font dependencies).
fn glyph_5x7(ch: char) -> [u8; 7] {
    match ch {
        'A' => [0b01110, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001],
        'B' => [0b11110, 0b10001, 0b10001, 0b11110, 0b10001, 0b10001, 0b11110],
        'C' => [0b01110, 0b10001, 0b10000, 0b10000, 0b10000, 0b10001, 0b01110],
        'D' => [0b11110, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b11110],
        'E' => [0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b11111],
        'F' => [0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b10000],
        'G' => [0b01110, 0b10001, 0b10000, 0b10111, 0b10001, 0b10001, 0b01110],
        'H' => [0b10001, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001],
        'I' => [0b01110, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110],
        'J' => [0b00111, 0b00010, 0b00010, 0b00010, 0b10010, 0b10010, 0b01100],
        'K' => [0b10001, 0b10010, 0b10100, 0b11000, 0b10100, 0b10010, 0b10001],
        'L' => [0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b11111],
        'M' => [0b10001, 0b11011, 0b10101, 0b10101, 0b10001, 0b10001, 0b10001],
        'N' => [0b10001, 0b11001, 0b10101, 0b10011, 0b10001, 0b10001, 0b10001],
        'O' => [0b01110, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110],
        'P' => [0b11110, 0b10001, 0b10001, 0b11110, 0b10000, 0b10000, 0b10000],
        'Q' => [0b01110, 0b10001, 0b10001, 0b10001, 0b10101, 0b10010, 0b01101],
        'R' => [0b11110, 0b10001, 0b10001, 0b11110, 0b10100, 0b10010, 0b10001],
        'S' => [0b01111, 0b10000, 0b10000, 0b01110, 0b00001, 0b00001, 0b11110],
        'T' => [0b11111, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100],
        'U' => [0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110],
        'V' => [0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01010, 0b00100],
        'W' => [0b10001, 0b10001, 0b10001, 0b10101, 0b10101, 0b11011, 0b10001],
        'X' => [0b10001, 0b10001, 0b01010, 0b00100, 0b01010, 0b10001, 0b10001],
        'Y' => [0b10001, 0b10001, 0b01010, 0b00100, 0b00100, 0b00100, 0b00100],
        'Z' => [0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b10000, 0b11111],
        '0' => [0b01110, 0b10011, 0b10101, 0b10101, 0b11001, 0b10001, 0b01110],
        '1' => [0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110],
        '2' => [0b01110, 0b10001, 0b00001, 0b00110, 0b01000, 0b10000, 0b11111],
        '3' => [0b11110, 0b00001, 0b00001, 0b01110, 0b00001, 0b00001, 0b11110],
        '4' => [0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010],
        '5' => [0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110],
        '6' => [0b01110, 0b10000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110],
        '7' => [0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000],
        '8' => [0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110],
        '9' => [0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00001, 0b01110],
        '+' => [0b00000, 0b00100, 0b00100, 0b11111, 0b00100, 0b00100, 0b00000],
        '-' => [0b00000, 0b00000, 0b00000, 0b11111, 0b00000, 0b00000, 0b00000],
        '.' => [0b00000, 0b00000, 0b00000, 0b00000, 0b00000, 0b01100, 0b01100],
        ':' => [0b00000, 0b01100, 0b01100, 0b00000, 0b01100, 0b01100, 0b00000],
        '|' => [0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100],
        '%' => [0b11001, 0b11010, 0b00100, 0b00100, 0b01011, 0b10011, 0b00000],
        '(' => [0b00010, 0b00100, 0b01000, 0b01000, 0b01000, 0b00100, 0b00010],
        ')' => [0b01000, 0b00100, 0b00010, 0b00010, 0b00010, 0b00100, 0b01000],
        '/' => [0b00001, 0b00010, 0b00100, 0b00100, 0b01000, 0b10000, 0b00000],
        _ => [0; 7],
    }
}
