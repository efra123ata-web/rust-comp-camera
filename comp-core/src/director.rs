//! Composition 3.5 multi-style optimal crop & camera motion planner ("AI Director").
//!
//! Includes 4 classic framing styles plus 2 master DNA styles:
//! - `FanHoChiaroscuro` (何藩·光影几何)
//! - `SaulLeiterOcclusion` (索尔·莱特·长焦遮挡)
//!
//! Integrates optional on-device 8D `TasteProfile` personalization biasing.

use crate::luminance::LuminanceScratch;
use crate::taste::{build_taste_features, TasteProfile, TASTE_DIM};
use crate::types::{
    BalanceAnalysis, EngineError, GeometryAnalysis, LuminanceAnalysis, NormRect,
};

pub const DIRECTOR_PROTOCOL_VERSION: u32 = 1;
pub const DIRECTOR_OUTPUT_LEN: usize = 28;

/// Creative composition 3.5 proposal styles.
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ProposalStyle {
    /// 长焦压缩: tight subject framing (38%–62% width), strips cluttered borders, favors 2.0x–3.5x zoom.
    TeleCompress = 0,
    /// 极致留白: small subject (16%–28% width) placed off-center opposite generous quiet negative space.
    NegativeSpace = 1,
    /// 三分叙事: balanced subject (24%–40% width) on the cleanest/best-lit rule-of-thirds intersection.
    RuleOfThirds = 2,
    /// 中心对称: centered subject `(0.50, 0.48)`, rewards left-right luminance/edge symmetry and level lines.
    CenterSymmetry = 3,
    /// 何藩·光影几何: small dramatic subject (10%–24% width) inside strong light pocket with vast dark shadows.
    FanHoChiaroscuro = 4,
    /// 索尔·莱特·长焦遮挡: 2.2x–4.5x telephoto voyeuristic framing rewarding single-side foreground occlusion.
    SaulLeiterOcclusion = 5,
}

impl Default for ProposalStyle {
    fn default() -> Self {
        ProposalStyle::RuleOfThirds
    }
}

impl ProposalStyle {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(ProposalStyle::TeleCompress),
            1 => Some(ProposalStyle::NegativeSpace),
            2 => Some(ProposalStyle::RuleOfThirds),
            3 => Some(ProposalStyle::CenterSymmetry),
            4 => Some(ProposalStyle::FanHoChiaroscuro),
            5 => Some(ProposalStyle::SaulLeiterOcclusion),
            _ => None,
        }
    }

    pub fn label_zh(self) -> &'static str {
        match self {
            ProposalStyle::TeleCompress => "长焦压缩",
            ProposalStyle::NegativeSpace => "极致留白",
            ProposalStyle::RuleOfThirds => "三分叙事",
            ProposalStyle::CenterSymmetry => "中心对称",
            ProposalStyle::FanHoChiaroscuro => "何藩·光影",
            ProposalStyle::SaulLeiterOcclusion => "索尔·遮挡",
        }
    }

    fn size_profile(self) -> (f32, f32, f32) {
        // (min_w_in_crop, ideal_w_in_crop, max_w_in_crop)
        match self {
            ProposalStyle::TeleCompress => (0.38, 0.50, 0.62),
            ProposalStyle::NegativeSpace => (0.16, 0.21, 0.28),
            ProposalStyle::RuleOfThirds => (0.24, 0.31, 0.40),
            ProposalStyle::CenterSymmetry => (0.30, 0.40, 0.52),
            ProposalStyle::FanHoChiaroscuro => (0.10, 0.16, 0.24),
            ProposalStyle::SaulLeiterOcclusion => (0.26, 0.36, 0.48),
        }
    }
}

/// Optional subject bounding box passed from on-device ML Kit detection.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct SubjectBox {
    pub rect: NormRect,
}

/// Complete Composition 3.5 camera motion & framing plan.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct DirectorPlan {
    pub style: ProposalStyle,
    pub score: f32,
    pub crop: NormRect,
    pub target_aim_x: f32,
    pub target_aim_y: f32,
    pub pan_dx: f32,
    pub pan_dy: f32,
    pub recommended_zoom: f32,
    /// `0` = zoom handles framing, `1` = walk closer, `-1` = step back.
    pub distance_code: i8,
    pub suggested_steps: u8,
    /// Visual target scale multiplier relative to the current subject box.
    pub target_box_scale: f32,
    pub subject_used: NormRect,
    pub is_virtual_subject: bool,
    pub border_cleanliness: f32,
    pub symmetry_score: f32,
    pub negative_space_in_crop: f32,
    pub fused_roll_deg: f32,
    /// Recommended EV shift (`-1.2 .. +0.5`, quantized to `0.1 EV`) for Auto-EV tone guidance.
    pub recommended_ev_delta: f32,
    /// `0=均衡, 1=平光压暗, 2=压高光护层次, 3=暗调电影感, 4=暗光微提`.
    pub tone_mood_code: u8,
    /// `0=正常, 1=压低机位更有纵深, 2=可垂直90°俯拍`.
    pub pitch_hint_code: u8,
    /// `true` when aggressive edge-purge telephoto cropping was triggered.
    pub edge_purge_active: bool,
}

