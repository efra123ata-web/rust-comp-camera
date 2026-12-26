mod bitmap;
mod demo;
mod hud;

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process;
use std::time::Instant;

use comp_core::{CompositionEngine, CompositionReport, CubeLut, FrameView, ImuPose, StyleMode};

use bitmap::{default_output_ext, load_image, save_image, RgbBuf};
use demo::generate_demo_scenes;
use hud::{compose_side_by_side, render_hud};

const ANALYSIS_MAX_DIM: usize = 320;

struct CliArgs {
    input: Option<PathBuf>,
    demo: bool,
    style: Option<StyleMode>,
    lut: Option<PathBuf>,
    out_dir: PathBuf,
    pitch_deg: Option<f32>,
    roll_deg: Option<f32>,
    bench_iters: usize,
}

fn print_usage() {
    println!(
        "rust-comp-camera CLI (AI Composition 2.0 + .cube 3D LUT)\n\
         \n\
         USAGE:\n\
           comp-cli --demo [--lut <path.cube>] [--out <dir>] [--style <minimal|doc|arch|sub>]\n\
           comp-cli --input <photo> [--lut <path.cube>] [--out <dir>] [--style <minimal|doc|arch|sub>]\n\
           comp-cli <photo> [OPTIONS]\n\
         \n\
         OPTIONS:\n\
           -i, --input <path>        Input image (JPG/PNG/BMP/PPM; offline build: BMP/PPM)\n\
               --demo                Generate 3 demo scenes and run 320x240 latency benchmark\n\
           -s, --style <mode>        minimal | doc | arch | sub\n\
           -l, --lut <path.cube>     Apply 3D .cube LUT preview & side-by-side comparison\n\
           -o, --out <dir>           Output directory (default: output_demo)\n\
               --pitch <deg>         Optional simulated IMU pitch angle in degrees\n\
               --roll <deg>          Optional simulated IMU roll angle in degrees\n\
               --bench-iters <N>     Benchmark iterations in --demo mode (default: 200)\n\
           -h, --help                Show this help"
    );
}

fn parse_args() -> Result<CliArgs, String> {
    let mut args = env::args().skip(1);
    let mut input = None;
    let mut demo = false;
    let mut style = None;
    let mut lut = None;
    let mut out_dir = PathBuf::from("output_demo");
    let mut pitch_deg = None;
    let mut roll_deg = None;
    let mut bench_iters = 200usize;

    while let Some(arg) = args.next() {
        match arg.as_str() {
            "-h" | "--help" => {
                print_usage();
                process::exit(0);
            }
            "--demo" => demo = true,
            "-i" | "--input" => {
                let p = args.next().ok_or("missing path after --input")?;
                input = Some(PathBuf::from(p));
            }
            "-s" | "--style" => {
                let s = args.next().ok_or("missing value after --style")?;
                let parsed = StyleMode::from_str_name(&s)
                    .ok_or_else(|| format!("unknown style '{}' (expected minimal|doc|arch|sub)", s))?;
                style = Some(parsed);
            }
            "-l" | "--lut" => {
                let p = args.next().ok_or("missing path after --lut")?;
                lut = Some(PathBuf::from(p));
            }
            "-o" | "--out" => {
                let p = args.next().ok_or("missing path after --out")?;
                out_dir = PathBuf::from(p);
            }
            "--pitch" => {
                let v = args.next().ok_or("missing value after --pitch")?;
                pitch_deg = Some(v.parse::<f32>().map_err(|_| format!("invalid --pitch '{}'", v))?);
            }
            "--roll" => {
                let v = args.next().ok_or("missing value after --roll")?;
                roll_deg = Some(v.parse::<f32>().map_err(|_| format!("invalid --roll '{}'", v))?);
            }
            "--bench-iters" => {
                let v = args.next().ok_or("missing value after --bench-iters")?;
                bench_iters = v
                    .parse::<usize>()
                    .map_err(|_| format!("invalid --bench-iters '{}'", v))?
                    .max(1);
            }
            other if !other.starts_with('-') && input.is_none() => {
                input = Some(PathBuf::from(other));
            }
            other => return Err(format!("unknown argument: {}", other)),
        }
    }

    if !demo && input.is_none() {
        return Err("provide --demo or --input <image> (use --help for usage)".to_string());
    }

    Ok(CliArgs {
        input,
        demo,
        style,
        lut,
        out_dir,
        pitch_deg,
        roll_deg,
        bench_iters,
    })
}

fn main() {
    if let Err(err) = run() {
        eprintln!("Error: {}", err);
        process::exit(1);
    }
}

