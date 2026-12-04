package com.shbiao.wheel;

import android.content.Context;
import android.content.SharedPreferences;

/** 本地设置项（SharedPreferences 持久化）。 */
public final class Prefs {

    private static final String FILE = "wheel_prefs";

    /** 配置档 0 = 欧洲卡车模拟2，1 = 极限竞速地平线5 */
    public static final int PROFILE_ETS2 = 0;
    public static final int PROFILE_FH5 = 1;

    public String host = "";
    public int port = Proto.DEFAULT_PORT;

    // ---- 手感参数（每档独立，切换配置档时自动保存/加载）----
    /** 单侧最大转角（度）：90 / 120 / 180 / 270 */
    public int maxAngle = 270;
    /** 转向曲线指数，1.0 = 线性，越大越"肉" */
    public float sensitivity = 1.35f;
    /** 转向死区 0~0.15 */
    public float deadzone = 0.01f;
    /** 体感转向灵敏度 0.10~2.00（1.0 = 转约 32° 满舵；0.30 = 约 107° 满舵） */
    public float tiltSensitivity = 0.30f;
    /** 输出补偿：把轴值整体抬起来，跳过游戏自身的转向死区（0~0.40） */
    public float deadzoneComp = 0f;

    // 各档独立存档
    private int angleP0 = 270, angleP1 = 180;
    private float sensP0 = 1.35f, sensP1 = 1.0f;
    private float dzP0 = 0.01f, dzP1 = 0.0f;
    private float tiltP0 = 0.30f, tiltP1 = 1.20f;
    private float compP0 = 0.0f, compP1 = 0.22f;

    public boolean autoCenter = true;
    /** 自动回正强度 0.3~1.5 */
    public float centerStrength = 1.0f;
    public boolean haptics = true;
    /** 发送频率 30/45/60/90 */
    public int sendHz = 90;
    /** 体感转向：转手机控制方向盘 */
    public boolean tiltEnabled = true;
    /** 上次保存的中位（传感器原始角度，度） */
    public float tiltZero = 0f;
    /** 是否已经有保存过的中位 */
    public boolean tiltZeroSaved = false;
    /** 当前游戏配置档 */
    public int profile = PROFILE_ETS2;
    /** 每个配置档各自的自定义按钮列表（空 = 用该档的默认布局） */
    public String btnList0 = "";
    public String btnList1 = "";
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

    /** 当前配置档的自定义布局 */
    public String getBtnList() {
        return profile == PROFILE_FH5 ? btnList1 : btnList0;
    }

    public void setBtnList(String s) {
        String v = (s == null ? "" : s);
        if (profile == PROFILE_FH5) btnList1 = v;
        else btnList0 = v;
    }

    /**
     * 切换配置档：先把当前档的手感参数存进它的槽位，再载入目标档的参数。
     * 两档互不干扰。
     */
    public void switchProfile(int newProfile) {
        if (newProfile != PROFILE_ETS2 && newProfile != PROFILE_FH5) return;
        if (newProfile == profile) return;
        saveProfileValues();
        profile = newProfile;
        loadProfileValues();
        // 中位是按姿势取的，换档后重新按当前姿势定
        tiltZeroSaved = false;
        save();
    }

    private void saveProfileValues() {
        if (profile == PROFILE_ETS2) {
            angleP0 = maxAngle;
            sensP0 = sensitivity;
            dzP0 = deadzone;
            tiltP0 = tiltSensitivity;
            compP0 = deadzoneComp;
        } else {
            angleP1 = maxAngle;
            sensP1 = sensitivity;
            dzP1 = deadzone;
            tiltP1 = tiltSensitivity;
            compP1 = deadzoneComp;
        }
    }

    private void loadProfileValues() {
        if (profile == PROFILE_ETS2) {
            maxAngle = angleP0;
            sensitivity = sensP0;
            deadzone = dzP0;
            tiltSensitivity = tiltP0;
            deadzoneComp = compP0;
        } else {
            maxAngle = angleP1;
            sensitivity = sensP1;
            deadzone = dzP1;
            tiltSensitivity = tiltP1;
            deadzoneComp = compP1;
        }
        if (maxAngle < 30 || maxAngle > 360) maxAngle = 180;
    }

