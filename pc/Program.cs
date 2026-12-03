using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using Nefarius.ViGEm.Client.Exceptions;

namespace WheelBridge;

/// <summary>
/// 手机方向盘 · PC 桥接程序主程序。
/// 把手机通过 UDP 发来的方向盘输入（SWI1）转成虚拟 Xbox 360 手柄输入，
/// 并把震动回传（SWR1）与局域网发现（SWD1）做好。
/// </summary>
internal sealed class BridgeApp : IDisposable
{
    private readonly Options _opt;
    private readonly UdpClient _udp;
    private readonly CancellationTokenSource _cts = new CancellationTokenSource();
    private readonly object _outputLock = new object();
    private readonly byte[] _nameBytes;
    private readonly string _displayName;

    private IOutput _output;
    private readonly KeyTaps _keyTaps = new KeyTaps();
    private readonly MouseOutput _mouse = new MouseOutput();
    private Timer? _timer;
    private bool _disposed;
    private int _stopRequested;

    // ---- 与手机通信相关的共享状态（定时器线程 / 收包线程都会访问）----
    private volatile IPEndPoint? _lastEndPoint;
    private volatile uint _echoMs;
    private volatile byte _rumbleL;
    private volatile byte _rumbleR;
    private long _lastPacketTicks;      // Stopwatch 时间戳，0 表示还没收到过包
    private int _timedOut;              // 0=正常，1=已超时回中
    private int _everConnected;
    private int _packetCount;           // 当前统计窗口内的包数
    private int _rate;                  // 包率（包/秒）
    private long _rateWindowStart;

    // ---- 状态行用的快照 ----
    private int _uiSteerPct;
    private int _uiThrPct;
    private int _uiBrkPct;
    private int _uiHandbrake;
    private int _rttMs;

    // ---- RTT 估算：从发出反馈包到收到下一包输入包的时间 ----
    private long _lastFeedbackTicks;
    private double _rttSmoothMs;

    private bool _unknownPacketLogged;
    private long _lastDiscoveryLogTicks;

    private const int TimeoutMs = 800;
    private const int HeartbeatMs = 50;   // 20Hz
    private const int StatusRefreshMs = 50;

    public BridgeApp(Options opt)
    {
        _opt = opt;
        _displayName = opt.ResolveName();
        _nameBytes = Options.EncodeName(_displayName);

        // 先建 UDP，端口占用能尽早报错
        try
        {
            _udp = new UdpClient(new IPEndPoint(IPAddress.Any, opt.Port));
            _udp.Client.ReceiveBufferSize = 64 * 1024;
        }
        catch (SocketException ex)
        {
            throw new InvalidOperationException(
                "无法监听 UDP 端口 " + opt.Port + "（" + ex.SocketErrorCode +
                "）。可能被其他程序占用了，换一个端口试试：--port 27016", ex);
        }

        // 再建输出后端
        _output = CreateOutput(opt.NoPad, out string? fallbackReason);
        if (fallbackReason != null) PrintFallbackNotice(fallbackReason);
    }

    /// <summary>创建输出后端；虚拟手柄失败时自动降级到键盘兜底。</summary>
    private IOutput CreateOutput(bool forceKeyboard, out string? fallbackReason)
    {
        fallbackReason = null;

        if (forceKeyboard)
        {
            fallbackReason = "已指定 --no-pad 参数，强制使用键盘兜底";
            return new KeyboardOutput();
        }

        try
        {
            var pad = new PadOutput();
            pad.RumbleChanged += OnRumbleChanged;
            return pad;
        }
        catch (Exception ex)
        {
            fallbackReason = DescribePadFailure(ex);
            return new KeyboardOutput();
        }
    }

