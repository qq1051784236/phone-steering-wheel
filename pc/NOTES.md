# 手机方向盘 · PC 桥接程序 说明

## 1. 文件清单

| 文件 | 作用 |
|------|------|
| `WheelBridge.csproj` | .NET 10 控制台工程，引用 `Nefarius.ViGEm.Client` |
| `Program.cs` | 主流程：UDP 收包、状态行、超时保护、心跳、发现包、启动/退出信息 |
| `Options.cs` | 命令行参数解析 |
| `Protocol.cs` | SWI1 / SWR1 / SWD1 的字节布局与打包解包（手写小端序，无第三方依赖） |
| `Outputs.cs` | `WheelState`、虚拟 Xbox 360 手柄输出（ViGEm）、键盘兜底输出（SendInput） |
| `Ui.cs` | 控制台输出：状态行原地刷新 / 重定向时逐行输出 |
| `build.ps1` | 一键产出 `dist\WheelBridge.exe`（自包含单文件 win-x64） |
| `test-send.ps1` | 模拟手机发 UDP 包，含扫描 / 按键 / 超时 / 发现包等模式 |
| `dist\WheelBridge.exe` | 发布产物，目标机器不需要装 .NET |

## 2. NuGet 包与版本

**选用 `Nefarius.ViGEm.Client` 1.21.256（当前最新版），无需降级。**

- 该包只提供 `lib\netstandard2.0`，也**没有任何传递依赖**，.NET 10 直接可用，编译零警告零错误。
- 原生 `ViGEmClient.dll` 并不是以 `runtimes\win-x64\native` 形式附带，而是由 **Costura.Fody 以嵌入资源**（`costura32.vigemclient.dll` / `costura64.vigemclient.dll`）打包进托管 DLL，运行时自动解压加载。
  → 这点对单文件发布很关键：`PublishSingleFile + IncludeNativeLibrariesForSelfExtract` 不需要额外处理原生库，实测 `dist\WheelBridge.exe` 里 `vigem_connect` 能被正常调用（失败信息是 `VigemBusNotFoundException` 而不是 `DllNotFoundException`，说明原生库已正确加载）。

## 3. ViGEmClient API 用法（1.21.256 实测确认）

```csharp
using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;

// 1) 创建客户端（内部 vigem_alloc + vigem_connect；总线不存在时抛 VigemBusNotFoundException）
var client = new ViGEmClient();

// 2) 创建目标
IXbox360Controller pad = client.CreateXbox360Controller();
pad.AutoSubmitReport = false;                 // 关掉自动提交，自己控制一帧一包

// 3) 订阅震动回调（在 ViGEm 自己的线程上回调）
pad.FeedbackReceived += (s, e) =>
{
    byte left  = e.LargeMotor;   // 左（大）马达 0~255
    byte right = e.SmallMotor;   // 右（小）马达 0~255
    byte led   = e.LedNumber;    // 不用
};

// 4) 连接（插上虚拟手柄）
pad.Connect();

// 5) 设置各类值 —— 方法名如下
pad.SetAxisValue(Xbox360Axis.LeftThumbX,  (short)steer);   // 轴：-32768..32767
pad.SetAxisValue(Xbox360Axis.LeftThumbY,  0);              // 协议要求恒 0
pad.SetSliderValue(Xbox360Slider.RightTrigger, rt);        // 扳机：0..255
pad.SetSliderValue(Xbox360Slider.LeftTrigger,  lt);
pad.SetButtonsFull(ushort xinputMask);                     // 整张按键位图一次写入
pad.SubmitReport();                                        // 提交一帧（AutoSubmitReport=false 时必须显式调用）

// 6) 断开与释放
pad.Disconnect();
client.Dispose();
```

按键位图（XInput 掩码，实测导出）：

| 按键 | 值 | 按键 | 值 |
|------|----|------|----|
| A | 0x1000 | LB | 0x0100 |
| B | 0x2000 | RB | 0x0200 |
| X | 0x4000 | Back | 0x0020 |
| Y | 0x8000 | Start | 0x0010 |

### 踩坑记录

1. **`Xbox360Button` / `Xbox360Axis` / `Xbox360Slider` 不是真 enum**，而是带 `Value` 属性的"智慧枚举"类。
   所以 `(ushort)Xbox360Button.A`、`Enum.GetValues(typeof(Xbox360Button))` 都编译不过，直接用成员名，或读 `.Value`。
2. `FeedbackReceived` 回调在**非 UI 线程**上触发，回调里只做"存下左右马达值"，不要在里面调用手柄方法（会死锁/重入）。
3. `pad.Disconnect()` 在总线已经不可用时**会抛异常**，退出路径必须 `try/catch`，否则关闭时会崩。
4. `Disconnect()` 之前先提交一次全零报文，避免游戏里油门/扳机卡住。
5. 原生库是 Costura 内嵌的，`PublishSingleFile` 不需要 `<Content Include>` 或 `CopyToOutputDirectory` 之类手工处理。

