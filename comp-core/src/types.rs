use std::fmt;

/// Error type returned by `comp-core` operations.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineError {
    /// Width or height is zero (or pixel stride is zero).
    InvalidFrameDimensions {
        width: usize,
        height: usize,
        row_stride: usize,
        pixel_stride: usize,
    },
    /// Backing slice is shorter than required by dimensions and strides.
    BufferTooSmall { required: usize, actual: usize },
    /// Rotation angle is not a multiple of 90 degrees.
    InvalidRotation(i32),
    /// Output slice is smaller than `JNI_OUTPUT_LEN`.
    OutputBufferTooSmall { required: usize, actual: usize },
    /// Malformed or unsupported `.cube` 3D LUT file.
    InvalidLut(String),
}

impl fmt::Display for EngineError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            EngineError::InvalidFrameDimensions {
                width,
                height,
                row_stride,
                pixel_stride,
            } => write!(
                f,
                "invalid frame dimensions: {}x{} (row_stride={}, pixel_stride={})",
                width, height, row_stride, pixel_stride
            ),
            EngineError::BufferTooSmall { required, actual } => write!(
                f,
                "frame buffer too small: required {} bytes, got {}",
                required, actual
            ),
            EngineError::InvalidRotation(deg) => write!(
                f,
                "invalid rotation {} degrees (expected multiple of 90)",
                deg
            ),
            EngineError::OutputBufferTooSmall { required, actual } => write!(
                f,
                "output float buffer too small: required {}, got {}",
                required, actual
            ),
            EngineError::InvalidLut(msg) => write!(f, "invalid 3D LUT: {}", msg),
        }
    }
}

impl std::error::Error for EngineError {}

/// Composition aesthetic style presets for AI Composition 2.0.
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum StyleMode {
    /// 极简留白: emphasizes generous negative space, clean borders, and thirds anchors.
    Minimal = 0,
    /// 人文纪实: balances narrative edge tension, light pockets, and natural framing.
    Documentary = 1,
    /// 几何建筑: prioritizes straight horizons/verticals and centered symmetry.
    Architecture = 2,
    /// 仅减法纠错: unobtrusive mode flagging only edge distractions and major tilt.
    Subtractive = 3,
}

impl Default for StyleMode {
    fn default() -> Self {
        StyleMode::Minimal
    }
}

impl StyleMode {
    pub fn from_str_name(s: &str) -> Option<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "minimal" | "min" | "极简" | "极简留白" => Some(StyleMode::Minimal),
            "doc" | "documentary" | "street" | "人文" | "人文纪实" => {
                Some(StyleMode::Documentary)
            }
            "arch" | "architecture" | "geo" | "几何" | "几何建筑" => {
                Some(StyleMode::Architecture)
            }
            "sub" | "subtractive" | "clean" | "纠错" | "仅减法纠错" => {
                Some(StyleMode::Subtractive)
            }
            _ => None,
        }
    }

    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(StyleMode::Minimal),
            1 => Some(StyleMode::Documentary),
            2 => Some(StyleMode::Architecture),
            3 => Some(StyleMode::Subtractive),
            _ => None,
        }
    }

    pub fn to_u8(self) -> u8 {
        self as u8
    }

    pub fn code(self) -> &'static str {
        match self {
            StyleMode::Minimal => "minimal",
            StyleMode::Documentary => "doc",
            StyleMode::Architecture => "arch",
            StyleMode::Subtractive => "sub",
        }
    }

    pub fn display_name_zh(self) -> &'static str {
        match self {
            StyleMode::Minimal => "极简留白",
            StyleMode::Documentary => "人文纪实",
            StyleMode::Architecture => "几何建筑",
            StyleMode::Subtractive => "仅减法纠错",
        }
    }

    pub fn label_ascii(self) -> &'static str {
        match self {
            StyleMode::Minimal => "MINIMAL",
            StyleMode::Documentary => "DOC",
            StyleMode::Architecture => "ARCH",
            StyleMode::Subtractive => "SUBTRACT",
        }
    }
}

