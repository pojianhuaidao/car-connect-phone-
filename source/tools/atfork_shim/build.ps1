# libqatfork.so 构建脚本（Android 5.x __register_atfork shim）
#
# 用法：
#   .\build.ps1                       # 自动探测 NDK，编 arm64-v8a + armeabi-v7a
#   .\build.ps1 -NdkRoot C:\ndk\r26d  # 指定 NDK 根目录
#
# 产物直接落到 app/src/main/jniLibs/<abi>/libqatfork.so，随 APK 打包。
# 当前仓库内的 libqatfork.so 取自上游 QPlay 0.8.25 随包二进制（5040 B / 3536 B），
# 除非确需重编，否则不必执行本脚本。

param(
    [string]$NdkRoot = ""
)

$ErrorActionPreference = "Stop"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$jniLibs = Join-Path (Split-Path -Parent (Split-Path -Parent $here)) "app\src\main\jniLibs"

function Resolve-NDK {
    param([string]$Root)
    if ($Root) {
        $c = Join-Path $Root "toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe"
        if (Test-Path $c) { return $Root }
        throw "指定路径不是有效 NDK（缺 toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe）：$Root"
    }
    $candidates = @()
    if ($env:ANDROID_NDK_HOME) { $candidates += $env:ANDROID_NDK_HOME }
    if ($env:ANDROID_NDK_ROOT) { $candidates += $env:ANDROID_NDK_ROOT }
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME "ndk") }
    if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk") }
    $candidates += "C:\Android\Sdk\ndk", "C:\ndk"
    foreach ($base in $candidates) {
        if (-not $base -or -not (Test-Path $base)) { continue }
        $direct = Join-Path $base "toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe"
        if (Test-Path $direct) { return $base }
        Get-ChildItem $base -Directory -ErrorAction SilentlyContinue | ForEach-Object {
            if (Test-Path (Join-Path $_.FullName "toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe")) {
                $script:found = $_.FullName
            }
        }
        if ($script:found) { return $script:found }
    }
    throw "未找到 NDK，请用 -NdkRoot 指定（需要 r26d 及以上）。"
}

$ndk = Resolve-NDK -Root $NdkRoot
$clang = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe"
Write-Host "NDK: $ndk"

$targets = @(
    @{ Abi = "arm64-v8a";   Triple = "aarch64-linux-android21" },
    @{ Abi = "armeabi-v7a"; Triple = "armv7a-linux-androideabi21" }
)

$src = Join-Path $here "qatfork.c"
foreach ($t in $targets) {
    $outDir = Join-Path $jniLibs $t.Abi
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $out = Join-Path $outDir "libqatfork.so"
    & $clang "--target=$($t.Triple)" -shared -fPIC -O2 -fvisibility=hidden `
        "-Wl,-soname,libqatfork.so" -Wl,--no-undefined "-o" $out $src
    if ($LASTEXITCODE -ne 0) { throw "编译失败：$($t.Abi)" }
    $len = (Get-Item $out).Length
    Write-Host ("{0,-14} -> {1} ({2} B)" -f $t.Abi, $out, $len)
}
Write-Host "完成。校验导出符号：__register_atfork 必须可见（当前上游二进制：arm64 5040 B / arm32 3536 B）。"
