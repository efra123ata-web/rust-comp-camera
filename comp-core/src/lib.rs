//! `comp-core`: Zero-dependency real-time AI Composition 2.0 core engine and `.cube` 3D LUT library.
//!
//! Designed for cross-platform deployment across Windows, Android `arm64-v8a` (`cargo-ndk`),
//! and WebAssembly with zero runtime allocations in the main analysis loop after warmup.

pub mod balance;
pub mod director;
pub mod geometry;
#[cfg(feature = "android")]
pub mod jni_bridge;
pub mod luminance;
pub mod lut;
pub mod stabilizer;
pub mod taste;
pub mod types;

use std::time::Instant;

pub use director::{
    DirectorPlan, DirectorState, ProposalStyle, SubjectBox, DIRECTOR_OUTPUT_LEN,
    DIRECTOR_PROTOCOL_VERSION,
};
use luminance::LuminanceScratch;
pub use luminance::{HISTOGRAM_BINS, HISTOGRAM_OUTPUT_LEN};
pub use lut::CubeLut;
pub use stabilizer::{HintStabilizer, Kalman1D, StabilizerConfig};
pub use taste::{
    TasteProfile, FEAT_EDGE_CLEANLINESS, FEAT_FOREGROUND_OCCLUSION, FEAT_NEGATIVE_SPACE,
    FEAT_OFF_CENTER_TENSION, FEAT_SHADOW_DRAMA, FEAT_SUBJECT_SCALE, FEAT_SYMMETRY,
    FEAT_TELE_ZOOM_PREF, TASTE_DIM,
};
pub use types::{
    decode_jni_floats, BalanceAnalysis, CompositionReport, EdgeAlert, EdgeSide, EngineError,
    FrameView, GeometryAnalysis, HintCode, HudState, ImuPose, JniCompositionOutput,
    JniDecodedFrame, LightPocket, LuminanceAnalysis, NormRect, StyleMode, EDGE_REASON_BRIGHT,
    EDGE_REASON_CLUTTER, JNI_MAX_EDGES, JNI_MAX_POCKETS, JNI_OUTPUT_LEN, JNI_PROTOCOL_VERSION,
};

/// Main entry point combining luminance, visual balance, geometry/IMU fusion,
/// and Kalman/hysteresis stabilization.
#[derive(Debug)]
pub struct CompositionEngine {
    style: StyleMode,
    stabilizer: HintStabilizer,
    scratch: LuminanceScratch,
    last_luminance: LuminanceAnalysis,
    last_balance: BalanceAnalysis,
    last_geometry: GeometryAnalysis,
    last_pitch_deg: f32,
    is_monochrome_lut: bool,
    director_state: DirectorState,
    taste_profile: TasteProfile,
}

impl CompositionEngine {
    /// Creates an engine configured for `style` with default stabilization parameters.
    pub fn new(style: StyleMode) -> Self {
        Self::with_stabilizer_config(style, StabilizerConfig::default())
    }

    /// Creates an engine with custom Kalman/hysteresis stabilization parameters.
    pub fn with_stabilizer_config(style: StyleMode, config: StabilizerConfig) -> Self {
        Self {
            style,
            stabilizer: HintStabilizer::new(config),
            scratch: LuminanceScratch::new(),
            last_luminance: LuminanceAnalysis::default(),
            last_balance: BalanceAnalysis::default(),
            last_geometry: GeometryAnalysis::default(),
            last_pitch_deg: f32::NAN,
            is_monochrome_lut: false,
            director_state: DirectorState::default(),
            taste_profile: TasteProfile::default(),
        }
    }

    /// Informs Auto-EV tone guidance whether a monochrome film LUT is currently active.
    pub fn set_monochrome_lut(&mut self, enabled: bool) {
        self.is_monochrome_lut = enabled;
    }

    pub fn style(&self) -> StyleMode {
        self.style
    }

    /// Switches composition style mode and resets hint hysteresis counters.
    pub fn set_style(&mut self, style: StyleMode) {
        if self.style != style {
            self.style = style;
            self.stabilizer.reset_hint_latch();
        }
    }

    /// Resets Kalman filters, hysteresis latches, and director crop smoothing.
    pub fn reset(&mut self) {
        self.stabilizer.reset();
        self.director_state.reset();
    }

    /// Resets only the Composition 3.0 director smoothing state (e.g., on style switch or relock).
    pub fn reset_director(&mut self) {
        self.director_state.reset();
    }

    /// Restores the persisted 8D aesthetic taste profile.
    pub fn set_taste_profile(&mut self, weights: &[f32], sample_count: u32) {
        self.taste_profile.set_state(weights, sample_count);
    }

    /// Resets learned aesthetic memory back to neutral cold start.
    pub fn reset_taste_profile(&mut self) {
        self.taste_profile.reset();
    }

    /// Current read-only snapshot of learned taste preferences.
    pub fn taste_profile(&self) -> &TasteProfile {
        &self.taste_profile
    }

    /// Exports a smoothed 32-bin normalized luminance histogram plus shadow (`[32]`)
    /// and highlight (`[33]`) clipping ratios from the most recently analyzed frame.
    /// Returns `false` if no frame has been analyzed yet.
    pub fn luminance_histogram(&self, out: &mut [f32; HISTOGRAM_OUTPUT_LEN]) -> bool {
        luminance::compute_luminance_histogram(&self.scratch.hist, out)
    }

    /// Records positive/negative user feedback against either the final viewport
    /// (shutter capture) or the latest AI-recommended crop (skip/rejection).
    pub fn record_taste_feedback(
        &mut self,
        signal: f32,
        use_current_viewport: bool,
        current_zoom: f32,
    ) -> TasteProfile {
        let mut features = if use_current_viewport {
            self.director_state.last_viewport_features
        } else {
            self.director_state.last_recommended_features
        };
        if current_zoom.is_finite() && current_zoom > 0.4 && use_current_viewport {
            features[FEAT_TELE_ZOOM_PREF] = ((current_zoom - 1.65) / 1.4).clamp(-1.0, 1.0);
        }
        self.taste_profile.record_feedback(&features, signal);
        self.taste_profile.clone()
    }

    /// Runs the Composition 3.5 multi-style crop & camera-motion planner against the
    /// cached luminance/balance/geometry result from the most recent `analyze` call.
    #[allow(clippy::too_many_arguments)]
    pub fn plan_composition(
        &mut self,
        subject: Option<SubjectBox>,
        current_zoom: f32,
        min_zoom: f32,
        max_zoom: f32,
        proposal_style: ProposalStyle,
    ) -> DirectorPlan {
        director::plan_composition(
            &self.scratch,
            &self.last_luminance,
            &self.last_balance,
            &self.last_geometry,
            &mut self.director_state,
            &self.taste_profile,
            subject,
            current_zoom,
            min_zoom,
            max_zoom,
            proposal_style,
            self.last_pitch_deg,
            self.is_monochrome_lut,
        )
    }