## 4. 实现要点

### 协议（严格按 `docs/protocol.md`，全部小端序）

- **输入包 SWI1**：20 字节，`ParseInput` 用 `BinaryPrimitives.Read*LittleEndian` 按偏移 0/4/8/10/12/14/16 读取。
- **反馈包 SWR1**：12 字节，`BuildFeedback(status, rumbleL, rumbleR, echoMs)`，`echoMs` 原样回显。
- **发现包 SWD1**：收到 4 字节 `SWD1` → 单播回复 `SWD1 + status + UTF-8 名字`，名字截断到 **24 字节**且不会切坏汉字（退回续字节边界）。
- `status` 位：bit0 = 虚拟手柄已创建，bit1 = 键盘兜底，bit2 = 服务运行中。

### 手柄映射

| 输入 | Xbox 360 |
|------|----------|
| `steer` | 左摇杆 X（死区重标定后），左摇杆 Y 恒 0 |
| `throttle` | RT = `round(clamp(throttle,0,1000) / 1000 * 255)` |
| `brake` | LT 同上 |
| `buttons` bit0..7 | A / B / X / Y / LB / RB / Back / Start |

### 失联保护

- 800ms 没收到输入包 → 摇杆/扳机归零、按键全松，控制台**只打印一次** `输入超时，已回中`。
- 再次收到包时**只打印一次** `恢复`。

### 反馈心跳与 RTT

- 20Hz 定时器（50ms）向"最后来源 IP:端口"发 SWR1；收到输入包时立刻再发一包。
- 手机端用 `elapsedRealtime() - echoMs` 算精确 RTT；PC 端状态行里的 RTT 是**估算值**：
  从"上一包 SWR1 发出"到"下一包 SWI1 到达"的时间间隔（指数平滑 0.2），
  因此它天然包含手机端的采样间隔，60Hz 流下典型值 15~20ms。

### 键盘兜底

`--no-pad` 或虚拟手柄创建失败时自动切换，用 `SendInput` + 扫描码（`KEYEVENTF_SCANCODE`）：

| 功能 | 按键 |
|------|------|
| 左 / 右 | A / D（转向比例超过 15% 才算按下） |
| 油门 / 刹车 | W / S（扳机 ≥ 13/255 才算踩下） |
| 手刹 | 空格 |
| 升挡 / 降挡 | E / Q |
| 喇叭 | H |

只发送**变化的键**，退出时全部松开。键盘兜底模式下 `status` 的 bit0=0、bit1=1。

### 状态行

```
已连接 192.168.31.189 | 转向 +23% | 油门 80% | 刹车 0% | 手刹 - | 包率 60/s | RTT 12ms
```

- 内容不变不刷新；最短刷新间隔 40ms，避免 120Hz 刷屏。
- 交互式控制台用 `\r` 原地刷新；**输出被重定向到文件/管道时改成逐行输出**，方便留日志。
- 超时后追加 `| 已回中`。

## 5. 实测记录

测试机：Windows 10 专业版 19045，.NET SDK 10.0.302，普通用户（非管理员）。

| # | 项目 | 结果 |
|---|------|------|
| 1 | `dotnet build -c Release` | **0 错误 0 警告** |
| 2 | 虚拟手柄创建 | ❌ **失败**，见第 6 节环境问题。程序自动降级键盘兜底且未崩溃，并打印可照做的中文诊断 |
| 3 | `test-send.ps1` 5 秒扫描 | ✅ 控制台数值与发送值一致（转向 -100%→+100%、油门 0→100%、刹车 0→100%），包率 60/s，RTT 15~19ms，无异常 |
| 4 | 800ms 超时 | ✅ 停发后打印一次 `输入超时，已回中`，状态行变为全 0 并带 `| 已回中` |
| 5 | 恢复 | ✅ 重新发包含打印一次 `恢复` |
| 6 | 发现包 | ✅ 发 4 字节 `SWD1` → 收到 20 字节 `SWD1 ...`，status=0x06（键盘兜底+运行中），名字 `DESKTOP-J1TBI2O` |
| 7 | SWR1 布局 | ✅ 12 字节，`echoMs` 原样回显 5/5 组（0x12345678 / 0xFFFFFFFF / 0 …） |
| 8 | 死区 | ✅ `steer=1000`(3.05%)→0%，`steer=3000`(9.15%)→+4%，与 `--deadzone 0.05` 重标定公式一致 |
| 9 | `--invert --deadzone 0.2` | ✅ `+32767`→`-100%`；`+2000`(6.1%)→`0%`；`+16000`(48.8%)→`-36%` |
| 10 | 参数校验 | ✅ `--help` 退出码 0；非法参数退出码 2；端口占用时中文报错「无法监听 UDP 端口 27015（AddressAlreadyInUse）」退出码 3 |
| 11 | `--name 测试电脑` | ✅ 发现包回复名字为 `测试电脑`（17 字节 = 4+1+12） |
| 12 | 干净退出 | ✅ 收到中断信号后打印 `收到 Ctrl+C，正在断开虚拟手柄并退出...` + `键盘兜底已释放，程序退出。`，退出码 0，stderr 为空 |
| 13 | `build.ps1` | ✅ 产出 `dist\WheelBridge.exe`，70.4 MB，自包含单文件 |
| 14 | dist exe 启动 | ✅ 打印全部局域网 IPv4、端口、模式、`等待手机连接...`，并正常收包/刷状态行 |

