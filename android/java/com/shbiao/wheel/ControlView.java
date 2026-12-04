package com.shbiao.wheel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;

import java.util.Locale;

/**
 * 整个遥控界面：方向盘（可旋转）+ 油门/刹车踏板 + 功能键 + 状态 HUD。
 * 多指触控由本类统一处理，所有图形用 Canvas 手绘，不依赖任何资源文件。
 */
public final class ControlView extends View {

    public interface Host {
        void onOpenSettings();
    }

    /** 一个圆形功能键（位置/名字/功能都可以由用户改） */
    private static final class Btn {
        String label;
        int action;
        float x, y, r;
        /** 自定义位置（0~1 的屏幕比例），<0 表示还没自定义 */
        float fx = -1f, fy = -1f;
        boolean down;
        int pointer = -1;

        Btn(String label, int action) {
            this.label = label;
            this.action = action;
        }

        boolean isGear() {
            return action == ACTION_GEAR;
        }
    }

    /** 特殊动作：打开设置 */
    private static final int ACTION_GEAR = 256;

    /** 快捷键动作的基准值：action = ACTION_KEY_BASE + 位序号 */
    private static final int ACTION_KEY_BASE = 512;

    /** 快捷键种类数 */
    private static final int KEY_COUNT = 14;

    /** 每个快捷键的锁存截止时间（elapsedRealtime），保证快按也不丢 */
    private final long[] keyLatchUntil = new long[KEY_COUNT];

    // ---------- 配色 ----------
    private static final int C_BG_TOP = 0xFF0C1017;
    private static final int C_BG_BOTTOM = 0xFF03050A;
    private static final int C_ACCENT = 0xFFFF3B4E;
    private static final int C_THROTTLE = 0xFF2BD07E;
    private static final int C_THROTTLE_HI = 0xFF9CFFC4;
    private static final int C_BRAKE = 0xFFFF4E5B;
    private static final int C_BRAKE_HI = 0xFFFF97A2;
    private static final int C_TEXT = 0xFFD7DEEA;
    private static final int C_TEXT_DIM = 0xFF8A93A3;
    private static final int C_LINE = 0xFF2B323D;

    private final Prefs prefs;
    private final NetClient net;
    private Host host;
    private final float dp;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLeft = new Paint(Paint.ANTI_ALIAS_FLAG);

    // ---------- 几何 ----------
    private float cx, cy, R;
    private RectF rThrottle = new RectF();
    private RectF rBrake = new RectF();
    /** 踏板的触摸命中区（比视觉区域外扩 14dp，按偏一点也算踩到） */
    private final RectF rThrottleHit = new RectF();
    private final RectF rBrakeHit = new RectF();
    private final java.util.List<Btn> btns = new java.util.ArrayList<Btn>();

    // ---------- 状态 ----------
    private float angle;          // 方向盘角度（弧度）
    private float vel;
    private boolean returning;
    private int wheelPointer = -1;
    private float lastTouchAngle;
    private int lastTick;
    private float downX, downY;

    private float throttle;       // 0..1
    private float brake;
    private int throttlePointer = -1;
    private int brakePointer = -1;

    private long lastFrameAt;
    private int frameCount;
    private long fpsAt;
    private float fps = 60f;
    private String toast = "";
    private long toastUntil;
    private long lastVibAt;

    private boolean active = true;
    private final Vibrator vibrator;

    // ---------- 重力转向 ----------
    private final TiltSensor tilt;
    private volatile float tiltDeg;
    private volatile boolean tiltValid;
    private float tiltZero;        // 中位对应的原始倾角
    private boolean tiltZeroSet;
    private Float debugTilt;       // 调试：用固定倾角顶替传感器
    private int surfaceRotation = Surface.ROTATION_0;
    private long lastTickAt;
    private boolean lastTiltDriving;
    private long lastTiltLogAt;
    private long acqStartMs;
    private float acqRef;
    private float acqSum;
    private int acqCount;
    /** 陀螺仪积分出的物理转角（弧度），顺时针为正 */
    private float physRad;
    /** 陀螺零偏估计（rad/s） */
    private float gyroBias;
    /** 连续静止时长（毫秒），用于零偏估计与绝对校正 */
    private float stillMs;
    private int lastRotation = -1;

    // ---------- 按钮布局编辑 ----------
    private boolean layoutEditing;
    private int dragBtn = -1;
    private float dragDx, dragDy;
    private final RectF editDoneRect = new RectF();
    private final RectF editResetRect = new RectF();
    private final RectF editAddRect = new RectF();
    private boolean editMoved;
    private float editDownX, editDownY;

    public ControlView(Context c, Prefs prefs, NetClient net) {
        super(c);
        this.prefs = prefs;
        this.net = net;
        this.dp = getResources().getDisplayMetrics().density;
        this.vibrator = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);

        pFill.setStyle(Paint.Style.FILL);
        pStroke.setStyle(Paint.Style.STROKE);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pLeft.setTextAlign(Paint.Align.LEFT);
        pLeft.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        setKeepScreenOn(true);
        setHapticFeedbackEnabled(true);

        tilt = new TiltSensor(c, new TiltSensor.Listener() {
            @Override
            public void onTilt(float degrees, boolean valid) {
                tiltDeg = degrees;
                tiltValid = valid;
            }
        });

        // 没有陀螺仪时才沿用上次保存的倾角中位；
        // 有陀螺仪时中位是"启动时的姿势"，启动后第一次拿到重力数据再记
        if (!tilt.gyroAvailable() && prefs.tiltZeroSaved) {
            tiltZero = prefs.tiltZero;
            tiltZeroSet = true;
        }
        if (android.util.Log.isLoggable("TiltPref", android.util.Log.DEBUG)) {
            android.util.Log.d("TiltPref", "restore: saved=" + prefs.tiltZeroSaved
                    + " zero=" + prefs.tiltZero + " -> set=" + tiltZeroSet);
        }

