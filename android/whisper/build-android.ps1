# Сборка libwhisperwrap.so (whisper.cpp v1.9.6, статическая линковка whisper + ggml + обёртка)
# для Android arm64-v8a и x86_64. Результат: app/src/main/jniLibs/<abi>/libwhisperwrap.so
# Требуется: Android NDK r29+, CMake 3.22+ и Ninja (ставятся через sdkmanager "cmake;3.22.1"),
# переменная ANDROID_HOME (или ANDROID_NDK_HOME). Интернет нужен для загрузки исходников whisper.cpp.
param(
    [string]$WhisperTag = "v1.9.6"
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = if ($env:ANDROID_NDK_HOME) { Split-Path -Parent (Split-Path -Parent $env:ANDROID_NDK_HOME) } else { $env:ANDROID_HOME }
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$ndk = if ($env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME } else { (Get-ChildItem (Join-Path $sdk "ndk") -Directory | Sort-Object Name -Descending | Select-Object -First 1).FullName }
$cmakeDir = Get-ChildItem (Join-Path $sdk "cmake") -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
$cmake = if ($cmakeDir) { Join-Path $cmakeDir.FullName "bin\cmake.exe" } else { (Get-Command cmake -ErrorAction Stop).Source }
$ninja = if ($cmakeDir) { Join-Path $cmakeDir.FullName "bin\ninja.exe" } else { (Get-Command ninja -ErrorAction Stop).Source }
$bin = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin"
$api = 29
$jni = Join-Path $here "..\app\src\main\jniLibs"

$work = Join-Path $here ".work"
New-Item -ItemType Directory -Force -Path $work | Out-Null
$ver = $WhisperTag.TrimStart("v")
$srcName = "whisper.cpp-$ver"
$src = Join-Path $work $srcName
if (-not (Test-Path (Join-Path $src "include\whisper.h"))) {
    $zip = Join-Path $work "whisper.cpp-$WhisperTag.zip"
    if (-not (Test-Path $zip)) {
        Write-Host "Скачивание whisper.cpp $WhisperTag..."
        Invoke-WebRequest -Uri "https://github.com/ggml-org/whisper.cpp/archive/refs/tags/$WhisperTag.zip" -OutFile $zip -UseBasicParsing -TimeoutSec 180
    }
    Expand-Archive -Path $zip -DestinationPath $work -Force
}

function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments, [string]$Log)
    & $Exe @Arguments *> $Log
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        Write-Host (Get-Content $Log -Tail 25 | Out-String)
        throw "Команда завершилась с кодом ${code}: $Exe"
    }
}

foreach ($pair in @(@("arm64-v8a", "aarch64-linux-android$api-clang.cmd", "aarch64-linux-android$api-clang++.cmd", @("-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16")),
                     @("x86_64", "x86_64-linux-android$api-clang.cmd", "x86_64-linux-android$api-clang++.cmd", @()))) {
    $abi = $pair[0]; $cc = Join-Path $bin $pair[1]; $cxx = Join-Path $bin $pair[2]; $extra = $pair[3]
    $bld = Join-Path $work "build-$abi"
    $env:ANDROID_NDK_HOME = $ndk
    $argsCfg = @("-S", $src, "-B", $bld, "-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=$ninja",
        "-DCMAKE_TOOLCHAIN_FILE=$ndk\build\cmake\android.toolchain.cmake",
        "-DANDROID_ABI=$abi", "-DANDROID_PLATFORM=android-$api", "-DCMAKE_BUILD_TYPE=Release",
        "-DBUILD_SHARED_LIBS=OFF", "-DWHISPER_BUILD_IS_DEV=OFF", "-DWHISPER_BUILD_TESTS=OFF",
        "-DWHISPER_BUILD_EXAMPLES=OFF", "-DWHISPER_BUILD_SERVER=OFF",
        "-DWHISPER_ALL_WARNINGS=OFF", "-DGGML_ALL_WARNINGS=OFF",
        "-DGGML_OPENMP=OFF", "-DGGML_NATIVE=OFF", "-DGGML_BACKEND_DL=OFF",
        "-DGGML_CPU_ALL_VARIANTS=OFF", "-DGGML_CPU_KLEIDIAI=OFF", "-DGGML_CCACHE=OFF",
        "-DANDROID_STL=c++_static") + $extra
    Write-Host "[$abi] Конфигурация whisper.cpp..."
    Invoke-Native $cmake $argsCfg (Join-Path $work "configure-$abi.log")
    Write-Host "[$abi] Сборка whisper.cpp..."
    Invoke-Native $cmake @("--build", $bld, "--target", "whisper", "-j", "8") (Join-Path $work "build-$abi.log")

    $obj = Join-Path $work "whisper_wrap-$abi.o"
    $out = Join-Path $work "libwhisperwrap-$abi.so"
    if (Test-Path $obj) { Remove-Item $obj -Force }
    if (Test-Path $out) { Remove-Item $out -Force }
    Invoke-Native $cc @("-c", "-O2", "-fPIC", "-I$src\include", "-I$src\ggml\include", "-I$src\ggml\src", "-I$src\src",
        (Join-Path $here "whisper_wrap.c"), "-o", $obj) (Join-Path $work "wrap-cc-$abi.log")
    $link = @("-shared", "-static-libstdc++", "-Wl,--gc-sections", "-Wl,-s", "-Wl,--exclude-libs,ALL", $obj,
        "-Wl,--start-group",
        (Join-Path $bld "src\libwhisper.a"),
        (Join-Path $bld "ggml\src\libggml.a"),
        (Join-Path $bld "ggml\src\libggml-base.a"),
        (Join-Path $bld "ggml\src\libggml-cpu.a"),
        "-Wl,--end-group", "-lm", "-ldl", "-llog", "-o", $out)
    Write-Host "[$abi] Линковка libwhisperwrap.so..."
    Invoke-Native $cxx $link (Join-Path $work "wrap-link-$abi.log")

    $dst = Join-Path $jni "$abi\libwhisperwrap.so"
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dst) | Out-Null
    Copy-Item $out $dst -Force
    Write-Host "$abi -> $dst ($((Get-Item $dst).Length) bytes)"
}
