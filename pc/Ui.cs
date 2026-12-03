using System.Diagnostics;

namespace WheelBridge;

/// <summary>
/// 控制台输出工具。
///
/// 交互式运行（有控制台）时，状态行用 \r 原地刷新；
/// 输出被重定向到文件/管道时，每条状态行单独一行，方便留日志。
/// 其他提示信息走 <see cref="Line"/>，会自动先清掉状态行再换行打印。
/// </summary>
internal static class Ui
{
    private static readonly object Sync = new object();
    private static readonly bool Redirected = SafeIsRedirected();

    private static string _lastStatus = string.Empty;
    private static int _lastWidth;
    private static long _lastStatusTicks;

    /// <summary>状态行最短刷新间隔（毫秒），避免 60~120Hz 刷屏。</summary>
    private const int StatusMinIntervalMs = 40;

    private static bool SafeIsRedirected()
    {
        try { return Console.IsOutputRedirected; }
        catch { return true; }
    }

    /// <summary>打印一行普通信息，会先清掉当前状态行。</summary>
    public static void Line(string message)
    {
        lock (Sync)
        {
            ClearStatusLine();
            try
            {
                Console.Out.Write(message);
                Console.Out.Write('\n');
                Console.Out.Flush();
            }
            catch
            {
                // 控制台没了也不能崩
            }
        }
    }

    public static void Line()
    {
        Line(string.Empty);
    }

    /// <summary>
    /// 刷新状态行。<paramref name="force"/> 为 true 时忽略最小刷新间隔和内容去重。
    /// </summary>
    public static void Status(string text, bool force = false)
    {
        if (string.IsNullOrEmpty(text)) return;

        lock (Sync)
        {
            long now = Stopwatch.GetTimestamp();

            if (!force)
            {
                if (text == _lastStatus) return;
                if (_lastStatus.Length > 0 &&
                    Stopwatch.GetElapsedTime(_lastStatusTicks, now).TotalMilliseconds < StatusMinIntervalMs)
                    return;
            }

            try
            {
                if (Redirected)
                {
                    // 重定向时不用 \r，否则日志文件里全是一行
                    Console.Out.Write(text);
                    Console.Out.Write('\n');
                }
                else
                {
                    Console.Out.Write('\r');
                    Console.Out.Write(text);
                    int padding = _lastWidth - text.Length;
                    if (padding > 0) Console.Out.Write(new string(' ', padding));
                    _lastWidth = Math.Max(_lastWidth, text.Length);
                }
                Console.Out.Flush();
            }
            catch
            {
                // 控制台没了也不能崩
            }

            _lastStatus = text;
            _lastStatusTicks = now;
        }
    }

    /// <summary>程序退出前调用：清掉状态行并换一行，避免盖住命令行提示符。</summary>
    public static void EndStatus()
    {
        lock (Sync)
        {
            if (_lastStatus.Length == 0) return;
            try
            {
                if (!Redirected)
                {
                    Console.Out.Write('\r');
                    Console.Out.Write(new string(' ', _lastWidth));
                    Console.Out.Write('\r');
                    Console.Out.Write('\n');
                    Console.Out.Flush();
                }
            }
            catch
            {
                // 忽略
            }
            _lastStatus = string.Empty;
            _lastWidth = 0;
        }
    }

    private static void ClearStatusLine()
    {
        if (_lastStatus.Length == 0) return;
        try
        {
            if (!Redirected)
            {
                Console.Out.Write('\r');
                Console.Out.Write(new string(' ', _lastWidth));
                Console.Out.Write('\r');
                Console.Out.Flush();
            }
        }
        catch
        {
            // 忽略
        }
        _lastStatus = string.Empty;
        _lastWidth = 0;
    }
}
