$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$AssetDirs = @(
    (Join-Path $RepoRoot "assets\luts"),
    (Join-Path $RepoRoot "android-app\app\src\main\assets\luts")
)
foreach ($d in $AssetDirs) {
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}

# Remove obsolete generic presets from Android assets directory
$OldAndroidFiles = @(
    "classic_warm_film.cube",
    "street_chrome.cube",
    "leica_mono_hc.cube",
    "night_cine_800t.cube",
    "airy_pastel_film.cube"
)
foreach ($old in $OldAndroidFiles) {
    $p = Join-Path $AssetDirs[1] $old
    if (Test-Path $p) {
        Remove-Item $p -Force
        Write-Host "Removed obsolete Android LUT: $old"
    }
}

$inv = [System.Globalization.CultureInfo]::InvariantCulture
$size = 17
$denom = 16.0

function Clamp01([double]$v) {
    if ($v -lt 0.0) { return 0.0 }
    if ($v -gt 1.0) { return 1.0 }
    return $v
}

function SCurve([double]$x, [double]$strength) {
    $s = $x * $x * (3.0 - 2.0 * $x)
    return Clamp01 ((1.0 - $strength) * $x + $strength * $s)
}

function Write-CubeLut([string]$fileName, [string]$title, [string]$comment, [scriptblock]$transform) {
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine("TITLE `"$title`"")
    [void]$sb.AppendLine("# $comment")
    [void]$sb.AppendLine("LUT_3D_SIZE $size")
    [void]$sb.AppendLine("DOMAIN_MIN 0.0 0.0 0.0")
    [void]$sb.AppendLine("DOMAIN_MAX 1.0 1.0 1.0")
    [void]$sb.AppendLine("")

    # Adobe/IRIDAS .cube ordering: R fastest, G middle, B slowest
    for ($bi = 0; $bi -lt $size; $bi++) {
        $b0 = $bi / $denom
        for ($gi = 0; $gi -lt $size; $gi++) {
            $g0 = $gi / $denom
            for ($ri = 0; $ri -lt $size; $ri++) {
                $r0 = $ri / $denom
                $out = & $transform $r0 $g0 $b0
                $rc = Clamp01 $out[0]
                $gc = Clamp01 $out[1]
                $bc = Clamp01 $out[2]
                [void]$sb.AppendLine([string]::Format($inv, "{0:0.000000} {1:0.000000} {2:0.000000}", $rc, $gc, $bc))
            }
        }
    }

    $content = $sb.ToString()
    $utf8NoBom = [System.Text.UTF8Encoding]::new($false)
    foreach ($dir in $AssetDirs) {
        $path = Join-Path $dir $fileName
        [System.IO.File]::WriteAllText($path, $content, $utf8NoBom)
    }
    Write-Host "Generated $fileName ($title)"
}

# --- FUJIFILM (3) ---
Write-CubeLut "fuji_nc_neg.cube" "Fujifilm Classic Negative 17" "Deep teal greens, warm amber highlights & skin, punchy S-curve, cool shadows" {
    param($r0, $g0, $b0)
    $r = 0.015 + 0.960 * (SCurve $r0 0.42)
    $g = 0.018 + 0.955 * (SCurve $g0 0.40)
    $b = 0.022 + 0.942 * (SCurve $b0 0.44)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 2.3)
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.45)
    $gd = Clamp01 (($g0 - [Math]::Max($r0, $b0)) * 2.2)
    $rd = Clamp01 (($r0 - $b0) * 1.4)
    $r = $r - 0.068 * $gd * $md + 0.028 * $rd * $md - 0.024 * $sh + 0.042 * $hi
    $g = $g - 0.012 * $gd + 0.010 * $rd * $md + 0.008 * $sh + 0.014 * $hi
    $b = $b + 0.058 * $gd + 0.032 * $sh - 0.052 * $hi
    $sat = 1.07 + 0.05 * $md - 0.14 * $sh
    $l2 = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $rr = $l2 + ($r - $l2) * $sat
    $gg = $l2 + ($g - $l2) * $sat
    $bb = $l2 + ($b - $l2) * $sat
    return @($rr, $gg, $bb)
}

Write-CubeLut "fuji_cc_chrome.cube" "Fujifilm Classic Chrome 17" "Muted documentary chrome: lifted matte black, calm blues/greens, natural warm skin" {
    param($r0, $g0, $b0)
    $r = 0.042 + 0.916 * (SCurve $r0 0.28)
    $g = 0.044 + 0.912 * (SCurve $g0 0.28)
    $b = 0.048 + 0.904 * (SCurve $b0 0.30)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 2.0)
    $hi = [Math]::Pow($l, 1.4)
    $cool = Clamp01 (([Math]::Max($b0, $g0) - $r0) * 1.8)
    $sat = 0.87 - 0.24 * $cool
    $rr = $l + ($r - $l) * $sat - 0.012 * $sh + 0.016 * $hi
    $gg = $l + ($g - $l) * $sat - 0.002 * $sh + 0.008 * $hi
    $bb = $l + ($b - $l) * $sat + 0.018 * $sh - 0.018 * $hi
    return @($rr, $gg, $bb)
}

Write-CubeLut "fuji_reala_ace.cube" "Fujifilm Reala Ace 17" "Crisp faithful tones, wide dynamic range, clean cyan-blue skies, silky skin" {
    param($r0, $g0, $b0)
    $r = 0.012 + 0.976 * (SCurve $r0 0.32)
    $g = 0.014 + 0.974 * (SCurve $g0 0.32)
    $b = 0.016 + 0.972 * (SCurve $b0 0.30)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $hi = [Math]::Pow($l, 1.6)
    $md = 4.0 * $l * (1.0 - $l)
    $bd = Clamp01 (($b0 - $r0) * 1.5)
    $sat = 1.02 + 0.04 * $md
    $rr = $l + ($r - $l) * $sat - 0.010 * $bd + 0.012 * $hi
    $gg = $l + ($g - $l) * $sat + 0.008 * $bd + 0.006 * $hi
    $bb = $l + ($b - $l) * $sat + 0.016 * $bd - 0.008 * $hi
    return @($rr, $gg, $bb)
}

# --- KODAK (3) ---
Write-CubeLut "kodak_portra_400.cube" "Kodak Portra 400 17" "Creamy flattering skin, warm peach highlights, gentle lifted shadows, low airy contrast" {
    param($r0, $g0, $b0)
    $r = 0.036 + 0.942 * [Math]::Pow($r0, 0.91)
    $g = 0.038 + 0.934 * [Math]::Pow($g0, 0.92)
    $b = 0.042 + 0.918 * [Math]::Pow($b0, 0.93)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.35)
    $sat = 0.92 + 0.03 * $md
    $rr = $l + ($r - $l) * $sat + 0.022 * $md + 0.030 * $hi
    $gg = $l + ($g - $l) * $sat + 0.008 * $md + 0.012 * $hi
    $bb = $l + ($b - $l) * $sat - 0.012 * $md - 0.022 * $hi
    return @($rr, $gg, $bb)
}

Write-CubeLut "kodak_gold_200.cube" "Kodak Gold 200 17" "Rich nostalgic golden-hour warmth, honey yellows, vibrant sunlit reds" {
    param($r0, $g0, $b0)
    $r = 0.020 + 0.962 * (SCurve $r0 0.34)
    $g = 0.022 + 0.950 * (SCurve $g0 0.33)
    $b = 0.024 + 0.915 * (SCurve $b0 0.35)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 2.1)
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.25)
    $sat = 1.09
    $rr = $l + ($r - $l) * $sat + 0.034 * $md + 0.048 * $hi + 0.008 * $sh
    $gg = $l + ($g - $l) * $sat + 0.018 * $md + 0.026 * $hi + 0.004 * $sh
    $bb = $l + ($b - $l) * $sat - 0.026 * $md - 0.056 * $hi - 0.006 * $sh
    return @($rr, $gg, $bb)
}

Write-CubeLut "kodak_vision3_500t.cube" "Kodak Vision3 500T 17" "Tungsten cinema night stock: deep cyan-blue shadows, smooth neon warm rolloff" {
    param($r0, $g0, $b0)
    $r = SCurve (Clamp01 ($r0 / (1.0 + 0.18 * $r0 * $r0) * 1.13)) 0.24
    $g = SCurve (Clamp01 ($g0 / (1.0 + 0.18 * $g0 * $g0) * 1.13)) 0.24
    $b = SCurve (Clamp01 ($b0 / (1.0 + 0.18 * $b0 * $b0) * 1.13)) 0.22
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 1.70)
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.75)
    $r = 0.014 + 0.960 * $r - 0.052 * $sh - 0.014 * $md + 0.034 * $hi
    $g = 0.022 + 0.955 * $g + 0.020 * $sh + 0.008 * $md + 0.010 * $hi
    $b = 0.040 + 0.942 * $b + 0.092 * $sh + 0.028 * $md - 0.028 * $hi
    $sat = 1.04 - 0.08 * $hi
    $l2 = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $rr = $l2 + ($r - $l2) * $sat
    $gg = $l2 + ($g - $l2) * $sat
    $bb = $l2 + ($b - $l2) * $sat
    return @($rr, $gg, $bb)
}

# --- NIKON IMAGING CLOUD (2) ---
Write-CubeLut "nikon_cinebias_teal.cube" "Nikon CineBias Teal 17" "Nikon x RED CineBias-C inspired: punchy teal shadows, sculpted orange-amber highlights" {
    param($r0, $g0, $b0)
    $r = 0.010 + 0.972 * (SCurve $r0 0.48)
    $g = 0.014 + 0.964 * (SCurve $g0 0.46)
    $b = 0.020 + 0.956 * (SCurve $b0 0.48)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 1.9)
    $hi = [Math]::Pow($l, 1.35)
    $sat = 1.05
    $rr = $l + ($r - $l) * $sat - 0.078 * $sh + 0.068 * $hi
    $gg = $l + ($g - $l) * $sat + 0.012 * $sh + 0.018 * $hi
    $bb = $l + ($b - $l) * $sat + 0.074 * $sh - 0.078 * $hi
    return @($rr, $gg, $bb)
}

Write-CubeLut "nikon_vintage_mellow.cube" "Nikon Vintage Mellow 17" "Imaging Cloud Yuragi/Vintage Mellow: lifted soft haze, pastel airy blues, nostalgic calm" {
    param($r0, $g0, $b0)
    $r = 0.056 + 0.916 * [Math]::Pow($r0, 0.84)
    $g = 0.058 + 0.918 * [Math]::Pow($g0, 0.84)
    $b = 0.064 + 0.912 * [Math]::Pow($b0, 0.83)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.4)
    $sat = 0.83
    $rr = $l + ($r - $l) * $sat - 0.012 * $md + 0.022 * $hi
    $gg = $l + ($g - $l) * $sat + 0.014 * $md + 0.014 * $hi
    $bb = $l + ($b - $l) * $sat + 0.032 * $md - 0.008 * $hi
    return @($rr, $gg, $bb)
}

# --- LUMIX LAB (2) ---
Write-CubeLut "lumix_cinelike_a2.cube" "LUMIX CineLike A2 17" "LUMIX Lab signature filmic curve: gentle latitude, warm refined mids, smooth highlight shoulder" {
    param($r0, $g0, $b0)
    $r = 0.026 + 0.950 * (SCurve ([Math]::Pow($r0, 0.95)) 0.26)
    $g = 0.026 + 0.946 * (SCurve ([Math]::Pow($g0, 0.96)) 0.26)
    $b = 0.028 + 0.936 * (SCurve ([Math]::Pow($b0, 0.97)) 0.26)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.55)
    $sat = 0.96
    $rr = $l + ($r - $l) * $sat + 0.020 * $md + 0.018 * $hi
    $gg = $l + ($g - $l) * $sat + 0.006 * $md + 0.006 * $hi
    $bb = $l + ($b - $l) * $sat - 0.016 * $md - 0.020 * $hi
    return @($rr, $gg, $bb)
}

Write-CubeLut "lumix_teal_flat.cube" "LUMIX TealFlat S 17" "Community TealFlat-S: faded matte black, muted slate-teal streets, understated cinema tone" {
    param($r0, $g0, $b0)
    $r = 0.060 + 0.878 * (SCurve $r0 0.22)
    $g = 0.066 + 0.880 * (SCurve $g0 0.22)
    $b = 0.074 + 0.872 * (SCurve $b0 0.24)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $sh = [Math]::Pow((1.0 - $l), 1.8)
    $sat = 0.79
    $rr = $l + ($r - $l) * $sat - 0.032 * $sh
    $gg = $l + ($g - $l) * $sat + 0.012 * $sh
    $bb = $l + ($b - $l) * $sat + 0.028 * $sh
    return @($rr, $gg, $bb)
}

# --- HASSELBLAD (2) ---
Write-CubeLut "hasselblad_hncs.cube" "Hasselblad HNCS 17" "Natural Color Solution: refined noble blues/greens, ultra-smooth highlight rolloff, sculptural micro-contrast" {
    param($r0, $g0, $b0)
    $r = 0.008 + 0.984 * (SCurve $r0 0.36)
    $g = 0.008 + 0.984 * (SCurve $g0 0.36)
    $b = 0.010 + 0.982 * (SCurve $b0 0.36)
    $l = 0.2126 * $r + 0.7152 * $g + 0.0722 * $b
    $md = 4.0 * $l * (1.0 - $l)
    $hi = [Math]::Pow($l, 1.8)
    $blueDom = Clamp01 (($b0 - $r0) * 1.4)
    $sat = 0.98 + 0.05 * $blueDom
    $rr = $l + ($r - $l) * $sat - 0.016 * $blueDom * $md + 0.006 * $hi
    $gg = $l + ($g - $l) * $sat + 0.004 * $blueDom * $md + 0.004 * $hi
    $bb = $l + ($b - $l) * $sat + 0.022 * $blueDom * $md - 0.004 * $hi
    return @($rr, $gg, $bb)
}

Write-CubeLut "hasselblad_xpan_bw.cube" "Hasselblad XPan BW 17" "Iconic wide-format silver-halide monochrome: orange-red filter, deep true black toe, punchy midtone separation, smooth highlight rolloff" {
    param($r0, $g0, $b0)
    $y = Clamp01 (0.34 * $r0 + 0.58 * $g0 + 0.08 * $b0)
    $t = Clamp01 (($y - 0.055) / (0.985 - 0.055))
    $c = SCurve $t 0.78
    $c = [Math]::Pow($c, 1.12)
    $mono = Clamp01 ($c * 0.985)
    return @($mono, $mono, $mono)
}

Write-Host "=== GENERATED 12 BRAND LUTS ==="
Get-ChildItem $AssetDirs[1] -Filter "*.cube" | Select-Object Name, Length | Format-Table -AutoSize
