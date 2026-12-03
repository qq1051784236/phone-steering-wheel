package com.shbiao.wheel;

import android.content.Context;
import android.content.SharedPreferences;

/** 本地设置项（SharedPreferences 持久化）。 */
public final class Prefs {

    private static final String FILE = "wheel_prefs";

    public String host = "";
    public int port = Proto.DEFAULT_PORT;
    /** 单侧最大转角（度）：90 / 120 / 180 / 270 */
    public int maxAngle = 270;
    /** 转向曲线指数，1.0 = 线性，越大越"肉" */
    public float sensitivity = 1.35f;
    /** 转向死区 0~0.15 */
    public float deadzone = 0.01f;
    public boolean autoCenter = true;
    /** 自动回正强度 0.3~1.5 */
    public float centerStrength = 1.0f;
    public boolean haptics = true;
    /** 发送频率 30/45/60/90 */
    public int sendHz = 90;
    /** 重力感应转向：倾斜手机控制方向盘 */
    public boolean tiltEnabled = true;
    /** 体感转向灵敏度 0.10~2.00（0.30 = 要转约 107° 才满舵） */
    public float tiltSensitivity = 0.30f;
    /** 上次保存的重力中位（传感器原始角度，度） */
    public float tiltZero = 0f;
    /** 是否已经有保存过的中位 */
    public boolean tiltZeroSaved = false;
    /** 自定义按钮列表：标签|动作|xFrac,yFrac，以 ; 分隔；空串 = 默认 9 个按钮 */
    public String btnList = "";
    /** 布局版本：小于当前版本的旧自定义布局会被清空，套用新版默认布局 */
    public int layoutVer = 0;
    public boolean leftHanded = false;
    public boolean invert = false;
    /** true = 按住踏板即 100%，false = 按位置模拟 */
    public boolean pedalHold = false;
    public boolean showHud = true;
    public boolean showFps = true;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        load();
    }

    public void load() {
        host = sp.getString("host", "");
        port = sp.getInt("port", Proto.DEFAULT_PORT);
        maxAngle = sp.getInt("maxAngle", 270);
        sensitivity = sp.getFloat("sensitivity", 1.35f);
        deadzone = sp.getFloat("deadzone", 0.01f);
        autoCenter = sp.getBoolean("autoCenter", true);
        centerStrength = sp.getFloat("centerStrength", 1.0f);
        haptics = sp.getBoolean("haptics", true);
        sendHz = sp.getInt("sendHz", 90);
        tiltEnabled = sp.getBoolean("tiltEnabled", true);
        tiltSensitivity = sp.getFloat("tiltSensitivity", 0.30f);
        tiltZero = sp.getFloat("tiltZero", 0f);
        tiltZeroSaved = sp.getBoolean("tiltZeroSaved", false);
        btnList = sp.getString("btnList", "");
        layoutVer = sp.getInt("layoutVer", 0);
        leftHanded = sp.getBoolean("leftHanded", false);
        invert = sp.getBoolean("invert", false);
        pedalHold = sp.getBoolean("pedalHold", false);
        showHud = sp.getBoolean("showHud", true);
        showFps = sp.getBoolean("showFps", true);
        if (port < 1 || port > 65535) port = Proto.DEFAULT_PORT;
        if (maxAngle < 30 || maxAngle > 360) maxAngle = 270;
        if (sendHz < 10 || sendHz > 144) sendHz = 90;
    }

    /** 保存全部设置。同步写盘：改完设置立刻退出/被杀也不会丢 */
    public void save() {
        writeAll(sp.edit()).commit();
    }

    /** 同 save()，保留给关键路径调用，语义更明确 */
    public void saveSync() {
        writeAll(sp.edit()).commit();
    }

    private android.content.SharedPreferences.Editor writeAll(android.content.SharedPreferences.Editor e) {
        return e
                .putString("host", host == null ? "" : host.trim())
                .putInt("port", port)
                .putInt("maxAngle", maxAngle)
                .putFloat("sensitivity", sensitivity)
                .putFloat("deadzone", deadzone)
                .putBoolean("autoCenter", autoCenter)
                .putFloat("centerStrength", centerStrength)
                .putBoolean("haptics", haptics)
                .putInt("sendHz", sendHz)
                .putBoolean("tiltEnabled", tiltEnabled)
                .putFloat("tiltSensitivity", tiltSensitivity)
                .putFloat("tiltZero", tiltZero)
                .putBoolean("tiltZeroSaved", tiltZeroSaved)
                .putString("btnList", btnList == null ? "" : btnList)
                .putInt("layoutVer", layoutVer)
                .putBoolean("leftHanded", leftHanded)
                .putBoolean("invert", invert)
                .putBoolean("pedalHold", pedalHold)
                .putBoolean("showHud", showHud)
                .putBoolean("showFps", showFps);
    }

    public void reset() {
        host = "";
        port = Proto.DEFAULT_PORT;
        maxAngle = 270;
        sensitivity = 1.35f;
        deadzone = 0.01f;
        autoCenter = true;
        centerStrength = 1.0f;
        haptics = true;
        sendHz = 90;
        tiltEnabled = true;
        tiltSensitivity = 0.30f;
        tiltZero = 0f;
        tiltZeroSaved = false;
        btnList = "";
        layoutVer = 0;
        leftHanded = false;
        invert = false;
        pedalHold = false;
        showHud = true;
        showFps = true;
    }
}
