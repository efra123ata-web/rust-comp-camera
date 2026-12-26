$ErrorActionPreference = "Stop"

# Ensure Cargo bin is visible in current PowerShell session
if (Test-Path "$env:USERPROFILE\.cargo\bin") {
    $env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
}

$RepoRoot = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $RepoRoot "android-app\app\src\main\jniLibs"

Write-Host "=== rust-comp-camera Android arm64-v8a Build ==="

# 1. Check rustup target
$targets = rustup target list --installed
if ($targets -notcontains "aarch64-linux-android") {
    Write-Host "[MISSING] Rust target 'aarch64-linux-android' is not installed." -ForegroundColor Yellow
    Write-Host "Run: rustup target add aarch64-linux-android"
    exit 1
}

# 2. Check cargo-ndk
if (-not (Get-Command cargo-ndk -ErrorAction SilentlyContinue)) {
    Write-Host "[MISSING] 'cargo-ndk' is not installed." -ForegroundColor Yellow
    Write-Host "Run: cargo install cargo-ndk"
    exit 1
}

# 3. Auto-detect ANDROID_NDK_HOME if unset
if (-not $env:ANDROID_NDK_HOME) {
    $candidates = @()
    if ($env:ANDROID_HOME) { $candidates += "$env:ANDROID_HOME\ndk" }
    if ($env:ANDROID_SDK_ROOT) { $candidates += "$env:ANDROID_SDK_ROOT\ndk" }
    $candidates += "$env:LOCALAPPDATA\Android\Sdk\ndk"
    foreach ($ndkRoot in ($candidates | Select-Object -Unique)) {
        if (Test-Path $ndkRoot) {
            $latest = Get-ChildItem $ndkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
            if ($latest) {
                $env:ANDROID_NDK_HOME = $latest.FullName
                Write-Host "Auto-detected ANDROID_NDK_HOME=$($env:ANDROID_NDK_HOME)"
                break
            }
        }
    }
}

if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    Write-Host "[MISSING] ANDROID_NDK_HOME is not set and no NDK was found." -ForegroundColor Yellow
    Write-Host "Install Android Studio -> SDK Manager -> SDK Tools -> NDK (Side by side),"
    Write-Host "then set ANDROID_NDK_HOME to <Sdk>\ndk\<version> and re-run this script."
    exit 1
}

# 4. Build arm64-v8a libcomp_core.so
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Push-Location $RepoRoot
try {
    cargo ndk -t arm64-v8a -o $OutDir build --release -p comp-core --features android
    $soPath = Join-Path $OutDir "arm64-v8a\libcomp_core.so"
    if (Test-Path $soPath) {
        $info = Get-Item $soPath
        Write-Host "[OK] Built $soPath ($($info.Length) bytes)" -ForegroundColor Green
    } else {
        Write-Host "[ERROR] Expected output not found: $soPath" -ForegroundColor Red
        exit 1
    }
} finally {
    Pop-Location
}
