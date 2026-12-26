use comp_core::StyleMode;

use crate::bitmap::RgbBuf;

/// A generated demo photography test scene.
pub struct DemoScene {
    pub slug: &'static str,
    pub title_zh: &'static str,
    pub default_style: StyleMode,
    pub image: RgbBuf,
}

/// Generates 3 realistic synthetic 640x480 photography test scenes:
/// 1) Minimalist gallery wall with ceramic vase + blown right-edge glare hotspot
/// 2) Moody cafe interior with a golden window Light Pocket
/// 3) Modernist concrete architecture rotated +6.5 degrees clockwise
pub fn generate_demo_scenes() -> Vec<DemoScene> {
    vec![
        DemoScene {
            slug: "01_minimal_edge_glare",
            title_zh: "极简留白 + 右侧边缘亮斑干扰场景",
            default_style: StyleMode::Minimal,
            image: build_minimal_edge_glare(640, 480),
        },
        DemoScene {
            slug: "02_window_light_pocket",
            title_zh: "窗光暗调 + 光影口袋场景",
            default_style: StyleMode::Documentary,
            image: build_window_light_pocket(640, 480),
        },
        DemoScene {
            slug: "03_tilted_architecture",
            title_zh: "倾斜建筑几何线条场景 (+6.5°)",
            default_style: StyleMode::Architecture,
            image: build_tilted_architecture(640, 480, 6.5),
        },
    ]
}

fn build_minimal_edge_glare(w: usize, h: usize) -> RgbBuf {
    let mut img = RgbBuf::new(w, h, [0, 0, 0]);
    for y in 0..h {
        let ny = y as f32 / h as f32;
        for x in 0..w {
            let nx = x as f32 / w as f32;
            let grain = hash_noise(x, y) * 3.0 - 1.5;

            // Soft gallery plaster wall (warm neutral off-white, luma ~190-204)
            let mut r = 204.0 - ny * 18.0 - (nx - 0.5).abs() * 14.0 + grain;
            let mut g = 199.0 - ny * 18.0 - (nx - 0.5).abs() * 12.0 + grain;
            let mut b = 189.0 - ny * 16.0 - (nx - 0.5).abs() * 10.0 + grain;

            // Quiet oak plinth surface below y = 0.72
            if ny > 0.72 {
                let ty = (ny - 0.72) / 0.28;
                r = 178.0 - ty * 20.0 + grain;
                g = 166.0 - ty * 18.0 + grain;
                b = 148.0 - ty * 16.0 + grain;
            }

            // Sculpted dark matte ceramic vase near (0.37, 0.58)
            let vx = (nx - 0.37) / 0.055;
            let vy = (ny - 0.56) / 0.17;
            if vy >= -1.0 && vy <= 1.0 {
                // Vase silhouette profile (narrow neck, round belly, flat base)
                let profile = if vy < -0.58 {
                    0.34 + (vy + 1.0) * 0.25
                } else {
                    let t = (vy + 0.58) / 1.58;
                    0.50 + 0.52 * (t * std::f32::consts::PI).sin().max(0.0).powf(0.85)
                };
                if vx.abs() <= profile {
                    let shade = (1.0 - (vx / profile + 0.28).clamp(-1.0, 1.0) * 0.55).clamp(0.25, 1.0);
                    r = 42.0 * shade + 12.0;
                    g = 46.0 * shade + 14.0;
                    b = 50.0 * shade + 16.0;
                }
            }

            // Soft dried botanical stem rising from vase neck
            let stem_y = ny - 0.24;
            if stem_y >= 0.0 && ny <= 0.41 {
                let stem_x = 0.37 + (stem_y * 7.5).sin() * 0.012 - (0.41 - ny) * 0.09;
                if (nx - stem_x).abs() < 0.0028 {
                    r = 68.0;
                    g = 62.0;
                    b = 52.0;
                }
            }

            // Ground shadow on plinth
            let sx = (nx - 0.41) / 0.08;
            let sy = (ny - 0.745) / 0.025;
            let sd = sx * sx + sy * sy;
            if ny >= 0.72 && sd < 1.0 {
                let f = (1.0 - sd) * 0.36;
                r *= 1.0 - f;
                g *= 1.0 - f;
                b *= 1.0 - f;
            }

            // Blown-out distracting lamp / window glare inside right 10% border!
            let gx = (nx - 0.968) / 0.055;
            let gy = (ny - 0.34) / 0.16;
            let gd = gx * gx + gy * gy;
            if gd < 1.8 {
                let glow = (1.0 - gd / 1.8).powf(1.3);
                r += (255.0 - r) * glow;
                g += (253.0 - g) * glow;
                b += (245.0 - b) * glow;
            }

            img.set(x, y, [clamp_u8(r), clamp_u8(g), clamp_u8(b)]);
        }
    }
    img
}

