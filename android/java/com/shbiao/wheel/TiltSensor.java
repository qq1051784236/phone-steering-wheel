package com.shbiao.wheel;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.util.Locale;

/**
 * 重力感应：把「手机在屏幕平面内的倾斜角」换算成方向盘角度。
 *
 * <p>用法想象成手里握着一个方向盘：把手机右侧压低 = 向右打方向，角度为正。
 * 传感器给的是设备坐标（竖屏基准），这里按当前屏幕旋转方向重映射到屏幕坐标，
 * 再取重力在屏幕平面内投影的方向角。</p>
 *
 * <p>手机接近水平放平时（重力几乎垂直于屏幕），平面内投影太小、角度不可信，
 * 此时 {@link #valid()} 返回 false，由界面提示用户把手机立起来。</p>
 */
public final class TiltSensor implements SensorEventListener {

    public interface Listener {
        void onTilt(float degrees, boolean valid);
    }

    /** 平面内重力分量小于这个值（m/s²）就认为手机太水平，角度不可信 */
    private static final float MIN_PLANAR_G = 2.5f;
    /** 加速度计低通系数（TYPE_GRAVITY 已由系统平滑，不需要） */
    private static final float LP = 0.18f;
    private static final String TAG = "TiltSensor";

    private final SensorManager sm;
    private final Sensor sensor;
    private final Sensor gyro;
    private final boolean needLowpass;
    private final float[] lp = new float[3];
    private boolean hasLp;
    private volatile float omegaZ;

    private int rotation = Surface.ROTATION_0;
    private Listener listener;

    private volatile float deg;
    private volatile boolean valid;
    /** 重力在屏幕平面内的分量大小（m/s²），手机越接近平放越小 */
    private volatile float planar;
    private boolean started;
    private long lastLogAt;

    public TiltSensor(Context ctx, Listener l) {
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = null;
        if (sm != null) {
            s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY);
            if (s == null) s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }
        sensor = s;
        needLowpass = (s != null && s.getType() == Sensor.TYPE_ACCELEROMETER);
        gyro = (sm == null) ? null : sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        listener = l;
    }

    public boolean available() {
        return sensor != null;
    }

    /** 屏幕旋转方向（Surface.ROTATION_*），横屏 90/270 时映射不同 */
    public void setRotation(int r) {
        if (r != rotation) {
            rotation = r;
            valid = false;      // 转屏后需要重新确认
        }
    }

    public void start() {
        if (started || sensor == null || sm == null) return;
        try {
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
            if (gyro != null) {
                sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME);
            }
            started = true;
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        if (!started || sm == null) return;
        try {
            sm.unregisterListener(this);
        } catch (Exception ignored) {
        }
        started = false;
        hasLp = false;
        valid = false;
    }

    public float degrees() {
        return deg;
    }

    public boolean valid() {
        return valid;
    }

    /** 重力在屏幕平面内的分量大小，用来判断是不是已经端起来了 */
    public float planar() {
        return planar;
    }

    /** 是否有陀螺仪 */
    public boolean gyroAvailable() {
        return gyro != null;
    }

    /** 绕屏幕法线的角速度（rad/s），顺时针为负 */
    public float omegaZ() {
        return omegaZ;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            // 绕屏幕法线（设备 z 轴）的角速度，正是"像方向盘一样转手机"的那一轴
            omegaZ = e.values[2];
            return;
        }

        float x = e.values[0];
        float y = e.values[1];
        float z = e.values[2];

        if (needLowpass) {
            if (!hasLp) {
                lp[0] = x;
                lp[1] = y;
                lp[2] = z;
                hasLp = true;
            } else {
                lp[0] += (x - lp[0]) * LP;
                lp[1] += (y - lp[1]) * LP;
                lp[2] += (z - lp[2]) * LP;
            }
            x = lp[0];
            y = lp[1];
            z = lp[2];
        }

        // 设备坐标 -> 屏幕坐标
        float sx;
        float sy;
        switch (rotation) {
            case Surface.ROTATION_90:
                sx = y;
                sy = -x;
                break;
            case Surface.ROTATION_180:
                sx = -x;
                sy = -y;
                break;
            case Surface.ROTATION_270:
                sx = -y;
                sy = x;
                break;
            default:
                sx = x;
                sy = y;
                break;
        }

        float planar = (float) Math.hypot(sx, sy);
        this.planar = planar;
        if (planar < MIN_PLANAR_G) {
            valid = false;
            if (listener != null) listener.onTilt(deg, false);
            return;
        }

        // atan2(sx, sy)：手机竖直时重力指向屏幕 +y（向下）→ 0°；
        // 右侧压低时 sx 变正 → 角度为正（向右打方向）
        deg = (float) Math.toDegrees(Math.atan2(sx, sy));
        valid = true;
        if (listener != null) listener.onTilt(deg, true);

        long now = SystemClock.elapsedRealtime();
        if (now - lastLogAt > 500 && Log.isLoggable(TAG, Log.DEBUG)) {
            lastLogAt = now;
            Log.d(TAG, String.format(Locale.US,
                    "rot=%d raw=(%.2f,%.2f,%.2f) screen=(%.2f,%.2f) deg=%.1f",
                    rotation, x, y, z, sx, sy, deg));
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