/// Zero-copy borrowed view over an 8-bit grayscale / Y-luminance plane.
///
/// Designed to wrap Android CameraX `YUV_420_888` `planes[0]` directly without copying,
/// supporting arbitrary `row_stride` padding, `pixel_stride >= 1`, and upright clockwise
/// `rotation_degrees` (`0`, `90`, `180`, `270`) via coordinate remapping.
///
/// `width` and `height` always reflect the **upright logical** dimensions after applying
/// `rotation_degrees`.
#[derive(Debug, Clone, Copy)]
pub struct FrameView<'a> {
    pub data: &'a [u8],
    pub width: usize,
    pub height: usize,
    pub raw_width: usize,
    pub raw_height: usize,
    pub row_stride: usize,
    pub pixel_stride: usize,
    pub rotation_degrees: u16,
}

impl<'a> FrameView<'a> {
    /// Creates a view over a tightly packed (`row_stride == width`, `pixel_stride == 1`) Y buffer.
    pub fn from_tight(data: &'a [u8], width: usize, height: usize) -> Result<Self, EngineError> {
        Self::new_rotated(data, width, height, width, 1, 0)
    }

    /// Creates a validated view over a strided Y plane (no rotation).
    pub fn new(
        data: &'a [u8],
        width: usize,
        height: usize,
        row_stride: usize,
        pixel_stride: usize,
    ) -> Result<Self, EngineError> {
        Self::new_rotated(data, width, height, row_stride, pixel_stride, 0)
    }

    /// Creates a zero-copy validated view with clockwise `rotation_degrees` (`0/90/180/270`),
    /// matching Android CameraX `ImageInfo.rotationDegrees`.
    pub fn new_rotated(
        data: &'a [u8],
        raw_width: usize,
        raw_height: usize,
        row_stride: usize,
        pixel_stride: usize,
        rotation_degrees: i32,
    ) -> Result<Self, EngineError> {
        if raw_width == 0 || raw_height == 0 || pixel_stride == 0 {
            return Err(EngineError::InvalidFrameDimensions {
                width: raw_width,
                height: raw_height,
                row_stride,
                pixel_stride,
            });
        }
        let norm_rot = ((rotation_degrees % 360) + 360) % 360;
        let rot = match norm_rot {
            0 => 0u16,
            90 => 90u16,
            180 => 180u16,
            270 => 270u16,
            _ => return Err(EngineError::InvalidRotation(rotation_degrees)),
        };

        let min_row_bytes = (raw_width - 1)
            .checked_mul(pixel_stride)
            .and_then(|v| v.checked_add(1))
            .ok_or(EngineError::InvalidFrameDimensions {
                width: raw_width,
                height: raw_height,
                row_stride,
                pixel_stride,
            })?;
        if row_stride < min_row_bytes {
            return Err(EngineError::InvalidFrameDimensions {
                width: raw_width,
                height: raw_height,
                row_stride,
                pixel_stride,
            });
        }
        let required = (raw_height - 1)
            .checked_mul(row_stride)
            .and_then(|v| v.checked_add(min_row_bytes))
            .ok_or(EngineError::InvalidFrameDimensions {
                width: raw_width,
                height: raw_height,
                row_stride,
                pixel_stride,
            })?;
        if data.len() < required {
            return Err(EngineError::BufferTooSmall {
                required,
                actual: data.len(),
            });
        }

        let (width, height) = if rot == 90 || rot == 270 {
            (raw_height, raw_width)
        } else {
            (raw_width, raw_height)
        };

        Ok(Self {
            data,
            width,
            height,
            raw_width,
            raw_height,
            row_stride,
            pixel_stride,
            rotation_degrees: rot,
        })
    }

