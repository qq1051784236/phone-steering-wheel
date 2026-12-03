using System.Runtime.InteropServices;

namespace WheelBridge;

/// <summary>
/// 鼠标输出：手机上的触摸板 → PC 鼠标。
/// 单指滑动 = 移动光标；轻点 = 左键；双指轻点 = 右键。
/// 按键按下/抬起都走 SendInput 的相对移动，全屏游戏（原始输入）也能用。
/// </summary>
internal sealed class MouseOutput : IDisposable
{
    private const uint InputMouse = 0;
    private const uint Move = 0x0001;
    private const uint LeftDown = 0x0002;
    private const uint LeftUp = 0x0004;
    private const uint RightDown = 0x0008;
    private const uint RightUp = 0x0010;

    /// <summary>点击至少保持这么久，避免极短点击被游戏漏掉。</summary>
    private const int MinClickMs = 40;

    /// <summary>单包最大位移，防止异常值把光标甩飞。</summary>
    private const int MaxStep = 400;

    private readonly object _sync = new object();
    private readonly Dictionary<ushort, long> _downAt = new();
    private readonly Dictionary<ushort, long> _releaseAt = new();

    private ushort _prev;
    private long _lastMoveAt;
    private bool _failedLogged;
    private bool _disposed;
    private long _totalMove;

    /// <summary>累计移动过的像素（用于状态栏显示）。</summary>
    public long TotalMove => Interlocked.Read(ref _totalMove);

    public void Apply(short dx, short dy, ushort buttons)
    {
        lock (_sync)
        {
            if (_disposed) return;

            if (dx != 0 || dy != 0)
            {
                int mx = Math.Clamp((int)dx, -MaxStep, MaxStep);
                int my = Math.Clamp((int)dy, -MaxStep, MaxStep);
                SendMouse(mx, my, 0);
                Interlocked.Add(ref _totalMove, Math.Abs(mx) + Math.Abs(my));
                _lastMoveAt = Environment.TickCount64;
            }

            ushort rising = (ushort)(buttons & ~_prev);
            ushort falling = (ushort)(~buttons & _prev);
            _prev = buttons;
            long now = Environment.TickCount64;

            if ((rising & Protocol.MouseLeft) != 0) Press(0x01, now);
            if ((rising & Protocol.MouseRight) != 0) Press(0x02, now);
            if ((falling & Protocol.MouseLeft) != 0) Release(0x01, now);
            if ((falling & Protocol.MouseRight) != 0) Release(0x02, now);
        }
    }

    private void Press(ushort id, long now)
    {
        _releaseAt.Remove(id);
        SendMouse(0, 0, id == 0x01 ? LeftDown : RightDown);
        _downAt[id] = now;
    }

    private void Release(ushort id, long now)
    {
        long downAt = _downAt.TryGetValue(id, out long t) ? t : now;
        long minUp = downAt + MinClickMs;
        if (now >= minUp)
        {
            SendMouse(0, 0, id == 0x01 ? LeftUp : RightUp);
            _downAt.Remove(id);
            _releaseAt.Remove(id);
        }
        else
        {
            _releaseAt[id] = minUp;
        }
    }

    /// <summary>定时器里调用：处理最短点击时长到期。</summary>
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
            foreach (ushort id in due)
            {
                SendMouse(0, 0, id == 0x01 ? LeftUp : RightUp);
                _downAt.Remove(id);
                _releaseAt.Remove(id);
            }
        }
    }

    /// <summary>断线/退出时松开所有鼠标键。</summary>
    public void ReleaseAll()
    {
        lock (_sync)
        {
            foreach (ushort id in _downAt.Keys)
            {
                SendMouse(0, 0, id == 0x01 ? LeftUp : RightUp);
            }
            _releaseAt.Clear();
            _downAt.Clear();
            _prev = 0;
        }
    }

    private void SendMouse(int dx, int dy, uint flags)
    {
        try
        {
            var inputs = new INPUT[1];
            inputs[0].type = InputMouse;
            inputs[0].u.mi.dx = dx;
            inputs[0].u.mi.dy = dy;
            inputs[0].u.mi.mouseData = 0;
            inputs[0].u.mi.dwFlags = flags == 0 ? Move : flags;
            inputs[0].u.mi.time = 0;
            inputs[0].u.mi.dwExtraInfo = IntPtr.Zero;

            uint sent = SendInput(1, inputs, Marshal.SizeOf<INPUT>());
            if (sent == 0 && !_failedLogged)
            {
                _failedLogged = true;
                Ui.Line("鼠标模拟失败：SendInput 返回 0（错误码 " + Marshal.GetLastWin32Error() + "）");
            }
        }
        catch (Exception ex)
        {
            if (!_failedLogged)
            {
                _failedLogged = true;
                Ui.Line("鼠标模拟异常：" + ex.Message);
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
}
