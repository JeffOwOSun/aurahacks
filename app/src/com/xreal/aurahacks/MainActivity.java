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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Split-pane spatial control center for AuraHacks on Android XR Puck:
 * Left navigation sidebar (7 dedicated pages) + right focused content pane.
 */
public class MainActivity extends Activity {

    private static final String[] PAGE_NAV_LABELS = {
            "◉  总览",
            "⚡ 空鼠与激光",
            "✦  触控与震动",
            "◐  曲面与锐度",
            "✋ 手势与镜框",
            "🔋 电源与显示",
            "🖥 虚拟多屏"
    };

    private static final String[] PAGE_TITLES = {
            "总览与快捷控制",
            "空鼠与 3DoF 绝对激光指针",
            "Input v2 触控与 LRA 线性马达",
            "空间曲面屏与 4K 超采样",
            "手势防误触与镜框按键 HUD",
            "电源旁路、刷新率与多路音频",
            "公司 Mac 虚拟多屏与系统权限"
    };

    private TextView sidebarBadgeText;
    private TextView pageHeaderTitle;
    private TextView statusText;
    private TextView battTelemetryText;
    private TextView panelSummaryText;
    private TextView pressureTelemetryText;
    private TextView wmHidTelemetryText;

    private Switch overviewAirSwitch;
    private Switch overviewHandSwitch;
    private Switch overviewWalkSwitch;
    private Switch handDisableSwitch;
    private Switch airMouseSwitch;
    private Switch walkSleepSwitch;
    private Button headFollowBtn;
    private Button stabilityBtn;
    private Button wmHidModeBtn;

    private final TextView[] navItems = new TextView[PAGE_NAV_LABELS.length];
    private final LinearLayout[] pages = new LinearLayout[PAGE_NAV_LABELS.length];
    private ScrollView rightScroll;
    private int activePage = 0;

    private boolean suppressSwitchEvents = false;
    private float dp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;

        runOneTimeMigrations();

        // Split-pane root layout: Left Sidebar + 1dp Divider + Right Detail ScrollView
        LinearLayout splitRoot = new LinearLayout(this);
        splitRoot.setOrientation(LinearLayout.HORIZONTAL);
        splitRoot.setBackgroundColor(Color.rgb(10, 14, 21));

        // ---------------- LEFT NAVIGATION SIDEBAR ----------------
        ScrollView navScroll = new ScrollView(this);
        navScroll.setBackgroundColor(Color.rgb(15, 22, 35));
        navScroll.setVerticalScrollBarEnabled(false);

        LinearLayout navCol = new LinearLayout(this);
        navCol.setOrientation(LinearLayout.VERTICAL);
        navCol.setPadding(dp(12), dp(18), dp(12), dp(18));
        navScroll.addView(navCol);

        TextView brand = new TextView(this);
        brand.setText("AuraHacks");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(19f);
        brand.getPaint().setFakeBoldText(true);
        brand.setPadding(dp(8), 0, dp(8), dp(2));
        navCol.addView(brand);

        sidebarBadgeText = new TextView(this);
        sidebarBadgeText.setText("连接中…");
        sidebarBadgeText.setTextColor(Color.rgb(129, 212, 250));
        sidebarBadgeText.setTextSize(11.5f);
        sidebarBadgeText.setPadding(dp(8), 0, dp(8), dp(14));
        navCol.addView(sidebarBadgeText);