    /// Reads the upright logical luma sample at `(x, y)` without copying the frame.
    /// Caller guarantees `x < self.width` and `y < self.height`.
    #[inline(always)]
    pub fn get(&self, x: usize, y: usize) -> u8 {
        let (rx, ry) = match self.rotation_degrees {
            0 => (x, y),
            90 => (y, self.raw_height - 1 - x),
            180 => (self.raw_width - 1 - x, self.raw_height - 1 - y),
            _ => (self.raw_width - 1 - y, x), // 270
        };
        self.data[ry * self.row_stride + rx * self.pixel_stride]
    }
}

/// Optional camera IMU pose for roll/pitch fusion calibration.
///
/// Sign convention:
/// - `pitch_deg`: positive when the camera points upward above the horizon.
/// - `roll_deg`: positive when the camera rolls clockwise (right edge down),
///   which causes a level world horizon to appear tilted `-roll_deg` clockwise in the image.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct ImuPose {
    pub pitch_deg: f32,
    pub roll_deg: f32,
    pub timestamp_ms: u64,
}

/// Normalized rectangle in `[0.0, 1.0]` frame coordinates.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct NormRect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl NormRect {
    pub fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        let cx = x.clamp(0.0, 1.0);
        let cy = y.clamp(0.0, 1.0);
        Self {
            x: cx,
            y: cy,
            w: w.clamp(0.0, 1.0 - cx),
            h: h.clamp(0.0, 1.0 - cy),
        }
    }

    #[inline]
    pub fn center_x(&self) -> f32 {
        self.x + self.w * 0.5
    }

    #[inline]
    pub fn center_y(&self) -> f32 {
        self.y + self.h * 0.5
    }
}

/// Detected localized pool/shaft of light surrounded by darker ambient tone.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct LightPocket {
    pub rect: NormRect,
    pub peak_luma: f32,
    pub mean_luma: f32,
    pub contrast_ratio: f32,
    pub score: f32,
}

/// Edge of the viewfinder frame.
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum EdgeSide {
    Top = 0,
    Bottom = 1,
    Left = 2,
    Right = 3,
}

impl Default for EdgeSide {
    fn default() -> Self {
        EdgeSide::Top
    }
}

impl EdgeSide {
    pub fn index(self) -> usize {
        self as usize
    }

    pub fn name_zh(self) -> &'static str {
        match self {
            EdgeSide::Top => "上边缘",
            EdgeSide::Bottom => "下边缘",
            EdgeSide::Left => "左边缘",
            EdgeSide::Right => "右边缘",
        }
    }

    pub fn name_ascii(self) -> &'static str {
        match self {
            EdgeSide::Top => "TOP",
            EdgeSide::Bottom => "BOTTOM",
            EdgeSide::Left => "LEFT",
            EdgeSide::Right => "RIGHT",
        }
    }
}

/// Reason bitflags for `EdgeAlert::reason_code`.
pub const EDGE_REASON_BRIGHT: u8 = 0x01;
pub const EDGE_REASON_CLUTTER: u8 = 0x02;

/// Outer 10% border distraction warning (blown hotspot or intruding clutter).
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct EdgeAlert {
    pub side: EdgeSide,
    pub severity: f32,
    /// Start coordinate along the edge axis (`x` for Top/Bottom, `y` for Left/Right), in `[0, 1]`.
    pub span_start: f32,
    /// End coordinate along the edge axis, in `[0, 1]`.
    pub span_end: f32,
    pub peak_luma: f32,
    pub clutter_score: f32,
    /// Bitflags: `EDGE_REASON_BRIGHT` (1), `EDGE_REASON_CLUTTER` (2), or both (3).
    pub reason_code: u8,
}

impl EdgeAlert {
    pub fn reason_zh(&self) -> &'static str {
        match self.reason_code {
            1 => "亮斑干扰",
            2 => "边缘杂物/切边",
            3 => "亮斑+杂物干扰",
            _ => "边缘干扰",
        }
    }
}

