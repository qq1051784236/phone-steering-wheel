# 手机方向盘 · Phone Steering Wheel

把手机变成 PC 赛车游戏（Euro Truck Simulator 2 / 美国卡车模拟 / 神力科莎等）的**无线方向盘**。

手机通过 Wi-Fi 把转向、油门、刹车实时送到电脑，电脑端做成一个**虚拟 Xbox 360 手柄**，
游戏直接认；ETS2 的车灯、雨刷、转向灯、挂车、视角等 12 个功能键走键盘通道。

![已连接电脑](docs/screen-connected.png)

---

## 特性

| | |
|---|---|
| 🎮 **体感转向** | 陀螺仪 + 重力融合，横屏握持即可；手机摆多少度，方向盘就转多少度 |
| ⚙️ **虚拟 Xbox 手柄** | 基于 ViGEmBus，转向/油门/刹车都是模拟量，支持手柄震动 |
| ⌨️ **13 个 ETS2 功能键** | 发动机 `E`、手刹 `空格`、车灯 `L`、雨刷 `P`、左/右转向灯 `[` `]`、交互 `Enter`、挂车 `T`、车内/高空视角 `1` `3`、升挡 `Shift`、降挡 `Ctrl`、菜单 `Esc`（右上角固定） |
| 👆 **支持长按** | 手机按住多久，PC 端键就按多久（加油、装卸货这类需要按住的操作可用） |
| 🖱️ **鼠标触摸板** | 左侧触摸区：滑动移动光标、轻点左键、双指轻点右键（游戏中看菜单/转视角） |
| 🧩 **按钮全自定义** | 增删、改名、换功能、拖动位置，按屏幕比例保存，重启不跑偏 |
| 🔌 **零依赖运行** | 手机端纯平台 API（无 AndroidX），PC 端单文件自包含（不用装 .NET） |
| 🛡️ **自动兜底** | 虚拟手柄建不起来时自动降级为键盘模拟，不崩溃 |
| 🎮 **游戏配置档** | 欧卡2 / 地平线5 一键切换，按钮布局**和手感参数**都各自独立 |
| 🎛️ **三分区布局** | 左手：转向灯/灯光；右手：手刹/换挡/发动机 + 菜单竖列；中间：鼠标板 + 方向盘；两侧：刹车/油门 |

---

## 目录结构

```
android/          安卓端源码（6 个 Java 文件，手写 Canvas 界面）
  AndroidManifest.xml
  build.ps1       手动构建脚本（aapt2 + javac + d8 + apksigner）
  java/com/shbiao/wheel/
    MainActivity.java   ControlView.java   TiltSensor.java
    NetClient.java      Proto.java         Prefs.java   SettingsDialog.java

pc/               PC 桥接源码（C# / .NET 10）
  Program.cs       Protocol.cs   Outputs.cs   KeyTaps.cs
  Options.cs       Ui.cs         WheelBridge.csproj   build.ps1

dist/             成品
  手机方向盘-v3.9.apk    安卓安装包（89 KB）
  WheelBridge.exe        PC 桥接（70 MB，构建产物，不入库）

tools/            一键启动、ETS2 参数优化、ViGEmBus 修复脚本
docs/             协议文档 + 真机截图
使用说明.md        完整中文手册
一键启动.bat        双击即用的启动器
```

---

## 快速开始

1. 手机安装 `dist/手机方向盘-v3.9.apk`
2. 电脑装一次 [ViGEmBus 1.22.0](https://github.com/nefarius/ViGEmBus/releases)
   （只装驱动没设备节点时，跑一次 `tools/repair-vigembus.ps1`，它内部用官方 `nefconw` 建设备）
3. 双击桌面 **「手机方向盘」**（即 `一键启动.bat`）：检查虚拟手柄 → 启动桥接 → 打印手机该填的 IP:27015
4. 手机打开 App（同一 Wi-Fi 自动发现），游戏里选 `Xbox 360 Controller`

> 想连游戏一起开：`一键启动并开游戏.bat`（同时会把 ETS2 的转向参数调成 1:1 跟手）
> 想还原 ETS2 参数：`还原ETS2设置.bat`

---

## 构建

**安卓 APK**（不需要 Gradle，用 Android SDK 命令行工具）

```powershell
cd android
.\build.ps1        # 输出 dist\手机方向盘-v<版本>.apk
```

**PC 桥接**（需要 .NET SDK 10）

```powershell
cd pc
.\build.ps1        # 输出 pc\dist\WheelBridge.exe（自包含单文件）
```

---

## 通信协议

UDP 定长二进制，默认端口 27015：

- 输入包 `SWI1` 22 字节（转向 / 油门 / 刹车 / 手柄按键 / 快捷键 / 时间戳）
- 反馈包 `SWR1` 12 字节（震动强度 + 状态 + RTT 回显）
- 发现包 `SWD1`（手机广播找电脑）

详见 [`docs/protocol.md`](docs/protocol.md)。

---

## 已知限制

- 只支持 Windows + ViGEmBus（虚拟 Xbox 360 手柄）
- 同时只服务一台手机
- 手柄震动是左右马达强度，不是方向盘的力反馈
- ETS2 的转向参数（相对转向 / 死区）必须改过才跟手，用 `优化ETS2转向设置.bat` 一键完成

---

## 版本

当前 **v3.9**：鼠标触摸板（移动/左键/双指右键）+ 三分区界面重排 + 12 个 ETS2 功能键（支持长按）。