    public void load() {
        host = sp.getString("host", "");
        port = sp.getInt("port", Proto.DEFAULT_PORT);

        // 地平线5 配置档已取消，固定使用欧卡2 那一套
        profile = PROFILE_ETS2;

        // 各档独立存档（首次运行从旧的全局值迁移）
        angleP0 = sp.getInt("angleP0", sp.getInt("maxAngle", 270));
        angleP1 = sp.getInt("angleP1", 180);
        sensP0 = sp.getFloat("sensP0", sp.getFloat("sensitivity", 1.35f));
        sensP1 = sp.getFloat("sensP1", 1.0f);
        dzP0 = sp.getFloat("dzP0", sp.getFloat("deadzone", 0.01f));
        dzP1 = sp.getFloat("dzP1", 0.0f);
        tiltP0 = sp.getFloat("tiltP0", sp.getFloat("tiltSensitivity", 0.30f));
        tiltP1 = sp.getFloat("tiltP1", 1.20f);
        compP0 = sp.getFloat("compP0", 0.0f);
        compP1 = sp.getFloat("compP1", 0.22f);
        loadProfileValues();

        autoCenter = sp.getBoolean("autoCenter", true);
        centerStrength = sp.getFloat("centerStrength", 1.0f);
        haptics = sp.getBoolean("haptics", true);
        sendHz = sp.getInt("sendHz", 90);
        tiltEnabled = sp.getBoolean("tiltEnabled", true);
        tiltZero = sp.getFloat("tiltZero", 0f);
        tiltZeroSaved = sp.getBoolean("tiltZeroSaved", false);
        btnList0 = sp.getString("btnList0", sp.getString("btnList", ""));
        btnList1 = sp.getString("btnList1", "");
        layoutVer = sp.getInt("layoutVer", 0);
        leftHanded = sp.getBoolean("leftHanded", false);
        invert = sp.getBoolean("invert", false);
        pedalHold = sp.getBoolean("pedalHold", false);
        showHud = sp.getBoolean("showHud", true);
        showFps = sp.getBoolean("showFps", true);

        if (port < 1 || port > 65535) port = Proto.DEFAULT_PORT;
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
                .putInt("profile", profile)
                .putInt("angleP0", angleP0)
                .putInt("angleP1", angleP1)
                .putFloat("sensP0", sensP0)
                .putFloat("sensP1", sensP1)
                .putFloat("dzP0", dzP0)
                .putFloat("dzP1", dzP1)
                .putFloat("tiltP0", tiltP0)
                .putFloat("tiltP1", tiltP1)
                .putFloat("compP0", compP0)
                .putFloat("compP1", compP1)
                .putBoolean("autoCenter", autoCenter)
                .putFloat("centerStrength", centerStrength)
                .putBoolean("haptics", haptics)
                .putInt("sendHz", sendHz)
                .putBoolean("tiltEnabled", tiltEnabled)
                .putFloat("tiltZero", tiltZero)
                .putBoolean("tiltZeroSaved", tiltZeroSaved)
                .putString("btnList0", btnList0 == null ? "" : btnList0)
                .putString("btnList1", btnList1 == null ? "" : btnList1)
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
        profile = PROFILE_ETS2;
        angleP0 = 270;
        sensP0 = 1.35f;
        dzP0 = 0.01f;
        tiltP0 = 0.30f;
        angleP1 = 180;
        sensP1 = 1.0f;
        dzP1 = 0.0f;
        tiltP1 = 1.20f;
        compP0 = 0.0f;
        compP1 = 0.22f;
        loadProfileValues();
        autoCenter = true;
        centerStrength = 1.0f;
        haptics = true;
        sendHz = 90;
        tiltEnabled = true;
        tiltZero = 0f;
        tiltZeroSaved = false;
        btnList0 = "";
        btnList1 = "";
        layoutVer = 0;
        leftHanded = false;
        invert = false;
        pedalHold = false;
        showHud = true;
        showFps = true;
    }
}