fn build_window_light_pocket(w: usize, h: usize) -> RgbBuf {
    let mut img = RgbBuf::new(w, h, [0, 0, 0]);
    for y in 0..h {
        let ny = y as f32 / h as f32;
        for x in 0..w {
            let nx = x as f32 / w as f32;
            let grain = hash_noise(x, y) * 3.5 - 1.75;

            // Moody dark espresso cafe wall + walnut table surface
            let (mut r, mut g, mut b) = if ny < 0.68 {
                let v = 1.0 - ny * 0.35;
                (34.0 * v + grain, 31.0 * v + grain, 29.0 * v + grain)
            } else {
                let wood_band = ((nx * 24.0 + ny * 9.0).sin() * 4.0) + grain;
                (44.0 + wood_band, 33.0 + wood_band * 0.8, 25.0 + wood_band * 0.6)
            };

            // Warm diagonal window Light Pocket hitting upper-left-center interior
            let p_cx = nx - 0.36;
            let p_cy = ny - 0.42;
            // Sheared window rectangle shape
            let ux = p_cx - p_cy * 0.32;
            let uy = p_cy;
            let dx = (ux.abs() - 0.12).max(0.0);
            let dy = (uy.abs() - 0.16).max(0.0);
            let dist = (dx * dx + dy * dy).sqrt();
            let pocket = (1.0 - (dist / 0.048)).clamp(0.0, 1.0);
            let pocket_soft = pocket * pocket * (3.0 - 2.0 * pocket);

            if pocket_soft > 0.0 {
                // Soft window mullion cross shadow inside the golden patch
                let mullion = if (ux.abs() < 0.008) || (uy.abs() < 0.010) {
                    0.35
                } else {
                    1.0
                };
                let intensity = pocket_soft * mullion;
                r += intensity * 195.0;
                g += intensity * 168.0;
                b += intensity * 128.0;
            }

            // Subtle coffee cup silhouette sitting on the walnut table right of the light pool
            let cx = (nx - 0.62) / 0.042;
            let cy = (ny - 0.68) / 0.068;
            if cy >= -0.5 && cy <= 0.75 && cx.abs() <= 0.92 {
                let rim = (1.0 - (cx + 0.35).abs().min(1.0)) * 0.45;
                r = 56.0 + rim * 90.0;
                g = 52.0 + rim * 82.0;
                b = 48.0 + rim * 70.0;
            }

            // Delicate atmospheric vignette
            let vig = 1.0 - ((nx - 0.5).powi(2) + (ny - 0.5).powi(2)) * 0.55;
            r *= vig.clamp(0.6, 1.0);
            g *= vig.clamp(0.6, 1.0);
            b *= vig.clamp(0.6, 1.0);

            img.set(x, y, [clamp_u8(r), clamp_u8(g), clamp_u8(b)]);
        }
    }
    img
}

fn build_tilted_architecture(w: usize, h: usize, tilt_deg: f32) -> RgbBuf {
    let mut img = RgbBuf::new(w, h, [0, 0, 0]);
    let rad = tilt_deg.to_radians();
    let cos_a = rad.cos();
    let sin_a = rad.sin();
    let cx = w as f32 * 0.5;
    let cy = h as f32 * 0.5;

    for y in 0..h {
        for x in 0..w {
            let dx = x as f32 - cx;
            let dy = y as f32 - cy;
            // Inverse rotate so world horizontals tilt clockwise by +tilt_deg
            let ux = dx * cos_a + dy * sin_a;
            let uy = -dx * sin_a + dy * cos_a;
            let grain = hash_noise(x, y) * 3.0 - 1.5;

            // Twilight blue-slate sky backdrop
            let sky_t = ((uy + h as f32 * 0.5) / h as f32).clamp(0.0, 1.0);
            let mut r = 74.0 + sky_t * 62.0 + grain;
            let mut g = 102.0 + sky_t * 58.0 + grain;
            let mut b = 148.0 + sky_t * 36.0 + grain;

            // Modernist concrete facade slab
            if ux.abs() <= 215.0 && uy >= -155.0 && uy <= 220.0 {
                r = 212.0 - (uy + 155.0) * 0.12 + grain;
                g = 207.0 - (uy + 155.0) * 0.12 + grain;
                b = 198.0 - (uy + 155.0) * 0.11 + grain;

                // Architectural cornice band
                if uy >= -155.0 && uy <= -135.0 {
                    r *= 0.82;
                    g *= 0.82;
                    b *= 0.83;
                }

                // Crisp repeating grid of recessed dark glass windows
                let gx = ux + 215.0;
                let gy = uy + 115.0;
                if gy >= 0.0 && gy <= 270.0 && gx >= 22.0 && gx <= 408.0 {
                    let cell_x = (gx - 22.0) % 64.0;
                    let cell_y = gy % 56.0;
                    if cell_x < 46.0 && cell_y < 38.0 {
                        // Subtle warm interior reflection gradient in lower pane
                        let wt = cell_y / 38.0;
                        let warm = if ((gx - 22.0) as i32 / 64 + gy as i32 / 56) % 4 == 0 {
                            38.0
                        } else {
                            0.0
                        };
                        r = 36.0 + wt * 24.0 + warm * 1.1;
                        g = 48.0 + wt * 26.0 + warm * 0.8;
                        b = 66.0 + wt * 28.0 + warm * 0.3;
                        // Thin inner window sill highlight
                        if cell_y >= 34.0 {
                            r = 165.0;
                            g = 162.0;
                            b = 156.0;
                        }
                    }
                }

                // Subtle vertical precast concrete seam
                if ((ux + 215.0) % 128.0).abs() < 1.8 {
                    r *= 0.86;
                    g *= 0.86;
                    b *= 0.86;
                }
            }

            img.set(x, y, [clamp_u8(r), clamp_u8(g), clamp_u8(b)]);
        }
    }
    img
}

#[inline]
fn hash_noise(x: usize, y: usize) -> f32 {
    let mut n = (x as u32).wrapping_mul(374761393).wrapping_add((y as u32).wrapping_mul(668265263));
    n = (n ^ (n >> 13)).wrapping_mul(1274126177);
    ((n ^ (n >> 16)) & 0xFF) as f32 / 255.0
}

#[inline]
fn clamp_u8(v: f32) -> u8 {
    v.round().clamp(0.0, 255.0) as u8
}
