use std::fs;
use std::path::Path;

use crate::types::EngineError;

/// Pure-Rust Adobe/IRIDAS `.cube` 3D LUT with trilinear interpolation.
///
/// Data ordering follows the `.cube` specification: R varies fastest, then G, then B.
#[derive(Debug, Clone, PartialEq)]
pub struct CubeLut {
    pub title: Option<String>,
    pub size: usize,
    pub domain_min: [f32; 3],
    pub domain_max: [f32; 3],
    /// Flattened RGB entries of length `size * size * size`.
    pub data: Vec<[f32; 3]>,
}

impl CubeLut {
    /// Generates an identity 3D LUT of dimension `size x size x size`.
    pub fn identity(size: usize) -> Result<Self, EngineError> {
        if !(2..=65).contains(&size) {
            return Err(EngineError::InvalidLut(format!(
                "LUT_3D_SIZE {} out of supported range [2, 65]",
                size
            )));
        }
        let mut data = Vec::with_capacity(size * size * size);
        let denom = (size - 1) as f32;
        for b in 0..size {
            for g in 0..size {
                for r in 0..size {
                    data.push([r as f32 / denom, g as f32 / denom, b as f32 / denom]);
                }
            }
        }
        Ok(Self {
            title: Some("Identity".to_string()),
            size,
            domain_min: [0.0, 0.0, 0.0],
            domain_max: [1.0, 1.0, 1.0],
            data,
        })
    }

    /// Loads and parses a `.cube` file from disk.
    pub fn from_file(path: impl AsRef<Path>) -> Result<Self, EngineError> {
        let content = fs::read_to_string(path.as_ref())
            .map_err(|e| EngineError::InvalidLut(format!("failed to read file: {}", e)))?;
        Self::parse_str(&content)
    }

    /// Parses an Adobe/IRIDAS `.cube` 3D LUT from text.
    pub fn parse_str(text: &str) -> Result<Self, EngineError> {
        let mut title: Option<String> = None;
        let mut size: Option<usize> = None;
        let mut domain_min = [0.0f32, 0.0, 0.0];
        let mut domain_max = [1.0f32, 1.0, 1.0];
        let mut data: Vec<[f32; 3]> = Vec::new();

        for (line_idx, raw_line) in text.lines().enumerate() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            if let Some(rest) = line.strip_prefix("TITLE") {
                let t = rest.trim().trim_matches('"').to_string();
                title = Some(t);
                continue;
            }
            if line.starts_with("LUT_1D_SIZE") {
                return Err(EngineError::InvalidLut(
                    "1D .cube LUTs are not supported; expected LUT_3D_SIZE".to_string(),
                ));
            }
            if let Some(rest) = line.strip_prefix("LUT_3D_SIZE") {
                let parsed: usize = rest.trim().parse().map_err(|_| {
                    EngineError::InvalidLut(format!(
                        "line {}: invalid LUT_3D_SIZE value '{}'",
                        line_idx + 1,
                        rest.trim()
                    ))
                })?;
                if !(2..=65).contains(&parsed) {
                    return Err(EngineError::InvalidLut(format!(
                        "LUT_3D_SIZE {} out of supported range [2, 65]",
                        parsed
                    )));
                }
                size = Some(parsed);
                data.reserve(parsed * parsed * parsed);
                continue;
            }
            if let Some(rest) = line.strip_prefix("DOMAIN_MIN") {
                domain_min = parse_triplet(rest, line_idx + 1)?;
                continue;
            }
            if let Some(rest) = line.strip_prefix("DOMAIN_MAX") {
                domain_max = parse_triplet(rest, line_idx + 1)?;
                continue;
            }
            // Ignore known optional metadata headers cleanly.
            if line.starts_with("LUT_3D_INPUT_RANGE") || line.starts_with("LUT_IN_") {
                continue;
            }

            let rgb = parse_triplet(line, line_idx + 1)?;
            data.push(rgb);
        }

        let size = size.ok_or_else(|| {
            EngineError::InvalidLut("missing required LUT_3D_SIZE header".to_string())
        })?;
        for c in 0..3 {
            if domain_max[c] <= domain_min[c] {
                return Err(EngineError::InvalidLut(format!(
                    "DOMAIN_MAX[{}] ({}) must exceed DOMAIN_MIN[{}] ({})",
                    c, domain_max[c], c, domain_min[c]
                )));
            }
        }
        let expected = size * size * size;
        if data.len() != expected {
            return Err(EngineError::InvalidLut(format!(
                "expected {} RGB entries for {}^3 LUT, found {}",
                expected,
                size,
                data.len()
            )));
        }