/// Aggregated result of Y-plane block luminance analysis.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct LuminanceAnalysis {
    pub grid_w: usize,
    pub grid_h: usize,
    pub mean_luma: f32,
    pub median_luma: f32,
    pub std_luma: f32,
    pub p05_luma: f32,
    pub p95_luma: f32,
    pub dynamic_range: f32,
    pub light_pockets: Vec<LightPocket>,
    pub edge_alerts: Vec<EdgeAlert>,
}

/// Visual mass balance, negative space, and camera pan nudge vector.
///
/// Nudge sign convention (camera movement):
/// - `nudge_x > 0`: pan camera RIGHT (shifts subject LEFT in frame)
/// - `nudge_x < 0`: pan camera LEFT (shifts subject RIGHT in frame)
/// - `nudge_y > 0`: tilt camera DOWN (shifts subject UP in frame)
/// - `nudge_y < 0`: tilt camera UP (shifts subject DOWN in frame)
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct BalanceAnalysis {
    pub centroid_x: f32,
    pub centroid_y: f32,
    pub target_x: f32,
    pub target_y: f32,
    pub negative_space_ratio: f32,
    pub balance_score: f32,
    pub nudge_x: f32,
    pub nudge_y: f32,
}

/// Dominant line orientation and IMU-fused horizon/vertical roll state.
///
/// `visual_roll_deg` and `fused_roll_deg` represent the tilt angle of scene
/// horizontal/vertical lines in image coordinates (positive = tilted clockwise).
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct GeometryAnalysis {
    pub visual_roll_deg: f32,
    pub fused_roll_deg: f32,
    pub pitch_deg: f32,
    pub horizontal_confidence: f32,
    pub vertical_confidence: f32,
    pub line_strength: f32,
    pub is_level: bool,
}

/// HUD visibility/lifecycle state produced by the hysteresis state machine.
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum HudState {
    Idle = 0,
    Guiding = 1,
    Balanced = 2,
}

impl Default for HudState {
    fn default() -> Self {
        HudState::Idle
    }
}

impl HudState {
    pub fn name_zh(self) -> &'static str {
        match self {
            HudState::Idle => "待机",
            HudState::Guiding => "引导中",
            HudState::Balanced => "构图平衡(淡出)",
        }
    }

    pub fn name_ascii(self) -> &'static str {
        match self {
            HudState::Idle => "IDLE",
            HudState::Guiding => "GUIDING",
            HudState::Balanced => "BALANCED",
        }
    }
}

/// Discrete primary coaching hint code (friendly for localization & JNI).
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum HintCode {
    None = 0,
    LevelLeft = 1,
    LevelRight = 2,
    PanLeft = 3,
    PanRight = 4,
    PanUp = 5,
    PanDown = 6,
    ClearEdgeTop = 7,
    ClearEdgeBottom = 8,
    ClearEdgeLeft = 9,
    ClearEdgeRight = 10,
    MoveToLightPocket = 11,
    MoreNegativeSpace = 12,
    SteadyBalanced = 13,
}

impl Default for HintCode {
    fn default() -> Self {
        HintCode::None
    }
}

