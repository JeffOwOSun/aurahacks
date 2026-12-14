package com.xreal.aurahacks;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Clean high-contrast spatial control center for AuraHacks on Android XR Puck.
 */
public class MainActivity extends Activity {

    private TextView statusText;
    private TextView battTelemetryText;
    private TextView wmHidTelemetryText;
    private TextView panelSummaryText;
    private Switch handDisableSwitch;
    private Switch airMouseSwitch;
    private Button headFollowBtn;
    private Button stabilityBtn;
    private Button wmHidModeBtn;
    private boolean suppressSwitchEvents = false;
    private float dp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;

        if (!Prefs.getBool(this, "migrated_v2_no_headfollow", false)) {
            Prefs.putBool(this, "migrated_v2_no_headfollow", true);
            Prefs.putInt(this, Prefs.KEY_HEAD_FOLLOW, 0);
            Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, false);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(10, 14, 21));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, p, p, p);
        scroll.addView(root);

        // Header
        TextView title = new TextView(this);
        title.setText("AuraHacks · XREAL Aura 增强控制中心");
        title.setTextColor(Color.WHITE);
        title.setTextSize(21f);
        title.setPadding(0, 0, 0, dp(6));
        root.addView(title);

        statusText = new TextView(this);
        statusText.setTextColor(Color.rgb(144, 202, 249));
        statusText.setTextSize(13f);
        statusText.setPadding(0, 0, 0, dp(14));
        root.addView(statusText);

        // Section 0: SpaceFlinger v2.0 Curved Panel & Sharpness Quick Entry
        LinearLayout secCurve = makeCard(root, "0. 空间曲面屏与 4K 超采样（已集成至系统控制中心磁贴「曲面与锐度」）");
        panelSummaryText = new TextView(this);
        panelSummaryText.setTextColor(Color.rgb(176, 212, 248));
        panelSummaryText.setTextSize(12.5f);
        panelSummaryText.setPadding(0, 0, 0, dp(8));
        secCurve.addView(panelSummaryText);
        Button openCurveBtn = makeButton("打开曲面与锐度浮层面板（含单窗口覆盖）", Color.rgb(2, 132, 199));
        openCurveBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_SHOW_CURVE_PANEL);
            startForegroundService(i);
        });
        secCurve.addView(openCurveBtn);

        // Section 1: Hand Gestures Kill-Switch (Mouse-Lock, preserves AirMouse/Touchpad!)
        LinearLayout secHand = makeCard(root, "1. 手势防误触开关（锁定空鼠/触控，不变头控光标）");
        handDisableSwitch = addSwitch(secHand,
                "关闭手势识别（锁定 MOUSE 空鼠模式 + 持续保活）",
                "持续防闲置保活锁定 MOUSE 模式，彻底拦截系统 5~8 秒后自动切回手势，收衣服/看片零误触",
                HandGestureHelper.isHandGesturesDisabled(this),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    boolean ok = HandGestureHelper.setHandGesturesDisabled(this, checked);
                    if (!ok) {
                        Toast.makeText(this, "切换失败，请检查服务状态", Toast.LENGTH_SHORT).show();
                        suppressSwitchEvents = true;
                        handDisableSwitch.setChecked(!checked);
                        suppressSwitchEvents = false;
                    }
                    refreshStatus();
                });

        // Section 2: Puck 3DoF Air Mouse
        LinearLayout secAir = makeCard(root, "2. Puck 三轴空鼠（左上角触摸区可随时一键开关）");
        airMouseSwitch = addSwitch(secAir,
                "启用 Puck 空鼠",
                "也可轻点触控板左上角「空鼠开/关」随时切换；空鼠开时按住移动/空鼠直接拖动",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                });
        addSwitch(secAir,
                "仅手指触碰触控板时激活空鼠（离手锁定）",
                "开启后手指轻放触控板即瞄准，抬手立即冻结光标防抖；关闭则随时挥动生效",
                Prefs.getBool(this, Prefs.KEY_TOUCH_CLUTCH, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_TOUCH_CLUTCH, checked);
                    syncService();
                });
        addSlider(secAir, "空鼠灵敏度", 20, 300,
                Math.round(Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> {
                    Prefs.putFloat(this, Prefs.KEY_AIR_SENS, val / 100f);
                    syncService();
                });
        addSwitch(secAir,
                "投射视野限位边界框（调试用，平时建议关掉）",
                "关闭后触控板浮窗抬手自动隐藏，下次落指会在当下新的 6DoF 头部正前方重新锚定",
                Prefs.getBool(this, Prefs.KEY_SHOW_BOUNDS, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, checked);
                    syncService();
                });
        addSwitch(secAir,
                "光标限制在视野框内（超界限位防漂移校准）",
                "开启后同时禁用系统摇晃自动回中，避免真实光标偷偷跳位导致边界偏移",
                Prefs.getBool(this, Prefs.KEY_VIEWPORT_CLAMP, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_VIEWPORT_CLAMP, checked);
                    syncService();
                });
        addSlider(secAir, "视野限位框范围（实测 2640×1620 ≈ 完整镜片视野）", 55, 140,
                Prefs.getInt(this, Prefs.KEY_VIEWPORT_SCALE, 100),
                val -> val + "% (" + Math.round(2640f * val / 100f) + "×" + Math.round(1620f * val / 100f) + ")",
                val -> {
                    Prefs.putInt(this, Prefs.KEY_VIEWPORT_SCALE, val);
                    syncService();
                });

        headFollowBtn = makeButton(headFollowLabel(Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0)), Color.rgb(55, 71, 79));
        headFollowBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0) + 1) % 3;
            Prefs.putInt(this, Prefs.KEY_HEAD_FOLLOW, next);
            headFollowBtn.setText(headFollowLabel(next));
            syncService();
            refreshStatus();
        });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(4);
        hlp.bottomMargin = dp(4);
        secAir.addView(headFollowBtn, hlp);

        TextView headHint = new TextView(this);
        headHint.setText("通过眼镜内置 200Hz 头部陀螺仪自动补偿白色鼠标，让相对输入表现出“随视野绝对定位”效果");
        headHint.setTextColor(Color.rgb(155, 175, 195));
        headHint.setTextSize(11.5f);
        headHint.setPadding(0, 0, 0, dp(6));
        secAir.addView(headHint);
        addSwitch(secAir, "反转空鼠水平轴 (X)", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_X, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_X, c); syncService(); });
        addSwitch(secAir, "反转空鼠垂直轴 (Y)", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_Y, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_Y, c); syncService(); });

        addSwitch(secAir,
                "手腕翻转暂停/恢复空鼠（Flip-to-Pause · AuraPointer 特性）",
                "将 Puck 朝下翻扣约 0.2 秒再翻回正面，即刻暂停或恢复空鼠（期间触控板仍正常可用）",
                Prefs.getBool(this, Prefs.KEY_FLIP_PAUSE, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_FLIP_PAUSE, checked);
                    syncService();
                });

        stabilityBtn = makeButton(stabilityLabel(Prefs.getInt(this, Prefs.KEY_STABILITY, 2)), Color.rgb(38, 70, 95));
        stabilityBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_STABILITY, 2) + 1) % 4;
            Prefs.putInt(this, Prefs.KEY_STABILITY, next);
            stabilityBtn.setText(stabilityLabel(next));
            syncService();
        });
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = dp(4);
        stlp.bottomMargin = dp(6);
        secAir.addView(stabilityBtn, stlp);

        addSwitch(secAir,
                "甩腕摇晃回中（单手左右快甩 2~3 下光标立刻回中）",
                "像 Beam Pro / SpaceWalker 一样单手甩腕即可居中光标，触控板限位贴边时同样有效，带震动反馈",
                Prefs.getBool(this, Prefs.KEY_SHAKE_RECENTER, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_SHAKE_RECENTER, checked);
                    syncService();
                });
        addSwitch(secAir,
                "Puck 物理侧键单手回中（连按两次音量键 / 同按音量±）",
                "盲操手感极佳：快按两下 Puck 侧面音量键（会自动把音量还原）或同时按下音量+/-，立刻居中光标",
                Prefs.getBool(this, Prefs.KEY_PUCK_BTN_RECENTER, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_PUCK_BTN_RECENTER, checked);
                    syncService();
                });

        Button recenterBtn = makeButton("⌖ 立即居中校准空鼠光标（甩腕 / 双击侧键 / 三指均可）", Color.rgb(0, 105, 92));
        recenterBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_RECENTER_CURSOR);
            startForegroundService(i);
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(6);
        secAir.addView(recenterBtn, rlp);

        // Section 3: Touchpad Overlay & Custom Gestures
        LinearLayout secPad = makeCard(root, "3. 触摸板实时手指叠加层 + 自定义单手手势");
        TextView cheat = new TextView(this);
        cheat.setText("• 单指滑动：触控板精调移动光标（绝不误触拖动！）\n"
                + "• 轻点：左键单击   • 按住不动（长按）：右键单击\n"
                + "• 拖动（两套独立）：触控拖动 = 点一下再点住滑；空鼠拖动 = 手指按住不动 + 挥动 Puck！\n"
                + "• 四周红边：边缘掌心死区  • 右侧全高/最底行：惯性上下/左右滑  • 三指轻触：光标回中");
        cheat.setTextColor(Color.rgb(185, 220, 245));
        cheat.setTextSize(12.5f);
        cheat.setPadding(0, 0, 0, dp(10));
        secPad.addView(cheat);

        addSwitch(secPad,
                "接管触摸板并启用自定义手势",
                "关闭后立即释放 EVIOCGRAB 恢复原生触控板，绝不会锁死设备",
                Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true),
                (v, checked) -> { Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, checked); syncService(); });
        addSwitch(secPad,
                "显示触摸板实时手指 & 手势叠加层",
                "手指放上 Puck 时在右下角浮窗实时显示指尖位置、分区高亮和手势反馈",
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true),
                (v, checked) -> { Prefs.putBool(this, Prefs.KEY_SHOW_OVERLAY, checked); syncService(); });
        addSwitch(secPad,
                "始终显示触摸板浮窗（不自动淡出）",
                "方便调参观察分区位置；关闭则抬手 1.3 秒后自动隐藏",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false),
                (v, checked) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_ALWAYS, checked); syncService(); });
        addSwitch(secPad,
                "浮窗居下居中显示（关闭则为右下偏下）",
                "已贴近视野偏下位置，不遮挡视野正中内容",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true),
                (v, checked) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_CENTER, checked); syncService(); });
        addSlider(secPad, "触摸板浮窗透明度（越低越通透）", 20, 95,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_ALPHA, val); syncService(); });
        addSlider(secPad, "触摸板浮窗垂直位置（越大越贴近视野最底部）", 55, 95,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 78),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_Y_PCT, val); syncService(); });

        Button previewPadBtn = makeButton("预览触摸板实时浮窗", Color.rgb(30, 102, 155));
        previewPadBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_PREVIEW_TOUCHPAD);
            startForegroundService(i);
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(4);
        plp.bottomMargin = dp(6);
        secPad.addView(previewPadBtn, plp);
        addSlider(secPad, "边缘掌心防误触死区宽度（红边内落指自动忽略）", 0, 22,
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_EDGE_DEADZONE, val); syncService(); });
        addSlider(secPad, "大面积掌压备用阈值 (touch_major)", 45, 180,
                Prefs.getInt(this, Prefs.KEY_PALM_MAJOR, 115),
                val -> val + " px",
                val -> { Prefs.putInt(this, Prefs.KEY_PALM_MAJOR, val); syncService(); });
        addSlider(secPad, "轻触防误触压力阈值 (pressure)", 0, 5000,
                Prefs.getInt(this, Prefs.KEY_PALM_PRESSURE, 500),
                val -> String.valueOf(val),
                val -> { Prefs.putInt(this, Prefs.KEY_PALM_PRESSURE, val); syncService(); });
        addSlider(secPad, "长按右键触发时间", 250, 800,
                Prefs.getInt(this, Prefs.KEY_LONG_PRESS_MS, 420),
                val -> val + " ms",
                val -> { Prefs.putInt(this, Prefs.KEY_LONG_PRESS_MS, val); syncService(); });
        addSlider(secPad, "触控板微调速度", 30, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_PAD_SENS, 1.15f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> { Prefs.putFloat(this, Prefs.KEY_PAD_SENS, val / 100f); syncService(); });
        addSlider(secPad, "侧边栏滚动速度", 30, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_SCROLL_SENS, 1.0f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> { Prefs.putFloat(this, Prefs.KEY_SCROLL_SENS, val / 100f); syncService(); });
        addSwitch(secPad, "滑动惯性 (Fling 滑行，碰触即刹停)",
                "右侧全高上下滑条、最底行左右滑条、双指滚动抬手后平滑减速滑行",
                Prefs.getBool(this, Prefs.KEY_SCROLL_INERTIA, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_SCROLL_INERTIA, c); syncService(); });
        addSwitch(secPad, "反转滚动方向", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_SCROLL, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_SCROLL, c); syncService(); });

        // Section 4: Temple Buttons XREAL 3-Mode HUD
        LinearLayout secTemple = makeCard(root, "4. 镜框按键 · XREAL 原生三选一菜单");
        addSwitch(secTemple,
                "接管镜框按键（小键切 亮度/电致变/音量，+/- 双向调节）",
                "短按小键轮换菜单，+/- 直接双向调节选中项（电致变原生 5 档 10%~90% 与 Quick Settings 实时同步）；长按小键仍保留原生 Recenter，Home 键不受影响",
                Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true),
                (v, checked) -> { Prefs.putBool(this, Prefs.KEY_TEMPLE_HUD, checked); syncService(); });

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(8), 0, 0);
        Button previewBtn = makeButton("预览三选一菜单 HUD", Color.rgb(2, 119, 189));
        previewBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_PREVIEW_HUD);
            startForegroundService(i);
        });
        btnRow.addView(previewBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View spacer = new View(this);
        btnRow.addView(spacer, new LinearLayout.LayoutParams(dp(10), 1));

        Button permBtn = makeButton("检查权限 / 开发者选项", Color.rgb(55, 71, 79));
        permBtn.setOnClickListener(v -> checkPermissions());
        btnRow.addView(permBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        secTemple.addView(btnRow);

        Button devBtn = makeButton("打开开发者选项（找 Disable performance optimization policy）", Color.rgb(74, 52, 108));
        devBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "请先在关于设备中开启开发者选项", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(8);
        secTemple.addView(devBtn, dlp);

        // Section 5: Multi-Video Simultaneous Playback (3-Layer System + Chrome Fix)
        LinearLayout secMedia = makeCard(root, "5. 多视频同时播放（系统多路焦点 + 多路硬解 + Chrome 多窗混音）");
        addSwitch(secMedia,
                "允许多个视频窗口同时播放 & 混合发声",
                "同时开启系统 Multi Audio Focus、多路音频 Offload 与 Chrome AudioFocusEnforcement 解除（支持多开 Chrome 窗口 + YouTube XR + 有线投屏同时播视频混音，重启自动保持）",
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, checked);
                    syncService();
                });

        // Section 5B: WiredMirror Desktop Control via USB HID (Zero Host Software!)
        LinearLayout secWmHid = makeCard(root, "5B. 有线投屏隔空点击 / 鼠标直控电脑（原生 USB HID · 零软件安装）");
        wmHidTelemetryText = new TextView(this);
        wmHidTelemetryText.setText(AuraService.wmHidTelemetry);
        wmHidTelemetryText.setTextColor(Color.rgb(128, 222, 234));
        wmHidTelemetryText.setTextSize(12.5f);
        wmHidTelemetryText.setPadding(0, 0, 0, dp(6));
        secWmHid.addView(wmHidTelemetryText);

        addSwitch(secWmHid,
                "开启 WiredMirror 隔空捏合 & Puck 鼠标直控电脑",
                "复用 DP-In 同一根 USB-C 线挂出原生 USB HID 鼠标/指点设备（Mac/Windows/公司电脑零软件即插即用；Apple Silicon 首次弹窗点「允许」即可）。支持隔空捏合点击/拖动、Puck 左右键与滚轮，移出投屏窗口自动恢复眼镜本地控制",
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                });

        wmHidModeBtn = makeButton(wmHidModeLabel(Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0)), Color.rgb(0, 105, 92));
        wmHidModeBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0) + 1) % 2;
            Prefs.putInt(this, Prefs.KEY_WM_HID_MODE, next);
            wmHidModeBtn.setText(wmHidModeLabel(next));
            syncService();
        });
        LinearLayout.LayoutParams wmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wmlp.topMargin = dp(6);
        secWmHid.addView(wmHidModeBtn, wmlp);

        // Section 6: Root Hardware Controls (Bypass Charging + 60/72/90Hz)
        LinearLayout secRoot = makeCard(root, "6. Root 硬件增强（真旁路充电 + 60/72/90Hz 刷新率）");
        battTelemetryText = new TextView(this);
        battTelemetryText.setText(AuraService.batteryTelemetry);
        battTelemetryText.setTextColor(Color.rgb(165, 214, 167));
        battTelemetryText.setTextSize(12.5f);
        battTelemetryText.setPadding(0, 0, 0, dp(6));
        secRoot.addView(battTelemetryText);

        addSwitch(secRoot,
                "真硬件旁路充电（Qualcomm PMIC 直供电 · 禁止快充发热）",
                "电量达到上限后硬件切断电池充电，由外部 USB-C 直接给系统供电；低于下限时限流 0.5A 温控慢充，重启自动保持",
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, checked);
                    syncService();
                });
        addSlider(secRoot, "旁路供电保护上限（达到即停止充电池）", 50, 95,
                Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80),
                val -> val + "%",
                val -> {
                    Prefs.putInt(this, Prefs.KEY_BYPASS_LIMIT, val);
                    syncService();
                });

        TextView hzLabel = new TextView(this);
        hzLabel.setText("眼镜刷新率模式（KernelSU 60/72/90Hz 解锁）");
        hzLabel.setTextColor(Color.rgb(225, 235, 245));
        hzLabel.setTextSize(13f);
        hzLabel.setPadding(0, dp(6), 0, dp(6));
        secRoot.addView(hzLabel);

        LinearLayout hzRow = new LinearLayout(this);
        hzRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] hzModes = {"auto", "60", "72", "90"};
        String[] hzTitles = {"Auto", "60 Hz", "72 Hz", "90 Hz"};
        int[] hzColors = {Color.rgb(0, 121, 107), Color.rgb(55, 71, 79), Color.rgb(55, 71, 79), Color.rgb(21, 101, 192)};
        for (int idx = 0; idx < hzModes.length; idx++) {
            final String mode = hzModes[idx];
            Button hb = makeButton(hzTitles[idx], hzColors[idx]);
            hb.setOnClickListener(v -> {
                Intent i = new Intent(this, AuraService.class);
                i.setAction(AuraService.ACTION_SET_HZ);
                i.putExtra(AuraService.EXTRA_HZ_MODE, mode);
                startForegroundService(i);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (idx > 0) lp.leftMargin = dp(6);
            hzRow.addView(hb, lp);
        }
        secRoot.addView(hzRow);

        // Section 7: Corporate Mac Ultrawide / Multi-Monitor Receiver (AuraDesk)
        LinearLayout secDesk = makeCard(root, "7. 公司 Mac 虚拟超宽屏 / 多屏（AuraDesk · 纯自编译零第三方软件）");
        TextView deskHint = new TextView(this);
        deskHint.setText("在 Mac 端运行自己编译的 AuraDesk.swift（无需安装任何第三方软件/驱动，纯 USB adb forward 硬件 H.264 60fps）：\n"
                + "• 超宽屏 (3440×1440 / 3840×1080)：点开「主屏 :19850」后拖动窗口调宽\n"
                + "• 双屏 / 三屏：再点「副屏 2 / 副屏 3」，各自作为独立空间窗口摆在左右两侧！");
        deskHint.setTextColor(Color.rgb(185, 220, 245));
        deskHint.setTextSize(12f);
        deskHint.setPadding(0, 0, 0, dp(8));
        secDesk.addView(deskHint);

        LinearLayout deskRow = new LinearLayout(this);
        deskRow.setOrientation(LinearLayout.HORIZONTAL);
        Button m1 = makeButton("主屏/超宽 :19850", Color.rgb(0, 131, 143));
        m1.setOnClickListener(v -> launchVirtualMonitor(19850, "主屏 / 超宽屏"));
        Button m2 = makeButton("副屏 2 :19851", Color.rgb(40, 53, 147));
        m2.setOnClickListener(v -> launchVirtualMonitor(19851, "虚拟副屏 2"));
        Button m3 = makeButton("副屏 3 :19852", Color.rgb(74, 20, 140));
        m3.setOnClickListener(v -> launchVirtualMonitor(19852, "虚拟副屏 3"));
        deskRow.addView(m1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));
        LinearLayout.LayoutParams m2lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        m2lp.leftMargin = dp(6);
        deskRow.addView(m2, m2lp);
        LinearLayout.LayoutParams m3lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        m3lp.leftMargin = dp(6);
        deskRow.addView(m3, m3lp);
        secDesk.addView(deskRow);

        setContentView(scroll);

        // Start core service immediately
        Intent svc = new Intent(this, AuraService.class);
        svc.setAction(AuraService.ACTION_START);
        startForegroundService(svc);
        handleDebugPreview(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDebugPreview(intent);
    }

    private void handleDebugPreview(Intent intent) {
        if (intent != null && intent.getBooleanExtra("preview_overlays", false)) {
            Intent p1 = new Intent(this, AuraService.class);
            p1.setAction(AuraService.ACTION_PREVIEW_HUD);
            startForegroundService(p1);
            Intent p2 = new Intent(this, AuraService.class);
            p2.setAction(AuraService.ACTION_PREVIEW_TOUCHPAD);
            startForegroundService(p2);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AuraService.onStatusChanged = this::refreshStatus;
        if (handDisableSwitch != null) {
            suppressSwitchEvents = true;
            handDisableSwitch.setChecked(HandGestureHelper.isHandGesturesDisabled(this));
            suppressSwitchEvents = false;
        }
        refreshStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AuraService.onStatusChanged = null;
    }

    private void refreshStatus() {
        boolean headFollowOk = OverlayManager.isUsingHeadFollowLayer();
        boolean overlayOk = Settings.canDrawOverlays(this);
        boolean writeOk = Settings.System.canWrite(this);
        boolean daemonOk = AuraService.isDaemonConnected;
        boolean handOff = HandGestureHelper.isHandGesturesDisabled(this);
        boolean airOn = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        if (airMouseSwitch != null && airMouseSwitch.isChecked() != airOn) {
            suppressSwitchEvents = true;
            airMouseSwitch.setChecked(airOn);
            suppressSwitchEvents = false;
        }
        String txt = (daemonOk ? "● aura_inputd (Root) 已连接" : "○ 等待 aura_inputd 守护进程")
                + "   |   刷新率: " + AuraService.activeHzMode
                + "\n浮窗层: " + (headFollowOk ? "头动随行 HUD (0.68m) ✓" : (overlayOk ? "普通浮窗" : "无权限 ✗"))
                + "   |   空鼠: " + (airOn ? (AuraService.isFlipPaused ? "⏸ 已翻转暂停" : "开 · 防抖" + stabilityShort(Prefs.getInt(this, Prefs.KEY_STABILITY, 2))) : "关(纯触控板)")
                + "\n手势防误触: " + (handOff ? "已关手势 · 保活锁定" : "原生手势开启")
                + "   |   最近手势: " + AuraService.lastGestureLabel;
        statusText.setText(txt);
        statusText.setTextColor(daemonOk ? Color.rgb(129, 212, 250) : Color.rgb(255, 183, 77));
        if (battTelemetryText != null) {
            battTelemetryText.setText(AuraService.batteryTelemetry);
        }
        if (wmHidTelemetryText != null) {
            wmHidTelemetryText.setText(AuraService.wmHidTelemetry);
        }
        if (panelSummaryText != null) {
            PanelState ps = AuraService.latestPanelState;
            panelSummaryText.setText(String.format(Locale.US,
                    "当前包裹强度: %s  |  生效范围: %s  |  超采样: %.1f×  |  单窗口规则: %d",
                    PanelState.describeStrength(ps.strengthPct),
                    PanelState.describeAspect(ps.minAspect),
                    ps.supersample,
                    ps.savedRules.size()));
        }
    }

    private void launchVirtualMonitor(int port, String label) {
        Intent i = new Intent(this, VirtualMonitorActivity.class);
        i.putExtra(VirtualMonitorActivity.EXTRA_PORT, port);
        i.putExtra(VirtualMonitorActivity.EXTRA_LABEL, label);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        startActivity(i);
    }

    private String wmHidModeLabel(int mode) {
        return (mode == 0)
                ? "定位模式：绝对定位（隔空指哪点哪 · 单屏/镜像零校准 · 点此切换）"
                : "定位模式：相对鼠标（多屏扩展免校准 · 像触摸板一样推光标 · 点此切换）";
    }

    private String stabilityShort(int lvl) {
        switch (lvl) {
            case 0: return "关";
            case 1: return "轻";
            case 3: return "强";
            default: return "均衡";
        }
    }

    private String stabilityLabel(int lvl) {
        switch (lvl) {
            case 0: return "点击防抖稳定度：关闭（原始零延迟响应 · 点此切换）";
            case 1: return "点击防抖稳定度：轻度（微调更跟手 · 点此切换）";
            case 3: return "点击防抖稳定度：强力（大范围吸收点击抖动 · 点此切换）";
            default: return "点击防抖稳定度：均衡（推荐 · AuraPointer 靶心锁点 · 点此切换）";
        }
    }

    private String headFollowLabel(int mode) {
        if (mode == 1) return "鼠标随眼模式：1:1 随头动跟随（实验性 · 点此关闭）";
        if (mode == 2) return "鼠标随眼模式：仅视野边缘拖带（实验性 · 点此关闭）";
        return "鼠标随眼模式：已关闭 · 原生空间鼠标（推荐 · 点此切换）";
    }

    private void syncService() {
        Intent i = new Intent(this, AuraService.class);
        i.setAction(AuraService.ACTION_SYNC_CONFIG);
        startForegroundService(i);
    }

    private void checkPermissions() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (!Settings.System.canWrite(this)) {
            startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        Toast.makeText(this, "所有权限均已就绪 ✓", Toast.LENGTH_SHORT).show();
        syncService();
        refreshStatus();
    }

    // ---------------- UI Helpers ----------------

    private int dp(int v) {
        return Math.round(v * dp);
    }

    private LinearLayout makeCard(LinearLayout parent, String titleStr) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(20, 27, 38));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.rgb(42, 60, 82));
        card.setBackground(bg);
        int pad = dp(14);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        parent.addView(card, lp);

        TextView tv = new TextView(this);
        tv.setText(titleStr);
        tv.setTextColor(Color.rgb(79, 195, 247));
        tv.setTextSize(15f);
        tv.setPadding(0, 0, 0, dp(8));
        card.addView(tv);
        return card;
    }

    private Switch addSwitch(LinearLayout parent, String label, String sub, boolean init,
                             Switch.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(label);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(14f);
        textCol.addView(t1);
        if (sub != null && !sub.isEmpty()) {
            TextView t2 = new TextView(this);
            t2.setText(sub);
            t2.setTextColor(Color.rgb(155, 175, 195));
            t2.setTextSize(11.5f);
            textCol.addView(t2);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(init);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);

        parent.addView(row);
        return sw;
    }

    interface IntFormatter { String format(int v); }
    interface IntConsumer { void accept(int v); }

    private void addSlider(LinearLayout parent, String label, int min, int max, int init,
                           IntFormatter fmt, IntConsumer onChange) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView nameTv = new TextView(this);
        nameTv.setText(label);
        nameTv.setTextColor(Color.rgb(225, 235, 245));
        nameTv.setTextSize(13f);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(this);
        valTv.setText(fmt.format(init));
        valTv.setTextColor(Color.rgb(129, 212, 250));
        valTv.setTextSize(13f);
        top.addView(valTv);
        box.addView(top);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max - min, init - min)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                valTv.setText(fmt.format(v));
                if (fromUser) onChange.accept(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sb);
        parent.addView(box);
    }

    private Button makeButton(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        return b;
    }
}
