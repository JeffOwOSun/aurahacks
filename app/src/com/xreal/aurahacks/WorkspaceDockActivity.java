package com.xreal.aurahacks;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Near Arm's-Reach Body-Anchored Spatial Workspace Control Dock (PR #25 — Option A).
 *
 * A real spatial Android XR Activity (with its own SpaceFlinger ReformHandler) that:
 *  - Can be freely positioned within arm's reach (~0.6m) or toggled into "Walk with me"
 *    body-anchored Follow Mode (`FOLLOW_SET <taskId> 2`) while wall-mounted workspace
 *    windows remain anchored in far space.
 *  - Offers 1-tap Spatial Window Tiling across 5 ergonomic presets (1+1, 1+2 Focus,
 *    3-Up Panorama, 2x2 Grid, 1+2V Hero+Stack), unified Far Cluster Distance/Arc/Spacing
 *    and Pull/Push/Re-center controls, and a full Material 3 Open Windows card with real
 *    36dp full-color App Icons and per-window Arm's-Reach Follow toggles (ZERO task #).
 */
public class WorkspaceDockActivity extends Activity {

    private static final int[] PRESET_IDS = {1, 2, 3, 4, 5};
    private static final int[] PRESET_ICONS = {
            R.drawable.ic_tile_1x1,
            R.drawable.ic_tile_1x2,
            R.drawable.ic_tile_3up,
            R.drawable.ic_tile_2x2,
            R.drawable.ic_tile_1x2v
    };
    private static final int[] PRESET_LABELS = {
            R.string.dock_preset_1x1,
            R.string.dock_preset_1x2,
            R.string.dock_preset_3up,
            R.string.dock_preset_2x2,
            R.string.dock_preset_1x2v
    };
    private static final int[] GAP_VALUES_CM = {2, 3, 5};

    private final Map<String, String> pmLabelCache = new HashMap<>();
    private final LinearLayout[] presetCards = new LinearLayout[5];
    private final ImageView[] presetIcons = new ImageView[5];
    private final TextView[] presetLabels = new TextView[5];

    private XrWidgets.XrStatusChip statusChip;
    private LinearLayout walkPill;
    private ImageView walkIconIv;
    private TextView walkLabelTv;

    private TextView distValTv;
    private XrWidgets.XrSlider distSlider;
    private TextView wrapValTv;
    private XrWidgets.XrSlider wrapSlider;
    private XrWidgets.XrSegmentedBar gapSegBar;
    private LinearLayout openWindowsList;

    private int curPreset;
    private int curDistCm;
    private int curGapCm;
    private int curWrapPct;
    private boolean userDraggingSlider = false;

    private final Runnable panelListener = this::refreshDockState;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        curPreset = Math.max(1, Math.min(5, Prefs.getInt(this, Prefs.KEY_TILE_PRESET, 2)));
        curDistCm = Math.max(110, Math.min(230, Prefs.getInt(this, Prefs.KEY_TILE_DIST_CM, 165)));
        curGapCm = Math.max(1, Math.min(10, Prefs.getInt(this, Prefs.KEY_TILE_GAP_CM, 3)));
        curWrapPct = Math.max(0, Math.min(100, Prefs.getInt(this, Prefs.KEY_TILE_WRAP_PCT, 85)));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(XrTheme.SURFACE);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(XrTheme.SURFACE);
        root.setPadding(dp(18), dp(16), dp(18), dp(16));

        // --- TOP BAR (44dp XR ergonomic targets) ---
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblp.bottomMargin = dp(14);