    /// <summary>把虚拟手柄创建失败翻译成人话，方便用户直接照做。</summary>
    private static string DescribePadFailure(Exception ex)
    {
        if (ex is VigemBusNotFoundException)
        {
            return "虚拟手柄不可用：找不到 ViGEmBus 总线设备（VigemBusNotFoundException）。\n" +
                   "        常见原因：ViGEmBus 驱动服务虽然在运行，但缺少 \"Nefarius\\ViGEmBus\\Gen1\" 根枚举设备，\n" +
                   "        多半是驱动没装完整，或者设备实例被移除了。\n" +
                   "        解决办法：用 ViGEmBus 官方安装包重新安装一次（需要管理员权限），再重开本程序。";
        }

        if (ex is VigemBusAccessFailedException)
        {
            return "虚拟手柄不可用：没有权限访问 ViGEmBus 总线（VigemBusAccessFailedException）。\n" +
                   "        请确认 ViGEmBus 服务正在运行，并换用普通用户重新启动本程序。";
        }

        if (ex is DllNotFoundException || ex.InnerException is DllNotFoundException)
        {
            return "虚拟手柄不可用：加载 ViGEmClient 原生库失败（DllNotFoundException）。\n" +
                   "        多半是杀毒软件拦截或临时目录不可写。";
        }

        return "虚拟手柄创建失败：" + ex.GetType().Name + "：" + ex.Message;
    }

    private void OnRumbleChanged(byte largeMotor, byte smallMotor)
    {
        // 左右马达 0~255 原样放进 SWR1 的 rumbleL / rumbleR
        _rumbleL = largeMotor;
        _rumbleR = smallMotor;
    }

    // ================= 启动 / 主循环 =================

