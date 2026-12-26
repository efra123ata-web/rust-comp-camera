//! On-device 8-dimensional interpretable aesthetic taste learning module.
//!
//! Learns gentle, bounded user preference weights from shutter captures (`+1.0` on
//! the final viewport framing) and skipped AI suggestions (`-0.55` on the rejected crop).

/// Number of interpretable aesthetic preference dimensions.
pub const TASTE_DIM: usize = 8;

/// Indices into the 8-dimensional feature / weight vector.
pub const FEAT_SUBJECT_SCALE: usize = 0;
pub const FEAT_NEGATIVE_SPACE: usize = 1;
pub const FEAT_EDGE_CLEANLINESS: usize = 2;
pub const FEAT_SHADOW_DRAMA: usize = 3;
pub const FEAT_OFF_CENTER_TENSION: usize = 4;
pub const FEAT_SYMMETRY: usize = 5;
pub const FEAT_TELE_ZOOM_PREF: usize = 6;
pub const FEAT_FOREGROUND_OCCLUSION: usize = 7;

/// User's persistent on-device aesthetic preference vector.
#[derive(Debug, Clone, PartialEq)]
pub struct TasteProfile {
    /// Bounded weights in `[-1.0, 1.0]`; all zeros at cold start.
    pub weights: [f32; TASTE_DIM],
    /// Total number of recorded positive/negative feedback samples.
    pub sample_count: u32,
}

impl Default for TasteProfile {
    fn default() -> Self {
        Self {
            weights: [0.0f32; TASTE_DIM],
            sample_count: 0,
        }
    }
}

impl TasteProfile {
    /// Confidence ramps linearly from `0.0` at cold start to `1.0` at 20 samples.
    #[inline]
    pub fn confidence(&self) -> f32 {
        (self.sample_count as f32 / 20.0).min(1.0)
    }

    /// Controlled aesthetic score offset blended into `director` candidate scoring.
    #[inline]
    pub fn score_bias(&self, features: &[f32; TASTE_DIM]) -> f32 {
        if self.sample_count == 0 {
            return 0.0;
        }
        let mut dot = 0.0f32;
        for i in 0..TASTE_DIM {
            dot += features[i] * self.weights[i];
        }
        self.confidence() * 14.0 * dot
    }

    /// Online decayed gradient update keeping all weights safely clamped in `[-1.0, 1.0]`.
    pub fn record_feedback(&mut self, features: &[f32; TASTE_DIM], signal: f32) {
        if !signal.is_finite() || signal.abs() < 1e-4 {
            return;
        }
        let sig = signal.clamp(-1.0, 1.0);
        let lr = 0.16 / (1.0 + self.sample_count as f32 * 0.04);
        for i in 0..TASTE_DIM {
            let f = features[i].clamp(-1.0, 1.0);
            self.weights[i] = (self.weights[i] + lr * sig * f).clamp(-1.0, 1.0);
        }
        self.sample_count = self.sample_count.saturating_add(1);
    }

    /// Restores a previously persisted profile from Android SharedPreferences.
    pub fn set_state(&mut self, weights: &[f32], sample_count: u32) {
        let count = weights.len().min(TASTE_DIM);
        for i in 0..count {
            let v = weights[i];
            self.weights[i] = if v.is_finite() { v.clamp(-1.0, 1.0) } else { 0.0 };
        }
        self.sample_count = sample_count;
    }

    /// Clears learned aesthetic memory back to neutral cold start.
    pub fn reset(&mut self) {
        self.weights = [0.0f32; TASTE_DIM];
        self.sample_count = 0;
    }
}

/// Maps raw normalized framing cues into an interpretable `[-1.0, 1.0]` 8D vector.
#[allow(clippy::too_many_arguments)]
pub fn build_taste_features(
    subj_w_in_crop: f32,
    neg_space_ratio: f32,
    border_clean: f32,
    shadow_drama: f32,
    dist_from_center: f32,
    symmetry: f32,
    zoom_ratio: f32,
    occlusion_strength: f32,
) -> [f32; TASTE_DIM] {
    [
        // [0] subject_scale: 0.12 -> -1, 0.52 -> +1
        ((subj_w_in_crop - 0.30) / 0.22).clamp(-1.0, 1.0),
        // [1] negative_space: 0.2 -> -1, 0.9 -> +1
        (neg_space_ratio * 2.0 - 1.0).clamp(-1.0, 1.0),
        // [2] edge_cleanliness: 0 -> -1, 1 -> +1
        (border_clean * 2.0 - 1.0).clamp(-1.0, 1.0),
        // [3] shadow_drama: 0 -> -1, 1 -> +1
        (shadow_drama * 2.0 - 1.0).clamp(-1.0, 1.0),
        // [4] off_center_tension: centered (0) -> -1, thirds/corner (0.30+) -> +1
        ((dist_from_center - 0.16) / 0.18).clamp(-1.0, 1.0),
        // [5] symmetry: 0 -> -1, 1 -> +1
        (symmetry * 2.0 - 1.0).clamp(-1.0, 1.0),
        // [6] tele_zoom_pref: 1.0x -> -0.6, 3.0x+ -> +1
        ((zoom_ratio - 1.65) / 1.4).clamp(-1.0, 1.0),
        // [7] foreground_occlusion: 0 -> -1, 1 -> +1
        (occlusion_strength * 2.0 - 1.0).clamp(-1.0, 1.0),
    ]
}