        buildButtons();
    }

    // ------------------------------------------------------------------
    // 按钮：默认 9 个，用户可增删改名换功能
    // ------------------------------------------------------------------

    private void buildButtons() {
        btns.clear();
        if (!parseBtnList(prefs.getBtnList())) {
            if (prefs.profile == 1) addButtonsFh5();
            else addButtonsEts2();
        }
    }

    /** 欧洲卡车模拟2：功能键走键盘（ETS2 默认键位） */
    private void addButtonsEts2() {
        btns.add(new Btn("左转灯", ACTION_KEY_BASE + 4));   // [
        btns.add(new Btn("右转灯", ACTION_KEY_BASE + 5));   // ]
        btns.add(new Btn("车灯", ACTION_KEY_BASE + 2));     // L
        btns.add(new Btn("雨刷", ACTION_KEY_BASE + 3));     // P
        btns.add(new Btn("手刹", ACTION_KEY_BASE + 1));     // 空格
        btns.add(new Btn("升挡", ACTION_KEY_BASE + 10));    // Shift
        btns.add(new Btn("发动机", ACTION_KEY_BASE + 0));   // E
        btns.add(new Btn("降挡", ACTION_KEY_BASE + 11));    // Ctrl
        btns.add(new Btn("交互", ACTION_KEY_BASE + 6));     // Enter
        btns.add(new Btn("挂车", ACTION_KEY_BASE + 7));     // T
        btns.add(new Btn("车内视角", ACTION_KEY_BASE + 8)); // 1
        btns.add(new Btn("高空视角", ACTION_KEY_BASE + 9)); // 3
        btns.add(new Btn("设置", ACTION_GEAR));
        btns.add(new Btn("菜单", ACTION_KEY_BASE + 12));    // Esc
    }

    /**
     * 极限竞速地平线5：原生支持 Xbox 手柄，所以直接用手柄键位。
     * FH5 默认手柄布局：A=手刹 B=升挡 X=激活 Y=倒转 LB=离合 RB=切换视角 View=地图 Start=暂停；
     * 另外补两个键盘键：喇叭 H、菜单 Esc。
     */
    private void addButtonsFh5() {
        btns.add(new Btn("手刹", Proto.BTN_HANDBRAKE));   // A
        btns.add(new Btn("升挡", Proto.BTN_HORN));        // B
        btns.add(new Btn("交互", Proto.BTN_SHIFT_UP));    // X
        btns.add(new Btn("倒转", Proto.BTN_SHIFT_DOWN));  // Y
        btns.add(new Btn("离合", Proto.BTN_LOOK_LEFT));   // LB
        btns.add(new Btn("视角", Proto.BTN_LOOK_RIGHT));  // RB
        btns.add(new Btn("喇叭", ACTION_KEY_BASE + 13));  // H
        btns.add(new Btn("地图", Proto.BTN_BACK));        // View
        btns.add(new Btn("暂停", Proto.BTN_START));       // Start
        btns.add(new Btn("设置", ACTION_GEAR));
        btns.add(new Btn("菜单", ACTION_KEY_BASE + 12));  // Esc
    }

    /** 解析 "标签|动作|xFrac,yFrac;..."，成功返回 true */
    private boolean parseBtnList(String s) {
        if (s == null || s.trim().length() == 0) return false;
        for (String part : s.split(";")) {
            String[] f = part.split("\\|");
            if (f.length < 3) continue;
            try {
                String label = f[0].trim();
                int action = Integer.parseInt(f[1].trim());
                String[] xy = f[2].split(",");
                if (xy.length != 2) continue;
                Btn b = new Btn(label.length() == 0 ? "按钮" : label, action);
                b.fx = Float.parseFloat(xy[0].trim());
                b.fy = Float.parseFloat(xy[1].trim());
                btns.add(b);
            } catch (Exception ignored) {
            }
        }
        return !btns.isEmpty();
    }

    private String serializeButtons() {
        StringBuilder sb = new StringBuilder();
        float w = Math.max(1f, getWidth());
        float h = Math.max(1f, getHeight());
        for (Btn b : btns) {
            if (sb.length() > 0) sb.append(';');
            sb.append(sanitizeLabel(b.label)).append('|').append(b.action).append('|')
                    .append(String.format(java.util.Locale.US, "%.4f,%.4f", b.x / w, b.y / h));
        }
        return sb.toString();
    }

    private static String sanitizeLabel(String s) {
        if (s == null) return "按钮";
        String t = s.replace('|', ' ').replace(';', ' ').replace(',', ' ').trim();
        if (t.length() > 4) t = t.substring(0, 4);
        return t.length() == 0 ? "按钮" : t;
    }

    private static String labelForAction(int action) {
        // 快捷键（键盘通道）
        switch (action - ACTION_KEY_BASE) {
            case 0:
                return "发动机";
            case 1:
                return "手刹";
            case 2:
                return "车灯";
            case 3:
                return "雨刷";
            case 4:
                return "左转灯";
            case 5:
                return "右转灯";
            case 6:
                return "交互";
            case 7:
                return "挂车";
            case 8:
                return "车内视角";
            case 9:
                return "高空视角";
            case 10:
                return "升挡";
            case 11:
                return "降挡";
            case 12:
                return "菜单";
            case 13:
                return "喇叭";
            default:
                break;
        }
        // 手柄位（保留给需要绑手柄键的游戏）
        switch (action) {
            case Proto.BTN_HANDBRAKE:
                return "A手刹";
            case Proto.BTN_HORN:
                return "B喇叭";
            case Proto.BTN_SHIFT_UP:
                return "X升挡";
            case Proto.BTN_SHIFT_DOWN:
                return "Y降挡";
            case Proto.BTN_LOOK_LEFT:
                return "LB左视";
            case Proto.BTN_LOOK_RIGHT:
                return "RB右视";
            case Proto.BTN_BACK:
                return "Bk回放";
            case Proto.BTN_START:
                return "St暂停";
            default:
                return "设置";
        }
    }

    private static int colorForAction(int action) {
        if (action == ACTION_GEAR) return 0xFF2E3644;
        if (isKeyAction(action)) {
            int bit = action - ACTION_KEY_BASE;
            if (bit == 0) return 0xFF2BD07E;                       // 发动机
            if (bit == 1) return 0xFFFF5566;                       // 手刹
            if (bit == 4 || bit == 5) return 0xFFFFB03A;           // 转向灯
            if (bit == 6 || bit == 7) return 0xFF58C6FF;           // 交互/挂车
            if (bit == 10 || bit == 11) return 0xFF58C6FF;         // 升/降挡
            if (bit == 12) return 0xFFFF7A45;                     // 菜单（ESC）
            if (bit == 13) return 0xFFFFC048;                     // 喇叭（H）
            return 0xFF7C8899;
        }
        if (action == Proto.BTN_HANDBRAKE) return 0xFFFF5566;
        if (action == Proto.BTN_HORN) return 0xFFFFC048;
        if (action == Proto.BTN_SHIFT_UP || action == Proto.BTN_SHIFT_DOWN) return 0xFF58C6FF;
        if (action == Proto.BTN_LOOK_LEFT || action == Proto.BTN_LOOK_RIGHT) return 0xFF7C8899;
        return 0xFF2E3644;
    }

    /** 是不是快捷键动作（走键盘通道） */
    private static boolean isKeyAction(int action) {
        return action >= ACTION_KEY_BASE && action < ACTION_KEY_BASE + KEY_COUNT;
    }

    public void setHost(Host h) {
        this.host = h;
    }

    /** 切换游戏配置档后调用：重建按钮 + 重排布局 */
    public void reloadProfile() {
        buildButtons();
        computeLayout();
        invalidate();
    }

    public void setActive(boolean a) {
        active = a;
        if (a) {
            tilt.setRotation(currentRotation());
            tilt.start();
            centerWheel();
            invalidate();
        } else {
            tilt.stop();
        }
    }

    /** 当前屏幕旋转方向（横屏 90/270 会影响重力轴映射） */
    private int currentRotation() {
        try {
            Display d = getDisplay();
            if (d != null) surfaceRotation = d.getRotation();
        } catch (Exception ignored) {
        }
        return surfaceRotation;
    }

    /** 调试用：用固定倾角代替真实传感器（adb am start -n com.shbiao.wheel/.MainActivity --ef debug_tilt 20） */
    public void setDebugTilt(float deg) {
        debugTilt = Float.valueOf(deg);
    }

    /** 把手机当前姿势设为中位，并让方向回正 */
    public void calibrateTilt() {
        if (debugTilt != null) {
            tiltDeg = debugTilt.floatValue();
            tiltValid = true;
        }
        // 陀螺仪模式：把积分清零即为回正
        physRad = 0f;
        centerWheel();
        lastTick = 0;
        if (tiltValid) {
            tiltZero = tiltDeg;
            tiltZeroSet = true;
            prefs.tiltZero = tiltZero;
            prefs.tiltZeroSaved = true;
            prefs.saveSync();
            if (android.util.Log.isLoggable("TiltPref", android.util.Log.DEBUG)) {
                android.util.Log.d("TiltPref", "save: zero=" + tiltZero);
            }
        } else {
            // 重力暂时无效（手机平放）：等有效时再定绝对参考
            tiltZeroSet = false;
        }
        showToast("已把当前姿势设为中位");
    }

    public boolean isTiltAvailable() {
        return tilt.gyroAvailable() || tilt.available();
    }

    /** 设置改变后调用（切换左右手布局等）。注意不会重设中位 */
    public void refreshLayout() {
        computeLayout();
        invalidate();
    }

    public void centerWheel() {
        angle = 0;
        vel = 0;
        returning = false;
    }

    public void showToast(String s) {
        toast = s == null ? "" : s;
        toastUntil = SystemClock.uptimeMillis() + 2600;
        invalidate();
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeLayout();
    }

    /** 默认布局的按钮顺序：左簇 4 个、右簇 4 个、右侧竖列 5 个 */

    /**
     * 布局：
     *   左边一条：2×2 功能键 + 刹车条
     *   右边一条：2×2 功能键 + 油门条
     *   中间：鼠标触摸板 | 方向盘 | 功能竖列
     */
    private void computeLayout() {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float pad = 10 * dp;
        float pedW = Math.min(160 * dp, w * 0.185f);   // 踏板加宽（v3.7 再宽一档）
        float pedBot = h - pad;

        // ---------- 按键直径自适应 ----------
        float bs = Math.min(46 * dp, pedW * 0.44f);
        for (int i = 0; i < 12; i++) {
            if (bs <= 26 * dp) break;
            float need = 14 * dp + 2 * bs + bs * 0.22f;      // 上下两行 + 间距
            if (h - pad - (need + 120 * dp) >= 120 * dp) break;
            bs *= 0.94f;
        }
        float bgap = bs * 0.22f;

        // ---------- 按钮位置：自定义过的优先，否则按默认布局 ----------
        for (Btn b : btns) {
            b.r = bs / 2f;
            if (b.fx >= 0f) {
                b.x = Proto.clamp(b.fx * w, b.r + 2 * dp, w - b.r - 2 * dp);
                b.y = Proto.clamp(b.fy * h, b.r + 2 * dp, h - b.r - 2 * dp);
            }
        }

        float clusterTop = pad + bs / 2f + 46 * dp;
        float rowY2 = clusterTop + bs + bgap;
        float leftCx1 = pad + pedW * 0.28f;
        float leftCx2 = pad + pedW * 0.72f;
        float rightCx1 = w - pad - pedW * 0.72f;
        float rightCx2 = w - pad - pedW * 0.28f;

        for (int k = 0; k < 4 && k < btns.size(); k++) {
            int idx = k;
            if (idx >= btns.size()) break;
            Btn b = btns.get(idx);
            if (b.fx >= 0f) continue;
            b.x = (k % 2 == 0) ? leftCx1 : leftCx2;
            b.y = (k / 2 == 0) ? clusterTop : rowY2;
        }
        for (int k = 0; k < 4 && 4 + k < btns.size(); k++) {
            int idx = 4 + k;
            if (idx >= btns.size()) break;
            Btn b = btns.get(idx);
            if (b.fx >= 0f) continue;
            b.x = (k % 2 == 0) ? rightCx1 : rightCx2;
            b.y = (k / 2 == 0) ? clusterTop : rowY2;
        }

        // ---------- 中间区域 ----------
        float centerL = pad + pedW + 12 * dp;
        float centerR = w - pad - pedW - 12 * dp;
        float centerW = Math.max(120 * dp, centerR - centerL);

        float padW = Math.min(132 * dp, centerW * 0.22f);   // 鼠标板（给方向盘让位）
        float stripW = bs + 6 * dp;
        float wheelL = centerL + padW + 24 * dp;
        float wheelR = centerR - stripW - 12 * dp;
        float wheelW = Math.max(100 * dp, wheelR - wheelL);

        cx = (wheelL + wheelR) / 2f;
        cy = h * 0.52f;
        R = Math.min(wheelW * 0.5f * 0.98f, h * 0.40f);

        // 踏板顶部（先算出来，鼠标板要避开它，避免拇指踩踏板时误触）
        float pedalTop = Math.max(clusterTop + 2 * bs + bgap + 10 * dp, h * 0.40f);
        if (pedalTop > pedBot - 100 * dp) pedalTop = pedBot - 100 * dp;

        // 鼠标触摸板：方向盘左侧、整体靠上，底边留在踏板上方（含 14dp 容错区）
        float padLeft = centerL + 16 * dp;
        float padTopY = pad + 42 * dp;
        float padBottomY = Math.min(padTopY + 156 * dp, Math.min(cy - 8 * dp, pedalTop - 20 * dp));
        if (padBottomY < padTopY + 92 * dp) padBottomY = padTopY + 92 * dp;
        rMousePad.set(padLeft, padTopY, padLeft + padW, padBottomY);

        // 右侧功能竖列：方向盘右侧
        float stripCx = centerR - stripW / 2f;
        float stripTop = Math.max(pad + bs / 2f + 6 * dp, cy - R * 0.78f);
        float availH = (pedBot - 6 * dp) - stripTop;
        float stripStep = bs;
        if (availH < bs * 5) stripStep = Math.max(bs * 0.8f, availH / 5f);
        for (int k = 0; 8 + k < btns.size(); k++) {
            int idx = 8 + k;
            if (idx >= btns.size()) break;
            Btn b = btns.get(idx);
            if (b.fx >= 0f) continue;
            b.x = stripCx;
            b.y = stripTop + k * stripStep;
        }
        // 超出 13 个的按钮继续往下排
        for (int i = 13; i < btns.size(); i++) {
            Btn b = btns.get(i);
            if (b.fx >= 0f) continue;
            b.x = stripCx;
            b.y = Math.min(pedBot - b.r - 4 * dp, stripTop + (i - 8) * stripStep);
        }

        // 游戏菜单（ESC）键固定到右上角
        for (Btn b : btns) {
            if (b.fx >= 0f) continue;
            if (b.action == ACTION_KEY_BASE + 12) {
                b.x = w - pad - b.r;
                b.y = pad + b.r + 1 * dp;
            }
        }

        // ---------- 编辑模式底部按钮 ----------
        float ebw = 108 * dp;
        float ebh = 42 * dp;
        float egap = 14 * dp;
        float ebx = w / 2f - ebw - egap / 2f;
        float eby = h - pad - ebh;
        editDoneRect.set(ebx, eby, ebx + ebw, eby + ebh);
        editResetRect.set(ebx + ebw + egap, eby, ebx + ebw * 2 + egap, eby + ebh);
        editAddRect.set(ebx - ebw - egap, eby, ebx - egap, eby + ebh);

        // ---------- 踏板：刹车最左、油门最右 ----------
        float barL = pad;
        float barR = w - pad - pedW;
        if (prefs.leftHanded) {
            rThrottle = new RectF(barL, pedalTop, barL + pedW, pedBot);
            rBrake = new RectF(barR, pedalTop, barR + pedW, pedBot);
        } else {
            rBrake = new RectF(barL, pedalTop, barL + pedW, pedBot);
            rThrottle = new RectF(barR, pedalTop, barR + pedW, pedBot);
        }

        // 命中区外扩 14dp：踩偏一点也能踩到
        float hitPad = 16 * dp;
        rBrakeHit.set(rBrake);
        rBrakeHit.inset(-hitPad, -hitPad);
        rThrottleHit.set(rThrottle);
        rThrottleHit.inset(-hitPad, -hitPad);
    }

    // ------------------------------------------------------------------
    // 按钮编辑：拖动排列 + 增删 + 改名 + 换功能
    // ------------------------------------------------------------------

    public boolean isLayoutEditing() {
        return layoutEditing;
    }

    public void setLayoutEditing(boolean on) {
        layoutEditing = on;
        dragBtn = -1;
        editMoved = false;
        invalidate();
    }

    private void saveButtonsToPrefs() {
        prefs.setBtnList(serializeButtons());
        prefs.save();
    }

    private static final int[] EDIT_ACTIONS = {
            // 快捷键（键盘通道，推荐）
            ACTION_KEY_BASE + 0, ACTION_KEY_BASE + 1, ACTION_KEY_BASE + 2, ACTION_KEY_BASE + 3,
            ACTION_KEY_BASE + 4, ACTION_KEY_BASE + 5, ACTION_KEY_BASE + 6, ACTION_KEY_BASE + 7,
            ACTION_KEY_BASE + 8, ACTION_KEY_BASE + 9, ACTION_KEY_BASE + 10, ACTION_KEY_BASE + 11,
            ACTION_KEY_BASE + 12, ACTION_KEY_BASE + 13,
            // 手柄位（给需要绑手柄键的游戏）
            Proto.BTN_HANDBRAKE, Proto.BTN_HORN, Proto.BTN_SHIFT_UP, Proto.BTN_SHIFT_DOWN,
            Proto.BTN_LOOK_LEFT, Proto.BTN_LOOK_RIGHT, Proto.BTN_START, Proto.BTN_BACK,
            ACTION_GEAR
    };

    private static String[] actionNames() {
        String[] names = new String[EDIT_ACTIONS.length];
        for (int i = 0; i < EDIT_ACTIONS.length; i++) names[i] = labelForAction(EDIT_ACTIONS[i]);
        return names;
    }

    /** 编辑模式下轻点按钮（不拖动）：改名 / 换功能 / 删除 */
    private void showButtonMenu(final int idx) {
        if (idx < 0 || idx >= btns.size()) return;
        final Btn b = btns.get(idx);
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("按钮：" + b.label)
                .setItems(new String[]{"重命名", "更换功能", "删除"},
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 0) showRenameDialog(b);
                                else if (which == 1) showActionDialog(b);
                                else deleteButton(b);
                            }
                        })
                .show();
    }

    private void showRenameDialog(final Btn b) {
        final android.widget.EditText et = new android.widget.EditText(getContext());
        et.setSingleLine(true);
        et.setText(b.label);
        et.setSelection(et.getText().length());
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("重命名（最多 4 个字）")
                .setView(et)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        b.label = sanitizeLabel(et.getText().toString());
                        invalidate();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showActionDialog(final Btn b) {
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("选择功能")
                .setItems(actionNames(), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        b.action = EDIT_ACTIONS[which];
                        invalidate();
                    }
                })
                .show();
    }

    private void deleteButton(Btn b) {
        if (b.isGear() && countGear() <= 1) {
            showToast("至少保留一个「设置」按钮");
            return;
        }
        btns.remove(b);
        invalidate();
    }

    private int countGear() {
        int n = 0;
        for (Btn b : btns) {
            if (b.isGear()) n++;
        }
        return n;
    }

    private void addButton() {
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("新增按钮")
                .setItems(actionNames(), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        int action = EDIT_ACTIONS[which];
                        Btn b = new Btn(labelForAction(action), action);
                        b.r = btns.isEmpty() ? 25 * dp : btns.get(0).r;
                        b.x = getWidth() / 2f;
                        b.y = getHeight() / 2f;
                        b.fx = b.x / Math.max(1f, getWidth());
                        b.fy = b.y / Math.max(1f, getHeight());
                        btns.add(b);
                        showToast("已新增「" + b.label + "」，拖到想要的位置");
                        invalidate();
                    }
                })
                .show();
    }

    private void handleEditTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                float x = e.getX(idx);
                float y = e.getY(idx);
                if (editDoneRect.contains(x, y)) {
                    saveButtonsToPrefs();
                    layoutEditing = false;
                    dragBtn = -1;
                    editMoved = false;
                    showToast("按钮设置已保存");
                    invalidate();
                    return;
                }
                if (editResetRect.contains(x, y)) {
                    prefs.setBtnList("");
                    prefs.save();
                    buildButtons();
                    computeLayout();
                    showToast("已恢复默认按钮");
                    invalidate();
                    return;
                }
                if (editAddRect.contains(x, y)) {
                    addButton();
                    return;
                }
                for (int i = 0; i < btns.size(); i++) {
                    Btn b = btns.get(i);
                    if (dist(x, y, b.x, b.y) <= b.r * 1.15f) {
                        dragBtn = i;
                        dragDx = x - b.x;
                        dragDy = y - b.y;
                        editMoved = false;
                        editDownX = x;
                        editDownY = y;
                        return;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragBtn >= 0 && dragBtn < btns.size()) {
                    if (dist(e.getX(), e.getY(), editDownX, editDownY) > 8 * dp) {
                        editMoved = true;
                    }
                    Btn b = btns.get(dragBtn);
                    b.x = Proto.clamp(e.getX() - dragDx, b.r + 2 * dp,
                            getWidth() - b.r - 2 * dp);
                    b.y = Proto.clamp(e.getY() - dragDy, b.r + 2 * dp,
                            getHeight() - b.r - 2 * dp);
                    invalidate();
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = dragBtn;
                dragBtn = -1;
                if (idx >= 0 && idx < btns.size() && !editMoved) {
                    showButtonMenu(idx);
                }
                invalidate();
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                dragBtn = -1;
                invalidate();
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------------
    // 触摸
    // ------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (layoutEditing) {
            handleEditTouch(e);
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                handleDown(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int n = e.getPointerCount();
                for (int i = 0; i < n; i++) {
                    handleMove(e.getPointerId(i), e.getX(i), e.getY(i));
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                handleUp(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                cancelAll();
                break;
            }
            default:
                break;
        }
        invalidate();
        return true;
    }

    // ---------- 鼠标触摸板 ----------
    /** 触摸板区域 */
    private final RectF rMousePad = new RectF();
    /** 触摸板灵敏度（手指移动 1px → 光标移动多少 px） */
    private static final float MOUSE_GAIN = 1.6f;
    private int padPointer = -1;
    private int padFingers;
    private float padLastX, padLastY;
    private float padDownX, padDownY;
    private long padDownAt;
    private boolean padMoved;
    /** 触摸板上按下了两根手指（松手判定右键） */
    private boolean padTwoFinger;
    private int mouseAccX, mouseAccY;
    private long mouseLeftUntil, mouseRightUntil;

    private void handleDown(int id, float x, float y) {
        // 鼠标触摸板（优先判定，它和别的区域不重叠）
        if (rMousePad.contains(x, y)) {
            padFingers++;
            if (padPointer < 0) {
                padPointer = id;
                padLastX = x;
                padLastY = y;
                padDownX = x;
                padDownY = y;
                padDownAt = SystemClock.elapsedRealtime();
                padMoved = false;
                padTwoFinger = false;
                if (prefs.haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            } else {
                padTwoFinger = true; // 第二根手指 → 双指手势（不算移动）
            }
            invalidate();
            return;
        }
        // 功能键
        for (Btn b : btns) {
            if (dist(x, y, b.x, b.y) <= b.r) {
                if (b.isGear()) {
                    if (prefs.haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    if (host != null) host.onOpenSettings();
                    return;
                }
                b.down = true;
                b.pointer = id;
                // 快捷键锁存：手指再快也保证这个位至少发出去 120ms，
                // 避免按下/抬起落在同两帧之间导致 PC 完全收不到
                if (isKeyAction(b.action)) {
                    keyLatchUntil[b.action - ACTION_KEY_BASE] = SystemClock.elapsedRealtime() + 120;
                }
                if (prefs.haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                return;
            }
        }
        // 踏板（用外扩后的命中区，按偏一点也能踩到）
        if (rThrottleHit.contains(x, y)) {
            throttlePointer = id;
            setThrottle(y);
            return;
        }
        if (rBrakeHit.contains(x, y)) {
            brakePointer = id;
            setBrake(y);
            return;
        }
        // 方向盘
        float d = dist(x, y, cx, cy);
        if (d <= R * 1.18f) {
            wheelPointer = id;
            returning = false;
            vel = 0;
            downX = x;
            downY = y;
            lastTouchAngle = (float) Math.atan2(y - cy, x - cx);
            lastTick = Math.round((float) Math.toDegrees(angle) / 10f);
        }
    }

    private void handleMove(int id, float x, float y) {
        if (id == padPointer) {
            handlePadMove(id, x, y);
        } else if (id == throttlePointer) {
            setThrottle(y);
        } else if (id == brakePointer) {
            setBrake(y);
        } else if (id == wheelPointer) {
            float d = dist(x, y, cx, cy);
            if (d < R * 0.20f) return;                 // 太靠近中心，角度不稳定
            float a = (float) Math.atan2(y - cy, x - cx);
            float delta = wrap(a - lastTouchAngle);
            lastTouchAngle = a;
            if (Math.abs(delta) > 0.55f) return;        // 越过中心的跳变，丢弃
            float maxRad = (float) Math.toRadians(prefs.maxAngle);
            float na = Proto.clamp(angle + delta, -maxRad, maxRad);
            if (Math.abs(na) >= maxRad - 1e-4f) vel = 0;
            angle = na;
            if (prefs.haptics) {
                int tick = Math.round((float) Math.toDegrees(angle) / 10f);
                if (tick != lastTick) {
                    lastTick = tick;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            }
        }
    }

    private void handlePadMove(int id, float x, float y) {
        if (id != padPointer) return;
        if (padFingers > 1) {
            // 双指：不驱动光标；但移动超过阈值就不算"轻点"，避免双指滑动误触发右键
            if (dist(x, y, padDownX, padDownY) > 18 * dp) padMoved = true;
            return;
        }
        float dx = x - padLastX;
        float dy = y - padLastY;
        padLastX = x;
        padLastY = y;
        if (dist(x, y, padDownX, padDownY) > 7 * dp) padMoved = true;
        if (!padMoved) return;
        mouseAccX += Math.round(dx * MOUSE_GAIN);
        mouseAccY += Math.round(dy * MOUSE_GAIN);
    }

    private void handleUp(int id, float x, float y) {
        // 鼠标触摸板抬起：判定左键 / 双指右键
        if (id == padPointer) {
            long now = SystemClock.elapsedRealtime();
            boolean quick = now - padDownAt < 400 && !padMoved;
            if (quick) {
                if (padTwoFinger) {
                    mouseRightUntil = now + 140;   // 双指轻点 = 右键
                } else {
                    mouseLeftUntil = now + 140;    // 单指轻点 = 左键
                }
                if (prefs.haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
            padPointer = -1;
            padFingers = Math.max(0, padFingers - 1);
            padMoved = false;
            padTwoFinger = false;
            invalidate();
            return;
        }
        if (rMousePad.contains(x, y) && padFingers > 0) {
            // 双指里另一根手指抬起
            padFingers = Math.max(0, padFingers - 1);
            if (padFingers == 0) {
                padMoved = false;
                padTwoFinger = false;
            }
            return;
        }
        for (Btn b : btns) {
            if (b.pointer == id) {
                b.pointer = -1;
                b.down = false;
            }
        }
        if (id == throttlePointer) {
            throttlePointer = -1;
            throttle = 0;
        }
        if (id == brakePointer) {
            brakePointer = -1;
            brake = 0;
        }
        if (id == wheelPointer) {
            wheelPointer = -1;
            boolean tapHub = dist(x, y, downX, downY) < 9 * dp && dist(x, y, cx, cy) < R * 0.34f;
            if (tapHub) {
                // 轻点轮心：重力模式 = 校准中位，触屏模式 = 立即回中
                if (prefs.tiltEnabled) {
                    calibrateTilt();
                } else {
                    centerWheel();
                }
            } else if (prefs.tiltEnabled && tiltValid) {
                // 松手后把控制权交回重力：保持当前角度，重新对齐零点，避免跳变
                tiltZero = tiltDeg - (float) Math.toDegrees(angle);
                tiltZeroSet = true;
                returning = false;
            } else if (prefs.autoCenter) {
                returning = true;
            }
        }
    }

    private void cancelAll() {
        for (Btn b : btns) {
            b.down = false;
            b.pointer = -1;
        }
        throttlePointer = -1;
        brakePointer = -1;
        wheelPointer = -1;
        padPointer = -1;
        padFingers = 0;
        padMoved = false;
        padTwoFinger = false;
        mouseAccX = 0;
        mouseAccY = 0;
        mouseLeftUntil = 0;
        mouseRightUntil = 0;
        throttle = 0;
        brake = 0;
        if (prefs.autoCenter) returning = true;
    }

    private void setThrottle(float y) {
        if (prefs.pedalHold) {
            throttle = 1f;
            return;
        }
        float v = (rThrottle.bottom - y) / Math.max(1f, rThrottle.height());
        throttle = Proto.clamp(v, 0f, 1f);
    }

    private void setBrake(float y) {
        if (prefs.pedalHold) {
            brake = 1f;
            return;
        }
        float v = (rBrake.bottom - y) / Math.max(1f, rBrake.height());
        brake = Proto.clamp(v, 0f, 1f);
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        return (float) Math.hypot(x1 - x2, y1 - y2);
    }

    private static float wrap(float a) {
        while (a > Math.PI) a -= (float) (Math.PI * 2);
        while (a < -Math.PI) a += (float) (Math.PI * 2);
        return a;
    }

    // ------------------------------------------------------------------
    // 帧循环
    // ------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        long now = SystemClock.uptimeMillis();
        float dt = lastFrameAt == 0 ? 0.016f : Math.min(0.05f, (now - lastFrameAt) / 1000f);
        lastFrameAt = now;

        updatePhysics(now, dt);
        pushToNet();
        updateRumble(now);

        // fps 统计
        frameCount++;
        if (now - fpsAt > 700) {
            fps = frameCount * 1000f / Math.max(1, now - fpsAt);
            frameCount = 0;
            fpsAt = now;
        }

        drawBackground(c);
        drawWheel(c);
        drawMousePad(c);
        drawControlColumn(c);
        drawHud(c);
        drawToast(c, now);
        if (layoutEditing) drawLayoutEditor(c);

        if (active) postInvalidateOnAnimation();
    }

    /** 重力转向：灵敏度 1.0 时，倾斜多少度算打满舵 */
    private static final float TILT_FULL_DEG = 32f;
    /** 倾斜死区（度）：抑制零点漂移和手抖 */
    private static final float TILT_DEAD_DEG = 1.0f;
    /** 自动取中位前，姿态要保持这么久（毫秒） */
    private static final float TILT_ACQUIRE_MS = 500f;
    /** 重力在屏幕平面内的分量至少要这么大（m/s²）；斜着拿约 5，平放约 0 */
    private static final float TILT_ACQUIRE_PLANAR = 3.5f;

    private void updatePhysics(long now, float dt) {
        int rot = currentRotation();
        tilt.setRotation(rot);
        if (rot != lastRotation) {
            // 屏幕翻转 180° 后重力坐标轴全变了，必须重新对齐中位，否则角度会整体偏掉
            lastRotation = rot;
            tiltZeroSet = false;
        }

        Float dbg = debugTilt;
        if (dbg != null) {
            tiltDeg = dbg.floatValue();
            tiltValid = true;
        }

        boolean enabled = (prefs.tiltEnabled || dbg != null) && prefs.maxAngle > 0;
        boolean tiltDriving = enabled && tiltValid;     // 仅无陀螺仪时的回退路径需要
        if (tiltDriving != lastTiltDriving) {
            lastTiltDriving = tiltDriving;
            acqStartMs = 0;         // 重新开始取中位的采集窗口（中位本身不重取）
        }

        if (wheelPointer >= 0) {
            return;             // 手指正在拖动方向盘，触屏优先
        }

        // 主路径：有陀螺仪就用角速度积分（像转方向盘一样转手机）
        if (enabled && tilt.gyroAvailable()) {
            stepGyro(now, dt, dbg);
            return;
        }

        if (tiltDriving) {
            if (!tiltZeroSet) {
                if (dbg != null) {
                    tiltZero = 0f;
                    tiltZeroSet = true;
                } else {
                    // 只有"端着"的姿势才自动取中位；平放或斜靠时重力在平面内分量太小，
                    // 角度没有意义，取出来的中位会把方向顶死在满舵
                    if (tilt.planar() < TILT_ACQUIRE_PLANAR) {
                        acqStartMs = 0;
                    } else {
                        if (acqStartMs == 0) {
                            acqStartMs = now;
                            acqRef = tiltDeg;
                            acqSum = 0f;
                            acqCount = 0;
                        }
                        acqSum += wrapDeg(tiltDeg - acqRef);
                        acqCount++;
                    }
                    if (acqStartMs == 0 || now - acqStartMs < TILT_ACQUIRE_MS) {
                        // 还没定中位：方向保持回中，等用户端好或手动点轮心
                        returning = true;
                        stepSpring(dt);
                        return;
                    }
                    // 采集窗口内的平均值作为中位，避免用单帧的抖动
                    tiltZero = wrapDeg(acqRef + acqSum / Math.max(1, acqCount));
                    tiltZeroSet = true;
                    prefs.tiltZero = tiltZero;
                    prefs.tiltZeroSaved = true;
                    prefs.saveSync();
                    angle = 0f;
                    vel = 0f;
                    returning = false;
                    lastTick = 0;
                }
            }

            // 方向约定：屏幕 +y 向下，重力在屏幕平面的投影角取反才是"方向盘顺时针"，
            // 所以这里固定取负（相当于永远开启方向反转）
            float delta = -wrapDeg(tiltDeg - tiltZero);

            // 倾斜角先减去死区、归一到 -1..1（满舵 = TILT_FULL_DEG 除以灵敏度），再乘以最大转角
            float ad = Math.abs(delta);
            float usable = ad > TILT_DEAD_DEG ? ad - TILT_DEAD_DEG : 0f;
            float frac = (delta < 0 ? -usable : usable)
                    / (TILT_FULL_DEG / Math.max(0.1f, prefs.tiltSensitivity));
            frac = Proto.clamp(frac, -1f, 1f);

            // 中位固定：不自动跟随姿态，只有用户手动校准才会改

            float targetRad = (float) Math.toRadians(frac * prefs.maxAngle);

            // 时基平滑，避免手抖直接把方向抖出去
            float follow = 1f - (float) Math.exp(-16f * dt);
            angle += (targetRad - angle) * follow;
            vel = 0f;
            returning = false;

            long nowMs = SystemClock.uptimeMillis();
            if (nowMs - lastTiltLogAt > 700
                    && android.util.Log.isLoggable("TiltDrive", android.util.Log.DEBUG)) {
                lastTiltLogAt = nowMs;
                android.util.Log.d("TiltDrive", String.format(java.util.Locale.US,
                        "dbg=%s deg=%.1f zero=%.1f delta=%.1f frac=%.3f angle=%.1f max=%d sens=%.2f",
                        dbg, tiltDeg, tiltZero, delta, frac,
                        Math.toDegrees(angle), prefs.maxAngle, prefs.tiltSensitivity));
            }

            if (prefs.haptics) {
                int tick = Math.round((float) Math.toDegrees(angle) / 15f);
                if (tick != lastTick && now - lastTickAt > 90) {
                    lastTick = tick;
                    lastTickAt = now;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            }
            return;
        }

        // 重力已开但数据不可信（手机放平了）：不能把方向盘卡在刚才的角度，安全回中
        if (prefs.tiltEnabled && !tiltValid && prefs.autoCenter) {
            returning = true;
        }

        if (returning) {
            stepSpring(dt);
        }
    }

    /**
     * 绝对倾角为主 + 陀螺仪平滑加速。
     * 手感：拿着手机摆一个角度，方向盘就停在那个角度，不用一直转。
     */
    private void stepGyro(long now, float dt, Float dbg) {
        if (dbg != null) {
            // 调试钩子：直接给定物理转角，跳过积分
            physRad = (float) Math.toRadians(dbg.floatValue());
        } else {
            if (tilt.gyroAvailable()) {
                float omega = tilt.omegaZ();
                // 静止时估计陀螺零偏，长时间放置也不会自己慢慢转
                if (Math.abs(omega) < 0.10f) {
                    stillMs += dt * 1000f;
                    if (stillMs > 350f) {
                        gyroBias += (omega - gyroBias) * Math.min(1f, 2f * dt);
                    }
                } else {
                    stillMs = 0f;
                }
                // 顺时针转手机（向右打方向）时 wz 为负，取负号后角度为正
                physRad += -(omega - gyroBias) * dt;
            }

            if (tiltValid) {
                if (!tiltZeroSet) {
                    // 中位未定：等姿态稳定取平均；手机平放/斜靠时角度没意义，不取
                    if (tilt.planar() < TILT_ACQUIRE_PLANAR) {
                        acqStartMs = 0;
                    } else {
                        if (acqStartMs == 0) {
                            acqStartMs = now;
                            acqRef = tiltDeg;
                            acqSum = 0f;
                            acqCount = 0;
                        }
                        acqSum += wrapDeg(tiltDeg - acqRef);
                        acqCount++;
                    }
                    if (acqStartMs == 0 || now - acqStartMs < TILT_ACQUIRE_MS) {
                        // 还没定中位：方向保持回中，等端稳或手动点轮心
                        physRad = 0f;
                        angle = 0f;
                        vel = 0f;
                        returning = false;
                        return;
                    }
                    tiltZero = wrapDeg(acqRef + acqSum / Math.max(1, acqCount));
                    tiltZeroSet = true;
                    physRad = 0f;
                    prefs.tiltZero = tiltZero;
                    prefs.tiltZeroSaved = true;
                    prefs.saveSync();
                } else {
                    // 绝对倾角牵引：摆多少度，方向就打多少度
                    float absDeg = -wrapDeg(tiltDeg - tiltZero);
                    if (Math.abs(absDeg) < TILT_DEAD_DEG) absDeg = 0f;
                    float pull = 1f - (float) Math.exp(-20f * dt);
                    physRad += ((float) Math.toRadians(absDeg) - physRad) * pull;
                }
            }
        }

        // 防止一直转下去绕圈
        float lim = (float) (Math.PI * 2);
        if (physRad > lim) physRad = lim;
        if (physRad < -lim) physRad = -lim;

        // 物理转角 -> 方向盘角度（倾斜 TILT_FULL_DEG/灵敏度 度 = 满舵）
        float rangeRad = (float) Math.toRadians(TILT_FULL_DEG
                / Math.max(0.1f, prefs.tiltSensitivity));
        float frac = Proto.clamp(physRad / rangeRad, -1f, 1f);
        float targetRad = frac * (float) Math.toRadians(prefs.maxAngle);
        float follow = 1f - (float) Math.exp(-34f * dt);
        angle += (targetRad - angle) * follow;
        vel = 0f;
        returning = false;

        if (now - lastTiltLogAt > 700
                && android.util.Log.isLoggable("TiltDrive", android.util.Log.DEBUG)) {
            lastTiltLogAt = now;
            android.util.Log.d("TiltDrive", String.format(java.util.Locale.US,
                    "gyro wz=%.3f bias=%.3f phys=%.1f frac=%.3f angle=%.1f max=%d sens=%.2f out=%d dz=%.2f",
                    tilt.omegaZ(), gyroBias, Math.toDegrees(physRad), frac,
                    Math.toDegrees(angle), prefs.maxAngle, prefs.tiltSensitivity,
                    Math.round(net.steer * 100f / 32767f), prefs.deadzone));
        }

        if (prefs.haptics) {
            int tick = Math.round((float) Math.toDegrees(angle) / 15f);
            if (tick != lastTick && now - lastTickAt > 90) {
                lastTick = tick;
                lastTickAt = now;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    /** 松手/失联后的弹簧回中 */
    private void stepSpring(float dt) {
        if (!prefs.autoCenter) return;
        float k = 60f * Math.max(0.2f, prefs.centerStrength);
        float damp = 2f * (float) Math.sqrt(k) * 0.9f;
        vel += (-k * angle - damp * vel) * dt;
        angle += vel * dt;
        if (Math.abs(angle) < 0.004f && Math.abs(vel) < 0.06f) {
            angle = 0;
            vel = 0;
            returning = false;
        }
    }

    private static float wrapDeg(float d) {
        while (d > 180f) d -= 360f;
        while (d < -180f) d += 360f;
        return d;
    }

    private void pushToNet() {
        float maxRad = (float) Math.toRadians(prefs.maxAngle);
        float n = maxRad <= 0f ? 0f : Proto.clamp(angle / maxRad, -1f, 1f);
        if (prefs.invert) n = -n;

        // 死区必须作用在「原始角度」上。
        // 之前先做 pow 曲线再判死区，导致 2% 的死区被曲线放大成 6%（例如 270° 时有 16° 不动）。
        if (Math.abs(n) < prefs.deadzone) {
            n = 0f;
        } else {
            // 死区之外重新线性映射到 0..1，避免刚过死区时跳变
            float sign = n < 0 ? -1f : 1f;
            float over = (Math.abs(n) - prefs.deadzone) / Math.max(0.0001f, 1f - prefs.deadzone);
            n = sign * over;
            n = sign * (float) Math.pow(over, prefs.sensitivity);
        }

        // 输出补偿：把轴值整体抬起，跳过游戏自身的转向死区
        // （比如地平线5 前 ~22% 的摇杆行程是不动的，补偿后 1° 的倾斜就能越过它）
        float comp = Proto.clamp(prefs.deadzoneComp, 0f, 0.4f);
        if (comp > 0.0001f && Math.abs(n) > 0.0001f) {
            float sign = n < 0 ? -1f : 1f;
            float abs = Math.abs(n);
            n = sign * (comp + abs * (1f - comp));
        }

        net.steer = Math.round(n * 32767f);
        net.throttle = Math.round(throttle * 1000f);
        net.brake = Math.round(brake * 1000f);

        // 鼠标：把这一帧累积的位移发出去后清零
        long nowMs = SystemClock.elapsedRealtime();
        net.mouseDx = mouseAccX;
        net.mouseDy = mouseAccY;
        mouseAccX = 0;
        mouseAccY = 0;
        int mb = 0;
        if (nowMs < mouseLeftUntil) mb |= Proto.MOUSE_LEFT;
        if (nowMs < mouseRightUntil) mb |= Proto.MOUSE_RIGHT;
        net.mouseButtons = mb;

        int b = 0;
        int k = 0;
        for (Btn bt : btns) {
            if (bt.isGear()) continue;
            if (isKeyAction(bt.action)) {
                int bit = bt.action - ACTION_KEY_BASE;
                if (bt.down || nowMs < keyLatchUntil[bit]) k |= 1 << bit;
            } else if (bt.down) {
                b |= bt.action;
            }
        }
        net.buttons = b;
        net.keys = k;
    }

    private void updateRumble(long now) {
        int amp = net.getRumble();
        if (!prefs.haptics || amp < 12 || vibrator == null || !vibrator.hasVibrator()) return;
        if (now - lastVibAt < 55) return;
        lastVibAt = now;
        int ms = 45 + amp / 5;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms, Math.max(1, Math.min(255, amp))));
            } else {
                vibrator.vibrate(ms);
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    private void drawBackground(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        pFill.setAlpha(255);
        pFill.setShader(new LinearGradient(0, 0, 0, h, C_BG_TOP, C_BG_BOTTOM, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, pFill);
        pFill.setShader(null);

        // 方向盘后方的暗光晕
        pFill.setAlpha(255);
        pFill.setShader(new RadialGradient(cx, cy, R * 1.05f,
                new int[]{0x2A22417A, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, R * 1.05f, pFill);
        pFill.setShader(null);
    }

    private void drawWheel(Canvas c) {
        // 固定外圈
        pStroke.setStrokeWidth(1.6f * dp);
        pStroke.setColor(0x1FFFFFFF);
        c.drawCircle(cx, cy, R * 1.13f, pStroke);

        // 转向范围的红色弧（贴着轮沿外侧）
        RectF ringRect = new RectF(cx - R * 1.09f, cy - R * 1.09f, cx + R * 1.09f, cy + R * 1.09f);
        pStroke.setStrokeWidth(3 * dp);
        pStroke.setColor(0x4DFF3B4E);
        c.drawArc(ringRect, -90 - prefs.maxAngle, prefs.maxAngle * 2f, false, pStroke);

        // 固定刻度
        pStroke.setStrokeWidth(2 * dp);
        pStroke.setColor(0x33FFFFFF);
        for (int d = 0; d < 360; d += 15) {
            double a = Math.toRadians(d - 90);
            float r1 = R * 1.13f;
            float r2 = r1 + (d % 90 == 0 ? 9 * dp : 5 * dp);
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, pStroke);
        }

        c.save();
        c.translate(cx, cy);
        c.rotate((float) Math.toDegrees(angle));
        drawRim(c);
        drawSpokes(c);
        drawHub(c);
        c.restore();

        // 顶部受光（世界坐标，不随方向盘旋转，制造立体感）
        pStroke.setAlpha(255);
        pStroke.setStrokeWidth(R * 0.13f);
        pStroke.setColor(0x1CFFFFFF);
        c.drawArc(new RectF(cx - R * 0.90f, cy - R * 0.90f, cx + R * 0.90f, cy + R * 0.90f),
                -122, 64, false, pStroke);

        // 12 点参考标记（固定不动）
        pStroke.setStrokeWidth(4 * dp);
        pStroke.setColor(C_ACCENT);
        c.drawLine(cx, cy - R * 1.045f, cx, cy - R * 1.115f, pStroke);

        // 轮心读数（不随轮子旋转，保证可读）
        pText.setShadowLayer(4 * dp, 0, 1.5f * dp, 0xCC000000);
        pText.setTextSize(R * 0.16f);
        pText.setColor(0xFFFFFFFF);
        String deg = String.format(Locale.US, "%d°", Math.round(Math.toDegrees(angle)));
        c.drawText(deg, cx, cy + R * 0.065f, pText);
        pText.setTextSize(R * 0.062f);
        pText.setColor(C_TEXT_DIM);
        c.drawText("转角", cx, cy - R * 0.085f, pText);
        pText.clearShadowLayer();
    }

    private void drawRim(Canvas c) {
        float rimR = R * 0.90f;
        float rimW = R * 0.19f;

        pStroke.setStrokeWidth(rimW);
        pStroke.setAlpha(255);
        pStroke.setShader(new SweepGradient(0, 0,
                new int[]{0xFF2A303A, 0xFF3B434E, 0xFF48515E, 0xFF39414C,
                        0xFF2A303A, 0xFF424B57, 0xFF2A303A},
                new float[]{0f, 0.10f, 0.26f, 0.44f, 0.60f, 0.80f, 1f}));
        c.drawCircle(0, 0, rimR, pStroke);
        pStroke.setShader(null);

        // 内外边高光
        pStroke.setStrokeWidth(1.4f * dp);
        pStroke.setColor(0x66FFFFFF);
        c.drawCircle(0, 0, rimR - rimW * 0.5f + 0.8f * dp, pStroke);
        pStroke.setColor(0x55FFFFFF);
        c.drawCircle(0, 0, rimR + rimW * 0.5f - 0.8f * dp, pStroke);

        // 3 点 / 9 点握把加厚
        RectF g = new RectF(-rimR, -rimR, rimR, rimR);
        pStroke.setStrokeWidth(rimW * 1.30f);
        pStroke.setColor(0x40000000);
        c.drawArc(g, -36, 72, false, pStroke);
        c.drawArc(g, 144, 72, false, pStroke);

        pStroke.setStrokeWidth(1.1f * dp);
        pStroke.setColor(0x2EFFFFFF);
        c.drawArc(g, -31, 62, false, pStroke);
        c.drawArc(g, 149, 62, false, pStroke);
    }

    private void drawSpokes(Canvas c) {
        float w = R * 0.150f;
        float inner = R * 0.25f;
        float outer = R * 0.805f;

        Path p = new Path();
        p.addRoundRect(inner, -w / 2f, outer, w / 2f, w / 2f, w / 2f, Path.Direction.CW);

        pFill.setAlpha(255);
        pFill.setShader(new LinearGradient(0, -w / 2f, 0, w / 2f,
                0xFF66717F, 0xFF2E3541, Shader.TileMode.CLAMP));
        c.drawPath(p, pFill);
        pFill.setShader(null);

        pFill.setColor(0xFF3A424E);
        c.save();
        c.rotate(180);
        c.drawPath(p, pFill);
        c.restore();
        c.save();
        c.rotate(90);
        c.drawPath(p, pFill);
        c.restore();

        // 辐条高光线
        pStroke.setStrokeWidth(1.1f * dp);
        pStroke.setColor(0x22FFFFFF);
        c.drawLine(inner + w * 0.6f, -w * 0.36f, outer - w * 0.5f, -w * 0.36f, pStroke);
    }

    private void drawHub(Canvas c) {
        float hr = R * 0.285f;
        pFill.setAlpha(255);
        pFill.setShader(new RadialGradient(-hr * 0.35f, -hr * 0.45f, hr * 1.9f,
                new int[]{0xFF67717F, 0xFF3B434F, 0xFF1B2028},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(0, 0, hr, pFill);
        pFill.setShader(null);

        pStroke.setStrokeWidth(2 * dp);
        pStroke.setColor(0xFF6E798A);
        c.drawCircle(0, 0, hr, pStroke);
        pStroke.setStrokeWidth(1 * dp);
        pStroke.setColor(0x44FFFFFF);
        c.drawCircle(0, 0, hr * 0.86f, pStroke);

        // 两侧小拨片，像真方向盘的换挡拨片
        pFill.setColor(0xFF3B4350);
        RectF pad = new RectF(-hr * 0.98f, -hr * 0.17f, -hr * 0.72f, hr * 0.17f);
        c.drawRoundRect(pad, hr * 0.09f, hr * 0.09f, pFill);
        pad.offset(hr * 1.70f, 0);
        c.drawRoundRect(pad, hr * 0.09f, hr * 0.09f, pFill);
    }

    /** 鼠标触摸板：左侧圆角区域，带轻微网格和提示文字 */
    private void drawMousePad(Canvas c) {
        if (rMousePad.width() <= 1 || rMousePad.height() <= 1) return;

        float radius = 16 * dp;
        boolean active = padPointer >= 0;

        // 底色
        pFill.setAlpha(255);
        pFill.setShader(null);
        pFill.setColor(active ? 0xFF141C26 : 0xFF0E131B);
        c.drawRoundRect(rMousePad, radius, radius, pFill);

        // 细网格（每 26dp 一格，很淡）
        float step = 26 * dp;
        pStroke.setAlpha(255);
        pStroke.setShader(null);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeWidth(1 * dp);
        pStroke.setColor(0x14FFFFFF);
        c.save();
        Path clip = new Path();
        clip.addRoundRect(rMousePad, radius, radius, Path.Direction.CW);
        c.clipPath(clip);
        for (float gx = rMousePad.left + step; gx < rMousePad.right; gx += step) {
            c.drawLine(gx, rMousePad.top, gx, rMousePad.bottom, pStroke);
        }
        for (float gy = rMousePad.top + step; gy < rMousePad.bottom; gy += step) {
            c.drawLine(rMousePad.left, gy, rMousePad.right, gy, pStroke);
        }
        c.restore();

        // 边框
        pStroke.setAlpha(255);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeWidth(1.6f * dp);
        pStroke.setColor(active ? 0xFF4FC3F7 : 0x33FFFFFF);
        c.drawRoundRect(rMousePad, radius, radius, pStroke);

        // 手指位置的小圆点
        if (active) {
            pFill.setAlpha(255);
            pFill.setShader(null);
            pFill.setColor(0x884FC3F7);
            c.drawCircle(padLastX, padLastY, 16 * dp, pFill);
            pFill.setColor(0xCC4FC3F7);
            c.drawCircle(padLastX, padLastY, 6 * dp, pFill);
        }

        // 文字提示
        pText.setAlpha(255);
        pText.setShader(null);
        pText.setTextSize(11.5f * dp);
        pText.setColor(0x99D7DEEA);
        c.drawText("鼠标", rMousePad.centerX(), rMousePad.top + 20 * dp, pText);
        pText.setTextSize(9.5f * dp);
        pText.setColor(0x66D7DEEA);
        c.drawText("滑动=移动", rMousePad.centerX(), rMousePad.centerY() - 6 * dp, pText);
        c.drawText("轻点=左键", rMousePad.centerX(), rMousePad.centerY() + 12 * dp, pText);
        c.drawText("双指=右键", rMousePad.centerX(), rMousePad.centerY() + 30 * dp, pText);
    }
    private void drawControlColumn(Canvas c) {
        drawPedal(c, rThrottle, throttle, C_THROTTLE, C_THROTTLE_HI, "油门");
        drawPedal(c, rBrake, brake, C_BRAKE, C_BRAKE_HI, "刹车");
        for (Btn b : btns) {
            drawBtn(c, b);
        }
    }

    private void drawPedal(Canvas c, RectF r, float v, int baseColor, int hiColor, String label) {
        float rad = r.width() * 0.42f;
        pFill.setAlpha(255);
        pFill.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom,
                0xFF161C25, 0xFF0A0E14, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, pFill);
        pFill.setShader(null);

        if (v > 0.002f) {
            Path clip = new Path();
            clip.addRoundRect(r, rad, rad, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            float top = r.bottom - r.height() * v;
            pFill.setShader(new LinearGradient(r.left, r.bottom, r.left, top,
                    baseColor, hiColor, Shader.TileMode.CLAMP));
            c.drawRect(r.left, top, r.right, r.bottom, pFill);
            pFill.setShader(null);
            pFill.setColor(0xB3FFFFFF);
            c.drawRect(r.left + 3 * dp, top, r.right - 3 * dp, top + 2 * dp, pFill);
            c.restore();
        }

        // 刻度
        pStroke.setStrokeWidth(1 * dp);
        pStroke.setColor(0x26FFFFFF);
        for (int i = 1; i < 4; i++) {
            float y = r.top + r.height() * i / 4f;
            c.drawLine(r.left + 7 * dp, y, r.left + 15 * dp, y, pStroke);
            c.drawLine(r.right - 15 * dp, y, r.right - 7 * dp, y, pStroke);
        }

        pStroke.setStrokeWidth(1.8f * dp);
        pStroke.setColor(0xFF3C4553);
        c.drawRoundRect(r, rad, rad, pStroke);

        pText.setShadowLayer(4 * dp, 0, 1.5f * dp, 0xCC000000);
        pText.setTextSize(12.5f * dp);
        pText.setColor(0xFFFFFFFF);
        c.drawText(label, r.centerX(), r.top + 18 * dp, pText);
        pText.setTextSize(15 * dp);
        c.drawText(Math.round(v * 100) + "%", r.centerX(), r.bottom - 13 * dp, pText);
        pText.clearShadowLayer();
    }

    private void drawBtn(Canvas c, Btn b) {
        int baseColor = colorForAction(b.action);
        pFill.setColor(b.down ? baseColor : 0xFF151922);
        c.drawCircle(b.x, b.y, b.r, pFill);

        pStroke.setStrokeWidth(1.4f * dp);
        pStroke.setColor(b.down ? 0xFFFFFFFF : C_LINE);
        c.drawCircle(b.x, b.y, b.r, pStroke);

        pText.setTextSize(b.r * 0.60f);
        pText.setColor(b.down ? 0xFF0A0D12 : C_TEXT);
        c.drawText(b.label, b.x, b.y + b.r * 0.21f, pText);
    }

    private void drawHud(Canvas c) {
        if (!prefs.showHud) return;
        boolean right = prefs.leftHanded;
        float ax = right ? getWidth() - 16 * dp : 16 * dp;
        float ay = 17 * dp;
        boolean conn = net.isConnected();

        String l1;
        int color1;
        if (conn) {
            l1 = "已连接 " + net.getPeerIp();
            color1 = 0xFF3BE38B;
        } else if (net.getPeerLabel().length() > 0) {
            l1 = "连接中 " + net.getPeerIp();
            color1 = 0xFFFFC048;
        } else {
            l1 = "搜索电脑中…";
            color1 = 0xFF8A93A3;
        }

        String l2;
        String mode = prefs.tiltEnabled ? (tilt.gyroAvailable() ? "陀螺仪转向" : "重力转向") : "";
        if (conn) {
            l2 = (mode.length() > 0 ? mode + " · " : "") + "延迟 " + net.getRtt() + "ms · "
                    + (net.isPadOk() ? "虚拟手柄就绪"
                    : (net.isFallback() ? "键盘兜底模式" : "PC 未就绪"));
        } else if (mode.length() > 0) {
            l2 = mode + "已开 · 等待电脑";
        } else {
            l2 = "请在电脑上运行 WheelBridge.exe";
        }
        if (prefs.showFps) l2 = l2 + " · " + Math.round(fps) + "fps";

        float maxW = Math.max(150 * dp, R * 1.02f);
        pLeft.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);

        pLeft.setTextSize(12.5f * dp);
        l1 = fitText(pLeft, l1, maxW);
        float w1 = pLeft.measureText(l1);

        pLeft.setTextSize(10.5f * dp);
        l2 = fitText(pLeft, l2, maxW);
        float w2 = pLeft.measureText(l2);

        float panelW = Math.max(w1, w2) + 22 * dp;
        float panelH = 42 * dp;
        float panelLeft = right ? (ax + 11 * dp - panelW) : (ax - 11 * dp);
        float panelTop = ay - 6 * dp;
        RectF pr = new RectF(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH);

        pFill.setColor(0xB3000000);
        c.drawRoundRect(pr, 12 * dp, 12 * dp, pFill);
        pStroke.setStrokeWidth(1 * dp);
        pStroke.setColor(0x1FFFFFFF);
        c.drawRoundRect(pr, 12 * dp, 12 * dp, pStroke);

        pLeft.setTextSize(12.5f * dp);
        pLeft.setColor(color1);
        c.drawText(l1, ax, panelTop + 17 * dp, pLeft);
        pLeft.setTextSize(10.5f * dp);
        pLeft.setColor(C_TEXT_DIM);
        c.drawText(l2, ax, panelTop + 32 * dp, pLeft);
    }

    private static String fitText(Paint p, String s, float maxW) {
        if (s == null) return "";
        if (p.measureText(s) <= maxW) return s;
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + "…") > maxW) n--;
        return s.substring(0, n) + "…";
    }

    /** 布局编辑模式的覆盖层：虚线环 + 顶部提示 + 底部「完成/重置」 */
    private void drawLayoutEditor(Canvas c) {
        float w = getWidth();
        float h = getHeight();

        pStroke.setAlpha(255);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeWidth(2 * dp);
        pStroke.setColor(0x99FFD24A);
        for (Btn b : btns) {
            c.drawCircle(b.x, b.y, b.r + 5 * dp, pStroke);
        }

        pText.setTextSize(12.5f * dp);
        String hint = "拖动排列；轻点按钮可改名/删除/换功能；点「完成」保存";
        float tw = pText.measureText(hint) + 34 * dp;
        RectF bar = new RectF(w / 2f - tw / 2f, 10 * dp, w / 2f + tw / 2f, 46 * dp);
        pFill.setColor(0xD9000000);
        c.drawRoundRect(bar, 12 * dp, 12 * dp, pFill);
        pText.setColor(0xFFFFD24A);
        c.drawText(hint, w / 2f, 32 * dp, pText);

        drawEditButton(c, editAddRect, "+ 新增", 0xFF58C6FF);
        drawEditButton(c, editDoneRect, "完成", 0xFF2BD07E);
        drawEditButton(c, editResetRect, "重置", 0xFF3E4756);
    }

    private void drawEditButton(Canvas c, RectF r, String label, int color) {
        pFill.setColor(color);
        c.drawRoundRect(r, r.height() / 2f, r.height() / 2f, pFill);
        pText.setTextSize(13 * dp);
        pText.setColor(0xFF0A0D12);
        c.drawText(label, r.centerX(), r.centerY() + 5 * dp, pText);
    }

    private void drawToast(Canvas c, long now) {
        if (now > toastUntil || toast.length() == 0) return;
        float a = Math.min(1f, (toastUntil - now) / 500f);
        pText.setTextSize(13 * dp);
        float w = pText.measureText(toast) + 36 * dp;
        float h = 34 * dp;
        float left = getWidth() / 2f - w / 2f;
        float top = getHeight() - h - 16 * dp;

        pFill.setColor((((int) (0xE6 * a)) << 24) | 0x000000);
        c.drawRoundRect(new RectF(left, top, left + w, top + h), h / 2f, h / 2f, pFill);
        pText.setColor(0xFFFFFFFF);
        c.drawText(toast, getWidth() / 2f, top + h * 0.65f, pText);
    }
}