impl DirectorPlan {
    pub fn write_floats(&self, out: &mut [f32]) -> Result<(), EngineError> {
        if out.len() < DIRECTOR_OUTPUT_LEN {
            return Err(EngineError::OutputBufferTooSmall {
                required: DIRECTOR_OUTPUT_LEN,
                actual: out.len(),
            });
        }
        out[..DIRECTOR_OUTPUT_LEN].fill(0.0);
        out[0] = DIRECTOR_PROTOCOL_VERSION as f32;
        out[1] = self.style as u8 as f32;
        out[2] = self.score;
        out[3] = self.crop.x;
        out[4] = self.crop.y;
        out[5] = self.crop.w;
        out[6] = self.crop.h;
        out[7] = self.target_aim_x;
        out[8] = self.target_aim_y;
        out[9] = self.pan_dx;
        out[10] = self.pan_dy;
        out[11] = self.recommended_zoom;
        out[12] = self.distance_code as f32;
        out[13] = self.suggested_steps as f32;
        out[14] = self.target_box_scale;
        out[15] = self.subject_used.x;
        out[16] = self.subject_used.y;
        out[17] = self.subject_used.w;
        out[18] = self.subject_used.h;
        out[19] = if self.is_virtual_subject { 1.0 } else { 0.0 };
        out[20] = self.border_cleanliness;
        out[21] = self.symmetry_score;
        out[22] = self.negative_space_in_crop;
        out[23] = self.fused_roll_deg;
        out[24] = self.recommended_ev_delta;
        out[25] = self.tone_mood_code as f32;
        out[26] = self.pitch_hint_code as f32;
        out[27] = if self.edge_purge_active { 1.0 } else { 0.0 };
        Ok(())
    }

    pub fn to_floats(&self) -> [f32; DIRECTOR_OUTPUT_LEN] {
        let mut arr = [0.0f32; DIRECTOR_OUTPUT_LEN];
        let _ = self.write_floats(&mut arr);
        arr
    }
}

/// Stateful temporal smoother, previous-crop anchor, and cached 8D features for taste updates.
#[derive(Debug, Default, Clone)]
pub struct DirectorState {
    last_style: Option<ProposalStyle>,
    prev_crop: Option<NormRect>,
    prev_zoom: Option<f32>,
    prev_ev_delta: f32,
    pub last_viewport_features: [f32; TASTE_DIM],
    pub last_recommended_features: [f32; TASTE_DIM],
}

impl DirectorState {
    pub fn reset(&mut self) {
        self.last_style = None;
        self.prev_crop = None;
        self.prev_zoom = None;
        self.prev_ev_delta = 0.0;
    }
}

/// Compact integral images over the luminance grid for O(1) candidate scoring.
struct GridIntegrals {
    gw: usize,
    gh: usize,
    luma_sat: Vec<f32>,
    edge_sat: Vec<f32>,
    hot_sat: Vec<f32>,
    dark_sat: Vec<f32>,
}

impl GridIntegrals {
    fn build(scratch: &LuminanceScratch) -> Self {
        let gw = scratch.grid_w;
        let gh = scratch.grid_h;
        let stride = gw + 1;
        let total = stride * (gh + 1);
        let mut luma_sat = vec![0.0f32; total];
        let mut edge_sat = vec![0.0f32; total];
        let mut hot_sat = vec![0.0f32; total];
        let mut dark_sat = vec![0.0f32; total];

        for y in 0..gh {
            let mut r_luma = 0.0f32;
            let mut r_edge = 0.0f32;
            let mut r_hot = 0.0f32;
            let mut r_dark = 0.0f32;
            for x in 0..gw {
                let c = scratch.cells[y * gw + x];
                r_luma += c.mean_luma;
                r_edge += c.edge_energy;
                if c.max_luma >= 228.0 {
                    r_hot += 1.0;
                }
                if c.mean_luma <= 68.0 {
                    r_dark += 1.0;
                }
                let dst = (y + 1) * stride + (x + 1);
                let up = y * stride + (x + 1);
                luma_sat[dst] = luma_sat[up] + r_luma;
                edge_sat[dst] = edge_sat[up] + r_edge;
                hot_sat[dst] = hot_sat[up] + r_hot;
                dark_sat[dst] = dark_sat[up] + r_dark;
            }
        }
        Self {
            gw,
            gh,
            luma_sat,
            edge_sat,
            hot_sat,
            dark_sat,
        }
    }

