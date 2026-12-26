# Optics AI (`rust-comp-camera`)

A cross-platform computational photography engine in **pure Rust** (`comp-core`) paired with a desktop visualizer (`comp-cli`) and a flagship **Android CameraX + OpenGL ES 3.0 + Jetpack Compose** camera application (`android-app`) built around a **Precision Optics** dark-instrument UI.

---

## Highlights

- **Real-Time Rust Composition Director (`comp-core`)**
  - Zero-copy rotated `YUV_420_888` Y-plane analysis (`0° / 90° / 180° / 270°`) running in **~1–2 ms / frame** on `arm64-v8a`.
  - **6 Composition Styles** including 2 Master DNA modes: *Tele Compress*, *Negative Space*, *Rule of Thirds*, *Center Symmetry*, **Fan Ho Chiaroscuro (`何藩·光影`)**, and **Saul Leiter Occlusion (`索尔·遮挡`)**.
  - **Aggressive Edge-Purge Telephoto Cropping** when outer borders contain bright glare or clutter, **Auto-EV Tone Guidance** from the live 256-bin luminance histogram, and **3D IMU Pitch Cues**.
  - **On-Device 8D Aesthetic Taste Learning (`taste.rs`)**: learns composition preferences locally on shutter / skip feedback without leaving the device.
  - **Zero-Copy 32-Bin Luminance Histogram** with shadow & highlight clipping ratios.
- **OpenGL ES 3.0 Real-Time 3D LUT & Tetrahedral Capture Baking**
  - Pure-Rust Adobe/IRIDAS `.cube` parser (`17³ / 33³`) with trilinear & tetrahedral interpolation.
  - Live `GL_TEXTURE_3D` (`GL_RGB16F` with `GL_RGB8` fallback) preview via CameraX `SurfaceProcessor` + `CameraEffect`.
  - **12 Built-in Flagship Brand Film LUTs** (Fujifilm ×3, Kodak ×3, Nikon Imaging Cloud ×2, LUMIX Lab ×2, Hasselblad ×2 including retuned silver-halide *XPan BW*) plus persistent SAF `.cube` imports.
  - High-quality JPEG capture (`CAPTURE_MODE_MAXIMIZE_QUALITY`) with Rust tetrahedral LUT baking, EXIF preservation, and atomic `IS_PENDING` publishing into `DCIM/Camera`.
- **Precision Optics Android App (`android-app`)**
  - Three-zone matte-obsidian chassis: independent top telemetry strip, **3:4 WYSIWYG viewfinder**, and bottom optical control deck.
  - Custom Canvas **mechanical knurled ruler slider**, **35mm tri-color film emulsion cards**, brushed-metal spring shutter, spring focus reticle, equivalent focal length dial (`13–120mm`), and latest-photo Gallery thumbnail.
  - **True Landscape Guidance (Zero Black Screen)**: gimbal-lock-free world-UP IMU tracking (`PORTRAIT / LANDSCAPE_LEFT / LANDSCAPE_RIGHT`), relative horizon roll, upright Rust + ML Kit object detection, bidirectional coordinate mapping, 90° rotating HUD, and synced capture EXIF.
  - **Camera2 Pro Exposure**: hardware capability probing, real-time ISO/shutter telemetry readback, EV compensation, and `M` manual ISO/shutter control (AF-only tap focus in `M` mode).
  - **On-Demand Multimodal VLM Creative Director**: supports **Gemini Helium / Gemini 4 (`gemini-helium`, `gemini-4-hydrogen`, `gemini-4-neon`, `gemini-4-carbon`)** with `thinkingConfig.thinkingLevel`, OpenAI-compatible & domestic presets (GLM-4V-Flash, Qwen-VL-Plus, SiliconFlow), plus zero-barrier local offline demo scripts.

---

## Repository Structure

