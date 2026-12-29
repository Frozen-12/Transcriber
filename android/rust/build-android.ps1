# Сборка libtinyasr.so для Android (arm64-v8a и x86_64) из Rust-крейта tinyasr 0.1.0.
# Требуется: rustup (targets aarch64-linux-android, x86_64-linux-android), Android NDK r29+,
# переменная ANDROID_HOME (или ANDROID_NDK_HOME).
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = if ($env:ANDROID_NDK_HOME) { Split-Path -Parent (Split-Path -Parent $env:ANDROID_NDK_HOME) } else { $env:ANDROID_HOME }
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$ndkRoot = Join-Path $sdk "ndk"
$ndk = if ($env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME } else { (Get-ChildItem $ndkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1).FullName }
$bin = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin"
$api = 29
$env:ANDROID_NDK_HOME = $ndk
$env:CC_aarch64_linux_android = Join-Path $bin "aarch64-linux-android$api-clang.cmd"
$env:AR_aarch64_linux_android = Join-Path $bin "llvm-ar.exe"
$env:CC_x86_64_linux_android = Join-Path $bin "x86_64-linux-android$api-clang.cmd"
$env:AR_x86_64_linux_android = Join-Path $bin "llvm-ar.exe"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $env:CC_aarch64_linux_android
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = $env:CC_x86_64_linux_android
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"

$jni = Join-Path $here "..\app\src\main\jniLibs"
Set-Location $here
foreach ($pair in @(@("aarch64-linux-android", "arm64-v8a"), @("x86_64-linux-android", "x86_64"))) {
    $target = $pair[0]; $abi = $pair[1]
    cargo build --release --target $target
    if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $target" }
    $dst = Join-Path $jni "$abi\libtinyasr.so"
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dst) | Out-Null
    Copy-Item "target\$target\release\libtinyasr.so" $dst -Force
    "$abi -> $dst ($((Get-Item $dst).Length) bytes)"
}