    /// Returns `(mean_luma, mean_edge, hot_fraction, dark_fraction)`.
    fn rect_stats(&self, x0: f32, y0: f32, x1: f32, y1: f32) -> (f32, f32, f32, f32) {
        if self.gw == 0 || self.gh == 0 {
            return (128.0, 0.0, 0.0, 0.0);
        }
        let ix0 = ((x0.clamp(0.0, 1.0) * self.gw as f32).floor() as usize).min(self.gw);
        let iy0 = ((y0.clamp(0.0, 1.0) * self.gh as f32).floor() as usize).min(self.gh);
        let ix1 = ((x1.clamp(0.0, 1.0) * self.gw as f32).ceil() as usize)
            .max(ix0 + 1)
            .min(self.gw);
        let iy1 = ((y1.clamp(0.0, 1.0) * self.gh as f32).ceil() as usize)
            .max(iy0 + 1)
            .min(self.gh);

        let area = ((ix1 - ix0) * (iy1 - iy0)).max(1) as f32;
        let stride = self.gw + 1;
        let sum = |sat: &[f32]| -> f32 {
            sat[iy1 * stride + ix1] - sat[iy0 * stride + ix1] - sat[iy1 * stride + ix0]
                + sat[iy0 * stride + ix0]
        };
        (
            sum(&self.luma_sat) / area,
            sum(&self.edge_sat) / area,
            sum(&self.hot_sat) / area,
            sum(&self.dark_sat) / area,
        )
    }
}

