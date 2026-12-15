package com.xreal.aurahacks;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AuraHacks Android XR Native Settings Control Center (v1.3 — Material 3 Expressive Dark Spatial).
 *
 * 6-Page Spatial Information Architecture:
 *  1. quick   (快捷开关)   - Conditional OTA alert banner + 8 two-way synced switches + quick actions
 *  2. refresh (刷新率)     - 60 / 72 / 90 Hz / Auto segmented bar + boot lock + diagnostics drawer
 *  3. dpin    (有线显示)   - Live computer signal strip + EDID switcher & non-clickable 2-col table + USB mouse control
 *  4. curved  (曲面与锐度) - Top-down concave diagram + curvature + sharpness live preview + per-window real App Icons
 *  5. pointer (指针与触控) - 3DoF laser pointer + touchpad & LRA haptics + gestures & temple HUD + wired-mouse cross-link
 *  6. system  (系统与守护) - System update Root guard + bypass charging & audio + 5-row module health + self-update + diagnostics
 */
public class MainActivity extends Activity {

    private static final String STATE_PAGE = "selected_page";

    private static final String PAGE_QUICK = "quick";
    private static final String PAGE_REFRESH = "refresh";
    private static final String PAGE_DPIN = "dpin";
    private static final String PAGE_CURVED = "curved";
    private static final String PAGE_POINTER = "pointer";
    private static final String PAGE_SYSTEM = "system";

    private static final class RailEntry {
        final LinearLayout pill;
        final ImageView icon;
        final TextView label;
        final View otaDot;
        final int iconRes;

        RailEntry(LinearLayout pill, ImageView icon, TextView label, View otaDot, int iconRes) {
            this.pill = pill;
            this.icon = icon;
            this.label = label;
            this.otaDot = otaDot;
            this.iconRes = iconRes;
        }
    }

    private final Map<String, RailEntry> railEntries = new LinkedHashMap<>();
    private final Map<String, ScrollView> pageScrolls = new LinkedHashMap<>();
    private final Map<String, String> pmLabelCache = new HashMap<>();
    private String selectedPage = PAGE_QUICK;
    private int lastNonZeroCurveStrength = 85;
    private long lastCurveLiveMs = 0L;
    private long lastWindowOvMs = 0L;
    private boolean userDraggingCurve = false;

    // Page 1 (Quick Toggles) refs
    private XrWidgets.XrStatusChip quickHeaderChip;
    private LinearLayout quickOtaBanner;
    private TextView quickOtaBannerDesc;
    private XrWidgets.XrSwitch qtHzSwitch;
    private TextView qtHzSub;
    private XrWidgets.XrSwitch qtCurveSwitch;
    private TextView qtCurveSub;
    private XrWidgets.XrSwitch qtAirSwitch;
    private XrWidgets.XrSwitch qtAutoSleepSwitch;
    private XrWidgets.XrSwitch qtHandSwitch;
    private XrWidgets.XrSwitch qtWmHidSwitch;
    private XrWidgets.XrSwitch qtBypassSwitch;
    private TextView qtBypassSub;
    private XrWidgets.XrSwitch qtMultiAudioSwitch;

    // Page 2 (Refresh Rate) refs
    private XrWidgets.XrStatusChip hzHeaderChip;
    private TextView hzLiveVal;
    private TextView hzModeDesc;
    private XrWidgets.XrSegmentedBar hzSegBar;
    private XrWidgets.XrSwitch hzBootLockSwitch;
    private TextView hzDiagText;

    // Page 3 (Wired Display) refs
    private XrWidgets.XrStatusChip wiredHeaderChip;
    private LinearLayout signalIconWell;
    private ImageView signalIconIv;
    private TextView signalTitleTv;
    private TextView signalSubTv;
    private XrWidgets.XrStatusChip signalBadgeChip;
    private XrWidgets.XrSegmentedBar edidSegBar;
    private EdidCompareTableView edidTableView;
    private TextView edidSwitchStatusTv;
    private View wiredMouseAnchor;
    private XrWidgets.XrSwitch dpinWmHidSwitch;
    private LinearLayout wiredMouseSubControls;
    private XrWidgets.XrSegmentedBar wmModeSegBar;

    // Page 4 (Curved Panels & Sharpness) refs
    private XrWidgets.XrStatusChip curveHeaderChip;
    private TextView curveHeroLabel;
    private CurvedDiagramView curvedDiagramView;
    private TextView curveSliderValTv;
    private XrWidgets.XrSlider curveSlider;
    private final TextView[] curvePresetChips = new TextView[4];
    private final int[] curvePresetVals = {0, 50, 100, 135};
    private XrWidgets.XrSegmentedBar curveAspectBar;
    private final float[] curveAspectVals = {PanelState.ASPECT_ULTRAWIDE, PanelState.ASPECT_16_10, PanelState.ASPECT_ALL};
    private TextView ssLiveValTv;
    private SharpnessPreviewView sharpnessPreview;
    private XrWidgets.XrSegmentedBar ssSegBar;
    private LinearLayout windowListContainer;
    private TextView curvedDiagText;

    // Page 5 (Spatial Pointer & Touch) refs
    private XrWidgets.XrStatusChip pointerHeaderChip;
    private XrWidgets.XrSwitch ptrAirSwitch;
    private XrWidgets.XrSwitch ptrAutoSleepSwitch;
    private XrWidgets.XrSwitch ptrHandSwitch;
    private TextView livePressValTv;
    private TextView peakPressValTv;
    private TextView threshPressValTv;
    private PressureBarView pressureBarView;
    private TextView ptrWiredMouseSub;

    // Page 6 (System & OTA Guardian) refs
    private XrWidgets.XrStatusChip sysHeaderChip;
    private XrWidgets.XrStatusChip slotAChip;
    private TextView slotAMetaTv;
    private XrWidgets.XrStatusChip slotBChip;
    private TextView slotBMetaTv;
    private TextView otaPrepMsgTv;
    private TextView btnOtaPrepare;
    private TextView btnOtaReboot;
    private XrWidgets.XrStatusChip bypassLiveChip;
    private XrWidgets.XrSwitch sysBypassSwitch;
    private XrWidgets.XrSwitch sysMultiAudioSwitch;
    private LinearLayout sysPartialNotice;
    private TextView sysPartialNoticeTv;
    private XrWidgets.XrStatusChip modHzChip;
    private TextView modHzSubTv;
    private XrWidgets.XrStatusChip modDpinChip;
    private TextView modDpinSubTv;
    private XrWidgets.XrStatusChip modCurvedChip;
    private TextView modCurvedSubTv;
    private XrWidgets.XrStatusChip modInputChip;
    private TextView modInputSubTv;
    private XrWidgets.XrStatusChip modCoreChip;
    private TextView modCoreSubTv;
    private TextView selfUpdateTitleTv;
    private TextView selfUpdateSubTv;
    private TextView selfUpdateProgTv;
    private TextView btnCheckUpdate;
    private TextView btnInstallUpdate;
    private TextView btnPostUpdateReboot;
    private XrWidgets.XrExpandableSection diagExpandable;
    private XrWidgets.XrStatusChip permDaemonChip;
    private XrWidgets.XrStatusChip permOverlayChip;
    private XrWidgets.XrStatusChip permA11yChip;
    private XrWidgets.XrStatusChip permWriteChip;
    private TextView sysDiagMonoTv;

    private final Runnable panelListener = this::refreshPanelUi;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        runOneTimeMigrations();