impl HintCode {
    pub fn label_zh(self) -> &'static str {
        match self {
            HintCode::None => "构图观察中",
            HintCode::LevelLeft => "机身逆时针微调水平",
            HintCode::LevelRight => "机身顺时针微调水平",
            HintCode::PanLeft => "镜头略向左移",
            HintCode::PanRight => "镜头略向右移",
            HintCode::PanUp => "镜头略向上抬",
            HintCode::PanDown => "镜头略向下压",
            HintCode::ClearEdgeTop => "避开上边缘干扰",
            HintCode::ClearEdgeBottom => "避开下边缘干扰",
            HintCode::ClearEdgeLeft => "避开左边缘干扰",
            HintCode::ClearEdgeRight => "避开右边缘干扰",
            HintCode::MoveToLightPocket => "可将主体引入光影口袋",
            HintCode::MoreNegativeSpace => "稍微后退增加留白呼吸感",
            HintCode::SteadyBalanced => "构图平衡，保持稳拍",
        }
    }

    pub fn label_ascii(self) -> &'static str {
        match self {
            HintCode::None => "OBSERVING",
            HintCode::LevelLeft => "ROLL CCW LEVEL",
            HintCode::LevelRight => "ROLL CW LEVEL",
            HintCode::PanLeft => "PAN LEFT",
            HintCode::PanRight => "PAN RIGHT",
            HintCode::PanUp => "TILT UP",
            HintCode::PanDown => "TILT DOWN",
            HintCode::ClearEdgeTop => "CLEAR TOP EDGE",
            HintCode::ClearEdgeBottom => "CLEAR BOTTOM EDGE",
            HintCode::ClearEdgeLeft => "CLEAR LEFT EDGE",
            HintCode::ClearEdgeRight => "CLEAR RIGHT EDGE",
            HintCode::MoveToLightPocket => "USE LIGHT POCKET",
            HintCode::MoreNegativeSpace => "ADD NEG SPACE",
            HintCode::SteadyBalanced => "BALANCED STEADY",
        }
    }
}

/// Complete composition diagnosis report for one frame.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct CompositionReport {
    pub style: StyleMode,
    pub score: f32,
    pub hud_state: HudState,
    pub hud_opacity: f32,
    pub primary_hint: HintCode,
    pub luminance: LuminanceAnalysis,
    pub balance: BalanceAnalysis,
    pub geometry: GeometryAnalysis,
    pub processing_us: u64,
}

/// Stable flat float-array JNI protocol version.
pub const JNI_PROTOCOL_VERSION: u32 = 1;
/// Total number of `f32` elements written to the reusable Kotlin `FloatArray`.
///
/// Layout:
/// - `[0]`      protocol_version (`1.0`)
/// - `[1]`      score (`0.0..=100.0`)
/// - `[2]`      hud_state (`0=Idle, 1=Guiding, 2=Balanced`)
/// - `[3]`      hud_opacity (`0.0..=1.0`)
/// - `[4]`      primary_hint (`HintCode`, `0..=13`)
/// - `[5]`      fused_roll_deg (degrees, `+` = clockwise image tilt)
/// - `[6..8]`   centroid `(x, y)`
/// - `[8..10]`  target `(x, y)`
/// - `[10..12]` nudge `(dx, dy)`
/// - `[12]`     negative_space_ratio (`0.0..=1.0`)
/// - `[13]`     processing_us (microseconds)
/// - `[14]`     edge_count (`0..=4`)
/// - `[15..35]` up to 4 edge alerts, each 5 floats: `(edge_id, start, end, severity, kind)`
/// - `[35]`     pocket_count (`0..=2`)
/// - `[36..48]` up to 2 light pockets, each 6 floats: `(x, y, w, h, contrast, score)`
pub const JNI_OUTPUT_LEN: usize = 48;
pub const JNI_MAX_EDGES: usize = 4;
pub const JNI_MAX_POCKETS: usize = 2;

