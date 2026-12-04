param([switch]$LaunchGame)

$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$exe = Join-Path $root 'dist\WheelBridge.exe'
$repair = Join-Path $root 'tools\repair-vigembus.ps1'

function Pause-Exit([string]$msg, [int]$code) {
    if ($msg) { Write-Host ''; Write-Host $msg -ForegroundColor Red }
    Write-Host ''
    Write-Host '按任意键关闭窗口 ...' -ForegroundColor DarkGray
    $null = $Host.UI.RawUI.ReadKey('NoEcho,IncludeKeyDown')
    exit $code
}

Write-Host ''
Write-Host '  ============================================' -ForegroundColor Cyan
Write-Host '     手机方向盘  ·  一键启动' -ForegroundColor Cyan
Write-Host '  ============================================' -ForegroundColor Cyan
Write-Host ''

if (-not (Test-Path $exe)) {
    Pause-Exit "找不到 $exe`n请确认项目目录完整（dist\WheelBridge.exe）" 1
}

# ---------- 1. 关掉旧实例 ----------
$old = @(Get-Process -Name WheelBridge -ErrorAction SilentlyContinue)
if ($old.Count -gt 0) {
    Write-Host '[1/3] 关闭已在运行的桥接程序 ...' -ForegroundColor Yellow
    $old | Stop-Process -Force
    Start-Sleep -Milliseconds 900
} else {
    Write-Host '[1/3] 没有旧实例' -ForegroundColor DarkGray
}

# ---------- 2. 检查虚拟手柄 ----------
Write-Host '[2/3] 检查虚拟手柄（ViGEmBus）...' -NoNewline
$bus = @(Get-PnpDevice -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -like 'ROOT\SYSTEM\*' -and $_.FriendlyName -like '*Nefarius*' -and $_.Status -eq 'OK' })

if ($bus.Count -gt 0) {
    Write-Host ' 正常' -ForegroundColor Green
} else {
    Write-Host ' 缺失，正在修复' -ForegroundColor Yellow
    Write-Host '      会弹出 UAC 授权框，请点「是」...' -ForegroundColor Yellow
    try {
        Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList @(
            '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$repair`""
        )
    } catch {
        Write-Host '      提权被取消或失败' -ForegroundColor Red
    }
    Start-Sleep -Seconds 2
    $bus = @(Get-PnpDevice -ErrorAction SilentlyContinue |
        Where-Object { $_.InstanceId -like 'ROOT\SYSTEM\*' -and $_.FriendlyName -like '*Nefarius*' -and $_.Status -eq 'OK' })
    if ($bus.Count -gt 0) {
        Write-Host '      修复完成，虚拟手柄可用' -ForegroundColor Green
    } else {
        Write-Host '      修复失败，将以「键盘兜底模式」运行' -ForegroundColor Yellow
        Write-Host '      游戏里请把输入设备改成「键盘」' -ForegroundColor Yellow
    }
}

# ---------- 3. 启动桥接 ----------
Write-Host '[3/3] 启动桥接程序 ...' -NoNewline
$p = Start-Process -FilePath $exe -WorkingDirectory $root -PassThru
Start-Sleep -Seconds 2
if ($p.HasExited) {
    Write-Host ' 启动失败' -ForegroundColor Red
    Pause-Exit "桥接程序启动后立刻退出了，请直接在窗口里运行 $exe 查看原因" 1
}
Write-Host ' 已启动' -ForegroundColor Green

# ---------- 网络信息 ----------
$ips = @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
    Where-Object {
        $_.IPAddress -notlike '127.*' -and
        $_.IPAddress -notlike '169.254.*' -and
        $_.IPAddress -notlike '172.*'
    } | Sort-Object InterfaceAlias)

Write-Host ''
Write-Host '  启动完成，可以开车了' -ForegroundColor Green
Write-Host ''
Write-Host '  手机端：打开「手机方向盘」，同一 Wi-Fi 下会自动搜索到本机'
Write-Host '  连不上时手动填：'
if ($ips.Count -gt 0) {
    foreach ($ip in $ips) {
        Write-Host ("      {0,-16} 端口 27015    [{1}]" -f $ip.IPAddress, $ip.InterfaceAlias) -ForegroundColor Cyan
    }
} else {
    Write-Host '      （没找到局域网地址，请检查是否连着 Wi-Fi / 网线）' -ForegroundColor Yellow
}
Write-Host ''

# ---------- 优化 ETS2 参数（每次启动都做，幂等；游戏在跑就跳过）----------
$ets2Proc = @(Get-Process -Name eurotrucks2 -ErrorAction SilentlyContinue)
if ($ets2Proc.Count -eq 0) {
    $tuner = Join-Path $root 'tools\tune-ets2.ps1'
    if (Test-Path $tuner) {
        Write-Host '  优化 ETS2 转向参数 ...' -NoNewline
        try {
            Start-Process powershell.exe -WindowStyle Hidden -Wait -ArgumentList @(
                '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$tuner`"", '-Quiet'
            )
            Write-Host ' 完成' -ForegroundColor Green
        } catch {
            Write-Host ' 跳过（脚本出错）' -ForegroundColor Yellow
        }
    }
} else {
    Write-Host '  ETS2 正在运行，跳过参数优化' -ForegroundColor Yellow
}

# ---------- 可选：启动游戏 ----------
if ($LaunchGame) {
    Write-Host '  正在启动 Euro Truck Simulator 2 ...' -ForegroundColor Cyan
    Start-Process 'steam://rungameid/227300'
    Write-Host '  进入游戏后：选项 → 控制器 → 选 Xbox 360 Controller' -ForegroundColor DarkGray
    Write-Host ''
}

# ---------- 可选：用 adb 准备手机（USB 调试连着的话）----------
$adbCmd = Get-Command adb.exe -ErrorAction SilentlyContinue
if ($null -eq $adbCmd) {
    $adbCmd = Get-Command adb -ErrorAction SilentlyContinue
}
if ($adbCmd) {
    $devLines = @(& adb devices 2>$null | Select-String -Pattern '^\S+\s+device$' |
        ForEach-Object { ($_.Line -split '\s+')[0] })
    if ($devLines.Count -gt 0) {
        # 优先用 USB 口（不带冒号的就是 USB 序列号）
        $usbDev = $devLines | Where-Object { $_ -notmatch ':' } | Select-Object -First 1
        $dev = if ($usbDev) { $usbDev } else { $devLines[0] }
        $apk = Get-ChildItem (Join-Path $root 'dist\*.apk') -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $installed = @(& adb -s $dev shell pm list packages 2>$null | Select-String 'com\.shbiao\.wheel')
        if ($installed.Count -eq 0 -and $apk) {
            Write-Host "  检测到手机 $dev，正在安装 $($apk.Name) ..." -ForegroundColor Cyan
            & adb -s $dev install -r $apk.FullName 2>&1 | Out-Null
        }
        & adb -s $dev shell am start -n com.shbiao.wheel/.MainActivity 2>&1 | Out-Null
        Write-Host "  已在手机上启动 App（$dev）" -ForegroundColor Green
    }
}
Write-Host ''
Write-Host '  桥接程序在另一个窗口里运行，关闭那个窗口即停止。' -ForegroundColor DarkGray
Write-Host ''
Start-Sleep -Seconds 5
exit 0
