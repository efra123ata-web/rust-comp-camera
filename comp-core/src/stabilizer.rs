use crate::types::{CompositionReport, HintCode, HudState};

/// Scalar 1D Kalman filter for smoothing jittery viewfinder metrics.
#[derive(Debug, Clone, Copy)]
pub struct Kalman1D {
    pub q: f32,
    pub r: f32,
    pub x: f32,
    pub p: f32,
    initialized: bool,
}

impl Kalman1D {
    pub fn new(q: f32, r: f32) -> Self {
        Self {
            q: q.max(1e-6),
            r: r.max(1e-6),
            x: 0.0,
            p: 1.0,
            initialized: false,
        }
    }

    pub fn update(&mut self, measurement: f32) -> f32 {
        if !self.initialized {
            self.x = measurement;
            self.p = self.r;
            self.initialized = true;
            return self.x;
        }
        // Predict
        self.p += self.q;
        // Update
        let k = self.p / (self.p + self.r);
        self.x += k * (measurement - self.x);
        self.p *= 1.0 - k;
        self.x
    }

    pub fn reset(&mut self) {
        self.x = 0.0;
        self.p = 1.0;
        self.initialized = false;
    }

    pub fn value(&self) -> f32 {
        self.x
    }
}

/// Tuning parameters for temporal smoothing and hysteresis latching.
#[derive(Debug, Clone, Copy)]
pub struct StabilizerConfig {
    /// Consecutive frames a new candidate hint must persist before switching.
    pub enter_frames: u32,
    /// Consecutive balanced frames required before entering `HudState::Balanced`.
    pub balanced_enter_frames: u32,
    /// Consecutive unbalanced frames required before leaving `HudState::Balanced`.
    pub balanced_exit_frames: u32,
    /// Score threshold required to enter `Balanced`.
    pub balanced_score_enter: f32,
    /// Score threshold below which `Balanced` exits back to `Guiding`.
    pub balanced_score_exit: f32,
    /// Opacity ramp-up speed per frame when guiding.
    pub fade_in_rate: f32,
    /// Opacity fade-out speed per frame when balanced.
    pub fade_out_rate: f32,
}

impl Default for StabilizerConfig {
    fn default() -> Self {
        Self {
            enter_frames: 4,
            balanced_enter_frames: 5,
            balanced_exit_frames: 3,
            balanced_score_enter: 78.0,
            balanced_score_exit: 68.0,
            fade_in_rate: 0.28,
            fade_out_rate: 0.16,
        }
    }
}

/// Stateful temporal stabilizer combining Kalman filters with a hysteresis latch.
///
/// Prevents noisy per-frame HUD flickering during handheld live preview and
/// gracefully fades HUD opacity toward `0.0` once framing stays balanced.
#[derive(Debug, Clone)]
pub struct HintStabilizer {
    config: StabilizerConfig,
    has_seen_frame: bool,
    kf_score: Kalman1D,
    kf_roll: Kalman1D,
    kf_cx: Kalman1D,
    kf_cy: Kalman1D,
    kf_nx: Kalman1D,
    kf_ny: Kalman1D,
    kf_neg_space: Kalman1D,
    kf_edge: [Kalman1D; 4],

    hud_state: HudState,
    hud_opacity: f32,
    active_hint: HintCode,
    candidate_hint: HintCode,
    candidate_streak: u32,
    balanced_streak: u32,
    unbalanced_streak: u32,
}

impl Default for HintStabilizer {
    fn default() -> Self {
        Self::new(StabilizerConfig::default())
    }
}

impl HintStabilizer {
    pub fn new(config: StabilizerConfig) -> Self {
        Self {
            config,
            has_seen_frame: false,
            kf_score: Kalman1D::new(0.18, 2.6),
            kf_roll: Kalman1D::new(0.08, 0.9),
            kf_cx: Kalman1D::new(0.008, 0.045),
            kf_cy: Kalman1D::new(0.008, 0.045),
            kf_nx: Kalman1D::new(0.015, 0.08),
            kf_ny: Kalman1D::new(0.015, 0.08),
            kf_neg_space: Kalman1D::new(0.005, 0.03),
            kf_edge: [
                Kalman1D::new(0.02, 0.12),
                Kalman1D::new(0.02, 0.12),
                Kalman1D::new(0.02, 0.12),
                Kalman1D::new(0.02, 0.12),
            ],
            hud_state: HudState::Idle,
            hud_opacity: 0.0,
            active_hint: HintCode::None,
            candidate_hint: HintCode::None,
            candidate_streak: 0,
            balanced_streak: 0,
            unbalanced_streak: 0,
        }
    }

    pub fn reset(&mut self) {
        self.has_seen_frame = false;
        self.kf_score.reset();
        self.kf_roll.reset();
        self.kf_cx.reset();
        self.kf_cy.reset();
        self.kf_nx.reset();
        self.kf_ny.reset();
        self.kf_neg_space.reset();
        for kf in &mut self.kf_edge {
            kf.reset();
        }
        self.hud_state = HudState::Idle;
        self.hud_opacity = 0.0;
        self.active_hint = HintCode::None;
        self.candidate_hint = HintCode::None;
        self.candidate_streak = 0;
        self.balanced_streak = 0;
        self.unbalanced_streak = 0;
    }

