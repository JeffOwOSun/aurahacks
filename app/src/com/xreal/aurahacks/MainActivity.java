package com.xreal.aurahacks;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Android Settings-style two-pane spatial control center for AuraHacks on XREAL Aura Puck.
 *
 * Organized into Overview + 3 functional modules + 1 horizontal prerequisite module:
 *  - Overview: Live status, quick actions & core toggles
 *  - Module 1 (Input & Controls): 3DoF Laser/Air Mouse, Input v2 Pad & HV-LRA Haptics,
 *    Hand-Gesture Kill-Switch & Double-Clap, XREAL 3-Mode Temple HUD
 *  - Module 2 (Wired Display & Spatial): SpaceFlinger v3.1 Curved 4K Panels & Native Handles,
 *    WiredMirror Native USB HID + Optical Auto-Lock, Native DP-In 4K60 / Ultrawide / 90Hz
 *  - Module 3 (Quality of Life & Misc): PMIC Bypass Charging, 60/72/90Hz Refresh, Multi-Video Audio
 *  - Horizontal Prerequisite: KernelSU Root Unlock, Permissions & Boot Auto-Start Guide
 */
public class MainActivity extends Activity {

    private static final String STATE_PAGE = "selected_page";

    private static final String PAGE_OVERVIEW = "overview";
    private static final String PAGE_AIR_LASER = "air_laser";
    private static final String PAGE_TOUCH_HAPTICS = "touch_haptics";
    private static final String PAGE_GESTURES = "gestures";
    private static final String PAGE_TEMPLE = "temple";
    private static final String PAGE_CURVED = "curved_panel";
    private static final String PAGE_WIRED_HID = "wired_hid";
    private static final String PAGE_DPIN = "dpin_4k";
    private static final String PAGE_BYPASS = "bypass";
    private static final String PAGE_HZ = "refresh_hz";
    private static final String PAGE_MULTI_VIDEO = "multi_video";
    private static final String PAGE_ROOT_GUIDE = "root_guide";

    private static final int COLOR_BG = Color.rgb(9, 13, 20);
    private static final int COLOR_SIDEBAR = Color.rgb(13, 19, 31);
    private static final int COLOR_CARD = Color.rgb(19, 27, 40);
    private static final int COLOR_BORDER = Color.rgb(34, 49, 72);
    private static final int COLOR_ACCENT = Color.rgb(56, 189, 248);
    private static final int COLOR_MUTED = Color.rgb(148, 168, 194);
    private static final int COLOR_GREEN = Color.rgb(52, 211, 153);
    private static final int COLOR_AMBER = Color.rgb(251, 191, 36);
    private static final int COLOR_PURPLE = Color.rgb(167, 139, 250);

    private static final class NavEntry {
        final LinearLayout row;
        final TextView titleTv;
        final TextView subTv;

        NavEntry(LinearLayout row, TextView titleTv, TextView subTv) {
            this.row = row;
            this.titleTv = titleTv;
            this.subTv = subTv;
        }
    }

    private final Map<String, NavEntry> navEntries = new LinkedHashMap<>();
    private final Map<String, ScrollView> detailPages = new LinkedHashMap<>();
    private String selectedPage = PAGE_OVERVIEW;

    private TextView sidebarBadgeText;
    private TextView statusText;
    private TextView battTelemetryText;
    private TextView panelSummaryText;
    private TextView pressureTelemetryText;
    private TextView wmHidTelemetryText;
    private TextView hzStatusText;
    private TextView rootDiagText;

    private Switch overviewAirSwitch;
    private Switch overviewHandSwitch;
    private Switch overviewWalkSwitch;
    private Switch handDisableSwitch;
    private Switch airMouseSwitch;
    private Switch laserModeSwitch;
    private Switch walkSleepSwitch;
    private Button headFollowBtn;
    private Button stabilityBtn;
    private Button wmHidModeBtn;

    private boolean suppressSwitchEvents = false;
    private float dp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;

        runOneTimeMigrations();

        if (savedInstanceState != null) {
            String saved = savedInstanceState.getString(STATE_PAGE);
            if (saved != null && !saved.isEmpty()) {
                selectedPage = saved;
            }
        }

        // Android Settings two-pane root: Left Grouped Navigation Rail + 1dp Divider + Right Detail Pane
        LinearLayout splitRoot = new LinearLayout(this);
        splitRoot.setOrientation(LinearLayout.HORIZONTAL);
        splitRoot.setBackgroundColor(COLOR_BG);

        // ---------------- LEFT NAVIGATION RAIL ----------------
        ScrollView navScroll = new ScrollView(this);
        navScroll.setBackgroundColor(COLOR_SIDEBAR);
        navScroll.setVerticalScrollBarEnabled(false);
        navScroll.setFillViewport(true);

        LinearLayout navList = new LinearLayout(this);
        navList.setOrientation(LinearLayout.VERTICAL);
        navList.setPadding(dp(10), dp(16), dp(10), dp(20));
        navScroll.addView(navList);

        TextView brand = new TextView(this);
        brand.setText("AuraHacks");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(19f);
        brand.setTypeface(null, Typeface.BOLD);
        brand.setPadding(dp(10), 0, dp(8), dp(2));
        navList.addView(brand);

        sidebarBadgeText = new TextView(this);
        sidebarBadgeText.setText("连接中…");
        sidebarBadgeText.setTextColor(Color.rgb(129, 212, 250));
        sidebarBadgeText.setTextSize(11.5f);
        sidebarBadgeText.setPadding(dp(10), 0, dp(8), dp(10));
        navList.addView(sidebarBadgeText);

        splitRoot.addView(navScroll, new LinearLayout.LayoutParams(
                dp(236), ViewGroup.LayoutParams.MATCH_PARENT));

        splitRoot.addView(makeVerticalDivider());

