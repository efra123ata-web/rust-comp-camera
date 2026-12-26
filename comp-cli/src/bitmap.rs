use std::fs;
use std::path::Path;

/// Tightly packed 24-bit RGB image buffer (`width * height * 3` bytes).
#[derive(Debug, Clone)]
pub struct RgbBuf {
    pub width: usize,
    pub height: usize,
    pub data: Vec<u8>,
}

impl RgbBuf {
    pub fn new(width: usize, height: usize, fill: [u8; 3]) -> Self {
        let mut data = Vec::with_capacity(width * height * 3);
        for _ in 0..(width * height) {
            data.extend_from_slice(&fill);
        }
        Self {
            width,
            height,
            data,
        }
    }

    #[inline]
    pub fn get(&self, x: usize, y: usize) -> [u8; 3] {
        let off = (y * self.width + x) * 3;
        [self.data[off], self.data[off + 1], self.data[off + 2]]
    }

    #[inline]
    pub fn set(&mut self, x: usize, y: usize, rgb: [u8; 3]) {
        if x < self.width && y < self.height {
            let off = (y * self.width + x) * 3;
            self.data[off] = rgb[0];
            self.data[off + 1] = rgb[1];
            self.data[off + 2] = rgb[2];
        }
    }

    /// Converts packed RGB8 to a BT.601 Y-luminance plane, downsampling aspect-preservingly
    /// so the longer side is at most `max_dim` (e.g., 640x480 -> 320x240).
    pub fn to_y_plane(&self, max_dim: usize) -> (Vec<u8>, usize, usize) {
        let src_max = self.width.max(self.height);
        if src_max <= max_dim || max_dim == 0 {
            let mut y_buf = Vec::with_capacity(self.width * self.height);
            for px in self.data.chunks_exact(3) {
                y_buf.push(rgb_to_y(px[0], px[1], px[2]));
            }
            return (y_buf, self.width, self.height);
        }
        let scale = max_dim as f32 / src_max as f32;
        let dst_w = ((self.width as f32 * scale).round() as usize).max(4);
        let dst_h = ((self.height as f32 * scale).round() as usize).max(4);
        let mut y_buf = vec![0u8; dst_w * dst_h];

        // Box-area average downsampling avoids aliasing on fine lines & textures.
        for dy in 0..dst_h {
            let sy0 = dy * self.height / dst_h;
            let sy1 = (((dy + 1) * self.height) / dst_h).max(sy0 + 1).min(self.height);
            for dx in 0..dst_w {
                let sx0 = dx * self.width / dst_w;
                let sx1 = (((dx + 1) * self.width) / dst_w).max(sx0 + 1).min(self.width);
                let mut sum = 0u32;
                let mut count = 0u32;
                for sy in sy0..sy1 {
                    let row = sy * self.width * 3;
                    for sx in sx0..sx1 {
                        let off = row + sx * 3;
                        sum += rgb_to_y(self.data[off], self.data[off + 1], self.data[off + 2]) as u32;
                        count += 1;
                    }
                }
                y_buf[dy * dst_w + dx] = (sum / count.max(1)) as u8;
            }
        }

        (y_buf, dst_w, dst_h)
    }
}

#[inline]
pub fn rgb_to_y(r: u8, g: u8, b: u8) -> u8 {
    (((77u32 * r as u32) + (150u32 * g as u32) + (29u32 * b as u32) + 128u32) >> 8) as u8
}

/// Default output extension based on enabled cargo features.
pub fn default_output_ext() -> &'static str {
    if cfg!(feature = "image-io") {
        "png"
    } else {
        "bmp"
    }
}