fn run() -> Result<(), String> {
    let args = parse_args()?;
    fs::create_dir_all(&args.out_dir)
        .map_err(|e| format!("failed to create '{}': {}", args.out_dir.display(), e))?;

    let lut = match &args.lut {
        Some(path) => {
            let t0 = Instant::now();
            let loaded = CubeLut::from_file(path).map_err(|e| format!("{}: {}", path.display(), e))?;
            println!(
                "Loaded .cube 3D LUT: {} (size {}x{}x{}, {} entries, {:.2} ms)",
                loaded.title.as_deref().unwrap_or("(untitled)"),
                loaded.size,
                loaded.size,
                loaded.size,
                loaded.data.len(),
                t0.elapsed().as_secs_f64() * 1000.0
            );
            Some(loaded)
        }
        None => None,
    };

    let imu = if args.pitch_deg.is_some() || args.roll_deg.is_some() {
        Some(ImuPose {
            pitch_deg: args.pitch_deg.unwrap_or(0.0),
            roll_deg: args.roll_deg.unwrap_or(0.0),
            timestamp_ms: 0,
        })
    } else {
        None
    };

    if args.demo {
        let scenes = generate_demo_scenes();
        let mut bench_frame_opt: Option<(Vec<u8>, usize, usize)> = None;
        for scene in &scenes {
            let style = args.style.unwrap_or(scene.default_style);
            let y_tuple = process_one(
                scene.slug,
                scene.title_zh,
                &scene.image,
                style,
                imu,
                lut.as_ref(),
                &args.out_dir,
            )?;
            if bench_frame_opt.is_none() {
                bench_frame_opt = Some(y_tuple);
            }
        }
        if let Some((y_buf, yw, yh)) = bench_frame_opt {
            run_benchmark(&y_buf, yw, yh, args.bench_iters)?;
        }
    }

    if let Some(input_path) = &args.input {
        let img = load_image(input_path)?;
        let stem = input_path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("photo");
        let style = args.style.unwrap_or(StyleMode::Minimal);
        let label = format!("输入图片: {}", input_path.display());
        process_one(stem, &label, &img, style, imu, lut.as_ref(), &args.out_dir)?;
    }

    Ok(())
}

fn process_one(
    slug: &str,
    title: &str,
    img: &RgbBuf,
    style: StyleMode,
    imu: Option<ImuPose>,
    lut: Option<&CubeLut>,
    out_dir: &Path,
) -> Result<(Vec<u8>, usize, usize), String> {
    let (y_buf, yw, yh) = img.to_y_plane(ANALYSIS_MAX_DIM);
    let view = FrameView::from_tight(&y_buf, yw, yh).map_err(|e| e.to_string())?;
    let mut engine = CompositionEngine::new(style);
    let report = engine.analyze_single(&view, imu).map_err(|e| e.to_string())?;

    print_report(title, img.width, img.height, yw, yh, &report);

    let ext = default_output_ext();
    let hud_img = render_hud(img, &report);
    let hud_path = out_dir.join(format!("{}_hud.{}", slug, ext));
    save_image(&hud_img, &hud_path)?;
    println!("  -> HUD 效果图: {}", hud_path.display());

    if let Some(cube) = lut {
        let mut graded = img.clone();
        let t0 = Instant::now();
        cube.apply_rgb_buffer_in_place(&mut graded.data);
        let lut_ms = t0.elapsed().as_secs_f64() * 1000.0;

        let lut_path = out_dir.join(format!("{}_lut.{}", slug, ext));
        save_image(&graded, &lut_path)?;
        let compare = compose_side_by_side(&hud_img, "AI COMP 2.0 HUD", &graded, "3D LUT FILM");
        let cmp_path = out_dir.join(format!("{}_compare.{}", slug, ext));
        save_image(&compare, &cmp_path)?;
        println!(
            "  -> LUT 调色图: {} ({:.2} ms for {}x{})\n  -> 左右对比图: {}",
            lut_path.display(),
            lut_ms,
            img.width,
            img.height,
            cmp_path.display()
        );
    } else {
        let compare = compose_side_by_side(img, "ORIGINAL", &hud_img, "AI COMP 2.0 HUD");
        let cmp_path = out_dir.join(format!("{}_compare.{}", slug, ext));
        save_image(&compare, &cmp_path)?;
        println!("  -> 左右对比图: {}", cmp_path.display());
    }

    println!();
    Ok((y_buf, yw, yh))
}

