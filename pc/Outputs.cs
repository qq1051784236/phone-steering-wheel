using System.Runtime.InteropServices;
using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;

namespace WheelBridge;

/// <summary>
/// 一次要输出给系统的控制状态（已经过死区/反转处理）。
/// </summary>
internal readonly struct WheelState : IEquatable<WheelState>
{
    /// <summary>左摇杆 X，-32767..32767。</summary>
    public readonly short Steer;

    /// <summary>右扳机 RT，0..255（油门）。</summary>
    public readonly byte RightTrigger;

    /// <summary>左扳机 LT，0..255（刹车）。</summary>
    public readonly byte LeftTrigger;

    /// <summary>XInput 按键掩码（手柄用）。</summary>
    public readonly ushort Buttons;

    /// <summary>协议原始按键位图（键盘兜底用）。</summary>
    public readonly ushort RawButtons;

    public WheelState(short steer, byte rightTrigger, byte leftTrigger, ushort buttons, ushort rawButtons)
    {
        Steer = steer;
        RightTrigger = rightTrigger;
        LeftTrigger = leftTrigger;
        Buttons = buttons;
        RawButtons = rawButtons;
    }

    /// <summary>回中状态：摇杆、扳机归零，按键全松。</summary>
    public static WheelState Neutral => new WheelState(0, 0, 0, 0, 0);

    public bool Equals(WheelState other) =>
        Steer == other.Steer &&
        RightTrigger == other.RightTrigger &&
        LeftTrigger == other.LeftTrigger &&
        Buttons == other.Buttons &&
        RawButtons == other.RawButtons;

    public override bool Equals(object? obj) => obj is WheelState s && Equals(s);

    public override int GetHashCode() => HashCode.Combine(Steer, RightTrigger, LeftTrigger, Buttons, RawButtons);
}

/// <summary>输出后端：虚拟手柄或键盘兜底。</summary>
internal interface IOutput : IDisposable
{
    /// <summary>显示用名字。</summary>
    string DisplayName { get; }

    /// <summary>是否是真的虚拟手柄。</summary>
    bool IsPad { get; }

    /// <summary>是否是键盘兜底模式。</summary>
    bool IsKeyboardFallback { get; }

    /// <summary>把状态推给系统。</summary>
    void Apply(in WheelState state);

    /// <summary>全部归零 / 松开所有按键。</summary>
    void Neutral();
}

/// <summary>
/// ViGEm 虚拟 Xbox 360 手柄输出。
/// 创建失败（例如 ViGEmBus 驱动缺失）时构造函数会抛出异常，由调用方降级到键盘兜底。
/// </summary>
internal sealed class PadOutput : IOutput
{
    private readonly ViGEmClient _client;
    private readonly IXbox360Controller _pad;
    private readonly object _sync = new object();

    private WheelState _last;
    private bool _hasLast;
    private bool _connected;
    private bool _disposed;

    /// <summary>ViGEm 震动回调：左右马达 0~255。</summary>
    public event Action<byte, byte>? RumbleChanged;

    public string DisplayName => "Xbox 360 Controller for Windows（ViGEmBus 虚拟手柄）";

    public bool IsPad => true;

    public bool IsKeyboardFallback => false;

    public PadOutput()
    {
        // 连不上 ViGEmBus 时这里会抛 VigemBusNotFoundException 等异常
        _client = new ViGEmClient();
        IXbox360Controller? pad = null;
        try
        {
            pad = _client.CreateXbox360Controller();
            pad.AutoSubmitReport = false; // 我们自己控制提交时机，一帧一包
            pad.FeedbackReceived += OnFeedbackReceived;
            pad.Connect();
        }
        catch
        {
            // 创建到一半失败，尽量回收，避免残留句柄
            if (pad != null)
            {
                try { pad.FeedbackReceived -= OnFeedbackReceived; } catch { /* 忽略 */ }
                try { pad.Disconnect(); } catch { /* 忽略 */ }
            }
            try { _client.Dispose(); } catch { /* 忽略 */ }
            throw;
        }

        _pad = pad;
        _connected = true;

        // 先提交一次全零，避免游戏读到未初始化状态
        try { Apply(WheelState.Neutral); } catch { /* 忽略 */ }
    }

    private void OnFeedbackReceived(object? sender, Xbox360FeedbackReceivedEventArgs e)
    {
        // 注意：这里跑在 ViGEm 的线程上，只记录数据，不要调用 any 手柄方法
        byte l = e.LargeMotor;
        byte r = e.SmallMotor;
        try { RumbleChanged?.Invoke(l, r); } catch { /* 回调里绝不抛异常 */ }
    }

    public void Apply(in WheelState state)
    {
        lock (_sync)
        {
            if (!_connected || _disposed) return;
            if (_hasLast && _last.Equals(state)) return; // 状态没变就不重复提交

            _pad.SetAxisValue(Xbox360Axis.LeftThumbX, state.Steer);
            _pad.SetAxisValue(Xbox360Axis.LeftThumbY, 0); // 协议规定左摇杆 Y 恒 0
            _pad.SetSliderValue(Xbox360Slider.RightTrigger, state.RightTrigger);
            _pad.SetSliderValue(Xbox360Slider.LeftTrigger, state.LeftTrigger);
            _pad.SetButtonsFull(state.Buttons);
            _pad.SubmitReport();

            _last = state;
            _hasLast = true;
        }
    }

    public void Neutral() => Apply(WheelState.Neutral);