impl CompositionReport {
    /// Serializes this report into a flat, zero-allocation 48-float JNI buffer.
    pub fn write_jni_floats(&self, out: &mut [f32]) -> Result<(), EngineError> {
        if out.len() < JNI_OUTPUT_LEN {
            return Err(EngineError::OutputBufferTooSmall {
                required: JNI_OUTPUT_LEN,
                actual: out.len(),
            });
        }
        out[..JNI_OUTPUT_LEN].fill(0.0);

        out[0] = JNI_PROTOCOL_VERSION as f32;
        out[1] = self.score;
        out[2] = self.hud_state as u8 as f32;
        out[3] = self.hud_opacity;
        out[4] = self.primary_hint as u8 as f32;
        out[5] = self.geometry.fused_roll_deg;
        out[6] = self.balance.centroid_x;
        out[7] = self.balance.centroid_y;
        out[8] = self.balance.target_x;
        out[9] = self.balance.target_y;
        out[10] = self.balance.nudge_x;
        out[11] = self.balance.nudge_y;
        out[12] = self.balance.negative_space_ratio;
        out[13] = self.processing_us as f32;

        let edge_count = self.luminance.edge_alerts.len().min(JNI_MAX_EDGES);
        out[14] = edge_count as f32;
        for (i, alert) in self.luminance.edge_alerts.iter().take(edge_count).enumerate() {
            let base = 15 + i * 5;
            out[base] = alert.side as u8 as f32;
            out[base + 1] = alert.span_start;
            out[base + 2] = alert.span_end;
            out[base + 3] = alert.severity;
            out[base + 4] = alert.reason_code as f32;
        }

        let pocket_count = self.luminance.light_pockets.len().min(JNI_MAX_POCKETS);
        out[35] = pocket_count as f32;
        for (i, pocket) in self
            .luminance
            .light_pockets
            .iter()
            .take(pocket_count)
            .enumerate()
        {
            let base = 36 + i * 6;
            out[base] = pocket.rect.x;
            out[base + 1] = pocket.rect.y;
            out[base + 2] = pocket.rect.w;
            out[base + 3] = pocket.rect.h;
            out[base + 4] = pocket.contrast_ratio;
            out[base + 5] = pocket.score;
        }
        Ok(())
    }

    /// Convenience helper returning an owned fixed-size 48-float packet.
    pub fn to_jni_floats(&self) -> [f32; JNI_OUTPUT_LEN] {
        let mut buf = [0.0f32; JNI_OUTPUT_LEN];
        let _ = self.write_jni_floats(&mut buf);
        buf
    }
}

/// Decoded snapshot matching the 48-float JNI wire protocol (useful for round-trip tests).
#[derive(Debug, Clone, PartialEq)]
pub struct JniDecodedFrame {
    pub protocol_version: u32,
    pub score: f32,
    pub hud_state: u8,
    pub hud_opacity: f32,
    pub primary_hint: u8,
    pub fused_roll_deg: f32,
    pub centroid_x: f32,
    pub centroid_y: f32,
    pub target_x: f32,
    pub target_y: f32,
    pub nudge_x: f32,
    pub nudge_y: f32,
    pub negative_space_ratio: f32,
    pub processing_us: f32,
    pub edge_alerts: Vec<(u8, f32, f32, f32, u8)>,
    pub light_pockets: Vec<(f32, f32, f32, f32, f32, f32)>,
}

/// Decodes a 48-float JNI packet produced by `CompositionReport::write_jni_floats`.
pub fn decode_jni_floats(buf: &[f32]) -> Result<JniDecodedFrame, EngineError> {
    if buf.len() < JNI_OUTPUT_LEN {
        return Err(EngineError::OutputBufferTooSmall {
            required: JNI_OUTPUT_LEN,
            actual: buf.len(),
        });
    }
    let edge_count = (buf[14].round().max(0.0) as usize).min(JNI_MAX_EDGES);
    let mut edge_alerts = Vec::with_capacity(edge_count);
    for i in 0..edge_count {
        let base = 15 + i * 5;
        edge_alerts.push((
            buf[base].round() as u8,
            buf[base + 1],
            buf[base + 2],
            buf[base + 3],
            buf[base + 4].round() as u8,
        ));
    }

    let pocket_count = (buf[35].round().max(0.0) as usize).min(JNI_MAX_POCKETS);
    let mut light_pockets = Vec::with_capacity(pocket_count);
    for i in 0..pocket_count {
        let base = 36 + i * 6;
        light_pockets.push((
            buf[base],
            buf[base + 1],
            buf[base + 2],
            buf[base + 3],
            buf[base + 4],
            buf[base + 5],
        ));
    }

    Ok(JniDecodedFrame {
        protocol_version: buf[0].round() as u32,
        score: buf[1],
        hud_state: buf[2].round() as u8,
        hud_opacity: buf[3],
        primary_hint: buf[4].round() as u8,
        fused_roll_deg: buf[5],
        centroid_x: buf[6],
        centroid_y: buf[7],
        target_x: buf[8],
        target_y: buf[9],
        nudge_x: buf[10],
        nudge_y: buf[11],
        negative_space_ratio: buf[12],
        processing_us: buf[13],
        edge_alerts,
        light_pockets,
    })
}