        // ---------------- RIGHT DETAIL CONTAINER ----------------
        FrameLayout detailContainer = new FrameLayout(this);
        detailContainer.setBackgroundColor(COLOR_BG);
        splitRoot.addView(detailContainer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Overview
        registerPage(navList, detailContainer, PAGE_OVERVIEW,
                "◉  总览与快捷控制", "实时状态 · 常用开关", buildOverviewPage());

        // Module 1: Input & Controls
        addNavGroupHeader(navList, "模块一 · 输入与交互");
        registerPage(navList, detailContainer, PAGE_AIR_LASER,
                "⚡ 空鼠与 3DoF 激光", "免 Root · Root 3D 光束", buildAirLaserPage());
        registerPage(navList, detailContainer, PAGE_TOUCH_HAPTICS,
                "✦  触控与 LRA 震动", "免 Root / Root LRA", buildTouchHapticsPage());
        registerPage(navList, detailContainer, PAGE_GESTURES,
                "✋ 手势防误触", "免 Root / Root 拍手静音", buildGesturesPage());
        registerPage(navList, detailContainer, PAGE_TEMPLE,
                "◎  镜框三选一按键", "免 Root · 5 档电致变", buildTemplePage());

        // Module 2: Wired Display & Spatial Enhancement
        addNavGroupHeader(navList, "模块二 · 有线大屏增强");
        registerPage(navList, detailContainer, PAGE_CURVED,
                "◐  空间曲面与 4K 超采样", "Root · SpaceFlinger v3.1", buildCurvePage());
        registerPage(navList, detailContainer, PAGE_WIRED_HID,
                "🖱 有线投屏直控电脑", "Root · USB HID 自动锁屏", buildWiredHidPage());
        registerPage(navList, detailContainer, PAGE_DPIN,
                "🖥 原生 4K60 / 超宽屏 / 90Hz", "Root · DP-In Preset C", buildDpInPage());

        // Module 3: Quality of Life & Misc
        addNavGroupHeader(navList, "模块三 · 系统杂项与优化");
        registerPage(navList, detailContainer, PAGE_BYPASS,
                "🔋 真硬件旁路充电", "Root · PMIC 温控直供", buildBypassPage());
        registerPage(navList, detailContainer, PAGE_HZ,
                "⚡ 全局刷新率", "Root · 60 / 72 / 90 Hz", buildRefreshHzPage());
        registerPage(navList, detailContainer, PAGE_MULTI_VIDEO,
                "♫  多视频同时播放", "免 Root / Root 满血混音", buildMultiVideoPage());

        // Horizontal Prerequisite Module (Standalone)
        View sep = makeHorizontalDivider();
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        sepLp.topMargin = dp(10);
        sepLp.bottomMargin = dp(4);
        navList.addView(sep, sepLp);

        addNavGroupHeader(navList, "横向基础 · 解锁与状态");
        registerPage(navList, detailContainer, PAGE_ROOT_GUIDE,
                "🔑 Root 解锁与运行状态", "KernelSU / 权限 / 自启", buildRootGuidePage());

        setContentView(splitRoot);
        selectPage(selectedPage);

        // Start core service immediately
        Intent svc = new Intent(this, AuraService.class);
        svc.setAction(AuraService.ACTION_START);
        startForegroundService(svc);
        handleIncomingIntent(getIntent());
    }

