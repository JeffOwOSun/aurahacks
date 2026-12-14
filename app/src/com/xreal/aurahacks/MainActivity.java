package com.xreal.aurahacks;

import android.app.Activity;
import android.app.AlertDialog;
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
    private static final String PAGE_OTA_GUARD = "ota_guard";
    private static final String PAGE_ROOT_GUIDE = "root_guide";

    private static final int COLOR_BG = Color.rgb(9, 13, 20);
    private static final int COLOR_SIDEBAR = Color.rgb(13, 19, 31);
    private static final int COLOR_CARD = Color.rgb(19, 27, 40);
    private static final int COLOR_BORDER = Color.rgb(34, 49, 72);
    private static final int COLOR_ACCENT = Color.rgb(56, 189, 248);
    private static final int COLOR_MUTED = Color.rgb(148, 168, 194);
    private static final int COLOR_GREEN = Color.rgb(52, 211, 153);
    private static final int COLOR_AMBER = Color.rgb(251, 191, 36);
    private static final int COLOR_RED = Color.rgb(248, 113, 113);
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

    // OTA Guardian & Self-Updater UI refs
    private LinearLayout overviewOtaWarnCard;
    private TextView overviewOtaWarnText;
    private TextView otaPatcherMetaText;
    private TextView otaSfPartialBanner;
    private TextView otaModHzBadge;
    private TextView otaModHzDetail;
    private TextView otaModDpinBadge;
    private TextView otaModDpinDetail;
    private TextView otaModCurvedBadge;
    private TextView otaModCurvedDetail;
    private TextView otaModInputBadge;
    private TextView otaModInputDetail;
    private TextView otaModKsuBadge;
    private TextView otaModKsuDetail;
    private TextView otaSlotSummaryText;
    private TextView otaKmiStatusText;
    private TextView otaPrepStatusText;
    private Button otaPrepareBtn;
    private Button otaRebootBtn;
    private TextView selfUpdateReleaseText;
    private TextView selfUpdateProgressText;
    private Button checkReleaseBtn;
    private Button installReleaseBtn;
    private Button postUpdateRebootBtn;

    private Switch overviewAirSwitch;
    private Switch overviewHandSwitch;
    private Switch overviewAutoSleepSwitch;
    private Switch handDisableSwitch;
    private Switch airMouseSwitch;
    private Switch autoSleepSwitch;
    private Switch walkSleepSwitch;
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
        registerPage(navList, detailContainer, PAGE_OTA_GUARD,
                "🛡 系统更新与守护", "OTA 保留 Root · 自愈 · 自更新", buildOtaGuardPage());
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
        if (!Prefs.getBool(this, "migrated_v3_3_2_laser_default", false)) {
            Prefs.putBool(this, "migrated_v3_3_2_laser_default", true);
            Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, false);
            Prefs.putBool(this, Prefs.KEY_INPUT_V2, true);
            Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, true);
            Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, true);
            Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75);
            Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, true);
            Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, 3200);
            Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, true);
            Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, true);
            Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, 88);
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, true);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, true);
            Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, true);
            Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, false);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, false);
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

        // Prominent pending-OTA amber alert card (visible whenever otaStaged && !prepared)
        overviewOtaWarnCard = new LinearLayout(this);
        overviewOtaWarnCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setColor(Color.rgb(58, 38, 12));
        warnBg.setCornerRadius(dp(14));
        warnBg.setStroke(dp(1), COLOR_AMBER);
        overviewOtaWarnCard.setBackground(warnBg);
        int wpad = dp(14);
        overviewOtaWarnCard.setPadding(wpad, wpad, wpad, wpad);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(12);
        overviewOtaWarnCard.setVisibility(View.GONE);

        TextView warnTitle = new TextView(this);
        warnTitle.setText("⚠️ 系统 OTA 守护提醒");
        warnTitle.setTextColor(COLOR_AMBER);
        warnTitle.setTextSize(14.5f);
        warnTitle.setTypeface(null, Typeface.BOLD);
        warnTitle.setPadding(0, 0, 0, dp(6));
        overviewOtaWarnCard.addView(warnTitle);

        overviewOtaWarnText = new TextView(this);
        overviewOtaWarnText.setTextColor(Color.rgb(254, 243, 199));
        overviewOtaWarnText.setTextSize(13f);
        overviewOtaWarnText.setLineSpacing(dp(3), 1f);
        overviewOtaWarnText.setPadding(0, 0, 0, dp(8));
        overviewOtaWarnCard.addView(overviewOtaWarnText);

        Button warnJumpBtn = makeButton("前往保留 Root 并准备无痛重启 →", Color.rgb(180, 83, 9));
        warnJumpBtn.setOnClickListener(v -> selectPage(PAGE_OTA_GUARD));
        addFullButton(overviewOtaWarnCard, warnJumpBtn);
        page.addView(overviewOtaWarnCard, wlp);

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
        Button btnCurve = makeButton("◐ 曲面浮层", Color.rgb(2, 132, 199));
        btnCurve.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        addRowButton(row1, btnLra, false);
        addRowButton(row1, btnCurve, true);
        quickCard.addView(row1);

        LinearLayout toggleCard = makeCard(page, "核心开关速览");
        overviewAirSwitch = addSwitch(toggleCard,
                "启用 Puck 3DoF 绝对激光指针",
                "腰部手势视角近端渐隐光束 + 触控板 1:1 直滑翻页（自带原生惯性）",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshStatus();
                });
        overviewAutoSleepSwitch = addSwitch(toggleCard,
                "平放桌面 / 静置自动关闭空鼠（不抢手势）",
                "平放桌面 0.35s 或未主动移动 1.2s 自动彻底关闭激光并交还手势追踪；拿起即醒",
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, checked);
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
                "3DoF 绝对激光指针",
                "默认开启 · 腰部近端光束", COLOR_AMBER,
                "SpaceFlinger v3.3 统一绝对 3DoF 激光指向：腰部手势视角起射、近端渐隐不挡屏幕、四向过冲即自动校准（无需回中）、平放/静置自动关闭交还手势追踪。");

        LinearLayout cardLaser = makeCard(page, "3DoF 绝对激光与近端渐隐光束");
        airMouseSwitch = addSwitch(cardLaser,
                "启用 Puck 3DoF 绝对激光指针（默认开启）",
                "手腕绝对 3DoF 指向 + 整块触控板直接模拟手指触屏 1:1 丝滑滚动与原生惯性（点按左键 / 重压瞬发右键）",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshStatus();
                });
        addSwitch(cardLaser,
                "显示近端渐隐 3D 激光束（默认开启）",
                "从腰部/手部位置（眼下 ~52cm）起射，仅显示近端光尾并在距屏幕 35cm+ 处渐隐，绝不遮挡画面文字",
                Prefs.getBool(this, Prefs.KEY_LASER_BEAM, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_LASER_BEAM, checked);
                    syncService();
                });
        addSlider(cardLaser, "指向角度倍率（1.00x = 真实 1:1 腕角激光）", 40, 250,
                Math.round(Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f) * 100f),
                val -> String.format(Locale.US, "%.2fx", val / 100f),
                val -> {
                    Prefs.putFloat(this, Prefs.KEY_AIR_SENS, val / 100f);
                    syncService();
                });

        LinearLayout cardFov = makeCard(page, "视野软边界自动校准 & 静置自动关闭");
        addSwitch(cardFov,
                "真实光学 FOV 软边界 + 四向过冲校准（默认开启）",
                "上下左右甩到镜片视野边缘即自动吸收过冲（Overshoot = Calibration），反向回拉零死区，无需任何回中手势",
                Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, true),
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
        autoSleepSwitch = addSwitch(cardFov,
                "平放桌面 / 未主动移动自动关闭空鼠（默认开启）",
                "平放桌面 0.35s 或静置 1.2s 彻底关闭激光与光标，绝不抢手势追踪；拿起晃动或轻触触控板瞬间唤醒",
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });
        walkSleepSwitch = addSwitch(cardFov,
                "遛狗 / 竖持兜内触控双锁（默认关闭）",
                "Puck 垂在身侧 (>55°) 或放入口袋 0.3s 同时锁死触控板防兜内误触；抬手放平自动解锁",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });

        LinearLayout cardAdv = makeCard(page, "基础偏置选项");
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

        return page;
    }

    private LinearLayout buildTouchHapticsPage() {
        LinearLayout page = makePageRoot(
                "Input v2 触控与 LRA 线性马达",
                "免 Root / Root LRA", COLOR_AMBER,
                "整板无分区 90Hz 原生触控滑屏（带系统原生跟手 + 惯性回弹）、IQS9150 Z 轴压力 0ms 瞬发右键 + 旋腕缩放表冠、边缘掌心防误触，以及 Root 硬件 233Hz HV-LRA 线性马达反馈。");

        LinearLayout cardLra = makeCard(page, "PM8550B 233Hz HV-LRA 线性马达触觉反馈");
        addSwitch(cardLra,
                "启用原生内核 LRA 线性马达震动",
                "直通 /dev/input/event* 硬件原语（绕过 Android XR 系统 TOUCH 屏蔽）：点击咔嗒 / 滚动棘轮 / 重压按压 / 撞墙微震",
                Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, c); syncService(); });
        addSlider(cardLra, "LRA 触觉强度", 10, 100,
                Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, val); syncService(); });
        Button testHapBtn = makeButton("✦ 测试 LRA 线性马达手感（Tick → Click → Thud）", Color.rgb(69, 39, 160));
        testHapBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_TEST_HAPTIC));
        addFullButton(cardLra, testHapBtn);

        LinearLayout cardForce = makeCard(page, "Z 轴压力重压层 & 旋腕缩放表冠（IQS9150 实时校准）");
        addSwitch(cardForce,
                "启用 Z 轴压力重压层（0ms 瞬发右键 / 旋腕缩放）",
                "达到压力阈值触发假按键震感并冻结激光防漂移，松手瞬间触发右键（无等待延迟）；按住并旋腕即可缩放",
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

        LinearLayout cardPad = makeCard(page, "Input v2 无分区触控板 & 原生触控滑屏");
        addInfoText(cardPad,
                "• 轻触层：全板单指滑动 = 90Hz 原生触控滑屏（跟手 + 原生惯性，Mac 投屏窗口自动切为平滑滚轮） · 轻点 = 左键 · 点一下再按住 = 拖动\n"
                        + "• 重压层：单次重压松手 = 0ms 瞬发右键 · 重压+旋腕 = 缩放表冠\n"
                        + "• 掌心防误触：右手模式右侧大鱼际死区更宽、左侧全展开",
                12.2f, Color.rgb(185, 220, 245));

        addSwitch(cardPad,
                "接管触摸板并启用自定义手势",
                "关闭后立即释放 EVIOCGRAB 恢复原生触控板，绝不会锁死设备",
                Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, c); syncService(); });
        addSwitch(cardPad,
                "启用 Input v2 无分区正交交互（推荐）",
                "取消难够的侧边/底边滑条，整块板全权 90Hz 触控滑屏；关闭可切回旧版分区布局",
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

    // ---------------- HORIZONTAL PREREQUISITE: OTA GUARDIAN & SELF-UPDATER ----------------

    private LinearLayout buildOtaGuardPage() {
        LinearLayout page = makePageRoot(
                "系统更新与守护",
                "v4 自愈 · 免电脑升级", COLOR_GREEN,
                "开机自动为新系统重打 SpaceFlinger / DP-In / 60-90Hz 补丁（任一模块异常自动回退原厂零变砖）；后台检测到系统 OTA 时一键保留 Root，并支持直连 GitHub 校验自更新。");

        // Card A: Self-Healing Module Status (4 Decoupled Modules + Core)
        LinearLayout modCard = makeCard(page, "自愈模块状态 (4 独立模块 + 核心守护)");
        otaPatcherMetaText = new TextView(this);
        otaPatcherMetaText.setTextColor(COLOR_MUTED);
        otaPatcherMetaText.setTextSize(12f);
        otaPatcherMetaText.setPadding(0, 0, 0, dp(8));
        modCard.addView(otaPatcherMetaText);

        otaSfPartialBanner = new TextView(this);
        otaSfPartialBanner.setTextColor(COLOR_AMBER);
        otaSfPartialBanner.setTextSize(12.2f);
        otaSfPartialBanner.setTypeface(null, Typeface.BOLD);
        otaSfPartialBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable partialBg = new GradientDrawable();
        partialBg.setColor(Color.rgb(58, 38, 12));
        partialBg.setCornerRadius(dp(10));
        partialBg.setStroke(dp(1), COLOR_AMBER);
        otaSfPartialBanner.setBackground(partialBg);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.bottomMargin = dp(8);
        otaSfPartialBanner.setVisibility(View.GONE);
        modCard.addView(otaSfPartialBanner, pblp);

        TextView[] hzPair = addModuleStatusRow(modCard, "60/72/90Hz 全局刷新率（aura-refresh-rate）");
        otaModHzBadge = hzPair[0];
        otaModHzDetail = hzPair[1];

        TextView[] dpinPair = addModuleStatusRow(modCard, "DP-In 4K 超宽显示（aura-dpin-ultrawide）");
        otaModDpinBadge = dpinPair[0];
        otaModDpinDetail = dpinPair[1];

        TextView[] curvedPair = addModuleStatusRow(modCard, "曲面屏与 4K 超采样（aura-curved-panels）");
        otaModCurvedBadge = curvedPair[0];
        otaModCurvedDetail = curvedPair[1];

        TextView[] inputPair = addModuleStatusRow(modCard, "空间鼠标与 3DoF 激光（aura-spatial-mouse）");
        otaModInputBadge = inputPair[0];
        otaModInputDetail = inputPair[1];

        TextView[] ksuPair = addModuleStatusRow(modCard, "KernelSU Root + USB HID（aurahacks-core）");
        otaModKsuBadge = ksuPair[0];
        otaModKsuDetail = ksuPair[1];

        Button refreshOtaBtn = makeButton("↻ 刷新自愈与 OTA 状态", Color.rgb(30, 64, 98));
        refreshOtaBtn.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
            Toast.makeText(this, "正在查询守护状态…", Toast.LENGTH_SHORT).show();
        });
        addFullButton(modCard, refreshOtaBtn);

        // Card B: System OTA Root Guardian
        LinearLayout otaCard = makeCard(page, "系统 OTA 无痛升级守护");
        otaSlotSummaryText = new TextView(this);
        otaSlotSummaryText.setTextColor(Color.rgb(200, 228, 250));
        otaSlotSummaryText.setTextSize(12.6f);
        otaSlotSummaryText.setLineSpacing(dp(3), 1f);
        otaSlotSummaryText.setPadding(0, 0, 0, dp(6));
        otaCard.addView(otaSlotSummaryText);

        otaKmiStatusText = new TextView(this);
        otaKmiStatusText.setTextSize(12.6f);
        otaKmiStatusText.setTypeface(null, Typeface.BOLD);
        otaKmiStatusText.setLineSpacing(dp(3), 1f);
        otaKmiStatusText.setPadding(0, 0, 0, dp(8));
        otaCard.addView(otaKmiStatusText);

        otaPrepStatusText = new TextView(this);
        otaPrepStatusText.setTextColor(Color.rgb(185, 220, 245));
        otaPrepStatusText.setTextSize(12.2f);
        otaPrepStatusText.setLineSpacing(dp(3), 1f);
        otaPrepStatusText.setPadding(0, 0, 0, dp(8));
        otaPrepStatusText.setVisibility(View.GONE);
        otaCard.addView(otaPrepStatusText);

        otaPrepareBtn = makeButton("🛡 为新系统保留 Root 并准备重启", Color.rgb(4, 120, 87));
        otaPrepareBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_OTA_PREPARE));
        addFullButton(otaCard, otaPrepareBtn);

        otaRebootBtn = makeButton("🔄 立即重启进入新系统（完成准备后解锁）", Color.rgb(55, 71, 79));
        otaRebootBtn.setEnabled(false);
        otaRebootBtn.setOnClickListener(v -> showOtaRebootConfirmDialog(false));
        addFullButton(otaCard, otaRebootBtn);

        // Card C: PC-Free AuraHacks Self-Updater
        LinearLayout updCard = makeCard(page, "免电脑 AuraHacks 自更新 (GitHub Releases)");
        selfUpdateReleaseText = new TextView(this);
        selfUpdateReleaseText.setTextColor(Color.rgb(200, 228, 250));
        selfUpdateReleaseText.setTextSize(12.6f);
        selfUpdateReleaseText.setLineSpacing(dp(3), 1f);
        selfUpdateReleaseText.setPadding(0, 0, 0, dp(6));
        updCard.addView(selfUpdateReleaseText);

        selfUpdateProgressText = new TextView(this);
        selfUpdateProgressText.setTextColor(Color.rgb(129, 212, 250));
        selfUpdateProgressText.setTextSize(12.3f);
        selfUpdateProgressText.setLineSpacing(dp(3), 1f);
        selfUpdateProgressText.setPadding(0, 0, 0, dp(8));
        selfUpdateProgressText.setVisibility(View.GONE);
        updCard.addView(selfUpdateProgressText);

        LinearLayout updBtnRow = new LinearLayout(this);
        updBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        checkReleaseBtn = makeButton("☁ 检查 GitHub 最新版本", Color.rgb(2, 119, 189));
        checkReleaseBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_CHECK_RELEASE));
        installReleaseBtn = makeButton("⬇ 校验并自动安装", Color.rgb(55, 71, 79));
        installReleaseBtn.setEnabled(false);
        installReleaseBtn.setOnClickListener(v -> showSelfUpdateConfirmDialog());
        addRowButton(updBtnRow, checkReleaseBtn, false);
        addRowButton(updBtnRow, installReleaseBtn, true);
        updCard.addView(updBtnRow);

        postUpdateRebootBtn = makeButton("🔄 重启生效新 AuraHacks-Suite 模块", Color.rgb(21, 101, 192));
        postUpdateRebootBtn.setVisibility(View.GONE);
        postUpdateRebootBtn.setOnClickListener(v -> showOtaRebootConfirmDialog(true));
        addFullButton(updCard, postUpdateRebootBtn);

        addInfoText(updCard,
                "• 自动拉取 GitHub Releases 的 AuraHacks-Suite-v4.zip、AuraHacks.apk 与 SHA256SUMS.txt，强制 SHA-256 校验通过后由 Root 守护进程安装。",
                11.8f, COLOR_MUTED);

        return page;
    }

    private TextView[] addModuleStatusRow(LinearLayout parent, String title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(14, 21, 33));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), Color.rgb(28, 41, 60));
        box.setBackground(bg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(7);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(title);
        nameTv.setTextColor(Color.WHITE);
        nameTv.setTextSize(13f);
        nameTv.setTypeface(null, Typeface.BOLD);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badgeTv = new TextView(this);
        badgeTv.setText("检测中");
        badgeTv.setTextSize(11.3f);
        badgeTv.setTypeface(null, Typeface.BOLD);
        badgeTv.setPadding(dp(8), dp(2), dp(8), dp(2));
        top.addView(badgeTv);
        box.addView(top);

        TextView detailTv = new TextView(this);
        detailTv.setTextColor(COLOR_MUTED);
        detailTv.setTextSize(11.5f);
        detailTv.setPadding(0, dp(3), 0, 0);
        box.addView(detailTv);

        parent.addView(box, blp);
        return new TextView[]{ badgeTv, detailTv };
    }

    private void applyHealthBadge(TextView badgeTv, OtaState.Health health, String label) {
        if (badgeTv == null) return;
        int col = (health == OtaState.Health.GREEN) ? COLOR_GREEN
                : (health == OtaState.Health.RED ? COLOR_RED : COLOR_AMBER);
        badgeTv.setText(label);
        badgeTv.setTextColor(col);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Color.argb(34, Color.red(col), Color.green(col), Color.blue(col)));
        pill.setStroke(dp(1), Color.argb(120, Color.red(col), Color.green(col), Color.blue(col)));
        pill.setCornerRadius(dp(99));
        badgeTv.setBackground(pill);
    }

    private void updateSubsystemRow(TextView badgeTv, TextView detailTv, OtaState.SubsystemStatus sub) {
        if (badgeTv == null || detailTv == null) return;
        applyHealthBadge(badgeTv, sub.health(), sub.statusLabel());
        StringBuilder sb = new StringBuilder();
        if (!sub.reason.isEmpty()) {
            sb.append("原因：").append(sub.reason);
        } else if (!sub.patchedSha.isEmpty()) {
            sb.append("stock ").append(OtaState.shortSha(sub.stockSha))
                    .append(" → patched ").append(OtaState.shortSha(sub.patchedSha));
        } else {
            sb.append("等待 AuraHacks-Suite v4 开机自愈状态（/data/adb/aurahacks/patch_status.json）");
        }
        detailTv.setText(sb.toString());
        detailTv.setTextColor(sub.health() == OtaState.Health.RED ? Color.rgb(254, 202, 202) : COLOR_MUTED);
    }

    private void setButtonStyle(Button btn, boolean enabled, int activeBg) {
        if (btn == null) return;
        btn.setEnabled(enabled);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(enabled ? activeBg : Color.rgb(45, 55, 72));
        bg.setCornerRadius(dp(10));
        btn.setBackground(bg);
        btn.setTextColor(enabled ? Color.WHITE : Color.rgb(148, 163, 184));
    }

    private void showOtaRebootConfirmDialog(boolean postSelfUpdate) {
        OtaState.OtaStatus ota = AuraService.latestOtaStatus;
        String title = postSelfUpdate ? "确认立即重启生效新模块？" : "确认重启进入新系统？";
        String msg = postSelfUpdate
                ? "AuraHacks-Suite 新模块已安装完成，重启后立即生效。\n\n确定现在重启 XREAL Aura Puck？"
                : "已为槽位 " + (ota.preparedSlot.isEmpty() ? ota.inactiveSlot : ota.preparedSlot)
                        + " (" + ota.stagedBuildDisplay() + ") 保留 KernelSU Root"
                        + (ota.backupPath.isEmpty() ? "" : "\n原厂备份：" + ota.backupPath)
                        + "\n\n首次开机将自动本地自愈补丁（约 0.4s，无需电脑）。确定立即重启？";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("立即重启", (d, w) -> {
                    Intent i = new Intent(this, AuraService.class);
                    i.setAction(AuraService.ACTION_OTA_REBOOT);
                    if (postSelfUpdate) {
                        i.putExtra(AuraService.EXTRA_ALLOW_POST_UPDATE_REBOOT, true);
                    }
                    startForegroundService(i);
                    Toast.makeText(this, "正在重启设备…", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("暂不重启", null)
                .show();
    }

    private void showSelfUpdateConfirmDialog() {
        OtaState.ReleaseInfo rel = AuraService.latestRelease;
        if (rel == null || !rel.hasInstallableAsset()) return;
        StringBuilder sb = new StringBuilder();
        sb.append("将从 GitHub Release ").append(rel.tagName).append(" 下载以下资产并强制通过 SHA256SUMS.txt 校验：\n");
        if (rel.hasSuiteZip()) {
            sb.append("• ").append(rel.suiteZipName).append(" (")
                    .append(formatBytes(rel.suiteZipSize)).append(") → ksud module install\n");
        }
        if (rel.hasApk()) {
            sb.append("• ").append(rel.apkName).append(" (")
                    .append(formatBytes(rel.apkSize)).append(") → pm install -r\n");
        }
        sb.append("\n安装 APK 完成后本应用会自动重启。确认继续？");
        new AlertDialog.Builder(this)
                .setTitle("确认下载并安装更新 " + rel.tagName + "？")
                .setMessage(sb.toString())
                .setPositiveButton("校验并安装", (d, w) ->
                        sendServiceAction(AuraService.ACTION_DOWNLOAD_INSTALL_UPDATE))
                .setNegativeButton("取消", null)
                .show();
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0) return "未知大小";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private String getInstalledAppVersion() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return vn != null ? vn : "4.0";
        } catch (Throwable t) {
            return "4.0";
        }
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
            if (PAGE_OTA_GUARD.equals(entry.getKey()) && AuraService.latestOtaStatus.needsOtaWarning()) {
                ne.subTv.setTextColor(COLOR_AMBER);
            }
            ne.row.setBackground(bg);
        }
        if (PAGE_OTA_GUARD.equals(pageId) && AuraService.isDaemonConnected) {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AuraService.onStatusChanged = this::refreshStatus;
        if (AuraService.isDaemonConnected) {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
        }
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
        boolean autoSleepOn = Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true);
        boolean walkOn = Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false);

        syncSwitchQuiet(handDisableSwitch, handOff);
        syncSwitchQuiet(overviewHandSwitch, handOff);
        syncSwitchQuiet(airMouseSwitch, airOn);
        syncSwitchQuiet(overviewAirSwitch, airOn);
        syncSwitchQuiet(autoSleepSwitch, autoSleepOn);
        syncSwitchQuiet(overviewAutoSleepSwitch, autoSleepOn);
        syncSwitchQuiet(walkSleepSwitch, walkOn);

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
        } else if (AuraService.isAutoSleeping) {
            airLabel = "FLAT_DESK".equals(AuraService.autoSleepReason)
                    ? "⏸ 平放桌面休眠（手势可用）"
                    : "⏸ 静置自动休眠（手势可用）";
        } else {
            airLabel = AuraService.isSfFovHookActive ? "3DoF 绝对激光 + 近端光束 ✓" : "3DoF 绝对指向";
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
                            + "\n• SpaceFlinger v3.3 绝对激光 / 触屏滑屏：" + (AuraService.isSfFovHookActive ? "v3.3 已激活 ✓" : "未检测到模块（软件兼容模式）")
                            + "\n• 浮窗权限 (SYSTEM_ALERT_WINDOW)：" + (overlayOk ? "已授予 ✓" : "未授予 ✗")
                            + "\n• 头动随行无障碍 HUD 层：" + (headFollowOk ? "已激活 (0.68m 随行) ✓" : "待启用（运行安装脚本可自动开启）")
                            + "\n• 系统设置权限 (WRITE_SETTINGS)：" + (writeOk ? "已授予 ✓" : "未授予 ✗")
                            + "\n• 硬件旁路遥测：" + AuraService.batteryTelemetry
                            + "\n• 当前刷新率模式：" + AuraService.activeHzMode);
        }

        refreshOtaGuardUi(daemonOk);
    }

    private void refreshOtaGuardUi(boolean daemonOk) {
        OtaState.OtaStatus ota = AuraService.latestOtaStatus;

        // Overview amber pending-OTA warning card
        if (overviewOtaWarnCard != null && overviewOtaWarnText != null) {
            if (ota.needsOtaWarning()) {
                overviewOtaWarnCard.setVisibility(View.VISIBLE);
                overviewOtaWarnText.setText(ota.overviewWarningText());
            } else {
                overviewOtaWarnCard.setVisibility(View.GONE);
            }
        }

        // Sidebar subtle alert subtitle when pending OTA needs Root preservation
        NavEntry otaNav = navEntries.get(PAGE_OTA_GUARD);
        if (otaNav != null) {
            if (ota.needsOtaWarning()) {
                otaNav.subTv.setText("⚠️ 检测到系统更新 · 待保留 Root");
                otaNav.subTv.setTextColor(COLOR_AMBER);
            } else {
                otaNav.subTv.setText("OTA 保留 Root · 自愈 · 自更新");
                otaNav.subTv.setTextColor(PAGE_OTA_GUARD.equals(selectedPage)
                        ? Color.rgb(168, 224, 255) : COLOR_MUTED);
            }
        }

        // Card A: Self-healing module statuses
        if (otaPatcherMetaText != null) {
            if (!daemonOk) {
                otaPatcherMetaText.setText("守护进程 aura_inputd 未连接，等待本地状态…");
            } else if (!ota.loaded) {
                otaPatcherMetaText.setText("正在读取 aurahacks-patcher 与 patch_status.json…");
            } else if (!ota.patcherInstalled) {
                otaPatcherMetaText.setText("未检测到 /data/adb/aurahacks/aurahacks-patcher（安装 AuraHacks-Suite v4 后开启全自动自愈与 OTA 守护）");
            } else if (!ota.error.isEmpty()) {
                otaPatcherMetaText.setText("状态查询异常：" + ota.error);
            } else {
                String fp = ota.patchStatus.buildFp.isEmpty() ? ota.currentBuild : ota.patchStatus.buildFp;
                otaPatcherMetaText.setText("aurahacks-patcher 已就绪 ✓ · 当前系统指纹：" + fp);
            }
        }
        if (otaSfPartialBanner != null) {
            if (ota.patchStatus.sf.isPartial()) {
                String r = ota.patchStatus.sf.reason;
                otaSfPartialBanner.setText("⚠ SpaceFlinger 部分降级运行（单插件已安全回退原厂）"
                        + (r.isEmpty() ? "" : "：" + r));
                otaSfPartialBanner.setVisibility(View.VISIBLE);
            } else {
                otaSfPartialBanner.setVisibility(View.GONE);
            }
        }
        updateSubsystemRow(otaModHzBadge, otaModHzDetail, ota.patchStatus.hz);
        updateSubsystemRow(otaModDpinBadge, otaModDpinDetail, ota.patchStatus.dpin);
        updateSubsystemRow(otaModCurvedBadge, otaModCurvedDetail, ota.patchStatus.effectiveCurved());
        updateSubsystemRow(otaModInputBadge, otaModInputDetail, ota.patchStatus.effectiveInput());

        if (otaModKsuBadge != null && otaModKsuDetail != null) {
            OtaState.Health kh = ota.kernelSuHidHealth();
            String kLabel = !ota.loaded ? "检测中"
                    : (ota.activeHasKsu && ota.activeHasHid ? "KSU + HID 就绪 ✓"
                    : (ota.activeHasKsu ? "KSU 已激活 (HID 待连)" : "未检测到 Root"));
            applyHealthBadge(otaModKsuBadge, kh, kLabel);
            if (!ota.loaded) {
                otaModKsuDetail.setText("等待守护进程返回内核特征…");
            } else {
                String kmiInfo = ota.activeKmi.isEmpty() ? "" : (" · KMI " + ota.activeKmi);
                otaModKsuDetail.setText("KernelSU: " + (ota.activeHasKsu ? "已启用 ✓" : "未启用 ✗")
                        + "  |  USB HID: " + (ota.activeHasHid ? "就绪 ✓" : "未挂载")
                        + kmiInfo);
            }
            otaModKsuDetail.setTextColor(kh == OtaState.Health.RED ? Color.rgb(254, 202, 202) : COLOR_MUTED);
        }

        // Card B: System OTA Guardian
        if (otaSlotSummaryText != null && otaKmiStatusText != null) {
            if (!ota.loaded) {
                otaSlotSummaryText.setText("正在读取当前槽位与非活动槽位启动镜像信息…");
                otaKmiStatusText.setText("");
            } else {
                String curSlot = ota.activeSlot.isEmpty() ? "-" : ota.activeSlot;
                String curBuild = ota.currentBuild.isEmpty() ? "未知" : ota.currentBuild;
                String curPatch = ota.activePatchLevel.isEmpty() ? "" : (" · 补丁 " + ota.activePatchLevel);
                String curKmi = ota.activeKmi.isEmpty() ? "未知" : ota.activeKmi;
                StringBuilder slotSb = new StringBuilder();
                slotSb.append("• 当前活动槽位 (").append(curSlot).append(")：")
                        .append(curBuild).append(curPatch)
                        .append("\n  KMI: ").append(curKmi)
                        .append("  |  Root: ").append(ota.activeHasKsu ? "KernelSU ✓" : "无");

                String inSlot = ota.inactiveSlot.isEmpty() ? "-" : ota.inactiveSlot;
                if (ota.otaStaged) {
                    String stPatch = ota.inactivePatchLevel.isEmpty() ? "" : (" · 补丁 " + ota.inactivePatchLevel);
                    String inKmi = ota.inactiveKmi.isEmpty() ? "未知" : ota.inactiveKmi;
                    slotSb.append("\n• 挂起新槽位 (").append(inSlot).append(")：")
                            .append(ota.stagedBuildDisplay()).append(stPatch)
                            .append("\n  KMI: ").append(inKmi)
                            .append("  |  新槽位 Root: ").append(ota.inactiveHasKsu ? "已保留 ✓" : "原厂无 Root");
                } else {
                    slotSb.append("\n• 挂起新槽位 (").append(inSlot).append(")：暂无已下载的后台系统 OTA");
                }
                otaSlotSummaryText.setText(slotSb.toString());

                if (!ota.patcherInstalled) {
                    otaKmiStatusText.setText("需先安装 AuraHacks-Suite v4 才能自动检测并保留 OTA Root");
                    otaKmiStatusText.setTextColor(COLOR_AMBER);
                } else if (!ota.otaStaged) {
                    otaKmiStatusText.setText("✓ 系统稳定：当前无挂起 OTA，待官方推送下载后此处自动提示");
                    otaKmiStatusText.setTextColor(COLOR_GREEN);
                } else if (ota.prepared) {
                    otaKmiStatusText.setText("✓ 已为新槽位 " + (ota.preparedSlot.isEmpty() ? inSlot : ota.preparedSlot)
                            + " 保留 KernelSU Root，可安全重启进入新系统！");
                    otaKmiStatusText.setTextColor(COLOR_GREEN);
                } else if (!ota.kmiCompatible) {
                    otaKmiStatusText.setText("✗ KMI 不兼容（当前 " + curKmi + " ≠ 新槽位 " + ota.inactiveKmi
                            + "），已自动禁用迁移以防无法开机，请等待新版内核");
                    otaKmiStatusText.setTextColor(COLOR_RED);
                } else if (!ota.activeHasKsu) {
                    otaKmiStatusText.setText("✗ 当前活动槽位未检测到 KernelSU 内核，无法提取迁移");
                    otaKmiStatusText.setTextColor(COLOR_RED);
                } else {
                    otaKmiStatusText.setText("✓ KMI 完全兼容 (" + curKmi + ") — 请点击下方按钮保留 Root 后再重启！");
                    otaKmiStatusText.setTextColor(COLOR_AMBER);
                }
            }
        }

        if (otaPrepStatusText != null) {
            String msg = AuraService.otaPrepareMessage;
            if (msg.isEmpty() && ota.prepared && !ota.backupPath.isEmpty()) {
                msg = "原厂 boot 镜像已备份至：" + ota.backupPath;
            }
            if (!msg.isEmpty()) {
                otaPrepStatusText.setVisibility(View.VISIBLE);
                otaPrepStatusText.setText(msg);
                otaPrepStatusText.setTextColor(msg.startsWith("✗") ? COLOR_RED
                        : (msg.startsWith("✓") ? COLOR_GREEN : Color.rgb(185, 220, 245)));
            } else {
                otaPrepStatusText.setVisibility(View.GONE);
            }
        }

        if (otaPrepareBtn != null) {
            boolean canPrep = daemonOk && ota.canPrepareOta() && !AuraService.otaPrepareBusy;
            if (AuraService.otaPrepareBusy) {
                otaPrepareBtn.setText("⏳ 正在写入非活动槽位并校验 SHA-256…");
            } else if (ota.prepared && ota.otaStaged) {
                otaPrepareBtn.setText("✓ 新槽位 Root 已保留就绪");
            } else {
                otaPrepareBtn.setText("🛡 为新系统保留 Root 并准备重启");
            }
            setButtonStyle(otaPrepareBtn, canPrep, Color.rgb(4, 120, 87));
        }

        if (otaRebootBtn != null) {
            boolean canReboot = daemonOk && ota.canRebootToNewSlot() && !AuraService.otaPrepareBusy;
            otaRebootBtn.setText(canReboot
                    ? "🔄 立即重启进入新系统（已保留 Root）"
                    : "🔒 立即重启进入新系统（保留 Root 成功后解锁）");
            setButtonStyle(otaRebootBtn, canReboot, Color.rgb(2, 119, 189));
        }

        // Card C: PC-Free AuraHacks Self-Updater
        if (selfUpdateReleaseText != null) {
            String localVer = getInstalledAppVersion();
            StringBuilder rsb = new StringBuilder();
            rsb.append("本机版本：v").append(localVer).append("\n");
            rsb.append(AuraService.releaseCheckMessage);
            OtaState.ReleaseInfo rel = AuraService.latestRelease;
            if (rel != null) {
                rsb.append("\n最新 Release：").append(rel.tagName);
                if (!rel.publishedAt.isEmpty()) {
                    rsb.append(" (").append(rel.publishedAt.length() >= 10 ? rel.publishedAt.substring(0, 10) : rel.publishedAt).append(")");
                }
                rsb.append("\n资产清单：");
                if (rel.hasSuiteZip()) {
                    rsb.append(rel.suiteZipName).append(" (").append(formatBytes(rel.suiteZipSize)).append(")");
                }
                if (rel.hasApk()) {
                    if (rel.hasSuiteZip()) rsb.append("  +  ");
                    rsb.append(rel.apkName).append(" (").append(formatBytes(rel.apkSize)).append(")");
                }
                if (!rel.hasInstallableAsset()) {
                    rsb.append("无直接可安装包");
                }
                rsb.append("  |  SHA256SUMS: ").append(rel.shaSumsUrl.isEmpty() ? "缺失 ✗" : "已附带 ✓");
            }
            selfUpdateReleaseText.setText(rsb.toString());
        }

        if (selfUpdateProgressText != null) {
            String prog = AuraService.selfUpdateStatus;
            if (!prog.isEmpty()) {
                selfUpdateProgressText.setVisibility(View.VISIBLE);
                selfUpdateProgressText.setText(prog);
                selfUpdateProgressText.setTextColor(prog.startsWith("✗") ? COLOR_RED
                        : (prog.startsWith("✓") ? COLOR_GREEN : Color.rgb(129, 212, 250)));
            } else {
                selfUpdateProgressText.setVisibility(View.GONE);
            }
        }

        if (checkReleaseBtn != null) {
            boolean canCheck = !AuraService.releaseCheckBusy && !AuraService.selfUpdateBusy;
            checkReleaseBtn.setText(AuraService.releaseCheckBusy ? "⏳ 检查中…" : "☁ 检查 GitHub 最新版本");
            setButtonStyle(checkReleaseBtn, canCheck, Color.rgb(2, 119, 189));
        }

        if (installReleaseBtn != null) {
            OtaState.ReleaseInfo rel = AuraService.latestRelease;
            boolean canInstall = daemonOk && rel != null && rel.hasInstallableAsset()
                    && !rel.shaSumsUrl.isEmpty() && !AuraService.selfUpdateBusy;
            installReleaseBtn.setText(AuraService.selfUpdateBusy ? "⏳ 下载安装中…" : "⬇ 校验并自动安装");
            setButtonStyle(installReleaseBtn, canInstall, Color.rgb(4, 120, 87));
        }

        if (postUpdateRebootBtn != null) {
            postUpdateRebootBtn.setVisibility(
                    (daemonOk && AuraService.selfUpdateSuccess && !AuraService.selfUpdateBusy)
                            ? View.VISIBLE : View.GONE);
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
