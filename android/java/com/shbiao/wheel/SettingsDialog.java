package com.shbiao.wheel;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.text.DecimalFormat;

/** 设置面板：纯平台控件，无 AndroidX 依赖。 */
public final class SettingsDialog {

    private SettingsDialog() {
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static TextView header(Context c, String t) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextColor(0xFF8A93A3);
        v.setTextSize(11.5f);
        v.setPadding(0, dp(c, 14), 0, dp(c, 3));
        return v;
    }

    private static EditText edit(Context c, String value, String hint, int type) {
        EditText e = new EditText(c);
        e.setText(value);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextSize(14f);
        e.setSingleLine(true);
        e.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        return e;
    }

    private static Switch toggle(Context c, String label, boolean checked) {
        Switch s = new Switch(c);
        s.setText(label);
        s.setTextSize(13f);
        s.setTextColor(0xFFD7DEEA);
        s.setChecked(checked);
        s.setPadding(0, dp(c, 2), 0, dp(c, 2));
        return s;
    }

    private static RadioGroup radio(Context c, int[] values, String suffix, int selected) {
        RadioGroup rg = new RadioGroup(c);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        for (int v : values) {
            RadioButton rb = new RadioButton(c);
            rb.setId(v);
            rb.setText(v + suffix);
            rb.setTextSize(13f);
            rb.setTextColor(0xFFD7DEEA);
            rb.setPadding(0, 0, dp(c, 8), 0);
            rg.addView(rb, new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (v == selected) rg.check(v);
        }
        return rg;
    }

    /** 带实时数值显示的滑杆行 */
    private static final class Seek {
        final LinearLayout root;
        final SeekBar bar;
        final TextView label;
        final float min, max;
        final String name, suffix, pattern;

        Seek(Context c, String name, float min, float max, float value, String pattern, String suffix) {
            this.name = name;
            this.min = min;
            this.max = max;
            this.pattern = pattern;
            this.suffix = suffix;

            root = new LinearLayout(c);
            root.setOrientation(LinearLayout.VERTICAL);

            label = new TextView(c);
            label.setTextSize(13f);
            label.setTextColor(0xFFD7DEEA);

            bar = new SeekBar(c);
            bar.setMax(1000);
            bar.setProgress(toProgress(value));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    refresh();
                }

                @Override
                public void onStartTrackingTouch(SeekBar sb) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar sb) {
                }
            });

            root.addView(label);
            root.addView(bar);
            refresh();
        }

        private int toProgress(float v) {
            float t = (v - min) / (max - min);
            return (int) Math.max(0, Math.min(1000, Math.round(t * 1000f)));
        }

        float value() {
            return min + (max - min) * bar.getProgress() / 1000f;
        }

        void setValue(float v) {
            bar.setProgress(toProgress(v));
            refresh();
        }

        private void refresh() {
            label.setText(name + "  " + new DecimalFormat(pattern).format(value()) + suffix);
        }
    }

    public static void show(final Context ctx, final Prefs prefs, final Runnable onSaved,
                            final Runnable onEditLayout) {
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(ctx, 18);
        box.setPadding(p, dp(ctx, 4), p, dp(ctx, 4));

        // ---- 游戏配置档 ----
        box.addView(header(ctx, "游戏配置（功能键按游戏切换，可各自单独自定义）"));
        final RadioGroup rgProfile = new RadioGroup(ctx);
        rgProfile.setOrientation(RadioGroup.HORIZONTAL);
        String[] profileNames = {"欧卡2", "地平线5"};
        for (int i = 0; i < profileNames.length; i++) {
            RadioButton rb = new RadioButton(ctx);
            rb.setId(i);
            rb.setText(profileNames[i]);
            rb.setTextSize(13f);
            rb.setChecked(prefs.profile == i);
            rgProfile.addView(rb);
        }
        box.addView(rgProfile);

        // ---- 连接 ----
        box.addView(header(ctx, "连接  留空地址 = 自动搜索同一 Wi-Fi 下的电脑"));
        final EditText host = edit(ctx, prefs.host, "电脑 IP，例如 192.168.31.189",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(host);
        final EditText port = edit(ctx, String.valueOf(prefs.port), "端口",
                InputType.TYPE_CLASS_NUMBER);
        box.addView(port);

        // ---- 转向 ----
        box.addView(header(ctx, "单侧最大转角"));
        final RadioGroup rgAngle = radio(ctx, new int[]{90, 120, 180, 270}, "°", prefs.maxAngle);
        box.addView(rgAngle);

        final Seek sens = new Seek(ctx, "转向灵敏度（越小越线性）", 1.0f, 2.5f, prefs.sensitivity, "0.00", "");
        box.addView(sens.root);

        final Seek dead = new Seek(ctx, "转向死区", 0f, 15f, prefs.deadzone * 100f, "0", "%");
        box.addView(dead.root);

        final Switch swCenter = toggle(ctx, "松手自动回正", prefs.autoCenter);
        box.addView(swCenter);
        final Seek strength = new Seek(ctx, "回正力度", 0.3f, 1.5f, prefs.centerStrength, "0.00", "");
        box.addView(strength.root);

        // ---- 重力感应 ----
        box.addView(header(ctx, "体感转向（陀螺仪）  像转方向盘一样转手机；轻点屏幕中央的轮心回正"));
        final Switch swTilt = toggle(ctx, "启用体感转向（触屏仍然优先）", prefs.tiltEnabled);
        box.addView(swTilt);
        final Seek tiltSens = new Seek(ctx, "体感灵敏度（越大越灵敏）", 0.10f, 2.00f, prefs.tiltSensitivity, "0.00", "×");
        box.addView(tiltSens.root);
        // 游戏死区补偿：跳过游戏自身的转向空程（地平线5 建议 20~25%）
        final Seek comp = new Seek(ctx, "游戏死区补偿（跳过游戏自身的空程）", 0f, 40f,
                prefs.deadzoneComp * 100f, "0", "%");
        box.addView(comp.root);

        // ---- 手感 ----
        box.addView(header(ctx, "手感与显示"));
        final RadioGroup rgHz = radio(ctx, new int[]{30, 45, 60, 90}, " Hz", prefs.sendHz);
        box.addView(rgHz);
        final Switch swLeft = toggle(ctx, "左手模式（按键列与踏板左右互换）", prefs.leftHanded);
        box.addView(swLeft);
        final Switch swInv = toggle(ctx, "反转转向", prefs.invert);
        box.addView(swInv);
        final Switch swHold = toggle(ctx, "踏板按住即 100%（否则按位置模拟）", prefs.pedalHold);
        box.addView(swHold);
        final Switch swHaptic = toggle(ctx, "触感反馈（刻度震动 / 游戏力反馈）", prefs.haptics);
        box.addView(swHaptic);
        final Switch swHud = toggle(ctx, "显示状态栏", prefs.showHud);
        box.addView(swHud);
        final Switch swFps = toggle(ctx, "显示帧率", prefs.showFps);
        box.addView(swFps);

        // ---- 按钮布局 ----
        box.addView(header(ctx, "按钮布局"));
        final Button btnLayout = new Button(ctx);
        btnLayout.setText("自定义按钮（增删 / 改名 / 换功能 / 拖动）");
        btnLayout.setTextSize(13f);
        box.addView(btnLayout);

        // ---- 恢复默认 ----
        final Button reset = new Button(ctx);
        reset.setText("恢复默认设置");
        reset.setTextSize(13f);
        box.addView(reset);

        final ScrollView scroll = new ScrollView(ctx);
        scroll.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(ctx)
                .setTitle("方向盘设置")
                .setView(scroll)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        prefs.host = host.getText().toString().trim();
                        int pv = Proto.DEFAULT_PORT;
                        try {
                            pv = Integer.parseInt(port.getText().toString().trim());
                        } catch (Exception ignored) {
                        }
                        prefs.port = (pv >= 1 && pv <= 65535) ? pv : Proto.DEFAULT_PORT;
                        int newProfile = rgProfile.getCheckedRadioButtonId();
                        if (rgAngle.getCheckedRadioButtonId() > 0) {
                            prefs.maxAngle = rgAngle.getCheckedRadioButtonId();
                        }
                        prefs.sensitivity = sens.value();
                        prefs.deadzone = dead.value() / 100f;
                        prefs.autoCenter = swCenter.isChecked();
                        prefs.centerStrength = strength.value();
                        prefs.tiltEnabled = swTilt.isChecked();
                        prefs.tiltSensitivity = tiltSens.value();
                        prefs.deadzoneComp = comp.value() / 100f;
                        if (rgHz.getCheckedRadioButtonId() > 0) {
                            prefs.sendHz = rgHz.getCheckedRadioButtonId();
                        }
                        prefs.leftHanded = swLeft.isChecked();
                        prefs.invert = swInv.isChecked();
                        prefs.pedalHold = swHold.isChecked();
                        prefs.haptics = swHaptic.isChecked();
                        prefs.showHud = swHud.isChecked();
                        prefs.showFps = swFps.isChecked();
                        // 先把手感参数存进当前档，再切到目标档（两档互不干扰）
                        if (newProfile >= 0 && newProfile != prefs.profile) {
                            prefs.switchProfile(newProfile);
                        } else {
                            prefs.save();
                        }
                        if (onSaved != null) onSaved.run();
                    }
                })
                .setNegativeButton("取消", null)
                .create();

        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs d = new Prefs(ctx);
                d.reset();
                host.setText(d.host);
                port.setText(String.valueOf(d.port));
                rgAngle.check(d.maxAngle);
                sens.setValue(d.sensitivity);
                dead.setValue(d.deadzone * 100f);
                swCenter.setChecked(d.autoCenter);
                strength.setValue(d.centerStrength);
                swTilt.setChecked(d.tiltEnabled);
                tiltSens.setValue(d.tiltSensitivity);
                rgHz.check(d.sendHz);
                swLeft.setChecked(d.leftHanded);
                swInv.setChecked(d.invert);
                swHold.setChecked(d.pedalHold);
                swHaptic.setChecked(d.haptics);
                swHud.setChecked(d.showHud);
                swFps.setChecked(d.showFps);
            }
        });

        btnLayout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
                if (onEditLayout != null) onEditLayout.run();
            }
        });

        dlg.show();
    }
}