/// Evaluates multi-scale, multi-anchor crops and produces a damped `DirectorPlan`
/// incorporating optional `TasteProfile` personalization, Auto-EV tone guidance,
/// IMU pitch hints, and aggressive edge-purge telephoto cropping.
#[allow(clippy::too_many_arguments)]
pub fn plan_composition(
    scratch: &LuminanceScratch,
    luma: &LuminanceAnalysis,
    balance: &BalanceAnalysis,
    geometry: &GeometryAnalysis,
    state: &mut DirectorState,
    taste: &TasteProfile,
    subject: Option<SubjectBox>,
    current_zoom: f32,
    min_zoom: f32,
    max_zoom: f32,
    style: ProposalStyle,
    pitch_deg: f32,
    is_monochrome_lut: bool,
) -> DirectorPlan {
    let min_z = min_zoom.max(0.5);
    let max_z = max_zoom.max(min_z);
    let cur_z = current_zoom.clamp(min_z, max_z);

    if state.last_style != Some(style) {
        state.reset();
        state.last_style = Some(style);
    }

    let integrals = GridIntegrals::build(scratch);
    let full_border_clean = compute_border_clean(&integrals, 0.0, 0.0, 1.0, 1.0, 0.12);
    let edge_purge_mode = full_border_clean < 0.58;

    // Fallback virtual subject when ML Kit has no locked/detected object.
    // When full-frame edges are cluttered (<0.62), scan interior [0.16..0.84] for the cleanest
    // high-contrast / salient focal patch instead of falling into messy table borders.
    let (subject_rect, is_virtual) = match subject {
        Some(s) if s.rect.w > 0.02 && s.rect.h > 0.02 => (clamp_norm_rect(s.rect), false),
        _ => {
            let (vx, vy) = if full_border_clean < 0.62 {
                find_clean_interior_focal_point(&integrals, luma)
            } else if let Some(pocket) = luma.light_pockets.first() {
                if pocket.score >= 0.45 {
                    (pocket.rect.center_x(), pocket.rect.center_y())
                } else {
                    (balance.centroid_x, balance.centroid_y)
                }
            } else {
                (balance.centroid_x, balance.centroid_y)
            };
            let vw = if style == ProposalStyle::FanHoChiaroscuro {
                0.16
            } else if edge_purge_mode {
                0.18
            } else {
                0.24
            };
            let vh = if style == ProposalStyle::FanHoChiaroscuro {
                0.20
            } else if edge_purge_mode {
                0.20
            } else {
                0.26
            };
            (NormRect::new(vx - vw * 0.5, vy - vh * 0.5, vw, vh), true)
        }
    };

    let subj_cx = subject_rect.center_x();
    let subj_cy = subject_rect.center_y();
    let subj_w = subject_rect.w.max(0.04);
    let subj_h = subject_rect.h.max(0.04);
    let (ideal_min_w, ideal_w, ideal_max_w) = style.size_profile();

    // Compute distance/step recommendation.
    let comfort_max_z = match style {
        ProposalStyle::SaulLeiterOcclusion => max_z.min(4.5).max(min_z),
        _ => max_z.min(3.5).max(min_z),
    };
    let max_achievable_w = subj_w * (comfort_max_z / cur_z);
    let min_achievable_w = subj_w * (min_z.max(0.85) / cur_z);

    let (distance_code, suggested_steps): (i8, u8) = if max_achievable_w < ideal_min_w * 0.80 {
        let ratio = (ideal_w / max_achievable_w.max(0.01)).max(1.0);
        let steps = ((ratio - 1.0) * 1.4).ceil().clamp(1.0, 4.0) as u8;
        (1, steps)
    } else if style != ProposalStyle::TeleCompress
        && (min_achievable_w > ideal_max_w * 1.22 || (subj_w > 0.72 && cur_z <= min_z + 0.08))
    {
        let ratio = (min_achievable_w / ideal_w.max(0.01)).max(1.0);
        let steps = ((ratio - 1.0) * 1.6).ceil().clamp(1.0, 4.0) as u8;
        (-1, steps)
    } else {
        (0, 0)
    };
    let target_box_scale = (ideal_w / subj_w).clamp(0.45, 2.2);

    let anchors: &[(f32, f32)] = match style {
        ProposalStyle::TeleCompress => &[(0.50, 0.46)],
        ProposalStyle::NegativeSpace => &[(0.28, 0.66), (0.72, 0.66), (0.28, 0.36), (0.72, 0.36)],
        ProposalStyle::RuleOfThirds => &[
            (1.0 / 3.0, 1.0 / 3.0),
            (2.0 / 3.0, 1.0 / 3.0),
            (1.0 / 3.0, 2.0 / 3.0),
            (2.0 / 3.0, 2.0 / 3.0),
        ],
        ProposalStyle::CenterSymmetry => &[(0.50, 0.48)],
        ProposalStyle::FanHoChiaroscuro => &[(0.28, 0.68), (0.72, 0.68), (0.30, 0.36), (0.70, 0.36)],
        ProposalStyle::SaulLeiterOcclusion => &[(0.34, 0.46), (0.66, 0.46)],
    };

    let min_cw = if edge_purge_mode {
        0.26f32.min(match style {
            ProposalStyle::SaulLeiterOcclusion => 0.24f32,
            _ => 0.26f32,
        })
    } else {
        match style {
            ProposalStyle::SaulLeiterOcclusion => 0.24f32,
            _ => 0.34f32,
        }
    };
    let ideal_crop_w = (subj_w / ideal_w).clamp(min_cw, 0.96);

    // Cache full current viewport 8D feature vector for shutter positive feedback.
    state.last_viewport_features = evaluate_crop_features(
        &integrals,
        luma,
        0.0,
        0.0,
        1.0,
        1.0,
        subject_rect,
        cur_z,
    );

    let mut scales = [0.0f32; 12];
    let step = (0.96 - min_cw) / 10.0;
    for (i, slot) in scales.iter_mut().take(11).enumerate() {
        *slot = min_cw + i as f32 * step;
    }
    scales[11] = ideal_crop_w;

    let mut best_score = f32::NEG_INFINITY;
    let mut best_crop = NormRect::new(0.0, 0.0, 1.0, 1.0);
    let mut best_border_clean = 1.0f32;
    let mut best_sym = 0.5f32;
    let mut best_neg = 0.5f32;
    let mut best_features = state.last_viewport_features;

    for &cw in &scales {
        let ch = cw;
        let max_x = (1.0 - cw).max(0.0);
        let max_y = (1.0 - ch).max(0.0);
        let subj_w_in_crop = subj_w / cw;
        let subj_area_in_crop = (subj_w * subj_h) / (cw * ch);
        let est_zoom = (cur_z / cw.max(0.22)).clamp(min_z, max_z);

        for &(ax, ay) in anchors {
            let base_x = (subj_cx - ax * cw).clamp(0.0, max_x);
            let base_y = (subj_cy - ay * ch).clamp(0.0, max_y);

            let offsets: [f32; 3] = [-0.045, 0.0, 0.045];
            for &ox in &offsets {
                for &oy in &offsets {
                    let cx0 = (base_x + ox).clamp(0.0, max_x);
                    let cy0 = (base_y + oy).clamp(0.0, max_y);
                    let cx1 = cx0 + cw;
                    let cy1 = cy0 + ch;

                    let local_sx = (subj_cx - cx0) / cw;
                    let local_sy = (subj_cy - cy0) / ch;
                    let pos_err = ((local_sx - ax).powi(2) + (local_sy - ay).powi(2)).sqrt();
                    let pos_score = (1.0 - pos_err / 0.38).clamp(0.0, 1.0);

                    let margin_l = (subject_rect.x - cx0) / cw;
                    let margin_r = (cx1 - (subject_rect.x + subject_rect.w)) / cw;
                    let margin_t = (subject_rect.y - cy0) / ch;
                    let margin_b = (cy1 - (subject_rect.y + subject_rect.h)) / ch;
                    let min_margin = margin_l.min(margin_r).min(margin_t).min(margin_b);
                    let contain_penalty = if min_margin < 0.0 {
                        ((-min_margin) * 140.0).min(50.0)
                    } else {
                        0.0
                    };

                    let size_score = range_score(subj_w_in_crop, ideal_min_w, ideal_max_w, 0.24);
                    let area_score = match style {
                        ProposalStyle::TeleCompress => {
                            range_score(subj_area_in_crop, 0.20, 0.45, 0.28)
                        }
                        _ => size_score,
                    };

                    // Border cleanliness stats (boosted ~2x during aggressive edge-purge mode).
                    let border_clean = compute_border_clean(&integrals, cx0, cy0, cw, ch, 0.08);
                    let border_gain = if edge_purge_mode { 2.0f32 } else { 1.0f32 };

                    // Crop interior luminance, negative space, dark shadow drama, and symmetry.
                    let (_, crop_edge, _, crop_dark) = integrals.rect_stats(cx0, cy0, cx1, cy1);
                    let neg_crop = (1.0 - (crop_edge / 28.0)).clamp(0.0, 1.0);
                    let opp_quiet = if local_sx < 0.5 {
                        let (_, re, _, _) = integrals.rect_stats(cx0 + cw * 0.45, cy0, cx1, cy1);
                        (1.0 - (re / 24.0)).clamp(0.0, 1.0)
                    } else {
                        let (_, le, _, _) = integrals.rect_stats(cx0, cy0, cx0 + cw * 0.55, cy1);
                        (1.0 - (le / 24.0)).clamp(0.0, 1.0)
                    };

                    let (ll, le, _, _) = integrals.rect_stats(cx0, cy0, cx0 + cw * 0.5, cy1);
                    let (rl, re, _, _) = integrals.rect_stats(cx0 + cw * 0.5, cy0, cx1, cy1);
                    let luma_sym = 1.0 - ((ll - rl).abs() / 110.0).clamp(0.0, 1.0);
                    let edge_sym = 1.0 - ((le - re).abs() / 26.0).clamp(0.0, 1.0);
                    let sym_score = (0.60 * luma_sym + 0.40 * edge_sym).clamp(0.0, 1.0);

                    // Shadow drama: dark shadow mass + overall scene luminance std dev.
                    let contrast_norm = (luma.std_luma / 65.0).clamp(0.0, 1.0);
                    let shadow_drama = (0.62 * crop_dark + 0.38 * contrast_norm).clamp(0.0, 1.0);

                    // Single-side foreground occlusion (16%–32% strip on left OR right side).
                    let occ_strength = compute_single_side_occlusion(&integrals, cx0, cy0, cw, ch, local_sx);

                    // Light pocket alignment bonus.
                    let pocket_wrap = if let Some(p) = luma.light_pockets.first() {
                        let px = p.rect.center_x();
                        let py = p.rect.center_y();
                        let inside = px >= cx0 + cw * 0.06
                            && px <= cx1 - cw * 0.06
                            && py >= cy0 + ch * 0.06
                            && py <= cy1 - ch * 0.06;
                        if inside { p.score } else { 0.0 }
                    } else {
                        0.0
                    };

                    let dist_center = ((local_sx - 0.5).powi(2) + (local_sy - 0.5).powi(2)).sqrt();
                    let features = build_taste_features(
                        subj_w_in_crop,
                        opp_quiet.max(neg_crop),
                        border_clean,
                        shadow_drama,
                        dist_center,
                        sym_score,
                        est_zoom,
                        occ_strength,
                    );
                    let taste_bias = taste.score_bias(&features);

                    let continuity_bonus = match state.prev_crop {
                        Some(prev) => {
                            let d = (cx0 - prev.x).abs()
                                + (cy0 - prev.y).abs()
                                + (cw - prev.w).abs();
                            (1.0 - (d / 0.25)).clamp(0.0, 1.0) * 4.5
                        }
                        None => 0.0,
                    };

                    let level_penalty = match style {
                        ProposalStyle::CenterSymmetry => {
                            ((geometry.fused_roll_deg.abs() - 1.2).max(0.0) * 3.8).min(24.0)
                        }
                        _ => ((geometry.fused_roll_deg.abs() - 2.2).max(0.0) * 2.0).min(12.0),
                    };

                    let total = match style {
                        ProposalStyle::TeleCompress => {
                            let zoom_bias = (1.0 - cw) * 14.0;
                            30.0 * pos_score
                                + 26.0 * (0.5 * size_score + 0.5 * area_score)
                                + (28.0 * border_gain) * border_clean
                                + zoom_bias
                                + pocket_wrap * 5.0
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                        ProposalStyle::NegativeSpace => {
                            let wide_bias = cw * 12.0;
                            24.0 * pos_score
                                + 20.0 * size_score
                                + (16.0 * border_gain) * border_clean
                                + 28.0 * (0.55 * opp_quiet + 0.45 * neg_crop)
                                + wide_bias
                                + pocket_wrap * 6.0
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                        ProposalStyle::RuleOfThirds => {
                            30.0 * pos_score
                                + 24.0 * size_score
                                + (24.0 * border_gain) * border_clean
                                + 10.0 * neg_crop
                                + pocket_wrap * 10.0
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                        ProposalStyle::CenterSymmetry => {
                            32.0 * pos_score
                                + 20.0 * size_score
                                + (18.0 * border_gain) * border_clean
                                + 30.0 * sym_score
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                        ProposalStyle::FanHoChiaroscuro => {
                            // Master DNA: small subject + massive dark shadow drama + light shaft pocket!
                            22.0 * pos_score
                                + 24.0 * size_score
                                + (14.0 * if edge_purge_mode { 2.0 } else { 0.0 }) * border_clean
                                + 30.0 * shadow_drama
                                + 22.0 * pocket_wrap
                                + 12.0 * neg_crop
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                        ProposalStyle::SaulLeiterOcclusion => {
                            // Master DNA: telephoto compression (2.2x–4.5x) + single-side foreground occlusion bonus!
                            let tele_sweet = range_score(est_zoom, 2.2, 4.5, 1.4);
                            22.0 * pos_score
                                + 18.0 * size_score
                                + 20.0 * tele_sweet
                                + 34.0 * occ_strength
                                + 8.0 * opp_quiet
                                + continuity_bonus
                                + taste_bias
                                - contain_penalty
                                - level_penalty
                        }
                    };

                    if total > best_score {
                        best_score = total;
                        best_crop = NormRect::new(cx0, cy0, cw, ch);
                        best_border_clean = border_clean;
                        best_sym = sym_score;
                        best_neg = opp_quiet.max(neg_crop);
                        best_features = features;
                    }
                }
            }
        }
    }

    let raw_zoom = (cur_z / best_crop.w.max(0.22)).clamp(min_z, max_z);

    let had_prev = state.prev_crop.is_some();
    let (smoothed_crop, smoothed_zoom) = match (state.prev_crop, state.prev_zoom) {
        (Some(pc), Some(pz)) => {
            let a = 0.35f32;
            let sc = NormRect::new(
                pc.x + (best_crop.x - pc.x) * a,
                pc.y + (best_crop.y - pc.y) * a,
                pc.w + (best_crop.w - pc.w) * a,
                pc.h + (best_crop.h - pc.h) * a,
            );
            let sz = (pz + (raw_zoom - pz) * a).clamp(min_z, max_z);
            (sc, sz)
        }
        _ => (best_crop, raw_zoom),
    };
    state.prev_crop = Some(smoothed_crop);
    state.prev_zoom = Some(smoothed_zoom);
    state.last_recommended_features = best_features;

    // Auto-EV tone guidance from 256-bin luminance distribution.
    let (raw_ev, tone_mood_code) = compute_auto_ev(&scratch.hist, luma, style, is_monochrome_lut);
    let smoothed_ev = if had_prev {
        state.prev_ev_delta + (raw_ev - state.prev_ev_delta) * 0.28
    } else {
        raw_ev
    };
    let recommended_ev_delta = ((smoothed_ev.clamp(-1.2, 0.5)) * 10.0).round() / 10.0;
    state.prev_ev_delta = smoothed_ev;

    // IMU Pitch 3D camera-angle cue.
    let pitch_hint_code = compute_pitch_hint(pitch_deg, style, best_sym);

    // Aggressive edge-purge confirmation flag.
    let edge_purge_active =
        edge_purge_mode && (best_border_clean - full_border_clean >= 0.22) && smoothed_crop.w <= 0.62;

    let aim_x = smoothed_crop.center_x();
    let aim_y = smoothed_crop.center_y();

    DirectorPlan {
        style,
        score: best_score.clamp(0.0, 100.0),
        crop: smoothed_crop,
        target_aim_x: aim_x,
        target_aim_y: aim_y,
        pan_dx: aim_x - 0.5,
        pan_dy: aim_y - 0.5,
        recommended_zoom: smoothed_zoom,
        distance_code,
        suggested_steps,
        target_box_scale,
        subject_used: subject_rect,
        is_virtual_subject: is_virtual,
        border_cleanliness: best_border_clean,
        symmetry_score: best_sym,
        negative_space_in_crop: best_neg,
        fused_roll_deg: geometry.fused_roll_deg,
        recommended_ev_delta,
        tone_mood_code,
        pitch_hint_code,
        edge_purge_active,
    }
}

fn compute_border_clean(
    integrals: &GridIntegrals,
    cx0: f32,
    cy0: f32,
    cw: f32,
    ch: f32,
    frac: f32,
) -> f32 {
    let cx1 = cx0 + cw;
    let cy1 = cy0 + ch;
    let bx = (cw * frac).max(0.015);
    let by = (ch * frac).max(0.015);
    let (_, ge_l, gh_l, _) = integrals.rect_stats(cx0, cy0, cx0 + bx, cy1);
    let (_, ge_r, gh_r, _) = integrals.rect_stats(cx1 - bx, cy0, cx1, cy1);
    let (_, ge_t, gh_t, _) = integrals.rect_stats(cx0, cy0, cx1, cy0 + by);
    let (_, ge_b, gh_b, _) = integrals.rect_stats(cx0, cy1 - by, cx1, cy1);
    let avg_border_edge = (ge_l + ge_r + ge_t + ge_b) * 0.25;
    let max_border_hot = gh_l.max(gh_r).max(gh_t).max(gh_b);
    (1.0 - (avg_border_edge / 38.0).clamp(0.0, 0.65) - (max_border_hot / 0.28).clamp(0.0, 0.55))
        .clamp(0.0, 1.0)
}

/// Scans interior `[0.16..0.84]` patches when full-frame borders are cluttered so the
/// fallback virtual subject anchors on a clean salient focus instead of messy edges.
fn find_clean_interior_focal_point(
    integrals: &GridIntegrals,
    luma: &LuminanceAnalysis,
) -> (f32, f32) {
    let (int_mean, _, _, _) = integrals.rect_stats(0.14, 0.14, 0.86, 0.86);
    let patch_half = 0.09f32;
    let mut best_score = f32::NEG_INFINITY;
    let mut best_pt = (0.5f32, 0.5f32);

    for gy in 0..7 {
        let cy = 0.24 + (gy as f32 / 6.0) * 0.52;
        for gx in 0..7 {
            let cx = 0.24 + (gx as f32 / 6.0) * 0.52;
            let x0 = (cx - patch_half).max(0.14);
            let y0 = (cy - patch_half).max(0.14);
            let x1 = (cx + patch_half).min(0.86);
            let y1 = (cy + patch_half).min(0.86);
            let (pm, pe, ph, _) = integrals.rect_stats(x0, y0, x1, y1);
            let contrast = ((pm - int_mean).abs() / 68.0).clamp(0.0, 1.0);
            let edge_sal = (pe / 24.0).clamp(0.0, 1.0);
            let ring_clean = compute_border_clean(integrals, x0 - 0.05, y0 - 0.05, (x1 - x0) + 0.10, (y1 - y0) + 0.10, 0.22);
            let pocket_bonus = luma
                .light_pockets
                .first()
                .map(|p| {
                    let d = ((p.rect.center_x() - cx).powi(2) + (p.rect.center_y() - cy).powi(2)).sqrt();
                    if d < 0.22 { p.score * 0.35 } else { 0.0 }
                })
                .unwrap_or(0.0);
            let score = 0.40 * contrast + 0.22 * edge_sal + 0.38 * ring_clean + pocket_bonus - ph * 0.25;
            if score > best_score {
                best_score = score;
                best_pt = (cx, cy);
            }
        }
    }
    best_pt
}

fn compute_auto_ev(
    hist: &[u32; 256],
    luma: &LuminanceAnalysis,
    style: ProposalStyle,
    is_monochrome_lut: bool,
) -> (f32, u8) {
    let total: u64 = hist.iter().map(|&c| c as u64).sum();
    if total == 0 {
        return (0.0, 0);
    }
    let inv = 1.0 / total as f32;
    let dark_ratio = hist[0..32].iter().map(|&c| c as u64).sum::<u64>() as f32 * inv;
    let mid_ratio = hist[64..=192].iter().map(|&c| c as u64).sum::<u64>() as f32 * inv;
    let bright_ratio = hist[235..256].iter().map(|&c| c as u64).sum::<u64>() as f32 * inv;

    if bright_ratio > 0.06 && luma.mean_luma > 100.0 {
        let ev = (-0.7 - (bright_ratio - 0.06) * 2.0).clamp(-1.0, -0.7);
        return (ev, 2); // 压高光护层次
    }
    if mid_ratio > 0.56 && dark_ratio < 0.08 {
        if is_monochrome_lut || style == ProposalStyle::FanHoChiaroscuro {
            return (-0.9, 3); // 暗调电影感
        }
        return (-0.6, 1); // 平光压暗
    }
    if style == ProposalStyle::FanHoChiaroscuro && luma.mean_luma > 115.0 {
        let ev = (-0.7 - (luma.mean_luma - 115.0) / 140.0).clamp(-1.0, -0.7);
        return (ev, 3); // 暗调电影感
    }
    if luma.mean_luma < 45.0 && bright_ratio < 0.015 && style != ProposalStyle::FanHoChiaroscuro {
        return (0.3, 4); // 暗光微提
    }
    (0.0, 0)
}

fn compute_pitch_hint(pitch_deg: f32, style: ProposalStyle, sym_score: f32) -> u8 {
    if !pitch_deg.is_finite() {
        return 0;
    }
    if pitch_deg > -42.0 && pitch_deg <= -24.0 {
        if style == ProposalStyle::CenterSymmetry && sym_score >= 0.72 {
            0
        } else {
            1 // 压低机位更有纵深
        }
    } else if (-58.0..=-42.0).contains(&pitch_deg) {
        2 // 可垂直90°俯拍
    } else {
        0
    }
}

/// Evaluates whether one side (16%–32% strip) contains a strong dark or textured foreground
/// occluder while the opposite side remains clean and the subject sits away from the occluder.
fn compute_single_side_occlusion(
    integrals: &GridIntegrals,
    cx0: f32,
    cy0: f32,
    cw: f32,
    ch: f32,
    local_sx: f32,
) -> f32 {
    let strip = cw * 0.24;
    let cx1 = cx0 + cw;
    let cy1 = cy0 + ch;
    let (l_luma, l_edge, _, l_dark) = integrals.rect_stats(cx0, cy0, cx0 + strip, cy1);
    let (r_luma, r_edge, _, r_dark) = integrals.rect_stats(cx1 - strip, cy0, cx1, cy1);

    // Occluder score rewards dark foreground silhouette OR dense foreground texture.
    let l_occ = (0.55 * l_dark + 0.30 * (l_edge / 30.0).clamp(0.0, 1.0) + 0.15 * ((135.0 - l_luma) / 110.0).clamp(0.0, 1.0))
        .clamp(0.0, 1.0);
    let r_occ = (0.55 * r_dark + 0.30 * (r_edge / 30.0).clamp(0.0, 1.0) + 0.15 * ((135.0 - r_luma) / 110.0).clamp(0.0, 1.0))
        .clamp(0.0, 1.0);

    // Strong asymmetry means one side frames the shot and the other stays open.
    let left_wins = if local_sx > 0.48 { (l_occ - r_occ * 0.72).clamp(0.0, 1.0) } else { 0.0 };
    let right_wins = if local_sx < 0.52 { (r_occ - l_occ * 0.72).clamp(0.0, 1.0) } else { 0.0 };
    left_wins.max(right_wins)
}

#[allow(clippy::too_many_arguments)]
fn evaluate_crop_features(
    integrals: &GridIntegrals,
    luma: &LuminanceAnalysis,
    cx0: f32,
    cy0: f32,
    cw: f32,
    ch: f32,
    subject_rect: NormRect,
    zoom_ratio: f32,
) -> [f32; TASTE_DIM] {
    let cx1 = cx0 + cw;
    let cy1 = cy0 + ch;
    let bx = (cw * 0.08).max(0.015);
    let by = (ch * 0.08).max(0.015);
    let (_, ge_l, gh_l, _) = integrals.rect_stats(cx0, cy0, cx0 + bx, cy1);
    let (_, ge_r, gh_r, _) = integrals.rect_stats(cx1 - bx, cy0, cx1, cy1);
    let (_, ge_t, gh_t, _) = integrals.rect_stats(cx0, cy0, cx1, cy0 + by);
    let (_, ge_b, gh_b, _) = integrals.rect_stats(cx0, cy1 - by, cx1, cy1);
    let avg_be = (ge_l + ge_r + ge_t + ge_b) * 0.25;
    let max_bh = gh_l.max(gh_r).max(gh_t).max(gh_b);
    let border_clean = (1.0 - (avg_be / 38.0).clamp(0.0, 0.65) - (max_bh / 0.28).clamp(0.0, 0.55))
        .clamp(0.0, 1.0);

    let (_, crop_edge, _, crop_dark) = integrals.rect_stats(cx0, cy0, cx1, cy1);
    let neg = (1.0 - (crop_edge / 28.0)).clamp(0.0, 1.0);
    let (ll, le, _, _) = integrals.rect_stats(cx0, cy0, cx0 + cw * 0.5, cy1);
    let (rl, re, _, _) = integrals.rect_stats(cx0 + cw * 0.5, cy0, cx1, cy1);
    let sym = (0.60 * (1.0 - ((ll - rl).abs() / 110.0).clamp(0.0, 1.0))
        + 0.40 * (1.0 - ((le - re).abs() / 26.0).clamp(0.0, 1.0)))
    .clamp(0.0, 1.0);

    let local_sx = ((subject_rect.center_x() - cx0) / cw.max(0.01)).clamp(0.0, 1.0);
    let local_sy = ((subject_rect.center_y() - cy0) / ch.max(0.01)).clamp(0.0, 1.0);
    let dist_center = ((local_sx - 0.5).powi(2) + (local_sy - 0.5).powi(2)).sqrt();
    let shadow_drama = (0.62 * crop_dark + 0.38 * (luma.std_luma / 65.0).clamp(0.0, 1.0)).clamp(0.0, 1.0);
    let occ = compute_single_side_occlusion(integrals, cx0, cy0, cw, ch, local_sx);

    build_taste_features(
        subject_rect.w / cw.max(0.01),
        neg,
        border_clean,
        shadow_drama,
        dist_center,
        sym,
        zoom_ratio,
        occ,
    )
}

fn clamp_norm_rect(r: NormRect) -> NormRect {
    let x = r.x.clamp(0.0, 0.98);
    let y = r.y.clamp(0.0, 0.98);
    let w = r.w.clamp(0.02, 1.0 - x);
    let h = r.h.clamp(0.02, 1.0 - y);
    NormRect { x, y, w, h }
}

fn range_score(val: f32, lo: f32, hi: f32, falloff: f32) -> f32 {
    if val >= lo && val <= hi {
        1.0
    } else if val < lo {
        (1.0 - (lo - val) / falloff.max(1e-3)).clamp(0.0, 1.0)
    } else {
        (1.0 - (val - hi) / falloff.max(1e-3)).clamp(0.0, 1.0)
    }
}
