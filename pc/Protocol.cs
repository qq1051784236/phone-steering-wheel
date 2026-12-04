using System.Buffers.Binary;
using System.Text;

namespace WheelBridge;

/// <summary>
/// 输入包（手机 → PC），固定 20 字节，全部小端序。
///
/// 偏移  长度  字段
///  0     4    magic "SWI1"
///  4     4    seq        uint32
///  8     2    steer      int16   -32767..32767
/// 10     2    throttle   uint16  0..1000
/// 12     2    brake      uint16  0..1000
/// 14     2    buttons    uint16  位图
/// 16     4    timeMs     uint32  手机 elapsedRealtime 低 32 位
/// 18     2    reserved   uint16  填 0
/// </summary>
internal readonly struct InputPacket
{
    public readonly uint Seq;
    public readonly short Steer;
    public readonly ushort Throttle;
    public readonly ushort Brake;
    public readonly ushort Buttons;
    public readonly uint TimeMs;

    /// <summary>快捷键位图（ETS2 功能键），见 Protocol.Key* 常量。</summary>
    public readonly ushort Keys;

    /// <summary>鼠标相对位移（-32768..32767）。</summary>
    public readonly short MouseDx;

    /// <summary>鼠标相对位移（-32768..32767）。</summary>
    public readonly short MouseDy;

    /// <summary>鼠标按键位图：bit0 左键按下，bit1 右键按下。</summary>
    public readonly ushort MouseButtons;

    public InputPacket(uint seq, short steer, ushort throttle, ushort brake, ushort buttons,
        uint timeMs, ushort keys = 0, short mouseDx = 0, short mouseDy = 0, ushort mouseButtons = 0)
    {
        Seq = seq;
        Steer = steer;
        Throttle = throttle;
        Brake = brake;
        Buttons = buttons;
        TimeMs = timeMs;
        Keys = keys;
        MouseDx = mouseDx;
        MouseDy = mouseDy;
        MouseButtons = mouseButtons;
    }

    public override string ToString() =>
        $"seq={Seq} 转向={Steer} 油门={Throttle} 刹车={Brake} 按键=0x{Buttons:X4} 键=0x{Keys:X4} timeMs={TimeMs}";
}

/// <summary>协议常量与打包/解包。所有多字节整数均为小端序。</summary>
internal static class Protocol
{
    /// <summary>输入包最小长度（旧版 20 字节，没有 keys 字段）。</summary>
    public const int InputSizeMin = 20;

    /// <summary>输入包固定长度（v3：28 字节 = 22 字节 + 鼠标 dx/dy/按键）。</summary>
    public const int InputSize = 28;

    /// <summary>反馈包固定长度。</summary>
    public const int FeedbackSize = 12;

    /// <summary>发现包固定长度（只有 magic）。</summary>
    public const int DiscoverySize = 4;

    /// <summary>发现包里名字的最大字节数。</summary>
    public const int MaxNameBytes = 24;

    // 反馈包 / 发现包共用的 status 位定义
    public const byte StatusPadReady = 0x01; // bit0 虚拟手柄已创建
    public const byte StatusKeyboard = 0x02; // bit1 键盘兜底模式
    public const byte StatusRunning = 0x04;  // bit2 服务运行中

    // buttons 位定义
    public const ushort BtnHandbrake = 0x0001; // 手刹 → A
    public const ushort BtnHorn = 0x0002;      // 喇叭 → B
    public const ushort BtnGearUp = 0x0004;    // 升挡 → X
    public const ushort BtnGearDown = 0x0008;  // 降挡 → Y
    public const ushort BtnLookLeft = 0x0010;  // 视角左 → LB
    public const ushort BtnLookRight = 0x0020; // 视角右 → RB
    public const ushort BtnReset = 0x0040;     // 重置/回放 → Back
    public const ushort BtnPause = 0x0080;     // 暂停 → Start

    // keys 位定义：快捷键，走键盘通道（不进手柄位图），键位对应 ETS2 默认设置
    public const ushort KeyEngine = 0x0001;      // 启动发动机      E
    public const ushort KeyHandbrake = 0x0002;   // 手刹            空格
    public const ushort KeyLights = 0x0004;      // 车灯调节        L
    public const ushort KeyWipers = 0x0008;      // 雨刷调节        P
    public const ushort KeySignalLeft = 0x0010;  // 左转向灯        [
    public const ushort KeySignalRight = 0x0020; // 右转向灯        ]
    public const ushort KeyInteract = 0x0040;    // 交互            Enter
    public const ushort KeyTrailer = 0x0080;     // 挂车连接/断开   T
    public const ushort KeyCamInterior = 0x0100; // 车内视角        1
    public const ushort KeyCamTop = 0x0200;      // 高空视角        3
    public const ushort KeyGearUp = 0x0400;      // 升挡            Shift
    public const ushort KeyGearDown = 0x0800;    // 降挡            Ctrl
    public const ushort KeyEsc = 0x1000;         // 游戏菜单        Esc
    public const ushort KeyHornKey = 0x2000;      // 喇叭（键盘）    H

