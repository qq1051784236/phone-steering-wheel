<#
.SYNOPSIS
    手机方向盘 · PC 端测试发送脚本
    用 UDP 给 WheelBridge 发模拟输入包（SWI1），用于复现验证。

.DESCRIPTION
    兼容 PowerShell 5.1。

    模式：
      sweep     转向从 -32767 扫到 32767，油门 0 → 1000 → 0（默认）
      buttons   依次按下 8 个按键位，每个持续 1 秒
      timeout   发 1 秒包后停发，用于验证 800ms 失联回中
      zero      连发 3 帧全零包
      discover  发 4 字节 SWD1 广播，并接收 PC 的 SWD1 回复

.EXAMPLE
    .\test-send.ps1
    .\test-send.ps1 -Target 192.168.31.189 -Seconds 8
    .\test-send.ps1 -Mode timeout
    .\test-send.ps1 -Mode discover
#>
[CmdletBinding()]
param(
    [string]$Target = "127.0.0.1",
    [int]$Port = 27015,
    [int]$Hz = 60,
    [double]$Seconds = 6,
    [ValidateSet("sweep", "buttons", "timeout", "zero", "discover")]
    [string]$Mode = "sweep",
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

# ---------------- 协议常量（见 docs/protocol.md） ----------------
$BTN_HANDBRAKE = 0x0001
$BTN_HORN      = 0x0002
$BTN_GEARUP    = 0x0004
$BTN_GEARDOWN  = 0x0008
$BTN_LOOKLEFT  = 0x0010
$BTN_LOOKRIGHT = 0x0020
$BTN_RESET     = 0x0040
$BTN_PAUSE     = 0x0080

$script:Seq = [uint32]0
$script:Watch = [System.Diagnostics.Stopwatch]::StartNew()
$script:Sent = 0

function Get-TimeMs {
    # 模拟手机 elapsedRealtime() 的低 32 位
    return [uint32]($script:Watch.ElapsedMilliseconds -band 0x7FFFFFFF)
}

function New-InputPacket {
    param(
        [int16]$Steer,
        [uint16]$Throttle,
        [uint16]$Brake,
        [uint16]$Buttons
    )

    $p = New-Object byte[] 20
    [System.Text.Encoding]::ASCII.GetBytes("SWI1").CopyTo($p, 0)
    [BitConverter]::GetBytes([uint32]$script:Seq).CopyTo($p, 4)
    [BitConverter]::GetBytes([int16]$Steer).CopyTo($p, 8)
    [BitConverter]::GetBytes([uint16]$Throttle).CopyTo($p, 10)
    [BitConverter]::GetBytes([uint16]$Brake).CopyTo($p, 12)
    [BitConverter]::GetBytes([uint16]$Buttons).CopyTo($p, 14)
    [BitConverter]::GetBytes([uint32](Get-TimeMs)).CopyTo($p, 16)

    # 注意：协议文档表格里把 offset 18、长度 2 标成 reserved，
    # 但 timeMs 是 uint32 占 16~19，两者重叠；20 字节正好等于
    # 4+4+2+2+2+2+4，所以 18~19 已经是 timeMs 的高 16 位，不能再写 0，
    # 否则会把时间戳截断，导致 PC 回显的 echoMs 不对、手机算 RTT 出错。

    $script:Seq = [uint32](($script:Seq + 1) -band 0xFFFFFFFF)
    return $p
}

# 精确按频率发送一包（PS 5.1 的 Start-Sleep 精度约 15ms，这里用忙等补齐）
function Wait-NextTick {
    param([long]$TargetMs)
    while ($true) {
        $left = $TargetMs - $script:Watch.ElapsedMilliseconds
        if ($left -le 0) { break }
        if ($left -gt 3) {
            Start-Sleep -Milliseconds ([int]($left - 2))
        } else {
            [System.Threading.Thread]::Sleep(0)
        }
    }
}

function Send-Packet {
    param([byte[]]$Packet, [System.Net.Sockets.UdpClient]$Udp, [System.Net.IPEndPoint]$Endpoint)
    # 必须用带 EndPoint 的重载，否则会报"非连接套接字不允许该操作"
    [void]$Udp.Send($Packet, $Packet.Length, $Endpoint)
    $script:Sent++
}

# ---------------- 发现包模式 ----------------
function Invoke-Discover {
    Write-Host ("=== 发现包测试：向 {0}:{1} 发送 4 字节 SWD1 ===" -f $Target, $Port)

    $udp = New-Object System.Net.Sockets.UdpClient
    $udp.Client.ReceiveTimeout = 2000
    $udp.EnableBroadcast = $true

    $payload = [System.Text.Encoding]::ASCII.GetBytes("SWD1")
    $ep = New-Object System.Net.IPEndPoint ([System.Net.IPAddress]::Parse($Target)), $Port

    [void]$udp.Send($payload, $payload.Length, $ep)
    Write-Host "已发送 SWD1，等待回复（最多 2 秒）..."

    $remote = New-Object System.Net.IPEndPoint ([System.Net.IPAddress]::Any), 0
    try {
        $reply = $udp.Receive([ref]$remote)
    } catch {
        Write-Host ("[失败] 没收到回复：" + $_.Exception.Message)
        $udp.Close()
        exit 1
    }
    $udp.Close()

    $magic = [System.Text.Encoding]::ASCII.GetString($reply, 0, 4)
    $status = $reply[4]
    $nameLen = $reply.Length - 5
    $name = ""
    if ($nameLen -gt 0) {
        $name = [System.Text.Encoding]::UTF8.GetString($reply, 5, $nameLen)
    }

    Write-Host ("收到回复：" + $reply.Length + " 字节，来自 " + $remote)
    Write-Host ("  magic  = " + $magic + "  (期望 SWD1)")
    Write-Host ("  status = 0x{0:X2}  (bit0 手柄已创建={1}, bit1 键盘兜底={2}, bit2 运行中={3})" -f `
        $status, [int](($status -band 1) -ne 0), [int](($status -band 2) -ne 0), [int](($status -band 4) -ne 0))
    Write-Host ("  name   = """ + $name + """  (" + [System.Text.Encoding]::UTF8.GetByteCount($name) + " 字节 UTF-8)")

    # 十六进制转储，方便核对字节布局
    $hex = ($reply | ForEach-Object { $_.ToString("X2") }) -join ' '
    Write-Host ("  原始字节: " + $hex)

    if ($magic -eq "SWD1") {
        Write-Host "[成功] 发现包回复符合协议"
        exit 0
    } else {
        Write-Host "[失败] magic 不对"
        exit 1
    }
}

# ---------------- 主流程 ----------------
if ($Mode -eq "discover") {
    Invoke-Discover
}

Write-Host ("=== 目标 {0}:{1}   模式 {2}   频率 {3}Hz   时长 {4}s ===" -f $Target, $Port, $Mode, $Hz, $Seconds)
if ($Seconds -le 0) { throw "-Seconds 必须大于 0" }
if ($Hz -le 0 -or $Hz -gt 500) { throw "-Hz 必须在 1~500 之间" }

$udp = New-Object System.Net.Sockets.UdpClient
$ep = New-Object System.Net.IPEndPoint ([System.Net.IPAddress]::Parse($Target)), $Port

# 按模式准备一个"总时长内的状态生成函数"
$totalMs = [long]($Seconds * 1000)
$startMs = $script:Watch.ElapsedMilliseconds
$periodMs = 1000.0 / $Hz

$nextTick = 0.0
$lastReport = -1
$stopLoop = $false

try {
    while ($true) {
        $nowMs = $script:Watch.ElapsedMilliseconds - $startMs
        if ($nowMs -ge $totalMs) { break }
        if ($stopLoop) { break }

        $t = $nowMs / $totalMs   # 0..1 进度

        $steer = 0
        $throttle = 0
        $brake = 0
        $buttons = 0
        $label = ""

        switch ($Mode) {
            "sweep" {
                # 阶段1：转向 -32767 → 32767
                # 阶段2：油门 0 → 1000
                # 阶段3：油门 1000 → 0，同时刹车 0 → 1000
                # 阶段4：全部归零
                if ($t -lt 0.35) {
                    $k = $t / 0.35
                    $steer = [int16][Math]::Round(-32767 + 65534 * $k)
                    $label = "转向扫描"
                } elseif ($t -lt 0.55) {
                    $steer = 32767
                    $k = ($t - 0.35) / 0.20
                    $throttle = [uint16][Math]::Round(1000 * $k)
                    $label = "油门 0→1000"
                } elseif ($t -lt 0.75) {
                    $k = ($t - 0.55) / 0.20
                    $steer = [int16][Math]::Round(32767 - 65534 * $k)
                    $throttle = [uint16][Math]::Round(1000 * (1 - $k))
                    $brake = [uint16][Math]::Round(1000 * $k)
                    $label = "油门 1000→0 / 刹车 0→1000"
                } elseif ($t -lt 0.85) {
                    $steer = -32767
                    $label = "左满舵"
                } else {
                    $label = "归零"
                }
            }
            "buttons" {
                # 8 个按键位，每个占 1/8 时长
                $idx = [int][Math]::Floor($t * 8)
                if ($idx -gt 7) { $idx = 7 }
                $buttons = [uint16](1 -shl $idx)
                $steer = [int16]0
                $throttle = [uint16]300
                $label = "按键位 " + $idx
            }
            "timeout" {
                if ($t -lt 0.5) {
                    $steer = [int16]20000
                    $throttle = [uint16]800
                    $label = "先发半程，然后停发"
                } else {
                    # 注意：这里不能用 break，break 只会跳出 switch，所以用标志位
                    $stopLoop = $true
                }
            }
            "zero" {
                $label = "全零"
            }
        }

        $packet = New-InputPacket -Steer $steer -Throttle $throttle -Brake $brake -Buttons $buttons
        Send-Packet -Packet $packet -Udp $udp -Endpoint $ep

        # 每秒汇报一次实际发出去的值
        $sec = [int]($nowMs / 1000)
        if (-not $Quiet -and $sec -ne $lastReport) {
            $lastReport = $sec
            Write-Host ("  [{0,4} ms] seq={1,6} 转向={2,7} 油门={3,4} 刹车={4,4} 按键=0x{5:X4}  {6}" -f `
                $nowMs, ($script:Seq - 1), $steer, $throttle, $brake, $buttons, $label)
        }

        # 按固定频率推进
        $nextTick += $periodMs
        Wait-NextTick -TargetMs ([long]($startMs + $nextTick))
    }
}
finally {
    $udp.Close()
}

$elapsed = ($script:Watch.ElapsedMilliseconds - $startMs)
$rate = 0
if ($elapsed -gt 0) { $rate = [Math]::Round($script:Sent * 1000.0 / $elapsed, 1) }
Write-Host ("=== 发送完成：{0} 包 / {1} ms （实际 {2} 包/秒）===" -f $script:Sent, $elapsed, $rate)

if ($Mode -eq "timeout") {
    Write-Host "已停止发送，请观察 PC 端是否在 800ms 后打印「输入超时，已回中」。"
    Start-Sleep -Seconds 2
    Write-Host "提示：再跑一次不带 -Mode timeout 的发送，可验证「恢复」提示。"
}