    /// Analyzes a single Y-plane frame with stateful temporal smoothing & hysteresis latching.
    pub fn analyze(
        &mut self,
        frame: &FrameView<'_>,
        imu: Option<ImuPose>,
    ) -> Result<CompositionReport, EngineError> {
        let start = Instant::now();
        let (mut report, raw_hint, level_tol) = self.analyze_raw_inner(frame, imu);
        self.stabilizer.update(&mut report, raw_hint, level_tol);
        report.processing_us = start.elapsed().as_micros() as u64;
        Ok(report)
    }

    /// Stateless single-frame analysis (ideal for desktop still-photo evaluation and benchmarks).
    pub fn analyze_single(
        &mut self,
        frame: &FrameView<'_>,
        imu: Option<ImuPose>,
    ) -> Result<CompositionReport, EngineError> {
        let start = Instant::now();
        let (mut report, raw_hint, _level_tol) = self.analyze_raw_inner(frame, imu);
        let max_edge_sev = report
            .luminance
            .edge_alerts
            .iter()
            .map(|a| a.severity)
            .fold(0.0f32, f32::max);
        let is_balanced = report.score >= 78.0
            && report.geometry.is_level
            && max_edge_sev < 0.40
            && raw_hint == HintCode::SteadyBalanced;
        report.hud_state = if is_balanced {
            HudState::Balanced
        } else {
            HudState::Guiding
        };
        report.hud_opacity = if is_balanced { 0.65 } else { 1.0 };
        report.primary_hint = raw_hint;
        report.processing_us = start.elapsed().as_micros() as u64;
        Ok(report)
    }

    /// Analyzes a raw strided Y plane with zero-copy clockwise `rotation_degrees` (`0/90/180/270`).
    #[allow(clippy::too_many_arguments)]
    pub fn analyze_y_plane_rotated(
        &mut self,
        data: &[u8],
        raw_width: usize,
        raw_height: usize,
        row_stride: usize,
        pixel_stride: usize,
        rotation_degrees: i32,
        imu: Option<ImuPose>,
    ) -> Result<CompositionReport, EngineError> {
        let view = FrameView::new_rotated(
            data,
            raw_width,
            raw_height,
            row_stride,
            pixel_stride,
            rotation_degrees,
        )?;
        self.analyze(&view, imu)
    }

    /// Analyzes a frame and converts directly to a flat `#[repr(C)]` struct for JNI / ByteBuffer.
    pub fn analyze_to_jni(
        &mut self,
        frame: &FrameView<'_>,
        imu: Option<ImuPose>,
    ) -> Result<JniCompositionOutput, EngineError> {
        let report = self.analyze(frame, imu)?;
        Ok(JniCompositionOutput::from(&report))
    }

    fn analyze_raw_inner(
        &mut self,
        frame: &FrameView<'_>,
        imu: Option<ImuPose>,
    ) -> (CompositionReport, HintCode, f32) {
        let luminance = luminance::analyze_luminance(frame, &mut self.scratch);
        let geometry = geometry::analyze_geometry(frame, imu, self.style);
        let balance = balance::analyze_balance(&self.scratch, &luminance, &geometry, self.style);

        self.last_luminance = luminance.clone();
        self.last_balance = balance;
        self.last_geometry = geometry;
        self.last_pitch_deg = imu.map(|p| p.pitch_deg).unwrap_or(f32::NAN);

        let raw_hint = pick_primary_hint(self.style, &luminance, &balance, &geometry);
        let level_tol = match self.style {
            StyleMode::Architecture => 1.5,
            _ => 2.5,
        };

        let report = CompositionReport {
            style: self.style,
            score: balance.balance_score,
            hud_state: HudState::Guiding,
            hud_opacity: 1.0,
            primary_hint: raw_hint,
            luminance,
            balance,
            geometry,
            processing_us: 0,
        };
        (report, raw_hint, level_tol)
    }
}

fn pick_primary_hint(
    style: StyleMode,
    luma: &LuminanceAnalysis,
    balance: &BalanceAnalysis,
    geometry: &GeometryAnalysis,
) -> HintCode {
    let worst_edge = luma.edge_alerts.first();

    // 1. Architecture prioritizes straight lines first.
    if style == StyleMode::Architecture && !geometry.is_level {
        return level_hint(geometry.fused_roll_deg);
    }

    // 2. Severe outer 10% distraction always gets immediate subtractive feedback.
    if let Some(edge) = worst_edge {
        if edge.severity >= 0.45 {
            return edge_hint(edge.side);
        }
    }

    // 3. Horizon tilt correction for other modes.
    if !geometry.is_level {
        return level_hint(geometry.fused_roll_deg);
    }

    // 4. Moderate edge distraction.
    if let Some(edge) = worst_edge {
        if edge.severity >= 0.28 {
            return edge_hint(edge.side);
        }
    }

    // 5. Documentary highlights strong light pockets when subject hasn't settled near it.
    if style == StyleMode::Documentary {
        if let Some(pocket) = luma.light_pockets.first() {
            let dx = balance.centroid_x - pocket.rect.center_x();
            let dy = balance.centroid_y - pocket.rect.center_y();
            if pocket.score >= 0.55 && (dx * dx + dy * dy).sqrt() > 0.16 {
                return HintCode::MoveToLightPocket;
            }
        }
    }

    // 6. Minimal mode protects generous negative space.
    if style == StyleMode::Minimal && balance.negative_space_ratio < 0.45 {
        return HintCode::MoreNegativeSpace;
    }

    // 7. Gentle framing pan nudge for non-subtractive modes.
    if style != StyleMode::Subtractive {
        let nx = balance.nudge_x;
        let ny = balance.nudge_y;
        let thresh = 0.16;
        if nx.abs() >= thresh || ny.abs() >= thresh {
            return if nx.abs() >= ny.abs() {
                if nx > 0.0 {
                    HintCode::PanRight
                } else {
                    HintCode::PanLeft
                }
            } else if ny > 0.0 {
                HintCode::PanDown
            } else {
                HintCode::PanUp
            };
        }
    }

    HintCode::SteadyBalanced
}

fn level_hint(fused_roll_deg: f32) -> HintCode {
    // Positive roll_deg means lines tilt clockwise in image -> rotate camera clockwise
    // (or counter depending on device hold): rolling camera CW tilts image lines CCW back to 0.
    if fused_roll_deg > 0.0 {
        HintCode::LevelRight
    } else {
        HintCode::LevelLeft
    }
}