    // 鼠标按键位
    public const ushort MouseLeft = 0x0001;   // 左键按下
    public const ushort MouseRight = 0x0002;  // 右键按下

    // Xbox 360（XInput）按键掩码
    public const ushort XiA = 0x1000;
    public const ushort XiB = 0x2000;
    public const ushort XiX = 0x4000;
    public const ushort XiY = 0x8000;
    public const ushort XiLeftShoulder = 0x0100;
    public const ushort XiRightShoulder = 0x0200;
    public const ushort XiBack = 0x0020;
    public const ushort XiStart = 0x0010;

    public static ReadOnlySpan<byte> MagicInput => "SWI1"u8;
    public static ReadOnlySpan<byte> MagicFeedback => "SWR1"u8;
    public static ReadOnlySpan<byte> MagicDiscovery => "SWD1"u8;

    /// <summary>是否是 4 字节发现包（允许带多余字节，只认前 4 个）。</summary>
    public static bool IsDiscovery(ReadOnlySpan<byte> data) =>
        data.Length >= DiscoverySize && data.Slice(0, 4).SequenceEqual(MagicDiscovery);

    /// <summary>是否是输入包（要求至少 20 字节且 magic 为 SWI1）。</summary>
    public static bool IsInput(ReadOnlySpan<byte> data) =>
        data.Length >= InputSizeMin && data.Slice(0, 4).SequenceEqual(MagicInput);

    /// <summary>解析输入包。调用前先用 <see cref="IsInput"/> 判断长度。</summary>
    public static InputPacket ParseInput(ReadOnlySpan<byte> d)
    {
        ushort keys = d.Length >= 22
            ? BinaryPrimitives.ReadUInt16LittleEndian(d.Slice(20, 2))
            : (ushort)0;
        short mx = d.Length >= InputSize ? BinaryPrimitives.ReadInt16LittleEndian(d.Slice(22, 2)) : (short)0;
        short my = d.Length >= InputSize ? BinaryPrimitives.ReadInt16LittleEndian(d.Slice(24, 2)) : (short)0;
        ushort mb = d.Length >= InputSize ? BinaryPrimitives.ReadUInt16LittleEndian(d.Slice(26, 2)) : (ushort)0;

        return new InputPacket(
            seq: BinaryPrimitives.ReadUInt32LittleEndian(d.Slice(4, 4)),
            steer: BinaryPrimitives.ReadInt16LittleEndian(d.Slice(8, 2)),
            throttle: BinaryPrimitives.ReadUInt16LittleEndian(d.Slice(10, 2)),
            brake: BinaryPrimitives.ReadUInt16LittleEndian(d.Slice(12, 2)),
            buttons: BinaryPrimitives.ReadUInt16LittleEndian(d.Slice(14, 2)),
            timeMs: BinaryPrimitives.ReadUInt32LittleEndian(d.Slice(16, 4)),
            keys: keys,
            mouseDx: mx,
            mouseDy: my,
            mouseButtons: mb);
    }

    /// <summary>
    /// 构造反馈包（PC → 手机），12 字节。
    /// magic "SWR1" + status + rumbleL + rumbleR + reserved + echoMs(uint32)
    /// </summary>
    public static byte[] BuildFeedback(byte status, byte rumbleL, byte rumbleR, uint echoMs)
    {
        var buf = new byte[FeedbackSize];
        MagicFeedback.CopyTo(buf);
        buf[4] = status;
        buf[5] = rumbleL;
        buf[6] = rumbleR;
        buf[7] = 0; // reserved
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(8, 4), echoMs);
        return buf;
    }

    /// <summary>构造发现回复包：magic "SWD1" + status + UTF-8 名字（≤24 字节）。</summary>
    public static byte[] BuildDiscovery(byte status, byte[] nameBytes)
    {
        int n = Math.Min(nameBytes.Length, MaxNameBytes);
        var buf = new byte[DiscoverySize + 1 + n];
        MagicDiscovery.CopyTo(buf);
        buf[4] = status;
        Array.Copy(nameBytes, 0, buf, 5, n);
        return buf;
    }

    /// <summary>把 status 解码成中文说明，便于日志。</summary>
    public static string DescribeStatus(byte status)
    {
        var sb = new StringBuilder();
        sb.Append((status & StatusPadReady) != 0 ? "手柄已就绪" : "手柄未就绪");
        if ((status & StatusKeyboard) != 0) sb.Append("、键盘兜底");
        sb.Append((status & StatusRunning) != 0 ? "、服务运行中" : "、服务已停止");
        return sb.ToString();
    }
}
