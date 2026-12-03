$ErrorActionPreference = 'Stop'
$root = "$env:LOCALAPPDATA\AndroidBuild"
$dl = "$root\dl"
$sdk = "$root\sdk"
New-Item -ItemType Directory -Force -Path $dl, "$sdk\cmdline-tools" | Out-Null

$jdkHome = (Get-ChildItem "$root\jdk" -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'bin\javac.exe') } |
    Select-Object -First 1).FullName
if (-not $jdkHome) { throw '缺少 JDK' }
$env:JAVA_HOME = $jdkHome
$env:PATH = "$jdkHome\bin;$env:PATH"
Write-Output "JAVA_HOME=$jdkHome"

$zip = "$dl\cmdtools.zip"
$sm = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"
if (-not (Test-Path $sm)) {
    Write-Output '下载 cmdline-tools ...'
    & curl.exe -L -s -S --ssl-no-revoke --max-time 1800 -o $zip 'https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip'
    if ($LASTEXITCODE -ne 0) { throw "cmdline-tools 下载失败 curl=$LASTEXITCODE" }
    Write-Output ("cmdline-tools 大小 {0:N1} MB" -f ((Get-Item $zip).Length / 1MB))
    $tmp = "$sdk\cmdline-tools\_tmp"
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    & tar.exe -xf $zip -C $tmp
    if ($LASTEXITCODE -ne 0) { throw '解压失败' }
    Remove-Item "$sdk\cmdline-tools\latest" -Recurse -Force -ErrorAction SilentlyContinue
    Move-Item (Join-Path $tmp 'cmdline-tools') "$sdk\cmdline-tools\latest"
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Output 'cmdline-tools 就绪'

$lic = "$sdk\licenses"
New-Item -ItemType Directory -Force -Path $lic | Out-Null
[System.IO.File]::WriteAllText("$lic\android-sdk-license",
    "24333f8a63b6825ea9c5514f83c2829b004d1fee`nd56f5187479451eabf01fb78af6dfcb131a6481e`n")
[System.IO.File]::WriteAllText("$lic\android-sdk-preview-license",
    "84831b9409646a918e30573bab4c9c91346d8abd`n")

Write-Output '安装 build-tools / platform ...'
$out = & $sm --sdk_root="$sdk" 'platform-tools' 'build-tools;35.0.0' 'platforms;android-35' 2>&1 | Out-String
Write-Output $out

Write-Output '=== 校验 ==='
foreach ($f in @("$sdk\build-tools\35.0.0\aapt2.exe",
                 "$sdk\build-tools\35.0.0\d8.bat",
                 "$sdk\build-tools\35.0.0\zipalign.exe",
                 "$sdk\build-tools\35.0.0\apksigner.bat",
                 "$sdk\platforms\android-35\android.jar")) {
    "{0}  {1}" -f (Test-Path $f), $f
}
Write-Output 'DONE'