        int savedCurve = Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);
        if (savedCurve > 0) lastNonZeroCurveStrength = savedCurve;

        if (savedInstanceState != null) {
            selectedPage = canonicalPageId(savedInstanceState.getString(STATE_PAGE));
        }

        // Root two-pane spatial layout
        LinearLayout splitRoot = new LinearLayout(this);
        splitRoot.setOrientation(LinearLayout.HORIZONTAL);
        splitRoot.setBackgroundColor(XrTheme.SURFACE);

        // ---------------- LEFT NAVIGATION RAIL (256dp, CLEAN BRAND, SCROLL-SAFE) ----------------
        LinearLayout navRail = new LinearLayout(this);
        navRail.setOrientation(LinearLayout.VERTICAL);
        navRail.setBackgroundColor(XrTheme.SURFACE_LOW);
        navRail.setPadding(dp(14), dp(22), dp(14), dp(18));

        // Clean Brand Header: Monochrome emblem + AuraHacks ONLY (zero telemetry below!)
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(dp(12), dp(2), dp(12), dp(18));

        LinearLayout logoBox = new LinearLayout(this);
        logoBox.setGravity(Gravity.CENTER);
        logoBox.setBackground(XrTheme.roundedBg(this, 0x1AA8C7FA, 0x2EA8C7FA, 10, 1f));
        ImageView logoIv = new ImageView(this);
        logoIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_brand, XrTheme.PRIMARY, 20));
        logoBox.addView(logoIv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(dp(32), dp(32));
        lblp.rightMargin = dp(12);
        brandRow.addView(logoBox, lblp);

        TextView brandTv = new TextView(this);
        brandTv.setText("AuraHacks");
        brandTv.setTextColor(XrTheme.ON_SURFACE);
        brandTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        brandTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        brandRow.addView(brandTv);
        navRail.addView(brandRow);

        // Scrollable nav destinations so all 6 items stay 100% reachable at any height
        ScrollView navScroll = new ScrollView(this);
        navScroll.setVerticalScrollBarEnabled(false);
        LinearLayout navList = new LinearLayout(this);
        navList.setOrientation(LinearLayout.VERTICAL);
        navScroll.addView(navList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        navRail.addView(navScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Quiet Footer
        TextView footerTv = new TextView(this);
        footerTv.setText("XREAL Aura");
        footerTv.setTextColor(XrTheme.ON_SURFACE_MUTED);
        footerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        footerTv.setPadding(dp(14), dp(12), dp(14), dp(2));
        navRail.addView(footerTv);

        splitRoot.addView(navRail, new LinearLayout.LayoutParams(
                dp(256), ViewGroup.LayoutParams.MATCH_PARENT));

        View railRightBorder = new View(this);
        railRightBorder.setBackgroundColor(0x0FFFFFFF);
        splitRoot.addView(railRightBorder, new LinearLayout.LayoutParams(
                Math.max(1, dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- RIGHT DETAIL CONTENT CONTAINER ----------------
        FrameLayout detailContainer = new FrameLayout(this);
        detailContainer.setBackgroundColor(XrTheme.SURFACE);
        splitRoot.addView(detailContainer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        registerPage(navList, detailContainer, PAGE_QUICK, R.drawable.ic_xr_tune, "快捷开关", false, buildQuickPage());
        addRailDivider(navList);
        registerPage(navList, detailContainer, PAGE_REFRESH, R.drawable.ic_xr_speed, "刷新率", false, buildRefreshPage());
        registerPage(navList, detailContainer, PAGE_DPIN, R.drawable.ic_xr_monitor, "有线显示", false, buildWiredDisplayPage());
        registerPage(navList, detailContainer, PAGE_CURVED, R.drawable.ic_xr_curved, "曲面与锐度", false, buildCurvedPage());
        registerPage(navList, detailContainer, PAGE_POINTER, R.drawable.ic_xr_pointer, "指针与触控", false, buildPointerPage());
        addRailDivider(navList);
        registerPage(navList, detailContainer, PAGE_SYSTEM, R.drawable.ic_xr_shield, "系统与守护", true, buildSystemPage());

        setContentView(splitRoot);
        selectPage(selectedPage, null);

        Intent svc = new Intent(this, AuraService.class);
        svc.setAction(AuraService.ACTION_START);
        try {
            startForegroundService(svc);
        } catch (Throwable ignored) {}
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
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, true);
        }
        if (!Prefs.getBool(this, "migrated_v4_1_clap_restore", false)) {
            Prefs.putBool(this, "migrated_v4_1_clap_restore", true);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, true);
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

    private static String canonicalPageId(String raw) {
        if (raw == null || raw.isEmpty()) return PAGE_QUICK;
        switch (raw) {
            case PAGE_QUICK:
            case "overview":
                return PAGE_QUICK;
            case PAGE_REFRESH:
            case "refresh_hz":
                return PAGE_REFRESH;
            case PAGE_DPIN:
            case "dpin_4k":
            case "wired_hid":
                return PAGE_DPIN;
            case PAGE_CURVED:
            case "curved_panel":
                return PAGE_CURVED;
            case PAGE_POINTER:
            case "air_laser":
            case "touch_haptics":
            case "gestures":
            case "temple":
                return PAGE_POINTER;
            case PAGE_SYSTEM:
            case "ota_guard":
            case "root_guide":
            case "bypass":
            case "multi_video":
                return PAGE_SYSTEM;
            default:
                return PAGE_QUICK;
        }
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String target = intent.getStringExtra("page");
        if (target != null && !target.isEmpty()) {
            selectPage(canonicalPageId(target), null);
        }
        if (intent.getBooleanExtra("preview_overlays", false)) {
            sendServiceAction(AuraService.ACTION_PREVIEW_HUD);
            sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD);
        }
    }

    // =========================================================================
    // PAGE 1: QUICK TOGGLES (快捷开关)
    // =========================================================================

    private LinearLayout buildQuickPage() {
        LinearLayout page = makePageCanvas();
        quickHeaderChip = addPageHeader(page, "快捷开关", "高频功能一键开关与快捷操作");

        // Conditional Pending System Update Inline Banner (visible when otaStaged && !prepared)
        quickOtaBanner = new LinearLayout(this);
        quickOtaBanner.setOrientation(LinearLayout.HORIZONTAL);
        quickOtaBanner.setGravity(Gravity.CENTER_VERTICAL);
        quickOtaBanner.setBackground(XrTheme.roundedBg(this, XrTheme.WARN_BG, XrTheme.WARN_BORDER, XrTheme.R_CARD, 1f));
        quickOtaBanner.setPadding(dp(20), dp(16), dp(20), dp(16));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(18);
        quickOtaBanner.setVisibility(View.GONE);

        ImageView warnIv = new ImageView(this);
        warnIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_warning, XrTheme.WARN_FG, 24));
        LinearLayout.LayoutParams wilp = new LinearLayout.LayoutParams(dp(24), dp(24));
        wilp.rightMargin = dp(16);
        quickOtaBanner.addView(warnIv, wilp);

        LinearLayout warnTextCol = new LinearLayout(this);
        warnTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView wt1 = new TextView(this);
        wt1.setText("系统更新已准备就绪");
        wt1.setTextColor(XrTheme.WARN_FG);
        wt1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        wt1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        warnTextCol.addView(wt1);

        quickOtaBannerDesc = new TextView(this);
        quickOtaBannerDesc.setText("重启安装前请先保留 Root 权限，避免增强功能失效。");
        quickOtaBannerDesc.setTextColor(XrTheme.WARN_DESC);
        quickOtaBannerDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        quickOtaBannerDesc.setPadding(0, dp(2), 0, 0);
        warnTextCol.addView(quickOtaBannerDesc);
        LinearLayout.LayoutParams wtlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wtlp.rightMargin = dp(16);
        quickOtaBanner.addView(warnTextCol, wtlp);

        TextView btnJumpOta = XrWidgets.makeButton(this, "前往保留 Root", 0, XrWidgets.BTN_WARN_TONAL, false);
        btnJumpOta.setHeight(dp(44));
        btnJumpOta.setOnClickListener(v -> selectPage(PAGE_SYSTEM, null));
        quickOtaBanner.addView(btnJumpOta);
        page.addView(quickOtaBanner, blp);

        // High-Frequency Synced Quick Toggles Card (8 real switches)
        page.addView(XrWidgets.makeSectionHeader(this, "高频开关", null));
        LinearLayout card = XrWidgets.makePrefCard(this);

        // 1. 90 Hz High Refresh Rate
        XrWidgets.ToggleRowHolder hzRow = XrWidgets.addToggleRow(this, card, false,
                R.drawable.ic_xr_speed, "90 Hz 高刷输出", "当前 90 Hz · 画面更顺滑",
                "90".equals(Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto")), null,
                (sw, checked) -> applyRefreshMode(checked ? "90" : "auto", true));
        qtHzSwitch = hzRow.sw;
        qtHzSub = hzRow.subTv;

        // 2. Curved Screen + inline Overlay pill
        TextView btnInlineOverlay = XrWidgets.makeButton(this, "浮层", 0, XrWidgets.BTN_SECONDARY, true);
        btnInlineOverlay.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        XrWidgets.ToggleRowHolder curveRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_curved, "空间曲面屏", "当前 85% · 眼心等距",
                Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85) > 0, btnInlineOverlay,
                (sw, checked) -> {
                    int next = checked ? Math.max(25, lastNonZeroCurveStrength) : 0;
                    applyGlobalCurvature(next, true);
                    Toast.makeText(this, next > 0 ? ("空间曲面屏已开启 (" + next + "%)") : "空间曲面屏已切换为纯平面",
                            Toast.LENGTH_SHORT).show();
                });
        qtCurveSwitch = curveRow.sw;
        qtCurveSub = curveRow.subTv;

        // 3. 3DoF Laser Pointer
        qtAirSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_pointer, "3DoF 激光指针", "手腕自然指向，触控板整板直滑翻页",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        // 4. Auto-Sleep
        qtAutoSleepSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_glasses, "平放与静置自动休眠", "放下自动关闭激光并交还原生手势，拿起即醒",
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        // 5. Hand-Gesture Lock
        qtHandSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_hand, "防手势误触", "关闭原生手势识别，保持指针稳定响应",
                HandGestureHelper.isHandGesturesDisabled(this), null,
                (sw, checked) -> applyHandToggle(checked)).sw;

        // 6. Wired Display Mouse Forwarding
        qtWmHidSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_usb, "有线投屏直控电脑", "同一根 USB-C 线直接控制 Mac / Windows 鼠标",
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        // 7. Hardware Bypass Charging
        XrWidgets.ToggleRowHolder bypassRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_bolt, "硬件旁路充电", "达到 80% 上限停止给电池充电，降低发热",
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, checked);
                    syncService();
                    refreshAllStatus();
                });
        qtBypassSwitch = bypassRow.sw;
        qtBypassSub = bypassRow.subTv;

        // 8. Multi-Video Simultaneous Audio
        qtMultiAudioSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_audio, "多视频同时播放", "允许多个视频窗口与有线投屏同时发声",
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        page.addView(card);

        // Quick Actions Row
        page.addView(XrWidgets.makeSectionHeader(this, "快捷操作", null));
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnOpenOverlay = XrWidgets.makeButton(this, "打开曲面与锐度浮层",
                R.drawable.ic_xr_layers, XrWidgets.BTN_TONAL, false);
        btnOpenOverlay.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        addSpacedView(actionRow, btnOpenOverlay, 12);

        TextView btnRelockScreen = XrWidgets.makeButton(this, "重新锁定投屏屏幕",
                R.drawable.ic_xr_monitor, XrWidgets.BTN_SECONDARY, false);
        btnRelockScreen.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_CAL_WM_HID);
            Toast.makeText(this, "正在自动识别并锁定当前投屏区域…", Toast.LENGTH_SHORT).show();
        });
        addSpacedView(actionRow, btnRelockScreen, 12);

        TextView btnPreviewTemple = XrWidgets.makeButton(this, "预览镜框菜单",
                R.drawable.ic_xr_glasses, XrWidgets.BTN_SECONDARY, false);
        btnPreviewTemple.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        actionRow.addView(btnPreviewTemple);

        page.addView(actionRow);
        return page;
    }

    // =========================================================================
    // PAGE 2: REFRESH RATE (刷新率)
    // =========================================================================

    private LinearLayout buildRefreshPage() {
        LinearLayout page = makePageCanvas();
        hzHeaderChip = addPageHeader(page, "刷新率", "切换眼镜显示帧率，缓解低频闪烁");

        page.addView(XrWidgets.makeSectionHeader(this, "目标显示频率", null));
        LinearLayout card1 = XrWidgets.makePrefCard(this);
        LinearLayout block1 = XrWidgets.makePrefBlock(this);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout txtCol = new LinearLayout(this);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = makeRowTitle("显示刷新率");
        txtCol.addView(t1);
        hzModeDesc = makeRowSubtitle("根据当前应用画面自动在 60 / 72 / 90 Hz 间切换");
        txtCol.addView(hzModeDesc);
        hdr.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        hzLiveVal = new TextView(this);
        hzLiveVal.setTextColor(XrTheme.PRIMARY);
        hzLiveVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        hzLiveVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hdr.addView(hzLiveVal);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(14);
        block1.addView(hdr, hlp);

        hzSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"自动", "60 Hz", "72 Hz", "90 Hz"},
                UiLabels.hzModeIndex(Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto")), false);
        hzSegBar.setOnSegmentSelectedListener((idx, label) -> applyRefreshMode(UiLabels.hzModeFromIndex(idx), true));
        block1.addView(hzSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card1.addView(block1);
        page.addView(card1);

        page.addView(XrWidgets.makeSectionHeader(this, "偏好与详情", null));
        LinearLayout card2 = XrWidgets.makePrefCard(this);
        hzBootLockSwitch = XrWidgets.addToggleRow(this, card2, false, 0,
                "重启后保持当前刷新率", "开机自动恢复所选帧率，无需重复设置",
                Prefs.getBool(this, Prefs.KEY_HZ_BOOT_LOCK, true), null,
                (sw, checked) -> Prefs.putBool(this, Prefs.KEY_HZ_BOOT_LOCK, checked)).sw;

        XrWidgets.addInsetDivider(this, card2);
        XrWidgets.XrExpandableSection hzDiag = new XrWidgets.XrExpandableSection(
                this, "诊断详情", "模块校验状态与终端指令", false);
        hzDiagText = XrWidgets.makeMonoDiagText(this, "模块：aura-refresh-rate\n终端指令：xr-hz auto | 60 | 72 | 90");
        hzDiag.getBody().addView(hzDiagText);
        card2.addView(hzDiag);
        page.addView(card2);

        return page;
    }

    // =========================================================================
    // PAGE 3: WIRED DISPLAY (有线显示 — LIVE SIGNAL + 2-COL EDID TABLE + USB MOUSE)
    // =========================================================================

    private LinearLayout buildWiredDisplayPage() {
        LinearLayout page = makePageCanvas();
        wiredHeaderChip = addPageHeader(page, "有线显示", "管理 USB-C 有线显示 EDID 规格与直控电脑鼠标");

        // Top Live Host Output Signal Card
        LinearLayout sigCard = XrWidgets.makePrefCard(this);
        LinearLayout sigInner = new LinearLayout(this);
        sigInner.setOrientation(LinearLayout.HORIZONTAL);
        sigInner.setGravity(Gravity.CENTER_VERTICAL);
        sigInner.setPadding(dp(22), dp(18), dp(22), dp(18));

        signalIconWell = new LinearLayout(this);
        signalIconWell.setGravity(Gravity.CENTER);
        signalIconIv = new ImageView(this);
        signalIconWell.addView(signalIconIv, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(dp(44), dp(44));
        swlp.rightMargin = dp(16);
        sigInner.addView(signalIconWell, swlp);

        LinearLayout sigTextCol = new LinearLayout(this);
        sigTextCol.setOrientation(LinearLayout.VERTICAL);
        signalTitleTv = new TextView(this);
        signalTitleTv.setTextColor(XrTheme.ON_SURFACE);
        signalTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        signalTitleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sigTextCol.addView(signalTitleTv);

        signalSubTv = makeRowSubtitle("使用支持视频传输的 USB-C 线连接 Mac 或 Windows 后自动识别");
        signalSubTv.setSingleLine(false);
        sigTextCol.addView(signalSubTv);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.rightMargin = dp(12);
        sigInner.addView(sigTextCol, stlp);

        signalBadgeChip = new XrWidgets.XrStatusChip(this);
        sigInner.addView(signalBadgeChip);
        sigCard.addView(sigInner);
        page.addView(sigCard);

        // Card 1: EDID Switcher + Non-Clickable 2-Column Comparison Table
        page.addView(XrWidgets.makeSectionHeader(this, "EDID 规格与能力对比", null));
        LinearLayout edidCard = XrWidgets.makePrefCard(this);
        LinearLayout edidBlock = XrWidgets.makePrefBlock(this);

        edidSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"原生 EDID", "增强 EDID（推荐）"}, 1, false);
        edidSegBar.setOnSegmentSelectedListener((idx, label) -> {
            boolean wantEnhanced = (idx == 1);
            if (wantEnhanced == AuraService.dpinEdidEnhanced) return;
            if (AuraService.dpinSwitchBusy) {
                Toast.makeText(this, "正在切换 EDID 规格，请稍候…", Toast.LENGTH_SHORT).show();
                return;
            }
            String[][] kv = {
                    {"目标规格", wantEnhanced ? "增强 EDID（4K / 超宽 / 90Hz）" : "原生 EDID（仅 1080p 60Hz）"},
                    {"可用模式", wantEnhanced ? "6 组高刷 / 超宽 / 4K 模式" : "1 组原生 1080p 模式"},
                    {"HDCP 保护", "完整保留"}
            };
            XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_monitor,
                    wantEnhanced ? "切换为增强 EDID？" : "恢复为原生 EDID？",
                    "切换 EDID 规格需要写入桥接芯片配置。操作前请先拔掉连接电脑的 USB-C 线，并保持眼镜连接，过程约 3 秒且不会影响 HDCP。",
                    kv, "确认切换", () -> {
                        Intent i = new Intent(this, AuraService.class);
                        i.setAction(AuraService.ACTION_DPIN_EDID_SWITCH);
                        i.putExtra(AuraService.EXTRA_EDID_MODE, wantEnhanced ? "enhanced" : "stock");
                        startForegroundService(i);
                    });
        });
        edidBlock.addView(edidSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        edidTableView = new EdidCompareTableView(this);
        LinearLayout.LayoutParams tblLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblLp.topMargin = dp(16);
        edidBlock.addView(edidTableView, tblLp);

        TextView helperCaption = new TextView(this);
        helperCaption.setText("实际输出分辨率请在 Mac / Windows 的「显示器设置」中切换。");
        helperCaption.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        helperCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        helperCaption.setPadding(0, dp(12), 0, 0);
        edidBlock.addView(helperCaption);

        edidSwitchStatusTv = new TextView(this);
        edidSwitchStatusTv.setTextColor(XrTheme.PRIMARY);
        edidSwitchStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        edidSwitchStatusTv.setPadding(0, dp(8), 0, 0);
        edidSwitchStatusTv.setVisibility(View.GONE);
        edidBlock.addView(edidSwitchStatusTv);

        edidCard.addView(edidBlock);
        page.addView(edidCard);

        // Card 2: Wired Screen Direct Mouse Forwarding
        LinearLayout wmSecHdr = XrWidgets.makeSectionHeader(this, "有线投屏直控电脑", null);
        wiredMouseAnchor = wmSecHdr;
        page.addView(wmSecHdr);

        LinearLayout wmCard = XrWidgets.makePrefCard(this);
        dpinWmHidSwitch = XrWidgets.addToggleRow(this, wmCard, false, R.drawable.ic_xr_usb,
                "用眼镜直接控制电脑鼠标",
                "隔空捏合或使用控杆操作电脑，移出投屏窗口自动恢复眼镜控制 · 无需在电脑安装软件",
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        wiredMouseSubControls = new LinearLayout(this);
        wiredMouseSubControls.setOrientation(LinearLayout.VERTICAL);
        XrWidgets.addInsetDivider(this, wiredMouseSubControls);

        LinearLayout modeBlock = XrWidgets.makePrefBlock(this);
        modeBlock.addView(makeRowTitle("映射方式"));
        TextView modeSub = makeRowSubtitle("绝对定位适合直接指向点击，相对鼠标适合触控板精细移动");
        LinearLayout.LayoutParams mslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mslp.bottomMargin = dp(12);
        modeBlock.addView(modeSub, mslp);

        wmModeSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"绝对定位（推荐）", "相对鼠标"},
                Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0), false);
        wmModeSegBar.setOnSegmentSelectedListener((idx, label) -> {
            Prefs.putInt(this, Prefs.KEY_WM_HID_MODE, idx);
            wmModeSegBar.setSelectedIndex(idx);
            syncService();
            refreshAllStatus();
        });
        modeBlock.addView(wmModeSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wiredMouseSubControls.addView(modeBlock);

        XrWidgets.addInsetDivider(this, wiredMouseSubControls);
        LinearLayout calRow = new LinearLayout(this);
        calRow.setOrientation(LinearLayout.HORIZONTAL);
        calRow.setGravity(Gravity.CENTER_VERTICAL);
        calRow.setMinimumHeight(dp(66));
        calRow.setPadding(dp(22), dp(13), dp(22), dp(13));
        LinearLayout calText = new LinearLayout(this);
        calText.setOrientation(LinearLayout.VERTICAL);
        calText.addView(makeRowTitle("自动校准投屏区域"));
        calText.addView(makeRowSubtitle("多屏电脑自动识别当前投屏区域，约 1 秒"));
        calRow.addView(calText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCal = XrWidgets.makeButton(this, "重新锁定当前屏幕", 0, XrWidgets.BTN_TONAL, true);
        btnCal.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_CAL_WM_HID);
            Toast.makeText(this, "正在自动识别并锁定当前投屏区域（约 1 秒）…", Toast.LENGTH_SHORT).show();
        });
        calRow.addView(btnCal);
        wiredMouseSubControls.addView(calRow);
        wmCard.addView(wiredMouseSubControls);
        page.addView(wmCard);

        // Collapsed Cable & Technical Details Drawer
        page.addView(XrWidgets.makeSectionHeader(this, "线材与技术详情", null));
        LinearLayout techCard = XrWidgets.makePrefCard(this);
        XrWidgets.XrExpandableSection techExp = new XrWidgets.XrExpandableSection(
                this, "线材要求与技术详情", "全功能视频线规格、HDCP 保护与命令行维护", false);
        techExp.getBody().addView(XrWidgets.makeMonoDiagText(this,
                "独立模块：aura-dpin-ultrawide · Preset C v2.0.1 · LT7911UXC (4-Lane HBR2)\n"
                        + "原厂 HDCP 密钥区完整保留；直控鼠标由 aura-spatial-mouse 子系统 (/dev/hidg0) 协同提供。\n"
                        + "1. 线材要求：使用支持 DP Alt Mode (USB 3.2 Gen2 / USB4 / TB4) + 5A 供电的编织线。\n"
                        + "2. 切换 EDID 命令行（拔掉电脑线执行）：dpin-edid flash-uw / dpin-edid restore-stock\n"
                        + "3. Mac 快捷切分辨率：./tools/aura-display 16:10 | 21:9-90 | 4k-hidpi | 32:9"));
        techCard.addView(techExp);
        page.addView(techCard);

        return page;
    }

    // =========================================================================
    // PAGE 4: CURVED PANELS & SHARPNESS (曲面与锐度)
    // =========================================================================

    private LinearLayout buildCurvedPage() {
        LinearLayout page = makePageCanvas();
        curveHeaderChip = addPageHeader(page, "曲面与锐度", "为空间窗口提供环绕曲面与高清晰度文字渲染");

        // Card 1: Global Curvature + Corrected Top-Down Diagram
        page.addView(XrWidgets.makeSectionHeader(this, "全局曲面", null));
        LinearLayout card1 = XrWidgets.makePrefCard(this);
        LinearLayout block1 = XrWidgets.makePrefBlock(this);

        LinearLayout visualWell = new LinearLayout(this);
        visualWell.setOrientation(LinearLayout.HORIZONTAL);
        visualWell.setGravity(Gravity.CENTER_VERTICAL);
        visualWell.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        visualWell.setPadding(dp(20), dp(14), dp(18), dp(14));

        LinearLayout visInfo = new LinearLayout(this);
        visInfo.setOrientation(LinearLayout.VERTICAL);
        curveHeroLabel = new TextView(this);
        curveHeroLabel.setTextColor(XrTheme.ON_SURFACE);
        curveHeroLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        curveHeroLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        visInfo.addView(curveHeroLabel);

        TextView visDesc = makeRowSubtitle("俯视示意：窗口在前方围绕视角自然弯曲，头部移动无卡顿");
        visDesc.setSingleLine(false);
        visInfo.addView(visDesc);
        LinearLayout.LayoutParams vilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vilp.rightMargin = dp(16);
        visualWell.addView(visInfo, vilp);

        LinearLayout diagFrame = new LinearLayout(this);
        diagFrame.setBackground(XrTheme.roundedBg(this, 0xB8111318, XrTheme.OUTLINE_VARIANT, 14, 1f));
        diagFrame.setPadding(dp(10), dp(6), dp(10), dp(4));
        curvedDiagramView = new CurvedDiagramView(this);
        diagFrame.addView(curvedDiagramView);
        visualWell.addView(diagFrame);

        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.bottomMargin = dp(16);
        block1.addView(visualWell, vlp);

        LinearLayout slHead = new LinearLayout(this);
        slHead.setOrientation(LinearLayout.HORIZONTAL);
        slHead.addView(makeRowTitle("弯曲强度"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        curveSliderValTv = new TextView(this);
        curveSliderValTv.setTextColor(XrTheme.PRIMARY);
        curveSliderValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        curveSliderValTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        slHead.addView(curveSliderValTv);
        block1.addView(slHead);

        curveSlider = new XrWidgets.XrSlider(this);
        int initStr = Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);
        curveSlider.configure(0, 150, 1, initStr, 0, 50, 100, 135);
        curveSlider.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
            @Override
            public void onValueChanged(XrWidgets.XrSlider slider, int value, boolean fromUser) {
                if (fromUser) userDraggingCurve = true;
                updateCurvatureControls(value);
                if (fromUser) applyGlobalCurvature(value, false);
            }

            @Override
            public void onTrackingStopped(XrWidgets.XrSlider slider, int value) {
                userDraggingCurve = false;
                applyGlobalCurvature(value, true);
            }
        });
        block1.addView(curveSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] presetLabels = {"纯平面 0%", "柔和 50%", "等距 100%", "沉浸 135%"};
        for (int i = 0; i < 4; i++) {
            final int pv = curvePresetVals[i];
            TextView chip = XrWidgets.makeChoiceChip(this, presetLabels[i]);
            chip.setOnClickListener(v -> {
                curveSlider.setValueQuiet(pv);
                applyGlobalCurvature(pv, true);
            });
            curvePresetChips[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            if (i < 3) clp.rightMargin = dp(8);
            presetRow.addView(chip, clp);
        }
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.topMargin = dp(6);
        block1.addView(presetRow, prlp);
        card1.addView(block1);

        XrWidgets.addInsetDivider(this, card1);
        LinearLayout aspBlock = XrWidgets.makePrefBlock(this);
        aspBlock.addView(makeRowTitle("适用窗口"));
        TextView aspSub = makeRowSubtitle("按窗口比例自动启用曲面弯曲与曲面缩放边框");
        LinearLayout.LayoutParams aslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aslp.bottomMargin = dp(12);
        aspBlock.addView(aspSub, aslp);

        curveAspectBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"仅超宽屏", "含 16:10", "全部窗口"},
                PanelState.aspectBucket(Prefs.getFloat(this, Prefs.KEY_CURVE_MIN_ASPECT, PanelState.ASPECT_16_10)), false);
        curveAspectBar.setOnSegmentSelectedListener((idx, label) -> {
            float asp = curveAspectVals[idx];
            Prefs.putFloat(this, Prefs.KEY_CURVE_MIN_ASPECT, asp);
            curveAspectBar.setSelectedIndex(idx);
            AuraService.sendPanelGlobal(this,
                    Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85),
                    asp,
                    Prefs.getFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, 2.0f));
        });
        aspBlock.addView(curveAspectBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card1.addView(aspBlock);
        page.addView(card1);

        // Card 2: Window Text Sharpness (Live Specimen + Honest Impact)
        page.addView(XrWidgets.makeSectionHeader(this, "窗口文字锐度", null));
        LinearLayout card2 = XrWidgets.makePrefCard(this);
        LinearLayout ssBlock = XrWidgets.makePrefBlock(this);

        LinearLayout ssHdr = new LinearLayout(this);
        ssHdr.setOrientation(LinearLayout.HORIZONTAL);
        ssHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout ssTitleCol = new LinearLayout(this);
        ssTitleCol.setOrientation(LinearLayout.VERTICAL);
        ssTitleCol.addView(makeRowTitle("窗口文字锐度"));
        TextView ssSub = makeRowSubtitle("凑近看桌面与代码小字时减少模糊；倍率越高文字越清晰，功耗与发热会略有增加");
        ssSub.setSingleLine(false);
        ssTitleCol.addView(ssSub);
        ssHdr.addView(ssTitleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ssLiveValTv = new TextView(this);
        ssLiveValTv.setTextColor(XrTheme.PRIMARY);
        ssLiveValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        ssLiveValTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.leftMargin = dp(12);
        ssHdr.addView(ssLiveValTv, svlp);
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.bottomMargin = dp(14);
        ssBlock.addView(ssHdr, shlp);

        sharpnessPreview = new SharpnessPreviewView(this);
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        splp.bottomMargin = dp(14);
        ssBlock.addView(sharpnessPreview, splp);

        float initSs = Prefs.getFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, 2.0f);
        ssSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"1.0× 省电", "1.5× 均衡", "2.0× 推荐", "3.0× 极致"},
                UiLabels.sharpnessBucket(initSs), false);
        ssSegBar.setOnSegmentSelectedListener((idx, label) -> {
            float ss = UiLabels.sharpnessFromBucket(idx);
            Prefs.putFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, ss);
            ssSegBar.setSelectedIndex(idx);
            updateSharpnessVisuals(ss);
            AuraService.sendPanelGlobal(this,
                    Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85),
                    Prefs.getFloat(this, Prefs.KEY_CURVE_MIN_ASPECT, PanelState.ASPECT_16_10),
                    ss);
            Toast.makeText(this, String.format(Locale.US, "窗口文字锐度已调整为 %.1f×", ss), Toast.LENGTH_SHORT).show();
        });
        ssBlock.addView(ssSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card2.addView(ssBlock);

        XrWidgets.addInsetDivider(this, card2);
        LinearLayout ovRow = new LinearLayout(this);
        ovRow.setOrientation(LinearLayout.HORIZONTAL);
        ovRow.setGravity(Gravity.CENTER_VERTICAL);
        ovRow.setMinimumHeight(dp(66));
        ovRow.setPadding(dp(22), dp(13), dp(22), dp(13));
        LinearLayout ovTxt = new LinearLayout(this);
        ovTxt.setOrientation(LinearLayout.VERTICAL);
        ovTxt.addView(makeRowTitle("空间浮层控制条"));
        ovTxt.addView(makeRowSubtitle("随时在任意应用上方热调节曲面与文字锐度"));
        ovRow.addView(ovTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnOv = XrWidgets.makeButton(this, "打开浮层", 0, XrWidgets.BTN_TONAL, true);
        btnOv.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        ovRow.addView(btnOv);
        card2.addView(ovRow);
        page.addView(card2);

        // Card 3: Per-Window Independent Settings (Real 40dp Native App Icons, Zero Task #)
        TextView btnRefWin = XrWidgets.makeButton(this, "刷新窗口", R.drawable.ic_xr_refresh, XrWidgets.BTN_SECONDARY, true);
        btnRefWin.setOnClickListener(v -> AuraService.requestPanelState(this));
        page.addView(XrWidgets.makeSectionHeader(this, "单窗口独立设置", btnRefWin));

        LinearLayout card3 = XrWidgets.makePrefCard(this);
        windowListContainer = new LinearLayout(this);
        windowListContainer.setOrientation(LinearLayout.VERTICAL);
        card3.addView(windowListContainer);

        XrWidgets.addInsetDivider(this, card3);
        XrWidgets.XrExpandableSection curvedDiag = new XrWidgets.XrExpandableSection(
                this, "诊断详情", "模块版本、渲染校验与故障隔离信息", false);
        curvedDiagText = XrWidgets.makeMonoDiagText(this,
                "独立模块：aura-curved-panels · SpaceFlinger v4\n"
                        + "应用图标由系统 PackageManager.getApplicationIcon() 实时加载；离屏超采样上限 4096 × 4096。");
        curvedDiag.getBody().addView(curvedDiagText);
        card3.addView(curvedDiag);
        page.addView(card3);

        updateCurvatureControls(initStr);
        updateSharpnessVisuals(initSs);
        return page;
    }

    // =========================================================================
    // PAGE 5: SPATIAL POINTER & TOUCH (指针与触控)
    // =========================================================================

    private LinearLayout buildPointerPage() {
        LinearLayout page = makePageCanvas();
        pointerHeaderChip = addPageHeader(page, "指针与触控", "激光指向、触控板手势、震动反馈与镜框按键");

        // Card 1: Laser Pointer
        page.addView(XrWidgets.makeSectionHeader(this, "激光指针", null));
        LinearLayout cardLaser = XrWidgets.makePrefCard(this);
        ptrAirSwitch = XrWidgets.addToggleRow(this, cardLaser, false, 0,
                "3DoF 激光指针", "手腕自然指向，触控板整板直滑翻页",
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        XrWidgets.addToggleRow(this, cardLaser, true, 0,
                "近端渐隐光束", "靠近屏幕自动淡出，不遮挡画面文字",
                Prefs.getBool(this, Prefs.KEY_LASER_BEAM, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_LASER_BEAM, c); syncService(); });

        XrWidgets.addToggleRow(this, cardLaser, true, 0,
                "视野边界自动校准", "划至视野边缘自动吸收偏移，无需手动回中",
                Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, c); syncService(); });

        addSliderBlock(cardLaser, true, "指向灵敏度", 40, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f) * 100f),
                new int[]{100, 150, 200}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_AIR_SENS, v / 100f); syncService(); });

        ptrAutoSleepSwitch = XrWidgets.addToggleRow(this, cardLaser, true, 0,
                "平放与静置自动休眠", "静置后自动关闭激光并交还原生手势，拿起即醒",
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, c); syncService(); refreshAllStatus(); }).sw;

        XrWidgets.addInsetDivider(this, cardLaser);
        XrWidgets.XrExpandableSection advLaser = new XrWidgets.XrExpandableSection(
                this, "高级指向设置", "视野边界比例、兜内防误触、离手冻结与轴向反转", false);
        LinearLayout alBody = advLaser.getBody();
        addSliderBlock(alBody, false, "视野边界范围", 60, 105, 1,
                Prefs.getInt(this, Prefs.KEY_SF_FOV_SCALE, 88), new int[]{80, 88, 100}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, v); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                "竖持与兜内防误触", "手柄垂直垂挂时自动锁定触控板",
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                "离手冻结指针", "仅手指轻触触控板时移动指针",
                Prefs.getBool(this, Prefs.KEY_TOUCH_CLUTCH, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_TOUCH_CLUTCH, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                "反转水平方向", null,
                Prefs.getBool(this, Prefs.KEY_INVERT_X, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_X, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                "反转垂直方向", null,
                Prefs.getBool(this, Prefs.KEY_INVERT_Y, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_Y, c); syncService(); });
        cardLaser.addView(advLaser);
        page.addView(cardLaser);

        // Card 2: Touchpad & Haptics
        page.addView(XrWidgets.makeSectionHeader(this, "触控板与触觉反馈", null));
        LinearLayout cardTouch = XrWidgets.makePrefCard(this);
        XrWidgets.addToggleRow(this, cardTouch, false, 0,
                "线性马达触觉反馈", "点击、滚动棘轮与重压提供细腻硬件震感",
                Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, c); syncService(); });

        TextView btnTestHap = XrWidgets.makeButton(this, "测试震感", 0, XrWidgets.BTN_SECONDARY, true);
        btnTestHap.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_TEST_HAPTIC));
        addSliderBlock(cardTouch, true, "震动强度", 10, 100, 1,
                Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75), new int[]{25, 50, 75, 100}, btnTestHap,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, v); syncService(); });

        XrWidgets.addToggleRow(this, cardTouch, true, 0,
                "重压右键", "用力按下冻结指针防漂移，松手立即触发右键",
                Prefs.getBool(this, Prefs.KEY_FORCE_PRESS, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, c); syncService(); });

        XrWidgets.addToggleRow(this, cardTouch, true, 0,
                "重压旋腕缩放", "保持重压并旋转手腕即可缩放网页或桌面",
                Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, c); syncService(); });

        // Live Pressure Calibration Well + Threshold Slider
        XrWidgets.addInsetDivider(this, cardTouch);
        LinearLayout pressBlock = XrWidgets.makePrefBlock(this);
        LinearLayout pWell = new LinearLayout(this);
        pWell.setOrientation(LinearLayout.HORIZONTAL);
        pWell.setGravity(Gravity.CENTER_VERTICAL);
        pWell.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        pWell.setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout pMeter = new LinearLayout(this);
        pMeter.setOrientation(LinearLayout.VERTICAL);
        LinearLayout pNums = new LinearLayout(this);
        pNums.setOrientation(LinearLayout.HORIZONTAL);
        livePressValTv = makeMeterStat("当前压力 0");
        peakPressValTv = makeMeterStat("峰值 0");
        threshPressValTv = makeMeterStat("阈值 " + Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200));
        addSpacedView(pNums, livePressValTv, 16);
        addSpacedView(pNums, peakPressValTv, 16);
        pNums.addView(threshPressValTv);
        pMeter.addView(pNums);

        pressureBarView = new PressureBarView(this);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        pblp.topMargin = dp(8);
        pMeter.addView(pressureBarView, pblp);
        LinearLayout.LayoutParams pmlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pmlp.rightMargin = dp(14);
        pWell.addView(pMeter, pmlp);

        TextView btnResetPeak = XrWidgets.makeButton(this, "清零", 0, XrWidgets.BTN_OUTLINED, true);
        btnResetPeak.setOnClickListener(v -> {
            AuraService.peakPressure = 0;
            refreshAllStatus();
        });
        pWell.addView(btnResetPeak);
        LinearLayout.LayoutParams pwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwlp.bottomMargin = dp(12);
        pressBlock.addView(pWell, pwlp);

        LinearLayout thHdr = new LinearLayout(this);
        thHdr.setOrientation(LinearLayout.HORIZONTAL);
        thHdr.addView(makeRowTitle("重压触发阈值"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView thValTv = new TextView(this);
        int initTh = Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200);
        thValTv.setText(String.valueOf(initTh));
        thValTv.setTextColor(XrTheme.PRIMARY);
        thValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        thValTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        thHdr.addView(thValTv);
        pressBlock.addView(thHdr);

        XrWidgets.XrSlider thSlider = new XrWidgets.XrSlider(this);
        thSlider.configure(800, 15000, 100, initTh, 3200, 6000, 10000);
        thSlider.setOnValueChangeListener((s, v, fromUser) -> {
            thValTv.setText(String.valueOf(v));
            if (fromUser) {
                Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, v);
                syncService();
                refreshAllStatus();
            }
        });
        pressBlock.addView(thSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cardTouch.addView(pressBlock);

        // Handedness
        XrWidgets.addInsetDivider(this, cardTouch);
        LinearLayout handBlock = XrWidgets.makePrefBlock(this);
        handBlock.addView(makeRowTitle("单手握持习惯"));
        TextView handSub = makeRowSubtitle("自动优化掌心防误触区域与光束方向");
        LinearLayout.LayoutParams hslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hslp.bottomMargin = dp(12);
        handBlock.addView(handSub, hslp);
        XrWidgets.XrSegmentedBar handBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"右手单持", "左手单持"},
                Prefs.getBool(this, Prefs.KEY_RIGHT_HANDED, true) ? 0 : 1, false);
        handBar.setOnSegmentSelectedListener((idx, label) -> {
            handBar.setSelectedIndex(idx);
            Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, idx == 0);
            syncService();
        });
        handBlock.addView(handBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cardTouch.addView(handBlock);

        // Collapsed Touchpad Advanced & Overlay Drawer
        XrWidgets.addInsetDivider(this, cardTouch);
        XrWidgets.XrExpandableSection padAdv = new XrWidgets.XrExpandableSection(
                this, "触控板进阶与实时浮窗", "掌心死区、滚动惯性与触控指示浮窗", false);
        LinearLayout pb = padAdv.getBody();
        XrWidgets.addToggleRow(this, pb, false, 0,
                "自定义触控手势", "关闭后立即恢复系统默认触控行为",
                Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                "全板直滑滚动", "整块触控板直接滑屏翻页，投屏窗口自动切为平滑滚轮",
                Prefs.getBool(this, Prefs.KEY_INPUT_V2, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INPUT_V2, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                "滚动惯性", "滑行后轻触即停",
                Prefs.getBool(this, Prefs.KEY_SCROLL_INERTIA, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SCROLL_INERTIA, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                "反转滚动方向", null,
                Prefs.getBool(this, Prefs.KEY_INVERT_SCROLL, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_SCROLL, c); syncService(); });
        addSliderBlock(pb, true, "边缘防误触区域", 0, 22, 1,
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10), new int[]{10}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_EDGE_DEADZONE, v); syncService(); });
        addSliderBlock(pb, true, "滚动速度", 30, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_SCROLL_SENS, 1.0f) * 100f), new int[]{100}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_SCROLL_SENS, v / 100f); syncService(); });
        addSliderBlock(pb, true, "纯触控板光标速度", 30, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_PAD_SENS, 1.15f) * 100f), new int[]{115}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_PAD_SENS, v / 100f); syncService(); });
        TextView btnPrevPad = XrWidgets.makeButton(this, "预览", 0, XrWidgets.BTN_SECONDARY, true);
        btnPrevPad.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD));
        XrWidgets.addToggleRow(this, pb, true, 0,
                "实时手指与压力指示浮窗", "触摸时在视野下方半透明显示落点位置",
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true), btnPrevPad,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SHOW_OVERLAY, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                "始终显示浮窗", "不自动淡出",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_ALWAYS, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                "浮窗居下居中显示", "关闭为右下角偏下",
                Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_CENTER, c); syncService(); });
        addSliderBlock(pb, true, "浮窗透明度", 20, 95, 1,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58), new int[]{58}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_ALPHA, v); syncService(); });
        addSliderBlock(pb, true, "浮窗垂直位置", 55, 95, 1,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 78), new int[]{78}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_Y_PCT, v); syncService(); });
        cardTouch.addView(padAdv);
        page.addView(cardTouch);

        // Card 3: Gestures & Temple HUD
        page.addView(XrWidgets.makeSectionHeader(this, "手势与镜框按键", null));
        LinearLayout cardGest = XrWidgets.makePrefCard(this);
        ptrHandSwitch = XrWidgets.addToggleRow(this, cardGest, false, R.drawable.ic_xr_hand,
                "防手势误触", "关闭原生手势识别，且不会切换为头控光标",
                HandGestureHelper.isHandGesturesDisabled(this), null,
                (sw, checked) -> applyHandToggle(checked)).sw;

        XrWidgets.addToggleRow(this, cardGest, true, 0,
                "双手拍手静音", "双掌竖直平拍两下切换手势静音",
                Prefs.getBool(this, Prefs.KEY_CLAP_TOGGLE, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, c); syncService(); });

        XrWidgets.addToggleRow(this, cardGest, true, R.drawable.ic_xr_glasses,
                "镜框三选一按键菜单", "小键轮换亮度、电致变与音量，+/- 双向调节",
                Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_TEMPLE_HUD, c); syncService(); });

        XrWidgets.addInsetDivider(this, cardGest);
        LinearLayout dimBlock = XrWidgets.makePrefBlock(this);
        LinearLayout dimHdr = new LinearLayout(this);
        dimHdr.setOrientation(LinearLayout.HORIZONTAL);
        dimHdr.setGravity(Gravity.CENTER_VERTICAL);
        dimHdr.addView(makeRowTitle("电致变调光档位"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnPrevHud = XrWidgets.makeButton(this, "预览菜单", 0, XrWidgets.BTN_SECONDARY, true);
        btnPrevHud.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        dimHdr.addView(btnPrevHud);
        LinearLayout.LayoutParams dhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dhlp.bottomMargin = dp(12);
        dimBlock.addView(dimHdr, dhlp);

        int initDim = Math.max(2, Math.min(5, Prefs.getInt(this, Prefs.KEY_DIMMING_LEVELS, 5)));
        XrWidgets.XrSegmentedBar dimBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{"2 档", "3 档", "4 档", "5 档"}, initDim - 2, false);
        dimBar.setOnSegmentSelectedListener((idx, label) -> {
            dimBar.setSelectedIndex(idx);
            Prefs.putInt(this, Prefs.KEY_DIMMING_LEVELS, idx + 2);
        });
        dimBlock.addView(dimBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cardGest.addView(dimBlock);
        page.addView(cardGest);

        // Card 4: Clean 1-Row Cross-Link to Wired Display Mouse Controls
        page.addView(XrWidgets.makeSectionHeader(this, "跨设备控制", null));
        LinearLayout linkCard = XrWidgets.makePrefCard(this);
        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        linkRow.setGravity(Gravity.CENTER_VERTICAL);
        linkRow.setMinimumHeight(dp(66));
        linkRow.setPadding(dp(22), dp(13), dp(22), dp(13));
        linkRow.setBackground(XrTheme.rowInteractiveBg(this));
        linkRow.setClickable(true);
        linkRow.setFocusable(true);
        linkRow.setOnClickListener(v -> selectPage(PAGE_DPIN, wiredMouseAnchor));

        ImageView usbIv = new ImageView(this);
        usbIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_usb, XrTheme.ON_SURFACE_VARIANT, 22));
        LinearLayout.LayoutParams uilp = new LinearLayout.LayoutParams(dp(22), dp(22));
        uilp.rightMargin = dp(16);
        linkRow.addView(usbIv, uilp);

        LinearLayout linkTxt = new LinearLayout(this);
        linkTxt.setOrientation(LinearLayout.VERTICAL);
        linkTxt.addView(makeRowTitle("有线投屏直控电脑"));
        ptrWiredMouseSub = makeRowSubtitle("前往「有线显示」管理");
        linkTxt.addView(ptrWiredMouseSub);
        linkRow.addView(linkTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chevRight = new ImageView(this);
        chevRight.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_chevron_right, XrTheme.ON_SURFACE_VARIANT, 22));
        linkRow.addView(chevRight, new LinearLayout.LayoutParams(dp(22), dp(22)));
        linkCard.addView(linkRow);
        page.addView(linkCard);

        return page;
    }

    // =========================================================================
    // PAGE 6: SYSTEM & OTA GUARDIAN (系统与守护)
    // =========================================================================

    private LinearLayout buildSystemPage() {
        LinearLayout page = makePageCanvas();
        sysHeaderChip = addPageHeader(page, "系统与守护", "系统更新 Root 保护、硬件旁路充电与功能健康状态");

        // Card 1: System Update Root Guard
        page.addView(XrWidgets.makeSectionHeader(this, "系统更新 Root 保护", null));
        LinearLayout otaCard = XrWidgets.makePrefCard(this);
        LinearLayout otaPad = XrWidgets.makePrefBlock(this);

        LinearLayout slotGrid = new LinearLayout(this);
        slotGrid.setOrientation(LinearLayout.HORIZONTAL);

        // Current System Box
        LinearLayout slotABox = makeSlotWell();
        LinearLayout slotATop = new LinearLayout(this);
        slotATop.setOrientation(LinearLayout.HORIZONTAL);
        slotATop.setGravity(Gravity.CENTER_VERTICAL);
        TextView slotATitle = makeRowTitle("当前系统");
        slotATitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        slotATop.addView(slotATitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        slotAChip = new XrWidgets.XrStatusChip(this);
        slotATop.addView(slotAChip);
        slotABox.addView(slotATop);
        slotAMetaTv = makeRowSubtitle("运行稳定，正在检测状态…");
        slotAMetaTv.setSingleLine(false);
        slotAMetaTv.setPadding(0, dp(8), 0, 0);
        slotABox.addView(slotAMetaTv);

        // Staged System Update Box
        LinearLayout slotBBox = makeSlotWell();
        LinearLayout slotBTop = new LinearLayout(this);
        slotBTop.setOrientation(LinearLayout.HORIZONTAL);
        slotBTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView slotBTitle = makeRowTitle("待安装更新");
        slotBTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        slotBTop.addView(slotBTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        slotBChip = new XrWidgets.XrStatusChip(this);
        slotBTop.addView(slotBChip);
        slotBBox.addView(slotBTop);
        slotBMetaTv = makeRowSubtitle("暂无待安装的系统更新，推送后将自动提示");
        slotBMetaTv.setSingleLine(false);
        slotBMetaTv.setPadding(0, dp(8), 0, 0);
        slotBBox.addView(slotBMetaTv);

        LinearLayout.LayoutParams saLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        saLp.rightMargin = dp(14);
        slotGrid.addView(slotABox, saLp);
        slotGrid.addView(slotBBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams sglp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sglp.bottomMargin = dp(16);
        otaPad.addView(slotGrid, sglp);

        otaPrepMsgTv = new TextView(this);
        otaPrepMsgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        otaPrepMsgTv.setPadding(0, 0, 0, dp(12));
        otaPrepMsgTv.setVisibility(View.GONE);
        otaPad.addView(otaPrepMsgTv);

        LinearLayout otaBtns = new LinearLayout(this);
        otaBtns.setOrientation(LinearLayout.HORIZONTAL);
        btnOtaPrepare = XrWidgets.makeButton(this, "保留 Root 并准备重启",
                R.drawable.ic_xr_shield, XrWidgets.BTN_PRIMARY, false);
        btnOtaPrepare.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_OTA_PREPARE));
        addSpacedView(otaBtns, btnOtaPrepare, 12);

        btnOtaReboot = XrWidgets.makeButton(this, "重启进入新系统",
                R.drawable.ic_xr_restart, XrWidgets.BTN_SECONDARY, false);
        btnOtaReboot.setOnClickListener(v -> showOtaRebootDialog(false));
        otaBtns.addView(btnOtaReboot);
        otaPad.addView(otaBtns);

        otaCard.addView(otaPad);
        page.addView(otaCard);

        // Card 2: Power & Audio
        page.addView(XrWidgets.makeSectionHeader(this, "电源与音频", null));
        LinearLayout powerCard = XrWidgets.makePrefCard(this);
        bypassLiveChip = new XrWidgets.XrStatusChip(this);
        bypassLiveChip.setVisibility(View.GONE);
        sysBypassSwitch = XrWidgets.addToggleRow(this, powerCard, false, R.drawable.ic_xr_bolt,
                "硬件旁路充电", "达到上限后停止给电池充电，降低长时间使用发热",
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true), bypassLiveChip,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, c); syncService(); refreshAllStatus(); }).sw;

        addSliderBlock(powerCard, true, "充电保护上限", 50, 95, 1,
                Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80), new int[]{60, 70, 80, 90}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_BYPASS_LIMIT, v); syncService(); refreshAllStatus(); });

        sysMultiAudioSwitch = XrWidgets.addToggleRow(this, powerCard, true, R.drawable.ic_xr_audio,
                "多视频同时播放与混音", "允许多个视频窗口与有线投屏同时流畅发声",
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, c); syncService(); refreshAllStatus(); }).sw;
        page.addView(powerCard);

        // Card 3: 5-Row Decoupled Feature Module Health
        TextView btnRefMod = XrWidgets.makeButton(this, "刷新", R.drawable.ic_xr_refresh, XrWidgets.BTN_SECONDARY, true);
        btnRefMod.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
            sendServiceAction(AuraService.ACTION_DPIN_STATUS);
            Toast.makeText(this, "正在刷新所有功能模块状态…", Toast.LENGTH_SHORT).show();
        });
        page.addView(XrWidgets.makeSectionHeader(this, "功能模块状态", btnRefMod));

        LinearLayout modCard = XrWidgets.makePrefCard(this);
        sysPartialNotice = new LinearLayout(this);
        sysPartialNotice.setOrientation(LinearLayout.HORIZONTAL);
        sysPartialNotice.setGravity(Gravity.CENTER_VERTICAL);
        sysPartialNotice.setBackgroundColor(XrTheme.WARN_BG);
        sysPartialNotice.setPadding(dp(22), dp(12), dp(22), dp(12));
        sysPartialNotice.setVisibility(View.GONE);
        ImageView pWarn = new ImageView(this);
        pWarn.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_warning, XrTheme.WARN_FG, 18));
        LinearLayout.LayoutParams pwl = new LinearLayout.LayoutParams(dp(18), dp(18));
        pwl.rightMargin = dp(10);
        sysPartialNotice.addView(pWarn, pwl);
        sysPartialNoticeTv = new TextView(this);
        sysPartialNoticeTv.setTextColor(XrTheme.WARN_FG);
        sysPartialNoticeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        sysPartialNotice.addView(sysPartialNoticeTv);
        modCard.addView(sysPartialNotice);

        Object[] r1 = addModuleHealthRow(modCard, false, "刷新率解锁", "60 / 72 / 90 Hz 全局输出");
        modHzSubTv = (TextView) r1[0]; modHzChip = (XrWidgets.XrStatusChip) r1[1];
        Object[] r2 = addModuleHealthRow(modCard, true, "有线超宽与 4K 显示", "增强 EDID 规格");
        modDpinSubTv = (TextView) r2[0]; modDpinChip = (XrWidgets.XrStatusChip) r2[1];
        Object[] r3 = addModuleHealthRow(modCard, true, "空间曲面与锐度", "全局弯曲与窗口文字锐度渲染");
        modCurvedSubTv = (TextView) r3[0]; modCurvedChip = (XrWidgets.XrStatusChip) r3[1];
        Object[] r4 = addModuleHealthRow(modCard, true, "空间指针与触控", "激光指向、线性震动与直控电脑");
        modInputSubTv = (TextView) r4[0]; modInputChip = (XrWidgets.XrStatusChip) r4[1];
        Object[] r5 = addModuleHealthRow(modCard, true, "核心服务与 Root", "后台守护与 USB 直控");
        modCoreSubTv = (TextView) r5[0]; modCoreChip = (XrWidgets.XrStatusChip) r5[1];
        page.addView(modCard);

        // Card 4: PC-Free Software Self-Update
        page.addView(XrWidgets.makeSectionHeader(this, "软件更新", null));
        LinearLayout updCard = XrWidgets.makePrefCard(this);
        LinearLayout updRow = new LinearLayout(this);
        updRow.setOrientation(LinearLayout.HORIZONTAL);
        updRow.setGravity(Gravity.CENTER_VERTICAL);
        updRow.setMinimumHeight(dp(72));
        updRow.setPadding(dp(22), dp(14), dp(22), dp(14));

        ImageView updIv = new ImageView(this);
        updIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_update, XrTheme.ON_SURFACE_VARIANT, 22));
        LinearLayout.LayoutParams upilp = new LinearLayout.LayoutParams(dp(22), dp(22));
        upilp.rightMargin = dp(16);
        updRow.addView(updIv, upilp);

        LinearLayout updTextCol = new LinearLayout(this);
        updTextCol.setOrientation(LinearLayout.VERTICAL);
        selfUpdateTitleTv = makeRowTitle("AuraHacks " + getInstalledAppVersion());
        updTextCol.addView(selfUpdateTitleTv);
        selfUpdateSubTv = makeRowSubtitle("点击「检查更新」查看最新版本，安装前自动校验完整性");
        selfUpdateSubTv.setSingleLine(false);
        updTextCol.addView(selfUpdateSubTv);
        selfUpdateProgTv = new TextView(this);
        selfUpdateProgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        selfUpdateProgTv.setPadding(0, dp(4), 0, 0);
        selfUpdateProgTv.setVisibility(View.GONE);
        updTextCol.addView(selfUpdateProgTv);
        LinearLayout.LayoutParams utlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        utlp.rightMargin = dp(12);
        updRow.addView(updTextCol, utlp);

        btnCheckUpdate = XrWidgets.makeButton(this, "检查更新", 0, XrWidgets.BTN_SECONDARY, true);
        btnCheckUpdate.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_CHECK_RELEASE));
        addSpacedView(updRow, btnCheckUpdate, 10);

        btnInstallUpdate = XrWidgets.makeButton(this, "下载并安装", 0, XrWidgets.BTN_TONAL, true);
        btnInstallUpdate.setOnClickListener(v -> showSelfUpdateDialog());
        updRow.addView(btnInstallUpdate);

        btnPostUpdateReboot = XrWidgets.makeButton(this, "重启生效", 0, XrWidgets.BTN_PRIMARY, true);
        btnPostUpdateReboot.setVisibility(View.GONE);
        btnPostUpdateReboot.setOnClickListener(v -> showOtaRebootDialog(true));
        LinearLayout.LayoutParams prbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prbLp.leftMargin = dp(10);
        updRow.addView(btnPostUpdateReboot, prbLp);

        updCard.addView(updRow);
        page.addView(updCard);

        // Card 5: Collapsed Diagnostics & Permissions Drawer (Sole home for technical IDs!)
        page.addView(XrWidgets.makeSectionHeader(this, "诊断与权限", null));
        LinearLayout diagCard = XrWidgets.makePrefCard(this);
        diagExpandable = new XrWidgets.XrExpandableSection(
                this, "诊断详情与权限管理", "运行权限、系统槽位指纹、补丁校验摘要与 Root 指引", true);
        LinearLayout db = diagExpandable.getBody();

        // 2x2 Permission Grid
        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        permRow1.setPadding(dp(22), dp(16), dp(22), dp(8));
        permDaemonChip = addPermTile(permRow1, "后台守护服务", true);
        permOverlayChip = addPermTile(permRow1, "悬浮窗权限", false);
        db.addView(permRow1);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.setPadding(dp(22), 0, dp(22), dp(12));
        permA11yChip = addPermTile(permRow2, "随行浮窗服务", true);
        permWriteChip = addPermTile(permRow2, "修改系统设置", false);
        db.addView(permRow2);

        LinearLayout permBtns = new LinearLayout(this);
        permBtns.setOrientation(LinearLayout.HORIZONTAL);
        permBtns.setPadding(dp(22), dp(4), dp(22), dp(6));
        TextView btnPerm = XrWidgets.makeButton(this, "检查并授予权限", 0, XrWidgets.BTN_SECONDARY, true);
        btnPerm.setOnClickListener(v -> checkPermissions());
        addSpacedView(permBtns, btnPerm, 10);
        TextView btnDev = XrWidgets.makeButton(this, "打开开发者选项", 0, XrWidgets.BTN_OUTLINED, true);
        btnDev.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "请先在关于设备中开启开发者选项", Toast.LENGTH_SHORT).show();
            }
        });
        permBtns.addView(btnDev);
        db.addView(permBtns);

        sysDiagMonoTv = XrWidgets.makeMonoDiagText(this, "等待诊断数据…");
        db.addView(sysDiagMonoTv);
        diagCard.addView(diagExpandable);
        page.addView(diagCard);

        return page;
    }

    // =========================================================================
    // NAVIGATION & LIFECYCLE
    // =========================================================================

    private void registerPage(LinearLayout navList, FrameLayout detailContainer,
                              String id, int iconRes, String label, boolean withOtaDot, LinearLayout pageContent) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(16), 0, dp(16), 0);
        pill.setClickable(true);
        pill.setFocusable(true);

        ImageView iv = new ImageView(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(22), dp(22));
        ilp.rightMargin = dp(14);
        pill.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setSingleLine(true);
        pill.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View otaDot = null;
        if (withOtaDot) {
            otaDot = new View(this);
            otaDot.setBackground(XrTheme.roundedBg(this, XrTheme.WARN_DOT, 0, XrTheme.R_PILL, 0f));
            otaDot.setVisibility(View.GONE);
            pill.addView(otaDot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        }

        pill.setOnClickListener(v -> selectPage(id, null));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        plp.bottomMargin = dp(4);
        navList.addView(pill, plp);
        railEntries.put(id, new RailEntry(pill, iv, tv, otaDot, iconRes));

        // Centered max-width 860dp scroll container matching v1.3
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        FrameLayout centerWrap = new FrameLayout(this);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        centerWrap.addView(pageContent, clp);
        sv.addView(centerWrap, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setVisibility(View.GONE);
        detailContainer.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageScrolls.put(id, sv);
    }

    private void addRailDivider(LinearLayout navList) {
        View v = new View(this);
        v.setBackgroundColor(XrTheme.OUTLINE_VARIANT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.leftMargin = dp(14);
        lp.rightMargin = dp(14);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        navList.addView(v, lp);
    }

    private void selectPage(String pageId, View scrollTarget) {
        if (!pageScrolls.containsKey(pageId)) pageId = PAGE_QUICK;
        selectedPage = pageId;

        for (Map.Entry<String, ScrollView> e : pageScrolls.entrySet()) {
            boolean active = e.getKey().equals(pageId);
            e.getValue().setVisibility(active ? View.VISIBLE : View.GONE);
        }
        for (Map.Entry<String, RailEntry> e : railEntries.entrySet()) {
            boolean active = e.getKey().equals(pageId);
            RailEntry re = e.getValue();
            if (active) {
                re.pill.setBackground(XrTheme.interactiveBg(this,
                        XrTheme.PRIMARY_CONTAINER, XrTheme.PRIMARY_CONTAINER_HOVER,
                        0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
                re.label.setTextColor(XrTheme.ON_PRIMARY_CONTAINER);
                re.icon.setImageDrawable(XrTheme.tintedIcon(this, re.iconRes, XrTheme.ON_PRIMARY_CONTAINER, 22));
            } else {
                re.pill.setBackground(XrTheme.interactiveBg(this,
                        0x00000000, XrTheme.HOVER_LAYER,
                        0, 0, XrTheme.R_PILL, 0f));
                re.label.setTextColor(XrTheme.ON_SURFACE_VARIANT);
                re.icon.setImageDrawable(XrTheme.tintedIcon(this, re.iconRes, XrTheme.ON_SURFACE_VARIANT, 22));
            }
        }

        final ScrollView activeSv = pageScrolls.get(pageId);
        if (activeSv != null) {
            if (scrollTarget != null) {
                activeSv.post(() -> activeSv.smoothScrollTo(0, Math.max(0, scrollTarget.getTop() - dp(12))));
            } else {
                activeSv.scrollTo(0, 0);
            }
        }

        if (AuraService.isDaemonConnected) {
            if (PAGE_CURVED.equals(pageId)) AuraService.requestPanelState(this);
            else if (PAGE_DPIN.equals(pageId)) sendServiceAction(AuraService.ACTION_DPIN_STATUS);
            else if (PAGE_SYSTEM.equals(pageId)) {
                sendServiceAction(AuraService.ACTION_OTA_STATUS);
                sendServiceAction(AuraService.ACTION_QUERY_BATT);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AuraService.onStatusChanged = this::refreshAllStatus;
        AuraService.addPanelListener(panelListener);
        if (AuraService.isDaemonConnected) {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
            sendServiceAction(AuraService.ACTION_DPIN_STATUS);
            AuraService.requestPanelState(this);
        }
        refreshAllStatus();
        refreshPanelUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AuraService.onStatusChanged = null;
        AuraService.removePanelListener(panelListener);
    }

    // =========================================================================
    // STATE BINDING & ACTIONS
    // =========================================================================

    private void applyRefreshMode(String mode, boolean notifyToast) {
        Prefs.putString(this, Prefs.KEY_REFRESH_MODE, mode);
        AuraService.activeHzMode = mode;
        Intent i = new Intent(this, AuraService.class);
        i.setAction(AuraService.ACTION_SET_HZ);
        i.putExtra(AuraService.EXTRA_HZ_MODE, mode);
        try { startForegroundService(i); } catch (Throwable ignored) {}
        refreshAllStatus();
        if (notifyToast) {
            Toast.makeText(this, "刷新率已切换为 " + UiLabels.friendlyHzLabel(mode), Toast.LENGTH_SHORT).show();
        }
    }

    private void applyGlobalCurvature(int strengthPct, boolean immediate) {
        int clamped = Math.max(0, Math.min(150, strengthPct));
        if (clamped > 0) lastNonZeroCurveStrength = clamped;
        Prefs.putInt(this, Prefs.KEY_CURVE_STRENGTH, clamped);
        updateCurvatureControls(clamped);
        long now = System.currentTimeMillis();
        if (immediate || (now - lastCurveLiveMs) >= 40L) {
            lastCurveLiveMs = now;
            AuraService.sendPanelGlobal(this, clamped,
                    Prefs.getFloat(this, Prefs.KEY_CURVE_MIN_ASPECT, PanelState.ASPECT_16_10),
                    Prefs.getFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, 2.0f));
        }
        refreshQuickCurveRow(clamped);
    }

    private void applyHandToggle(boolean checked) {
        boolean ok = HandGestureHelper.setHandGesturesDisabled(this, checked);
        if (!ok) {
            Toast.makeText(this, "切换失败，请检查服务状态", Toast.LENGTH_SHORT).show();
        }
        refreshAllStatus();
    }

    private void updateCurvatureControls(int strengthPct) {
        if (curveHeroLabel != null) curveHeroLabel.setText(UiLabels.friendlyStrengthLabel(strengthPct));
        if (curveSliderValTv != null) curveSliderValTv.setText(strengthPct + "%");
        if (curvedDiagramView != null) curvedDiagramView.setStrengthPct(strengthPct);
        for (int i = 0; i < curvePresetChips.length; i++) {
            if (curvePresetChips[i] != null) {
                XrWidgets.styleChoiceChip(curvePresetChips[i], Math.abs(strengthPct - curvePresetVals[i]) <= 2);
            }
        }
        if (curveHeaderChip != null) {
            if (strengthPct > 0) curveHeaderChip.setState(XrWidgets.STATUS_OK, "已开启");
            else curveHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, "纯平面");
        }
    }

    private void updateSharpnessVisuals(float ss) {
        if (ssLiveValTv != null) ssLiveValTv.setText(String.format(Locale.US, "%.1f×", ss));
        if (sharpnessPreview != null) sharpnessPreview.setSupersample(ss);
    }

    private void refreshQuickCurveRow(int strengthPct) {
        boolean on = strengthPct > 0;
        if (qtCurveSwitch != null) qtCurveSwitch.setCheckedQuiet(on);
        if (qtCurveSub != null) {
            qtCurveSub.setText(on ? ("当前 " + UiLabels.friendlyStrengthLabel(strengthPct)) : "当前 纯平面 (0%)");
        }
    }

    private void refreshPanelUi() {
        PanelState ps = AuraService.latestPanelState;
        if (ps == null) return;
        if (!userDraggingCurve) {
            if (ps.strengthPct > 0) lastNonZeroCurveStrength = ps.strengthPct;
            if (curveSlider != null) curveSlider.setValueQuiet(ps.strengthPct);
            updateCurvatureControls(ps.strengthPct);
            refreshQuickCurveRow(ps.strengthPct);
            if (curveAspectBar != null) curveAspectBar.setSelectedIndex(PanelState.aspectBucket(ps.minAspect));
            if (ssSegBar != null) ssSegBar.setSelectedIndex(UiLabels.sharpnessBucket(ps.supersample));
            updateSharpnessVisuals(ps.supersample);
        }
        rebuildPerWindowList(ps);
    }

    private void rebuildPerWindowList(PanelState st) {
        if (windowListContainer == null) return;
        windowListContainer.removeAllViews();

        Set<String> shown = new HashSet<>();
        if (st.tasks.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无运行中的空间窗口，点击右上角「刷新窗口」更新列表");
            empty.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            empty.setPadding(dp(22), dp(18), dp(22), dp(18));
            windowListContainer.addView(empty);
        } else {
            for (int i = 0; i < st.tasks.size(); i++) {
                PanelState.TaskEntry task = st.tasks.get(i);
                shown.add(task.pkg);
                shown.add("task:" + task.taskId);
                if (i > 0) XrWidgets.addInsetDivider(this, windowListContainer);
                windowListContainer.addView(buildPerWindowRow(task));
            }
        }

        for (Map.Entry<String, Integer> entry : st.savedRules.entrySet()) {
            String key = entry.getKey();
            if (shown.contains(key)) continue;
            XrWidgets.addInsetDivider(this, windowListContainer);
            windowListContainer.addView(buildOfflineWindowRow(key, entry.getValue()));
        }
    }

    private View buildPerWindowRow(PanelState.TaskEntry task) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(22), dp(13), dp(22), dp(13));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        // Real 40dp x 40dp full-color native Android App Icon
        ImageView iconView = new ImageView(this);
        iconView.setImageDrawable(XrTheme.loadAppIcon(this, task.pkg));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
        ilp.rightMargin = dp(16);
        row.addView(iconView, ilp);

        LinearLayout txtCol = new LinearLayout(this);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = makeRowTitle(UiLabels.friendlyAppName(task.pkg, resolvePmLabel(task.pkg)));
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        txtCol.addView(nameTv);

        // Rule #11: clean resolution & aspect subtitle (ZERO Task #!)
        TextView subTv = makeRowSubtitle(UiLabels.windowResolutionSubtitle(task.width, task.height, task.visible));
        txtCol.addView(subTv);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(12);
        row.addView(txtCol, tlp);

        final String ruleKey = (task.pkg != null && !task.pkg.isEmpty()) ? task.pkg : ("task:" + task.taskId);
        int curMode = (task.overrideVal < 0) ? 0 : (task.overrideVal == 0 ? 1 : 2);
        String customLabel = (task.overrideVal > 0) ? (task.overrideVal + "%") : "自定义";

        XrWidgets.XrSegmentedBar seg = new XrWidgets.XrSegmentedBar(
                this, new String[]{"自动", "平面", customLabel}, curMode, true);
        seg.setOnSegmentSelectedListener((idx, label) -> {
            if (idx == 0) {
                AuraService.sendPanelOverride(this, ruleKey, -1);
            } else if (idx == 1) {
                AuraService.sendPanelOverride(this, ruleKey, 0);
            } else {
                int initPct = (task.overrideVal > 0) ? task.overrideVal
                        : Math.max(50, Math.min(130, lastNonZeroCurveStrength));
                AuraService.sendPanelOverride(this, ruleKey, initPct);
            }
        });
        row.addView(seg);
        wrap.addView(row);

        if (task.overrideVal > 0) {
            LinearLayout customBar = new LinearLayout(this);
            customBar.setOrientation(LinearLayout.HORIZONTAL);
            customBar.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cblp.leftMargin = dp(56);
            cblp.topMargin = dp(6);

            XrWidgets.XrSlider sb = new XrWidgets.XrSlider(this);
            sb.configure(10, 150, 1, task.overrideVal, 50, 100, 135);
            TextView valTv = new TextView(this);
            valTv.setText(task.overrideVal + "%");
            valTv.setTextColor(XrTheme.PRIMARY);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            valTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            valTv.setGravity(Gravity.END);

            sb.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
                @Override
                public void onValueChanged(XrWidgets.XrSlider slider, int pct, boolean fromUser) {
                    valTv.setText(pct + "%");
                    seg.setOptionLabel(2, pct + "%");
                    if (fromUser) {
                        long now = System.currentTimeMillis();
                        if (now - lastWindowOvMs >= 65L) {
                            lastWindowOvMs = now;
                            AuraService.sendPanelOverride(MainActivity.this, ruleKey, pct);
                        }
                    }
                }

                @Override
                public void onTrackingStopped(XrWidgets.XrSlider slider, int pct) {
                    AuraService.sendPanelOverride(MainActivity.this, ruleKey, pct);
                }
            });
            customBar.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            customBar.addView(valTv, new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT));
            wrap.addView(customBar, cblp);
        }
        return wrap;
    }

    private View buildOfflineWindowRow(String key, int val) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(22), dp(12), dp(22), dp(12));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(XrTheme.loadAppIcon(this, key));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
        ilp.rightMargin = dp(16);
        row.addView(iv, ilp);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(makeRowTitle(UiLabels.friendlyAppName(key, resolvePmLabel(key))));
        txt.addView(makeRowSubtitle("已保存规则 · " + (val == 0 ? "强制平面" : (val + "%"))));
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = XrWidgets.makeButton(this, "恢复自动", 0, XrWidgets.BTN_SECONDARY, true);
        clearBtn.setOnClickListener(v -> AuraService.sendPanelOverride(this, key, -1));
        row.addView(clearBtn);
        return row;
    }

    private void refreshAllStatus() {
        boolean daemonOk = AuraService.isDaemonConnected;
        boolean headFollowOk = OverlayManager.isUsingHeadFollowLayer();
        boolean overlayOk = Settings.canDrawOverlays(this);
        boolean writeOk = Settings.System.canWrite(this);

        boolean airOn = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        boolean autoSleepOn = Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true);
        boolean handOff = HandGestureHelper.isHandGesturesDisabled(this);
        boolean wmHidOn = Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false);
        int wmMode = Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0);
        boolean bypassOn = Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true);
        int bypassLimit = Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80);
        boolean multiAudioOn = Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true);
        String hzMode = AuraService.activeHzMode;
        if (hzMode == null || hzMode.isEmpty()) hzMode = Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto");
        String hzLabel = UiLabels.friendlyHzLabel(hzMode);
        int curveStr = Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);

        // Page 1 Quick Toggles sync
        if (quickHeaderChip != null) {
            quickHeaderChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    daemonOk ? "运行正常" : "等待连接");
        }
        boolean is90 = "90".equals(hzMode);
        if (qtHzSwitch != null) qtHzSwitch.setCheckedQuiet(is90);
        if (qtHzSub != null) {
            qtHzSub.setText(is90 ? "当前 90 Hz · 画面更顺滑" : ("当前 " + hzLabel + " · 点击一键开启 90 Hz"));
        }
        refreshQuickCurveRow(curveStr);
        if (qtAirSwitch != null) qtAirSwitch.setCheckedQuiet(airOn);
        if (qtAutoSleepSwitch != null) qtAutoSleepSwitch.setCheckedQuiet(autoSleepOn);
        if (qtHandSwitch != null) qtHandSwitch.setCheckedQuiet(handOff);
        if (qtWmHidSwitch != null) qtWmHidSwitch.setCheckedQuiet(wmHidOn);
        if (qtBypassSwitch != null) qtBypassSwitch.setCheckedQuiet(bypassOn);
        if (qtBypassSub != null) {
            qtBypassSub.setText(bypassOn
                    ? ("达到 " + bypassLimit + "% 上限停止给电池充电，降低发热")
                    : "已关闭 · 正常为电池充电");
        }
        if (qtMultiAudioSwitch != null) qtMultiAudioSwitch.setCheckedQuiet(multiAudioOn);

        // Page 2 Refresh Rate sync
        if (hzHeaderChip != null) hzHeaderChip.setState(XrWidgets.STATUS_OK, hzLabel);
        if (hzLiveVal != null) hzLiveVal.setText(hzLabel);
        if (hzModeDesc != null) {
            hzModeDesc.setText("auto".equals(hzMode)
                    ? "根据当前应用画面自动在 60 / 72 / 90 Hz 间切换"
                    : ("已锁定全局 " + hzLabel + " 输出，画面稳定顺滑"));
        }
        if (hzSegBar != null) hzSegBar.setSelectedIndex(UiLabels.hzModeIndex(hzMode));
        if (hzBootLockSwitch != null) {
            hzBootLockSwitch.setCheckedQuiet(Prefs.getBool(this, Prefs.KEY_HZ_BOOT_LOCK, true));
        }

        // Page 3 Wired Display sync
        boolean wiredConn = AuraService.dpinConnected;
        boolean enhEdid = AuraService.dpinEdidEnhanced;
        if (wiredHeaderChip != null) {
            wiredHeaderChip.setState(wiredConn ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    wiredConn ? "已连接电脑" : "未连接");
        }
        if (signalIconWell != null && signalIconIv != null) {
            signalIconWell.setBackground(XrTheme.roundedBg(this,
                    wiredConn ? XrTheme.OK_BG : XrTheme.SURFACE_HIGH, 0, 14, 0f));
            signalIconIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_monitor,
                    wiredConn ? XrTheme.OK_FG : XrTheme.ON_SURFACE_VARIANT, 22));
        }
        if (signalTitleTv != null) {
            signalTitleTv.setText(UiLabels.wiredSignalTitle(
                    wiredConn, AuraService.dpinWidth, AuraService.dpinHeight, AuraService.dpinFps));
        }
        if (signalSubTv != null) {
            signalSubTv.setText(UiLabels.wiredSignalSubtitle(wiredConn, enhEdid));
        }
        if (signalBadgeChip != null) {
            signalBadgeChip.setState(wiredConn ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    wiredConn ? "信号正常" : "等待输入");
        }
        if (edidSegBar != null) edidSegBar.setSelectedIndex(enhEdid ? 1 : 0);
        if (edidTableView != null) edidTableView.setActiveEnhanced(enhEdid);
        if (edidSwitchStatusTv != null) {
            String msg = AuraService.dpinSwitchMessage;
            if (msg != null && !msg.isEmpty()) {
                edidSwitchStatusTv.setText(msg);
                edidSwitchStatusTv.setVisibility(View.VISIBLE);
            } else {
                edidSwitchStatusTv.setVisibility(View.GONE);
            }
        }
        if (dpinWmHidSwitch != null) dpinWmHidSwitch.setCheckedQuiet(wmHidOn);
        if (wmModeSegBar != null) wmModeSegBar.setSelectedIndex(wmMode == 1 ? 1 : 0);
        if (wiredMouseSubControls != null) {
            wiredMouseSubControls.setAlpha(wmHidOn ? 1f : 0.42f);
            setSubtreeEnabled(wiredMouseSubControls, wmHidOn);
        }

        // Page 5 Pointer & Touch sync
        if (pointerHeaderChip != null) {
            pointerHeaderChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    daemonOk ? "已连接" : "等待连接");
        }
        if (ptrAirSwitch != null) ptrAirSwitch.setCheckedQuiet(airOn);
        if (ptrAutoSleepSwitch != null) ptrAutoSleepSwitch.setCheckedQuiet(autoSleepOn);
        if (ptrHandSwitch != null) ptrHandSwitch.setCheckedQuiet(handOff);
        int th = Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200);
        if (livePressValTv != null) livePressValTv.setText("当前压力 " + AuraService.livePressure);
        if (peakPressValTv != null) peakPressValTv.setText("峰值 " + AuraService.peakPressure);
        if (threshPressValTv != null) threshPressValTv.setText("阈值 " + th);
        if (pressureBarView != null) pressureBarView.setValues(AuraService.livePressure, th);
        if (ptrWiredMouseSub != null) {
            String mLabel = (wmMode == 0) ? "绝对定位" : "相对鼠标";
            ptrWiredMouseSub.setText(wmHidOn
                    ? ("已开启 · " + mLabel + " · 前往「有线显示」管理")
                    : "已关闭 · 前往「有线显示」开启");
        }

        // Page 6 System & OTA Guardian sync
        refreshSystemOtaUi(daemonOk, headFollowOk, overlayOk, writeOk, bypassOn, multiAudioOn);
    }

    private void refreshSystemOtaUi(boolean daemonOk, boolean headFollowOk, boolean overlayOk,
                                    boolean writeOk, boolean bypassOn, boolean multiAudioOn) {
        OtaState.OtaStatus ota = AuraService.latestOtaStatus;
        boolean showOtaWarn = ota.needsOtaWarning();

        // Pending OTA banner on Page 1 & amber dot on Rail #6
        if (quickOtaBanner != null) {
            quickOtaBanner.setVisibility(showOtaWarn ? View.VISIBLE : View.GONE);
        }
        RailEntry sysRail = railEntries.get(PAGE_SYSTEM);
        if (sysRail != null && sysRail.otaDot != null) {
            sysRail.otaDot.setVisibility(showOtaWarn ? View.VISIBLE : View.GONE);
        }

        // Overall System Header Chip (truthful to Root & module state)
        if (sysHeaderChip != null) {
            boolean anyRed = ota.patchStatus.hz.health() == OtaState.Health.RED
                    || ota.patchStatus.dpin.health() == OtaState.Health.RED
                    || ota.patchStatus.effectiveCurved().health() == OtaState.Health.RED
                    || ota.patchStatus.effectiveInput().health() == OtaState.Health.RED;
            if (!daemonOk) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, "等待连接");
            } else if (anyRed) {
                sysHeaderChip.setState(XrWidgets.STATUS_ERR, "部分异常");
            } else if (showOtaWarn || ota.patchStatus.sf.isPartial()) {
                sysHeaderChip.setState(XrWidgets.STATUS_WARN, showOtaWarn ? "有待处理更新" : "部分降级");
            } else if (ota.loaded && !ota.activeHasKsu) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, "免 Root 模式");
            } else if (!ota.loaded || !ota.patcherInstalled) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, "基础模式");
            } else {
                sysHeaderChip.setState(XrWidgets.STATUS_OK, "运行正常");
            }
        }

        // Current System vs Staged Update Cards (Rule #11: clean human copy, zero raw slot/KMI jargon!)
        if (slotAChip != null && slotAMetaTv != null) {
            if (!ota.loaded) {
                slotAChip.setState(XrWidgets.STATUS_NEUTRAL, "检测中");
                slotAMetaTv.setText("正在读取当前系统运行状态…");
            } else if (ota.activeHasKsu) {
                slotAChip.setState(XrWidgets.STATUS_OK, "已启用 Root");
                slotAMetaTv.setText("运行稳定，全部增强功能生效");
            } else {
                slotAChip.setState(XrWidgets.STATUS_NEUTRAL, "未启用 Root");
                slotAMetaTv.setText("当前为免 Root 模式，基础交互功能正常");
            }
        }

        if (slotBChip != null && slotBMetaTv != null) {
            if (!ota.loaded || !ota.patcherInstalled) {
                slotBChip.setState(XrWidgets.STATUS_NEUTRAL, "未就绪");
                slotBMetaTv.setText("安装守护模块后自动检测系统更新");
            } else if (!ota.otaStaged) {
                slotBChip.setState(XrWidgets.STATUS_NEUTRAL, "已是最新");
                slotBMetaTv.setText("暂无待安装的系统更新，推送后将自动提示");
            } else if (ota.prepared) {
                slotBChip.setState(XrWidgets.STATUS_OK, "Root 已保留");
                slotBMetaTv.setText("已完成原厂备份与校验，可安全重启");
            } else if (!ota.kmiCompatible) {
                slotBChip.setState(XrWidgets.STATUS_ERR, "内核不兼容");
                slotBMetaTv.setText("新系统内核架构已升级，已自动锁定以防无法开机");
            } else if (!ota.activeHasKsu) {
                slotBChip.setState(XrWidgets.STATUS_ERR, "无法迁移");
                slotBMetaTv.setText("当前系统未检测到 Root 权限，无法为新系统保留");
            } else {
                slotBChip.setState(XrWidgets.STATUS_WARN, "待保留 Root");
                slotBMetaTv.setText("已检测到后台系统更新，内核完全兼容");
            }
        }

        if (otaPrepMsgTv != null) {
            String pmsg = AuraService.otaPrepareMessage;
            if (pmsg != null && !pmsg.isEmpty()) {
                otaPrepMsgTv.setVisibility(View.VISIBLE);
                String cleanMsg = pmsg.replace("✓ ", "").replace("✗ ", "");
                otaPrepMsgTv.setText(cleanMsg);
                otaPrepMsgTv.setTextColor(pmsg.startsWith("✗") ? XrTheme.ERR_FG
                        : (pmsg.startsWith("✓") ? XrTheme.OK_FG : XrTheme.PRIMARY));
            } else {
                otaPrepMsgTv.setVisibility(View.GONE);
            }
        }

        if (btnOtaPrepare != null) {
            boolean canPrep = daemonOk && ota.canPrepareOta() && !AuraService.otaPrepareBusy;
            String lbl = AuraService.otaPrepareBusy ? "正在备份原厂引导并保留 Root…"
                    : ((ota.prepared && ota.otaStaged) ? "新系统 Root 已就绪" : "保留 Root 并准备重启");
            btnOtaPrepare.setText(lbl);
            XrWidgets.styleButton(btnOtaPrepare,
                    canPrep ? XrWidgets.BTN_PRIMARY : XrWidgets.BTN_SECONDARY,
                    canPrep, (ota.prepared && ota.otaStaged) ? R.drawable.ic_xr_check : R.drawable.ic_xr_shield);
        }

        if (btnOtaReboot != null) {
            boolean canReboot = daemonOk && ota.canRebootToNewSlot() && !AuraService.otaPrepareBusy;
            XrWidgets.styleButton(btnOtaReboot,
                    canReboot ? XrWidgets.BTN_PRIMARY : XrWidgets.BTN_SECONDARY,
                    canReboot, R.drawable.ic_xr_restart);
        }

        // Power & Audio Sync
        if (sysBypassSwitch != null) sysBypassSwitch.setCheckedQuiet(bypassOn);
        if (sysMultiAudioSwitch != null) sysMultiAudioSwitch.setCheckedQuiet(multiAudioOn);
        if (bypassLiveChip != null) {
            if (AuraService.batteryLoaded) {
                bypassLiveChip.setVisibility(View.VISIBLE);
                bypassLiveChip.setState(XrWidgets.STATUS_OK,
                        String.format(Locale.US, "%d%% · %.1f°C", AuraService.batteryPct, AuraService.batteryTempC), false);
            } else {
                bypassLiveChip.setVisibility(View.GONE);
            }
        }

        // 5-Row Decoupled Module Health List
        if (sysPartialNotice != null && sysPartialNoticeTv != null) {
            if (ota.patchStatus.sf.isPartial()) {
                sysPartialNotice.setVisibility(View.VISIBLE);
                sysPartialNoticeTv.setText("空间显示模块当前以单功能降级模式安全运行，可在下方诊断详情查看原因");
            } else {
                sysPartialNotice.setVisibility(View.GONE);
            }
        }
        bindModuleHealthRow(modHzChip, modHzSubTv, ota.patchStatus.hz, "60 / 72 / 90 Hz 全局输出");
        bindModuleHealthRow(modDpinChip, modDpinSubTv, ota.patchStatus.dpin, "增强 EDID 规格");
        bindModuleHealthRow(modCurvedChip, modCurvedSubTv, ota.patchStatus.effectiveCurved(), "全局弯曲与窗口文字锐度渲染");
        bindModuleHealthRow(modInputChip, modInputSubTv, ota.patchStatus.effectiveInput(), "激光指向、线性震动与直控电脑");

        if (modCoreChip != null && modCoreSubTv != null) {
            if (!daemonOk) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, "未连接");
                modCoreSubTv.setText("等待后台守护服务启动");
            } else if (!ota.loaded) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, "检测中");
                modCoreSubTv.setText("正在读取核心服务与权限状态");
            } else if (!ota.activeHasKsu) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, "免 Root");
                modCoreSubTv.setText("未检测到 Root 权限，基础免 Root 功能正常");
            } else if (ota.activeHasHid) {
                modCoreChip.setState(XrWidgets.STATUS_OK, "已就绪");
                modCoreSubTv.setText("后台守护与 USB 直控已连接");
            } else {
                modCoreChip.setState(XrWidgets.STATUS_WARN, "Root 已就绪");
                modCoreSubTv.setText("后台守护已连接，等待 USB 直控挂载");
            }
        }

        // Software Self-Update Sync
        if (selfUpdateTitleTv != null) {
            selfUpdateTitleTv.setText("AuraHacks " + getInstalledAppVersion());
        }
        if (selfUpdateSubTv != null) {
            OtaState.ReleaseInfo rel = AuraService.latestRelease;
            if (rel != null) {
                boolean newer = OtaState.isNewerVersion(rel.tagName, getInstalledAppVersion());
                selfUpdateSubTv.setText(newer
                        ? ("发现新版本 " + rel.tagName + "，安装前自动校验文件完整性")
                        : ("当前已是最新版本 (" + rel.tagName + ")"));
            } else {
                String msg = AuraService.releaseCheckMessage;
                selfUpdateSubTv.setText(msg != null ? msg.replace("✗ ", "") : "检查最新版本");
            }
        }
        if (selfUpdateProgTv != null) {
            String prog = AuraService.selfUpdateStatus;
            if (prog != null && !prog.isEmpty()) {
                selfUpdateProgTv.setVisibility(View.VISIBLE);
                selfUpdateProgTv.setText(prog.replace("✓ ", "").replace("✗ ", ""));
                selfUpdateProgTv.setTextColor(prog.startsWith("✗") ? XrTheme.ERR_FG
                        : (prog.startsWith("✓") ? XrTheme.OK_FG : XrTheme.PRIMARY));
            } else {
                selfUpdateProgTv.setVisibility(View.GONE);
            }
        }
        if (btnCheckUpdate != null) {
            boolean canChk = !AuraService.releaseCheckBusy && !AuraService.selfUpdateBusy;
            btnCheckUpdate.setText(AuraService.releaseCheckBusy ? "检查中…" : "检查更新");
            XrWidgets.styleButton(btnCheckUpdate, XrWidgets.BTN_SECONDARY, canChk, 0);
        }
        if (btnInstallUpdate != null) {
            OtaState.ReleaseInfo rel = AuraService.latestRelease;
            boolean canInst = daemonOk && rel != null && rel.hasInstallableAsset()
                    && !rel.shaSumsUrl.isEmpty() && !AuraService.selfUpdateBusy;
            btnInstallUpdate.setText(AuraService.selfUpdateBusy ? "安装中…" : "下载并安装");
            XrWidgets.styleButton(btnInstallUpdate, XrWidgets.BTN_TONAL, canInst, 0);
        }
        if (btnPostUpdateReboot != null) {
            btnPostUpdateReboot.setVisibility(
                    (daemonOk && AuraService.selfUpdateSuccess && !AuraService.selfUpdateBusy)
                            ? View.VISIBLE : View.GONE);
        }

        // Collapsed Diagnostics Drawer (sole home for A/B slots, KMI, SHAs, ports, CLI!)
        int granted = (daemonOk ? 1 : 0) + (overlayOk ? 1 : 0) + (headFollowOk ? 1 : 0) + (writeOk ? 1 : 0);
        if (diagExpandable != null && diagExpandable.getStatusChip() != null) {
            diagExpandable.getStatusChip().setState(
                    granted == 4 ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN,
                    granted + "/4 已授予");
        }
        if (permDaemonChip != null) permDaemonChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN, daemonOk ? "已连接" : "未连接", false);
        if (permOverlayChip != null) permOverlayChip.setState(overlayOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN, overlayOk ? "已授予" : "未授予", false);
        if (permA11yChip != null) permA11yChip.setState(headFollowOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN, headFollowOk ? "已激活" : "未激活", false);
        if (permWriteChip != null) permWriteChip.setState(writeOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN, writeOk ? "已授予" : "未授予", false);

        if (hzDiagText != null) {
            OtaState.SubsystemStatus hzSub = ota.patchStatus.hz;
            hzDiagText.setText("独立模块：aura-refresh-rate · 状态 " + hzSub.status
                    + (hzSub.patchedSha.isEmpty() ? "" : ("\n开机校验：stock " + OtaState.shortSha(hzSub.stockSha)
                    + " -> patched " + OtaState.shortSha(hzSub.patchedSha)))
                    + (hzSub.reason.isEmpty() ? "" : ("\n详情：" + hzSub.reason))
                    + "\n终端指令：xr-hz auto | 60 | 72 | 90");
        }
        if (curvedDiagText != null) {
            OtaState.SubsystemStatus cSub = ota.patchStatus.effectiveCurved();
            curvedDiagText.setText("独立模块：aura-curved-panels · SpaceFlinger v4 · 状态 " + cSub.status
                    + (cSub.patchedSha.isEmpty() ? "" : ("\n校验摘要：stock " + OtaState.shortSha(cSub.stockSha)
                    + " -> patched " + OtaState.shortSha(cSub.patchedSha)))
                    + (cSub.reason.isEmpty() ? "" : ("\n详情：" + cSub.reason))
                    + "\n应用图标由 PackageManager.getApplicationIcon() 实时加载；离屏超采样上限 4096 × 4096。");
        }
        if (sysDiagMonoTv != null) {
            StringBuilder d = new StringBuilder();
            d.append("Active Slot: ").append(ota.activeSlot.isEmpty() ? "-" : ota.activeSlot)
                    .append(" · ").append(ota.currentBuild.isEmpty() ? "-" : ota.currentBuild)
                    .append(" · KMI ").append(ota.activeKmi.isEmpty() ? "-" : ota.activeKmi);
            d.append("\nInactive Slot: ").append(ota.inactiveSlot.isEmpty() ? "-" : ota.inactiveSlot)
                    .append(ota.otaStaged ? (" · Staged " + ota.stagedBuildDisplay()
                            + " · KMI " + ota.inactiveKmi + (ota.kmiCompatible ? " (compatible)" : " (MISMATCH)"))
                            : " · no staged OTA");
            if (!ota.backupPath.isEmpty()) {
                d.append("\nBackup: ").append(ota.backupPath);
            }
            d.append("\naura-refresh-rate: ").append(ota.patchStatus.hz.status)
                    .append("  |  aura-dpin-ultrawide: ").append(ota.patchStatus.dpin.status);
            d.append("\naura-curved-panels: ").append(ota.patchStatus.effectiveCurved().status)
                    .append("  |  aura-spatial-mouse: ").append(ota.patchStatus.effectiveInput().status);
            d.append("\n守护通信：aura_inputd (127.0.0.1:19837) · HID：/dev/hidg0 · 校验：SHA256SUMS.txt");
            d.append("\n电池遥测：").append(AuraService.batteryTelemetry);
            d.append("\nKernelSU 构建：cd kernel_build && ./build_ksu_boot.sh · 释放接管：./stop_daemon.sh");
            sysDiagMonoTv.setText(d.toString());
        }
    }

    private void bindModuleHealthRow(XrWidgets.XrStatusChip chip, TextView subTv,
                                     OtaState.SubsystemStatus sub, String defaultSub) {
        if (chip == null || subTv == null) return;
        OtaState.Health h = sub.health();
        int kind = (h == OtaState.Health.GREEN) ? XrWidgets.STATUS_OK
                : (h == OtaState.Health.RED ? XrWidgets.STATUS_ERR
                : ("unknown".equalsIgnoreCase(sub.status) ? XrWidgets.STATUS_NEUTRAL : XrWidgets.STATUS_WARN));
        chip.setState(kind, UiLabels.friendlyModuleChipLabel(sub.status));
        if (h == OtaState.Health.RED) {
            subTv.setText("已自动回退至原厂安全运行，可在诊断详情查看原因");
        } else if (sub.isPartial()) {
            subTv.setText("部分功能已安全回退原厂，其余功能正常生效");
        } else {
            subTv.setText(defaultSub);
        }
    }

    private void showOtaRebootDialog(boolean postSelfUpdate) {
        String title = postSelfUpdate ? "确认立即重启生效更新？" : "确认重启进入新系统？";
        String body = postSelfUpdate
                ? "新版本功能模块已安装完成，重启后立即生效。"
                : "已为新系统保留 Root 权限并保存原厂备份。首次开机将自动恢复全部增强功能，无需连接电脑。";
        String[][] kv = postSelfUpdate
                ? new String[][]{
                        {"更新状态", "已校验并安装"},
                        {"生效方式", "重启后自动生效"}
                }
                : new String[][]{
                        {"目标系统", "待安装系统更新"},
                        {"内核兼容性", "校验通过"},
                        {"原厂引导备份", "已保存"}
                };
        XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_restart, title, body, kv, "立即重启", () -> {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_OTA_REBOOT);
            if (postSelfUpdate) i.putExtra(AuraService.EXTRA_ALLOW_POST_UPDATE_REBOOT, true);
            startForegroundService(i);
            Toast.makeText(this, "正在安全重启设备…", Toast.LENGTH_LONG).show();
        });
    }

    private void showSelfUpdateDialog() {
        OtaState.ReleaseInfo rel = AuraService.latestRelease;
        if (rel == null || !rel.hasInstallableAsset()) return;
        String[][] kv = new String[][]{
                {"功能模块套件", rel.hasSuiteZip() ? UiLabels.formatBytes(rel.suiteZipSize) : "无变更"},
                {"控制应用", rel.hasApk() ? UiLabels.formatBytes(rel.apkSize) : "无变更"},
                {"完整性校验", "SHA-256 自动校验"}
        };
        XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_update,
                "安装 AuraHacks " + rel.tagName + "？",
                "下载完成后将自动校验文件完整性并安装，安装完成后本应用会自动重启。",
                kv, "立即安装", () -> sendServiceAction(AuraService.ACTION_DOWNLOAD_INSTALL_UPDATE));
    }

    // =========================================================================
    // UI BUILDER HELPERS
    // =========================================================================

    private LinearLayout makePageCanvas() {
        final int maxPx = dp(940);
        LinearLayout page = new LinearLayout(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int w = MeasureSpec.getSize(widthMeasureSpec);
                if (w > maxPx) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.getMode(widthMeasureSpec));
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(40), dp(30), dp(40), dp(44));
        return page;
    }

    private XrWidgets.XrStatusChip addPageHeader(LinearLayout page, String titleStr, String subtitleStr) {
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(24);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(titleStr);
        title.setTextColor(XrTheme.ON_SURFACE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        left.addView(title);

        TextView sub = new TextView(this);
        sub.setText(subtitleStr);
        sub.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        sub.setPadding(0, dp(4), 0, 0);
        left.addView(sub);

        hdr.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        XrWidgets.XrStatusChip chip = new XrWidgets.XrStatusChip(this);
        hdr.addView(chip);
        page.addView(hdr, hlp);
        return chip;
    }

    interface IntFormatter { String format(int v); }
    interface IntConsumer { void accept(int v); }

    private void addSliderBlock(LinearLayout card, boolean addTopDivider, String label,
                                int min, int max, int step, int init, int[] ticks,
                                View extraRightBtn, IntFormatter fmt, IntConsumer onChange) {
        if (addTopDivider) XrWidgets.addInsetDivider(this, card);
        LinearLayout block = XrWidgets.makePrefBlock(this);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(makeRowTitle(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(this);
        valTv.setText(fmt.format(init));
        valTv.setTextColor(XrTheme.PRIMARY);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        valTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        top.addView(valTv);

        if (extraRightBtn != null) {
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.leftMargin = dp(12);
            top.addView(extraRightBtn, elp);
        }
        block.addView(top);

        XrWidgets.XrSlider slider = new XrWidgets.XrSlider(this);
        slider.configure(min, max, step, init, ticks);
        slider.setOnValueChangeListener((s, v, fromUser) -> {
            valTv.setText(fmt.format(v));
            if (fromUser) onChange.accept(v);
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        block.addView(slider, slp);
        card.addView(block);
    }

    private Object[] addModuleHealthRow(LinearLayout card, boolean addTopDivider, String title, String defaultSub) {
        if (addTopDivider) XrWidgets.addInsetDivider(this, card);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(22), dp(12), dp(22), dp(12));

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(makeRowTitle(title));
        TextView subTv = makeRowSubtitle(defaultSub);
        txt.addView(subTv);
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        XrWidgets.XrStatusChip chip = new XrWidgets.XrStatusChip(this);
        row.addView(chip);
        card.addView(row);
        return new Object[]{ subTv, chip };
    }

    private XrWidgets.XrStatusChip addPermTile(LinearLayout row, String label, boolean addRightMargin) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_LOW, 0, XrTheme.R_SUBCARD, 0f));
        tile.setPadding(dp(14), dp(11), dp(14), dp(11));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(XrTheme.ON_SURFACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tile.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        XrWidgets.XrStatusChip chip = new XrWidgets.XrStatusChip(this);
        tile.addView(chip);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (addRightMargin) lp.rightMargin = dp(10);
        row.addView(tile, lp);
        return chip;
    }

    private LinearLayout makeSlotWell() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        box.setPadding(dp(18), dp(16), dp(18), dp(16));
        return box;
    }

    private TextView makeRowTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(XrTheme.ON_SURFACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private TextView makeRowSubtitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(0, dp(2), 0, 0);
        return tv;
    }

    private TextView makeMeterStat(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        return tv;
    }

    private void addSpacedView(LinearLayout parent, View child, int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(rightMarginDp);
        parent.addView(child, lp);
    }

    private static void setSubtreeEnabled(View v, boolean enabled) {
        v.setEnabled(enabled);
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                setSubtreeEnabled(vg.getChildAt(i), enabled);
            }
        }
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, AuraService.class);
        i.setAction(action);
        try { startForegroundService(i); } catch (Throwable ignored) {}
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
        Toast.makeText(this, "全部运行权限均已授予", Toast.LENGTH_SHORT).show();
        syncService();
        refreshAllStatus();
    }

    private String getInstalledAppVersion() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return vn != null ? vn : "4.0";
        } catch (Throwable t) {
            return "4.0";
        }
    }

    private String resolvePmLabel(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("task:")) return "";
        String cached = pmLabelCache.get(pkg);
        if (cached != null) return cached;
        String label = "";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) label = cs.toString();
        } catch (Throwable ignored) {}
        pmLabelCache.put(pkg, label);
        return label;
    }

    private int dp(int v) {
        return XrTheme.dp(this, v);
    }

    /** Compact horizontal live pressure meter bar with amber threshold marker. */
    private static final class PressureBarView extends View {
        private int live = 0;
        private int thresh = 3200;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        PressureBarView(android.content.Context ctx) {
            super(ctx);
            bgPaint.setColor(XrTheme.SURFACE_HIGHEST);
            fillPaint.setColor(XrTheme.PRIMARY);
            tickPaint.setColor(XrTheme.WARN_DOT);
        }

        void setValues(int live, int thresh) {
            this.live = Math.max(0, live);
            this.thresh = Math.max(800, Math.min(15000, thresh));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, bgPaint);

            float fillFrac = Math.min(1f, Math.max(0.02f, live / 15000f));
            rect.set(0f, 0f, w * fillFrac, h);
            canvas.drawRoundRect(rect, r, r, fillPaint);

            float tx = Math.min(w - XrTheme.dpf(getContext(), 2f), w * (thresh / 15000f));
            canvas.drawRect(tx, 0f, tx + XrTheme.dpf(getContext(), 2f), h, tickPaint);
        }
    }
}
