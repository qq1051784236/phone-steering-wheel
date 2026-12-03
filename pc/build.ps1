<#
.SYNOPSIS
    手机方向盘 · PC 桥接程序一键构建脚本

.DESCRIPTION
    产出 dist\WheelBridge.exe：
      - 自包含（self-contained），目标机器无需安装 .NET 运行时
      - 单文件（PublishSingleFile）
      - 原生库内嵌并在启动时自解压（IncludeNativeLibrariesForSelfExtract）
      - win-x64

    兼容 Windows PowerShell 5.1（不使用 PS7 专有语法）。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\build.ps1
    powershell -ExecutionPolicy Bypass -File .\build.ps1 -Configuration Debug
#>
[CmdletBinding()]
param(
    [string]$Configuration = "Release",
    [string]$Runtime = "win-x64"
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Definition
$proj = Join-Path $scriptDir 'WheelBridge.csproj'
$dist = Join-Path $scriptDir 'dist'

Write-Host "=== 手机方向盘 · PC 桥接程序 构建 ==="
Write-Host ("项目文件: " + $proj)
Write-Host ("输出目录: " + $dist)
Write-Host ("目标平台: " + $Runtime + " / " + $Configuration)
Write-Host ""

if (-not (Test-Path $proj)) {
    throw "找不到项目文件：$proj"
}

# ---------- 1. 找到 dotnet ----------
$dotnet = $null
$candidates = @(
    'C:\Program Files\dotnet\dotnet.exe',
    'C:\Program Files (x86)\dotnet\dotnet.exe'
)
foreach ($c in $candidates) {
    if (Test-Path $c) { $dotnet = $c; break }
}
if (-not $dotnet) {
    $cmd = Get-Command dotnet -ErrorAction SilentlyContinue
    if ($cmd) { $dotnet = $cmd.Source }
}
if (-not $dotnet) {
    throw "找不到 dotnet。请安装 .NET SDK（本机尝试过 C:\Program Files\dotnet\dotnet.exe）。"
}
Write-Host ("dotnet: " + $dotnet)

$sdkVersion = & $dotnet --version
if ($LASTEXITCODE -ne 0) { throw "dotnet --version 执行失败" }
Write-Host ("SDK 版本: " + $sdkVersion)
Write-Host ""

# ---------- 2. 清理旧输出 ----------
if (Test-Path $dist) {
    Write-Host "清理旧的 dist 目录..."
    Remove-Item $dist -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $dist | Out-Null

# ---------- 3. 发布 ----------
$pubArgs = @(
    'publish', $proj,
    '-c', $Configuration,
    '-r', $Runtime,
    '--self-contained', 'true',
    '-o', $dist,
    '-p:PublishSingleFile=true',
    '-p:IncludeNativeLibrariesForSelfExtract=true',
    '-p:IncludeAllContentForSelfExtract=true',
    '-p:DebugType=None',
    '-p:DebugSymbols=false',
    '-p:EnableWindowsTargeting=true'
)

Write-Host "正在发布（自包含单文件，首次可能需要一两分钟）..."
Write-Host ("  " + $dotnet + " " + ($pubArgs -join ' '))
Write-Host ""

& $dotnet @pubArgs
if ($LASTEXITCODE -ne 0) {
    throw "dotnet publish 失败，退出码 $LASTEXITCODE"
}

# ---------- 4. 校验产物 ----------
$exe = Join-Path $dist 'WheelBridge.exe'
if (-not (Test-Path $exe)) {
    throw "发布完成但没找到 $exe"
}

$sizeMb = [Math]::Round((Get-Item $exe).Length / 1MB, 1)
Write-Host ""
Write-Host "=== 构建成功 ==="
Write-Host ("  可执行文件: " + $exe)
Write-Host ("  体积: " + $sizeMb + " MB（自包含，目标机器不用装 .NET）")
Write-Host ""
Write-Host "运行方式："
Write-Host ("  " + $exe)
Write-Host ("  " + $exe + " --port 27016 --invert")
Write-Host ("  " + $exe + " --no-pad     # 强制键盘兜底")