        Ok(Self {
            title,
            size,
            domain_min,
            domain_max,
            data,
        })
    }

    /// Applies the 3D LUT to a normalized `[r, g, b]` color using trilinear interpolation.
    #[inline]
    pub fn apply_rgb_f32(&self, r: f32, g: f32, b: f32) -> [f32; 3] {
        let nr = ((r - self.domain_min[0]) / (self.domain_max[0] - self.domain_min[0]))
            .clamp(0.0, 1.0);
        let ng = ((g - self.domain_min[1]) / (self.domain_max[1] - self.domain_min[1]))
            .clamp(0.0, 1.0);
        let nb = ((b - self.domain_min[2]) / (self.domain_max[2] - self.domain_min[2]))
            .clamp(0.0, 1.0);

        let max_idx = (self.size - 1) as f32;
        let fr_pos = nr * max_idx;
        let fg_pos = ng * max_idx;
        let fb_pos = nb * max_idx;

        let r0 = fr_pos.floor() as usize;
        let g0 = fg_pos.floor() as usize;
        let b0 = fb_pos.floor() as usize;
        let r1 = (r0 + 1).min(self.size - 1);
        let g1 = (g0 + 1).min(self.size - 1);
        let b1 = (b0 + 1).min(self.size - 1);

        let tr = fr_pos - r0 as f32;
        let tg = fg_pos - g0 as f32;
        let tb = fb_pos - b0 as f32;

        let c000 = self.sample(r0, g0, b0);
        let c100 = self.sample(r1, g0, b0);
        let c010 = self.sample(r0, g1, b0);
        let c110 = self.sample(r1, g1, b0);
        let c001 = self.sample(r0, g0, b1);
        let c101 = self.sample(r1, g0, b1);
        let c011 = self.sample(r0, g1, b1);
        let c111 = self.sample(r1, g1, b1);

        let mut out = [0.0f32; 3];
        for ch in 0..3 {
            let c00 = lerp(c000[ch], c100[ch], tr);
            let c10 = lerp(c010[ch], c110[ch], tr);
            let c01 = lerp(c001[ch], c101[ch], tr);
            let c11 = lerp(c011[ch], c111[ch], tr);

            let c0 = lerp(c00, c10, tg);
            let c1 = lerp(c01, c11, tg);

            out[ch] = lerp(c0, c1, tb).clamp(0.0, 1.0);
        }
        out
    }

    /// Applies the 3D LUT to an 8-bit sRGB triplet.
    #[inline]
    pub fn apply_rgb_u8(&self, rgb: [u8; 3]) -> [u8; 3] {
        let out = self.apply_rgb_f32(
            rgb[0] as f32 / 255.0,
            rgb[1] as f32 / 255.0,
            rgb[2] as f32 / 255.0,
        );
        [
            (out[0] * 255.0 + 0.5).clamp(0.0, 255.0) as u8,
            (out[1] * 255.0 + 0.5).clamp(0.0, 255.0) as u8,
            (out[2] * 255.0 + 0.5).clamp(0.0, 255.0) as u8,
        ]
    }

    /// Constructs a `CubeLut` from flattened `[r0, g0, b0, ...]` RGB floats (Adobe `.cube` order).
    pub fn from_raw_rgb(size: usize, rgb_flat: &[f32]) -> Result<Self, EngineError> {
        if !(2..=65).contains(&size) {
            return Err(EngineError::InvalidLut(format!(
                "LUT_3D_SIZE {} out of supported range [2, 65]",
                size
            )));
        }
        let expected_entries = size * size * size;
        let expected_floats = expected_entries * 3;
        if rgb_flat.len() != expected_floats {
            return Err(EngineError::InvalidLut(format!(
                "expected {} RGB floats for {}^3 LUT, got {}",
                expected_floats,
                size,
                rgb_flat.len()
            )));
        }
        let mut data = Vec::with_capacity(expected_entries);
        for chunk in rgb_flat.chunks_exact(3) {
            data.push([chunk[0], chunk[1], chunk[2]]);
        }
        Ok(Self {
            title: None,
            size,
            domain_min: [0.0, 0.0, 0.0],
            domain_max: [1.0, 1.0, 1.0],
            data,
        })
    }

    /// Applies the 3D LUT to a normalized `[r, g, b]` color using Sakamoto tetrahedral interpolation
    /// (4 corner fetches instead of 8; smoother skin tones and faster CPU baking).
    #[inline]
    pub fn apply_rgb_tetrahedral_f32(&self, r: f32, g: f32, b: f32) -> [f32; 3] {
        let nr = ((r - self.domain_min[0]) / (self.domain_max[0] - self.domain_min[0]))
            .clamp(0.0, 1.0);
        let ng = ((g - self.domain_min[1]) / (self.domain_max[1] - self.domain_min[1]))
            .clamp(0.0, 1.0);
        let nb = ((b - self.domain_min[2]) / (self.domain_max[2] - self.domain_min[2]))
            .clamp(0.0, 1.0);

        let max_idx = (self.size - 1) as f32;
        let pr = nr * max_idx;
        let pg = ng * max_idx;
        let pb = nb * max_idx;

        let r0 = pr.floor() as usize;
        let g0 = pg.floor() as usize;
        let b0 = pb.floor() as usize;
        let r1 = (r0 + 1).min(self.size - 1);
        let g1 = (g0 + 1).min(self.size - 1);
        let b1 = (b0 + 1).min(self.size - 1);

        let fr = pr - r0 as f32;
        let fg = pg - g0 as f32;
        let fb = pb - b0 as f32;

        let c000 = self.sample(r0, g0, b0);
        let c111 = self.sample(r1, g1, b1);

        let (c_a, c_b, wa, wb, wc) = if fr >= fg {
            if fg >= fb {
                (self.sample(r1, g0, b0), self.sample(r1, g1, b0), fr, fg, fb)
            } else if fr >= fb {
                (self.sample(r1, g0, b0), self.sample(r1, g0, b1), fr, fb, fg)
            } else {
                (self.sample(r0, g0, b1), self.sample(r1, g0, b1), fb, fr, fg)
            }
        } else if fg >= fb {
            if fr >= fb {
                (self.sample(r0, g1, b0), self.sample(r1, g1, b0), fg, fr, fb)
            } else {
                (self.sample(r0, g1, b0), self.sample(r0, g1, b1), fg, fb, fr)
            }
        } else {
            (self.sample(r0, g0, b1), self.sample(r0, g1, b1), fb, fg, fr)
        };

        let mut out = [0.0f32; 3];
        for ch in 0..3 {
            let v = c000[ch]
                + wa * (c_a[ch] - c000[ch])
                + wb * (c_b[ch] - c_a[ch])
                + wc * (c111[ch] - c_b[ch]);
            out[ch] = v.clamp(0.0, 1.0);
        }
        out
    }

    /// Applies the 3D LUT in place to an RGBA8888 buffer using tetrahedral interpolation,
    /// blending with the original RGB by `intensity` (`0.0..=1.0`) and preserving alpha.
    pub fn apply_rgba_buffer_tetrahedral_in_place(&self, buf: &mut [u8], intensity: f32) {
        let mix = intensity.clamp(0.0, 1.0);
        if mix <= 1e-5 {
            return;
        }
        let inv = 1.0 - mix;
        let scale = 1.0 / 255.0;
        for px in buf.chunks_exact_mut(4) {
            let r = px[0] as f32 * scale;
            let g = px[1] as f32 * scale;
            let b = px[2] as f32 * scale;
            let graded = self.apply_rgb_tetrahedral_f32(r, g, b);
            px[0] = ((r * inv + graded[0] * mix) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
            px[1] = ((g * inv + graded[1] * mix) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
            px[2] = ((b * inv + graded[2] * mix) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
            // px[3] (Alpha) is preserved untouched.
        }
    }

    /// Transforms a tightly packed RGB8 slice (`[R, G, B, R, G, B, ...]`) in place.
    pub fn apply_rgb_buffer_in_place(&self, buf: &mut [u8]) {
        for px in buf.chunks_exact_mut(3) {
            let out = self.apply_rgb_u8([px[0], px[1], px[2]]);
            px[0] = out[0];
            px[1] = out[1];
            px[2] = out[2];
        }
    }

    #[inline]
    fn sample(&self, r: usize, g: usize, b: usize) -> [f32; 3] {
        self.data[(b * self.size + g) * self.size + r]
    }
}

#[inline]
fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

fn parse_triplet(s: &str, line_num: usize) -> Result<[f32; 3], EngineError> {
    let mut parts = s.split_whitespace();
    let mut out = [0.0f32; 3];
    for (i, slot) in out.iter_mut().enumerate() {
        let token = parts.next().ok_or_else(|| {
            EngineError::InvalidLut(format!(
                "line {}: expected 3 floats, missing component {}",
                line_num,
                i + 1
            ))
        })?;
        *slot = token.parse::<f32>().map_err(|_| {
            EngineError::InvalidLut(format!(
                "line {}: invalid float '{}'",
                line_num, token
            ))
        })?;
    }
    if parts.next().is_some() {
        return Err(EngineError::InvalidLut(format!(
            "line {}: unexpected extra tokens after RGB triplet",
            line_num
        )));
    }
    Ok(out)
}