fn print_report(
    title: &str,
    src_w: usize,
    src_h: usize,
    y_w: usize,
    y_h: usize,
    r: &CompositionReport,
) {
    println!("============================================================");
    println!("场景: {}", title);
    println!(
        "尺寸: 原图 {}x{} | 分析 Y 平面 {}x{} | 风格: {} ({})",
        src_w,
        src_h,
        y_w,
        y_h,
        r.style.display_name_zh(),
        r.style.code()
    );
    println!(
        "构图评分: {:.1}/100 | HUD 状态: {} (透明度 {:.0}%) | 单帧耗时: {} µs ({:.3} ms)",
        r.score,
        r.hud_state.name_zh(),
        r.hud_opacity * 100.0,
        r.processing_us,
        r.processing_us as f64 / 1000.0
    );
    println!("主建议: {}", r.primary_hint.label_zh());
    println!(
        "亮度统计: 均值 {:.1} | 中位 {:.1} | 标准差 {:.1} | 动态范围 {:.1} (P05 {:.0} ~ P95 {:.0})",
        r.luminance.mean_luma,
        r.luminance.median_luma,
        r.luminance.std_luma,
        r.luminance.dynamic_range,
        r.luminance.p05_luma,
        r.luminance.p95_luma
    );
    println!(
        "平衡与留白: 负空间占比 {:.1}% | 视觉重心 ({:.2}, {:.2}) -> 建议锚点 ({:.2}, {:.2}) | 微调向量 ({:+.2}, {:+.2})",
        r.balance.negative_space_ratio * 100.0,
        r.balance.centroid_x,
        r.balance.centroid_y,
        r.balance.target_x,
        r.balance.target_y,
        r.balance.nudge_x,
        r.balance.nudge_y
    );
    println!(
        "几何水平: 视觉倾角 {:+.2}° | 融合倾角 {:+.2}° | 线强 {:.2} (H:{:.2} V:{:.2}) | 状态: {}",
        r.geometry.visual_roll_deg,
        r.geometry.fused_roll_deg,
        r.geometry.line_strength,
        r.geometry.horizontal_confidence,
        r.geometry.vertical_confidence,
        if r.geometry.is_level { "水平" } else { "倾斜" }
    );
    if r.luminance.light_pockets.is_empty() {
        println!("光影口袋: 未检测到明显局部光影口袋");
    } else {
        for (i, p) in r.luminance.light_pockets.iter().enumerate() {
            println!(
                "光影口袋 #{}: rect=({:.2},{:.2},{:.2}x{:.2}) 均值={:.1} 峰值={:.0} 对比度={:.2}x 评分={:.2}",
                i + 1,
                p.rect.x,
                p.rect.y,
                p.rect.w,
                p.rect.h,
                p.mean_luma,
                p.peak_luma,
                p.contrast_ratio,
                p.score
            );
        }
    }
    if r.luminance.edge_alerts.is_empty() {
        println!("边缘预警 (四周10%): 无明显亮斑或杂物干扰");
    } else {
        for a in &r.luminance.edge_alerts {
            println!(
                "边缘预警: {} | 范围 {:.0}%~{:.0}% | 严重度 {:.2} | 峰值 {:.0} | 原因: {}",
                a.side.name_zh(),
                a.span_start * 100.0,
                a.span_end * 100.0,
                a.severity,
                a.peak_luma,
                a.reason_zh()
            );
        }
    }
}

fn run_benchmark(y_buf: &[u8], yw: usize, yh: usize, iters: usize) -> Result<(), String> {
    let view = FrameView::from_tight(y_buf, yw, yh).map_err(|e| e.to_string())?;
    let mut engine = CompositionEngine::new(StyleMode::Minimal);
    // Warmup
    for _ in 0..20 {
        let _ = engine.analyze(&view, None).map_err(|e| e.to_string())?;
    }

    let mut samples_us = Vec::with_capacity(iters);
    let mut sink_score = 0.0f32;
    for _ in 0..iters {
        let t0 = Instant::now();
        let r = engine.analyze(&view, None).map_err(|e| e.to_string())?;
        samples_us.push(t0.elapsed().as_nanos() as f64 / 1000.0);
        sink_score += r.score;
    }

    samples_us.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    let min_us = samples_us[0];
    let mean_us: f64 = samples_us.iter().sum::<f64>() / samples_us.len() as f64;
    let p95_idx = ((samples_us.len() as f64 * 0.95).ceil() as usize)
        .saturating_sub(1)
        .min(samples_us.len() - 1);
    let p95_us = samples_us[p95_idx];
    let budget_ms = 15.0;
    let mean_ms = mean_us / 1000.0;
    let est_fps = if mean_ms > 0.0 { 1000.0 / mean_ms } else { 0.0 };

    println!("============================================================");
    println!("性能基准 ({}x{} Y 平面, {} 次迭代, sink={:.0}):", yw, yh, iters, sink_score * 0.0);
    println!("  最小耗时: {:7.1} µs ({:.3} ms)", min_us, min_us / 1000.0);
    println!("  平均耗时: {:7.1} µs ({:.3} ms)", mean_us, mean_ms);
    println!("  P95 耗时: {:7.1} µs ({:.3} ms)", p95_us, p95_us / 1000.0);
    println!(
        "  实时性评估: 理论吞吐 {:.0} FPS | 对比 30fps(15ms) 预算占比 {:.2}% {}",
        est_fps,
        mean_ms / budget_ms * 100.0,
        if mean_ms < budget_ms { "[PASS]" } else { "[OVER]" }
    );
    Ok(())
}
