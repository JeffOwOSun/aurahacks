package com.xreal.aurahacks;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Android XR Material 3 Spatial Dark floating overlay control sheet (v1.5) for:
 *  1. Global Adaptive Curvature (top-down concave preview & 0-150% slider)
 *  2. Window Text Sharpness (1.0x / 1.5x / 2.0x / 3.0x)
 *  3. Per-Window Independent Overrides with real 40dp native App Icons (zero Task #)
 *  4. Tactile top drag handle pill so the floating window can be moved anywhere out of center view
 *     (double-tap handle to reset to default offset placement).
 */
public final class CurvedPanelSheet {

    public interface Actions {
        void onGlobalChanged(int strengthPct, float minAspect, float supersample);
        void onOverrideChanged(String key, int overrideVal);
        void onFollowModeChanged(int taskId, int mode);
        void onRefreshRequested();
        void onCloseRequested();
    }

    public interface DragHandler {
        void onDragDelta(int dx, int dy);
        void onDragEnd();
        void onResetPosition();
    }

    private static final int OVERLAY_SURFACE = 0xEC141519;
    private static final int OVERLAY_RIM = 0x1FFFFFFF;
    private static final int HANDLE_IDLE = 0x3DFFFFFF;
    private static final int HANDLE_ACTIVE = 0x80A8C7FA;

    private final Context ctx;
    private final Actions actions;
    private DragHandler dragHandler;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> pmLabelCache = new HashMap<>();

    private LinearLayout rootCard;
    private XrWidgets.XrStatusChip statusChip;
    private CurvedDiagramView diagramView;
    private TextView txtStrengthVal;
    private XrWidgets.XrSlider sliderStrength;
    private final TextView[] presetStrengthChips = new TextView[4];
    private final int[] presetStrengthVals = {0, 50, 100, 135};
    private XrWidgets.XrSegmentedBar aspectBar;
    private final float[] aspectVals = {PanelState.ASPECT_ULTRAWIDE, PanelState.ASPECT_16_10, PanelState.ASPECT_ALL};

    private TextView txtTasksHeader;
    private LinearLayout tasksContainer;

    private TextView txtSsVal;
    private XrWidgets.XrSegmentedBar ssBar;

    private int curStrength;
    private float curMinAspect;
    private float curSupersample;
    private boolean userDraggingGlobal = false;
    private long lastLiveSendMs = 0L;
    private long lastOvSendMs = 0L;

    public CurvedPanelSheet(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        this.curStrength = Prefs.getInt(ctx, Prefs.KEY_CURVE_STRENGTH, 85);
        this.curMinAspect = Prefs.getFloat(ctx, Prefs.KEY_CURVE_MIN_ASPECT, PanelState.ASPECT_16_10);
        this.curSupersample = Prefs.getFloat(ctx, Prefs.KEY_PANEL_SUPERSAMPLE, 2.0f);
    }

    public void setDragHandler(DragHandler handler) {
        this.dragHandler = handler;
    }

    public View buildView() {
        rootCard = new LinearLayout(ctx);
        rootCard.setOrientation(LinearLayout.VERTICAL);
        rootCard.setPadding(dp(20), dp(10), dp(20), dp(18));
        rootCard.setBackground(XrTheme.roundedBg(ctx, OVERLAY_SURFACE, OVERLAY_RIM, XrTheme.R_DIALOG, 1f));

        // --- Tactile Top Drag Handle Pill (40dp x 4dp) ---
        LinearLayout handleBar = new LinearLayout(ctx);
        handleBar.setOrientation(LinearLayout.VERTICAL);
        handleBar.setGravity(Gravity.CENTER_HORIZONTAL);
        handleBar.setPadding(0, dp(4), 0, dp(8));
        handleBar.setContentDescription(ctx.getString(R.string.curved_sheet_drag_hint));

        final View handlePill = new View(ctx);
        handlePill.setBackground(XrTheme.roundedBg(ctx, HANDLE_IDLE, 0, XrTheme.R_PILL, 0f));
        handleBar.addView(handlePill, new LinearLayout.LayoutParams(dp(40), dp(4)));
        rootCard.addView(handleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // --- Header (Zero jargon, zero emoji; title region also draggable) ---
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(ctx);
        title.setText(ctx.getString(R.string.curved_sheet_title));
        title.setTextColor(XrTheme.ON_SURFACE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleCol.addView(title);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusChip = new XrWidgets.XrStatusChip(ctx);
        statusChip.setState(XrWidgets.STATUS_OK, ctx.getString(R.string.common_live_active));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.rightMargin = dp(8);
        header.addView(statusChip, chipLp);

        View btnRefresh = makeCircleIconBtn(R.drawable.ic_xr_refresh, ctx.getString(R.string.curved_refresh_windows));
        btnRefresh.setOnClickListener(v -> actions.onRefreshRequested());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        rLp.rightMargin = dp(8);
        header.addView(btnRefresh, rLp);

        View btnClose = makeCircleIconBtn(R.drawable.ic_xr_close, ctx.getString(R.string.common_close));
        btnClose.setOnClickListener(v -> actions.onCloseRequested());
        header.addView(btnClose, new LinearLayout.LayoutParams(dp(44), dp(44)));
        rootCard.addView(header);

        attachDragBehavior(handleBar, handlePill);
        attachDragBehavior(titleCol, handlePill);

        // --- Scrollable body ---
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(14), 0, dp(4));
        scroll.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootCard.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ==================== SECTION 1: Global Curvature ====================
        LinearLayout secCurve = XrWidgets.makePrefCard(ctx);
        LinearLayout curveBlock = XrWidgets.makePrefBlock(ctx);

        LinearLayout visRow = new LinearLayout(ctx);
        visRow.setOrientation(LinearLayout.HORIZONTAL);
        visRow.setGravity(Gravity.CENTER_VERTICAL);
        visRow.setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        visRow.setPadding(dp(14), dp(10), dp(12), dp(10));

        LinearLayout visInfo = new LinearLayout(ctx);
        visInfo.setOrientation(LinearLayout.VERTICAL);
        txtStrengthVal = new TextView(ctx);
        txtStrengthVal.setTextColor(XrTheme.ON_SURFACE);
        txtStrengthVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        txtStrengthVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        visInfo.addView(txtStrengthVal);

        TextView visSub = new TextView(ctx);
        visSub.setText(ctx.getString(R.string.curved_sheet_vis_desc));
        visSub.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        visSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        visSub.setPadding(0, dp(2), 0, 0);
        visInfo.addView(visSub);
        visRow.addView(visInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        diagramView = new CurvedDiagramView(ctx);
        visRow.addView(diagramView, new LinearLayout.LayoutParams(dp(148), dp(58)));

        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.bottomMargin = dp(10);
        curveBlock.addView(visRow, vlp);

        sliderStrength = new XrWidgets.XrSlider(ctx);
        sliderStrength.configure(0, 150, 1, curStrength, 0, 50, 100, 135);
        sliderStrength.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
            @Override
            public void onValueChanged(XrWidgets.XrSlider slider, int value, boolean fromUser) {
                if (fromUser) userDraggingGlobal = true;
                curStrength = value;
                updateGlobalVisuals();
                if (fromUser) emitGlobalThrottled(false);
            }

            @Override
            public void onTrackingStopped(XrWidgets.XrSlider slider, int value) {
                userDraggingGlobal = false;
                curStrength = value;
                updateGlobalVisuals();
                emitGlobalThrottled(true);
            }
        });
        curveBlock.addView(sliderStrength, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] presetLabels = {
                ctx.getString(R.string.curved_preset_0),
                ctx.getString(R.string.curved_preset_50),
                ctx.getString(R.string.curved_preset_100),
                ctx.getString(R.string.curved_preset_135)
        };
        for (int i = 0; i < 4; i++) {
            final int val = presetStrengthVals[i];
            TextView chip = XrWidgets.makeChoiceChip(ctx, presetLabels[i]);
            chip.setPadding(dp(8), 0, dp(8), 0);
            chip.setHeight(dp(36));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setOnClickListener(v -> {
                curStrength = val;
                sliderStrength.setValueQuiet(val);
                updateGlobalVisuals();
                emitGlobalThrottled(true);
            });
            presetStrengthChips[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i < 3) clp.rightMargin = dp(6);
            chipRow.addView(chip, clp);
        }
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.topMargin = dp(6);
        chlp.bottomMargin = dp(12);
        curveBlock.addView(chipRow, chlp);

        aspectBar = new XrWidgets.XrSegmentedBar(
                ctx,
                new String[]{
                        ctx.getString(R.string.curved_aspect_uw),
                        ctx.getString(R.string.curved_aspect_16_10),
                        ctx.getString(R.string.curved_aspect_all)
                },
                PanelState.aspectBucket(curMinAspect), false);
        aspectBar.setOnSegmentSelectedListener((idx, label) -> {
            curMinAspect = aspectVals[idx];
            aspectBar.setSelectedIndex(idx);
            emitGlobalThrottled(true);
        });
        curveBlock.addView(aspectBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        secCurve.addView(curveBlock);
        body.addView(secCurve);

        // ==================== SECTION 2: Window Text Sharpness ====================
        LinearLayout secSs = XrWidgets.makePrefCard(ctx);
        LinearLayout ssBlock = XrWidgets.makePrefBlock(ctx);
        LinearLayout ssHdr = new LinearLayout(ctx);
        ssHdr.setOrientation(LinearLayout.HORIZONTAL);
        ssHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView lblSs = new TextView(ctx);
        lblSs.setText(ctx.getString(R.string.curved_sharpness_title));
        lblSs.setTextColor(XrTheme.ON_SURFACE);
        lblSs.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        lblSs.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ssHdr.addView(lblSs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        txtSsVal = new TextView(ctx);
        txtSsVal.setTextColor(XrTheme.PRIMARY);
        txtSsVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        txtSsVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ssHdr.addView(txtSsVal);
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.bottomMargin = dp(10);
        ssBlock.addView(ssHdr, shlp);

        ssBar = new XrWidgets.XrSegmentedBar(
                ctx,
                new String[]{
                        ctx.getString(R.string.sharpness_10),
                        ctx.getString(R.string.sharpness_15),
                        ctx.getString(R.string.sharpness_20),
                        ctx.getString(R.string.sharpness_30)
                },
                UiLabels.sharpnessBucket(curSupersample), false);
        ssBar.setOnSegmentSelectedListener((idx, label) -> {
            curSupersample = UiLabels.sharpnessFromBucket(idx);
            ssBar.setSelectedIndex(idx);
            updateGlobalVisuals();
            emitGlobalThrottled(true);
        });
        ssBlock.addView(ssBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        secSs.addView(ssBlock);
        LinearLayout.LayoutParams sec2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sec2Lp.topMargin = dp(10);
        body.addView(secSs, sec2Lp);

        // ==================== SECTION 3: Per-Window Overrides ====================
        LinearLayout secTasks = XrWidgets.makePrefCard(ctx);
        LinearLayout taskHdrBox = new LinearLayout(ctx);
        taskHdrBox.setOrientation(LinearLayout.HORIZONTAL);
        taskHdrBox.setPadding(dp(20), dp(14), dp(20), dp(8));
        txtTasksHeader = new TextView(ctx);
        txtTasksHeader.setText(ctx.getString(R.string.curved_sec_windows));
        txtTasksHeader.setTextColor(XrTheme.PRIMARY);
        txtTasksHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        txtTasksHeader.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        taskHdrBox.addView(txtTasksHeader);
        secTasks.addView(taskHdrBox);

        tasksContainer = new LinearLayout(ctx);
        tasksContainer.setOrientation(LinearLayout.VERTICAL);
        secTasks.addView(tasksContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams sec3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sec3Lp.topMargin = dp(10);
        body.addView(secTasks, sec3Lp);

        bindState(AuraService.latestPanelState);
        return rootCard;
    }

    private void attachDragBehavior(View target, View handlePill) {
        final float[] lastRaw = new float[2];
        final float[] downRaw = new float[2];
        final boolean[] moved = new boolean[1];
        final long[] lastTapMs = new long[1];
        final float slop = XrTheme.dpf(ctx, 8f);

        target.setOnHoverListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_HOVER_ENTER) {
                handlePill.setBackground(XrTheme.roundedBg(ctx, HANDLE_ACTIVE, 0, XrTheme.R_PILL, 0f));
            } else if (act == MotionEvent.ACTION_HOVER_EXIT) {
                handlePill.setBackground(XrTheme.roundedBg(ctx, HANDLE_IDLE, 0, XrTheme.R_PILL, 0f));
            }
            return false;
        });

        target.setOnTouchListener((v, ev) -> {
            if (dragHandler == null) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastRaw[0] = downRaw[0] = ev.getRawX();
                    lastRaw[1] = downRaw[1] = ev.getRawY();
                    moved[0] = false;
                    handlePill.setBackground(XrTheme.roundedBg(ctx, HANDLE_ACTIVE, 0, XrTheme.R_PILL, 0f));
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float rx = ev.getRawX();
                    float ry = ev.getRawY();
                    if (!moved[0] && Math.hypot(rx - downRaw[0], ry - downRaw[1]) >= slop) {
                        moved[0] = true;
                    }
                    if (moved[0]) {
                        int dx = Math.round(rx - lastRaw[0]);
                        int dy = Math.round(ry - lastRaw[1]);
                        if (dx != 0 || dy != 0) {
                            lastRaw[0] = rx;
                            lastRaw[1] = ry;
                            dragHandler.onDragDelta(dx, dy);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handlePill.setBackground(XrTheme.roundedBg(ctx, HANDLE_IDLE, 0, XrTheme.R_PILL, 0f));
                    if (moved[0]) {
                        dragHandler.onDragEnd();
                    } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        long now = System.currentTimeMillis();
                        if (now - lastTapMs[0] <= 340L) {
                            lastTapMs[0] = 0L;
                            dragHandler.onResetPosition();
                        } else {
                            lastTapMs[0] = now;
                        }
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    public void bindState(PanelState st) {
        if (rootCard == null || st == null) return;
        main.post(() -> {
            if (!userDraggingGlobal) {
                curStrength = st.strengthPct;
                curMinAspect = st.minAspect;
                curSupersample = st.supersample;
                sliderStrength.setValueQuiet(curStrength);
                aspectBar.setSelectedIndex(PanelState.aspectBucket(curMinAspect));
                ssBar.setSelectedIndex(UiLabels.sharpnessBucket(curSupersample));
            }
            if (AuraService.isDaemonConnected) {
                statusChip.setState(XrWidgets.STATUS_OK, ctx.getString(R.string.common_live_active));
            } else {
                statusChip.setState(XrWidgets.STATUS_NEUTRAL, ctx.getString(R.string.common_waiting_connection));
            }
            updateGlobalVisuals();
            rebuildTasksList(st);
        });
    }

    private void updateGlobalVisuals() {
        Locale loc = LocaleHelper.getActiveLocale(ctx);
        if (txtStrengthVal != null) {
            txtStrengthVal.setText(UiLabels.friendlyStrengthLabel(curStrength, loc));
        }
        if (diagramView != null) {
            diagramView.setStrengthPct(curStrength);
        }
        for (int i = 0; i < presetStrengthChips.length; i++) {
            XrWidgets.styleChoiceChip(presetStrengthChips[i],
                    Math.abs(curStrength - presetStrengthVals[i]) <= 2);
        }
        if (txtSsVal != null) {
            txtSsVal.setText(String.format(Locale.US, "%.1f×", curSupersample));
        }
    }

    private void rebuildTasksList(PanelState st) {
        if (tasksContainer == null) return;
        tasksContainer.removeAllViews();

        txtTasksHeader.setText(st.tasks.isEmpty()
                ? ctx.getString(R.string.curved_sec_windows)
                : ctx.getString(R.string.curved_sheet_windows_count, st.tasks.size()));

        Set<String> shownKeys = new HashSet<>();
        if (st.tasks.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(ctx.getString(R.string.curved_sheet_windows_empty));
            empty.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            empty.setPadding(dp(20), dp(8), dp(20), dp(16));
            tasksContainer.addView(empty);
        } else {
            for (int i = 0; i < st.tasks.size(); i++) {
                PanelState.TaskEntry task = st.tasks.get(i);
                shownKeys.add(task.pkg);
                shownKeys.add("task:" + task.taskId);
                if (i > 0) XrWidgets.addInsetDivider(ctx, tasksContainer);
                tasksContainer.addView(buildTaskRow(task));
            }
        }

        boolean headerAdded = false;
        for (Map.Entry<String, Integer> entry : st.savedRules.entrySet()) {
            String key = entry.getKey();
            if (shownKeys.contains(key)) continue;
            if (!headerAdded) {
                XrWidgets.addInsetDivider(ctx, tasksContainer);
                TextView sub = new TextView(ctx);
                sub.setText(ctx.getString(R.string.curved_sheet_offline_hdr));
                sub.setTextColor(XrTheme.ON_SURFACE_MUTED);
                sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                sub.setPadding(dp(20), dp(12), dp(20), dp(4));
                tasksContainer.addView(sub);
                headerAdded = true;
            }
            tasksContainer.addView(buildSavedOfflineRow(key, entry.getValue()));
        }
    }

    private View buildTaskRow(PanelState.TaskEntry task) {
        Locale loc = LocaleHelper.getActiveLocale(ctx);
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(12));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iconView = new ImageView(ctx);
        iconView.setImageDrawable(XrTheme.loadAppIcon(ctx, task.pkg));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
        ilp.rightMargin = dp(14);
        top.addView(iconView, ilp);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(ctx);
        nameTv.setText(UiLabels.friendlyAppName(task.pkg, resolvePmLabel(task.pkg), loc));
        nameTv.setTextColor(XrTheme.ON_SURFACE);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(nameTv);

        TextView subTv = new TextView(ctx);
        subTv.setText(UiLabels.windowResolutionSubtitle(task.width, task.height, task.visible, loc));
        subTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        subTv.setSingleLine(true);
        subTv.setPadding(0, dp(2), 0, 0);
        textCol.addView(subTv);
        top.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final String ruleKey = (task.pkg != null && !task.pkg.isEmpty()) ? task.pkg : ("task:" + task.taskId);
        int curMode = (task.overrideVal < 0) ? 0 : (task.overrideVal == 0 ? 1 : 2);
        String customLabel = (task.overrideVal > 0) ? (task.overrideVal + "%") : ctx.getString(R.string.common_custom);

        XrWidgets.XrSegmentedBar seg = new XrWidgets.XrSegmentedBar(
                ctx,
                new String[]{
                        ctx.getString(R.string.common_auto),
                        ctx.getString(R.string.tile_curved_flat),
                        customLabel
                },
                curMode, true);
        seg.setOnSegmentSelectedListener((idx, label) -> {
            if (idx == 0) {
                actions.onOverrideChanged(ruleKey, -1);
            } else if (idx == 1) {
                actions.onOverrideChanged(ruleKey, 0);
            } else {
                int initPct = (task.overrideVal > 0) ? task.overrideVal
                        : Math.max(50, Math.min(130, curStrength > 0 ? curStrength : 100));
                actions.onOverrideChanged(ruleKey, initPct);
            }
        });
        top.addView(seg);
        wrap.addView(top);

        if (task.overrideVal > 0) {
            LinearLayout customBar = new LinearLayout(ctx);
            customBar.setOrientation(LinearLayout.HORIZONTAL);
            customBar.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cbLp.topMargin = dp(4);
            cbLp.leftMargin = dp(54);

            XrWidgets.XrSlider sb = new XrWidgets.XrSlider(ctx);
            sb.configure(10, 150, 1, task.overrideVal, 50, 100, 135);

            TextView valTv = new TextView(ctx);
            valTv.setText(task.overrideVal + "%");
            valTv.setTextColor(XrTheme.PRIMARY);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            valTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            valTv.setGravity(Gravity.END);

            sb.setOnValueChangeListener(new XrWidgets.XrSlider.OnValueChangeListener() {
                @Override
                public void onValueChanged(XrWidgets.XrSlider slider, int pct, boolean fromUser) {
                    valTv.setText(pct + "%");
                    seg.setOptionLabel(2, pct + "%");
                    if (fromUser) {
                        long now = System.currentTimeMillis();
                        if (now - lastOvSendMs >= 65L) {
                            lastOvSendMs = now;
                            actions.onOverrideChanged(ruleKey, pct);
                        }
                    }
                }

                @Override
                public void onTrackingStopped(XrWidgets.XrSlider slider, int pct) {
                    actions.onOverrideChanged(ruleKey, pct);
                }
            });

            customBar.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            customBar.addView(valTv, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
            wrap.addView(customBar, cbLp);
        }

        // Compact 3-way Body-Anchored Follow Mode row (Fixed | Follow | Arm's reach)
        LinearLayout followRow = new LinearLayout(ctx);
        followRow.setOrientation(LinearLayout.HORIZONTAL);
        followRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        frLp.topMargin = dp(8);
        frLp.leftMargin = dp(54);

        TextView followLbl = new TextView(ctx);
        followLbl.setText(ctx.getString(R.string.follow_row_label));
        followLbl.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        followLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        followLbl.setSingleLine(true);
        followRow.addView(followLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int curFollow = AuraService.getFollowMode(task.taskId);
        XrWidgets.XrSegmentedBar followSeg = new XrWidgets.XrSegmentedBar(
                ctx,
                new String[]{
                        ctx.getString(R.string.follow_mode_fixed),
                        ctx.getString(R.string.follow_mode_follow),
                        ctx.getString(R.string.follow_mode_mini)
                },
                curFollow, true);
        followSeg.setOnSegmentSelectedListener((idx, label) -> {
            followSeg.setSelectedIndex(idx);
            actions.onFollowModeChanged(task.taskId, idx);
        });
        followRow.addView(followSeg);
        wrap.addView(followRow, frLp);

        return wrap;
    }

    private View buildSavedOfflineRow(String key, int val) {
        Locale loc = LocaleHelper.getActiveLocale(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(10), dp(20), dp(10));

        ImageView iconView = new ImageView(ctx);
        iconView.setImageDrawable(XrTheme.loadAppIcon(ctx, key));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), dp(34));
        ilp.rightMargin = dp(12);
        row.addView(iconView, ilp);

        TextView label = new TextView(ctx);
        String name = UiLabels.friendlyAppName(key, resolvePmLabel(key), loc);
        String modeStr = (val == 0) ? ctx.getString(R.string.common_force_flat) : (val + "%");
        label.setText(name + " · " + modeStr);
        label.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clear = XrWidgets.makeButton(ctx, ctx.getString(R.string.common_reset_auto), 0, XrWidgets.BTN_SECONDARY, true);
        clear.setOnClickListener(v -> actions.onOverrideChanged(key, -1));
        row.addView(clear);
        return row;
    }

    private View makeCircleIconBtn(int iconRes, String contentDesc) {
        ImageView iv = new ImageView(ctx);
        iv.setContentDescription(contentDesc);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        Drawable d = XrTheme.tintedIcon(ctx, iconRes, XrTheme.ON_SURFACE, 20);
        iv.setImageDrawable(d);
        iv.setBackground(XrTheme.interactiveBg(ctx, XrTheme.SURFACE_HIGH, XrTheme.SURFACE_HIGHEST,
                0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
        iv.setClickable(true);
        iv.setFocusable(true);
        return iv;
    }

    private void emitGlobalThrottled(boolean immediate) {
        long now = System.currentTimeMillis();
        if (!immediate && (now - lastLiveSendMs) < 40L) return;
        lastLiveSendMs = now;
        Prefs.putInt(ctx, Prefs.KEY_CURVE_STRENGTH, curStrength);
        Prefs.putFloat(ctx, Prefs.KEY_CURVE_MIN_ASPECT, curMinAspect);
        Prefs.putFloat(ctx, Prefs.KEY_PANEL_SUPERSAMPLE, curSupersample);
        actions.onGlobalChanged(curStrength, curMinAspect, curSupersample);
    }

    private String resolvePmLabel(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("task:")) return "";
        String cached = pmLabelCache.get(pkg);
        if (cached != null) return cached;
        String label = "";
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) label = cs.toString();
        } catch (Throwable ignored) {}
        pmLabelCache.put(pkg, label);
        return label;
    }

    private int dp(int v) {
        return XrTheme.dp(ctx, v);
    }
}