        LinearLayout dockIconBox = new LinearLayout(this);
        dockIconBox.setGravity(Gravity.CENTER);
        dockIconBox.setBackground(XrTheme.roundedBg(this, 0x1AA8C7FA, 0x2EA8C7FA, 10, 1f));
        ImageView dockIv = new ImageView(this);
        dockIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_dock, XrTheme.PRIMARY, 20));
        dockIconBox.addView(dockIv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout.LayoutParams dilp = new LinearLayout.LayoutParams(dp(34), dp(34));
        dilp.rightMargin = dp(10);
        topBar.addView(dockIconBox, dilp);

        TextView titleTv = new TextView(this);
        titleTv.setText(getString(R.string.dock_title));
        titleTv.setTextColor(XrTheme.ON_SURFACE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setSingleLine(true);
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttlp.rightMargin = dp(10);
        topBar.addView(titleTv, ttlp);

        statusChip = new XrWidgets.XrStatusChip(this);
        topBar.addView(statusChip);

        topBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // Walk-with-me Body-Anchored Follow Toggle Pill (44dp height)
        walkPill = new LinearLayout(this);
        walkPill.setOrientation(LinearLayout.HORIZONTAL);
        walkPill.setGravity(Gravity.CENTER_VERTICAL);
        walkPill.setPadding(dp(14), 0, dp(16), 0);
        walkPill.setClickable(true);
        walkPill.setFocusable(true);
        walkIconIv = new ImageView(this);
        LinearLayout.LayoutParams wilp = new LinearLayout.LayoutParams(dp(18), dp(18));
        wilp.rightMargin = dp(7);
        walkPill.addView(walkIconIv, wilp);
        walkLabelTv = new TextView(this);
        walkLabelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        walkLabelTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        walkLabelTv.setSingleLine(true);
        walkPill.addView(walkLabelTv);
        walkPill.setOnClickListener(v -> {
            int tid = getTaskId();
            if (tid > 0) {
                int cur = AuraService.getFollowMode(tid);
                int next = (cur == 2) ? 0 : 2;
                AuraService.sendFollowMode(this, tid, next);
                updateWalkPillVisual();
            }
        });
        LinearLayout.LayoutParams wplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        wplp.rightMargin = dp(10);
        topBar.addView(walkPill, wplp);

        // Close Button (44dp XR target)
        ImageView closeBtn = new ImageView(this);
        closeBtn.setContentDescription(getString(R.string.common_close));
        closeBtn.setScaleType(ImageView.ScaleType.CENTER);
        closeBtn.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_close, XrTheme.ON_SURFACE, 20));
        closeBtn.setBackground(XrTheme.interactiveBg(this, XrTheme.SURFACE_HIGH, XrTheme.SURFACE_HIGHEST,
                0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setOnClickListener(v -> finish());
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(topBar, tblp);

        // --- ROW 1: 5 CLICKABLE TILING PRESETS (64dp height, 24dp icons, centered labels) ---
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.bottomMargin = dp(14);

        for (int i = 0; i < 5; i++) {
            final int presetId = PRESET_IDS[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(dp(6), dp(8), dp(6), dp(8));
            card.setClickable(true);
            card.setFocusable(true);

            ImageView iv = new ImageView(this);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(24), dp(24));
            ilp.bottomMargin = dp(5);
            card.addView(iv, ilp);

            TextView tv = new TextView(this);
            tv.setText(getString(PRESET_LABELS[i]));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            card.setOnClickListener(v -> {
                curPreset = presetId;
                updatePresetCardsVisual();
                triggerTileApply(true);
            });

            presetCards[i] = card;
            presetIcons[i] = iv;
            presetLabels[i] = tv;

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(64), 1f);
            if (i < 4) clp.rightMargin = dp(8);
            presetRow.addView(card, clp);
        }
        root.addView(presetRow, prlp);

        // --- ROW 2: UNIFIED FAR CLUSTER CONTROLS ---
        LinearLayout clusterCard = new LinearLayout(this);
        clusterCard.setOrientation(LinearLayout.VERTICAL);
        clusterCard.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_CONTAINER, 0x14FFFFFF, 16, 1f));
        clusterCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cclp.bottomMargin = dp(14);

        LinearLayout slidersRow = new LinearLayout(this);
        slidersRow.setOrientation(LinearLayout.HORIZONTAL);

        // Left: Distance slider (1.10m .. 2.30m)
        LinearLayout distCol = new LinearLayout(this);
        distCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout distHdr = new LinearLayout(this);
        distHdr.setOrientation(LinearLayout.HORIZONTAL);
        TextView distLbl = makeCompactLabel(getString(R.string.dock_dist_label));
        distHdr.addView(distLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        distValTv = makeCompactValue(formatMeters(curDistCm));
        distHdr.addView(distValTv);
        distCol.addView(distHdr);

        distSlider = new XrWidgets.XrSlider(this);
        distSlider.configure(110, 230, 5, curDistCm, 130, 165, 200);
        distSlider.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
            @Override
            public void onValueChanged(XrWidgets.XrSlider slider, int value, boolean fromUser) {
                if (fromUser) userDraggingSlider = true;
                curDistCm = value;
                distValTv.setText(formatMeters(value));
            }

            @Override
            public void onTrackingStopped(XrWidgets.XrSlider slider, int value) {
                userDraggingSlider = false;
                curDistCm = value;
                distValTv.setText(formatMeters(value));
                triggerTileApply(false);
            }
        });
        distCol.addView(distSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams dclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dclp.rightMargin = dp(18);
        slidersRow.addView(distCol, dclp);

        // Right: Arc wrap slider (0% .. 100%)
        LinearLayout wrapCol = new LinearLayout(this);
        wrapCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout wrapHdr = new LinearLayout(this);
        wrapHdr.setOrientation(LinearLayout.HORIZONTAL);
        TextView wrapLbl = makeCompactLabel(getString(R.string.dock_wrap_label));
        wrapHdr.addView(wrapLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        wrapValTv = makeCompactValue(curWrapPct + "%");
        wrapHdr.addView(wrapValTv);
        wrapCol.addView(wrapHdr);

        wrapSlider = new XrWidgets.XrSlider(this);
        wrapSlider.configure(0, 100, 5, curWrapPct, 0, 50, 85, 100);
        wrapSlider.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
            @Override
            public void onValueChanged(XrWidgets.XrSlider slider, int value, boolean fromUser) {
                if (fromUser) userDraggingSlider = true;
                curWrapPct = value;
                wrapValTv.setText(value + "%");
            }

            @Override
            public void onTrackingStopped(XrWidgets.XrSlider slider, int value) {
                userDraggingSlider = false;
                curWrapPct = value;
                wrapValTv.setText(value + "%");
                triggerTileApply(false);
            }
        });
        wrapCol.addView(wrapSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        slidersRow.addView(wrapCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        clusterCard.addView(slidersRow);

        // Bottom controls bar: Gap segmented bar + 44dp Pull / Push / Re-center
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(8);

        gapSegBar = new XrWidgets.XrSegmentedBar(
                this,
                new String[]{
                        getString(R.string.dock_gap_tight),
                        getString(R.string.dock_gap_std),
                        getString(R.string.dock_gap_airy)
                },
                gapBucket(curGapCm), true);
        gapSegBar.setOnSegmentSelectedListener((idx, label) -> {
            gapSegBar.setSelectedIndex(idx);
            curGapCm = GAP_VALUES_CM[Math.max(0, Math.min(2, idx))];
            triggerTileApply(false);
        });
        ctrlRow.addView(gapSegBar);

        ctrlRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnPull = makeDockActionBtn(getString(R.string.dock_btn_pull), false);
        btnPull.setOnClickListener(v -> nudgeClusterDistance(-15));
        LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        bp1.rightMargin = dp(8);
        ctrlRow.addView(btnPull, bp1);

        TextView btnPush = makeDockActionBtn(getString(R.string.dock_btn_push), false);
        btnPush.setOnClickListener(v -> nudgeClusterDistance(+15));
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        bp2.rightMargin = dp(8);
        ctrlRow.addView(btnPush, bp2);

        TextView btnRecenter = makeDockActionBtn(getString(R.string.dock_btn_recenter), true);
        btnRecenter.setOnClickListener(v -> triggerTileApply(false));
        ctrlRow.addView(btnRecenter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        clusterCard.addView(ctrlRow, crlp);
        root.addView(clusterCard, cclp);

        // --- ROW 3: MATERIAL 3 OPEN WINDOWS CARD (FILLS REMAINING HEIGHT CLEANLY) ---
        LinearLayout windowsCard = new LinearLayout(this);
        windowsCard.setOrientation(LinearLayout.VERTICAL);
        windowsCard.setBackground(XrTheme.roundedBg(this, XrTheme.SURFACE_CONTAINER, 0x14FFFFFF, 16, 1f));

        TextView winCardHdr = new TextView(this);
        winCardHdr.setText(getString(R.string.dock_windows_hdr));
        winCardHdr.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        winCardHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        winCardHdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        winCardHdr.setPadding(dp(16), dp(12), dp(16), dp(6));
        windowsCard.addView(winCardHdr);

        openWindowsList = new LinearLayout(this);
        openWindowsList.setOrientation(LinearLayout.VERTICAL);
        windowsCard.addView(openWindowsList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout.LayoutParams wclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(windowsCard, wclp);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        updatePresetCardsVisual();
        updateWalkPillVisual();

        Intent svc = new Intent(this, AuraService.class);
        svc.setAction(AuraService.ACTION_START);
        try { startForegroundService(svc); } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        AuraService.addPanelListener(panelListener);
        AuraService.requestPanelState(this);
        refreshDockState();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AuraService.removePanelListener(panelListener);
    }

    private void triggerTileApply(boolean showToastIfEmpty) {
        AuraService.sendTileApply(this, curPreset, curDistCm, curGapCm, curWrapPct, getTaskId());
        if (showToastIfEmpty && countOtherVisibleWindows(AuraService.latestPanelState) == 0) {
            Toast.makeText(this, getString(R.string.dock_toast_no_windows), Toast.LENGTH_SHORT).show();
        }
    }

    private void nudgeClusterDistance(int deltaCm) {
        int next = Math.max(110, Math.min(230, curDistCm + deltaCm));
        int actualDelta = next - curDistCm;
        curDistCm = next;
        distValTv.setText(formatMeters(curDistCm));
        distSlider.setValueQuiet(curDistCm);
        Prefs.putInt(this, Prefs.KEY_TILE_DIST_CM, curDistCm);
        if (AuraService.lastTiledCount > 0 && actualDelta != 0) {
            AuraService.sendTileGroup(this, 0, 0, actualDelta);
        } else {
            triggerTileApply(false);
        }
    }

    private void refreshDockState() {
        if (!userDraggingSlider) {
            curPreset = Math.max(1, Math.min(5, Prefs.getInt(this, Prefs.KEY_TILE_PRESET, AuraService.lastTilePreset)));
            curDistCm = Math.max(110, Math.min(230, Prefs.getInt(this, Prefs.KEY_TILE_DIST_CM, AuraService.lastTileDistCm)));
            curGapCm = Math.max(1, Math.min(10, Prefs.getInt(this, Prefs.KEY_TILE_GAP_CM, AuraService.lastTileGapCm)));
            curWrapPct = Math.max(0, Math.min(100, Prefs.getInt(this, Prefs.KEY_TILE_WRAP_PCT, AuraService.lastTileWrapPct)));
            if (distSlider != null) distSlider.setValueQuiet(curDistCm);
            if (distValTv != null) distValTv.setText(formatMeters(curDistCm));
            if (wrapSlider != null) wrapSlider.setValueQuiet(curWrapPct);
            if (wrapValTv != null) wrapValTv.setText(curWrapPct + "%");
            if (gapSegBar != null) gapSegBar.setSelectedIndex(gapBucket(curGapCm));
            updatePresetCardsVisual();
        }
        updateWalkPillVisual();
        rebuildOpenWindowsList(AuraService.latestPanelState);
    }

    private void updateWalkPillVisual() {
        if (walkPill == null) return;
        boolean following = (AuraService.getFollowMode(getTaskId()) == 2);
        int bg = following ? XrTheme.OK_BG : XrTheme.SURFACE_HIGH;
        int hover = following ? 0x3D81C995 : XrTheme.SURFACE_HIGHEST;
        int border = following ? 0x6681C995 : 0x1FFFFFFF;
        int fg = following ? XrTheme.OK_FG : XrTheme.ON_SURFACE;
        walkPill.setBackground(XrTheme.interactiveBg(this, bg, hover, border, XrTheme.GAZE_HALO, XrTheme.R_PILL, 1f));
        walkIconIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_follow, fg, 18));
        walkLabelTv.setText(getString(following ? R.string.dock_walk_on : R.string.dock_walk_with_me));
        walkLabelTv.setTextColor(fg);
    }

    private void updatePresetCardsVisual() {
        for (int i = 0; i < 5; i++) {
            boolean active = (PRESET_IDS[i] == curPreset);
            int bg = active ? XrTheme.PRIMARY_CONTAINER : XrTheme.SURFACE_CONTAINER;
            int hover = active ? XrTheme.PRIMARY_CONTAINER_HOVER : XrTheme.SURFACE_HIGH;
            int border = active ? 0x66A8C7FA : 0x14FFFFFF;
            int iconTint = active ? XrTheme.PRIMARY : XrTheme.ON_SURFACE_VARIANT;
            int textColor = active ? XrTheme.ON_PRIMARY_CONTAINER : XrTheme.ON_SURFACE;
            if (presetCards[i] != null) {
                presetCards[i].setBackground(XrTheme.interactiveBg(this, bg, hover, border, XrTheme.GAZE_HALO, 14, 1f));
            }
            if (presetIcons[i] != null) {
                presetIcons[i].setImageDrawable(XrTheme.tintedIcon(this, PRESET_ICONS[i], iconTint, 24));
            }
            if (presetLabels[i] != null) {
                presetLabels[i].setTextColor(textColor);
            }
        }
    }

    private void rebuildOpenWindowsList(PanelState st) {
        if (openWindowsList == null) return;
        openWindowsList.removeAllViews();
        int myTid = getTaskId();
        int count = countOtherVisibleWindows(st);

        if (statusChip != null) {
            if (!AuraService.isDaemonConnected) {
                statusChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.common_waiting_connection));
            } else if (AuraService.lastTiledCount > 0) {
                statusChip.setState(XrWidgets.STATUS_OK, getString(R.string.dock_tiled_count, AuraService.lastTiledCount));
            } else {
                statusChip.setState(XrWidgets.STATUS_NEUTRAL, getString(R.string.dock_win_count, count));
            }
        }

        if (st == null || count == 0) {
            openWindowsList.setGravity(Gravity.CENTER);
            LinearLayout emptyWrap = new LinearLayout(this);
            emptyWrap.setOrientation(LinearLayout.VERTICAL);
            emptyWrap.setGravity(Gravity.CENTER);
            emptyWrap.setPadding(dp(24), dp(24), dp(24), dp(28));

            ImageView emptyIv = new ImageView(this);
            emptyIv.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_layers, XrTheme.ON_SURFACE_MUTED, 28));
            LinearLayout.LayoutParams eilp = new LinearLayout.LayoutParams(dp(28), dp(28));
            eilp.bottomMargin = dp(8);
            emptyWrap.addView(emptyIv, eilp);

            TextView emptyTv = new TextView(this);
            emptyTv.setText(getString(R.string.dock_windows_empty));
            emptyTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            emptyTv.setGravity(Gravity.CENTER);
            emptyWrap.addView(emptyTv);
            openWindowsList.addView(emptyWrap);
            return;
        }

        openWindowsList.setGravity(Gravity.TOP);
        Locale loc = LocaleHelper.getActiveLocale(this);
        int idx = 0;
        for (PanelState.TaskEntry task : st.tasks) {
            if (task.taskId == myTid || !task.visible) continue;
            if (idx > 0) XrWidgets.addInsetDivider(this, openWindowsList);
            idx++;

            int fMode = AuraService.getFollowMode(task.taskId);
            boolean following = (fMode > 0);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(16), dp(10), dp(16), dp(10));

            // Real 36dp full-color native Android App Icon
            ImageView iconView = new ImageView(this);
            iconView.setImageDrawable(XrTheme.loadAppIcon(this, task.pkg));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(36), dp(36));
            ilp.rightMargin = dp(12);
            row.addView(iconView, ilp);

            LinearLayout txtCol = new LinearLayout(this);
            txtCol.setOrientation(LinearLayout.VERTICAL);

            TextView nameTv = new TextView(this);
            nameTv.setText(UiLabels.friendlyAppName(task.pkg, resolvePmLabel(task.pkg), loc));
            nameTv.setTextColor(XrTheme.ON_SURFACE);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            txtCol.addView(nameTv);

            TextView subTv = new TextView(this);
            subTv.setText(getString(following ? R.string.dock_win_state_walking : R.string.dock_win_state_wall));
            subTv.setTextColor(following ? XrTheme.OK_FG : XrTheme.ON_SURFACE_VARIANT);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            subTv.setSingleLine(true);
            subTv.setPadding(0, dp(2), 0, 0);
            txtCol.addView(subTv);

            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.rightMargin = dp(10);
            row.addView(txtCol, tlp);

            final int tid = task.taskId;

            // Compact 1-tap Pull near tonal button (glides window to 0.45m for 2-finger poke)
            TextView pullNearBtn = makeDockActionBtn(getString(R.string.dock_btn_pull_near), true);
            pullNearBtn.setOnClickListener(v -> AuraService.sendBringWindowNear(this, tid, 45));
            LinearLayout.LayoutParams pnl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            pnl.rightMargin = dp(8);
            row.addView(pullNearBtn, pnl);

            // Right-aligned tactile Arm's-Reach toggle pill (40dp height)
            LinearLayout togglePill = new LinearLayout(this);
            togglePill.setOrientation(LinearLayout.HORIZONTAL);
            togglePill.setGravity(Gravity.CENTER_VERTICAL);
            togglePill.setPadding(dp(12), 0, dp(14), 0);
            togglePill.setClickable(true);
            togglePill.setFocusable(true);
            int pBg = following ? XrTheme.OK_BG : XrTheme.SURFACE_HIGH;
            int pHover = following ? 0x3D81C995 : XrTheme.SURFACE_HIGHEST;
            int pBorder = following ? 0x6681C995 : 0x1FFFFFFF;
            int pFg = following ? XrTheme.OK_FG : XrTheme.ON_SURFACE;
            togglePill.setBackground(XrTheme.interactiveBg(this, pBg, pHover, pBorder, XrTheme.GAZE_HALO, XrTheme.R_PILL, 1f));

            ImageView fIcon = new ImageView(this);
            fIcon.setImageDrawable(XrTheme.tintedIcon(this, R.drawable.ic_xr_follow, pFg, 16));
            LinearLayout.LayoutParams filp = new LinearLayout.LayoutParams(dp(16), dp(16));
            filp.rightMargin = dp(6);
            togglePill.addView(fIcon, filp);

            TextView fLbl = new TextView(this);
            fLbl.setText(getString(R.string.follow_mode_mini));
            fLbl.setTextColor(pFg);
            fLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            fLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            fLbl.setSingleLine(true);
            togglePill.addView(fLbl);

            togglePill.setOnClickListener(v -> {
                int cur = AuraService.getFollowMode(tid);
                AuraService.sendFollowMode(this, tid, cur > 0 ? 0 : 2);
            });
            row.addView(togglePill, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

            openWindowsList.addView(row);
        }
    }

    private int countOtherVisibleWindows(PanelState st) {
        if (st == null) return 0;
        int myTid = getTaskId();
        int n = 0;
        for (PanelState.TaskEntry t : st.tasks) {
            if (t.taskId != myTid && t.visible) n++;
        }
        return n;
    }

    private TextView makeCompactLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private TextView makeCompactValue(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(XrTheme.PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private TextView makeDockActionBtn(String label, boolean tonal) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(14), 0, dp(14), 0);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setTextColor(tonal ? XrTheme.ON_PRIMARY_CONTAINER : XrTheme.ON_SURFACE);
        btn.setBackground(XrTheme.interactiveBg(
                this,
                tonal ? XrTheme.PRIMARY_CONTAINER : XrTheme.SURFACE_HIGH,
                tonal ? XrTheme.PRIMARY_CONTAINER_HOVER : XrTheme.SURFACE_HIGHEST,
                0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
        return btn;
    }

    private static int gapBucket(int gapCm) {
        if (gapCm <= 2) return 0;
        if (gapCm >= 5) return 2;
        return 1;
    }

    private static String formatMeters(int cm) {
        return String.format(Locale.US, "%.2f m", cm / 100f);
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
}
