$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$root = "$env:LOCALAPPDATA\AndroidBuild"
$dl = "$root\dl"
New-Item -ItemType Directory -Force -Path $dl | Out-Null

function Log($m) { Write-Output ("[{0}] {1}" -f (Get-Date -Format 'HH:mm:ss'), $m) }

# ---------- 1. JDK 17 ----------
$jdkZip = "$dl\jdk17.zip"
if (-not (Test-Path "$root\jdk")) {
    if (-not (Test-Path $jdkZip)) {
        Log "下载 JDK 17 ..."
        Invoke-WebRequest 'https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip' -OutFile $jdkZip -UseBasicParsing
    }
    Log ("JDK 大小 {0:N1} MB" -f ((Get-Item $jdkZip).Length / 1MB))
    New-Item -ItemType Directory -Force -Path "$root\jdk" | Out-Null
    tar -xf $jdkZip -C "$root\jdk"
    if ($LASTEXITCODE -ne 0) { throw "JDK 解压失败" }
}
$jdkHome = (Get-ChildItem "$root\jdk" -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'bin\javac.exe') } | Select-Object -First 1).FullName
if (-not $jdkHome) { throw "未找到 JDK 目录" }
Log "JAVA_HOME = $jdkHome"

# ---------- 2. cmdline-tools ----------
$cmdZip = "$dl\cmdtools.zip"
$cmdDir = "$root\sdk\cmdline-tools\latest"
if (-not (Test-Path "$cmdDir\bin\sdkmanager.bat")) {
    if (-not (Test-Path $cmdZip)) {
        Log "下载 Android cmdline-tools ..."
        Invoke-WebRequest 'https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip' -OutFile $cmdZip -UseBasicParsing
    }
    $tmp = "$root\sdk\cmdline-tools\_tmp"
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    tar -xf $cmdZip -C $tmp
    if ($LASTEXITCODE -ne 0) { throw "cmdline-tools 解压失败" }
    Remove-Item $cmdDir -Recurse -Force -ErrorAction SilentlyContinue
    Move-Item (Join-Path $tmp 'cmdline-tools') $cmdDir
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
    Log "cmdline-tools 就绪"
}

# ---------- 3. licenses ----------
$licDir = "$root\sdk\licenses"
New-Item -ItemType Directory -Force -Path $licDir | Out-Null
Set-Content "$licDir\android-sdk-license" "24333f8a63b6825ea9c5514f83c2829b004d1fee`nd56f5187479451eabf01fb78af6dfcb131a6481e`n" -NoNewline
Set-Content "$licDir\android-sdk-preview-license" "84831b9409646a918e30573bab4c9c91346d8abd`n" -NoNewline

# ---------- 4. sdkmanager: build-tools + platform ----------
$env:JAVA_HOME = $jdkHome
$env:PATH = "$jdkHome\bin;$env:PATH"
$sdkmanager = "$cmdDir\bin\sdkmanager.bat"
$packages = @('build-tools;35.0.0', 'platforms;android-35', 'platform-tools')
$need = @()
foreach ($p in $packages) {
    $probe = & $sdkmanager --sdk_root="$root\sdk" --list_installed 2>&1 | Out-String
    if ($probe -notmatch [regex]::Escape($p)) { $need += $p }
}
if ($need.Count -gt 0) {
    Log ("安装: " + ($need -join ', '))
    $out = & $sdkmanager --sdk_root="$root\sdk" @need 2>&1 | Out-String
    Write-Output $out
} else {
    Log "SDK 组件已齐"
}

Log "=== 校验 ==="
foreach ($f in @("$root\sdk\build-tools\35.0.0\aapt2.exe", "$root\sdk\build-tools\35.0.0\d8.bat", "$root\sdk\build-tools\35.0.0\zipalign.exe", "$root\sdk\build-tools\35.0.0\apksigner.bat", "$root\sdk\platforms\android-35\android.jar")) {
    "{0}  {1}" -f (Test-Path $f), $f
}
Log "DONE"