        for (int i = 0; i < PAGE_NAV_LABELS.length; i++) {
            final int idx = i;
            TextView item = new TextView(this);
            item.setText(PAGE_NAV_LABELS[i]);
            item.setTextSize(13.8f);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(12), dp(11), dp(10), dp(11));
            item.setOnClickListener(v -> selectPage(idx));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = dp(6);
            navCol.addView(item, nlp);
            navItems[i] = item;
        }

        splitRoot.addView(navScroll, new LinearLayout.LayoutParams(
                dp(196), ViewGroup.LayoutParams.MATCH_PARENT));

        // Vertical hairline divider
        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(34, 50, 72));
        splitRoot.addView(divider, new LinearLayout.LayoutParams(
                dp(1), ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- RIGHT CONTENT PANE ----------------
        LinearLayout rightWrap = new LinearLayout(this);
        rightWrap.setOrientation(LinearLayout.VERTICAL);
        rightWrap.setBackgroundColor(Color.rgb(10, 14, 21));

        pageHeaderTitle = new TextView(this);
        pageHeaderTitle.setTextColor(Color.WHITE);
        pageHeaderTitle.setTextSize(19f);
        pageHeaderTitle.getPaint().setFakeBoldText(true);
        pageHeaderTitle.setPadding(dp(20), dp(16), dp(20), dp(10));
        rightWrap.addView(pageHeaderTitle);

        View topDiv = new View(this);
        topDiv.setBackgroundColor(Color.rgb(28, 42, 62));
        rightWrap.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        rightScroll = new ScrollView(this);
        FrameLayout pageHost = new FrameLayout(this);
        pageHost.setPadding(dp(18), dp(14), dp(18), dp(24));
        rightScroll.addView(pageHost);
        rightWrap.addView(rightScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        splitRoot.addView(rightWrap, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        for (int i = 0; i < pages.length; i++) {
            LinearLayout p = new LinearLayout(this);
            p.setOrientation(LinearLayout.VERTICAL);
            p.setVisibility(View.GONE);
            pageHost.addView(p, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            pages[i] = p;
        }

        // Build all 7 focused pages
        buildOverviewPage(pages[0]);
        buildAirLaserPage(pages[1]);
        buildTouchHapticsPage(pages[2]);
        buildCurvePage(pages[3]);
        buildHandTemplePage(pages[4]);
        buildPowerDisplayPage(pages[5]);
        buildDeskSystemPage(pages[6]);

        setContentView(splitRoot);
        selectPage(0);

        // Start core service immediately
        Intent svc = new Intent(this, AuraService.class);
        svc.setAction(AuraService.ACTION_START);
        startForegroundService(svc);
        handleDebugPreview(getIntent());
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

    private void selectPage(int idx) {
        if (idx < 0 || idx >= pages.length) return;
        activePage = idx;
        pageHeaderTitle.setText(PAGE_TITLES[idx]);
        for (int i = 0; i < pages.length; i++) {
            boolean sel = (i == idx);
            pages[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            if (sel) {
                bg.setColor(Color.rgb(14, 77, 114));
                bg.setStroke(dp(1), Color.rgb(56, 189, 248));
                navItems[i].setTextColor(Color.WHITE);
                navItems[i].getPaint().setFakeBoldText(true);
            } else {
                bg.setColor(Color.TRANSPARENT);
                navItems[i].setTextColor(Color.rgb(176, 196, 218));
                navItems[i].getPaint().setFakeBoldText(false);
            }
            navItems[i].setBackground(bg);
        }
        rightScroll.post(() -> rightScroll.scrollTo(0, 0));
    }

    // ---------------- PAGE 0: OVERVIEW ----------------
    private void buildOverviewPage(LinearLayout parent) {
        LinearLayout cardStat = makeCard(parent, "系统实时状态");
        statusText = new TextView(this);
        statusText.setTextColor(Color.rgb(129, 212, 250));
        statusText.setTextSize(13f);
        statusText.setLineSpacing(dp(3), 1f);
        cardStat.addView(statusText);

        LinearLayout quickCard = makeCard(parent, "常用快捷操作");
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

        LinearLayout toggleCard = makeCard(parent, "核心开关速览");
        overviewAirSwitch = addSwitch(toggleCard,
                "启用 Puck 空鼠 / 3DoF 激光指针",
                "可在左侧「空鼠与激光」切换绝对激光模式与 3D 光束",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshStatus();
                });
        overviewWalkSwitch = addSwitch(toggleCard,
                "遛狗 / 竖持自动休眠锁定",
                "Puck 垂在身侧 (>55°) 或放入口袋 0.3s 锁死空鼠与触控，抬手自动唤醒回中",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });
        overviewHandSwitch = addSwitch(toggleCard,
                "关闭手势识别（锁定 MOUSE 模式 + 保活）",
                "彻底防手势误触，且不会切到头控光标",
                HandGestureHelper.isHandGesturesDisabled(this),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    applyHandToggle(checked);
                });
    }

    // ---------------- PAGE 1: AIR MOUSE & 3DoF LASER POINTER ----------------
    private void buildAirLaserPage(LinearLayout parent) {
        LinearLayout cardLaser = makeCard(parent, "3DoF 绝对激光指针（基于 200Hz 重力锁定姿态）");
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
        addSwitch(cardLaser,
                "绝对 3DoF 激光指向模式（告别相对速度漂移）",
                "读取 Puck 硬件融合 GameRotationVector 四元数：俯仰永久锁定重力、偏航 1:1 绝对腕角指向，手腕归位光标必回原点",
                Prefs.getBool(this, Prefs.KEY_LASER_MODE, true),
                (v, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_LASER_MODE, checked);
                    syncService();
                    refreshStatus();
                });
        addSwitch(cardLaser,
                "显示 3D 空间激光束（SpaceFlinger v3.0 Vulkan 渲染）",
                "从虚拟握持手位向命中窗口投射实体 3D 激光束（悬停青色 / 拖动紫红 / 重压琥珀）",
                Prefs.getBool(this, Prefs.KEY_LASER_BEAM, true),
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

        LinearLayout cardFov = makeCard(parent, "真实光学视野软边界 & 遛狗自动休眠");
        addSwitch(cardFov,
                "SpaceFlinger 真实光学 FOV 软边界（零死区过冲自校准）",
                "视野内 100% 世界锁定抗头动抖动；甩过视野边缘即刻丢弃过冲并微震，反向回拉瞬间即等价回中",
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
        walkSleepSwitch = addSwitch(cardFov,
                "遛狗 / 竖持自动休眠锁定（空鼠 + 触控双锁）",
                "Puck 垂在身侧 (>55°) 或放入口袋 0.3s 锁死输入并轻震；抬手放平 0.2s 唤醒并居中",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, true),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, checked);
                    syncService();
                    refreshStatus();
                });

        Button recBtn = makeButton("⌖ 立即居中校准激光 / 空鼠光标", Color.rgb(0, 105, 92));
        recBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_RECENTER_CURSOR));
        addFullButton(cardFov, recBtn);

        LinearLayout cardAdv = makeCard(parent, "高级调校与可选辅助");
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
                "备用软件视野限位（SpaceFlinger v3.0 未生效时自动接管）",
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
    }

    // ---------------- PAGE 2: TOUCHPAD INPUT v2 & HV-LRA HAPTICS ----------------
    private void buildTouchHapticsPage(LinearLayout parent) {
        LinearLayout cardLra = makeCard(parent, "PM8550B 233Hz HV-LRA 线性马达触觉反馈");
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

        LinearLayout cardForce = makeCard(parent, "Z 轴压力重压层 & 旋腕缩放表冠（IQS9150 实时校准）");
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

        LinearLayout cardPad = makeCard(parent, "Input v2 无分区触控板 & 浮窗");
        TextView cheat = new TextView(this);
        cheat.setText("• 轻触层：全板单指滑动 = 2D 惯性滚动（带飞轮微震） · 轻点 = 左键 · 点一下再按住 = 拖动\n"
                + "• 重压层：单次重压松手 = 右键 · 重压+旋腕 = 缩放表冠 · 快速双次重压 = 回中\n"
                + "• 掌心防误触：右手模式右侧大鱼际死区更宽、左侧全展开");
        cheat.setTextColor(Color.rgb(185, 220, 245));
        cheat.setTextSize(12.2f);
        cheat.setPadding(0, 0, 0, dp(8));
        cardPad.addView(cheat);

        addSwitch(cardPad,
                "接管触摸板并启用自定义手势",
                "关闭后立即释放 EVIOCGRAB 恢复原生触控板",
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

        LinearLayout cardVis = makeCard(parent, "触控板实时手指叠加层");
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
    }

    // ---------------- PAGE 3: CURVED PANELS & 4K SUPERSAMPLING ----------------
    private void buildCurvePage(LinearLayout parent) {
        LinearLayout secCurve = makeCard(parent, "SpaceFlinger 自适应空间曲面屏 & 4K 超采样");
        panelSummaryText = new TextView(this);
        panelSummaryText.setTextColor(Color.rgb(176, 212, 248));
        panelSummaryText.setTextSize(13f);
        panelSummaryText.setPadding(0, 0, 0, dp(10));
        secCurve.addView(panelSummaryText);

        TextView desc = new TextView(this);
        desc.setText("• 支持 0%–150% 视距自适应柱面弯曲（100% 时曲率中心正好落在双眼位置 R == D）\n"
                + "• 精确同步 PanelRenderer 曲面网格与 PanelCollider 射线碰撞，边缘点击零偏移\n"
                + "• 支持按窗口独立覆盖（自动 / 强制平面 / 自定义曲率）与 1.0×–3.0× 4K 超采样热更新\n"
                + "• 已集成至系统控制中心快捷磁贴「曲面与锐度」，随时呼出半透明浮层调节");
        desc.setTextColor(Color.rgb(165, 188, 210));
        desc.setTextSize(12.3f);
        desc.setPadding(0, 0, 0, dp(12));
        secCurve.addView(desc);

        Button openCurveBtn = makeButton("打开曲面与锐度浮层面板（含单窗口覆盖）", Color.rgb(2, 132, 199));
        openCurveBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        addFullButton(secCurve, openCurveBtn);
    }

    // ---------------- PAGE 4: HAND GESTURES & TEMPLE HUD ----------------
    private void buildHandTemplePage(LinearLayout parent) {
        LinearLayout secHand = makeCard(parent, "手势防误触开关（锁定空鼠/触控，不变头控光标）");
        handDisableSwitch = addSwitch(secHand,
                "关闭手势识别（锁定 MOUSE 空鼠模式 + 持续保活）",
                "持续防闲置保活锁定 MOUSE 模式，彻底拦截系统 5~8 秒后自动切回手势，收衣服/看片零误触",
                HandGestureHelper.isHandGesturesDisabled(this),
                (v, checked) -> {
                    if (suppressSwitchEvents) return;
                    applyHandToggle(checked);
                });

        LinearLayout secTemple = makeCard(parent, "镜框按键 · XREAL 原生三选一菜单");
        addSwitch(secTemple,
                "接管镜框按键（小键切 亮度/电致变/音量，+/- 调节）",
                "短按小键轮换菜单，+/- 直接调节选中项；长按小键仍保留原生 Recenter，Home 键不受影响",
                Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_TEMPLE_HUD, c); syncService(); });
        addSlider(secTemple, "电致变循环档位数（支持 5 档无循环双向精细调光）", 2, 5,
                Prefs.getInt(this, Prefs.KEY_DIMMING_LEVELS, 5),
                val -> val + " 档",
                val -> Prefs.putInt(this, Prefs.KEY_DIMMING_LEVELS, val));

        Button previewHudBtn = makeButton("预览镜框三选一菜单 HUD", Color.rgb(2, 119, 189));
        previewHudBtn.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        addFullButton(secTemple, previewHudBtn);
    }

    // ---------------- PAGE 5: POWER, REFRESH RATE & MULTI-AUDIO ----------------
    private void buildPowerDisplayPage(LinearLayout parent) {
        LinearLayout secRoot = makeCard(parent, "真硬件旁路充电（Qualcomm PMIC 直供电）");
        battTelemetryText = new TextView(this);
        battTelemetryText.setText(AuraService.batteryTelemetry);
        battTelemetryText.setTextColor(Color.rgb(165, 214, 167));
        battTelemetryText.setTextSize(12.8f);
        battTelemetryText.setPadding(0, 0, 0, dp(8));
        secRoot.addView(battTelemetryText);

        addSwitch(secRoot,
                "真硬件旁路充电（禁止快充发热）",
                "电量达到上限后硬件切断电池充电，由外部 USB-C 直接给系统供电；低于下限时限流 0.5A 慢充，重启自动保持",
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, c); syncService(); });
        addSlider(secRoot, "旁路供电保护上限（达到即停止充电池）", 50, 95,
                Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80),
                val -> val + "%",
                val -> { Prefs.putInt(this, Prefs.KEY_BYPASS_LIMIT, val); syncService(); });

        LinearLayout secHz = makeCard(parent, "眼镜刷新率模式（KernelSU 60/72/90Hz 解锁）");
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

        LinearLayout secMedia = makeCard(parent, "多视频同时播放（系统级多路音频焦点）");
        addSwitch(secMedia,
                "允许多个视频窗口同时播放 & 混合发声",
                "开启系统原生 Multi Audio Focus（已热生效并持久化重启保留），左右多开 Chrome / YouTube XR 互不暂停",
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true),
                (v, c) -> { Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, c); syncService(); });
    }

    // ---------------- PAGE 6: VIRTUAL MULTI-MONITOR & SYSTEM ----------------
    private void buildDeskSystemPage(LinearLayout parent) {
        LinearLayout secWmHid = makeCard(parent, "有线投屏直控电脑（WiredMirror USB HID · 免装软件）");
        wmHidTelemetryText = new TextView(this);
        wmHidTelemetryText.setText(AuraService.wmHidTelemetry);
        wmHidTelemetryText.setTextColor(Color.rgb(165, 214, 167));
        wmHidTelemetryText.setTextSize(12.3f);
        wmHidTelemetryText.setPadding(0, 0, 0, dp(6));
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
            Intent ci = new Intent(this, AuraService.class);
            ci.setAction(AuraService.ACTION_CAL_WM_HID);
            startForegroundService(ci);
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

        LinearLayout secDesk = makeCard(parent, "公司 Mac 虚拟超宽屏 / 多屏（AuraDesk · 零第三方软件）");
        TextView deskHint = new TextView(this);
        deskHint.setText("在 Mac 端运行自己编译的 AuraDesk.swift（无需安装任何第三方软件/驱动，纯 USB adb forward 硬件 H.264 60fps）：\n"
                + "• 超宽屏 (3440×1440 / 3840×1080)：点开「主屏 :19850」后拖动窗口调宽\n"
                + "• 双屏 / 三屏：再点「副屏 2 / 副屏 3」，各自作为独立空间窗口摆在左右两侧！");
        deskHint.setTextColor(Color.rgb(185, 220, 245));
        deskHint.setTextSize(12.2f);
        deskHint.setPadding(0, 0, 0, dp(10));
        secDesk.addView(deskHint);

        LinearLayout deskRow = new LinearLayout(this);
        deskRow.setOrientation(LinearLayout.HORIZONTAL);
        Button m1 = makeButton("主屏/超宽 :19850", Color.rgb(0, 131, 143));
        m1.setOnClickListener(v -> launchVirtualMonitor(19850, "主屏 / 超宽屏"));
        Button m2 = makeButton("副屏 2 :19851", Color.rgb(40, 53, 147));
        m2.setOnClickListener(v -> launchVirtualMonitor(19851, "虚拟副屏 2"));
        Button m3 = makeButton("副屏 3 :19852", Color.rgb(74, 20, 140));
        m3.setOnClickListener(v -> launchVirtualMonitor(19852, "虚拟副屏 3"));
        addRowButton(deskRow, m1, false);
        addRowButton(deskRow, m2, true);
        addRowButton(deskRow, m3, true);
        secDesk.addView(deskRow);

        LinearLayout secSys = makeCard(parent, "系统权限与开发者选项");
        Button permBtn = makeButton("检查浮窗 / 写入设置权限", Color.rgb(55, 71, 79));
        permBtn.setOnClickListener(v -> checkPermissions());
        addFullButton(secSys, permBtn);

        Button devBtn = makeButton("打开开发者选项", Color.rgb(74, 52, 108));
        devBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "请先在关于设备中开启开发者选项", Toast.LENGTH_SHORT).show();
            }
        });
        addFullButton(secSys, devBtn);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDebugPreview(intent);
    }

    private void handleDebugPreview(Intent intent) {
        if (intent != null && intent.getBooleanExtra("preview_overlays", false)) {
            sendServiceAction(AuraService.ACTION_PREVIEW_HUD);
            sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD);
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
        boolean daemonOk = AuraService.isDaemonConnected;
        boolean handOff = HandGestureHelper.isHandGesturesDisabled(this);
        boolean airOn = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        boolean laserOn = Prefs.getBool(this, Prefs.KEY_LASER_MODE, true);
        boolean walkOn = Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, true);

        syncSwitchQuiet(handDisableSwitch, handOff);
        syncSwitchQuiet(overviewHandSwitch, handOff);
        syncSwitchQuiet(airMouseSwitch, airOn);
        syncSwitchQuiet(overviewAirSwitch, airOn);
        syncSwitchQuiet(walkSleepSwitch, walkOn);
        syncSwitchQuiet(overviewWalkSwitch, walkOn);

        if (sidebarBadgeText != null) {
            String badge = (daemonOk ? "● Root 已连" : "○ 未连接")
                    + (AuraService.isLraHardwareReady ? " · LRA✓" : "");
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

        String txt = (daemonOk ? "● aura_inputd (Root) 已连接" : "○ 等待 aura_inputd 守护进程")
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

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, AuraService.class);
        i.setAction(action);
        startForegroundService(i);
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
        tv.setTextSize(14.5f);
        tv.getPaint().setFakeBoldText(true);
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