/// Loads an image file. Supports JPG/PNG/BMP/PPM with `image-io` enabled,
/// or uncompressed 24-bit BMP and P6 PPM in pure-Rust offline mode.
pub fn load_image(path: &Path) -> Result<RgbBuf, String> {
    let ext = path
        .extension()
        .and_then(|s| s.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();

    if ext == "ppm" {
        return read_ppm_p6(path);
    }

    #[cfg(feature = "image-io")]
    {
        let dyn_img = image::open(path)
            .map_err(|e| format!("failed to open '{}': {}", path.display(), e))?;
        let rgb = dyn_img.to_rgb8();
        let width = rgb.width() as usize;
        let height = rgb.height() as usize;
        Ok(RgbBuf {
            width,
            height,
            data: rgb.into_raw(),
        })
    }

    #[cfg(not(feature = "image-io"))]
    {
        if ext == "bmp" {
            read_bmp_24(path)
        } else {
            Err(format!(
                "format '.{}' requires feature 'image-io' (currently compiled offline with BMP/PPM only)",
                ext
            ))
        }
    }
}

/// Saves an image buffer. Supports PNG/JPG/BMP/PPM with `image-io` enabled,
/// or uncompressed 24-bit BMP and P6 PPM in pure-Rust offline mode.
pub fn save_image(img: &RgbBuf, path: &Path) -> Result<(), String> {
    let ext = path
        .extension()
        .and_then(|s| s.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();

    if ext == "ppm" {
        return write_ppm_p6(img, path);
    }
    if ext == "bmp" {
        return write_bmp_24(img, path);
    }

    #[cfg(feature = "image-io")]
    {
        let rgb = image::RgbImage::from_raw(img.width as u32, img.height as u32, img.data.clone())
            .ok_or_else(|| "internal error: invalid RgbBuf length".to_string())?;
        rgb.save(path)
            .map_err(|e| format!("failed to save '{}': {}", path.display(), e))
    }

    #[cfg(not(feature = "image-io"))]
    {
        Err(format!(
            "cannot write '.{}' without feature 'image-io'; use .bmp or .ppm",
            ext
        ))
    }
}

/// Writes an uncompressed 24-bit bottom-up BMP file (zero external dependencies).
pub fn write_bmp_24(img: &RgbBuf, path: &Path) -> Result<(), String> {
    let row_raw = img.width * 3;
    let pad = (4 - (row_raw % 4)) % 4;
    let row_padded = row_raw + pad;
    let pixel_bytes = row_padded * img.height;
    let file_size = 54 + pixel_bytes;

    let mut out = Vec::with_capacity(file_size);
    // BITMAPFILEHEADER (14 bytes)
    out.extend_from_slice(b"BM");
    out.extend_from_slice(&(file_size as u32).to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());
    out.extend_from_slice(&54u32.to_le_bytes());
    // BITMAPINFOHEADER (40 bytes)
    out.extend_from_slice(&40u32.to_le_bytes());
    out.extend_from_slice(&(img.width as i32).to_le_bytes());
    out.extend_from_slice(&(img.height as i32).to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes()); // planes
    out.extend_from_slice(&24u16.to_le_bytes()); // bits per pixel
    out.extend_from_slice(&0u32.to_le_bytes()); // BI_RGB uncompressed
    out.extend_from_slice(&(pixel_bytes as u32).to_le_bytes());
    out.extend_from_slice(&2835u32.to_le_bytes()); // ~72 DPI
    out.extend_from_slice(&2835u32.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());

    let zeros = [0u8; 3];
    for y in (0..img.height).rev() {
        let row_off = y * img.width * 3;
        for x in 0..img.width {
            let off = row_off + x * 3;
            // BMP stores BGR
            out.push(img.data[off + 2]);
            out.push(img.data[off + 1]);
            out.push(img.data[off]);
        }
        if pad > 0 {
            out.extend_from_slice(&zeros[..pad]);
        }
    }

    fs::write(path, out).map_err(|e| format!("failed to write BMP '{}': {}", path.display(), e))
}

/// Reads an uncompressed 24-bit BMP file (supports both bottom-up and top-down heights).
#[allow(dead_code)]
pub fn read_bmp_24(path: &Path) -> Result<RgbBuf, String> {
    let bytes =
        fs::read(path).map_err(|e| format!("failed to read BMP '{}': {}", path.display(), e))?;
    if bytes.len() < 54 || &bytes[0..2] != b"BM" {
        return Err("not a valid BMP file".to_string());
    }
    let data_offset = u32::from_le_bytes([bytes[10], bytes[11], bytes[12], bytes[13]]) as usize;
    let width = i32::from_le_bytes([bytes[18], bytes[19], bytes[20], bytes[21]]);
    let height_raw = i32::from_le_bytes([bytes[22], bytes[23], bytes[24], bytes[25]]);
    let bpp = u16::from_le_bytes([bytes[28], bytes[29]]);
    let compression = u32::from_le_bytes([bytes[30], bytes[31], bytes[32], bytes[33]]);

    if width <= 0 || height_raw == 0 {
        return Err("invalid BMP dimensions".to_string());
    }
    if bpp != 24 || compression != 0 {
        return Err(format!(
            "only uncompressed 24-bit BMP is supported offline (got bpp={}, compression={})",
            bpp, compression
        ));
    }

    let w = width as usize;
    let top_down = height_raw < 0;
    let h = height_raw.unsigned_abs() as usize;
    let row_padded = (w * 3 + 3) & !3;
    if bytes.len() < data_offset + row_padded * h {
        return Err("truncated BMP pixel data".to_string());
    }

    let mut data = vec![0u8; w * h * 3];
    for row in 0..h {
        let dst_y = if top_down { row } else { h - 1 - row };
        let src_off = data_offset + row * row_padded;
        let dst_off = dst_y * w * 3;
        for x in 0..w {
            let s = src_off + x * 3;
            let d = dst_off + x * 3;
            data[d] = bytes[s + 2];
            data[d + 1] = bytes[s + 1];
            data[d + 2] = bytes[s];
        }
    }
    Ok(RgbBuf {
        width: w,
        height: h,
        data,
    })
}

/// Writes a binary P6 PPM image file (zero external dependencies).
pub fn write_ppm_p6(img: &RgbBuf, path: &Path) -> Result<(), String> {
    let header = format!("P6\n{} {}\n255\n", img.width, img.height);
    let mut out = Vec::with_capacity(header.len() + img.data.len());
    out.extend_from_slice(header.as_bytes());
    out.extend_from_slice(&img.data);
    fs::write(path, out).map_err(|e| format!("failed to write PPM '{}': {}", path.display(), e))
}

/// Reads a binary P6 PPM image file.
pub fn read_ppm_p6(path: &Path) -> Result<RgbBuf, String> {
    let bytes =
        fs::read(path).map_err(|e| format!("failed to read PPM '{}': {}", path.display(), e))?;
    let mut pos = 0usize;
    let mut next_token = || -> Option<String> {
        while pos < bytes.len() {
            let b = bytes[pos];
            if b == b'#' {
                while pos < bytes.len() && bytes[pos] != b'\n' {
                    pos += 1;
                }
            } else if b.is_ascii_whitespace() {
                pos += 1;
            } else {
                break;
            }
        }
        let start = pos;
        while pos < bytes.len() && !bytes[pos].is_ascii_whitespace() && bytes[pos] != b'#' {
            pos += 1;
        }
        if start == pos {
            None
        } else {
            String::from_utf8(bytes[start..pos].to_vec()).ok()
        }
    };

    let magic = next_token().ok_or_else(|| "empty PPM file".to_string())?;
    if magic != "P6" {
        return Err(format!("expected P6 PPM, got '{}'", magic));
    }
    let width: usize = next_token()
        .ok_or_else(|| "missing PPM width".to_string())?
        .parse()
        .map_err(|_| "invalid PPM width".to_string())?;
    let height: usize = next_token()
        .ok_or_else(|| "missing PPM height".to_string())?
        .parse()
        .map_err(|_| "invalid PPM height".to_string())?;
    let max_val: usize = next_token()
        .ok_or_else(|| "missing PPM maxval".to_string())?
        .parse()
        .map_err(|_| "invalid PPM maxval".to_string())?;
    if max_val != 255 {
        return Err(format!("unsupported PPM maxval {} (expected 255)", max_val));
    }
    if pos < bytes.len() && bytes[pos].is_ascii_whitespace() {
        pos += 1;
    }
    let expected = width * height * 3;
    if bytes.len() < pos + expected {
        return Err("truncated P6 PPM pixel data".to_string());
    }
    Ok(RgbBuf {
        width,
        height,
        data: bytes[pos..pos + expected].to_vec(),
    })
}