```text
rust-comp-camera/
├── Cargo.toml                         # Rust workspace (comp-core, comp-cli)
├── assets/luts/                       # 12 flagship brand 17^3 .cube LUTs + sample warm film
├── scripts/
│   ├── generate_builtin_luts.ps1      # Procedural generator for the 12 brand 17^3 .cube LUTs
│   └── build_android_so.ps1           # One-click arm64-v8a libcomp_core.so cross-build
├── comp-core/                         # rlib + cdylib (0 runtime deps unless feature = "android")
│   └── src/
│       ├── lib.rs                     # CompositionEngine entry point & 23 unit tests
│       ├── types.rs                   # Zero-copy rotated FrameView & 48-float JNI wire protocol
│       ├── luminance.rs               # Block luminance grid, Light Pockets, EdgeAlerts, 32-bin Histogram
│       ├── balance.rs                 # Visual weight, corner dedup + soft cap, close-up tolerance
│       ├── geometry.rs                # Pre-smoothed Sobel tilt detection + IMU fusion
│       ├── stabilizer.rs              # 1D Kalman filters + hysteresis latch + auto HUD fade-out
│       ├── director.rs                # 6-style crop planner, Auto-EV, Pitch cues, Edge-Purge (28-float wire)
│       ├── taste.rs                   # On-device 8D aesthetic preference learning
│       ├── lut.rs                     # Pure-Rust .cube parser + trilinear & tetrahedral RGBA grading
│       └── jni_bridge.rs              # #[cfg(feature = "android")] zero-copy JNI exports
├── comp-cli/                          # Desktop testbed & resolution-adaptive HUD renderer
└── android-app/                       # Gradle Kotlin DSL (minSdk 26, compileSdk/targetSdk 35, arm64-v8a)
    └── app/src/main/java/com/rustcomp/camera/
        ├── MainActivity.kt            # Precision Optics 3-zone camera & grouped settings drawer
        ├── bridge/NativeCompEngine.kt # Zero-copy JNI bridge & protocol decoders
        ├── camera/                    # CameraController (Camera2 interop), CameraAnalyzer, ImuPoseTracker, ExposureModels
        ├── director/                  # SubjectDetector (ML Kit), CompositionDirectorStateMachine, TasteProfileStore
        ├── hud/                       # DirectorHudOverlay, ProExposureOverlay, VlmDirectorOverlay
        ├── lut/                       # CubeLutManager, LutSurfaceProcessor (GLES 3.0), LutGlShaderSpec
        ├── vlm/                       # VlmModels, VlmConfigStore, VlmDirectorClient
        └── ui/                        # OpticsTheme, OpticsRulerSlider, FilmEmulsionPicker, OpticsPrimitives
```

---

## Quick Start

### 1. Rust Core & Desktop CLI

```powershell
# Run all 23 Rust unit tests & verify Android JNI feature compilation
cargo test --workspace
cargo check -p comp-core --features android

# Run desktop synthetic demo + 320x240 benchmark
cargo run --release -p comp-cli -- --demo --lut assets/luts/fuji_nc_neg.cube --out output_demo

# Analyze any photo
cargo run --release -p comp-cli -- --input path\to\photo.jpg --style doc --lut assets/luts/hasselblad_xpan_bw.cube --out output_my_photo
```

### 2. Build Android APK (`arm64-v8a`)

Prerequisites: **JDK 21**, **Android SDK 35 + NDK (Side by side)**, `rustup target add aarch64-linux-android`, and `cargo install cargo-ndk`.

```powershell
# 1) (Optional) Regenerate all 12 built-in brand 17^3 .cube LUTs
.\scripts\generate_builtin_luts.ps1

# 2) Cross-compile libcomp_core.so into android-app/app/src/main/jniLibs/arm64-v8a/
.\scripts\build_android_so.ps1

# 3) Build Debug APK
cd android-app
.\gradlew.bat :app:assembleDebug

# 4) Install onto a connected arm64-v8a device
adb install -r -t --no-streaming app\build\outputs\apk\debug\app-debug.apk
```

---

## Built-in Brand LUT Collection (12 × 17³ `.cube`)

| Brand | Presets |
| :--- | :--- |
| **Fujifilm** | `fuji_nc_neg.cube` (NC 负片), `fuji_cc_chrome.cube` (CC 正片), `fuji_reala_ace.cube` (Reala Ace) |
| **Kodak** | `kodak_portra_400.cube` (Portra 400), `kodak_gold_200.cube` (Gold 200), `kodak_vision3_500t.cube` (500T 映画) |
| **Nikon Imaging Cloud** | `nikon_cinebias_teal.cube` (青橙电影), `nikon_vintage_mellow.cube` (复古柔光) |
| **LUMIX Lab** | `lumix_cinelike_a2.cube` (CineLike A2), `lumix_teal_flat.cube` (TealFlat S) |
| **Hasselblad** | `hasselblad_hncs.cube` (HNCS 自然色), `hasselblad_xpan_bw.cube` (XPan 银盐黑白) |

---

## Coordinate & Sign Conventions

| Quantity | Convention |
| :--- | :--- |
| `rotation_degrees` | Clockwise degrees to make raw sensor Y plane upright (`0/90/180/270`) |
| `ImuPose.pitch_deg` | Orientation-invariant `asin(-uz)` (`0°` horizon, `-35°` tilted down, `-90°` overhead) |
| `ImuPose.roll_deg` | Clockwise roll relative to active orientation (`PORTRAIT / LANDSCAPE_LEFT / LANDSCAPE_RIGHT`) |
| `fused_roll_deg > 0` | Scene lines tilt clockwise in upright image |
| `pan_dx > 0` / `pan_dy > 0` | Pan camera **RIGHT** / tilt camera **DOWN** |
