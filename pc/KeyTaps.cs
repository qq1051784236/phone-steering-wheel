using System.Runtime.InteropServices;

namespace WheelBridge;

/// <summary>
/// 快捷键输出：把手机上的 ETS2 功能键（发动机/车灯/雨刷/转向灯/挂车/视角/换挡）
/// 转成键盘按键。位图的每一位对应一个固定按键，手机按下的瞬间发一次完整的
/// 「按下 + 抬起」，即使之后丢包也不会卡键。
///
/// 走键盘通道的原因：虚拟手柄只有 8 个可用键位，塞不下这么多功能；
/// 而 ETS2 允许手柄和键盘同时工作。
/// </summary>
internal sealed class KeyTaps : IDisposable
{
    /// <summary>按下后保持多久再抬起（毫秒）。</summary>
    private const int HoldMs = 55;

    private const uint InputKeyboard = 1;
    private const uint KeyEventScancode = 0x0008;
    private const uint KeyEventKeyUp = 0x0002;

    private readonly object _sync = new object();

    /// <summary>当前按着（还没抬起）的键 → 按下时刻。</summary>
    private readonly Dictionary<ushort, long> _downAt = new();

    /// <summary>已松手但还没到最短保持时间的键 → 允许抬起的时刻。</summary>
    private readonly Dictionary<ushort, long> _releaseAt = new();

    private ushort _prev;
    private bool _failedLogged;
    private bool _disposed;

    /// <summary>位序号 → 虚拟键码。索引就是 keys 位图的位号。</summary>
    private static readonly ushort[] VkByBit =
    {
        0x45, // 0 E     启动发动机
        0x20, // 1 Space 手刹
        0x4C, // 2 L     车灯调节
        0x50, // 3 P     雨刷调节
        0xDB, // 4 [     左转向灯
        0xDD, // 5 ]     右转向灯
        0x0D, // 6 Enter 交互
        0x54, // 7 T     挂车连接/断开
        0x31, // 8 1     车内视角
        0x33, // 9 3     高空视角
        0x10, // 10 Shift 升挡
        0x11, // 11 Ctrl 降挡
        0x1B, // 12 Esc  游戏菜单
        0x48, // 13 H    喇叭（地平线5）
    };

    /// <summary>位序号对应的中文名，用于日志。</summary>
    private static readonly string[] NameByBit =
    {
        "启动发动机", "手刹", "车灯", "雨刷", "左转向灯", "右转向灯",
        "交互", "挂车", "车内视角", "高空视角", "升挡", "降挡", "菜单", "喇叭",
    };

    public static string NameOf(int bit) =>
        bit >= 0 && bit < NameByBit.Length ? NameByBit[bit] : "?";

    /// <summary>
    /// 收到一包输入后调用。
    /// 手机按下 → 立刻按下该键；手机松手 → 抬起（但至少保持 HoldMs，保证极短的点击也能被识别）。
    /// 因此「按住不放」会让键一直按着，交互、加油、装卸货这类需要长按的操作可用。
    /// </summary>
    public void Update(ushort keys)
    {
        lock (_sync)
        {
            if (_disposed) return;

            ushort rising = (ushort)(keys & ~_prev);
            ushort falling = (ushort)(~keys & _prev);
            _prev = keys;
            if (rising == 0 && falling == 0) return;

            long now = Environment.TickCount64;
            for (int bit = 0; bit < VkByBit.Length; bit++)
            {
                ushort mask = (ushort)(1 << bit);
                ushort vk = VkByBit[bit];
                if (vk == 0) continue;

                if ((rising & mask) != 0)
                {
                    _releaseAt.Remove(vk); // 重新按下，取消待抬起
                    SendKey(vk, up: false);
                    _downAt[vk] = now;
                }
                else if ((falling & mask) != 0)
                {
                    long downAt = _downAt.TryGetValue(vk, out long t) ? t : now;
                    long minUpAt = downAt + HoldMs;
                    if (now >= minUpAt)
                    {
                        SendKey(vk, up: true);
                        _downAt.Remove(vk);
                        _releaseAt.Remove(vk);
                    }
                    else
                    {
                        _releaseAt[vk] = minUpAt; // 太快的点击：保住最短时长
                    }
                }
            }
        }
    }

    /// <summary>定时器里调用：把到了最短时长的键抬起。</summary>
    public void Pump()
    {
        lock (_sync)
        {
            if (_disposed || _releaseAt.Count == 0) return;

            long now = Environment.TickCount64;
            List<ushort>? due = null;
            foreach (var kv in _releaseAt)
            {
                if (kv.Value > now) continue;
                (due ??= new List<ushort>()).Add(kv.Key);
            }
            if (due == null) return;

            foreach (ushort vk in due)
            {
                SendKey(vk, up: true);
                _downAt.Remove(vk);
                _releaseAt.Remove(vk);
            }
        }
    }

    /// <summary>超时/退出时调用：把还按着的键全部松开。</summary>
    public void ReleaseAll()
    {
        lock (_sync)
        {
            foreach (ushort vk in _downAt.Keys)
            {
                SendKey(vk, up: true);
            }
            foreach (ushort vk in _releaseAt.Keys)
            {
                if (!_downAt.ContainsKey(vk)) SendKey(vk, up: true);
            }
            _downAt.Clear();
            _releaseAt.Clear();
            _prev = 0;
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
            if (sent == 0 && !_failedLogged)
            {
                _failedLogged = true;
                Ui.Line("快捷键模拟失败：SendInput 返回 0（错误码 " + Marshal.GetLastWin32Error() + "）");
            }
        }
        catch (Exception ex)
        {
            if (!_failedLogged)
            {
                _failedLogged = true;
                Ui.Line("快捷键模拟异常：" + ex.Message);
            }
        }
    }

    public void Dispose()
    {
        lock (_sync)
        {
            if (_disposed) return;
            _disposed = true;
            try { ReleaseAll(); } catch { /* 忽略 */ }
        }
    }

    // ---------- Win32 ----------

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