    private void runOneTimeMigrations() {
        if (!Prefs.getBool(this, "migrated_v2_no_headfollow", false)) {
            Prefs.putBool(this, "migrated_v2_no_headfollow", true);
            Prefs.putInt(this, Prefs.KEY_HEAD_FOLLOW, 0);
            Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, false);
        }
        if (!Prefs.getBool(this, "migrated_v3_input_v2", false)) {
            Prefs.putBool(this, "migrated_v3_input_v2", true);
            Prefs.putBool(this, Prefs.KEY_PUCK_BTN_RECENTER, false);
            Prefs.putBool(this, Prefs.KEY_SHAKE_RECENTER, false);
            Prefs.putBool(this, Prefs.KEY_INPUT_V2, true);
            Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, true);
            Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, true);
            Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75);
            Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, true);
            Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, 3200);
            Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, true);
            Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, true);
            Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, true);
            Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, 88);
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, true);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, true);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_PAGE, selectedPage);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String targetPage = intent.getStringExtra("page");
        if (targetPage != null && detailPages.containsKey(targetPage)) {
            selectPage(targetPage);
        }
        if (intent.getBooleanExtra("preview_overlays", false)) {
            sendServiceAction(AuraService.ACTION_PREVIEW_HUD);
            sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD);
        }
    }

    // ---------------- OVERVIEW PAGE ----------------

    private LinearLayout buildOverviewPage() {
        LinearLayout page = makePageRoot(
                "总览与快捷控制",
                "3 大模块 + 横向 Root", COLOR_ACCENT,
                "实时查看守护进程、LRA 线性马达、光学 FOV 软边界与空间浮窗状态，一键触发高频操作。");

        LinearLayout cardStat = makeCard(page, "系统实时状态");
        statusText = new TextView(this);
        statusText.setTextColor(Color.rgb(129, 212, 250));
        statusText.setTextSize(13f);
        statusText.setLineSpacing(dp(3), 1f);
        cardStat.addView(statusText);

        LinearLayout quickCard = makeCard(page, "常用快捷操作");
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnLra = makeButton("✦ 测试 LRA 马达", Color.rgb(69, 39, 160));
        btnLra.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_TEST_HAPTIC));
        Button btnRec = makeButton("⌖ 光标回中", Color.rgb(0, 105, 92));
        btnRec.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_RECENTER_CURSOR));
        Button btnCurve = makeButton("◐ 曲面浮层", Color.rgb(2, 132, 199));
        btnCurve.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        addRowButton(row1, btnLra, false);
        addRowButton(row1, btnRec, true);
        addRowButton(row1, btnCurve, true);
        quickCard.addView(row1);

        LinearLayout toggleCard = makeCard(page, "核心开关速览");
        overviewAirSwitch = addSwitch(toggleCard,
                "启用 Puck 空鼠 / 3DoF 激光指针",
                "可在左侧「模块一 → 空鼠与 3DoF 激光」切换绝对激光模式与 3D 光束",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshStatus();
                });
        overviewWalkSwitch = addSwitch(toggleCard,
                "遛狗 / 竖持自动休眠锁定",
                "Puck 垂在身侧 (>55°) 或放入口袋 0.3s 锁死空鼠与触控，抬手自动唤醒回中（默认关闭）",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });
        overviewHandSwitch = addSwitch(toggleCard,
                "关闭手势识别（锁定 MOUSE 模式 + 保活）",
                "彻底防手势误触，且不会切到头控光标；Root 端还可 3D 空间双手拍手静音",
                HandGestureHelper.isHandGesturesDisabled(this),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    applyHandToggle(checked);
                });

        addRootJumpRow(toggleCard, "查看权限诊断与 KernelSU Root 解锁指南 →");
        return page;
    }

    // ---------------- MODULE 1: INPUT & CONTROLS ----------------

    private LinearLayout buildAirLaserPage() {
        LinearLayout page = makePageRoot(
                "空鼠与 3DoF 绝对激光指针",
                "免 Root · Root 3D 光束", COLOR_AMBER,
                "基于 Puck 200Hz 重力锁定姿态的 1:1 绝对激光指向；Root + SpaceFlinger v3.1 解锁 3D 空间光束与真实光学 FOV 软边界。");

        LinearLayout cardLaser = makeCard(page, "3DoF 绝对激光指针（200Hz 重力锁定姿态）");
        airMouseSwitch = addSwitch(cardLaser,
                "启用 Puck 空鼠 / 激光指针",
                "Input v2 架构：手腕管光标，整块触控板全权管 2D 滚动、点击与重压",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshStatus();
                });
        laserModeSwitch = addSwitch(cardLaser,
                "绝对 3DoF 激光指向模式（SpaceFlinger v3.2 AXRIF · Root）",
                "基于 Puck 200Hz 重力锁定四元数实现 1:1 绝对腕角激光指向；未安装 v3.2 模块时自动安全回退至相对空鼠",
                Prefs.getBool(this, Prefs.KEY_LASER_MODE, false),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_LASER_MODE, checked);
                    syncService();
                    refreshStatus();
                });
        addSwitch(cardLaser,
                "显示 3D 空间激光束（SpaceFlinger v3.2 Vulkan · Root）",
                "配合绝对 3DoF 激光模式渲染 3D 光束（悬停青色 / 拖动紫红 / 重压琥珀）",
                Prefs.getBool(this, Prefs.KEY_LASER_BEAM, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_LASER_BEAM, checked);
                    syncService();
                });
        addSlider(cardLaser, "指向灵敏度 / 角度倍率（绝对模式建议 1.00x = 真实 1:1 激光）", 40, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> {
                    Prefs.putFloat(this, Prefs.KEY_AIR_SENS, val / 100f);
                    syncService();
                });

        LinearLayout cardFov = makeCard(page, "真实光学视野软边界 & 遛狗自动休眠");
        addSwitch(cardFov,
                "SpaceFlinger 真实光学 FOV 软边界（v3.2 AXRIF · Root）",
                "视野内 100% 世界锁定抗头动抖动；甩过视野边缘即刻丢弃过冲并微震，反向回拉瞬间即等价回中",
                Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, checked);
                    syncService();
                });
        addSlider(cardFov, "光学视野软边界范围（相对镜片 58.4°×34.7° FOV）", 60, 105,
                Prefs.getInt(this, Prefs.KEY_SF_FOV_SCALE, 88),
                val -> val + "%",
                val -> {
                    Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, val);
                    syncService();
                });
        walkSleepSwitch = addSwitch(cardFov,
                "遛狗 / 竖持自动休眠锁定（空鼠 + 触控双锁 · 默认关闭）",
                "Puck 垂在身侧 (>55°) 或放入口袋 0.3s 锁死输入并轻震；抬手放平 0.2s 唤醒并居中",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });

        Button recBtn = makeButton("⌖ 立即居中校准激光 / 空鼠光标", Color.rgb(0, 105, 92));
        recBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_RECENTER_CURSOR));
        addFullButton(cardFov, recBtn);

        LinearLayout cardAdv = makeCard(page, "高级调校与兼容选项");
        stabilityBtn = makeButton(stabilityLabel(Prefs.getInt(this, Prefs.KEY_STABILITY, 2)), Color.rgb(38, 70, 95));
        stabilityBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_STABILITY, 2) + 1) % 4;
            Prefs.putInt(this, Prefs.KEY_STABILITY, next);
            stabilityBtn.setText(stabilityLabel(next));
            syncService();
        });
        addFullButton(cardAdv, stabilityBtn);

        addSwitch(cardAdv,
                "仅手指触碰触控板时激活（离手冻结）",
                "开启后手指轻放才瞄准，抬手立即冻结",
                Prefs.getBool(this, Prefs.KEY_TOUCH_CLUTCH, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_TOUCH_CLUTCH, c); syncService(); });
        addSwitch(cardAdv, "反转水平轴 (X)", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_X, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_X, c); syncService(); });
        addSwitch(cardAdv, "反转垂直轴 (Y)", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_Y, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_Y, c); syncService(); });
        addSwitch(cardAdv,
                "手腕翻转暂停/恢复（Flip-to-Pause）",
                "朝下翻扣约 0.2 秒再翻回正面以暂停/恢复空鼠",
                Prefs.getBool(this, Prefs.KEY_FLIP_PAUSE, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_FLIP_PAUSE, c); syncService(); });
        addSwitch(cardAdv,
                "甩腕摇晃回中（默认关闭以防误触）",
                "推荐改用视野边缘过冲回拉或双次重压回中",
                Prefs.getBool(this, Prefs.KEY_SHAKE_RECENTER, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_SHAKE_RECENTER, c); syncService(); });
        addSwitch(cardAdv,
                "Puck 物理音量键回中（默认关闭以保留原生音量键）",
                "默认不接管侧边音量键；有盲操需要可自行打开",
                Prefs.getBool(this, Prefs.KEY_PUCK_BTN_RECENTER, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_PUCK_BTN_RECENTER, c); syncService(); });

        headFollowBtn = makeButton(headFollowLabel(Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0)), Color.rgb(55, 71, 79));
        headFollowBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0) + 1) % 3;
            Prefs.putInt(this, Prefs.KEY_HEAD_FOLLOW, next);
            headFollowBtn.setText(headFollowLabel(next));
            syncService();
            refreshStatus();
        });
        addFullButton(cardAdv, headFollowBtn);

        addSwitch(cardAdv,
                "备用软件视野限位（SpaceFlinger 未生效时自动接管）",
                "在未刷入 Hook 5 时提供内置软件边界与边缘微震",
                Prefs.getBool(this, Prefs.KEY_VIEWPORT_CLAMP, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_VIEWPORT_CLAMP, c); syncService(); });
        addSlider(cardAdv, "备用软件视野框比例", 55, 140,
                Prefs.getInt(this, Prefs.KEY_VIEWPORT_SCALE, 100),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_VIEWPORT_SCALE, val); syncService(); });
        addSwitch(cardAdv,
                "调试：投射视野边界框",
                "平时建议保持关闭",
                Prefs.getBool(this, Prefs.KEY_SHOW_BOUNDS, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, c); syncService(); });

        return page;
    }

    private LinearLayout buildTouchHapticsPage() {
        LinearLayout page = makePageRoot(
                "Input v2 触控与 LRA 线性马达",
                "免 Root / Root LRA", COLOR_AMBER,
                "整板无分区 2D 惯性滚动、IQS9150 Z 轴压力重压层 + 旋腕缩放表冠、边缘掌心防误触，以及 Root 硬件 233Hz HV-LRA 线性马达反馈。");

        LinearLayout cardLra = makeCard(page, "PM8550B 233Hz HV-LRA 线性马达触觉反馈");
        addSwitch(cardLra,
                "启用原生内核 LRA 线性马达震动",
                "直通 /dev/input/event* 硬件原语（绕过 Android XR 系统 TOUCH 屏蔽）：点击咔嗒 / 滚动棘轮 / 重压按压 / 撞墙微震 / 回中双震",
                Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, c); syncService(); });
        addSlider(cardLra, "LRA 触觉强度", 10, 100,
                Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, val); syncService(); });
        Button testHapBtn = makeButton("✦ 测试 LRA 线性马达手感（Tick → Click → Thud → 回中双震）", Color.rgb(69, 39, 160));
        testHapBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_TEST_HAPTIC));
        addFullButton(cardLra, testHapBtn);

        LinearLayout cardForce = makeCard(page, "Z 轴压力重压层 & 旋腕缩放表冠（IQS9150 实时校准）");
        addSwitch(cardForce,
                "启用 Z 轴压力重压层（单次重压右键 / 双次重压回中）",
                "达到压力阈值触发假按键震感并冻结光标防漂移，松手即右键；连重压两次 1 帧回中",
                Prefs.getBool(this, Prefs.KEY_FORCE_PRESS, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, c); syncService(); });
        addSwitch(cardForce,
                "重压按住 + 旋转手腕 = 棘轮缩放表冠（Ctrl + 滚轮）",
                "保持重压并像拧旋钮一样转手腕缩放网页/桌面；松开拇指可自由回腕再继续棘轮微调",
                Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, c); syncService(); });

        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        pRow.setGravity(Gravity.CENTER_VERTICAL);
        pRow.setPadding(0, dp(6), 0, dp(4));
        pressureTelemetryText = new TextView(this);
        pressureTelemetryText.setTextColor(Color.rgb(255, 204, 128));
        pressureTelemetryText.setTextSize(12.5f);
        pRow.addView(pressureTelemetryText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button resetPeakBtn = makeButton("清零峰值", Color.rgb(55, 71, 79));
        resetPeakBtn.setOnClickListener(v -> {
            AuraService.peakPressure = 0;
            refreshStatus();
        });
        pRow.addView(resetPeakBtn);
        cardForce.addView(pRow);

        addSlider(cardForce, "重压触发阈值（先轻点再重按，把滑块设在两者中间）", 800, 15000,
                Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200),
                String::valueOf,
                val -> { Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, val); syncService(); refreshStatus(); });

        LinearLayout cardPad = makeCard(page, "Input v2 无分区触控板 & 掌心防误触");
        addInfoText(cardPad,
                "• 轻触层：全板单指滑动 = 2D 惯性滚动（带飞轮微震） · 轻点 = 左键 · 点一下再按住 = 拖动\n"
                        + "• 重压层：单次重压松手 = 右键 · 重压+旋腕 = 缩放表冠 · 快速双次重压 = 回中\n"
                        + "• 掌心防误触：右手模式右侧大鱼际死区更宽、左侧全展开",
                12.2f, Color.rgb(185, 220, 245));

        addSwitch(cardPad,
                "接管触摸板并启用自定义手势",
                "关闭后立即释放 EVIOCGRAB 恢复原生触控板，绝不会锁死设备",
                Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, c); syncService(); });
        addSwitch(cardPad,
                "启用 Input v2 无分区正交交互（推荐）",
                "取消难够的侧边/底边滑条，整块板全权 2D 滚动；关闭可切回旧版分区布局",
                Prefs.getBool(this, Prefs.KEY_INPUT_V2, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INPUT_V2, c); syncService(); });
        addSwitch(cardPad,
                "右手单持掌心防误触优化",
                "关闭则自动镜像为左手单持（同时镜像 3D 激光手位）",
                Prefs.getBool(this, Prefs.KEY_RIGHT_HANDED, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, c); syncService(); });
        addSlider(cardPad, "边缘掌心死区宽度", 0, 22,
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_EDGE_DEADZONE, val); syncService(); });
        addSlider(cardPad, "2D 滚动速度", 30, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_SCROLL_SENS, 1.0f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> { Prefs.putFloat(this, Prefs.KEY_SCROLL_SENS, val / 100f); syncService(); });
        addSwitch(cardPad, "滑动惯性 (Fling 滑行，碰触即刹停)", "",
                Prefs.getBool(this, Prefs.KEY_SCROLL_INERTIA, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_SCROLL_INERTIA, c); syncService(); });
        addSwitch(cardPad, "反转滚动方向", "",
                Prefs.getBool(this, Prefs.KEY_INVERT_SCROLL, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_SCROLL, c); syncService(); });
        addSlider(cardPad, "纯触控板光标速度（空鼠关闭时）", 30, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_PAD_SENS, 1.15f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> { Prefs.putFloat(this, Prefs.KEY_PAD_SENS, val / 100f); syncService(); });
        addSlider(cardPad, "备用长按右键时间（关闭重压层时生效）", 250, 800,
                Prefs.getInt(this, Prefs.KEY_LONG_PRESS_MS, 420),
                val -> val + " ms",
                val -> { Prefs.putInt(this, Prefs.KEY_LONG_PRESS_MS, val); syncService(); });

        LinearLayout cardVis = makeCard(page, "触控板实时手指 & 压力环叠加层");
        addSwitch(cardVis, "显示触摸板实时手指 & 压力环浮窗", "",
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_SHOW_OVERLAY, c); syncService(); });
        addSwitch(cardVis, "始终显示浮窗（不自动淡出）", "",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_ALWAYS, c); syncService(); });
        addSwitch(cardVis, "居下居中显示（关闭为右下偏下）", "",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_CENTER, c); syncService(); });
        addSlider(cardVis, "浮窗透明度", 20, 95,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_ALPHA, val); syncService(); });
        addSlider(cardVis, "浮窗垂直位置（越大越靠底）", 55, 95,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 78),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_Y_PCT, val); syncService(); });
        Button previewPadBtn = makeButton("预览触摸板实时浮窗", Color.rgb(30, 102, 155));
        previewPadBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD));
        addFullButton(cardVis, previewPadBtn);

        return page;
    }

    private LinearLayout buildGesturesPage() {
        LinearLayout page = makePageRoot(
                "手势防误触开关",
                "免 Root 可用 · Root 满血版", COLOR_AMBER,
                "彻底解决收衣服、吃饭、看片时的原生手势误触，同时保留空鼠/触控板，绝不退化成头控光标。");

        LinearLayout secHand = makeCard(page, "Mouse-Lock 持续保活开关（免 Root 即用）");
        handDisableSwitch = addSwitch(secHand,
                "关闭手势识别（锁定 MOUSE 空鼠模式 + 持续保活）",
                "持续防闲置保活锁定 MOUSE 模式，彻底拦截系统 5~8 秒后自动切回手势；也可使用控制中心「手势开关」磁贴一键切换",
                HandGestureHelper.isHandGesturesDisabled(this),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    applyHandToggle(checked);
                });

        LinearLayout fullCard = makeCard(page, "Root + SpaceFlinger v3.2：26 关节 6DoF 双手拍手静音开关");
        addSwitch(fullCard,
                "启用 6DoF 几何双手拍手静音（平掌相对 + Y-Z 平面 + 指尖对齐 · 默认关闭）",
                "直读 OpenXR 26 关节完整手骨：校验双掌伸平、左掌朝右 / 右掌朝左处于竖直 Y-Z 接触面、三指平行且指尖贴合，彻底杜绝键盘打字与握持 Puck 误触",
                Prefs.getBool(this, Prefs.KEY_CLAP_TOGGLE, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, checked);
                    syncService();
                });
        addInfoText(fullCard,
                "• 命令行也可随时控制：xr-panel hand off / xr-panel hand on / xr-panel clap off。",
                12.3f, Color.rgb(185, 220, 245));
        addRootJumpRow(fullCard, "查看 KernelSU Root 与 SpaceFlinger 配置指南 →");

        return page;
    }

    private LinearLayout buildTemplePage() {
        LinearLayout page = makePageRoot(
                "镜框三选一按键 HUD",
                "免 Root 可用", COLOR_GREEN,
                "还原 XREAL 眼镜最顺手的物理按键逻辑：小键轮换 亮度 / 电致变 / 音量，+/- 双向调节并与 SystemUI 实时同步。");

        LinearLayout secTemple = makeCard(page, "镜框物理按键接管");
        addSwitch(secTemple,
                "接管镜框按键（小键切 亮度/电致变/音量，+/- 双向调节）",
                "短按小键轮换菜单，+/- 直接双向调节选中项（电致变与 Android XR Quick Settings 1:1 实时同步）；长按小键保留原生 Recenter，Home 键不受影响",
                Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_TEMPLE_HUD, c); syncService(); });
        addSlider(secTemple, "电致变循环档位数（支持 5 档无循环双向精细调光：10%–90%）", 2, 5,
                Prefs.getInt(this, Prefs.KEY_DIMMING_LEVELS, 5),
                val -> val + " 档",
                val -> Prefs.putInt(this, Prefs.KEY_DIMMING_LEVELS, val));

        Button previewHudBtn = makeButton("预览镜框三选一菜单 HUD", Color.rgb(2, 119, 189));
        previewHudBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        addFullButton(secTemple, previewHudBtn);

        return page;
    }

    // ---------------- MODULE 2: WIRED DISPLAY & SPATIAL ENHANCEMENT ----------------

    private LinearLayout buildCurvePage() {
        LinearLayout page = makePageRoot(
                "空间曲面屏与 4K 超采样",
                "需要 KernelSU Root", COLOR_ACCENT,
                "SpaceFlinger v3.1 零变砖绑定挂载模块（13 ARM64 Hooks）：面板锚定自适应曲面、原生曲面缩放手柄与 4K 离屏超采样。");

        LinearLayout secCurve = makeCard(page, "当前实时状态与快捷入口");
        panelSummaryText = new TextView(this);
        panelSummaryText.setTextColor(Color.rgb(176, 212, 248));
        panelSummaryText.setTextSize(13f);
        panelSummaryText.setPadding(0, 0, 0, dp(10));
        secCurve.addView(panelSummaryText);

        Button openCurveBtn = makeButton("打开曲面与锐度浮层面板（含单窗口覆盖）", Color.rgb(2, 132, 199));
        openCurveBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        addFullButton(secCurve, openCurveBtn);

        LinearLayout infoCard = makeCard(page, "SpaceFlinger v3.1 核心特性与安装命令");
        addInfoText(infoCard,
                "• 0%–150% 面板锚定自适应柱面弯曲：100% 时曲率中心精准落在双眼位置 (R≈D)，6DoF 头部前后平移零 Vulkan 网格重建卡顿。\n"
                        + "• 原生曲面缩放手柄 & CurvedQuadCollider（Hook 13）：驱动系统原生 HighlightVisual 曲率接口，四角缩放边框随窗口无缝弯曲，零遮挡、边缘点击零偏移。\n"
                        + "• 2×–4K 离屏超采样（最高 4096×4096）：让 3440×1440、4K 桌面和代码小字贴近观看依然清晰锐利。\n"
                        + "• 已集成至系统控制中心快捷磁贴「曲面与锐度」，支持单窗口覆盖（自动 / 强制平面 / 自定义曲率）热更新。\n"
                        + "• 部署方式（需 Root）：cd spaceflinger_mods && python3 build_spaceflinger_mods.py --pull --install && adb reboot",
                12.3f, Color.rgb(185, 220, 245));
        addRootJumpRow(infoCard, "如何获取 KernelSU Root？前往解锁指南 →");

        return page;
    }

    private LinearLayout buildWiredHidPage() {
        LinearLayout page = makePageRoot(
                "有线投屏直控电脑 (WiredMirror USB HID)",
                "需要 KernelSU Root", COLOR_ACCENT,
                "复用 DP-In 同一根 USB-C 线挂出原生 USB HID 鼠标/指点设备，Mac / Windows / 公司电脑零软件即插即用，纯 Puck 自动光学锁屏。");

        LinearLayout secWmHid = makeCard(page, "USB HID 控制开关、模式与自动锁屏");
        wmHidTelemetryText = new TextView(this);
        wmHidTelemetryText.setText(AuraService.wmHidTelemetry);
        wmHidTelemetryText.setTextColor(Color.rgb(165, 214, 167));
        wmHidTelemetryText.setTextSize(12.5f);
        wmHidTelemetryText.setPadding(0, 0, 0, dp(8));
        secWmHid.addView(wmHidTelemetryText);

        addSwitch(secWmHid,
                "启用 USB HID 直控电脑（/dev/hidg0 · 零第三方软件）",
                "同一根 USB-C 线挂出原生 USB HID 鼠标/指点设备（Mac/Windows/公司电脑即插即用，多屏扩展自动光学锁定当前投屏屏幕；Apple Silicon 首次弹窗点「允许」即可）。支持隔空捏合点击/拖动、Puck 左右键与滚轮，移出投屏窗口自动恢复眼镜本地控制",
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                });

        LinearLayout wmBtnRow = new LinearLayout(this);
        wmBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        wmHidModeBtn = makeButton(wmHidModeLabel(Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0)), Color.rgb(0, 105, 92));
        wmHidModeBtn.setOnClickListener(v -> {
            int next = (Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0) + 1) % 2;
            Prefs.putInt(this, Prefs.KEY_WM_HID_MODE, next);
            wmHidModeBtn.setText(wmHidModeLabel(next));
            syncService();
        });
        Button wmCalBtn = makeButton("自动锁定当前屏", Color.rgb(21, 101, 192));
        wmCalBtn.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_CAL_WM_HID);
            Toast.makeText(this, "正在自动锁定当前投屏屏幕（约 1 秒）…", Toast.LENGTH_SHORT).show();
        });
        wmBtnRow.addView(wmHidModeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f));
        LinearLayout.LayoutParams calLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        calLp.leftMargin = dp(8);
        wmBtnRow.addView(wmCalBtn, calLp);
        LinearLayout.LayoutParams wmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wmlp.topMargin = dp(8);
        secWmHid.addView(wmBtnRow, wmlp);

        LinearLayout tipCard = makeCard(page, "零软件自动光学锁屏 & 安全说明");
        addInfoText(tipCard,
                "• 纯 Puck 端光学锁屏：开启后 aura_inputd 自动执行约 0.8 秒的 3 帧抗视频干扰光学光标扫描，直接把 0..1 绝对坐标锁定在当前投屏显示的显示器区域——即使公司电脑是多屏扩展也无需安装任何软件。\n"
                        + "• 若调整了电脑显示器排列顺序，随时点击上方「自动锁定当前屏」即可重新校准，或切换为「相对鼠标」模式。\n"
                        + "• 默认关闭以确保不打断常规 ADB 调试，内置 160ms 防卡键看门狗。",
                12.3f, Color.rgb(185, 220, 245));
        addRootJumpRow(tipCard, "需要 KernelSU Root + SpaceFlinger v3.1 · 查看前置指南 →");

        return page;
    }

    private LinearLayout buildDpInPage() {
        LinearLayout page = makePageRoot(
                "原生有线 4K60 / 超宽屏 / 90Hz 输入",
                "需要 KernelSU Root", COLOR_ACCENT,
                "LT7911UXC 4-Lane HBR2 固件补丁 + Qualcomm CamX 6 模式解锁（Preset C v2.0.1），电脑端零软件直连 WiredMirrorGen3。");

        LinearLayout modeCard = makeCard(page, "Preset C v2.0.1 原生支持的 6 组分辨率 / 刷新率");
        addInfoText(modeCard,
                "• 2560 × 1600 @ 60 Hz  (16:10 · 完美匹配 XREAL Aura 原生比例，推荐默认)\n"
                        + "• 1920 × 1200 @ 90 / 60 Hz  (16:10 高刷流畅输入)\n"
                        + "• 3440 × 1440 @ 90 / 60 Hz  (21:9 高刷带鱼超宽屏，配合曲面面板极佳)\n"
                        + "• 3840 × 2160 @ 60 / 30 Hz  (真 4K + macOS 1920×1080 2× Retina HiDPI)\n"
                        + "• 3840 × 1080 @ 60 Hz  (32:9 超宽双屏工作台)\n"
                        + "• 1920 × 1080 @ 90 / 60 Hz  (16:9 高刷兼容模式)",
                12.5f, Color.rgb(200, 232, 255));

        LinearLayout guideCard = makeCard(page, "零变砖部署流程 & 线材要求");
        addInfoText(guideCard,
                "1. 在电脑端从本机提取原厂文件并安装 CamX 6-Mode 模块（零私有二进制分发）：\n"
                        + "   cd dpin_ultrawide && python3 build_dpin_ultrawide.py --pull --preset C --install && adb reboot\n"
                        + "2. 配对无线 ADB，拔掉 Puck↔电脑 USB-C 线（保持眼镜连接），刷入 LT7911UXC 固件：\n"
                        + "   adb -s <wireless-serial> shell 'su -c \"dpin-edid flash-uw\"'\n"
                        + "3. 任何时候一行命令恢复 100% 原厂：dpin-edid restore-stock（硬件 I2C-SPI 桥接恢复，绝不擦除 HDCP 密钥）。\n"
                        + "4. 线材要求：自带原装线仅支持 USB 2.0 充电；请使用支持 DP Alt Mode（USB 3.2 Gen2 / USB4 / TB4）+ 5A 充电的细软编织线。\n"
                        + "5. Mac 端可选快捷分辨率切换工具：./tools/aura-display 16:10 | 21:9-90 | 4k-hidpi | 32:9",
                12.2f, Color.rgb(185, 220, 245));
        addRootJumpRow(guideCard, "先完成 KernelSU Root 解锁 · 查看前置指南 →");

        return page;
    }

    // ---------------- MODULE 3: QUALITY OF LIFE & MISC ----------------

    private LinearLayout buildBypassPage() {
        LinearLayout page = makePageRoot(
                "真硬件旁路充电 (PMIC Bypass)",
                "需要 KernelSU Root", COLOR_ACCENT,
                "通过 Qualcomm PMIC 硬件级充电门控（charge_control_en）在插电观影或有线办公时直接由外部供电，消除快充发热与电池老化。");

        LinearLayout secRoot = makeCard(page, "实时电源遥测与门控开关");
        battTelemetryText = new TextView(this);
        battTelemetryText.setText(AuraService.batteryTelemetry);
        battTelemetryText.setTextColor(Color.rgb(165, 214, 167));
        battTelemetryText.setTextSize(12.8f);
        battTelemetryText.setPadding(0, 0, 0, dp(8));
        secRoot.addView(battTelemetryText);

        addSwitch(secRoot,
                "真硬件旁路充电（Qualcomm PMIC 直供电 · 禁止快充发热）",
                "电量达到上限后硬件切断电池充电，由外部 USB-C 直接给系统供电；低于下限时限流 0.5A 温控慢充，重启经由 99_aurahacks.sh 自动保持",
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, c); syncService(); });
        addSlider(secRoot, "旁路供电保护上限（达到即停止充电池）", 50, 95,
                Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_BYPASS_LIMIT, val); syncService(); });
        addRootJumpRow(secRoot, "未 Root？前往查看 KernelSU 解锁指南 →");

        return page;
    }

    private LinearLayout buildRefreshHzPage() {
        LinearLayout page = makePageRoot(
                "全局刷新率解锁 (60 / 72 / 90 Hz)",
                "需要 KernelSU Root", COLOR_ACCENT,
                "解除原厂 72 Hz 限制，一键在 Auto / 60 Hz / 72 Hz / 90 Hz 间切换，消除 OLED 低频闪烁。");

        LinearLayout secHz = makeCard(page, "眼镜刷新率模式切换（xr-hz）");
        hzStatusText = new TextView(this);
        hzStatusText.setText("当前刷新率模式：读取中…");
        hzStatusText.setTextColor(Color.rgb(144, 202, 249));
        hzStatusText.setTextSize(13f);
        hzStatusText.setPadding(0, 0, 0, dp(10));
        secHz.addView(hzStatusText);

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
            addRowButton(hzRow, hb, idx > 0);
        }
        secHz.addView(hzRow);

        addInfoText(secHz,
                "\n依赖 KernelSU 的 60_90_unlock 模块；安装 99_aurahacks.sh 开机自启后，每次重启自动将全局刷新率锁定为 90 Hz。",
                12f, COLOR_MUTED);
        addRootJumpRow(secHz, "前往 Root 解锁与 60_90_unlock 安装说明 →");

        return page;
    }

    private LinearLayout buildMultiVideoPage() {
        LinearLayout page = makePageRoot(
                "多视频同时播放与混音",
                "免 Root 可用 · Root 满血版", COLOR_AMBER,
                "解除原厂一次只能播放一个视频的限制，让多个悬浮视频窗口和有线投屏同时流畅播放并混合发声。");

        LinearLayout secMedia = makeCard(page, "三层并发播放总开关");
        addSwitch(secMedia,
                "允许多个视频窗口同时播放 & 混合发声",
                "同时开启系统 Multi Audio Focus、Qualcomm 多路音频 Offload 与 Chrome AudioFocusEnforcement 解除，重启自动保持",
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, c); syncService(); });

        LinearLayout detailCard = makeCard(page, "免 Root 与 Root 满血版能力差异");
        addInfoText(detailCard,
                "• Layer 1（免 Root 可用）：开启 Android 系统 Multi Audio Focus（settings put system multi_audio_focus_enabled 1），让独立 App 间不再互相抢占暂停音频焦点。\n"
                        + "• Layer 2（Root 解锁）：启用 Qualcomm 多路硬件音频 Offload（vendor.audio.offload.multiple.enabled=true），解除多路视频硬解争抢。\n"
                        + "• Layer 3（Root 解锁）：解除 Chrome 内部 AudioFocusEnforcement 限制，实测支持 2 个以上 Chrome 窗口 + YouTube XR + 有线投屏同时播放并混音。",
                12.3f, Color.rgb(185, 220, 245));
        addRootJumpRow(detailCard, "解锁满血三层混音 · 查看 Root 指南 →");

        return page;
    }

    // ---------------- HORIZONTAL PREREQUISITE: ROOT & SYSTEM DIAGNOSTICS ----------------

    private LinearLayout buildRootGuidePage() {
        LinearLayout page = makePageRoot(
                "Root 解锁、权限与运行状态",
                "横向基础模块 · 按需解锁", COLOR_PURPLE,
                "Root (KernelSU) 是跨功能块的底层能力：免 Root 即可畅享完整输入增强，解锁 Root 后三个功能模块自动开放全部硬件能力。");

        LinearLayout diagCard = makeCard(page, "实时运行环境诊断与权限管理");
        rootDiagText = new TextView(this);
        rootDiagText.setTextColor(Color.rgb(190, 225, 255));
        rootDiagText.setTextSize(12.5f);
        rootDiagText.setLineSpacing(dp(3), 1.0f);
        rootDiagText.setPadding(0, 0, 0, dp(10));
        diagCard.addView(rootDiagText);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button permBtn = makeButton("检查并授予浮窗 / 设置权限", Color.rgb(2, 119, 189));
        permBtn.setOnClickListener(v -> checkPermissions());
        Button devBtn = makeButton("打开开发者选项", Color.rgb(74, 52, 108));
        devBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "请先在关于设备中开启开发者选项", Toast.LENGTH_SHORT).show();
            }
        });
        addRowButton(btnRow, permBtn, false);
        addRowButton(btnRow, devBtn, true);
        diagCard.addView(btnRow);

        LinearLayout matrixCard = makeCard(page, "免 Root vs KernelSU Root 能力对照");
        addInfoText(matrixCard,
                "• 免 Root 即可使用（下载 GitHub Release 的 aurahacks-userspace 压缩包运行 ./install_prebuilt.sh）：\n"
                        + "  Input v2 3DoF 绝对空鼠 + Flip-to-Pause + 遛狗休眠、无分区 2D 滚轮触控板 + Z 轴重压层 + 旋腕缩放表冠 + 边缘掌心死区 + 空间浮窗、镜框 5 档双向电致变 HUD、Mouse-Lock 手势防误触、系统层多音频焦点。\n\n"
                        + "• 解锁 Bootloader + 刷入 KernelSU v3.3.1 后额外解锁：\n"
                        + "  开机永久自启（/data/adb/service.d/99_aurahacks.sh）、PM8550B 233Hz 硬件 LRA 线性马达震动、DP-In 原生 4K60 / 3440×1440@90 / 2560×1600、SpaceFlinger v3.1 曲面屏 + 曲面缩放手柄 + 3D 激光光束 + 4K 超采样 + 3D 拍手静音、WiredMirror USB HID 自动光学锁屏控电脑、真硬件 PMIC 旁路充电、全局 60/72/90Hz 解锁、Chrome 多窗混音满血版。",
                12.3f, Color.rgb(190, 222, 248));

        LinearLayout stepsCard = makeCard(page, "如何解锁 Root（零私有二进制 · 100% 可复现）");
        addInfoText(stepsCard,
                "1. 在电脑端通过 Docker 一键构建带双偏移 AVB0 签名的内核镜像：\n"
                        + "   cd kernel_build && ./build_ksu_boot.sh\n"
                        + "2. 开启开发者选项中的 OEM 解锁 → fastboot flashing unlock（会清除数据，白灯常闪后盲操恢复出厂：音量减 → 电源 → 音量减 → 电源）。\n"
                        + "3. 重启进 bootloader → fastboot --set-active=b && fastboot flash boot_b boot-ksu-avb.img && fastboot reboot。\n"
                        + "4. 安装 KernelSU Manager 并授权 Shell，再运行一次 install_prebuilt.sh（或 build_and_install.sh），自动部署永久 Root 开机自启。\n"
                        + "5. 紧急恢复：随时运行 ./stop_daemon.sh 释放所有输入接管；完整图文指南见 https://jeffowosun.github.io/aurahacks/#root-guide",
                12f, Color.rgb(185, 220, 245));

        return page;
    }

    // ---------------- NAVIGATION & LIVE STATUS ----------------

    private void registerPage(LinearLayout navList, FrameLayout detailContainer,
                              String id, String title, String subtitle, LinearLayout pageContent) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(13.3f);
        titleTv.setTextColor(Color.rgb(220, 232, 248));
        row.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText(subtitle);
        subTv.setTextSize(10.3f);
        subTv.setTextColor(COLOR_MUTED);
        subTv.setPadding(0, dp(1), 0, 0);
        row.addView(subTv);

        row.setOnClickListener(v -> selectPage(id));
        navList.addView(row, rlp);
        navEntries.put(id, new NavEntry(row, titleTv, subTv));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(pageContent);
        sv.setVisibility(View.GONE);
        detailContainer.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        detailPages.put(id, sv);
    }

    private void selectPage(String pageId) {
        if (!detailPages.containsKey(pageId)) {
            pageId = PAGE_OVERVIEW;
        }
        selectedPage = pageId;
        for (Map.Entry<String, ScrollView> entry : detailPages.entrySet()) {
            boolean active = entry.getKey().equals(pageId);
            entry.getValue().setVisibility(active ? View.VISIBLE : View.GONE);
        }
        for (Map.Entry<String, NavEntry> entry : navEntries.entrySet()) {
            boolean active = entry.getKey().equals(pageId);
            NavEntry ne = entry.getValue();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            if (active) {
                bg.setColor(Color.rgb(14, 77, 114));
                bg.setStroke(dp(1), COLOR_ACCENT);
                ne.titleTv.setTextColor(Color.WHITE);
                ne.titleTv.setTypeface(null, Typeface.BOLD);
                ne.subTv.setTextColor(Color.rgb(168, 224, 255));
            } else {
                bg.setColor(Color.TRANSPARENT);
                ne.titleTv.setTextColor(Color.rgb(198, 214, 234));
                ne.titleTv.setTypeface(null, Typeface.NORMAL);
                ne.subTv.setTextColor(COLOR_MUTED);
            }
            ne.row.setBackground(bg);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AuraService.onStatusChanged = this::refreshStatus;
        refreshStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AuraService.onStatusChanged = null;
    }

    private void applyHandToggle(boolean checked) {
        boolean ok = HandGestureHelper.setHandGesturesDisabled(this, checked);
        if (!ok) {
            Toast.makeText(this, "切换失败，请检查服务状态", Toast.LENGTH_SHORT).show();
        }
        refreshStatus();
    }

    private void syncSwitchQuiet(Switch sw, boolean val) {
        if (sw != null && sw.isChecked() != val) {
            suppressSwitchEvents = true;
            sw.setChecked(val);
            suppressSwitchEvents = false;
        }
    }

    private void refreshStatus() {
        boolean headFollowOk = OverlayManager.isUsingHeadFollowLayer();
        boolean overlayOk = Settings.canDrawOverlays(this);
        boolean writeOk = Settings.System.canWrite(this);
        boolean daemonOk = AuraService.isDaemonConnected;
        boolean handOff = HandGestureHelper.isHandGesturesDisabled(this);
        boolean airOn = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        boolean laserOn = Prefs.getBool(this, Prefs.KEY_LASER_MODE, false);
        boolean walkOn = Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false);

        syncSwitchQuiet(handDisableSwitch, handOff);
        syncSwitchQuiet(overviewHandSwitch, handOff);
        syncSwitchQuiet(airMouseSwitch, airOn);
        syncSwitchQuiet(laserModeSwitch, laserOn);
        syncSwitchQuiet(overviewAirSwitch, airOn);
        syncSwitchQuiet(walkSleepSwitch, walkOn);
        syncSwitchQuiet(overviewWalkSwitch, walkOn);

        if (sidebarBadgeText != null) {
            String badge = (daemonOk ? "● daemon 已连" : "○ 未连接")
                    + (AuraService.isLraHardwareReady ? " · LRA✓" : "")
                    + " · " + AuraService.activeHzMode;
            sidebarBadgeText.setText(badge);
            sidebarBadgeText.setTextColor(daemonOk ? Color.rgb(129, 212, 250) : Color.rgb(255, 183, 77));
        }

        String airLabel;
        if (!airOn) {
            airLabel = "关（纯触控板）";
        } else if (AuraService.isWalkSleeping) {
            airLabel = "⏸ 竖持休眠锁定";
        } else if (AuraService.isFlipPaused) {
            airLabel = "⏸ 已翻转暂停";
        } else if (laserOn) {
            airLabel = AuraService.isSfFovHookActive ? "3DoF 绝对激光 + 3D光束 ✓" : "3DoF 1:1 绝对指向";
        } else {
            airLabel = "相对空鼠 · 防抖" + stabilityShort(Prefs.getInt(this, Prefs.KEY_STABILITY, 2));
        }

        String txt = (daemonOk ? "● aura_inputd 已连接" : "○ 等待 aura_inputd 守护进程")
                + "   |   LRA马达: " + (AuraService.isLraHardwareReady ? "233Hz 就绪 ✓" : "未就绪")
                + "   |   刷新率: " + AuraService.activeHzMode
                + "\n指向模式: " + airLabel
                + "   |   光学FOV软边界: " + (AuraService.isSfFovHookActive ? "已激活 ✓" : "兼容软边界")
                + "\n浮窗层: " + (headFollowOk ? "头动随行 HUD ✓" : (overlayOk ? "普通浮窗" : "无权限 ✗"))
                + "   |   手势防误触: " + (handOff ? "已关" : "原生")
                + "   |   最近手势: " + AuraService.lastGestureLabel;
        if (statusText != null) {
            statusText.setText(txt);
            statusText.setTextColor(daemonOk ? Color.rgb(129, 212, 250) : Color.rgb(255, 183, 77));
        }
        if (pressureTelemetryText != null) {
            int th = Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200);
            pressureTelemetryText.setText(String.format(Locale.US,
                    "IQS9150 实时压力: %d  |  峰值: %d  |  阈值: %d",
                    AuraService.livePressure, AuraService.peakPressure, th));
        }
        if (battTelemetryText != null) {
            battTelemetryText.setText(AuraService.batteryTelemetry);
        }
        if (wmHidTelemetryText != null) {
            wmHidTelemetryText.setText(AuraService.wmHidTelemetry);
        }
        if (hzStatusText != null) {
            hzStatusText.setText("当前激活模式：" + AuraService.activeHzMode + "（点击下方按钮立即切换）");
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
        if (rootDiagText != null) {
            rootDiagText.setText(
                    "• 守护进程 aura_inputd：" + (daemonOk ? "已连接（127.0.0.1:19837）✓" : "未连接 — 请运行 ./install_prebuilt.sh 启动")
                            + "\n• PM8550B LRA 线性马达：" + (AuraService.isLraHardwareReady ? "233Hz 硬件原语就绪 ✓" : "待 Root 权限或未就绪")
                            + "\n• SpaceFlinger 光学 FOV / 3D 光束：" + (AuraService.isSfFovHookActive ? "v3.1 已激活 ✓" : "未检测到模块（软件兼容模式）")
                            + "\n• 浮窗权限 (SYSTEM_ALERT_WINDOW)：" + (overlayOk ? "已授予 ✓" : "未授予 ✗")
                            + "\n• 头动随行无障碍 HUD 层：" + (headFollowOk ? "已激活 (0.68m 随行) ✓" : "待启用（运行安装脚本可自动开启）")
                            + "\n• 系统设置权限 (WRITE_SETTINGS)：" + (writeOk ? "已授予 ✓" : "未授予 ✗")
                            + "\n• 硬件旁路遥测：" + AuraService.batteryTelemetry
                            + "\n• 当前刷新率模式：" + AuraService.activeHzMode);
        }
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, AuraService.class);
        i.setAction(action);
        startForegroundService(i);
    }

    private String wmHidModeLabel(int mode) {
        return (mode == 0)
                ? "模式：绝对定位（自动锁当前屏 · 点此切换）"
                : "模式：相对鼠标（触摸板推光标 · 点此切换）";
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
            case 0: return "相对空鼠点击防抖：关闭（原始零延迟 · 点此切换）";
            case 1: return "相对空鼠点击防抖：轻度（点此切换）";
            case 3: return "相对空鼠点击防抖：强力（点此切换）";
            default: return "相对空鼠点击防抖：均衡（推荐 · 点此切换）";
        }
    }

    private String headFollowLabel(int mode) {
        if (mode == 1) return "旧版鼠标随眼模式：1:1 随头动跟随（实验性 · 点此关闭）";
        if (mode == 2) return "旧版鼠标随眼模式：仅视野边缘拖带（实验性 · 点此关闭）";
        return "旧版鼠标随眼模式：已关闭 · 原生空间鼠标（推荐 · 点此切换）";
    }

    private void syncService() {
        sendServiceAction(AuraService.ACTION_SYNC_CONFIG);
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

    // ---------------- UI HELPERS ----------------

    private int dp(int v) {
        return Math.round(v * dp);
    }

    private View makeHorizontalDivider() {
        View v = new View(this);
        v.setBackgroundColor(COLOR_BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private View makeVerticalDivider() {
        View v = new View(this);
        v.setBackgroundColor(COLOR_BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));
        return v;
    }

    private void addNavGroupHeader(LinearLayout parent, String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.rgb(122, 146, 178));
        tv.setTextSize(10.8f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(dp(10), dp(10), dp(8), dp(4));
        parent.addView(tv);
    }

    private LinearLayout makePageRoot(String titleStr, String badgeText, int badgeColor, String descStr) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(16), dp(20), dp(26));

        LinearLayout hdrRow = new LinearLayout(this);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(titleStr);
        title.setTextColor(Color.WHITE);
        title.setTextSize(19.5f);
        title.setTypeface(null, Typeface.BOLD);
        hdrRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(this);
        badge.setText(badgeText);
        badge.setTextColor(badgeColor);
        badge.setTextSize(11.5f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Color.argb(34, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor)));
        pill.setStroke(dp(1), Color.argb(110, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor)));
        pill.setCornerRadius(dp(99));
        badge.setBackground(pill);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(10);
        hdrRow.addView(badge, blp);

        page.addView(hdrRow);

        TextView desc = new TextView(this);
        desc.setText(descStr);
        desc.setTextColor(COLOR_MUTED);
        desc.setTextSize(12.3f);
        desc.setPadding(0, dp(6), 0, dp(14));
        page.addView(desc);

        return page;
    }

    private LinearLayout makeCard(LinearLayout parent, String titleStr) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), COLOR_BORDER);
        card.setBackground(bg);
        int pad = dp(14);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        parent.addView(card, lp);

        TextView tv = new TextView(this);
        tv.setText(titleStr);
        tv.setTextColor(COLOR_ACCENT);
        tv.setTextSize(14.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, 0, 0, dp(8));
        card.addView(tv);
        return card;
    }

    private void addInfoText(LinearLayout parent, String text, float sizeSp, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(sizeSp);
        tv.setLineSpacing(dp(3), 1.0f);
        tv.setPadding(0, dp(2), 0, dp(6));
        parent.addView(tv);
    }

    private void addRootJumpRow(LinearLayout parent, String label) {
        Button b = makeButton(label, Color.rgb(42, 34, 74));
        b.setTextSize(12.5f);
        b.setOnClickListener(v -> selectPage(PAGE_ROOT_GUIDE));
        addFullButton(parent, b);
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
        t1.setTextSize(13.8f);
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

    private void addFullButton(LinearLayout parent, Button btn) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        parent.addView(btn, lp);
    }

    private void addRowButton(LinearLayout row, Button btn, boolean addLeftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (addLeftMargin) lp.leftMargin = dp(8);
        row.addView(btn, lp);
    }
}
