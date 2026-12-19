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
    private LinearLayout quickSetupBanner;
    private TextView quickSetupTitleTv;
    private TextView quickSetupDescTv;
    private TextView quickSetupActionBtn;
    private LinearLayout quickGuideCard;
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
    private TextView qtWmHidSub;
    private XrWidgets.XrSwitch qtBypassSwitch;
    private TextView qtBypassSub;
    private XrWidgets.XrSwitch qtMultiAudioSwitch;
    private TextView qtMultiAudioSub;
    private XrWidgets.XrSwitch qtVkbSwitch;
    private TextView qtVkbSub;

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
    private TextView btnReflashEdid;
    private View wiredMouseAnchor;
    private XrWidgets.XrSwitch dpinWmHidSwitch;
    private LinearLayout wiredMouseSubControls;
    private TextView wmHidStatusTv;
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
    private View snapRingAnchor;
    private XrWidgets.XrSwitch ringEnSwitch;
    private LinearLayout ringSubControls;
    private TextView ringDistValTv;
    private XrWidgets.XrStatusChip ringZoneChip;
    private XrWidgets.XrSlider ringDistSlider;
    private final LinearLayout[] ringSlotCards = new LinearLayout[3];
    private final TextView[] ringSlotAppTvs = new TextView[3];
    private final TextView[] ringSlotTagTvs = new TextView[3];
    private TextView btnRingRecenter;
    private TextView btnRingClear;
    private XrWidgets.XrSwitch snapFarSwitch;
    private XrWidgets.XrSegmentedBar snapGapSegBar;
    private boolean userDraggingRingSlider = false;
    private long lastRingSliderSyncMs = 0L;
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
    private XrWidgets.XrSwitch vkbBoostSwitch;
    private LinearLayout vkbSubControls;
    private XrWidgets.XrSwitch vkbSwypeSwitch;
    private XrWidgets.XrSwitch pokeEnSwitch;
    private LinearLayout pokeSubControls;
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
    private XrWidgets.XrSegmentedBar langSegBar;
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
        brandTv.setText(getString(R.string.app_name));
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
        footerTv.setText(getString(R.string.device_footer));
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

        registerPage(navList, detailContainer, PAGE_QUICK, R.drawable.ic_xr_tune, getString(R.string.nav_quick), false, buildQuickPage());
        addRailDivider(navList);
        registerPage(navList, detailContainer, PAGE_REFRESH, R.drawable.ic_xr_speed, getString(R.string.nav_refresh), false, buildRefreshPage());
        registerPage(navList, detailContainer, PAGE_DPIN, R.drawable.ic_xr_monitor, getString(R.string.nav_wired), false, buildWiredDisplayPage());
        registerPage(navList, detailContainer, PAGE_CURVED, R.drawable.ic_xr_curved, getString(R.string.nav_curved), false, buildCurvedPage());
        registerPage(navList, detailContainer, PAGE_POINTER, R.drawable.ic_xr_pointer, getString(R.string.nav_pointer), false, buildPointerPage());
        addRailDivider(navList);
        registerPage(navList, detailContainer, PAGE_SYSTEM, R.drawable.ic_xr_shield, getString(R.string.nav_system), true, buildSystemPage());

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
        quickHeaderChip = addPageHeader(page, getString(R.string.quick_title), getString(R.string.quick_subtitle));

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
        wt1.setText(getString(R.string.quick_ota_banner_title));
        wt1.setTextColor(XrTheme.WARN_FG);
        wt1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        wt1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        warnTextCol.addView(wt1);

        quickOtaBannerDesc = new TextView(this);
        quickOtaBannerDesc.setText(getString(R.string.quick_ota_banner_desc));
        quickOtaBannerDesc.setTextColor(XrTheme.WARN_DESC);
        quickOtaBannerDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        quickOtaBannerDesc.setPadding(0, dp(2), 0, 0);
        warnTextCol.addView(quickOtaBannerDesc);
        LinearLayout.LayoutParams wtlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wtlp.rightMargin = dp(16);
        quickOtaBanner.addView(warnTextCol, wtlp);

        TextView btnJumpOta = XrWidgets.makeButton(this, getString(R.string.quick_ota_banner_btn), 0, XrWidgets.BTN_WARN_TONAL, false);
        btnJumpOta.setHeight(dp(44));
        btnJumpOta.setOnClickListener(v -> selectPage(PAGE_SYSTEM, null));
        quickOtaBanner.addView(btnJumpOta);
        page.addView(quickOtaBanner, blp);

        // Conditional Setup / Connection Guidance Banner (visible when daemon offline OR permissions missing)
        quickSetupBanner = new LinearLayout(this);
        quickSetupBanner.setOrientation(LinearLayout.HORIZONTAL);
        quickSetupBanner.setGravity(Gravity.CENTER_VERTICAL);
        quickSetupBanner.setBackground(XrTheme.roundedBg(this, XrTheme.WARN_BG, XrTheme.WARN_BORDER, XrTheme.R_CARD, 1f));
        quickSetupBanner.setPadding(dp(20), dp(16), dp(20), dp(16));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.bottomMargin = dp(16);
        quickSetupBanner.setVisibility(View.GONE);

        ImageView setupIv = new ImageView(this);
        setupIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_warning, XrTheme.WARN_FG, 24));
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(dp(24), dp(24));
        silp.rightMargin = dp(16);
        quickSetupBanner.addView(setupIv, silp);

        LinearLayout setupTextCol = new LinearLayout(this);
        setupTextCol.setOrientation(LinearLayout.VERTICAL);
        quickSetupTitleTv = new TextView(this);
        quickSetupTitleTv.setTextColor(XrTheme.WARN_FG);
        quickSetupTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        quickSetupTitleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setupTextCol.addView(quickSetupTitleTv);

        quickSetupDescTv = new TextView(this);
        quickSetupDescTv.setTextColor(XrTheme.WARN_DESC);
        quickSetupDescTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        quickSetupDescTv.setPadding(0, dp(3), 0, 0);
        setupTextCol.addView(quickSetupDescTv);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.rightMargin = dp(16);
        quickSetupBanner.addView(setupTextCol, stlp);

        quickSetupActionBtn = XrWidgets.makeButton(this, getString(R.string.quick_setup_perm_btn), 0, XrWidgets.BTN_WARN_TONAL, false);
        quickSetupActionBtn.setHeight(dp(44));
        quickSetupBanner.addView(quickSetupActionBtn);
        page.addView(quickSetupBanner, sblp);

        // Dismissible Beginner Quick Start Card (5 Essential Gestures)
        quickGuideCard = XrWidgets.makePrefCard(this);
        LinearLayout guideBlock = XrWidgets.makePrefBlock(this);
        LinearLayout guideHdr = new LinearLayout(this);
        guideHdr.setOrientation(LinearLayout.HORIZONTAL);
        guideHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView guideTitleTv = makeRowTitle(getString(R.string.quick_guide_title));
        guideTitleTv.setTextColor(XrTheme.PRIMARY);
        guideHdr.addView(guideTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnDismissGuide = XrWidgets.makeButton(this, getString(R.string.quick_guide_dismiss), 0, XrWidgets.BTN_SECONDARY, true);
        btnDismissGuide.setOnClickListener(v -> {
            Prefs.putBool(this, Prefs.KEY_QUICK_START_DISMISSED, true);
            quickGuideCard.setVisibility(View.GONE);
        });
        guideHdr.addView(btnDismissGuide);
        LinearLayout.LayoutParams ghlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ghlp.bottomMargin = dp(10);
        guideBlock.addView(guideHdr, ghlp);

        TextView guideBodyTv = new TextView(this);
        guideBodyTv.setText(getString(R.string.quick_guide_body));
        guideBodyTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        guideBodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        guideBodyTv.setLineSpacing(dp(4), 1f);
        guideBlock.addView(guideBodyTv);
        quickGuideCard.addView(guideBlock);
        LinearLayout.LayoutParams gclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gclp.bottomMargin = dp(14);
        quickGuideCard.setVisibility(Prefs.getBool(this, Prefs.KEY_QUICK_START_DISMISSED, false) ? View.GONE : View.VISIBLE);
        page.addView(quickGuideCard, gclp);

        // High-Frequency Synced Quick Toggles Card (9 real switches)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.quick_sec_toggles), null));
        LinearLayout card = XrWidgets.makePrefCard(this);

        // 1. 90 Hz High Refresh Rate (Root)
        XrWidgets.ToggleRowHolder hzRow = XrWidgets.addToggleRow(this, card, false,
                R.drawable.ic_xr_speed, getString(R.string.quick_hz_title), getString(R.string.quick_hz_sub_90),
                "90".equals(Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto")), null,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    applyRefreshMode(checked ? "90" : "auto", true);
                });
        qtHzSwitch = hzRow.sw;
        qtHzSub = hzRow.subTv;

        // 2. Curved Screen + inline Overlay pill (Root)
        TextView btnInlineOverlay = XrWidgets.makeButton(this, getString(R.string.common_overlay_short), 0, XrWidgets.BTN_SECONDARY, true);
        btnInlineOverlay.setOnClickListener(v -> {
            if (isConfirmedNoRoot()) {
                Toast.makeText(this, getString(R.string.common_root_required_toast), Toast.LENGTH_SHORT).show();
                return;
            }
            sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL);
        });
        int initQuickCurve = Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);
        XrWidgets.ToggleRowHolder curveRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_curved, getString(R.string.quick_curve_title),
                initQuickCurve > 0
                        ? getString(R.string.quick_curve_sub_on, UiLabels.friendlyStrengthLabel(initQuickCurve, LocaleHelper.getActiveLocale(this)))
                        : getString(R.string.quick_curve_sub_off),
                initQuickCurve > 0, btnInlineOverlay,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    int next = checked ? Math.max(25, lastNonZeroCurveStrength) : 0;
                    applyGlobalCurvature(next, true);
                    Toast.makeText(this,
                            next > 0 ? getString(R.string.quick_curve_toast_on, next) : getString(R.string.quick_curve_toast_off),
                            Toast.LENGTH_SHORT).show();
                });
        qtCurveSwitch = curveRow.sw;
        qtCurveSub = curveRow.subTv;

        // 3. 3DoF Laser Pointer
        qtAirSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_pointer, getString(R.string.quick_air_title), getString(R.string.quick_air_sub),
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        // 4. Auto-Sleep
        qtAutoSleepSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_glasses, getString(R.string.quick_autosleep_title), getString(R.string.quick_autosleep_sub),
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        // 5. Hand-Gesture Lock
        qtHandSwitch = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_hand, getString(R.string.quick_hand_title), getString(R.string.quick_hand_sub),
                HandGestureHelper.isHandGesturesDisabled(this), null,
                (sw, checked) -> applyHandToggle(checked)).sw;

        // 6. Wired Display Mouse Forwarding (Root)
        XrWidgets.ToggleRowHolder wmRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_usb, getString(R.string.quick_wm_title), getString(R.string.quick_wm_sub),
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false), null,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                    refreshAllStatus();
                });
        qtWmHidSwitch = wmRow.sw;
        qtWmHidSub = wmRow.subTv;

        // 7. Hardware Bypass Charging (Root)
        int initBypassLim = Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80);
        XrWidgets.ToggleRowHolder bypassRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_bolt, getString(R.string.quick_bypass_title),
                getString(R.string.quick_bypass_sub_on, initBypassLim),
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true), null,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, checked);
                    syncService();
                    refreshAllStatus();
                });
        qtBypassSwitch = bypassRow.sw;
        qtBypassSub = bypassRow.subTv;

        // 8. Multi-Video Simultaneous Audio (Root)
        XrWidgets.ToggleRowHolder audioRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_audio, getString(R.string.quick_audio_title), getString(R.string.quick_audio_sub),
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true), null,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, checked);
                    syncService();
                    refreshAllStatus();
                });
        qtMultiAudioSwitch = audioRow.sw;
        qtMultiAudioSub = audioRow.subTv;

        // 9. Virtual Keyboard Boost & Swype (Root)
        boolean initVkbOn = Prefs.getBool(this, Prefs.KEY_VKB_BOOST, true);
        XrWidgets.ToggleRowHolder vkbQuickRow = XrWidgets.addToggleRow(this, card, true,
                R.drawable.ic_xr_keyboard, getString(R.string.quick_vkb_title),
                formatQuickVkbSubtitle(initVkbOn),
                initVkbOn, null,
                (sw, checked) -> {
                    if (blockIfNoRoot(sw, !checked)) return;
                    Prefs.putBool(this, Prefs.KEY_VKB_BOOST, checked);
                    syncService();
                    refreshAllStatus();
                });
        qtVkbSwitch = vkbQuickRow.sw;
        qtVkbSub = vkbQuickRow.subTv;

        page.addView(card);

        // Quick Actions (2x2 Spatial Action Grid)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.quick_sec_actions), null));
        LinearLayout actionRow1 = new LinearLayout(this);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnPreviewRing = XrWidgets.makeButton(this, getString(R.string.quick_act_preview_ring),
                R.drawable.ic_xr_dock, XrWidgets.BTN_TONAL, false);
        btnPreviewRing.setOnClickListener(v -> {
            AuraService.sendRingCmd(this, "SHOW", 0);
            selectPage(PAGE_CURVED, snapRingAnchor);
        });
        LinearLayout.LayoutParams a1l = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a1l.rightMargin = dp(12);
        actionRow1.addView(btnPreviewRing, a1l);

        TextView btnOpenOverlay = XrWidgets.makeButton(this, getString(R.string.quick_act_curved_overlay),
                R.drawable.ic_xr_layers, XrWidgets.BTN_SECONDARY, false);
        btnOpenOverlay.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        actionRow1.addView(btnOpenOverlay, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ar2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ar2lp.topMargin = dp(10);

        TextView btnRelockScreen = XrWidgets.makeButton(this, getString(R.string.quick_act_relock_screen),
                R.drawable.ic_xr_monitor, XrWidgets.BTN_SECONDARY, false);
        btnRelockScreen.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_CAL_WM_HID);
            Toast.makeText(this, getString(R.string.quick_act_relock_toast), Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams a2l = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a2l.rightMargin = dp(12);
        actionRow2.addView(btnRelockScreen, a2l);

        TextView btnPreviewTemple = XrWidgets.makeButton(this, getString(R.string.quick_act_preview_hud),
                R.drawable.ic_xr_glasses, XrWidgets.BTN_SECONDARY, false);
        btnPreviewTemple.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        actionRow2.addView(btnPreviewTemple, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(actionRow2, ar2lp);
        return page;
    }

    // =========================================================================
    // PAGE 2: REFRESH RATE
    // =========================================================================

    private LinearLayout buildRefreshPage() {
        LinearLayout page = makePageCanvas();
        hzHeaderChip = addPageHeader(page, getString(R.string.hz_title), getString(R.string.hz_subtitle));

        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.hz_sec_target), null));
        LinearLayout card1 = XrWidgets.makePrefCard(this);
        LinearLayout block1 = XrWidgets.makePrefBlock(this);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout txtCol = new LinearLayout(this);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = makeRowTitle(getString(R.string.hz_row_title));
        txtCol.addView(t1);
        hzModeDesc = makeRowSubtitle(getString(R.string.hz_desc_auto));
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
                this, new String[]{
                        getString(R.string.hz_seg_auto),
                        getString(R.string.hz_seg_60),
                        getString(R.string.hz_seg_72),
                        getString(R.string.hz_seg_90)
                },
                UiLabels.hzModeIndex(Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto")), false);
        hzSegBar.setOnSegmentSelectedListener((idx, label) -> applyRefreshMode(UiLabels.hzModeFromIndex(idx), true));
        block1.addView(hzSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card1.addView(block1);
        page.addView(card1);

        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.hz_sec_prefs), null));
        LinearLayout card2 = XrWidgets.makePrefCard(this);
        hzBootLockSwitch = XrWidgets.addToggleRow(this, card2, false, 0,
                getString(R.string.hz_boot_lock_title), getString(R.string.hz_boot_lock_sub),
                Prefs.getBool(this, Prefs.KEY_HZ_BOOT_LOCK, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_HZ_BOOT_LOCK, checked);
                    syncService();
                }).sw;

        XrWidgets.addInsetDivider(this, card2);
        XrWidgets.XrExpandableSection hzDiag = new XrWidgets.XrExpandableSection(
                this, getString(R.string.hz_diag_title), getString(R.string.hz_diag_sub), false);
        hzDiagText = XrWidgets.makeMonoDiagText(this, getString(R.string.hz_diag_default));
        hzDiag.getBody().addView(hzDiagText);
        card2.addView(hzDiag);
        page.addView(card2);

        return page;
    }

    // =========================================================================
    // PAGE 3: WIRED DISPLAY (LIVE SIGNAL + 2-COL EDID TABLE + USB MOUSE)
    // =========================================================================

    private LinearLayout buildWiredDisplayPage() {
        LinearLayout page = makePageCanvas();
        wiredHeaderChip = addPageHeader(page, getString(R.string.wired_title), getString(R.string.wired_subtitle));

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

        signalSubTv = makeRowSubtitle(UiLabels.wiredSignalSubtitle(false, true, LocaleHelper.getActiveLocale(this)));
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
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.wired_sec_edid), null));
        LinearLayout edidCard = XrWidgets.makePrefCard(this);
        LinearLayout edidBlock = XrWidgets.makePrefBlock(this);

        edidSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{getString(R.string.wired_edid_stock), getString(R.string.wired_edid_enhanced)},
                AuraService.dpinEdidEnhanced ? 1 : 0, false);
        edidSegBar.setOnSegmentSelectedListener((idx, label) -> {
            boolean wantEnhanced = (idx == 1);
            if (!AuraService.dpinCanSwitch && AuraService.isDaemonConnected) {
                Toast.makeText(this, getString(R.string.wired_edid_root_needed), Toast.LENGTH_LONG).show();
                return;
            }
            if (wantEnhanced == AuraService.dpinEdidEnhanced) return;
            openEdidSwitchDialog(wantEnhanced);
        });
        edidBlock.addView(edidSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        edidTableView = new EdidCompareTableView(this);
        LinearLayout.LayoutParams tblLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblLp.topMargin = dp(16);
        edidBlock.addView(edidTableView, tblLp);

        LinearLayout edidHelperRow = new LinearLayout(this);
        edidHelperRow.setOrientation(LinearLayout.HORIZONTAL);
        edidHelperRow.setGravity(Gravity.CENTER_VERTICAL);
        edidHelperRow.setPadding(0, dp(12), 0, 0);
        TextView helperCaption = new TextView(this);
        helperCaption.setText(getString(R.string.wired_edid_helper));
        helperCaption.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        helperCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        edidHelperRow.addView(helperCaption, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnReflashEdid = XrWidgets.makeButton(this, getString(R.string.wired_edid_reflash_btn), 0, XrWidgets.BTN_SECONDARY, true);
        btnReflashEdid.setOnClickListener(v -> openEdidSwitchDialog(true));
        btnReflashEdid.setVisibility(View.GONE);
        LinearLayout.LayoutParams rflp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rflp.leftMargin = dp(12);
        edidHelperRow.addView(btnReflashEdid, rflp);
        edidBlock.addView(edidHelperRow);

        edidSwitchStatusTv = new TextView(this);
        edidSwitchStatusTv.setTextColor(XrTheme.PRIMARY);
        edidSwitchStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        edidSwitchStatusTv.setPadding(0, dp(8), 0, 0);
        edidSwitchStatusTv.setVisibility(View.GONE);
        edidBlock.addView(edidSwitchStatusTv);

        edidCard.addView(edidBlock);
        page.addView(edidCard);

        // Card 2: Wired Screen Direct Mouse Forwarding
        LinearLayout wmSecHdr = XrWidgets.makeSectionHeader(this, getString(R.string.wired_sec_mouse), null);
        wiredMouseAnchor = wmSecHdr;
        page.addView(wmSecHdr);

        LinearLayout wmCard = XrWidgets.makePrefCard(this);
        dpinWmHidSwitch = XrWidgets.addToggleRow(this, wmCard, false, R.drawable.ic_xr_usb,
                getString(R.string.wired_mouse_title),
                getString(R.string.wired_mouse_sub),
                Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_WM_HID_ENABLED, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        wiredMouseSubControls = new LinearLayout(this);
        wiredMouseSubControls.setOrientation(LinearLayout.VERTICAL);
        XrWidgets.addInsetDivider(this, wiredMouseSubControls);

        wmHidStatusTv = new TextView(this);
        wmHidStatusTv.setTextColor(XrTheme.PRIMARY);
        wmHidStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        wmHidStatusTv.setPadding(dp(22), dp(12), dp(22), dp(2));
        wiredMouseSubControls.addView(wmHidStatusTv);

        LinearLayout modeBlock = XrWidgets.makePrefBlock(this);
        modeBlock.addView(makeRowTitle(getString(R.string.wired_mode_title)));
        TextView modeSub = makeRowSubtitle(getString(R.string.wired_mode_sub));
        LinearLayout.LayoutParams mslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mslp.bottomMargin = dp(12);
        modeBlock.addView(modeSub, mslp);

        wmModeSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{getString(R.string.wired_mode_abs_rec), getString(R.string.wired_mode_rel)},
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
        calText.addView(makeRowTitle(getString(R.string.wired_cal_title)));
        calText.addView(makeRowSubtitle(getString(R.string.wired_cal_sub)));
        calRow.addView(calText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCal = XrWidgets.makeButton(this, getString(R.string.wired_cal_btn), 0, XrWidgets.BTN_TONAL, true);
        btnCal.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_CAL_WM_HID);
            Toast.makeText(this, getString(R.string.wired_cal_toast), Toast.LENGTH_SHORT).show();
        });
        calRow.addView(btnCal);
        wiredMouseSubControls.addView(calRow);
        wmCard.addView(wiredMouseSubControls);
        page.addView(wmCard);

        // Collapsed Cable & Technical Details Drawer
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.wired_sec_tech), null));
        LinearLayout techCard = XrWidgets.makePrefCard(this);
        XrWidgets.XrExpandableSection techExp = new XrWidgets.XrExpandableSection(
                this, getString(R.string.wired_tech_title), getString(R.string.wired_tech_sub), false);
        techExp.getBody().addView(XrWidgets.makeMonoDiagText(this, getString(R.string.wired_tech_body)));
        techCard.addView(techExp);
        page.addView(techCard);

        return page;
    }

    // =========================================================================
    // PAGE 4: CURVED PANELS & SHARPNESS
    // =========================================================================

    private LinearLayout buildCurvedPage() {
        LinearLayout page = makePageCanvas();
        curveHeaderChip = addPageHeader(page, getString(R.string.curved_title), getString(R.string.curved_subtitle));

        // Card 1: Global Curvature + Corrected Top-Down Diagram
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.curved_sec_global), null));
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

        TextView visDesc = makeRowSubtitle(getString(R.string.curved_vis_desc));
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
        slHead.addView(makeRowTitle(getString(R.string.curved_strength_title)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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
        String[] presetLabels = {
                getString(R.string.curved_preset_0),
                getString(R.string.curved_preset_50),
                getString(R.string.curved_preset_100),
                getString(R.string.curved_preset_135)
        };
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
        aspBlock.addView(makeRowTitle(getString(R.string.curved_aspect_title)));
        TextView aspSub = makeRowSubtitle(getString(R.string.curved_aspect_sub));
        LinearLayout.LayoutParams aslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aslp.bottomMargin = dp(12);
        aspBlock.addView(aspSub, aslp);

        curveAspectBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{
                        getString(R.string.curved_aspect_uw),
                        getString(R.string.curved_aspect_16_10),
                        getString(R.string.curved_aspect_all)
                },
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
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.curved_sec_sharpness), null));
        LinearLayout card2 = XrWidgets.makePrefCard(this);
        LinearLayout ssBlock = XrWidgets.makePrefBlock(this);

        LinearLayout ssHdr = new LinearLayout(this);
        ssHdr.setOrientation(LinearLayout.HORIZONTAL);
        ssHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout ssTitleCol = new LinearLayout(this);
        ssTitleCol.setOrientation(LinearLayout.VERTICAL);
        ssTitleCol.addView(makeRowTitle(getString(R.string.curved_sharpness_title)));
        TextView ssSub = makeRowSubtitle(getString(R.string.curved_sharpness_sub));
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
                this, new String[]{
                        getString(R.string.sharpness_10),
                        getString(R.string.sharpness_15),
                        getString(R.string.sharpness_20),
                        getString(R.string.sharpness_30)
                },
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
            Toast.makeText(this, getString(R.string.sharpness_toast, ss), Toast.LENGTH_SHORT).show();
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
        ovTxt.addView(makeRowTitle(getString(R.string.curved_overlay_row_title)));
        ovTxt.addView(makeRowSubtitle(getString(R.string.curved_overlay_row_sub)));
        ovRow.addView(ovTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnOv = XrWidgets.makeButton(this, getString(R.string.common_open_overlay), 0, XrWidgets.BTN_TONAL, true);
        btnOv.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_SHOW_CURVE_PANEL));
        ovRow.addView(btnOv);
        card2.addView(ovRow);
        page.addView(card2);

        // Card 3: Direct Spatial Snapping & Near Arm's-Reach 3-Panel Carry-Along Snapping Ring
        TextView btnPreviewRingHdr = XrWidgets.makeButton(this, getString(R.string.snap_btn_preview_ring),
                R.drawable.ic_xr_dock, XrWidgets.BTN_TONAL, true);
        btnPreviewRingHdr.setOnClickListener(v -> AuraService.sendRingCmd(this, "SHOW", 0));
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.snap_sec_title), btnPreviewRingHdr));

        LinearLayout snapCard = XrWidgets.makePrefCard(this);
        snapRingAnchor = snapCard;
        boolean initRingEn = Prefs.getBool(this, Prefs.KEY_RING_EN, true);
        int initRingDist = Math.max(34, Math.min(72, Prefs.getInt(this, Prefs.KEY_RING_DIST_CM, 46)));
        boolean initSnapEn = Prefs.getBool(this, Prefs.KEY_SNAP_EN, true);
        int initSnapGap = Math.max(1, Math.min(8, Prefs.getInt(this, Prefs.KEY_SNAP_GAP_CM, 3)));

        ringEnSwitch = XrWidgets.addToggleRow(this, snapCard, false, 0,
                getString(R.string.snap_ring_en_title),
                getString(R.string.snap_ring_en_sub),
                initRingEn, null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_RING_EN, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        ringSubControls = new LinearLayout(this);
        ringSubControls.setOrientation(LinearLayout.VERTICAL);

        XrWidgets.addInsetDivider(this, ringSubControls);
        LinearLayout ringDistBlock = XrWidgets.makePrefBlock(this);
        LinearLayout rdHdr = new LinearLayout(this);
        rdHdr.setOrientation(LinearLayout.HORIZONTAL);
        rdHdr.setGravity(Gravity.CENTER_VERTICAL);
        rdHdr.addView(makeRowTitle(getString(R.string.snap_ring_dist_title)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ringZoneChip = new XrWidgets.XrStatusChip(this);
        LinearLayout.LayoutParams zclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zclp.rightMargin = dp(10);
        rdHdr.addView(ringZoneChip, zclp);

        ringDistValTv = new TextView(this);
        ringDistValTv.setText(String.format(Locale.US, "%.2f m", initRingDist / 100f));
        ringDistValTv.setTextColor(XrTheme.OK_FG);
        ringDistValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        ringDistValTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        rdHdr.addView(ringDistValTv);
        ringDistBlock.addView(rdHdr);

        ringDistSlider = new XrWidgets.XrSlider(this);
        ringDistSlider.configure(34, 72, 2, initRingDist, 38, 46, 56, 68);
        ringDistSlider.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
            @Override
            public void onValueChanged(XrWidgets.XrSlider slider, int v, boolean fromUser) {
                if (fromUser) userDraggingRingSlider = true;
                updateRingDistReadout(v);
                if (fromUser) {
                    long now = System.currentTimeMillis();
                    if (now - lastRingSliderSyncMs >= 80L) {
                        lastRingSliderSyncMs = now;
                        Prefs.putInt(MainActivity.this, Prefs.KEY_RING_DIST_CM, v);
                        syncService();
                    }
                }
            }

            @Override
            public void onTrackingStopped(XrWidgets.XrSlider slider, int v) {
                userDraggingRingSlider = false;
                Prefs.putInt(MainActivity.this, Prefs.KEY_RING_DIST_CM, v);
                updateRingDistReadout(v);
                syncService();
            }
        });
        ringDistBlock.addView(ringDistSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Active 3-slot strip (Left / Center / Right) + Recenter / Release all
        LinearLayout slotsHdr = new LinearLayout(this);
        slotsHdr.setOrientation(LinearLayout.HORIZONTAL);
        slotsHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rshlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rshlp.topMargin = dp(12);
        rshlp.bottomMargin = dp(8);

        TextView slotsLbl = makeRowSubtitle(getString(R.string.snap_ring_slots_label));
        slotsHdr.addView(slotsLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnRingRecenter = XrWidgets.makeButton(this, getString(R.string.snap_btn_recenter_ring),
                0, XrWidgets.BTN_SECONDARY, true);
        btnRingRecenter.setOnClickListener(v -> AuraService.sendRingCmd(this, "RECENTER", 0));
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rclp.rightMargin = dp(8);
        slotsHdr.addView(btnRingRecenter, rclp);

        btnRingClear = XrWidgets.makeButton(this, getString(R.string.snap_btn_clear_ring),
                0, XrWidgets.BTN_SECONDARY, true);
        btnRingClear.setOnClickListener(v -> AuraService.sendRingCmd(this, "CLEAR", 0));
        slotsHdr.addView(btnRingClear);
        ringDistBlock.addView(slotsHdr, rshlp);

        LinearLayout slotsRow = new LinearLayout(this);
        slotsRow.setOrientation(LinearLayout.HORIZONTAL);
        final int[] slotTags = {R.string.snap_slot_left, R.string.snap_slot_center, R.string.snap_slot_right};
        for (int i = 0; i < 3; i++) {
            final int slotIdx = i;
            LinearLayout sc = new LinearLayout(this);
            sc.setOrientation(LinearLayout.VERTICAL);
            sc.setGravity(Gravity.CENTER);
            sc.setPadding(dp(10), dp(10), dp(10), dp(10));
            sc.setClickable(true);
            sc.setFocusable(true);

            TextView tagTv = new TextView(this);
            tagTv.setText(getString(slotTags[i]));
            tagTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tagTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tagTv.setSingleLine(true);
            sc.addView(tagTv);

            TextView appTv = new TextView(this);
            appTv.setText(getString(R.string.snap_slot_empty));
            appTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            appTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            appTv.setSingleLine(true);
            appTv.setEllipsize(TextUtils.TruncateAt.END);
            appTv.setPadding(0, dp(3), 0, 0);
            sc.addView(appTv);

            sc.setOnClickListener(v -> {
                int[] tids = AuraService.getRingTidsSnapshot();
                if (slotIdx < tids.length && tids[slotIdx] > 0) {
                    AuraService.sendRingCmd(this, "REM", tids[slotIdx]);
                } else {
                    AuraService.sendRingCmd(this, "SHOW", 0);
                }
            });

            ringSlotCards[i] = sc;
            ringSlotTagTvs[i] = tagTv;
            ringSlotAppTvs[i] = appTv;
            LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(0, dp(60), 1f);
            if (i < 2) sclp.rightMargin = dp(8);
            slotsRow.addView(sc, sclp);
        }
        ringDistBlock.addView(slotsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ringSubControls.addView(ringDistBlock);
        snapCard.addView(ringSubControls);

        snapFarSwitch = XrWidgets.addToggleRow(this, snapCard, true, 0,
                getString(R.string.snap_far_en_title),
                getString(R.string.snap_far_en_sub),
                initSnapEn, null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_SNAP_EN, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        XrWidgets.addInsetDivider(this, snapCard);
        LinearLayout gapBlock = XrWidgets.makePrefBlock(this);
        LinearLayout gapRow = new LinearLayout(this);
        gapRow.setOrientation(LinearLayout.HORIZONTAL);
        gapRow.setGravity(Gravity.CENTER_VERTICAL);
        gapRow.addView(makeRowTitle(getString(R.string.snap_gap_title)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final int[] gapVals = {2, 3, 5};
        int initGapIdx = initSnapGap <= 2 ? 0 : (initSnapGap >= 5 ? 2 : 1);
        snapGapSegBar = new XrWidgets.XrSegmentedBar(
                this,
                new String[]{
                        getString(R.string.dock_gap_tight),
                        getString(R.string.dock_gap_std),
                        getString(R.string.dock_gap_airy)
                },
                initGapIdx, true);
        snapGapSegBar.setOnSegmentSelectedListener((idx, label) -> {
            snapGapSegBar.setSelectedIndex(idx);
            Prefs.putInt(this, Prefs.KEY_SNAP_GAP_CM, gapVals[Math.max(0, Math.min(2, idx))]);
            syncService();
        });
        gapRow.addView(snapGapSegBar);
        gapBlock.addView(gapRow);
        snapCard.addView(gapBlock);
        page.addView(snapCard);

        updateRingDistReadout(initRingDist);
        refreshSnappingRingUi();

        // Card 4: Per-Window Independent Settings (Real 40dp Native App Icons, Zero Task #)
        TextView btnRefWin = XrWidgets.makeButton(this, getString(R.string.curved_refresh_windows), R.drawable.ic_xr_refresh, XrWidgets.BTN_SECONDARY, true);
        btnRefWin.setOnClickListener(v -> AuraService.requestPanelState(this));
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.curved_sec_windows), btnRefWin));

        LinearLayout card3 = XrWidgets.makePrefCard(this);
        windowListContainer = new LinearLayout(this);
        windowListContainer.setOrientation(LinearLayout.VERTICAL);
        card3.addView(windowListContainer);

        XrWidgets.addInsetDivider(this, card3);
        XrWidgets.XrExpandableSection curvedDiag = new XrWidgets.XrExpandableSection(
                this, getString(R.string.curved_diag_title), getString(R.string.curved_diag_sub), false);
        curvedDiagText = XrWidgets.makeMonoDiagText(this, getString(R.string.curved_diag_default));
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
        pointerHeaderChip = addPageHeader(page, getString(R.string.ptr_title), getString(R.string.ptr_subtitle));

        // Card 1: Laser Pointer
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.ptr_sec_laser), null));
        LinearLayout cardLaser = XrWidgets.makePrefCard(this);
        ptrAirSwitch = XrWidgets.addToggleRow(this, cardLaser, false, 0,
                getString(R.string.quick_air_title), getString(R.string.quick_air_sub),
                Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        XrWidgets.addToggleRow(this, cardLaser, true, 0,
                getString(R.string.ptr_beam_title), getString(R.string.ptr_beam_sub),
                Prefs.getBool(this, Prefs.KEY_LASER_BEAM, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_LASER_BEAM, c); syncService(); });

        XrWidgets.addToggleRow(this, cardLaser, true, 0,
                getString(R.string.ptr_fov_title), getString(R.string.ptr_fov_sub),
                Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, c); syncService(); });

        addSliderBlock(cardLaser, true, getString(R.string.ptr_sens_title), 40, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f) * 100f),
                new int[]{100, 150, 200}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_AIR_SENS, v / 100f); syncService(); });

        ptrAutoSleepSwitch = XrWidgets.addToggleRow(this, cardLaser, true, 0,
                getString(R.string.quick_autosleep_title), getString(R.string.quick_autosleep_sub),
                Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, c); syncService(); refreshAllStatus(); }).sw;

        XrWidgets.addInsetDivider(this, cardLaser);
        XrWidgets.XrExpandableSection advLaser = new XrWidgets.XrExpandableSection(
                this, getString(R.string.ptr_adv_laser_title), getString(R.string.ptr_adv_laser_sub), false);
        LinearLayout alBody = advLaser.getBody();
        addSliderBlock(alBody, false, getString(R.string.ptr_fov_scale_title), 60, 105, 1,
                Prefs.getInt(this, Prefs.KEY_SF_FOV_SCALE, 88), new int[]{80, 88, 100}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, v); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                getString(R.string.ptr_walk_sleep_title), getString(R.string.ptr_walk_sleep_sub),
                Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                getString(R.string.ptr_clutch_title), getString(R.string.ptr_clutch_sub),
                Prefs.getBool(this, Prefs.KEY_TOUCH_CLUTCH, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_TOUCH_CLUTCH, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                getString(R.string.ptr_inv_x_title), null,
                Prefs.getBool(this, Prefs.KEY_INVERT_X, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_X, c); syncService(); });
        XrWidgets.addToggleRow(this, alBody, true, 0,
                getString(R.string.ptr_inv_y_title), null,
                Prefs.getBool(this, Prefs.KEY_INVERT_Y, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_Y, c); syncService(); });
        cardLaser.addView(advLaser);
        page.addView(cardLaser);

        // Card 2: Touchpad & Haptics
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.ptr_sec_touch), null));
        LinearLayout cardTouch = XrWidgets.makePrefCard(this);
        XrWidgets.addToggleRow(this, cardTouch, false, 0,
                getString(R.string.ptr_haptics_title), getString(R.string.ptr_haptics_sub),
                Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, c); syncService(); });

        TextView btnTestHap = XrWidgets.makeButton(this, getString(R.string.ptr_haptics_test), 0, XrWidgets.BTN_SECONDARY, true);
        btnTestHap.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_TEST_HAPTIC));
        addSliderBlock(cardTouch, true, getString(R.string.ptr_haptics_strength), 10, 100, 1,
                Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75), new int[]{25, 50, 75, 100}, btnTestHap,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, v); syncService(); });

        XrWidgets.addToggleRow(this, cardTouch, true, 0,
                getString(R.string.ptr_force_title), getString(R.string.ptr_force_sub),
                Prefs.getBool(this, Prefs.KEY_FORCE_PRESS, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, c); syncService(); });

        XrWidgets.addToggleRow(this, cardTouch, true, 0,
                getString(R.string.ptr_roll_zoom_title), getString(R.string.ptr_roll_zoom_sub),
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
        int initTh = Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200);
        livePressValTv = makeMeterStat(getString(R.string.ptr_press_live, 0));
        peakPressValTv = makeMeterStat(getString(R.string.ptr_press_peak, 0));
        threshPressValTv = makeMeterStat(getString(R.string.ptr_press_thresh, initTh));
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

        TextView btnResetPeak = XrWidgets.makeButton(this, getString(R.string.ptr_press_reset), 0, XrWidgets.BTN_OUTLINED, true);
        btnResetPeak.setOnClickListener(v -> {
            AuraService.peakPressure = 0;
            refreshAllStatus();
        });
        pWell.addView(btnResetPeak);
        LinearLayout.LayoutParams pwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwlp.bottomMargin = dp(12);
        pressBlock.addView(pWell, pwlp);

        TextView pressHintTv = makeRowSubtitle(getString(R.string.ptr_press_hint));
        pressHintTv.setSingleLine(false);
        pressHintTv.setPadding(0, 0, 0, dp(10));
        pressBlock.addView(pressHintTv);

        LinearLayout thHdr = new LinearLayout(this);
        thHdr.setOrientation(LinearLayout.HORIZONTAL);
        thHdr.addView(makeRowTitle(getString(R.string.ptr_force_thresh_title)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView thValTv = new TextView(this);
        thValTv.setText(formatForceThreshLabel(initTh));
        thValTv.setTextColor(XrTheme.PRIMARY);
        thValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        thValTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        thHdr.addView(thValTv);
        pressBlock.addView(thHdr);

        XrWidgets.XrSlider thSlider = new XrWidgets.XrSlider(this);
        thSlider.configure(800, 15000, 100, initTh, 3200, 6000, 10000);
        thSlider.setOnValueChangeListener((s, v, fromUser) -> {
            thValTv.setText(formatForceThreshLabel(v));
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
        handBlock.addView(makeRowTitle(getString(R.string.ptr_handed_title)));
        TextView handSub = makeRowSubtitle(getString(R.string.ptr_handed_sub));
        LinearLayout.LayoutParams hslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hslp.bottomMargin = dp(12);
        handBlock.addView(handSub, hslp);
        XrWidgets.XrSegmentedBar handBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{getString(R.string.ptr_handed_right), getString(R.string.ptr_handed_left)},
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
                this, getString(R.string.ptr_pad_adv_title), getString(R.string.ptr_pad_adv_sub), false);
        LinearLayout pb = padAdv.getBody();
        XrWidgets.addToggleRow(this, pb, false, 0,
                getString(R.string.ptr_custom_pad_title), getString(R.string.ptr_custom_pad_sub),
                Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                getString(R.string.ptr_v2_scroll_title), getString(R.string.ptr_v2_scroll_sub),
                Prefs.getBool(this, Prefs.KEY_INPUT_V2, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INPUT_V2, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                getString(R.string.ptr_inertia_title), getString(R.string.ptr_inertia_sub),
                Prefs.getBool(this, Prefs.KEY_SCROLL_INERTIA, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SCROLL_INERTIA, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                getString(R.string.ptr_inv_scroll_title), null,
                Prefs.getBool(this, Prefs.KEY_INVERT_SCROLL, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_INVERT_SCROLL, c); syncService(); });
        addSliderBlock(pb, true, getString(R.string.ptr_deadzone_title), 0, 22, 1,
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10), new int[]{10}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_EDGE_DEADZONE, v); syncService(); });
        addSliderBlock(pb, true, getString(R.string.ptr_scroll_speed_title), 30, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_SCROLL_SENS, 1.0f) * 100f), new int[]{100}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_SCROLL_SENS, v / 100f); syncService(); });
        addSliderBlock(pb, true, getString(R.string.ptr_pad_speed_title), 30, 250, 1,
                Math.round(Prefs.getFloat(this, Prefs.KEY_PAD_SENS, 1.15f) * 100f), new int[]{115}, null,
                v -> String.format(Locale.US, "%.2f×", v / 100f),
                v -> { Prefs.putFloat(this, Prefs.KEY_PAD_SENS, v / 100f); syncService(); });
        TextView btnPrevPad = XrWidgets.makeButton(this, getString(R.string.common_preview), 0, XrWidgets.BTN_SECONDARY, true);
        btnPrevPad.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_TOUCHPAD));
        XrWidgets.addToggleRow(this, pb, true, 0,
                getString(R.string.ptr_overlay_title), getString(R.string.ptr_overlay_sub),
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true), btnPrevPad,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_SHOW_OVERLAY, c); syncService(); });
        XrWidgets.addToggleRow(this, pb, true, 0,
                getString(R.string.ptr_overlay_always_title), getString(R.string.ptr_overlay_always_sub),
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_OVERLAY_ALWAYS, c); syncService(); });
        addSliderBlock(pb, true, getString(R.string.ptr_overlay_alpha_title), 20, 95, 1,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58), new int[]{58}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_ALPHA, v); syncService(); });
        int defaultOverlayX = Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true) ? 50 : 82;
        addSliderBlock(pb, true, getString(R.string.ptr_overlay_x_title), 15, 85, 1,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_X_PCT, defaultOverlayX), new int[]{20, 50, 80}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_X_PCT, v); syncService(); });
        addSliderBlock(pb, true, getString(R.string.ptr_overlay_y_title), 15, 92, 1,
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 82), new int[]{25, 55, 82}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_OVERLAY_Y_PCT, v); syncService(); });
        cardTouch.addView(padAdv);
        page.addView(cardTouch);

        // Card 3: Gestures & Temple HUD
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.ptr_sec_gestures), null));
        LinearLayout cardGest = XrWidgets.makePrefCard(this);
        ptrHandSwitch = XrWidgets.addToggleRow(this, cardGest, false, R.drawable.ic_xr_hand,
                getString(R.string.quick_hand_title), getString(R.string.ptr_hand_lock_sub),
                HandGestureHelper.isHandGesturesDisabled(this), null,
                (sw, checked) -> applyHandToggle(checked)).sw;

        XrWidgets.addToggleRow(this, cardGest, true, 0,
                getString(R.string.ptr_clap_title), getString(R.string.ptr_clap_sub),
                Prefs.getBool(this, Prefs.KEY_CLAP_TOGGLE, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, c); syncService(); });

        XrWidgets.addToggleRow(this, cardGest, true, R.drawable.ic_xr_glasses,
                getString(R.string.ptr_temple_title), getString(R.string.ptr_temple_sub),
                Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_TEMPLE_HUD, c); syncService(); });

        XrWidgets.addInsetDivider(this, cardGest);
        LinearLayout dimBlock = XrWidgets.makePrefBlock(this);
        LinearLayout dimHdr = new LinearLayout(this);
        dimHdr.setOrientation(LinearLayout.HORIZONTAL);
        dimHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout dimTextCol = new LinearLayout(this);
        dimTextCol.setOrientation(LinearLayout.VERTICAL);
        dimTextCol.addView(makeRowTitle(getString(R.string.ptr_dim_levels_title)));
        TextView dimFixedSub = makeRowSubtitle(getString(R.string.ptr_dim_fixed_desc));
        dimFixedSub.setSingleLine(false);
        dimTextCol.addView(dimFixedSub);
        LinearLayout.LayoutParams dtlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dtlp.rightMargin = dp(12);
        dimHdr.addView(dimTextCol, dtlp);
        TextView btnPrevHud = XrWidgets.makeButton(this, getString(R.string.ptr_dim_preview), 0, XrWidgets.BTN_SECONDARY, true);
        btnPrevHud.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_PREVIEW_HUD));
        dimHdr.addView(btnPrevHud);
        dimBlock.addView(dimHdr);
        cardGest.addView(dimBlock);
        page.addView(cardGest);

        // Card 4: Virtual Keyboard & Swype (PR #24)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.vkb_sec_title), null));
        LinearLayout cardVkb = XrWidgets.makePrefCard(this);
        vkbBoostSwitch = XrWidgets.addToggleRow(this, cardVkb, false, R.drawable.ic_xr_keyboard,
                getString(R.string.vkb_boost_title), getString(R.string.vkb_boost_sub),
                Prefs.getBool(this, Prefs.KEY_VKB_BOOST, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_VKB_BOOST, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        vkbSubControls = new LinearLayout(this);
        vkbSubControls.setOrientation(LinearLayout.VERTICAL);
        addSliderBlock(vkbSubControls, true, getString(R.string.vkb_scale_title), 100, 160, 5,
                Prefs.getInt(this, Prefs.KEY_VKB_SCALE, 135), new int[]{100, 120, 135, 150}, null,
                v -> v + "%",
                v -> {
                    Prefs.putInt(this, Prefs.KEY_VKB_SCALE, v);
                    syncService();
                    refreshAllStatus();
                });
        addSliderBlock(vkbSubControls, true, getString(R.string.vkb_y_title), -15, 25, 1,
                Prefs.getInt(this, Prefs.KEY_VKB_Y_CM, 10), new int[]{0, 10, 20}, null,
                this::formatSignedCm,
                v -> {
                    Prefs.putInt(this, Prefs.KEY_VKB_Y_CM, v);
                    syncService();
                    refreshAllStatus();
                });
        addSliderBlock(vkbSubControls, true, getString(R.string.vkb_z_title), -25, 20, 1,
                Prefs.getInt(this, Prefs.KEY_VKB_Z_CM, -8), new int[]{-15, -8, 0, 10}, null,
                this::formatVkbDistanceCm,
                v -> {
                    Prefs.putInt(this, Prefs.KEY_VKB_Z_CM, v);
                    syncService();
                });
        cardVkb.addView(vkbSubControls);

        vkbSwypeSwitch = XrWidgets.addToggleRow(this, cardVkb, true, 0,
                getString(R.string.vkb_swype_title), getString(R.string.vkb_swype_sub),
                Prefs.getBool(this, Prefs.KEY_VKB_SWYPE, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_VKB_SWYPE, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;
        page.addView(cardVkb);

        // Card 5: Near-Field 2-Finger Direct Touch (PR #26)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.poke_sec_title), null));
        LinearLayout cardPoke = XrWidgets.makePrefCard(this);
        pokeEnSwitch = XrWidgets.addToggleRow(this, cardPoke, false, R.drawable.ic_xr_hand,
                getString(R.string.poke_en_title), getString(R.string.poke_en_sub),
                Prefs.getBool(this, Prefs.KEY_POKE_EN, true), null,
                (sw, checked) -> {
                    Prefs.putBool(this, Prefs.KEY_POKE_EN, checked);
                    syncService();
                    refreshAllStatus();
                }).sw;

        pokeSubControls = new LinearLayout(this);
        pokeSubControls.setOrientation(LinearLayout.VERTICAL);
        addSliderBlock(pokeSubControls, true, getString(R.string.poke_min_dist_title), 28, 75, 1,
                Prefs.getInt(this, Prefs.KEY_POKE_MIN_DIST_CM, 32), new int[]{32, 45, 60, 75}, null,
                v -> getString(R.string.poke_cm_fmt, v),
                v -> {
                    Prefs.putInt(this, Prefs.KEY_POKE_MIN_DIST_CM, v);
                    syncService();
                });
        addSliderBlock(pokeSubControls, true, getString(R.string.poke_hover_title), 5, 14, 1,
                Prefs.getInt(this, Prefs.KEY_POKE_HOVER_CM, 9), new int[]{5, 9, 12}, null,
                v -> getString(R.string.poke_cm_fmt, v),
                v -> {
                    Prefs.putInt(this, Prefs.KEY_POKE_HOVER_CM, v);
                    syncService();
                });
        cardPoke.addView(pokeSubControls);

        TextView pokeFootnote = new TextView(this);
        pokeFootnote.setText(getString(R.string.poke_reload_note));
        pokeFootnote.setTextColor(XrTheme.ON_SURFACE_MUTED);
        pokeFootnote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pokeFootnote.setPadding(dp(22), dp(2), dp(22), dp(16));
        cardPoke.addView(pokeFootnote);
        page.addView(cardPoke);

        // Card 6: Clean 1-Row Cross-Link to Wired Display Mouse Controls
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.ptr_sec_cross), null));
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
        linkTxt.addView(makeRowTitle(getString(R.string.quick_wm_title)));
        ptrWiredMouseSub = makeRowSubtitle(getString(R.string.ptr_wired_link_off));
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
    // PAGE 6: SYSTEM & OTA GUARDIAN
    // =========================================================================

    private LinearLayout buildSystemPage() {
        LinearLayout page = makePageCanvas();
        sysHeaderChip = addPageHeader(page, getString(R.string.sys_title), getString(R.string.sys_subtitle));

        // Card 1: System Update Root Guard
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_ota), null));
        LinearLayout otaCard = XrWidgets.makePrefCard(this);
        LinearLayout otaPad = XrWidgets.makePrefBlock(this);

        LinearLayout slotGrid = new LinearLayout(this);
        slotGrid.setOrientation(LinearLayout.HORIZONTAL);

        // Current System Box
        LinearLayout slotABox = makeSlotWell();
        LinearLayout slotATop = new LinearLayout(this);
        slotATop.setOrientation(LinearLayout.HORIZONTAL);
        slotATop.setGravity(Gravity.CENTER_VERTICAL);
        TextView slotATitle = makeRowTitle(getString(R.string.sys_slot_cur_title));
        slotATitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        slotATop.addView(slotATitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        slotAChip = new XrWidgets.XrStatusChip(this);
        slotATop.addView(slotAChip);
        slotABox.addView(slotATop);
        slotAMetaTv = makeRowSubtitle(getString(R.string.sys_slot_cur_loading));
        slotAMetaTv.setSingleLine(false);
        slotAMetaTv.setPadding(0, dp(8), 0, 0);
        slotABox.addView(slotAMetaTv);

        // Staged System Update Box
        LinearLayout slotBBox = makeSlotWell();
        LinearLayout slotBTop = new LinearLayout(this);
        slotBTop.setOrientation(LinearLayout.HORIZONTAL);
        slotBTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView slotBTitle = makeRowTitle(getString(R.string.sys_slot_next_title));
        slotBTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        slotBTop.addView(slotBTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        slotBChip = new XrWidgets.XrStatusChip(this);
        slotBTop.addView(slotBChip);
        slotBBox.addView(slotBTop);
        slotBMetaTv = makeRowSubtitle(getString(R.string.sys_slot_next_uptodate_desc));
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
        btnOtaPrepare = XrWidgets.makeButton(this, getString(R.string.sys_ota_btn_prepare),
                R.drawable.ic_xr_shield, XrWidgets.BTN_PRIMARY, false);
        btnOtaPrepare.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_OTA_PREPARE));
        addSpacedView(otaBtns, btnOtaPrepare, 12);

        btnOtaReboot = XrWidgets.makeButton(this, getString(R.string.sys_ota_btn_reboot),
                R.drawable.ic_xr_restart, XrWidgets.BTN_SECONDARY, false);
        btnOtaReboot.setOnClickListener(v -> showOtaRebootDialog(false));
        otaBtns.addView(btnOtaReboot);
        otaPad.addView(otaBtns);

        otaCard.addView(otaPad);
        page.addView(otaCard);

        // Card 2: Appearance & Language (Android 14 Native Per-App Locale)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_appearance), null));
        LinearLayout langCard = XrWidgets.makePrefCard(this);
        LinearLayout langBlock = XrWidgets.makePrefBlock(this);
        langBlock.addView(makeRowTitle(getString(R.string.sys_lang_title)));
        TextView langSub = makeRowSubtitle(getString(R.string.sys_lang_sub));
        langSub.setSingleLine(false);
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lslp.bottomMargin = dp(12);
        langBlock.addView(langSub, lslp);

        langSegBar = new XrWidgets.XrSegmentedBar(
                this, new String[]{
                        getString(R.string.sys_lang_system),
                        getString(R.string.sys_lang_en),
                        getString(R.string.sys_lang_zh)
                },
                LocaleHelper.languageSegmentIndex(this), false);
        langSegBar.setOnSegmentSelectedListener((idx, label) -> {
            langSegBar.setSelectedIndex(idx);
            String targetLang = LocaleHelper.languageFromSegmentIndex(idx);
            LocaleHelper.applyLanguage(this, targetLang);
            sendServiceAction(AuraService.ACTION_REFRESH_LOCALE);
        });
        langBlock.addView(langSegBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        langCard.addView(langBlock);
        page.addView(langCard);

        // Card 3: Power & Audio
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_power), null));
        LinearLayout powerCard = XrWidgets.makePrefCard(this);
        bypassLiveChip = new XrWidgets.XrStatusChip(this);
        bypassLiveChip.setVisibility(View.GONE);
        sysBypassSwitch = XrWidgets.addToggleRow(this, powerCard, false, R.drawable.ic_xr_bolt,
                getString(R.string.quick_bypass_title), getString(R.string.sys_bypass_sub),
                Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true), bypassLiveChip,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_BYPASS_CHARGING, c); syncService(); refreshAllStatus(); }).sw;

        addSliderBlock(powerCard, true, getString(R.string.sys_bypass_limit_title), 50, 95, 1,
                Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80), new int[]{60, 70, 80, 90}, null,
                v -> v + "%", v -> { Prefs.putInt(this, Prefs.KEY_BYPASS_LIMIT, v); syncService(); refreshAllStatus(); });

        sysMultiAudioSwitch = XrWidgets.addToggleRow(this, powerCard, true, R.drawable.ic_xr_audio,
                getString(R.string.sys_multi_audio_title), getString(R.string.sys_multi_audio_sub),
                Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true), null,
                (sw, c) -> { Prefs.putBool(this, Prefs.KEY_MULTI_AUDIO, c); syncService(); refreshAllStatus(); }).sw;
        page.addView(powerCard);

        // Card 4: 5-Row Decoupled Feature Module Health
        TextView btnRefMod = XrWidgets.makeButton(this, getString(R.string.common_refresh), R.drawable.ic_xr_refresh, XrWidgets.BTN_SECONDARY, true);
        btnRefMod.setOnClickListener(v -> {
            sendServiceAction(AuraService.ACTION_OTA_STATUS);
            sendServiceAction(AuraService.ACTION_DPIN_STATUS);
            Toast.makeText(this, getString(R.string.sys_modules_refresh_toast), Toast.LENGTH_SHORT).show();
        });
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_modules), btnRefMod));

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

        Object[] r1 = addModuleHealthRow(modCard, false, getString(R.string.sys_mod_hz_title), getString(R.string.sys_mod_hz_sub));
        modHzSubTv = (TextView) r1[0]; modHzChip = (XrWidgets.XrStatusChip) r1[1];
        Object[] r2 = addModuleHealthRow(modCard, true, getString(R.string.sys_mod_dpin_title), getString(R.string.sys_mod_dpin_sub));
        modDpinSubTv = (TextView) r2[0]; modDpinChip = (XrWidgets.XrStatusChip) r2[1];
        Object[] r3 = addModuleHealthRow(modCard, true, getString(R.string.sys_mod_curved_title), getString(R.string.sys_mod_curved_sub));
        modCurvedSubTv = (TextView) r3[0]; modCurvedChip = (XrWidgets.XrStatusChip) r3[1];
        Object[] r4 = addModuleHealthRow(modCard, true, getString(R.string.sys_mod_input_title), getString(R.string.sys_mod_input_sub));
        modInputSubTv = (TextView) r4[0]; modInputChip = (XrWidgets.XrStatusChip) r4[1];
        Object[] r5 = addModuleHealthRow(modCard, true, getString(R.string.sys_mod_core_title), getString(R.string.sys_mod_core_sub));
        modCoreSubTv = (TextView) r5[0]; modCoreChip = (XrWidgets.XrStatusChip) r5[1];
        page.addView(modCard);

        // Card 5: PC-Free Software Self-Update
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_update), null));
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
        selfUpdateSubTv = makeRowSubtitle(getString(R.string.sys_update_default_sub));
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

        btnCheckUpdate = XrWidgets.makeButton(this, getString(R.string.sys_update_btn_check), 0, XrWidgets.BTN_SECONDARY, true);
        btnCheckUpdate.setOnClickListener(v -> sendServiceAction(AuraService.ACTION_CHECK_RELEASE));
        addSpacedView(updRow, btnCheckUpdate, 10);

        btnInstallUpdate = XrWidgets.makeButton(this, getString(R.string.sys_update_btn_install), 0, XrWidgets.BTN_TONAL, true);
        btnInstallUpdate.setOnClickListener(v -> showSelfUpdateDialog());
        updRow.addView(btnInstallUpdate);

        btnPostUpdateReboot = XrWidgets.makeButton(this, getString(R.string.sys_update_btn_reboot), 0, XrWidgets.BTN_PRIMARY, true);
        btnPostUpdateReboot.setVisibility(View.GONE);
        btnPostUpdateReboot.setOnClickListener(v -> showOtaRebootDialog(true));
        LinearLayout.LayoutParams prbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prbLp.leftMargin = dp(10);
        updRow.addView(btnPostUpdateReboot, prbLp);

        updCard.addView(updRow);
        page.addView(updCard);

        // Card 6: Collapsed Diagnostics & Permissions Drawer (Sole home for technical IDs!)
        page.addView(XrWidgets.makeSectionHeader(this, getString(R.string.sys_sec_diag), null));
        LinearLayout diagCard = XrWidgets.makePrefCard(this);
        diagExpandable = new XrWidgets.XrExpandableSection(
                this, getString(R.string.sys_diag_title), getString(R.string.sys_diag_sub), true);
        LinearLayout db = diagExpandable.getBody();

        // 2x2 Permission Grid
        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        permRow1.setPadding(dp(22), dp(16), dp(22), dp(8));
        permDaemonChip = addPermTile(permRow1, getString(R.string.sys_perm_daemon), true);
        permOverlayChip = addPermTile(permRow1, getString(R.string.sys_perm_overlay), false);
        db.addView(permRow1);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.setPadding(dp(22), 0, dp(22), dp(12));
        permA11yChip = addPermTile(permRow2, getString(R.string.sys_perm_a11y), true);
        permWriteChip = addPermTile(permRow2, getString(R.string.sys_perm_write), false);
        db.addView(permRow2);

        LinearLayout permBtns = new LinearLayout(this);
        permBtns.setOrientation(LinearLayout.HORIZONTAL);
        permBtns.setPadding(dp(22), dp(4), dp(22), dp(6));
        TextView btnPerm = XrWidgets.makeButton(this, getString(R.string.sys_perm_btn_grant), 0, XrWidgets.BTN_SECONDARY, true);
        btnPerm.setOnClickListener(v -> checkPermissions());
        addSpacedView(permBtns, btnPerm, 10);
        TextView btnDev = XrWidgets.makeButton(this, getString(R.string.sys_perm_btn_dev), 0, XrWidgets.BTN_OUTLINED, true);
        btnDev.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, getString(R.string.sys_perm_dev_toast), Toast.LENGTH_SHORT).show();
            }
        });
        permBtns.addView(btnDev);
        db.addView(permBtns);

        sysDiagMonoTv = XrWidgets.makeMonoDiagText(this, getString(R.string.sys_diag_waiting));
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
            sendServiceAction(AuraService.ACTION_QUERY_HZ);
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
            Toast.makeText(this,
                    getString(R.string.hz_toast_switched, UiLabels.friendlyHzLabel(mode, LocaleHelper.getActiveLocale(this))),
                    Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, getString(R.string.hand_toggle_failed), Toast.LENGTH_SHORT).show();
        }
        refreshAllStatus();
    }

    private void updateCurvatureControls(int strengthPct) {
        Locale loc = LocaleHelper.getActiveLocale(this);
        if (curveHeroLabel != null) curveHeroLabel.setText(UiLabels.friendlyStrengthLabel(strengthPct, loc));
        if (curveSliderValTv != null) curveSliderValTv.setText(strengthPct + "%");
        if (curvedDiagramView != null) curvedDiagramView.setStrengthPct(strengthPct);
        for (int i = 0; i < curvePresetChips.length; i++) {
            if (curvePresetChips[i] != null) {
                XrWidgets.styleChoiceChip(curvePresetChips[i], Math.abs(strengthPct - curvePresetVals[i]) <= 2);
            }
        }
        if (curveHeaderChip != null) {
            if (strengthPct > 0) curveHeaderChip.setState(XrWidgets.STATUS_OK, getString(R.string.common_enabled));
            else curveHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_flat));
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
            qtCurveSub.setText(on
                    ? getString(R.string.quick_curve_sub_on, UiLabels.friendlyStrengthLabel(strengthPct, LocaleHelper.getActiveLocale(this)))
                    : getString(R.string.quick_curve_sub_off));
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
            empty.setText(getString(R.string.curved_windows_empty));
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
        Locale loc = LocaleHelper.getActiveLocale(this);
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
        TextView nameTv = makeRowTitle(UiLabels.friendlyAppName(task.pkg, resolvePmLabel(task.pkg), loc));
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        txtCol.addView(nameTv);

        // Rule #11: clean resolution & aspect subtitle (ZERO Task #!)
        TextView subTv = makeRowSubtitle(UiLabels.windowResolutionSubtitle(task.width, task.height, task.visible, loc));
        txtCol.addView(subTv);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(12);
        row.addView(txtCol, tlp);

        final String ruleKey = (task.pkg != null && !task.pkg.isEmpty()) ? task.pkg : ("task:" + task.taskId);
        int curMode = (task.overrideVal < 0) ? 0 : (task.overrideVal == 0 ? 1 : 2);
        String customLabel = (task.overrideVal > 0) ? (task.overrideVal + "%") : getString(R.string.common_custom);

        XrWidgets.XrSegmentedBar seg = new XrWidgets.XrSegmentedBar(
                this, new String[]{getString(R.string.common_auto), getString(R.string.common_flat), customLabel}, curMode, true);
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

        // Per-window Body-Anchored Follow Mode (Fixed | Follow | Arm's reach)
        LinearLayout followRow = new LinearLayout(this);
        followRow.setOrientation(LinearLayout.HORIZONTAL);
        followRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams frlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        frlp.leftMargin = dp(56);
        frlp.topMargin = dp(8);

        TextView followLbl = new TextView(this);
        followLbl.setText(getString(R.string.follow_row_label));
        followLbl.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        followLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        followLbl.setSingleLine(true);
        followRow.addView(followLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int curFollow = AuraService.getFollowMode(task.taskId);
        XrWidgets.XrSegmentedBar followSeg = new XrWidgets.XrSegmentedBar(
                this,
                new String[]{
                        getString(R.string.follow_mode_fixed),
                        getString(R.string.follow_mode_follow),
                        getString(R.string.follow_mode_mini)
                },
                curFollow, true);
        followSeg.setOnSegmentSelectedListener((idx, label) -> {
            followSeg.setSelectedIndex(idx);
            AuraService.sendFollowMode(this, task.taskId, idx);
        });
        followRow.addView(followSeg);

        boolean inRing = AuraService.isTaskInRing(task.taskId);
        TextView ringBtn = XrWidgets.makeButton(
                this,
                getString(inRing ? R.string.snap_win_in_ring : R.string.snap_win_add_ring),
                inRing ? R.drawable.ic_xr_check : 0,
                inRing ? XrWidgets.BTN_TONAL : XrWidgets.BTN_SECONDARY,
                true);
        ringBtn.setOnClickListener(v -> {
            boolean nowIn = AuraService.isTaskInRing(task.taskId);
            AuraService.sendRingCmd(this, nowIn ? "REM" : "ADD", task.taskId);
        });
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.leftMargin = dp(8);
        followRow.addView(ringBtn, rblp);
        wrap.addView(followRow, frlp);

        return wrap;
    }

    private View buildOfflineWindowRow(String key, int val) {
        Locale loc = LocaleHelper.getActiveLocale(this);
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
        txt.addView(makeRowTitle(UiLabels.friendlyAppName(key, resolvePmLabel(key), loc)));
        String ruleStr = (val == 0) ? getString(R.string.common_force_flat) : (val + "%");
        txt.addView(makeRowSubtitle(getString(R.string.curved_offline_rule_fmt, ruleStr)));
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = XrWidgets.makeButton(this, getString(R.string.common_reset_auto), 0, XrWidgets.BTN_SECONDARY, true);
        clearBtn.setOnClickListener(v -> AuraService.sendPanelOverride(this, key, -1));
        row.addView(clearBtn);
        return row;
    }

    private void refreshAllStatus() {
        Locale loc = LocaleHelper.getActiveLocale(this);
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
        boolean vkbBoostOn = Prefs.getBool(this, Prefs.KEY_VKB_BOOST, true);
        boolean vkbSwypeOn = Prefs.getBool(this, Prefs.KEY_VKB_SWYPE, true);
        int activeFollowCount = AuraService.getActiveFollowCount();
        String hzMode = AuraService.activeHzMode;
        if (hzMode == null || hzMode.isEmpty()) hzMode = Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto");
        float liveHz = AuraService.liveHardwareHz;
        int liveHzInt = (liveHz > 10f) ? Math.round(liveHz) : 0;
        int targetHzInt = ("60".equals(hzMode) || "72".equals(hzMode) || "90".equals(hzMode))
                ? Integer.parseInt(hzMode) : 0;
        boolean hzDrifted = (liveHzInt > 0 && targetHzInt > 0 && Math.abs(liveHzInt - targetHzInt) >= 2);
        String hzLabel = UiLabels.friendlyHzLabel(hzMode, loc);
        String liveHzDisplay = (liveHzInt > 0)
                ? (hzDrifted ? (liveHzInt + " Hz → " + targetHzInt + " Hz")
                             : ("auto".equals(hzMode) ? (hzLabel + " · " + liveHzInt + " Hz") : (liveHzInt + " Hz")))
                : hzLabel;
        int curveStr = Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);

        // Page 1 Quick Toggles sync & Setup/Connection Banner
        if (quickSetupBanner != null && quickSetupTitleTv != null && quickSetupDescTv != null && quickSetupActionBtn != null) {
            if (!daemonOk) {
                quickSetupBanner.setVisibility(View.VISIBLE);
                quickSetupTitleTv.setText(getString(R.string.quick_setup_offline_title));
                quickSetupDescTv.setText(getString(R.string.quick_setup_offline_desc));
                quickSetupActionBtn.setText(getString(R.string.common_refresh));
                quickSetupActionBtn.setOnClickListener(v -> {
                    sendServiceAction(AuraService.ACTION_START);
                    refreshAllStatus();
                });
            } else if (!overlayOk || !writeOk || !headFollowOk) {
                quickSetupBanner.setVisibility(View.VISIBLE);
                quickSetupTitleTv.setText(getString(R.string.quick_setup_perm_title));
                quickSetupDescTv.setText(getString(R.string.quick_setup_perm_desc));
                quickSetupActionBtn.setText(getString(R.string.quick_setup_perm_btn));
                quickSetupActionBtn.setOnClickListener(v -> checkPermissions());
            } else {
                quickSetupBanner.setVisibility(View.GONE);
            }
        }
        boolean noRoot = isConfirmedNoRoot();
        String rootPfx = noRoot ? getString(R.string.common_root_required_prefix) : "";
        if (quickHeaderChip != null) {
            String chipTxt = daemonOk
                    ? (activeFollowCount > 0
                            ? getString(R.string.quick_header_followed_fmt, getString(R.string.common_running_ok), activeFollowCount)
                            : getString(R.string.common_running_ok))
                    : getString(R.string.common_waiting_connection);
            quickHeaderChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL, chipTxt);
        }
        boolean is90 = "90".equals(hzMode) && !hzDrifted;
        if (qtHzSwitch != null) qtHzSwitch.setCheckedQuiet(!noRoot && "90".equals(hzMode));
        if (qtHzSub != null) {
            String baseHz = is90 ? getString(R.string.quick_hz_sub_90) : getString(R.string.quick_hz_sub_other, liveHzDisplay);
            qtHzSub.setText(rootPfx + baseHz);
        }
        refreshQuickCurveRow(noRoot ? 0 : curveStr);
        if (noRoot && qtCurveSub != null) {
            qtCurveSub.setText(rootPfx + getString(R.string.quick_curve_sub_off));
        }
        if (qtAirSwitch != null) qtAirSwitch.setCheckedQuiet(airOn);
        if (qtAutoSleepSwitch != null) qtAutoSleepSwitch.setCheckedQuiet(autoSleepOn);
        if (qtHandSwitch != null) qtHandSwitch.setCheckedQuiet(handOff);
        if (qtWmHidSwitch != null) qtWmHidSwitch.setCheckedQuiet(!noRoot && wmHidOn);
        if (qtWmHidSub != null) qtWmHidSub.setText(rootPfx + getString(R.string.quick_wm_sub));
        if (qtBypassSwitch != null) qtBypassSwitch.setCheckedQuiet(!noRoot && bypassOn);
        if (qtBypassSub != null) {
            String baseByp = bypassOn
                    ? getString(R.string.quick_bypass_sub_on, bypassLimit)
                    : getString(R.string.quick_bypass_sub_off);
            qtBypassSub.setText(rootPfx + baseByp);
        }
        if (qtMultiAudioSwitch != null) qtMultiAudioSwitch.setCheckedQuiet(!noRoot && multiAudioOn);
        if (qtMultiAudioSub != null) qtMultiAudioSub.setText(rootPfx + getString(R.string.quick_audio_sub));
        if (qtVkbSwitch != null) qtVkbSwitch.setCheckedQuiet(!noRoot && vkbBoostOn);
        if (qtVkbSub != null) qtVkbSub.setText(rootPfx + formatQuickVkbSubtitle(vkbBoostOn));

        // Page 2 Refresh Rate sync (always shows real hardware Hz, warns on drift!)
        if (hzHeaderChip != null) {
            hzHeaderChip.setState(hzDrifted ? XrWidgets.STATUS_WARN : XrWidgets.STATUS_OK, liveHzDisplay);
        }
        if (hzLiveVal != null) {
            hzLiveVal.setText(liveHzDisplay);
            hzLiveVal.setTextColor(hzDrifted ? XrTheme.WARN_FG : XrTheme.PRIMARY);
        }
        if (hzModeDesc != null) {
            hzModeDesc.setText("auto".equals(hzMode)
                    ? getString(R.string.hz_desc_auto)
                    : getString(R.string.hz_desc_locked, hzLabel));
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
                    getString(wiredConn ? R.string.wired_chip_connected : R.string.wired_chip_disconnected));
        }
        if (signalIconWell != null && signalIconIv != null) {
            signalIconWell.setBackground(XrTheme.roundedBg(this,
                    wiredConn ? XrTheme.OK_BG : XrTheme.SURFACE_HIGH, 0, 14, 0f));
            signalIconIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_monitor,
                    wiredConn ? XrTheme.OK_FG : XrTheme.ON_SURFACE_VARIANT, 22));
        }
        if (signalTitleTv != null) {
            signalTitleTv.setText(UiLabels.wiredSignalTitle(
                    wiredConn, AuraService.dpinWidth, AuraService.dpinHeight, AuraService.dpinFps, loc));
        }
        if (signalSubTv != null) {
            signalSubTv.setText(UiLabels.wiredSignalSubtitle(wiredConn, enhEdid, loc));
        }
        if (signalBadgeChip != null) {
            signalBadgeChip.setState(wiredConn ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    getString(wiredConn ? R.string.wired_sig_ok : R.string.wired_sig_waiting));
        }
        if (edidSegBar != null) edidSegBar.setSelectedIndex(enhEdid ? 1 : 0);
        if (edidTableView != null) edidTableView.setActiveEnhanced(enhEdid);
        if (btnReflashEdid != null) {
            btnReflashEdid.setVisibility((AuraService.dpinCanSwitch && enhEdid) ? View.VISIBLE : View.GONE);
        }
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
        if (wmHidStatusTv != null) {
            String tel = AuraService.wmHidTelemetry;
            if (tel != null && !tel.isEmpty()) {
                wmHidStatusTv.setText(getString(R.string.wired_mouse_status_prefix, tel));
                wmHidStatusTv.setVisibility(View.VISIBLE);
            } else {
                wmHidStatusTv.setVisibility(View.GONE);
            }
        }
        if (wmModeSegBar != null) wmModeSegBar.setSelectedIndex(wmMode == 1 ? 1 : 0);
        if (wiredMouseSubControls != null) {
            wiredMouseSubControls.setAlpha(wmHidOn ? 1f : 0.42f);
            setSubtreeEnabled(wiredMouseSubControls, wmHidOn);
        }

        // Page 4 Direct Spatial Snapping & Carry-Along Ring sync
        refreshSnappingRingUi();

        // Page 5 Pointer & Touch sync
        if (pointerHeaderChip != null) {
            pointerHeaderChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    getString(daemonOk ? R.string.common_connected : R.string.common_waiting_connection));
        }
        if (ptrAirSwitch != null) ptrAirSwitch.setCheckedQuiet(airOn);
        if (ptrAutoSleepSwitch != null) ptrAutoSleepSwitch.setCheckedQuiet(autoSleepOn);
        if (ptrHandSwitch != null) ptrHandSwitch.setCheckedQuiet(handOff);
        int th = Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200);
        if (livePressValTv != null) livePressValTv.setText(getString(R.string.ptr_press_live, AuraService.livePressure));
        if (peakPressValTv != null) peakPressValTv.setText(getString(R.string.ptr_press_peak, AuraService.peakPressure));
        if (threshPressValTv != null) threshPressValTv.setText(getString(R.string.ptr_press_thresh, th));
        if (pressureBarView != null) pressureBarView.setValues(AuraService.livePressure, th);
        if (vkbBoostSwitch != null) vkbBoostSwitch.setCheckedQuiet(vkbBoostOn);
        if (vkbSubControls != null) {
            vkbSubControls.setAlpha(vkbBoostOn ? 1f : 0.42f);
            setSubtreeEnabled(vkbSubControls, vkbBoostOn);
        }
        if (vkbSwypeSwitch != null) vkbSwypeSwitch.setCheckedQuiet(vkbSwypeOn);
        boolean pokeOn = Prefs.getBool(this, Prefs.KEY_POKE_EN, true);
        if (pokeEnSwitch != null) pokeEnSwitch.setCheckedQuiet(pokeOn);
        if (pokeSubControls != null) {
            pokeSubControls.setAlpha(pokeOn ? 1f : 0.42f);
            setSubtreeEnabled(pokeSubControls, pokeOn);
        }
        if (ptrWiredMouseSub != null) {
            String mLabel = getString(wmMode == 0 ? R.string.wired_mode_abs_short : R.string.wired_mode_rel);
            ptrWiredMouseSub.setText(wmHidOn
                    ? getString(R.string.ptr_wired_link_on, mLabel)
                    : getString(R.string.ptr_wired_link_off));
        }

        // Page 6 System & OTA Guardian sync
        refreshSystemOtaUi(daemonOk, headFollowOk, overlayOk, writeOk, bypassOn, multiAudioOn);
    }

    private void refreshSystemOtaUi(boolean daemonOk, boolean headFollowOk, boolean overlayOk,
                                    boolean writeOk, boolean bypassOn, boolean multiAudioOn) {
        Locale loc = LocaleHelper.getActiveLocale(this);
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
        if (langSegBar != null) {
            langSegBar.setSelectedIndex(LocaleHelper.languageSegmentIndex(this));
        }

        // Overall System Header Chip (truthful to Root & module state)
        if (sysHeaderChip != null) {
            boolean anyRed = ota.patchStatus.hz.health() == OtaState.Health.RED
                    || ota.patchStatus.dpin.health() == OtaState.Health.RED
                    || ota.patchStatus.effectiveCurved().health() == OtaState.Health.RED
                    || ota.patchStatus.effectiveInput().health() == OtaState.Health.RED;
            if (!daemonOk) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_waiting_connection));
            } else if (anyRed) {
                sysHeaderChip.setState(XrWidgets.STATUS_ERR, getString(R.string.sys_chip_partial_err));
            } else if (showOtaWarn || ota.patchStatus.sf.isPartial()) {
                sysHeaderChip.setState(XrWidgets.STATUS_WARN,
                        getString(showOtaWarn ? R.string.sys_chip_pending_ota : R.string.sys_chip_degraded));
            } else if (ota.loaded && !ota.activeHasKsu) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_chip_noroot));
            } else if (!ota.loaded || !ota.patcherInstalled) {
                sysHeaderChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_chip_basic));
            } else {
                sysHeaderChip.setState(XrWidgets.STATUS_OK, getString(R.string.common_running_ok));
            }
        }

        // Current System vs Staged Update Cards (Rule #11: clean human copy, zero raw slot/KMI jargon!)
        if (slotAChip != null && slotAMetaTv != null) {
            if (!ota.loaded) {
                slotAChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_checking));
                slotAMetaTv.setText(getString(R.string.sys_slot_cur_loading));
            } else if (ota.activeHasKsu) {
                slotAChip.setState(XrWidgets.STATUS_OK, getString(R.string.sys_slot_cur_root_chip));
                slotAMetaTv.setText(getString(R.string.sys_slot_cur_root_desc));
            } else {
                slotAChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_slot_cur_noroot_chip));
                slotAMetaTv.setText(getString(R.string.sys_slot_cur_noroot_desc));
            }
        }

        if (slotBChip != null && slotBMetaTv != null) {
            if (!ota.loaded || !ota.patcherInstalled) {
                slotBChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_slot_next_not_ready_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_not_ready_desc));
            } else if (!ota.otaStaged) {
                slotBChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_slot_next_uptodate_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_uptodate_desc));
            } else if (ota.prepared) {
                slotBChip.setState(XrWidgets.STATUS_OK, getString(R.string.sys_slot_next_prepared_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_prepared_desc));
            } else if (!ota.kmiCompatible) {
                slotBChip.setState(XrWidgets.STATUS_ERR, getString(R.string.sys_slot_next_incompat_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_incompat_desc));
            } else if (!ota.activeHasKsu) {
                slotBChip.setState(XrWidgets.STATUS_ERR, getString(R.string.sys_slot_next_noroot_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_noroot_desc));
            } else {
                slotBChip.setState(XrWidgets.STATUS_WARN, getString(R.string.sys_slot_next_pending_chip));
                slotBMetaTv.setText(getString(R.string.sys_slot_next_pending_desc));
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
            String lbl = AuraService.otaPrepareBusy
                    ? getString(R.string.sys_ota_btn_preparing)
                    : getString((ota.prepared && ota.otaStaged) ? R.string.sys_ota_btn_ready : R.string.sys_ota_btn_prepare);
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
                sysPartialNoticeTv.setText(getString(R.string.sys_partial_notice));
            } else {
                sysPartialNotice.setVisibility(View.GONE);
            }
        }
        bindModuleHealthRow(modHzChip, modHzSubTv, ota.patchStatus.hz, getString(R.string.sys_mod_hz_sub), loc);
        bindModuleHealthRow(modDpinChip, modDpinSubTv, ota.patchStatus.dpin, getString(R.string.sys_mod_dpin_sub), loc);
        bindModuleHealthRow(modCurvedChip, modCurvedSubTv, ota.patchStatus.effectiveCurved(), getString(R.string.sys_mod_curved_sub), loc);
        bindModuleHealthRow(modInputChip, modInputSubTv, ota.patchStatus.effectiveInput(), getString(R.string.sys_mod_input_sub), loc);

        if (modCoreChip != null && modCoreSubTv != null) {
            if (!daemonOk) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_disconnected));
                modCoreSubTv.setText(getString(R.string.sys_mod_core_wait_daemon));
            } else if (!ota.loaded) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_checking));
                modCoreSubTv.setText(getString(R.string.sys_mod_core_checking));
            } else if (!ota.activeHasKsu) {
                modCoreChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.sys_mod_core_noroot_chip));
                modCoreSubTv.setText(getString(R.string.sys_mod_core_noroot_sub));
            } else if (ota.activeHasHid) {
                modCoreChip.setState(XrWidgets.STATUS_OK, getString(R.string.sys_mod_core_ready_chip));
                modCoreSubTv.setText(getString(R.string.sys_mod_core_ready_sub));
            } else {
                modCoreChip.setState(XrWidgets.STATUS_WARN, getString(R.string.sys_mod_core_wait_hid_chip));
                modCoreSubTv.setText(getString(R.string.sys_mod_core_wait_hid_sub));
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
                        ? getString(R.string.sys_update_newer_sub, rel.tagName)
                        : getString(R.string.sys_update_latest_sub, rel.tagName));
            } else {
                String msg = AuraService.releaseCheckMessage;
                selfUpdateSubTv.setText((msg != null && !msg.isEmpty())
                        ? msg.replace("✗ ", "")
                        : getString(R.string.sys_update_default_sub));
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
            btnCheckUpdate.setText(getString(AuraService.releaseCheckBusy
                    ? R.string.sys_update_btn_checking : R.string.sys_update_btn_check));
            XrWidgets.styleButton(btnCheckUpdate, XrWidgets.BTN_SECONDARY, canChk, 0);
        }
        if (btnInstallUpdate != null) {
            OtaState.ReleaseInfo rel = AuraService.latestRelease;
            boolean canInst = daemonOk && rel != null && rel.hasInstallableAsset()
                    && !rel.shaSumsUrl.isEmpty() && !AuraService.selfUpdateBusy;
            btnInstallUpdate.setText(getString(AuraService.selfUpdateBusy
                    ? R.string.sys_update_btn_installing : R.string.sys_update_btn_install));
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
                    getString(R.string.sys_diag_perm_ratio, granted));
        }
        if (permDaemonChip != null) {
            permDaemonChip.setState(daemonOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN,
                    getString(daemonOk ? R.string.common_connected : R.string.common_disconnected), false);
        }
        if (permOverlayChip != null) {
            permOverlayChip.setState(overlayOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN,
                    getString(overlayOk ? R.string.common_granted : R.string.common_not_granted), false);
        }
        if (permA11yChip != null) {
            permA11yChip.setState(headFollowOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN,
                    getString(headFollowOk ? R.string.sys_perm_active : R.string.sys_perm_inactive), false);
        }
        if (permWriteChip != null) {
            permWriteChip.setState(writeOk ? XrWidgets.STATUS_OK : XrWidgets.STATUS_WARN,
                    getString(writeOk ? R.string.common_granted : R.string.common_not_granted), false);
        }

        if (hzDiagText != null) {
            OtaState.SubsystemStatus hzSub = ota.patchStatus.hz;
            String shaPart = hzSub.patchedSha.isEmpty() ? ""
                    : getString(R.string.diag_boot_sha_fmt, OtaState.shortSha(hzSub.stockSha), OtaState.shortSha(hzSub.patchedSha));
            String detPart = hzSub.reason.isEmpty() ? "" : getString(R.string.diag_detail_fmt, hzSub.reason);
            hzDiagText.setText(getString(R.string.hz_diag_fmt, hzSub.status, shaPart, detPart));
        }
        if (curvedDiagText != null) {
            OtaState.SubsystemStatus cSub = ota.patchStatus.effectiveCurved();
            String shaPart = cSub.patchedSha.isEmpty() ? ""
                    : getString(R.string.diag_verify_sha_fmt, OtaState.shortSha(cSub.stockSha), OtaState.shortSha(cSub.patchedSha));
            String detPart = cSub.reason.isEmpty() ? "" : getString(R.string.diag_detail_fmt, cSub.reason);
            curvedDiagText.setText(getString(R.string.curved_diag_fmt, cSub.status, shaPart, detPart));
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
            d.append("\n").append(getString(R.string.diag_daemon_line));
            d.append("\n").append(getString(R.string.diag_batt_line,
                    AuraService.batteryTelemetry.isEmpty() ? getString(R.string.svc_batt_waiting) : AuraService.batteryTelemetry));
            d.append("\n").append(getString(R.string.diag_ksu_line));
            sysDiagMonoTv.setText(d.toString());
        }
    }

    private void bindModuleHealthRow(XrWidgets.XrStatusChip chip, TextView subTv,
                                     OtaState.SubsystemStatus sub, String defaultSub, Locale loc) {
        if (chip == null || subTv == null) return;
        OtaState.Health h = sub.health();
        int kind = (h == OtaState.Health.GREEN) ? XrWidgets.STATUS_OK
                : (h == OtaState.Health.RED ? XrWidgets.STATUS_ERR
                : ("unknown".equalsIgnoreCase(sub.status) ? XrWidgets.STATUS_NEUTRAL : XrWidgets.STATUS_WARN));
        chip.setState(kind, UiLabels.friendlyModuleChipLabel(sub.status, loc));
        if (h == OtaState.Health.RED) {
            subTv.setText(getString(R.string.sys_mod_fallback_err));
        } else if (sub.isPartial()) {
            subTv.setText(getString(R.string.sys_mod_fallback_partial));
        } else {
            subTv.setText(defaultSub);
        }
    }

    private void showOtaRebootDialog(boolean postSelfUpdate) {
        String title = getString(postSelfUpdate ? R.string.dlg_reboot_upd_title : R.string.dlg_reboot_ota_title);
        String body = getString(postSelfUpdate ? R.string.dlg_reboot_upd_body : R.string.dlg_reboot_ota_body);
        String[][] kv = postSelfUpdate
                ? new String[][]{
                        {getString(R.string.dlg_reboot_kv_upd_st), getString(R.string.dlg_reboot_kv_upd_st_val)},
                        {getString(R.string.dlg_reboot_kv_upd_how), getString(R.string.dlg_reboot_kv_upd_how_val)}
                }
                : new String[][]{
                        {getString(R.string.dlg_reboot_kv_ota_target), getString(R.string.dlg_reboot_kv_ota_target_val)},
                        {getString(R.string.dlg_reboot_kv_ota_kmi), getString(R.string.dlg_reboot_kv_ota_kmi_val)},
                        {getString(R.string.dlg_reboot_kv_ota_bak), getString(R.string.dlg_reboot_kv_ota_bak_val)}
                };
        XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_restart, title, body, kv,
                getString(R.string.dlg_reboot_confirm), () -> {
                    Intent i = new Intent(this, AuraService.class);
                    i.setAction(AuraService.ACTION_OTA_REBOOT);
                    if (postSelfUpdate) i.putExtra(AuraService.EXTRA_ALLOW_POST_UPDATE_REBOOT, true);
                    startForegroundService(i);
                    Toast.makeText(this, getString(R.string.dlg_reboot_toast), Toast.LENGTH_LONG).show();
                });
    }

    private void showSelfUpdateDialog() {
        OtaState.ReleaseInfo rel = AuraService.latestRelease;
        if (rel == null || !rel.hasInstallableAsset()) return;
        Locale loc = LocaleHelper.getActiveLocale(this);
        String[][] kv = new String[][]{
                {getString(R.string.dlg_selfupd_kv_suite),
                        rel.hasSuiteZip() ? UiLabels.formatBytes(rel.suiteZipSize, loc) : getString(R.string.common_no_change)},
                {getString(R.string.dlg_selfupd_kv_app),
                        rel.hasApk() ? UiLabels.formatBytes(rel.apkSize, loc) : getString(R.string.common_no_change)},
                {getString(R.string.dlg_selfupd_kv_verify), getString(R.string.dlg_selfupd_kv_verify_val)}
        };
        XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_update,
                getString(R.string.dlg_selfupd_title, rel.tagName),
                getString(R.string.dlg_selfupd_body),
                kv, getString(R.string.dlg_selfupd_confirm),
                () -> sendServiceAction(AuraService.ACTION_DOWNLOAD_INSTALL_UPDATE));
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

    private void updateRingDistReadout(int distCm) {
        if (ringDistValTv != null) {
            ringDistValTv.setText(String.format(Locale.US, "%.2f m", distCm / 100f));
        }
        if (ringZoneChip != null) {
            boolean pokeZone = (distCm <= 54);
            ringZoneChip.setState(
                    pokeZone ? XrWidgets.STATUS_OK : XrWidgets.STATUS_NEUTRAL,
                    getString(pokeZone ? R.string.snap_ring_zone_poke : R.string.snap_ring_zone_mid),
                    false);
        }
    }

    private void refreshSnappingRingUi() {
        boolean ringEn = Prefs.getBool(this, Prefs.KEY_RING_EN, AuraService.lastRingEn);
        int ringDist = Math.max(34, Math.min(72, Prefs.getInt(this, Prefs.KEY_RING_DIST_CM, AuraService.lastRingDistCm)));
        boolean snapEn = Prefs.getBool(this, Prefs.KEY_SNAP_EN, AuraService.lastSnapEn);
        int snapGap = Math.max(1, Math.min(8, Prefs.getInt(this, Prefs.KEY_SNAP_GAP_CM, AuraService.lastSnapGapCm)));

        if (ringEnSwitch != null) ringEnSwitch.setCheckedQuiet(ringEn);
        if (ringSubControls != null) {
            ringSubControls.setAlpha(ringEn ? 1f : 0.42f);
            setSubtreeEnabled(ringSubControls, ringEn);
        }
        if (!userDraggingRingSlider) {
            if (ringDistSlider != null) ringDistSlider.setValueQuiet(ringDist);
            updateRingDistReadout(ringDist);
        }
        if (snapFarSwitch != null) snapFarSwitch.setCheckedQuiet(snapEn);
        if (snapGapSegBar != null) snapGapSegBar.setSelectedIndex(snapGap <= 2 ? 0 : (snapGap >= 5 ? 2 : 1));

        int[] tids = AuraService.getRingTidsSnapshot();
        int activeCount = 0;
        Locale loc = LocaleHelper.getActiveLocale(this);
        PanelState ps = AuraService.latestPanelState;
        for (int i = 0; i < 3; i++) {
            int tid = tids[i];
            boolean filled = (tid > 0);
            if (filled) activeCount++;
            String appName = getString(R.string.snap_slot_empty);
            if (filled && ps != null && ps.tasks != null) {
                for (PanelState.TaskEntry t : ps.tasks) {
                    if (t.taskId == tid) {
                        appName = UiLabels.friendlyAppName(t.pkg, resolvePmLabel(t.pkg), loc);
                        break;
                    }
                }
                if (appName.equals(getString(R.string.snap_slot_empty))) {
                    appName = "#" + tid;
                }
            }
            if (ringSlotCards[i] != null) {
                int bg = filled ? XrTheme.OK_BG : XrTheme.SURFACE_LOW;
                int hover = filled ? 0x3381C995 : XrTheme.SURFACE_HIGH;
                int border = filled ? 0x6681C995 : XrTheme.OUTLINE_VARIANT;
                ringSlotCards[i].setBackground(XrTheme.interactiveBg(this, bg, hover, border, XrTheme.GAZE_HALO, 14, 1f));
            }
            if (ringSlotTagTvs[i] != null) {
                ringSlotTagTvs[i].setTextColor(filled ? XrTheme.OK_FG : XrTheme.ON_SURFACE_VARIANT);
            }
            if (ringSlotAppTvs[i] != null) {
                ringSlotAppTvs[i].setText(appName);
                ringSlotAppTvs[i].setTextColor(filled ? XrTheme.ON_SURFACE : XrTheme.ON_SURFACE_VARIANT);
            }
        }
        if (btnRingRecenter != null) btnRingRecenter.setVisibility(activeCount > 0 ? View.VISIBLE : View.GONE);
        if (btnRingClear != null) btnRingClear.setVisibility(activeCount > 0 ? View.VISIBLE : View.GONE);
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
        if (!OverlayManager.isUsingHeadFollowLayer()) {
            Toast.makeText(this, getString(R.string.sys_perm_a11y_toast), Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Throwable ignored) {}
            return;
        }
        if (!AuraService.isDaemonConnected) {
            Toast.makeText(this, getString(R.string.sys_perm_daemon_missing), Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, getString(R.string.sys_perm_all_granted), Toast.LENGTH_SHORT).show();
        }
        syncService();
        refreshAllStatus();
    }

    private boolean isConfirmedNoRoot() {
        return AuraService.isDaemonConnected
                && AuraService.latestOtaStatus.loaded
                && !AuraService.latestOtaStatus.activeHasKsu;
    }

    private boolean blockIfNoRoot(XrWidgets.XrSwitch sw, boolean revertTo) {
        if (!isConfirmedNoRoot()) return false;
        if (sw != null) sw.setCheckedQuiet(revertTo);
        Toast.makeText(this, getString(R.string.common_root_required_toast), Toast.LENGTH_LONG).show();
        return true;
    }

    private void openEdidSwitchDialog(boolean wantEnhanced) {
        if (AuraService.dpinSwitchBusy) {
            Toast.makeText(this, getString(R.string.wired_edid_busy_toast), Toast.LENGTH_SHORT).show();
            return;
        }
        String[][] kv = {
                {getString(R.string.wired_edid_dlg_kv_target),
                        getString(wantEnhanced ? R.string.wired_edid_dlg_kv_target_enh : R.string.wired_edid_dlg_kv_target_stock)},
                {getString(R.string.wired_edid_dlg_kv_modes),
                        getString(wantEnhanced ? R.string.wired_edid_dlg_kv_modes_enh : R.string.wired_edid_dlg_kv_modes_stock)},
                {getString(R.string.wired_edid_dlg_kv_hdcp), getString(R.string.wired_edid_dlg_kv_hdcp_val)}
        };
        XrWidgets.showSpatialDialog(this, R.drawable.ic_xr_monitor,
                getString(wantEnhanced ? R.string.wired_edid_dlg_title_enh : R.string.wired_edid_dlg_title_stock),
                getString(R.string.wired_edid_dlg_body),
                kv, getString(R.string.wired_edid_dlg_confirm), () -> {
                    Intent i = new Intent(this, AuraService.class);
                    i.setAction(AuraService.ACTION_DPIN_EDID_SWITCH);
                    i.putExtra(AuraService.EXTRA_EDID_MODE, wantEnhanced ? "enhanced" : "stock");
                    startForegroundService(i);
                });
    }

    private String formatForceThreshLabel(int v) {
        int lvlRes = (v < 4500) ? R.string.ptr_force_level_light
                : (v < 8500 ? R.string.ptr_force_level_med : R.string.ptr_force_level_firm);
        return v + " (" + getString(lvlRes) + ")";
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

    private String formatSignedCm(int cm) {
        return cm > 0 ? getString(R.string.vkb_cm_pos_fmt, cm) : getString(R.string.vkb_cm_neg_fmt, cm);
    }

    private String formatVkbDistanceCm(int cm) {
        if (cm < 0) return getString(R.string.vkb_z_closer_fmt, -cm);
        if (cm > 0) return getString(R.string.vkb_z_farther_fmt, cm);
        return getString(R.string.vkb_z_zero);
    }

    private String formatQuickVkbSubtitle(boolean boostOn) {
        if (!boostOn) return getString(R.string.quick_vkb_sub_off);
        int scale = Prefs.getInt(this, Prefs.KEY_VKB_SCALE, 135);
        int yCm = Prefs.getInt(this, Prefs.KEY_VKB_Y_CM, 10);
        boolean swype = Prefs.getBool(this, Prefs.KEY_VKB_SWYPE, true);
        return getString(R.string.quick_vkb_sub_on,
                scale,
                formatSignedCm(yCm),
                getString(swype ? R.string.common_enabled : R.string.common_disabled));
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
