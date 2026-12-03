using System.Text;

namespace WheelBridge;

/// <summary>
/// 命令行参数解析结果。
/// </summary>
internal sealed class Options
{
    /// <summary>UDP 监听端口，默认 27015。</summary>
    public int Port { get; private set; } = 27015;

    /// <summary>转向死区（0~0.9），默认 0（手机端已经做过死区与曲线，这里再压一次会吃掉小角度）。</summary>
    public double Deadzone { get; private set; } = 0.0;

    /// <summary>反转转向方向。</summary>
    public bool Invert { get; private set; }

    /// <summary>强制使用键盘兜底，不创建虚拟手柄。</summary>
    public bool NoPad { get; private set; }

    /// <summary>发现包里返回的计算机名，为空则用本机计算机名。</summary>
    public string? Name { get; private set; }

    /// <summary>只打印帮助。</summary>
    public bool Help { get; private set; }

    public const string Usage =
        "手机方向盘 · PC 桥接程序\n" +
        "\n" +
        "用法：WheelBridge.exe [参数]\n" +
        "\n" +
        "参数：\n" +
        "  --port N          UDP 监听端口，默认 27015\n" +
        "  --deadzone D      转向死区，0~0.9，默认 0（手机端已做死区，一般不用再设）\n" +
        "  --invert          反转转向方向（左变右、右变左）\n" +
        "  --no-pad          强制使用键盘兜底模式，不创建虚拟手柄\n" +
        "  --name 名字       局域网发现包中返回的名字，默认取本机计算机名\n" +
        "  --help, -h        显示本帮助\n" +
        "\n" +
        "示例：\n" +
        "  WheelBridge.exe\n" +
        "  WheelBridge.exe --port 27016 --deadzone 0.08 --invert\n" +
        "  WheelBridge.exe --name \"客厅的电脑\"\n";

    /// <summary>解析参数，出错时抛出 <see cref="OptionException"/>。</summary>
    public static Options Parse(string[] args)
    {
        var opt = new Options();
        if (args.Length == 0) return opt;

        for (int i = 0; i < args.Length; i++)
        {
            string raw = args[i] ?? string.Empty;
            if (raw.Length == 0) continue;

            string key = raw;
            string? inlineValue = null;

            // 支持 --port=27015 这种写法
            int eq = raw.IndexOf('=');
            if (raw.StartsWith("--", StringComparison.Ordinal) && eq > 2)
            {
                key = raw.Substring(0, eq);
                inlineValue = raw.Substring(eq + 1);
            }

            switch (key.ToLowerInvariant())
            {
                case "--help":
                case "-h":
                case "/?":
                    opt.Help = true;
                    break;

                case "--invert":
                    opt.Invert = true;
                    break;

                case "--no-pad":
                    opt.NoPad = true;
                    break;

                case "--port":
                    opt.Port = ParsePort(TakeValue("--port", inlineValue, args, ref i));
                    break;

                case "--deadzone":
                    opt.Deadzone = ParseDeadzone(TakeValue("--deadzone", inlineValue, args, ref i));
                    break;

                case "--name":
                    {
                        string v = TakeValue("--name", inlineValue, args, ref i);
                        if (v.Length == 0) throw new OptionException("--name 后面不能是空名字。");
                        opt.Name = v;
                        break;
                    }

                default:
                    throw new OptionException("不认识的参数：" + raw + "（用 --help 查看用法）");
            }
        }

        return opt;
    }

    private static string TakeValue(string key, string? inlineValue, string[] args, ref int i)
    {
        if (inlineValue != null) return inlineValue;
        if (i + 1 >= args.Length) throw new OptionException(key + " 后面缺少值。");
        i++;
        return args[i] ?? string.Empty;
    }

    private static int ParsePort(string text)
    {
        if (!int.TryParse(text, out int port) || port < 1 || port > 65535)
            throw new OptionException("--port 必须是 1~65535 的整数，收到：" + text);
        return port;
    }

    private static double ParseDeadzone(string text)
    {
        // 允许写成 0.05 或 5（表示 5%）
        if (!double.TryParse(text, System.Globalization.NumberStyles.Float,
                System.Globalization.CultureInfo.InvariantCulture, out double dz))
            throw new OptionException("--deadzone 必须是数字，收到：" + text);

        if (dz > 1.0 && dz <= 90.0) dz /= 100.0; // 允许用户写成 5 表示 5%

        if (double.IsNaN(dz) || dz < 0 || dz > 0.9)
            throw new OptionException("--deadzone 必须在 0~0.9 之间，收到：" + text);

        return dz;
    }

    /// <summary>返回默认的发现包名字：参数优先，否则用本机计算机名。</summary>
    public string ResolveName()
    {
        if (!string.IsNullOrWhiteSpace(Name)) return Name!;
        try
        {
            string machine = Environment.MachineName;
            if (!string.IsNullOrWhiteSpace(machine)) return machine;
        }
        catch
        {
            // 忽略，用下面的默认值
        }
        return "WheelBridge";
    }

    /// <summary>把名字编码成 UTF-8 并截到 24 字节以内（不切断汉字）。</summary>
    public static byte[] EncodeName(string name)
    {
        byte[] bytes = Encoding.UTF8.GetBytes(name);
        if (bytes.Length <= Protocol.MaxNameBytes) return bytes;

        int len = Protocol.MaxNameBytes;
        // 从截断位置往回退，直到不是一个多字节字符的续字节
        while (len > 0 && (bytes[len] & 0xC0) == 0x80) len--;

        var result = new byte[len];
        Array.Copy(bytes, result, len);
        return result;
    }
}

/// <summary>参数错误。</summary>
internal sealed class OptionException : Exception
{
    public OptionException(string message) : base(message) { }
}