    public void Dispose()
    {
        lock (_sync)
        {
            if (_disposed) return;
            _disposed = true;

            // 退出前先回中，避免游戏里油门卡住
            if (_connected)
            {
                try
                {
                    _pad.SetAxisValue(Xbox360Axis.LeftThumbX, 0);
                    _pad.SetAxisValue(Xbox360Axis.LeftThumbY, 0);
                    _pad.SetSliderValue(Xbox360Slider.RightTrigger, 0);
                    _pad.SetSliderValue(Xbox360Slider.LeftTrigger, 0);
                    _pad.SetButtonsFull(0);
                    _pad.SubmitReport();
                }
                catch { /* 忽略 */ }
            }

            try { _pad.FeedbackReceived -= OnFeedbackReceived; } catch { /* 忽略 */ }
            try { if (_connected) _pad.Disconnect(); } catch { /* 忽略 */ }
            _connected = false;
            try { _client.Dispose(); } catch { /* 忽略 */ }
        }
    }
}

/// <summary>
/// 键盘兜底输出：虚拟手柄创建失败时使用，功能受限但绝不崩溃。
/// 左右 → A/D，油门 → W，刹车 → S，手刹 → 空格，升挡 → E，降挡 → Q，喇叭 → H。
/// </summary>
internal sealed class KeyboardOutput : IOutput
{
    private const ushort VkSpace = 0x20;
    private const ushort VkA = 0x41;
    private const ushort VkD = 0x44;
    private const ushort VkE = 0x45;
    private const ushort VkH = 0x48;
    private const ushort VkQ = 0x51;
    private const ushort VkS = 0x53;
    private const ushort VkW = 0x57;

    /// <summary>转向超过这个比例就当作按左/右。</summary>
    private const double SteerThreshold = 0.15;

    /// <summary>扳机超过这个值就当作踩下。</summary>
    private const byte TriggerThreshold = 13; // 约 5%（13/255）

    private readonly HashSet<ushort> _pressed = new HashSet<ushort>();
    private readonly object _sync = new object();
    private bool _sendInputFailedLogged;
    private bool _disposed;

    public string DisplayName => "键盘兜底模式（A/D 转向，W 油门，S 刹车，空格手刹，E/Q 换挡，H 喇叭）";

    public bool IsPad => false;

    public bool IsKeyboardFallback => true;

    public void Apply(in WheelState state)
    {
        lock (_sync)
        {
            if (_disposed) return;

            var desired = new HashSet<ushort>();

            double steer = state.Steer / 32767.0;
            if (steer <= -SteerThreshold) desired.Add(VkA);
            else if (steer >= SteerThreshold) desired.Add(VkD);

            if (state.RightTrigger >= TriggerThreshold) desired.Add(VkW); // 油门
            if (state.LeftTrigger >= TriggerThreshold) desired.Add(VkS);  // 刹车

            if ((state.RawButtons & Protocol.BtnHandbrake) != 0) desired.Add(VkSpace);
            if ((state.RawButtons & Protocol.BtnGearUp) != 0) desired.Add(VkE);
            if ((state.RawButtons & Protocol.BtnGearDown) != 0) desired.Add(VkQ);
            if ((state.RawButtons & Protocol.BtnHorn) != 0) desired.Add(VkH);

            SyncKeys(desired);
        }
    }

    public void Neutral()
    {
        lock (_sync)
        {
            if (_disposed) return;
            SyncKeys(new HashSet<ushort>());
        }
    }

    /// <summary>把当前按下的键同步成 <paramref name="desired"/>，只发变化的键。</summary>
    private void SyncKeys(HashSet<ushort> desired)
    {
        // 先松开不再需要的
        foreach (ushort vk in _pressed.ToArray())
        {
            if (!desired.Contains(vk))
            {
                SendKey(vk, up: true);
                _pressed.Remove(vk);
            }
        }

        // 再按下新需要的
        foreach (ushort vk in desired)
        {
            if (!_pressed.Contains(vk))
            {
                SendKey(vk, up: false);
                _pressed.Add(vk);
            }
        }
    }

    private void SendKey(ushort vk, bool up)
    {
        try
        {
            ushort scan = (ushort)MapVirtualKey(vk, 0);
            var inputs = new INPUT[1];
            inputs[0].type = InputKeyboard;
            inputs[0].u.ki.wVk = 0;
            inputs[0].u.ki.wScan = scan;
            inputs[0].u.ki.dwFlags = KeyEventScancode | (up ? KeyEventKeyUp : 0u);
            inputs[0].u.ki.time = 0;
            inputs[0].u.ki.dwExtraInfo = IntPtr.Zero;

            uint sent = SendInput(1, inputs, Marshal.SizeOf<INPUT>());
            if (sent == 0 && !_sendInputFailedLogged)
            {
                _sendInputFailedLogged = true;
                Ui.Line("键盘模拟失败：SendInput 返回 0（错误码 " + Marshal.GetLastWin32Error() + "），游戏里可能无效。");
            }
        }
        catch (Exception ex)
        {
            if (!_sendInputFailedLogged)
            {
                _sendInputFailedLogged = true;
                Ui.Line("键盘模拟异常：" + ex.Message);
            }
        }
    }

    public void Dispose()
    {
        lock (_sync)
        {
            if (_disposed) return;
            _disposed = true;
            try { SyncKeys(new HashSet<ushort>()); } catch { /* 忽略 */ }
        }
    }

    // ---------- Win32 SendInput ----------

    private const uint InputKeyboard = 1;
    private const uint KeyEventScancode = 0x0008;
    private const uint KeyEventKeyUp = 0x0002;

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }

    // 必须把 MOUSEINPUT 也放进联合体，否则 64 位下 sizeof(INPUT) 不对，SendInput 会报参数无效
    [StructLayout(LayoutKind.Explicit)]
    private struct INPUTUNION
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
        [FieldOffset(0)] public HARDWAREINPUT hi;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public INPUTUNION u;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKey(uint uCode, uint uMapType);
}