fn edge_hint(side: EdgeSide) -> HintCode {
    match side {
        EdgeSide::Top => HintCode::ClearEdgeTop,
        EdgeSide::Bottom => HintCode::ClearEdgeBottom,
        EdgeSide::Left => HintCode::ClearEdgeLeft,
        EdgeSide::Right => HintCode::ClearEdgeRight,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_solid(w: usize, h: usize, val: u8) -> Vec<u8> {
        vec![val; w * h]
    }

    fn draw_rect(buf: &mut [u8], w: usize, h: usize, x0: usize, y0: usize, x1: usize, y1: usize, val: u8) {
        for y in y0.min(h)..y1.min(h) {
            for x in x0.min(w)..x1.min(w) {
                buf[y * w + x] = val;
            }
        }
    }

    #[test]
    fn test_frame_view_strided_yuv() {
        // 4x3 logical image packed with row_stride=10 and pixel_stride=2
        let mut raw = vec![0u8; 3 * 10];
        for y in 0..3 {
            for x in 0..4 {
                raw[y * 10 + x * 2] = (y * 10 + x + 1) as u8;
            }
        }
        let view = FrameView::new(&raw, 4, 3, 10, 2).expect("valid strided frame");
        assert_eq!(view.get(0, 0), 1);
        assert_eq!(view.get(3, 0), 4);
        assert_eq!(view.get(2, 2), 23);
        assert!(FrameView::new(&raw[..10], 4, 3, 10, 2).is_err());
        assert!(FrameView::from_tight(&raw, 0, 3).is_err());
    }

    #[test]
    fn test_light_pocket_detection() {
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 28);
        // Bright window shaft inside upper-left-center interior (~12% area)
        draw_rect(&mut y_buf, w, h, 65, 55, 165, 140, 215);

        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let mut scratch = LuminanceScratch::new();
        let luma = luminance::analyze_luminance(&frame, &mut scratch);

        assert!(
            !luma.light_pockets.is_empty(),
            "expected at least one detected light pocket"
        );
        let p = &luma.light_pockets[0];
        assert!(p.contrast_ratio > 3.0, "contrast ratio was {}", p.contrast_ratio);
        assert!(p.rect.center_x() > 0.18 && p.rect.center_x() < 0.55);
        assert!(p.rect.center_y() > 0.20 && p.rect.center_y() < 0.62);
        assert!(p.score > 0.5);
    }

    #[test]
    fn test_edge_alert_bright_hotspot() {
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 96);
        // Blown-out bright glare strip inside right 10% border
        draw_rect(&mut y_buf, w, h, w - 22, 40, w, 120, 252);

        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let mut scratch = LuminanceScratch::new();
        let luma = luminance::analyze_luminance(&frame, &mut scratch);

        let right_alert = luma
            .edge_alerts
            .iter()
            .find(|a| a.side == EdgeSide::Right)
            .expect("expected bright hotspot alert on right edge");
        assert!(right_alert.severity >= 0.45, "severity={}", right_alert.severity);
        assert_ne!(right_alert.reason_code & EDGE_REASON_BRIGHT, 0);
    }

    #[test]
    fn test_edge_alert_no_false_positive_on_clean_minimal_wall() {
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 224);
        // Clean dark ceramic vase silhouette near left thirds intersection
        draw_rect(&mut y_buf, w, h, 88, 92, 126, 176, 42);

        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let mut scratch = LuminanceScratch::new();
        let luma = luminance::analyze_luminance(&frame, &mut scratch);

        assert!(
            luma.edge_alerts.is_empty(),
            "uniform clean wall should not trigger edge alerts, got {:?}",
            luma.edge_alerts
        );
    }

    #[test]
    fn test_minimal_balance_scoring_and_negative_space() {
        let (w, h) = (320, 240);
        // Good minimal scene: clean bright canvas + subject near (1/3, 2/3)
        let mut good = make_solid(w, h, 222);
        draw_rect(&mut good, w, h, 86, 120, 126, 192, 48);

        // Poor minimal scene: noisy checkerboard clutter + blown right edge glare
        let mut messy = vec![0u8; w * h];
        for y in 0..h {
            for x in 0..w {
                let block = ((x / 10) + (y / 10)) % 2;
                messy[y * w + x] = if block == 0 { 40 } else { 195 };
            }
        }
        draw_rect(&mut messy, w, h, w - 24, 0, w, 120, 255);

        let mut engine = CompositionEngine::new(StyleMode::Minimal);
        let r_good = engine
            .analyze_single(&FrameView::from_tight(&good, w, h).unwrap(), None)
            .unwrap();
        let r_messy = engine
            .analyze_single(&FrameView::from_tight(&messy, w, h).unwrap(), None)
            .unwrap();

        assert!(
            r_good.balance.negative_space_ratio > 0.70,
            "neg space was {}",
            r_good.balance.negative_space_ratio
        );
        assert!(
            r_good.score > r_messy.score + 35.0,
            "expected good ({}) >> messy ({})",
            r_good.score,
            r_messy.score
        );
    }

    #[test]
    fn test_geometry_roll_detection_and_imu_fusion() {
        let (w, h) = (320, 240);
        let target_deg = 7.0f32;
        let rad = target_deg.to_radians();
        let cos_a = rad.cos();
        let sin_a = rad.sin();
        let cx = w as f32 * 0.5;
        let cy = h as f32 * 0.5;

        // Draw crisp modernist grid rotated clockwise by +7 degrees
        let mut y_buf = make_solid(w, h, 35);
        for y in 0..h {
            for x in 0..w {
                let dx = x as f32 - cx;
                let dy = y as f32 - cy;
                // Inverse rotate by -target_deg
                let ux = dx * cos_a + dy * sin_a;
                let uy = -dx * sin_a + dy * cos_a;
                if (ux.abs() < 110.0) && (uy.abs() < 80.0) {
                    let gx = ((ux + 200.0) % 28.0) < 20.0;
                    let gy = ((uy + 200.0) % 26.0) < 18.0;
                    y_buf[y * w + x] = if gx && gy { 210 } else { 70 };
                }
            }
        }

        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let geo = geometry::analyze_geometry(&frame, None, StyleMode::Architecture);
        assert!(
            (geo.visual_roll_deg - target_deg).abs() <= 1.8,
            "expected roll near {} deg, got {} (strength={})",
            target_deg,
            geo.visual_roll_deg,
            geo.line_strength
        );
        assert!(!geo.is_level);

        // Verify IMU fusion on a flat textureless frame leans strongly on IMU reading.
        let flat = make_solid(w, h, 128);
        let flat_frame = FrameView::from_tight(&flat, w, h).unwrap();
        let geo_imu = geometry::analyze_geometry(
            &flat_frame,
            Some(ImuPose {
                pitch_deg: 2.0,
                roll_deg: -6.0, // camera rolled CCW -6° => horizon tilts CW +6°
                timestamp_ms: 100,
            }),
            StyleMode::Architecture,
        );
        assert!(
            (geo_imu.fused_roll_deg - 6.0).abs() <= 1.5,
            "expected IMU-fused roll near +6.0, got {}",
            geo_imu.fused_roll_deg
        );
    }

    #[test]
    fn test_stabilizer_kalman_and_hysteresis() {
        let mut stab = HintStabilizer::new(StabilizerConfig {
            enter_frames: 4,
            balanced_enter_frames: 4,
            balanced_exit_frames: 3,
            balanced_score_enter: 78.0,
            balanced_score_exit: 68.0,
            fade_in_rate: 0.30,
            fade_out_rate: 0.25,
        });

        let make_report = |score: f32, roll: f32| CompositionReport {
            style: StyleMode::Minimal,
            score,
            geometry: GeometryAnalysis {
                fused_roll_deg: roll,
                is_level: roll.abs() <= 2.5,
                ..Default::default()
            },
            ..Default::default()
        };

        // Frame 1: initial lock to PanRight
        let mut r = make_report(60.0, 0.5);
        stab.update(&mut r, HintCode::PanRight, 2.5);
        assert_eq!(r.primary_hint, HintCode::PanRight);
        assert_eq!(r.hud_state, HudState::Guiding);

        // 2-frame glitch should NOT switch hint away from PanRight
        for _ in 0..2 {
            let mut rg = make_report(61.0, 0.4);
            stab.update(&mut rg, HintCode::ClearEdgeLeft, 2.5);
            assert_eq!(rg.primary_hint, HintCode::PanRight);
        }

        // 4 consecutive frames of PanLeft SHOULD latch to PanLeft
        for i in 0..4 {
            let mut rl = make_report(62.0, 0.2);
            stab.update(&mut rl, HintCode::PanLeft, 2.5);
            if i < 3 {
                assert_eq!(rl.primary_hint, HintCode::PanRight);
            } else {
                assert_eq!(rl.primary_hint, HintCode::PanLeft);
            }
        }

        // Feed sustained balanced high scores -> enter Balanced & fade opacity down
        let mut last_state = HudState::Guiding;
        let mut last_opacity = 1.0f32;
        for _ in 0..30 {
            let mut rb = make_report(92.0, 0.0);
            stab.update(&mut rb, HintCode::SteadyBalanced, 2.5);
            last_state = rb.hud_state;
            last_opacity = rb.hud_opacity;
            if rb.hud_state == HudState::Balanced {
                assert_eq!(rb.primary_hint, HintCode::SteadyBalanced);
            }
        }
        assert_eq!(last_state, HudState::Balanced);
        assert!(
            last_opacity < 0.05,
            "expected HUD opacity to fade near 0.0 when balanced, got {}",
            last_opacity
        );
    }

    #[test]
    fn test_cube_lut_identity_and_trilinear() {
        let id = CubeLut::identity(17).unwrap();
        let test_rgb = [0.23, 0.67, 0.91];
        let out = id.apply_rgb_f32(test_rgb[0], test_rgb[1], test_rgb[2]);
        for i in 0..3 {
            assert!((out[i] - test_rgb[i]).abs() < 1e-5);
        }

        // Hand-verified asymmetric 2x2x2 LUT with comments & custom domain
        let cube_text = r#"
TITLE "Test Asymmetric"
# Comment line
LUT_3D_SIZE 2
DOMAIN_MIN 0.0 0.0 0.0
DOMAIN_MAX 2.0 2.0 2.0
0.0 0.0 0.0
1.0 0.0 0.0
0.0 1.0 0.0
1.0 1.0 0.0
0.0 0.0 1.0
0.5 0.0 1.0
0.0 0.5 1.0
1.0 1.0 1.0
"#;
        let lut = CubeLut::parse_str(cube_text).unwrap();
        // Input (0.5, 1.0, 1.5) maps to normalized (0.25, 0.5, 0.75)
        let res = lut.apply_rgb_f32(0.5, 1.0, 1.5);
        // Manual trilinear check:
        // b=0 plane at (0.25, 0.5): R=0.25, G=0.5, B=0.0
        // b=1 plane at (0.25, 0.5):
        //   g=0 line at r=0.25 -> (0.125, 0.0, 1.0)
        //   g=1 line at r=0.25 -> (0.25, 0.625, 1.0)
        //   at g=0.5 -> (0.1875, 0.3125, 1.0)
        // lerp b=0.75 -> (0.25*0.25 + 0.75*0.1875, 0.25*0.5 + 0.75*0.3125, 0.75)
        //              = (0.203125, 0.359375, 0.75)
        assert!((res[0] - 0.203125).abs() < 1e-5, "r={}", res[0]);
        assert!((res[1] - 0.359375).abs() < 1e-5, "g={}", res[1]);
        assert!((res[2] - 0.75).abs() < 1e-5, "b={}", res[2]);

        // Reject 1D LUT and wrong entry count
        assert!(CubeLut::parse_str("LUT_1D_SIZE 16\n").is_err());
        assert!(CubeLut::parse_str("LUT_3D_SIZE 2\n0 0 0\n").is_err());
    }

    #[test]
    fn test_jni_output_and_320x240_smoke() {
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 40);
        draw_rect(&mut y_buf, w, h, 80, 60, 170, 150, 210);
        draw_rect(&mut y_buf, w, h, w - 18, 20, w, 90, 250);

        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        let jni = engine.analyze_to_jni(&frame, None).unwrap();

        assert_eq!(jni.style, StyleMode::Documentary.to_u8());
        assert!(jni.score >= 0.0 && jni.score <= 100.0);
        assert!(jni.pocket_count >= 1);
        assert!(jni.edge_severity[EdgeSide::Right.index()] > 0.25);
    }

    #[test]
    fn test_corner_dedup_and_edge_penalty_soft_cap() {
        let top_left_a = EdgeAlert {
            side: EdgeSide::Top,
            severity: 0.85,
            span_start: 0.0,
            span_end: 0.12,
            peak_luma: 243.0,
            clutter_score: 0.0,
            reason_code: EDGE_REASON_BRIGHT,
        };
        let top_left_b = EdgeAlert {
            side: EdgeSide::Left,
            severity: 0.80,
            span_start: 0.0,
            span_end: 0.06,
            peak_luma: 243.0,
            clutter_score: 0.0,
            reason_code: EDGE_REASON_BRIGHT,
        };
        let right = EdgeAlert {
            side: EdgeSide::Right,
            severity: 0.91,
            span_start: 0.19,
            span_end: 0.25,
            peak_luma: 254.0,
            clutter_score: 0.0,
            reason_code: EDGE_REASON_BRIGHT,
        };

        let (dedup_sum, max_sev) = balance::compute_effective_edge_severity(&[
            top_left_a,
            top_left_b,
            right,
        ]);
        // Top(0.85) + Left(0.80) at the same top-left corner merge into 0.85 + Right(0.91) = 1.76
        assert!(
            (dedup_sum - 1.76).abs() < 1e-4,
            "expected dedup_sum=1.76, got {}",
            dedup_sum
        );
        assert!((max_sev - 0.91).abs() < 1e-4);

        // Even with 4 severe alerts across all edges, Subtractive score stays well above 0.0
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 110);
        draw_rect(&mut y_buf, w, h, 0, 0, 42, 32, 255); // top-left glare
        draw_rect(&mut y_buf, w, h, w - 24, 30, w, 90, 255); // right glare
        draw_rect(&mut y_buf, w, h, w - 28, h - 28, w, h, 255); // bottom-right glare
        let mut engine = CompositionEngine::new(StyleMode::Subtractive);
        let report = engine
            .analyze_single(&FrameView::from_tight(&y_buf, w, h).unwrap(), None)
            .unwrap();
        assert!(
            report.score >= 35.0,
            "soft cap should prevent score collapse to 0, got {}",
            report.score
        );
    }

    #[test]
    fn test_bottom_center_soft_garment_not_flagged_but_clipped_glare_is() {
        let (w, h) = (240, 320);
        // Simulate midtone portrait with soft white sweater smoothly rising across bottom center
        let mut soft = make_solid(w, h, 118);
        for y in 230..h {
            let t = (y - 230) as f32 / (h - 230) as f32;
            let lum = (165.0 + t * 50.0) as u8; // softly ramps 165 -> 215 (peak < 238, gentle grad)
            for x in 80..160 {
                soft[y * w + x] = lum;
            }
        }
        let mut scratch = LuminanceScratch::new();
        let luma_soft =
            luminance::analyze_luminance(&FrameView::from_tight(&soft, w, h).unwrap(), &mut scratch);
        assert!(
            luma_soft.edge_alerts.iter().all(|a| a.side != EdgeSide::Bottom),
            "soft continuous bottom-center garment should not alert, got {:?}",
            luma_soft.edge_alerts
        );

        // Hard clipped spotlight at bottom center MUST still trigger an alert
        let mut clipped = make_solid(w, h, 100);
        draw_rect(&mut clipped, w, h, 96, h - 22, 144, h, 252);
        let luma_clipped = luminance::analyze_luminance(
            &FrameView::from_tight(&clipped, w, h).unwrap(),
            &mut scratch,
        );
        assert!(
            luma_clipped.edge_alerts.iter().any(|a| a.side == EdgeSide::Bottom),
            "hard clipped bottom-center glare must still alert"
        );
    }

    #[test]
    fn test_doc_closeup_centered_subject_tolerance() {
        let (w, h) = (240, 320);
        let mut y_buf = make_solid(w, h, 110);
        // Large soft-textured centered close-up portrait mass filling center region
        for y in 52..268 {
            for x in 46..194 {
                let dx = (x as f32 - 120.0) / 74.0;
                let dy = (y as f32 - 160.0) / 108.0;
                let r2 = dx * dx + dy * dy;
                if r2 <= 1.0 {
                    let shade = (1.0 - r2 * 0.4) * 85.0;
                    let tex = (((x * 7 + y * 13) % 17) as f32 - 8.0) * 1.4;
                    y_buf[y * w + x] = (140.0 + shade * 0.4 + tex).clamp(0.0, 220.0) as u8;
                }
            }
        }
        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        let r = engine
            .analyze_single(&FrameView::from_tight(&y_buf, w, h).unwrap(), None)
            .unwrap();
        assert!(
            (r.balance.target_x - 0.5).abs() < 0.01 && (r.balance.target_y - 0.5).abs() < 0.01,
            "expected close-up centered anchor (0.5, 0.5), got ({}, {})",
            r.balance.target_x,
            r.balance.target_y
        );
        assert!(
            r.balance.nudge_x.abs() < 0.01 && r.balance.nudge_y.abs() < 0.01,
            "expected relaxed deadzone zero nudge, got ({}, {})",
            r.balance.nudge_x,
            r.balance.nudge_y
        );
    }

    #[test]
    fn test_frame_view_rotation_90_and_270_consistency() {
        // Upright portrait target scene (w=240, h=320) with light pocket in upper-left & glare on right edge.
        let (uw, uh) = (240usize, 320usize);
        let mut upright = make_solid(uw, uh, 32);
        draw_rect(&mut upright, uw, uh, 36, 48, 120, 140, 212);
        draw_rect(&mut upright, uw, uh, uw - 20, 60, uw, 130, 252);

        // Encode raw sensor buffer rotated 90° CCW so rotating CW +90° restores `upright`.
        // Upright pixel (lx, ly) comes from raw (rx = ly, ry = raw_h - 1 - lx), with raw_w = uh, raw_h = uw.
        let mut raw_for_90 = vec![0u8; uh * uw];
        for ly in 0..uh {
            for lx in 0..uw {
                let rx = ly;
                let ry = uw - 1 - lx;
                raw_for_90[ry * uh + rx] = upright[ly * uw + lx];
            }
        }

        // Encode raw sensor buffer rotated 90° CW so rotating CW +270° restores `upright`.
        // Upright pixel (lx, ly) comes from raw (rx = raw_w - 1 - ly, ry = lx), with raw_w = uh, raw_h = uw.
        let mut raw_for_270 = vec![0u8; uh * uw];
        for ly in 0..uh {
            for lx in 0..uw {
                let rx = uh - 1 - ly;
                let ry = lx;
                raw_for_270[ry * uh + rx] = upright[ly * uw + lx];
            }
        }

        let view_u = FrameView::from_tight(&upright, uw, uh).unwrap();
        let view_90 = FrameView::new_rotated(&raw_for_90, uh, uw, uh, 1, 90).unwrap();
        let view_270 = FrameView::new_rotated(&raw_for_270, uh, uw, uh, 1, 270).unwrap();
        assert_eq!((view_90.width, view_90.height), (uw, uh));
        assert_eq!((view_270.width, view_270.height), (uw, uh));
        assert!(FrameView::new_rotated(&raw_for_90, uh, uw, uh, 1, 45).is_err());

        // Pixel-exact sampling check on corners & interior
        for &(x, y) in &[(0, 0), (uw - 1, 0), (0, uh - 1), (uw - 1, uh - 1), (77, 155)] {
            assert_eq!(view_90.get(x, y), view_u.get(x, y));
            assert_eq!(view_270.get(x, y), view_u.get(x, y));
        }

        let mut e0 = CompositionEngine::new(StyleMode::Documentary);
        let mut e90 = CompositionEngine::new(StyleMode::Documentary);
        let mut e270 = CompositionEngine::new(StyleMode::Documentary);
        let r0 = e0.analyze_single(&view_u, None).unwrap();
        let r90 = e90.analyze_single(&view_90, None).unwrap();
        let r270 = e270.analyze_single(&view_270, None).unwrap();

        assert!((r0.score - r90.score).abs() < 1e-4);
        assert!((r0.score - r270.score).abs() < 1e-4);
        assert_eq!(r0.luminance.edge_alerts.len(), r90.luminance.edge_alerts.len());
        assert_eq!(r0.luminance.edge_alerts.len(), r270.luminance.edge_alerts.len());
        assert_eq!(r0.luminance.light_pockets.len(), r90.luminance.light_pockets.len());
        assert_eq!(r0.luminance.light_pockets.len(), r270.luminance.light_pockets.len());
    }

    #[test]
    fn test_jni_float_protocol_round_trip() {
        let (w, h) = (320, 240);
        let mut y_buf = make_solid(w, h, 35);
        draw_rect(&mut y_buf, w, h, 64, 52, 160, 148, 214); // light pocket
        draw_rect(&mut y_buf, w, h, w - 20, 30, w, 100, 252); // right edge glare

        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        let report = engine
            .analyze_single(&FrameView::from_tight(&y_buf, w, h).unwrap(), None)
            .unwrap();

        let packed = report.to_jni_floats();
        assert_eq!(packed.len(), JNI_OUTPUT_LEN);

        let decoded = decode_jni_floats(&packed).expect("valid 48-float packet");
        assert_eq!(decoded.protocol_version, JNI_PROTOCOL_VERSION);
        assert!((decoded.score - report.score).abs() < 1e-4);
        assert_eq!(decoded.hud_state, report.hud_state as u8);
        assert!((decoded.hud_opacity - report.hud_opacity).abs() < 1e-4);
        assert_eq!(decoded.primary_hint, report.primary_hint as u8);
        assert!((decoded.fused_roll_deg - report.geometry.fused_roll_deg).abs() < 1e-4);
        assert!((decoded.centroid_x - report.balance.centroid_x).abs() < 1e-4);
        assert!((decoded.centroid_y - report.balance.centroid_y).abs() < 1e-4);
        assert!((decoded.target_x - report.balance.target_x).abs() < 1e-4);
        assert!((decoded.target_y - report.balance.target_y).abs() < 1e-4);
        assert!((decoded.nudge_x - report.balance.nudge_x).abs() < 1e-4);
        assert!((decoded.nudge_y - report.balance.nudge_y).abs() < 1e-4);
        assert!((decoded.negative_space_ratio - report.balance.negative_space_ratio).abs() < 1e-4);
        assert_eq!(decoded.edge_alerts.len(), report.luminance.edge_alerts.len().min(JNI_MAX_EDGES));
        assert_eq!(decoded.light_pockets.len(), report.luminance.light_pockets.len().min(JNI_MAX_POCKETS));
        assert!(decode_jni_floats(&packed[..10]).is_err());
    }

    #[test]
    fn test_rgba_tetrahedral_lut_and_intensity_blend() {
        // Identity LUT preserves every pixel across tetrahedral interpolation.
        let id = CubeLut::identity(17).unwrap();
        let mut rgba = vec![
            12u8, 84, 210, 255,
            240, 128, 32, 180,
            0, 0, 0, 64,
            255, 255, 255, 255,
        ];
        let orig = rgba.clone();
        id.apply_rgba_buffer_tetrahedral_in_place(&mut rgba, 1.0);
        assert_eq!(rgba, orig);

        // Simple 2x2x2 warm-shift LUT constructed from flattened RGB payload.
        let mut flat = Vec::with_capacity(8 * 3);
        for b in 0..2 {
            for g in 0..2 {
                for r in 0..2 {
                    flat.push((r as f32 + 0.2).clamp(0.0, 1.0));
                    flat.push(g as f32);
                    flat.push((b as f32 * 0.5).clamp(0.0, 1.0));
                }
            }
        }
        let lut = CubeLut::from_raw_rgb(2, &flat).unwrap();

        let mut buf_full = vec![100u8, 120, 200, 137];
        let mut buf_half = buf_full.clone();
        let mut buf_zero = buf_full.clone();

        lut.apply_rgba_buffer_tetrahedral_in_place(&mut buf_full, 1.0);
        lut.apply_rgba_buffer_tetrahedral_in_place(&mut buf_half, 0.5);
        lut.apply_rgba_buffer_tetrahedral_in_place(&mut buf_zero, 0.0);

        // Alpha untouched in all modes
        assert_eq!(buf_full[3], 137);
        assert_eq!(buf_half[3], 137);
        assert_eq!(buf_zero, vec![100, 120, 200, 137]);

        // At r=0 -> 0.2, r=1 -> clamped 1.0, so input r=100/255 maps to 0.2 + (100/255)*0.8 ≈ 131/255.
        assert!((buf_full[0] as i32 - 131).abs() <= 1, "full r={}", buf_full[0]);
        assert!((buf_full[1] as i32 - 120).abs() <= 1, "full g={}", buf_full[1]);
        assert!((buf_full[2] as i32 - 100).abs() <= 1, "full b={}", buf_full[2]);

        // Half intensity blends linearly between original (100, 120, 200) and full (131, 120, 100)
        assert!((buf_half[0] as i32 - 116).abs() <= 1, "half r={}", buf_half[0]);
        assert!((buf_half[2] as i32 - 150).abs() <= 1, "half b={}", buf_half[2]);

        // Reject malformed flattened length
        assert!(CubeLut::from_raw_rgb(2, &flat[..6]).is_err());
    }

    #[test]
    fn test_director_styles_produce_differentiated_crops_and_zoom() {
        let (w, h) = (240usize, 320usize);
        // Clean minimal wall on left/top, slight clutter/glare near right edge, small subject near (0.44, 0.50).
        let mut y_buf = make_solid(w, h, 212);
        // Small crisp subject (width ~0.18, height ~0.22)
        draw_rect(&mut y_buf, w, h, 84, 125, 128, 195, 42);
        // Right-border bright glare strip & busy texture to encourage avoiding right edge
        draw_rect(&mut y_buf, w, h, w - 18, 20, w, 290, 252);
        for y in 40..240 {
            for x in 190..220 {
                y_buf[y * w + x] = if ((x / 4) + (y / 4)) % 2 == 0 { 60 } else { 220 };
            }
        }

        let subj = Some(SubjectBox {
            rect: NormRect::new(84.0 / w as f32, 125.0 / h as f32, 44.0 / w as f32, 70.0 / h as f32),
        });
        let frame = FrameView::from_tight(&y_buf, w, h).unwrap();
        let mut engine = CompositionEngine::new(StyleMode::Minimal);
        engine.analyze_single(&frame, None).unwrap();

        let p_tele = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::TeleCompress);
        let p_neg = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::NegativeSpace);
        let p_thirds = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        let p_sym = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::CenterSymmetry);

        // TeleCompress should crop tightest and recommend a noticeably higher zoom than NegativeSpace.
        assert!(
            p_tele.recommended_zoom > p_neg.recommended_zoom + 0.35,
            "expected tele zoom ({:.2}) >> negative-space zoom ({:.2})",
            p_tele.recommended_zoom,
            p_neg.recommended_zoom
        );
        assert!(
            p_tele.crop.w < p_neg.crop.w - 0.10,
            "expected tele crop_w ({:.2}) < neg crop_w ({:.2})",
            p_tele.crop.w,
            p_neg.crop.w
        );

        // CenterSymmetry vs RuleOfThirds should yield distinct aim centers.
        let aim_diff = (p_sym.target_aim_x - p_thirds.target_aim_x).abs()
            + (p_sym.target_aim_y - p_thirds.target_aim_y).abs();
        assert!(
            aim_diff > 0.03,
            "expected distinct aim centers between sym ({:.2},{:.2}) and thirds ({:.2},{:.2})",
            p_sym.target_aim_x,
            p_sym.target_aim_y,
            p_thirds.target_aim_x,
            p_thirds.target_aim_y
        );

        // Wire protocol length check
        let floats = p_tele.to_floats();
        assert_eq!(floats.len(), DIRECTOR_OUTPUT_LEN);
        assert_eq!(floats[0] as u32, DIRECTOR_PROTOCOL_VERSION);

        // Tiny distant subject should trigger walk-closer (distance_code == 1)
        let tiny_subj = Some(SubjectBox {
            rect: NormRect::new(0.47, 0.47, 0.05, 0.06),
        });
        let p_far = engine.plan_composition(tiny_subj, 1.0, 1.0, 3.0, ProposalStyle::TeleCompress);
        assert_eq!(p_far.distance_code, 1, "tiny subject should suggest walking closer");
        assert!(p_far.suggested_steps >= 1);
    }

    #[test]
    fn test_all_builtin_cube_luts_parse_and_differ() {
        let base = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .parent()
            .expect("workspace root")
            .join("android-app")
            .join("app")
            .join("src")
            .join("main")
            .join("assets")
            .join("luts");
        let files = [
            "fuji_nc_neg.cube",
            "fuji_cc_chrome.cube",
            "fuji_reala_ace.cube",
            "kodak_portra_400.cube",
            "kodak_gold_200.cube",
            "kodak_vision3_500t.cube",
            "nikon_cinebias_teal.cube",
            "nikon_vintage_mellow.cube",
            "lumix_cinelike_a2.cube",
            "lumix_teal_flat.cube",
            "hasselblad_hncs.cube",
            "hasselblad_xpan_bw.cube",
        ];

        let mut loaded = Vec::with_capacity(files.len());
        for name in files {
            let path = base.join(name);
            let lut = CubeLut::from_file(&path)
                .unwrap_or_else(|e| panic!("failed to parse {}: {}", path.display(), e));
            assert_eq!(lut.size, 17, "{} must be 17x17x17", name);
            assert_eq!(lut.data.len(), 17 * 17 * 17, "{} entry count mismatch", name);
            for rgb in &lut.data {
                for &v in rgb {
                    assert!(
                        (0.0..=1.0).contains(&v) && v.is_finite(),
                        "{} contains out-of-range value {}",
                        name,
                        v
                    );
                }
            }
            loaded.push((name, lut));
        }

        // Hasselblad XPan BW must be strictly monochrome (R == G == B)
        let mono = &loaded.iter().find(|(n, _)| *n == "hasselblad_xpan_bw.cube").unwrap().1;
        let mono_out = mono.apply_rgb_tetrahedral_f32(0.78, 0.44, 0.20);
        assert!((mono_out[0] - mono_out[1]).abs() < 1e-4 && (mono_out[1] - mono_out[2]).abs() < 1e-4);

        // Kodak Vision3 500T dark shadow must lean distinctly cool (B > R)
        let cine500 = &loaded.iter().find(|(n, _)| *n == "kodak_vision3_500t.cube").unwrap().1;
        let s500 = cine500.apply_rgb_tetrahedral_f32(0.18, 0.18, 0.18);
        assert!(s500[2] > s500[0] + 0.05, "500T shadow={:?}", s500);

        // Every pair of the 12 brand LUTs must produce visibly distinct transformations
        let probes = [
            [0.18f32, 0.18, 0.18],
            [0.72, 0.56, 0.44],
            [0.28, 0.58, 0.30],
            [0.35, 0.55, 0.82],
            [0.86, 0.84, 0.80],
        ];
        for i in 0..loaded.len() {
            for j in (i + 1)..loaded.len() {
                let mut diff_sum = 0.0f32;
                for p in probes {
                    let a = loaded[i].1.apply_rgb_tetrahedral_f32(p[0], p[1], p[2]);
                    let b = loaded[j].1.apply_rgb_tetrahedral_f32(p[0], p[1], p[2]);
                    diff_sum += (a[0] - b[0]).abs() + (a[1] - b[1]).abs() + (a[2] - b[2]).abs();
                }
                assert!(
                    diff_sum > 0.06,
                    "LUTs {} and {} are too similar (diff_sum={})",
                    loaded[i].0,
                    loaded[j].0,
                    diff_sum
                );
            }
        }
    }

    #[test]
    fn test_master_dna_fan_ho_and_saul_leiter() {
        let (w, h) = (240usize, 320usize);
        // Dramatic dark scene with strong bright light shaft in upper-left & small silhouette inside.
        let mut dark_scene = make_solid(w, h, 24);
        draw_rect(&mut dark_scene, w, h, 42, 48, 130, 152, 224);
        let small_subj = Some(SubjectBox {
            rect: NormRect::new(0.28, 0.32, 0.12, 0.16),
        });
        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        engine
            .analyze_single(&FrameView::from_tight(&dark_scene, w, h).unwrap(), None)
            .unwrap();
        let p_fan = engine.plan_composition(small_subj, 1.0, 0.6, 5.0, ProposalStyle::FanHoChiaroscuro);
        let p_tele = engine.plan_composition(small_subj, 1.0, 0.6, 5.0, ProposalStyle::TeleCompress);
        assert!(
            p_fan.crop.w > p_tele.crop.w + 0.08,
            "Fan Ho should preserve vast dark drama ({}) vs tight Tele ({})",
            p_fan.crop.w,
            p_tele.crop.w
        );

        // Saul Leiter occlusion scene: dark textured framing column on left of tight crop + distant subject beside it.
        let mut occ_scene = make_solid(w, h, 188);
        for y in 0..h {
            for x in 56..96 {
                occ_scene[y * w + x] = if (x + y) % 8 < 4 { 24 } else { 44 };
            }
        }
        draw_rect(&mut occ_scene, w, h, 114, 118, 146, 178, 70);
        let occ_subj = Some(SubjectBox {
            rect: NormRect::new(114.0 / w as f32, 118.0 / h as f32, 32.0 / w as f32, 60.0 / h as f32),
        });
        engine
            .analyze_single(&FrameView::from_tight(&occ_scene, w, h).unwrap(), None)
            .unwrap();
        let p_saul = engine.plan_composition(occ_subj, 1.0, 0.6, 5.0, ProposalStyle::SaulLeiterOcclusion);
        let p_neg = engine.plan_composition(occ_subj, 1.0, 0.6, 5.0, ProposalStyle::NegativeSpace);
        assert!(
            p_saul.recommended_zoom >= 2.0,
            "Saul Leiter should favor telephoto compression, got {}x",
            p_saul.recommended_zoom
        );
        assert!(
            p_saul.recommended_zoom > p_neg.recommended_zoom + 0.35,
            "Saul Leiter zoom ({}x) should exceed NegativeSpace ({}x)",
            p_saul.recommended_zoom,
            p_neg.recommended_zoom
        );
    }

    #[test]
    fn test_taste_profile_learning_and_director_bias() {
        let mut profile = TasteProfile::default();
        let drama_feat = [
            -0.8, 0.85, 0.3, 0.9, 0.7, -0.5, 0.6, 0.2,
        ];
        // Repeated positive feedback strengthens weights smoothly & remains bounded in [-1, 1]
        for _ in 0..30 {
            profile.record_feedback(&drama_feat, 1.0);
        }
        assert_eq!(profile.sample_count, 30);
        assert!(profile.weights[FEAT_SHADOW_DRAMA] > 0.5);
        assert!(profile.weights[FEAT_SUBJECT_SCALE] < -0.5);
        for &w in &profile.weights {
            assert!((-1.0..=1.0).contains(&w));
        }

        // Negative feedback nudges weight back down
        let before = profile.weights[FEAT_SHADOW_DRAMA];
        profile.record_feedback(&drama_feat, -0.55);
        assert!(profile.weights[FEAT_SHADOW_DRAMA] < before);

        // Verify engine JNI-equivalent methods change director crop score
        let (w, h) = (240usize, 320usize);
        let mut scene = make_solid(w, h, 30);
        draw_rect(&mut scene, w, h, 60, 80, 140, 180, 210);
        let subj = Some(SubjectBox {
            rect: NormRect::new(0.32, 0.32, 0.22, 0.26),
        });
        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        engine
            .analyze_single(&FrameView::from_tight(&scene, w, h).unwrap(), None)
            .unwrap();
        let neutral = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        engine.set_taste_profile(&profile.weights, profile.sample_count);
        let biased = engine.plan_composition(subj, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert!(
            (biased.score - neutral.score).abs() > 0.5,
            "learned taste profile should shift score (neutral={}, biased={})",
            neutral.score,
            biased.score
        );

        let updated = engine.record_taste_feedback(1.0, true, 1.8);
        // 30 positive + 1 negative + 1 viewport feedback = 32
        assert_eq!(updated.sample_count, 32);
        engine.reset_taste_profile();
        assert_eq!(engine.taste_profile().sample_count, 0);
    }

    #[test]
    fn test_luminance_histogram_bins_and_clipping() {
        let (w, h) = (64usize, 48usize);
        let mut engine = CompositionEngine::new(StyleMode::Minimal);
        let mut out = [0.0f32; HISTOGRAM_OUTPUT_LEN];

        // Fresh engine has no frame yet -> returns false.
        assert!(!engine.luminance_histogram(&mut out));

        let peak_bin = |bins: &[f32]| -> usize {
            bins.iter()
                .take(HISTOGRAM_BINS)
                .enumerate()
                .max_by(|a, b| a.1.partial_cmp(b.1).unwrap())
                .map(|(idx, _)| idx)
                .unwrap()
        };

        // 1) Pure black frame (Y=0): peak at bin 0, shadow_clip=1.0, highlight_clip=0.0
        let black = make_solid(w, h, 0);
        engine
            .analyze_single(&FrameView::from_tight(&black, w, h).unwrap(), None)
            .unwrap();
        assert!(engine.luminance_histogram(&mut out));
        assert_eq!(peak_bin(&out), 0);
        assert!((out[0] - 1.0).abs() < 1e-5);
        assert!((out[32] - 1.0).abs() < 1e-5);
        assert!(out[33].abs() < 1e-5);

        // 2) Pure white frame (Y=255): peak at bin 31, shadow_clip=0.0, highlight_clip=1.0
        let white = make_solid(w, h, 255);
        engine
            .analyze_single(&FrameView::from_tight(&white, w, h).unwrap(), None)
            .unwrap();
        assert!(engine.luminance_histogram(&mut out));
        assert_eq!(peak_bin(&out), 31);
        assert!((out[31] - 1.0).abs() < 1e-5);
        assert!(out[32].abs() < 1e-5);
        assert!((out[33] - 1.0).abs() < 1e-5);

        // 3) Mid-gray frame (Y=128): peak at bin 16, zero clipping on both ends
        let gray = make_solid(w, h, 128);
        engine
            .analyze_single(&FrameView::from_tight(&gray, w, h).unwrap(), None)
            .unwrap();
        assert!(engine.luminance_histogram(&mut out));
        assert_eq!(peak_bin(&out), 16);
        assert!((out[16] - 1.0).abs() < 1e-5);
        assert!(out[32].abs() < 1e-5);
        assert!(out[33].abs() < 1e-5);
    }

    #[test]
    fn test_auto_ev_flat_midtone_and_mono() {
        let (w, h) = (160usize, 120usize);
        // Flat indoor mid-gray scene (mid_ratio ~1.0, dark_ratio=0.0)
        let mut flat = make_solid(w, h, 128);
        for y in 40..80 {
            for x in 60..100 {
                flat[y * w + x] = 152;
            }
        }
        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        engine
            .analyze_single(&FrameView::from_tight(&flat, w, h).unwrap(), None)
            .unwrap();

        let plan_color = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert!(plan_color.recommended_ev_delta <= -0.5, "got {}", plan_color.recommended_ev_delta);
        assert_eq!(plan_color.tone_mood_code, 1);

        engine.reset_director();
        engine.set_monochrome_lut(true);
        let plan_mono = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert!(plan_mono.recommended_ev_delta <= -0.8, "got {}", plan_mono.recommended_ev_delta);
        assert_eq!(plan_mono.tone_mood_code, 3);
    }

    #[test]
    fn test_pitch_hint_zones() {
        let (w, h) = (160usize, 120usize);
        let scene = make_solid(w, h, 120);
        let mut engine = CompositionEngine::new(StyleMode::Documentary);

        let pose_low = ImuPose { pitch_deg: -35.0, roll_deg: 0.0, timestamp_ms: 0 };
        engine.analyze_single(&FrameView::from_tight(&scene, w, h).unwrap(), Some(pose_low)).unwrap();
        let p1 = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert_eq!(p1.pitch_hint_code, 1, "pitch -35 should suggest lowering camera");

        let pose_top = ImuPose { pitch_deg: -50.0, roll_deg: 0.0, timestamp_ms: 0 };
        engine.analyze_single(&FrameView::from_tight(&scene, w, h).unwrap(), Some(pose_top)).unwrap();
        let p2 = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert_eq!(p2.pitch_hint_code, 2, "pitch -50 should suggest 90deg overhead");

        let pose_eye = ImuPose { pitch_deg: -5.0, roll_deg: 0.0, timestamp_ms: 0 };
        engine.analyze_single(&FrameView::from_tight(&scene, w, h).unwrap(), Some(pose_eye)).unwrap();
        let p0 = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert_eq!(p0.pitch_hint_code, 0, "pitch -5 should stay normal");
    }

    #[test]
    fn test_edge_purge_aggressive_tele_crop() {
        let (w, h) = (240usize, 320usize);
        // Clean mid-gray interior surrounded by blown-out busy clutter along all outer 12% edges.
        let mut y_buf = make_solid(w, h, 112);
        for y in 0..h {
            for x in 0..w {
                let in_border = x < 34 || x >= w - 34 || y < 44 || y >= h - 44;
                if in_border {
                    y_buf[y * w + x] = if ((x / 3) + (y / 3)) % 2 == 0 { 250 } else { 20 };
                }
            }
        }
        // Clean compact focal subject inside the quiet center.
        draw_rect(&mut y_buf, w, h, 102, 136, 138, 184, 210);

        let mut engine = CompositionEngine::new(StyleMode::Documentary);
        engine
            .analyze_single(&FrameView::from_tight(&y_buf, w, h).unwrap(), None)
            .unwrap();
        let plan = engine.plan_composition(None, 1.0, 0.6, 5.0, ProposalStyle::RuleOfThirds);
        assert!(
            plan.recommended_zoom >= 1.6,
            "edge-purge should punch into clean center, got {}x (crop_w={})",
            plan.recommended_zoom,
            plan.crop.w
        );
        assert!(plan.edge_purge_active, "expected edge_purge_active=true");
        assert_eq!(plan.to_floats().len(), DIRECTOR_OUTPUT_LEN);
    }
}
