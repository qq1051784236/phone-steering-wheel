param([switch]$Revert, [switch]$Quiet)

# ETS2 方向盘手柄参数优化
# 把「相对转向 / 死区 / 转向灵敏度」改成跟手的一比一映射。
# 必须在游戏关闭时运行，改动前会自动备份。

$ErrorActionPreference = 'Stop'
$doc = [Environment]::GetFolderPath('MyDocuments')
$ets2 = Join-Path $doc 'Euro Truck Simulator 2'
$mark = '.bak-手机方向盘'

function Stop-Here([int]$code = 0) {
    if (-not $Quiet) { Read-Host '按回车退出' }
    exit $code
}

if (-not (Test-Path $ets2)) {
    if (-not $Quiet) { Write-Host "没找到 ETS2 配置目录：$ets2" -ForegroundColor Red }
    Stop-Here 1
}

$running = @(Get-Process -Name 'eurotrucks2' -ErrorAction SilentlyContinue)
if ($running.Count -gt 0 -and -not $Revert) {
    if (-not $Quiet) {
        Write-Host '检测到 ETS2 正在运行。' -ForegroundColor Yellow
        Write-Host '游戏退出时会把内存里的设置写回配置文件，现在改会被覆盖。' -ForegroundColor Yellow
        Write-Host '请先退出游戏，再运行本工具。' -ForegroundColor Yellow
    }
    Stop-Here 1
}

$files = @(Get-ChildItem $ets2 -Recurse -Filter 'controls.sii' -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -notlike "*$mark*" })
if ($files.Count -eq 0) {
    if (-not $Quiet) { Write-Host '没找到 controls.sii（可能还没进过游戏存档）' -ForegroundColor Red }
    Stop-Here 1
}

function Get-Value([string]$text, [string]$name) {
    $m = [regex]::Match($text, "constant\s+$name\s+([0-9.\-]+)")
    if ($m.Success) { return $m.Groups[1].Value } else { return '?' }
}

function Set-Value([string]$text, [string]$name, [string]$value) {
    return [regex]::Replace($text, "(constant\s+$name\s+)[0-9.\-]+", "`${1}$value")
}

$changed = 0
foreach ($f in $files) {
    $path = $f.FullName
    $bak = "$path$mark"

    if ($Revert) {
        if (Test-Path $bak) {
            Copy-Item $bak $path -Force
            if (-not $Quiet) { Write-Host "已恢复: $path" -ForegroundColor Green }
            $changed++
        } else {
            if (-not $Quiet) { Write-Host "没有备份，跳过: $path" -ForegroundColor Yellow }
        }
        continue
    }

    $text = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)

    $names = @('c_rsteersens', 'c_steer_func', 'c_steer_dz', 'c_relatsteer', 'c_asteersens')
    $labels = @{
        'c_rsteersens' = '转向灵敏度'
        'c_steer_func' = '非线性转向'
        'c_steer_dz'   = '转向死区'
        'c_relatsteer' = '相对转向'
        'c_asteersens' = '动画灵敏度'
    }
    $before = [ordered]@{}
    foreach ($n in $names) { $before[$n] = Get-Value $text $n }

    if (-not (Test-Path $bak)) { Copy-Item $path $bak -Force }

    $text = Set-Value $text 'c_rsteersens' '1.000000'
    $text = Set-Value $text 'c_steer_func' '0.000000'
    $text = Set-Value $text 'c_steer_dz'   '0.000000'
    $text = Set-Value $text 'c_relatsteer' '0.000000'

    [System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))

    if (-not $Quiet) {
        Write-Host ''
        Write-Host "已修改: $path" -ForegroundColor Green
        Write-Host ("  {0,-12} {1,10}  ->  {2}" -f '项目', '修改前', '修改后') -ForegroundColor DarkGray
        foreach ($n in $names) {
            $after = Get-Value $text $n
            $color = if ($before[$n] -ne $after) { 'Green' } else { 'DarkGray' }
            Write-Host ("  {0,-12} {1,10}  ->  {2}" -f $labels[$n], $before[$n], $after) -ForegroundColor $color
        }
        Write-Host "  备份: $bak" -ForegroundColor DarkGray
    }
    $changed++
}

if (-not $Quiet) {
    if ($Revert) {
        Write-Host "`n已还原 $changed 个配置文件。" -ForegroundColor Cyan
    } else {
        Write-Host ''
        Write-Host '完成。进游戏后不要再动「转向灵敏度 / 非线性转向」这两项。' -ForegroundColor Cyan
        Write-Host '想还原：双击「还原ETS2设置.bat」。' -ForegroundColor DarkGray
    }
}
Stop-Here 0
