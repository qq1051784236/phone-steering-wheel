# ViGEmBus 虚拟总线设备节点修复（可靠版）
#
# 背景：ViGEmBus 的驱动服务和 .sys 文件都在，但缺少 ROOT 枚举的"设备节点"时，
#       任何程序调用 vigem_connect 都会失败（VigemBusNotFoundException）。
# 正确做法：用官方安装包自带的 nefconw.exe --create-device-node 建一个 ROOT 虚拟设备。
#
# 用法：右键「使用 PowerShell 运行」即可，脚本会自己请求管理员权限。

$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)

function Test-Admin {
    (New-Object Security.Principal.WindowsPrincipal(
        [Security.Principal.WindowsIdentity]::GetCurrent())).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

if (-not (Test-Admin)) {
    Write-Host '需要管理员权限，正在请求提权（请在 UAC 弹窗点「是」）...' -ForegroundColor Yellow
    Start-Process powershell.exe -Verb RunAs -ArgumentList @(
        '-NoProfile', '-ExecutionPolicy', 'Bypass', '-NoExit', '-File', "`"$PSCommandPath`""
    )
    exit
}

Write-Host '=== ViGEmBus 设备节点修复 ===' -ForegroundColor Cyan

$instDir = 'C:\Program Files\Nefarius Software Solutions\ViGEm Bus Driver'
$nefcon = Join-Path $instDir 'nefconw.exe'
$hwid = 'Nefarius\ViGEmBus\Gen1'
$classGuid = '{4D36E97D-E325-11CE-BFC1-08002BE10318}'   # System 类

# 1) 已经有可用设备就直接结束
$existing = @(Get-PnpDevice -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -like 'ROOT\SYSTEM\*' -and $_.FriendlyName -like '*Nefarius*' -and $_.Status -eq 'OK' })
if ($existing.Count -gt 0) {
    Write-Host '已经存在可用的 ViGEmBus 设备节点：' -ForegroundColor Green
    $existing | Select-Object Status, FriendlyName, InstanceId | Format-Table -AutoSize | Out-String | Write-Host
    Write-Host '直接运行 WheelBridge.exe 即可。' -ForegroundColor Green
    Start-Sleep -Seconds 4
    exit
}

# 2) 没有就装驱动包（nefconw 随官方安装包一起装）
if (-not (Test-Path $nefcon)) {
    $setup = Join-Path (Split-Path $PSScriptRoot -Parent) 'tools\ViGEmBus_1.22.0_setup.exe'
    Write-Host '未找到 nefconw.exe，说明 ViGEmBus 安装包没装过。' -ForegroundColor Yellow
    if (Test-Path $setup) {
        Write-Host "正在启动官方安装包（请点「下一步」完成安装）：$setup"
        Start-Process $setup -Verb RunAs -Wait
    } else {
        Write-Host '也找不到安装包，请先下载 ViGEmBus 1.22.0 安装包再运行本脚本。' -ForegroundColor Red
        Start-Sleep -Seconds 6
        exit
    }
    if (-not (Test-Path $nefcon)) {
        Write-Host '安装后仍未找到 nefconw.exe，请手动检查安装是否成功。' -ForegroundColor Red
        Start-Sleep -Seconds 6
        exit
    }
}

# 3) 创建 ROOT 设备节点
Write-Host '正在创建设备节点（nefconw --create-device-node）...'
$log = Join-Path $env:TEMP 'nefcon-create.log'
& $nefcon --create-device-node --hardware-id $hwid --class-name System --class-guid $classGuid --verbose --default-log-file=$log
$code = $LASTEXITCODE
Write-Host "nefconw 退出码: $code"
if (Test-Path $log) {
    Write-Host '--- nefconw 日志 ---'
    Get-Content $log -Encoding UTF8 | Select-Object -Last 15 | Write-Host
}

Start-Sleep -Seconds 3

# 4) 验证
$dev = @(Get-PnpDevice -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -like 'ROOT\SYSTEM\*' -and $_.FriendlyName -like '*Nefarius*' -and $_.Status -eq 'OK' })
Write-Host ''
if ($dev.Count -gt 0) {
    Write-Host '修复成功，设备节点已就绪：' -ForegroundColor Green
    $dev | Select-Object Status, FriendlyName, InstanceId | Format-Table -AutoSize | Out-String | Write-Host
    Write-Host '现在重新打开 WheelBridge.exe，应显示「虚拟手柄：已创建」。' -ForegroundColor Green
} else {
    Write-Host '仍未创建成功。可尝试：设置 → 更新与安全 → 恢复 → 重启；或重装 ViGEmBus 后再运行本脚本。' -ForegroundColor Red
}
Start-Sleep -Seconds 5