    public async Task<int> RunAsync()
    {
        Console.CancelKeyPress += OnCancelKeyPress;
        AppDomain.CurrentDomain.ProcessExit += OnProcessExit;

        PrintBanner();
        PrintNetworkInfo();
        PrintRuntimeInfo();
        Ui.Line("提示：把上面的 IP 和端口 " + _opt.Port + " 填到手机 App 里。");
        Ui.Line("等待手机连接...");

        _rateWindowStart = Stopwatch.GetTimestamp();
        _timer = new Timer(_ => OnTimer(), null, HeartbeatMs, HeartbeatMs);

        try
        {
            while (!_cts.IsCancellationRequested)
            {
                UdpReceiveResult result;
                try
                {
                    result = await _udp.ReceiveAsync(_cts.Token).ConfigureAwait(false);
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                catch (ObjectDisposedException)
                {
                    break;
                }
                catch (SocketException)
                {
                    if (_cts.IsCancellationRequested) break;
                    await Task.Delay(20).ConfigureAwait(false);
                    continue;
                }

                try
                {
                    HandleDatagram(result.Buffer, result.RemoteEndPoint);
                }
                catch (Exception ex)
                {
                    // 单个坏包绝不能把程序搞崩
                    Ui.Line("处理数据包出错（已忽略）：" + ex.Message);
                }
            }
        }
        finally
        {
            Shutdown();
        }

        return 0;
    }

    private void OnCancelKeyPress(object? sender, ConsoleCancelEventArgs e)
    {
        if (Interlocked.Exchange(ref _stopRequested, 1) == 0)
        {
            e.Cancel = true; // 拦下 Ctrl+C，走正常清理流程
            Ui.Line("收到 Ctrl+C，正在断开虚拟手柄并退出...");
            try { _cts.Cancel(); } catch { /* 忽略 */ }
        }
        else
        {
            e.Cancel = false; // 第二次 Ctrl+C 直接强退
        }
    }

    private void OnProcessExit(object? sender, EventArgs e)
    {
        // 关闭控制台窗口时走这里，做一次兜底清理
        try { Shutdown(); } catch { /* 忽略 */ }
    }

    /// <summary>干净退出：停定时器、回中、断开虚拟手柄。重复调用安全。</summary>
    private void Shutdown()
    {
        lock (_outputLock)
        {
            if (_disposed) return;
            _disposed = true;
        }

        try { _timer?.Dispose(); } catch { /* 忽略 */ }
        _timer = null;

        try
        {
            lock (_outputLock)
            {
                try { _output.Neutral(); } catch { /* 忽略 */ }
                try { _output.Dispose(); } catch { /* 忽略 */ }
            }
        }
        catch { /* 忽略 */ }

        try { _udp.Dispose(); } catch { /* 忽略 */ }

        try { _keyTaps.Dispose(); } catch { /* 忽略 */ }
        try { _mouse.Dispose(); } catch { /* 忽略 */ }

        Ui.EndStatus();

        if (_output is PadOutput)
            Ui.Line("虚拟手柄已断开，程序退出。");
        else
            Ui.Line("键盘兜底已释放，程序退出。");
    }

    public void Dispose()
    {
        try { Shutdown(); } catch { /* 忽略 */ }
        try { _cts.Dispose(); } catch { /* 忽略 */ }
        Console.CancelKeyPress -= OnCancelKeyPress;
        AppDomain.CurrentDomain.ProcessExit -= OnProcessExit;
    }

    // ================= 收包处理 =================

    private void HandleDatagram(byte[] buffer, IPEndPoint remote)
    {
        ReadOnlySpan<byte> span = buffer;

        if (Protocol.IsDiscovery(span))
        {
            HandleDiscovery(remote);
            return;
        }

        if (!Protocol.IsInput(span))
        {
            if (!_unknownPacketLogged)
            {
                _unknownPacketLogged = true;
                Ui.Line("收到无法识别的数据包（" + buffer.Length + " 字节，来自 " + remote.Address +
                        "），已忽略。输入包应为 28 字节（v3）且以 SWI1 开头。");
            }
            return;
        }

        InputPacket packet = Protocol.ParseInput(span);
        HandleInput(packet, remote);
    }

    private void HandleInput(InputPacket packet, IPEndPoint remote)
    {
        bool recovered = Interlocked.Exchange(ref _timedOut, 0) == 1;

        _lastEndPoint = new IPEndPoint(remote.Address, remote.Port); // 反馈包发回最后来源地址
        _echoMs = packet.TimeMs;
        Volatile.Write(ref _lastPacketTicks, Stopwatch.GetTimestamp());
        Interlocked.Increment(ref _packetCount);

        if (Volatile.Read(ref _everConnected) == 0)
        {
            Volatile.Write(ref _everConnected, 1);
            Ui.Line("收到第一个输入包，来自 " + remote.Address + ":" + remote.Port + "，已连接。");
        }

        // 用上一包反馈发出到这一包到达的时间估算 RTT（手机端用 echoMs 算的是精确值）
        UpdateRttEstimate();

        WheelState state = MapState(packet);

        Volatile.Write(ref _uiSteerPct, (int)Math.Round(state.Steer / 32767.0 * 100.0));
        Volatile.Write(ref _uiThrPct, (int)Math.Round(Math.Clamp((int)packet.Throttle, 0, 1000) / 10.0));
        Volatile.Write(ref _uiBrkPct, (int)Math.Round(Math.Clamp((int)packet.Brake, 0, 1000) / 10.0));
        Volatile.Write(ref _uiHandbrake, (packet.Buttons & Protocol.BtnHandbrake) != 0 ? 1 : 0);

        if (recovered)
        {
            Ui.Line("恢复");
        }

        // 快捷键（ETS2 功能键）：走键盘通道，和手柄同时工作
        _keyTaps.Update(packet.Keys);

        // 鼠标触摸板：相对移动 + 左右键
        _mouse.Apply(packet.MouseDx, packet.MouseDy, packet.MouseButtons);

        ApplyState(state);

        // 收到输入包立即回一包反馈
        SendFeedback();
        _lastFeedbackTicks = Stopwatch.GetTimestamp();

        RefreshStatus();
    }

    /// <summary>把协议数据映射成手柄/键盘状态。</summary>
    private WheelState MapState(InputPacket packet)
    {
        // ---- 转向：死区 + 线性重标定 + 可选反转 ----
        double raw = packet.Steer / 32767.0;
        if (raw > 1.0) raw = 1.0;
        if (raw < -1.0) raw = -1.0;

        double dz = _opt.Deadzone;
        double normalized;
        if (Math.Abs(raw) <= dz)
        {
            normalized = 0;
        }
        else
        {
            double sign = raw < 0 ? -1.0 : 1.0;
            normalized = sign * (Math.Abs(raw) - dz) / (1.0 - dz);
        }

        if (_opt.Invert) normalized = -normalized;

        short steer = (short)Math.Round(Math.Clamp(normalized, -1.0, 1.0) * 32767.0);

        // ---- 扳机：throttle/brake 先钳制到 0~1000，再 ×255/1000 ----
        int throttle = Math.Clamp((int)packet.Throttle, 0, 1000);
        int brake = Math.Clamp((int)packet.Brake, 0, 1000);
        byte rt = (byte)Math.Round(throttle / 1000.0 * 255.0);
        byte lt = (byte)Math.Round(brake / 1000.0 * 255.0);

        // ---- 按键位图 → XInput 掩码 ----
        ushort b = packet.Buttons;
        ushort xi = 0;
        if ((b & Protocol.BtnHandbrake) != 0) xi |= Protocol.XiA;
        if ((b & Protocol.BtnHorn) != 0) xi |= Protocol.XiB;
        if ((b & Protocol.BtnGearUp) != 0) xi |= Protocol.XiX;
        if ((b & Protocol.BtnGearDown) != 0) xi |= Protocol.XiY;
        if ((b & Protocol.BtnLookLeft) != 0) xi |= Protocol.XiLeftShoulder;
        if ((b & Protocol.BtnLookRight) != 0) xi |= Protocol.XiRightShoulder;
        if ((b & Protocol.BtnReset) != 0) xi |= Protocol.XiBack;
        if ((b & Protocol.BtnPause) != 0) xi |= Protocol.XiStart;

        return new WheelState(steer, rt, lt, xi, b);
    }

    private void HandleDiscovery(IPEndPoint remote)
    {
        byte status = CurrentStatus();
        byte[] reply = Protocol.BuildDiscovery(status, _nameBytes);

        try
        {
            _udp.Send(reply, reply.Length, remote);
        }
        catch (Exception ex)
        {
            Ui.Line("发现包回复失败（" + remote.Address + "）：" + ex.Message);
            return;
        }

        long now = Stopwatch.GetTimestamp();
        if (_lastDiscoveryLogTicks == 0 ||
            Stopwatch.GetElapsedTime(_lastDiscoveryLogTicks, now).TotalMilliseconds > 3000)
        {
            _lastDiscoveryLogTicks = now;
            Ui.Line("收到发现包（" + remote.Address + "），已回复 SWD1 + \"" +
                    _displayName + "\"（" + Protocol.DescribeStatus(status) + "）");
        }
    }

    private void ApplyState(in WheelState state)
    {
        lock (_outputLock)
        {
            if (_disposed) return;
            try
            {
                _output.Apply(state);
            }
            catch (Exception ex)
            {
                // 手柄中途失效（比如驱动被卸载）→ 自动降级到键盘，不崩
                DegradeToKeyboard(ex);
            }
        }
    }

    private void DegradeToKeyboard(Exception ex)
    {
        if (_output.IsKeyboardFallback) return;

        var old = _output;
        _output = new KeyboardOutput();
        try { old.Dispose(); } catch { /* 忽略 */ }

        PrintFallbackNotice("虚拟手柄输出异常：" + ex.Message);
    }

    private void PrintFallbackNotice(string reason)
    {
        Ui.Line("【警告】" + reason);
        Ui.Line("【警告】已切换到键盘兜底模式，功能受限！");
        Ui.Line("        A/D = 左右转向，W = 油门，S = 刹车，空格 = 手刹，E/Q = 升挡/降挡，H = 喇叭");
        Ui.Line("        视角左/右、重置、暂停没有键盘映射，不会生效。");
    }

    // ================= 定时器：心跳 / 超时 / 包率 / 状态行 =================

    private void OnTimer()
    {
        if (_disposed) return;

        try
        {
            _keyTaps.Pump();
            _mouse.Pump();
            CheckTimeout();
            SendFeedback();
            UpdateRate();
            RefreshStatus();
        }
        catch (Exception ex)
        {
            // 定时器回调里抛异常会直接杀掉进程，必须兜住
            Ui.Line("定时任务异常（已忽略）：" + ex.Message);
        }
    }

    /// <summary>连续 800ms 没收到输入包 → 回中并提示一次。</summary>
    private void CheckTimeout()
    {
        long last = Volatile.Read(ref _lastPacketTicks);
        if (last == 0) return; // 还没连上过
        if (Volatile.Read(ref _timedOut) != 0) return;

        double idleMs = Stopwatch.GetElapsedTime(last).TotalMilliseconds;
        if (idleMs < TimeoutMs) return;

        if (Interlocked.CompareExchange(ref _timedOut, 1, 0) != 0) return;

        try { _keyTaps.ReleaseAll(); } catch { /* 忽略 */ }
        try { _mouse.ReleaseAll(); } catch { /* 忽略 */ }

        lock (_outputLock)
        {
            try { _output.Neutral(); } catch (Exception ex) { DegradeToKeyboard(ex); }
            Volatile.Write(ref _uiSteerPct, 0);
            Volatile.Write(ref _uiThrPct, 0);
            Volatile.Write(ref _uiBrkPct, 0);
            Volatile.Write(ref _uiHandbrake, 0);
        }

        Ui.Line("输入超时，已回中");
        RefreshStatus(force: true);
    }

    /// <summary>20Hz 心跳 + 收到输入包时立即调用：向最后来源地址回 SWR1。</summary>
    private void SendFeedback()
    {
        IPEndPoint? ep = _lastEndPoint;
        if (ep == null) return;

        byte[] packet = Protocol.BuildFeedback(CurrentStatus(), _rumbleL, _rumbleR, _echoMs);
        try
        {
            _udp.Send(packet, packet.Length, ep);
        }
        catch (ObjectDisposedException)
        {
            // 正在退出，忽略
        }
        catch (SocketException)
        {
            // 手机不可达之类的瞬时错误，忽略
        }
        catch (Exception ex)
        {
            Ui.Line("发送反馈包失败（已忽略）：" + ex.Message);
        }
    }

    private void UpdateRate()
    {
        long now = Stopwatch.GetTimestamp();
        double ms = Stopwatch.GetElapsedTime(_rateWindowStart, now).TotalMilliseconds;
        if (ms < 1000) return;

        int count = Interlocked.Exchange(ref _packetCount, 0);
        Volatile.Write(ref _rate, (int)Math.Round(count * 1000.0 / ms));
        _rateWindowStart = now;
    }

    /// <summary>估算 RTT：从上一包反馈发出，到这一包输入到达的间隔。</summary>
    private void UpdateRttEstimate()
    {
        long prev = _lastFeedbackTicks;
        if (prev == 0) return;

        double ms = Stopwatch.GetElapsedTime(prev).TotalMilliseconds;
        if (ms < 0 || ms > 1000) return; // 太久没发包，不算

        _rttSmoothMs = _rttSmoothMs <= 0 ? ms : _rttSmoothMs * 0.8 + ms * 0.2;
        Volatile.Write(ref _rttMs, (int)Math.Round(_rttSmoothMs));
    }

    private byte CurrentStatus()
    {
        byte status = Protocol.StatusRunning;
        if (_output.IsPad) status |= Protocol.StatusPadReady;
        if (_output.IsKeyboardFallback) status |= Protocol.StatusKeyboard;
        return status;
    }

    private void RefreshStatus(bool force = false)
    {
        if (_lastEndPoint == null) return;

        string text = BuildStatusLine();
        if (text.Length == 0) return;
        Ui.Status(text, force);
    }

    private string BuildStatusLine()
    {
        IPEndPoint? ep = _lastEndPoint;
        if (ep == null) return string.Empty;

        int steer = Volatile.Read(ref _uiSteerPct);
        string steerText = steer > 0 ? "+" + steer.ToString() : steer.ToString();
        bool handbrake = Volatile.Read(ref _uiHandbrake) != 0;

        string line =
            "已连接 " + ep.Address +
            " | 转向 " + steerText + "%" +
            " | 油门 " + Volatile.Read(ref _uiThrPct) + "%" +
            " | 刹车 " + Volatile.Read(ref _uiBrkPct) + "%" +
            " | 手刹 " + (handbrake ? "开" : "-") +
            " | 包率 " + Volatile.Read(ref _rate) + "/s" +
            " | RTT " + Volatile.Read(ref _rttMs) + "ms";

        if (Volatile.Read(ref _timedOut) != 0) line += " | 已回中";

        return line;
    }

    // ================= 启动信息 =================

    private void PrintBanner()
    {
        Ui.Line("============================================================");
        Ui.Line("  手机方向盘 · PC 桥接程序（UDP → 虚拟 Xbox 360 手柄）");
        Ui.Line("============================================================");
    }

    private void PrintNetworkInfo()
    {
        var items = new List<(IPAddress Address, string Name, bool Likely)>();

        try
        {
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

                foreach (UnicastIPAddressInformation ua in ni.GetIPProperties().UnicastAddresses)
                {
                    IPAddress ip = ua.Address;
                    if (ip.AddressFamily != AddressFamily.InterNetwork) continue;
                    if (IPAddress.IsLoopback(ip)) continue;

                    bool apipa = ip.ToString().StartsWith("169.254.", StringComparison.Ordinal);
                    bool hasGateway = ni.GetIPProperties().GatewayAddresses.Count > 0;
                    string n = ni.Name;
                    bool virtualName =
                        n.IndexOf("vEthernet", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("Virtual", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("VMware", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("VirtualBox", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("Hyper-V", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("TAP", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        n.IndexOf("WSL", StringComparison.OrdinalIgnoreCase) >= 0;
                    bool likely = !apipa && !virtualName && hasGateway &&
                                  (ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet ||
                                   ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 ||
                                   ni.NetworkInterfaceType == NetworkInterfaceType.GigabitEthernet);
                    items.Add((ip, ni.Name, likely));
                }
            }
        }
        catch (Exception ex)
        {
            Ui.Line("枚举网卡失败：" + ex.Message);
        }

        // 真实网卡（以太网/WLAN）排前面，虚拟网卡排后面
        items.Sort((a, b) => a.Likely == b.Likely ? 0 : (a.Likely ? -1 : 1));

        Ui.Line("本机可用局域网 IPv4：");
        if (items.Count == 0)
        {
            Ui.Line("  （没有找到可用的 IPv4 地址，请检查网络连接）");
        }
        else
        {
            bool marked = false;
            foreach (var item in items)
            {
                string suffix = string.Empty;
                if (item.Likely && !marked)
                {
                    suffix = "  ← 手机优先填这个";
                    marked = true;
                }
                Ui.Line("  " + item.Address.ToString().PadRight(16) + " (" + item.Name + ")" + suffix);
            }
        }
        Ui.Line(string.Empty);
    }

    private void PrintRuntimeInfo()
    {
        Ui.Line("监听端口：" + _opt.Port + "（UDP）");
        Ui.Line("虚拟手柄：" + _output.DisplayName);
        Ui.Line("发现名字：" + _displayName + "（" + _nameBytes.Length + " 字节 UTF-8）");
        Ui.Line("转向死区：" + (_opt.Deadzone * 100).ToString("0.#") + "%   转向方向：" +
                (_opt.Invert ? "已反转" : "正常"));

        if (_output.IsKeyboardFallback)
        {
            Ui.Line("当前模式：【键盘兜底模式】功能受限，不是真正的虚拟手柄。");
        }
        else
        {
            Ui.Line("当前模式：虚拟 Xbox 360 手柄（ViGEmBus）");
        }
    }
}

internal static class Program
{
    private static async Task<int> Main(string[] args)
    {
        // 让中文在重定向到文件/管道时也是 UTF-8，避免乱码
        try { Console.OutputEncoding = new UTF8Encoding(false); } catch { /* 忽略 */ }

        Options opt;
        try
        {
            opt = Options.Parse(args);
        }
        catch (OptionException ex)
        {
            Ui.Line("参数错误：" + ex.Message);
            Ui.Line(string.Empty);
            Ui.Line(Options.Usage);
            return 2;
        }

        if (opt.Help)
        {
            Ui.Line(Options.Usage);
            return 0;
        }

        BridgeApp app;
        try
        {
            app = new BridgeApp(opt);
        }
        catch (Exception ex)
        {
            Ui.Line("启动失败：" + ex.Message);
            return 3;
        }

        using (app)
        {
            return await app.RunAsync().ConfigureAwait(false);
        }
    }
}