## 6. 已知限制 / 环境问题

### 6.1 本机 ViGEmBus 缺设备节点（导致虚拟手柄无法创建）

这是**环境问题，不是代码问题**，任何基于 ViGEm 的程序在本机都会失败：

- `sc query ViGEmBus` → `RUNNING`，`C:\Windows\System32\drivers\ViGEmBus.sys`（1.21.442.0）存在，表面满足"驱动已装、服务在跑"。
- 但管理设备枚举里**没有** `Nefarius\ViGEmBus\Gen1` 这个根设备节点：
  `HKLM:\SYSTEM\CurrentControlSet\Enum\Nefarius` 整个键不存在，`DeviceClasses` 下也没有任何 ViGEm 设备接口。
- `C:\Windows\INF\oem7.inf` 是 **PnP 驱动**（`[Standard.NTamd64]` → `Nefarius\ViGEmBus\Gen1`），
  没有根设备实例时驱动只在启动时被加载、不会创建总线设备对象，于是 `vigem_connect` 返回 `VIGEM_ERROR_BUS_NOT_FOUND`
  → 托管层抛 `VigemBusNotFoundException`。
- 反证它以前能用过：残留设备 `USB\VID_045E&PID_028E\01` 的 `LocationInformation = "Virtual Gamepad Emulation Bus"`。
  驱动库里有 1.21.442（2026-05-13 重新导入）和 1.16.112 两份，推测是重装 INF 时把根设备实例弄丢了。

**修复方法（需要管理员，本机当前用户不是管理员，未执行）：**

1. 用 ViGEmBus 官方安装包重新安装（它会 `devcon install` 创建 Gen1 根设备）——但官方安装包在 GitHub，本机访问不了 github.com；
2. 或者用 WDK 的 `devcon` 对已装好的 INF 建一次设备：
   `devcon install C:\Windows\System32\DriverStore\FileRepository\vigembus.inf_amd64_bde72e7428095b1a\vigembus.inf "Nefarius\ViGEmBus\Gen1"`
   （等价的 PowerShell/C# 方案：`SetupDiCreateDeviceInfo` + `DIF_REGISTERDEVICE` + `UpdateDriverForPlugAndPlayDevices`）
   Windows 10 的 `pnputil` 没有 `/add-device`，只能 `/add-driver`，所以不能替代 devcon。

设备节点建好后，本程序**无需改代码**，直接重跑就会走虚拟手柄分支。

程序遇到这种情况时会在控制台直接给出诊断，而不是抛一行看不懂的异常：

```
【警告】虚拟手柄不可用：找不到 ViGEmBus 总线设备（VigemBusNotFoundException）。
        常见原因：ViGEmBus 驱动服务虽然在运行，但缺少 "Nefarius\ViGEmBus\Gen1" 根枚举设备，
        多半是驱动没装完整，或者设备实例被移除了。
        解决办法：用 ViGEmBus 官方安装包重新安装一次（需要管理员权限），再重开本程序。
【警告】已切换到键盘兜底模式，功能受限！
```

### 6.2 协议文档的 `reserved` 与 `timeMs` 重叠

`docs/protocol.md` 输入包表格里 `timeMs` 是 `offset 16 / 长度 4`（占 16~19），
但下面又有一行 `offset 18 / 长度 2 / reserved`，两者**重叠**；而包长 20 = 4+4+2+2+2+2+4 正好用完，
说明那行 `reserved` 是文档笔误。

**影响**：如果手机端构造包时在 offset 18 写 `reserved=0`，会把 `timeMs` 高 16 位清零。
`timeMs` 是 `elapsedRealtime()` 低 32 位，开机 65 秒后必然超过 `0xFFFF`，于是手机算 `elapsedRealtime() - echoMs` 会得到错误 RTT。

**本 PC 端处理**：按 `timeMs = ReadUInt32LE(16)` 读取并原样回显（实测正确）；`test-send.ps1` 也**不再**写 offset 18。
建议安卓端同样不要在 18~19 写 0，并修正文档。