/// Flattened, heap-free `#[repr(C)]` output tailored for Phase 2 Android JNI / Kotlin `ByteBuffer`.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct JniCompositionOutput {
    pub style: u8,
    pub hud_state: u8,
    pub hint_code: u8,
    pub is_level: u8,

    pub score: f32,
    pub hud_opacity: f32,

    pub centroid_x: f32,
    pub centroid_y: f32,
    pub target_x: f32,
    pub target_y: f32,
    pub negative_space_ratio: f32,
    pub nudge_x: f32,
    pub nudge_y: f32,

    pub visual_roll_deg: f32,
    pub fused_roll_deg: f32,
    pub pitch_deg: f32,
    pub line_strength: f32,

    pub mean_luma: f32,
    pub dynamic_range: f32,

    /// Top detected light pocket (`pocket_count > 0` indicates valid rect).
    pub pocket_count: u8,
    pub _pad0: [u8; 3],
    pub pocket_rect: NormRect,
    pub pocket_score: f32,

    /// Per-edge alert severity indexed by `EdgeSide` (`[Top, Bottom, Left, Right]`).
    pub edge_severity: [f32; 4],
    pub edge_span_start: [f32; 4],
    pub edge_span_end: [f32; 4],
    pub edge_reason: [u8; 4],

    pub processing_us: u64,
}

impl From<&CompositionReport> for JniCompositionOutput {
    fn from(r: &CompositionReport) -> Self {
        let (pocket_count, pocket_rect, pocket_score) =
            if let Some(p) = r.luminance.light_pockets.first() {
                (r.luminance.light_pockets.len().min(255) as u8, p.rect, p.score)
            } else {
                (0, NormRect::default(), 0.0)
            };

        let mut edge_severity = [0.0f32; 4];
        let mut edge_span_start = [0.0f32; 4];
        let mut edge_span_end = [0.0f32; 4];
        let mut edge_reason = [0u8; 4];
        for alert in &r.luminance.edge_alerts {
            let idx = alert.side.index();
            if alert.severity > edge_severity[idx] {
                edge_severity[idx] = alert.severity;
                edge_span_start[idx] = alert.span_start;
                edge_span_end[idx] = alert.span_end;
                edge_reason[idx] = alert.reason_code;
            }
        }

        Self {
            style: r.style.to_u8(),
            hud_state: r.hud_state as u8,
            hint_code: r.primary_hint as u8,
            is_level: if r.geometry.is_level { 1 } else { 0 },
            score: r.score,
            hud_opacity: r.hud_opacity,
            centroid_x: r.balance.centroid_x,
            centroid_y: r.balance.centroid_y,
            target_x: r.balance.target_x,
            target_y: r.balance.target_y,
            negative_space_ratio: r.balance.negative_space_ratio,
            nudge_x: r.balance.nudge_x,
            nudge_y: r.balance.nudge_y,
            visual_roll_deg: r.geometry.visual_roll_deg,
            fused_roll_deg: r.geometry.fused_roll_deg,
            pitch_deg: r.geometry.pitch_deg,
            line_strength: r.geometry.line_strength,
            mean_luma: r.luminance.mean_luma,
            dynamic_range: r.luminance.dynamic_range,
            pocket_count,
            _pad0: [0; 3],
            pocket_rect,
            pocket_score,
            edge_severity,
            edge_span_start,
            edge_span_end,
            edge_reason,
            processing_us: r.processing_us,
        }
    }
}
