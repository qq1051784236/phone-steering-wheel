# 手工构建 APK（不依赖 Gradle / Android Studio）：aapt2 -> javac -> d8 -> zipalign -> apksigner
# 注意：Android 工具链（aapt2 等）无法处理中文路径，所以统一在 %TEMP% 下的 ASCII 目录里构建，
#       最后把成品复制回 dist\。
param(
    [switch]$Install
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)

$proj = $PSScriptRoot
$root = Join-Path $env:LOCALAPPDATA 'AndroidBuild'
$sdk = Join-Path $root 'sdk'

$jdkDir = Get-ChildItem (Join-Path $root 'jdk') -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName 'bin\javac.exe') } |
    Select-Object -First 1
if (-not $jdkDir) { throw '找不到 JDK，请先执行 tools\setup-toolchain.ps1' }
$jdkHome = $jdkDir.FullName
$env:JAVA_HOME = $jdkHome
$env:PATH = "$jdkHome\bin;$env:PATH"

$bt = Join-Path $sdk 'build-tools\35.0.0'
$androidJar = Join-Path $sdk 'platforms\android-35\android.jar'
if (-not (Test-Path $androidJar)) { throw '缺少 android-35 平台，请先执行 tools\setup-toolchain.ps1' }

$dist = Join-Path (Split-Path $proj -Parent) 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null

# ---- 1. 暂存到 ASCII 路径 ----
$stage = Join-Path $env:TEMP 'wheel-apk-build'
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stage | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $stage 'classes') | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $stage 'dex') | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $stage 'res') | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $stage 'java') | Out-Null
Copy-Item (Join-Path $proj 'res\*') (Join-Path $stage 'res') -Recurse -Force
Copy-Item (Join-Path $proj 'java\*') (Join-Path $stage 'java') -Recurse -Force
Copy-Item (Join-Path $proj 'AndroidManifest.xml') $stage -Force
Write-Host "暂存目录: $stage"

function Invoke-Tool {
    param([string]$Exe, [string[]]$ToolArgs)
    # 原生程序写 stderr（例如 javac 的提示）在 $ErrorActionPreference=Stop 下会被当成终止错误，
    # 所以这里临时放宽并把 stderr 并进正常输出。
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $Exe @ToolArgs 2>&1 | ForEach-Object { Write-Host $_ }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($code -ne 0) {
        throw ("执行失败(exit " + $code + "): " + (Split-Path $Exe -Leaf) + " " + ($ToolArgs -join ' '))
    }
}

Write-Host '[1/6] 编译资源 ...'
Invoke-Tool (Join-Path $bt 'aapt2.exe') @(
    'compile', '--dir', (Join-Path $stage 'res'), '-o', (Join-Path $stage 'res.zip')
)

Write-Host '[2/6] 链接资源与清单 ...'
Invoke-Tool (Join-Path $bt 'aapt2.exe') @(
    'link', '-o', (Join-Path $stage 'base.apk'),
    '-I', $androidJar,
    '--manifest', (Join-Path $stage 'AndroidManifest.xml'),
    '-R', (Join-Path $stage 'res.zip'),
    '--min-sdk-version', '24',
    '--target-sdk-version', '35',
    '--auto-add-overlay'
)

Write-Host '[3/6] 编译 Java ...'
$srcs = @(Get-ChildItem (Join-Path $stage 'java') -Recurse -Filter *.java | ForEach-Object { $_.FullName })
if ($srcs.Count -eq 0) { throw '没有找到 Java 源码' }
Invoke-Tool 'javac' (@(
        '-source', '8', '-target', '8', '-encoding', 'UTF-8', '-nowarn', '-Xlint:none',
        '-bootclasspath', $androidJar,
        '-classpath', $androidJar,
        '-d', (Join-Path $stage 'classes')
    ) + $srcs)

Write-Host '[4/6] 转 dex (d8) ...'
$classes = @(Get-ChildItem (Join-Path $stage 'classes') -Recurse -Filter *.class | ForEach-Object { $_.FullName })
Invoke-Tool (Join-Path $bt 'd8.bat') (@(
        '--release', '--min-api', '24', '--lib', $androidJar,
        '--output', (Join-Path $stage 'dex')
    ) + $classes)

# 把 classes.dex 塞进 APK
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$apk = Join-Path $stage 'base.apk'
$zip = [System.IO.Compression.ZipFile]::Open($apk, [System.IO.Compression.ZipArchiveMode]::Update)
$old = $zip.GetEntry('classes.dex')
if ($old) { $old.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, (Join-Path $stage 'dex\classes.dex'), 'classes.dex',
    [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()

Write-Host '[5/6] 对齐 ...'
Invoke-Tool (Join-Path $bt 'zipalign.exe') @(
    '-p', '-f', '4', $apk, (Join-Path $stage 'aligned.apk')
)

Write-Host '[6/6] 签名 ...'
$ks = Join-Path $root 'debug.keystore'
if (-not (Test-Path $ks)) {
    Invoke-Tool 'keytool' @(
        '-genkeypair', '-keystore', $ks, '-alias', 'androiddebugkey',
        '-storepass', 'android', '-keypass', 'android',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
        '-dname', 'CN=Android Debug,O=Android,C=US'
    )
}
$signed = Join-Path $stage 'signed.apk'
Invoke-Tool (Join-Path $bt 'apksigner.bat') @(
    'sign', '--ks', $ks, '--ks-pass', 'pass:android', '--key-pass', 'pass:android',
    '--min-sdk-version', '24', '--out', $signed, (Join-Path $stage 'aligned.apk')
)
Invoke-Tool (Join-Path $bt 'apksigner.bat') @('verify', '--print-certs', $signed)

$manifestText = [System.IO.File]::ReadAllText((Join-Path $proj 'AndroidManifest.xml'), [System.Text.Encoding]::UTF8)
$ver = if ($manifestText -match 'android:versionName="([^"]+)"') { $matches[1] } else { '0.0' }
$outApk = Join-Path $dist ("手机方向盘-v" + $ver + ".apk")
Copy-Item $signed $outApk -Force
$size = [math]::Round((Get-Item $outApk).Length / 1KB, 1)
Write-Host ''
Write-Host ("构建完成: " + $outApk + "  (" + $size + " KB)") -ForegroundColor Green

if ($Install) {
    Write-Host '尝试通过 adb 安装 ...'
    & adb install -r $outApk
}