### 6.3 其他

- **PC 侧 RTT 是估算值**（见第 4 节），精确值由手机用 `echoMs` 计算；两边数值会有几毫秒差异。
- **键盘兜底功能受限**：视角左/右、重置、暂停没有键盘映射；键盘是开关量，没有油门/刹车/转向的模拟量。
- 虚拟手柄创建失败时 `status` 的 bit0 为 0，手机端可据此提示用户"PC 处于兜底模式"。
- 单文件 exe 首次启动会把内嵌原生库解压到 `%TEMP%\.net\...`，比后续启动略慢（本机约 1 秒内可打印完启动信息）。
- 未做多手机同时连接：反馈只发给"最后收到输入包"的那个地址。

## 7. 使用方法

```powershell
# 直接运行
.\dist\WheelBridge.exe

# 换端口 / 反转转向 / 加大死区
.\dist\WheelBridge.exe --port 27016 --invert --deadzone 0.08

# 强制键盘兜底（不创建虚拟手柄）
.\dist\WheelBridge.exe --no-pad

# 自定义局域网发现时显示的名字
.\dist\WheelBridge.exe --name "客厅的电脑"

# 看帮助
.\dist\WheelBridge.exe --help
```

手机上填：PC 打印出来的**局域网 IPv4**（如 `192.168.31.189`）+ 端口 `27015`。

自测：

```powershell
# 方向扫描 + 油门/刹车
.\test-send.ps1 -Target 127.0.0.1 -Seconds 6

# 800ms 超时
.\test-send.ps1 -Mode timeout

# 发现包
.\test-send.ps1 -Mode discover

# 重新打包
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

---

## 8. 真机联调后的补充（2026-12-03 晚）

### 8.1 与安卓端真机对拍结果

用手机（Redmi 2410DPN6CC / Android 17）实测：

- 局域网自动发现成功：手机广播 `SWD1` → 本程序回复 → 手机自动连上 `192.168.31.189:27015`；
- 60 包/秒稳定，端到端 RTT 5~17 ms；
- 方向盘拖动、油门踏板滑动、多指同时操作，PC 状态行数值与手机界面完全一致（±100% 转向、0~100% 油门）；
- 停发 800 ms 后正确打印「输入超时，已回中」。

另外用真实的安卓端 `Proto.java`（无 Android 依赖，可单独用 JDK 编译）构造数据包发送，
验证了 20 字节包布局、`timeMs` 完整回显（`0x12345678` 未被截断）、SWR1 12 字节、
SWD1 发现回复 20 字节且携带计算机名，全部正确。测试代码见 `tools/proto-selftest/`。

### 8.2 协议文档修正

`docs/protocol.md` 已删掉 `offset 18 reserved` 那行（与 `timeMs` 占 16~19 重叠，是笔误），
安卓端 `Proto.buildInput` 也已去掉对 18~19 的写入。

### 8.3 ViGEmBus 设备节点：重装官方安装包仍未恢复

后续又试了两条路，都没能让 `Nefarius\ViGEmBus\Gen1` 出现：

1. **重装 ViGEmBus 1.22.0 官方安装包**（从 GitHub API 取 release asset，
   Authenticode 签名校验通过，签名方 `CN=Nefarius Software Solutions e.U.`）。
   安装程序退出后服务仍 RUNNING，但 `HKLM\SYSTEM\CurrentControlSet\Enum\Nefarius` 依旧不存在，
   也没有生成 `C:\Program Files\Nefarius Software Solutions` 目录和卸载项，
   `pnputil /enum-drivers` 里仍是原来那两个 `vigembus.inf`——说明它判定"驱动已安装"，只更新文件、没有建根设备。
2. **自写 devcon 等价脚本**（`tools/repair-vigembus.ps1`，SetupDiCreateDeviceInfo +
   DIF_REGISTERDEVICE + UpdateDriverForPlugAndPlayDevices），提权后执行，两个 DriverStore INF 都试了，
   均失败在 `SetupDiCreateDeviceInfo`，返回 `0xE0000205`。

`C:\Windows\INF\setupapi.dev.log` 里当天早些时候（18:47）有一次该设备配置的记录：

```
dvi: Configuration: oem7.inf:nefarius\vigembus\gen1,ViGEmBus_Device
dvi: Device Status: 0x0180210b
!    dvi: Device required reboot: Query remove failed : 0x17: CR_REMOVE_VETOED.
```

即设备当时因"正在使用"无法停止、被标记为需要重启，之后设备实例消失。

**下一步建议**：重启一次 Windows（清掉 pending 的 remove/install），再执行
`tools\repair-vigembus.ps1`；若仍失败，重装官方安装包**并重启**。代码侧不需要任何改动。