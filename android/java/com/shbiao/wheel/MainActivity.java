package com.shbiao.wheel;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

/** 唯一界面：全屏横屏的遥控面板。 */
public final class MainActivity extends Activity implements ControlView.Host, NetClient.Listener {

    private Prefs prefs;
    private NetClient net;
    private ControlView view;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 固定横屏方向：运行中不随手机翻转，避免界面倒转、重力角度整体偏掉
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);

        prefs = new Prefs(this);
        net = new NetClient();
        view = new ControlView(this, prefs, net);
        view.setHost(this);
        setContentView(view);
        hideSystemUi();

        // 调试钩子：--ef debug_tilt 20 可绕过传感器直接给定倾角
        float dbg = getIntent().getFloatExtra("debug_tilt", Float.NaN);
        if (!Float.isNaN(dbg)) view.setDebugTilt(dbg);
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        float dbg = intent.getFloatExtra("debug_tilt", Float.NaN);
        if (!Float.isNaN(dbg)) view.setDebugTilt(dbg);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        view.setActive(true);
        net.start(prefs, this);
    }

    @Override
    protected void onPause() {
        view.setActive(false);
        net.zero();
        net.stop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        net.stop();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    // ---------------- ControlView.Host ----------------

    @Override
    public void onOpenSettings() {
        SettingsDialog.show(this, prefs, new Runnable() {
            @Override
            public void run() {
                if (prefs.tiltEnabled && !view.isTiltAvailable()) {
                    view.showToast("这台手机没有陀螺仪/重力传感器，体感转向不可用");
                }
                view.refreshLayout();
                view.centerWheel();
                net.stop();
                net.start(prefs, MainActivity.this);
                view.showToast("设置已保存");
            }
        }, new Runnable() {
            @Override
            public void run() {
                view.setLayoutEditing(true);
                view.showToast("拖动按钮到想要的位置，点底部「完成」保存");
            }
        });
    }

    // ---------------- NetClient.Listener ----------------

    @Override
    public void onToast(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                view.showToast(msg);
            }
        });
    }

    @Override
    public void onPeer(final String name, final String ip) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                view.showToast("发现电脑 " + (name.length() > 0 ? name : ip));
            }
        });
    }

    @Override
    public void onLink(final boolean connected) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (connected) {
                    Toast.makeText(MainActivity.this, "已连接电脑", Toast.LENGTH_SHORT).show();
                } else {
                    view.showToast("连接已断开");
                }
            }
        });
    }
}