    /// Resets hint hysteresis streaks (e.g. when user switches `StyleMode`).
    pub fn reset_hint_latch(&mut self) {
        self.candidate_hint = HintCode::None;
        self.candidate_streak = 0;
        self.balanced_streak = 0;
        self.unbalanced_streak = 0;
    }

    /// Filters continuous measurements and latches HUD state/hint across frames.
    pub fn update(&mut self, report: &mut CompositionReport, raw_hint: HintCode, level_tol: f32) {
        // Smooth continuous metrics via 1D Kalman filters.
        report.score = self.kf_score.update(report.score).clamp(0.0, 100.0);
        report.geometry.fused_roll_deg = self.kf_roll.update(report.geometry.fused_roll_deg);
        report.geometry.is_level = report.geometry.fused_roll_deg.abs() <= level_tol;
        report.balance.centroid_x = self.kf_cx.update(report.balance.centroid_x).clamp(0.0, 1.0);
        report.balance.centroid_y = self.kf_cy.update(report.balance.centroid_y).clamp(0.0, 1.0);
        report.balance.nudge_x = self.kf_nx.update(report.balance.nudge_x).clamp(-1.0, 1.0);
        report.balance.nudge_y = self.kf_ny.update(report.balance.nudge_y).clamp(-1.0, 1.0);
        report.balance.negative_space_ratio = self
            .kf_neg_space
            .update(report.balance.negative_space_ratio)
            .clamp(0.0, 1.0);

        let mut seen = [false; 4];
        for alert in &mut report.luminance.edge_alerts {
            let idx = alert.side.index();
            seen[idx] = true;
            alert.severity = self.kf_edge[idx].update(alert.severity).clamp(0.0, 1.0);
        }
        for (idx, was_seen) in seen.iter().enumerate() {
            if !was_seen {
                self.kf_edge[idx].update(0.0);
            }
        }

        let max_edge_sev = report
            .luminance
            .edge_alerts
            .iter()
            .map(|a| a.severity)
            .fold(0.0f32, f32::max);

        // First frame immediately locks to raw reading so single-shot evaluation feels instant.
        if !self.has_seen_frame {
            self.has_seen_frame = true;
            self.active_hint = raw_hint;
            self.candidate_hint = raw_hint;
            self.candidate_streak = 1;
            let is_balanced_now = report.score >= self.config.balanced_score_enter
                && report.geometry.is_level
                && max_edge_sev < 0.40
                && raw_hint == HintCode::SteadyBalanced;
            if is_balanced_now {
                self.hud_state = HudState::Balanced;
                self.hud_opacity = 0.65;
            } else {
                self.hud_state = HudState::Guiding;
                self.hud_opacity = 1.0;
            }
            report.hud_state = self.hud_state;
            report.hud_opacity = self.hud_opacity;
            report.primary_hint = self.active_hint;
            return;
        }

        // Hysteresis for Balanced <-> Guiding transitions.
        let meets_enter_balanced = report.score >= self.config.balanced_score_enter
            && report.geometry.is_level
            && max_edge_sev < 0.40;
        let triggers_exit_balanced = report.score < self.config.balanced_score_exit
            || !report.geometry.is_level
            || max_edge_sev >= 0.48;

        match self.hud_state {
            HudState::Idle | HudState::Guiding => {
                if meets_enter_balanced {
                    self.balanced_streak += 1;
                    if self.balanced_streak >= self.config.balanced_enter_frames {
                        self.hud_state = HudState::Balanced;
                        self.unbalanced_streak = 0;
                        self.active_hint = HintCode::SteadyBalanced;
                    } else {
                        self.hud_state = HudState::Guiding;
                    }
                } else {
                    self.balanced_streak = 0;
                    self.hud_state = HudState::Guiding;
                }
            }
            HudState::Balanced => {
                if triggers_exit_balanced {
                    self.unbalanced_streak += 1;
                    if self.unbalanced_streak >= self.config.balanced_exit_frames {
                        self.hud_state = HudState::Guiding;
                        self.balanced_streak = 0;
                    }
                } else {
                    self.unbalanced_streak = 0;
                }
            }
        }

        // Hysteresis latch for primary discrete hint.
        if self.hud_state == HudState::Balanced {
            self.active_hint = HintCode::SteadyBalanced;
            self.candidate_hint = HintCode::SteadyBalanced;
            self.candidate_streak = 0;
            self.hud_opacity = (self.hud_opacity - self.config.fade_out_rate).max(0.0);
        } else {
            self.hud_opacity = (self.hud_opacity + self.config.fade_in_rate).min(1.0);
            if raw_hint == self.active_hint {
                self.candidate_hint = raw_hint;
                self.candidate_streak = 0;
            } else if raw_hint == self.candidate_hint {
                self.candidate_streak += 1;
                if self.candidate_streak >= self.config.enter_frames {
                    self.active_hint = raw_hint;
                    self.candidate_streak = 0;
                }
            } else {
                self.candidate_hint = raw_hint;
                self.candidate_streak = 1;
            }
        }

        report.hud_state = self.hud_state;
        report.hud_opacity = self.hud_opacity;
        report.primary_hint = self.active_hint;
    }
}
