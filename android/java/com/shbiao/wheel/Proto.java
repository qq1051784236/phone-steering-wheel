package com.shbiao.wheel;

/**
 * 通信协议常量与打包工具。字节布局见 docs/protocol.md。
 * 全部小端序，定长，不依赖任何第三方库。
 */
public final class Proto {

    /** 默认 UDP 端口 */
    public static final int DEFAULT_PORT = 27015;

    public static final int PKT_IN_LEN = 28;
    /** 旧版输入包长度（无 keys 字段），PC 端仍然兼容 */
    public static final int PKT_IN_LEN_OLD = 20;
    public static final int PKT_FB_LEN = 12;
    public static final int PKT_DISC_LEN = 4;

    /** 手机 -> PC 输入包 */
    public static final byte[] MAGIC_IN = {'S', 'W', 'I', '1'};
    /** PC -> 手机 反馈包 */
    public static final byte[] MAGIC_FB = {'S', 'W', 'R', '1'};
    /** 手机 -> PC 发现包 */
    public static final byte[] MAGIC_DISC = {'S', 'W', 'D', '1'};

    // ---- 按键位 ----
    public static final int BTN_HANDBRAKE = 1;
    public static final int BTN_HORN = 1 << 1;
    public static final int BTN_SHIFT_UP = 1 << 2;
    public static final int BTN_SHIFT_DOWN = 1 << 3;
    public static final int BTN_LOOK_LEFT = 1 << 4;
    public static final int BTN_LOOK_RIGHT = 1 << 5;
    public static final int BTN_BACK = 1 << 6;
    public static final int BTN_START = 1 << 7;

    // ---- 快捷键位（keys 字段，走键盘通道；对应 ETS2 默认键位）----
    public static final int KEY_ENGINE = 1;          // 启动发动机   E
    public static final int KEY_HANDBRAKE = 1 << 1;  // 手刹         空格
    public static final int KEY_LIGHTS = 1 << 2;     // 车灯调节     L
    public static final int KEY_WIPERS = 1 << 3;     // 雨刷调节     P
    public static final int KEY_SIGNAL_LEFT = 1 << 4;  // 左转向灯   [
    public static final int KEY_SIGNAL_RIGHT = 1 << 5; // 右转向灯   ]
    public static final int KEY_INTERACT = 1 << 6;   // 交互         Enter
    public static final int KEY_TRAILER = 1 << 7;    // 挂车连接     T
    public static final int KEY_CAM_INTERIOR = 1 << 8; // 车内视角   1
    public static final int KEY_CAM_TOP = 1 << 9;    // 高空视角     3
    public static final int KEY_GEAR_UP = 1 << 10;   // 升挡         Shift
    public static final int KEY_GEAR_DOWN = 1 << 11; // 降挡         Ctrl
    public static final int KEY_ESC = 1 << 12;       // 游戏菜单      Esc
    public static final int KEY_HORN = 1 << 13;      // 喇叭          H

    // ---- 鼠标按键位 ----
    public static final int MOUSE_LEFT = 1;
    public static final int MOUSE_RIGHT = 1 << 1;

    // ---- 反馈包 status 位 ----
    public static final int ST_PAD_OK = 1;
    public static final int ST_FALLBACK = 1 << 1;
    public static final int ST_RUNNING = 1 << 2;

    private Proto() {
    }

    public static byte[] buildInput(int seq, int steer, int throttle, int brake, int buttons, int keys,
                                      int mouseDx, int mouseDy, int mouseButtons, int timeMs) {
        byte[] b = new byte[PKT_IN_LEN];
        System.arraycopy(MAGIC_IN, 0, b, 0, 4);
        putInt(b, 4, seq);
        putShort(b, 8, steer);
        putShort(b, 10, clamp(throttle, 0, 1000));
        putShort(b, 12, clamp(brake, 0, 1000));
        putShort(b, 14, buttons);
        putShort(b, 20, keys);
        putShort(b, 22, clamp(mouseDx, -32768, 32767));
        putShort(b, 24, clamp(mouseDy, -32768, 32767));
        putShort(b, 26, mouseButtons & 0xFFFF);
        putInt(b, 16, timeMs);
        return b;
    }

    public static boolean matches(byte[] data, int len, byte[] magic) {
        if (len < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) return false;
        }
        return true;
    }

    public static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    public static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    public static int getInt(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
