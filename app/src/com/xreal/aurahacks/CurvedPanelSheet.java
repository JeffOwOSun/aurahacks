package com.xreal.aurahacks;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Android XR SystemUI-styled translucent frosted-glass floating control sheet for:
 *  1. Global Adaptive Wrap Strength (0%..150%, presets, aspect scope)
 *  2. Per-Window Independent Overrides (Auto / Force Flat / Custom %) with live hot-reload
 *  3. SpaceFlinger 2D Precomposition Supersampling Sharpness (1.0x..3.0x, 4K clamped)
 */
public final class CurvedPanelSheet {

    public interface Actions {
        void onGlobalChanged(int strengthPct, float minAspect, float supersample);
        void onOverrideChanged(String key, int overrideVal); // -1 = auto, 0 = flat, 1..150 = custom
        void onRefreshRequested();
        void onCloseRequested();
    }

    private final Context ctx;
    private final Actions actions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> appLabelCache = new HashMap<>();

    private LinearLayout rootCard;
    private TextView txtStatusPill;
    private TextView txtStrengthVal;
    private SeekBar seekStrength;
    private final TextView[] presetStrengthBtns = new TextView[4];
    private final int[] presetStrengthVals = {0, 50, 100, 135};
    private final TextView[] aspectBtns = new TextView[3];
    private final float[] aspectVals = {PanelState.ASPECT_ULTRAWIDE, PanelState.ASPECT_16_10, PanelState.ASPECT_ALL};

    private TextView txtTasksHeader;
    private LinearLayout tasksContainer;

    private TextView txtSsVal;
    private SeekBar seekSs;
    private final TextView[] presetSsBtns = new TextView[4];
    private final float[] presetSsVals = {1.0f, 1.5f, 2.0f, 3.0f};

    private int curStrength = 85;
    private float curMinAspect = PanelState.ASPECT_16_10;
    private float curSupersample = 2.0f;
    private boolean bindingUi = false;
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

    public View buildView() {
        rootCard = new LinearLayout(ctx);
        rootCard.setOrientation(LinearLayout.VERTICAL);
        rootCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        rootCard.setBackground(makeRoundedBg(0xE8131A26, 0x4D8AB4F8, 24, 1));

        // --- Header ---
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("空间曲面与锐度");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(title);

        txtStatusPill = new TextView(ctx);
        txtStatusPill.setText("SpaceFlinger v2.0 · 实时热更新");
        txtStatusPill.setTextColor(0xFF93C5FD);
        txtStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        titleCol.addView(txtStatusPill);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnRefresh = makeIconChip("刷新", 0xFF223047, 0xFFCBD5E1);
        btnRefresh.setOnClickListener(v -> actions.onRefreshRequested());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = dp(8);
        header.addView(btnRefresh, rLp);

        TextView btnClose = makeIconChip("✕", 0xFF293447, 0xFFFFFFFF);
        btnClose.setOnClickListener(v -> actions.onCloseRequested());
        header.addView(btnClose);
        rootCard.addView(header);

        // --- Scrollable body so many tasks never overflow FOV ---
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(12), 0, dp(4));
        scroll.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = dp(4);
        rootCard.addView(scroll, scrollLp);

        // ==================== SECTION 1: Global Wrap Strength ====================
        LinearLayout secCurve = makeSectionCard();

        LinearLayout curveTitleRow = new LinearLayout(ctx);
        curveTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        curveTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView lblCurve = makeSectionLabel("全局弯曲度 (包裹强度)");
        curveTitleRow.addView(lblCurve, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        txtStrengthVal = new TextView(ctx);
        txtStrengthVal.setTextColor(0xFF38BDF8);
        txtStrengthVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        txtStrengthVal.setTypeface(Typeface.DEFAULT_BOLD);
        curveTitleRow.addView(txtStrengthVal);
        secCurve.addView(curveTitleRow);

        seekStrength = new SeekBar(ctx);
        seekStrength.setMax(150);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(8);
        sLp.bottomMargin = dp(8);
        secCurve.addView(seekStrength, sLp);

        seekStrength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (bindingUi) return;
                curStrength = progress;
                updateGlobalWidgetsVisual();
                if (fromUser) {
                    emitGlobalThrottled(false);
                }
            }
            @Override
            public void onStartTrackingTouch(SeekBar sb) { userDraggingGlobal = true; }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userDraggingGlobal = false;
                emitGlobalThrottled(true);
            }
        });

        // Quick Strength Presets
        LinearLayout presetRow = new LinearLayout(ctx);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] presetLabels = {"平面 0%", "柔和 50%", "等距 100%", "沉浸 135%"};
        for (int i = 0; i < 4; i++) {
            final int val = presetStrengthVals[i];
            TextView chip = makePillChip(presetLabels[i]);
            chip.setOnClickListener(v -> {
                curStrength = val;
                bindingUi = true;
                seekStrength.setProgress(val);
                bindingUi = false;
                updateGlobalWidgetsVisual();
                emitGlobalThrottled(true);
            });
            presetStrengthBtns[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(32), 1f);
            if (i < 3) clp.rightMargin = dp(6);
            presetRow.addView(chip, clp);
        }
        secCurve.addView(presetRow);

        // Aspect Ratio Scope Row
        LinearLayout aspHeader = new LinearLayout(ctx);
        aspHeader.setOrientation(LinearLayout.HORIZONTAL);
        aspHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ahLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ahLp.topMargin = dp(10);
        ahLp.bottomMargin = dp(6);
        TextView lblAsp = new TextView(ctx);
        lblAsp.setText("自动生效比例");
        lblAsp.setTextColor(0xFF94A3B8);
        lblAsp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        aspHeader.addView(lblAsp);
        secCurve.addView(aspHeader, ahLp);

        LinearLayout aspRow = new LinearLayout(ctx);
        aspRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] aspLabels = {"仅超宽 (≥21:9)", "含 16:10", "全部窗口"};
        for (int i = 0; i < 3; i++) {
            final float aval = aspectVals[i];
            TextView chip = makePillChip(aspLabels[i]);
            chip.setOnClickListener(v -> {
                curMinAspect = aval;
                updateGlobalWidgetsVisual();
                emitGlobalThrottled(true);
            });
            aspectBtns[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(32), 1f);
            if (i < 2) clp.rightMargin = dp(6);
            aspRow.addView(chip, clp);
        }
        secCurve.addView(aspRow);
        body.addView(secCurve);

        // ==================== SECTION 2: Per-Window Overrides ====================
        LinearLayout secTasks = makeSectionCard();
        LinearLayout.LayoutParams sec2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sec2Lp.topMargin = dp(10);

        txtTasksHeader = makeSectionLabel("单窗口独立覆盖 (当前运行窗口)");
        secTasks.addView(txtTasksHeader);

        tasksContainer = new LinearLayout(ctx);
        tasksContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tcLp.topMargin = dp(8);
        secTasks.addView(tasksContainer, tcLp);
        body.addView(secTasks, sec2Lp);

        // ==================== SECTION 3: Supersampling Sharpness ====================
        LinearLayout secSs = makeSectionCard();
        LinearLayout.LayoutParams sec3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sec3Lp.topMargin = dp(10);

        LinearLayout ssTitleRow = new LinearLayout(ctx);
        ssTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        ssTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView lblSs = makeSectionLabel("SpaceFlinger 超采样锐度");
        ssTitleRow.addView(lblSs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        txtSsVal = new TextView(ctx);
        txtSsVal.setTextColor(0xFFA78BFA);
        txtSsVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        txtSsVal.setTypeface(Typeface.DEFAULT_BOLD);
        ssTitleRow.addView(txtSsVal);
        secSs.addView(ssTitleRow);

        seekSs = new SeekBar(ctx);
        seekSs.setMax(20); // 0..20 => 1.0x..3.0x (step 0.1x)
        LinearLayout.LayoutParams ssBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ssBarLp.topMargin = dp(6);
        ssBarLp.bottomMargin = dp(6);
        secSs.addView(seekSs, ssBarLp);

        seekSs.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (bindingUi) return;
                curSupersample = 1.0f + progress * 0.1f;
                updateGlobalWidgetsVisual();
                if (fromUser) emitGlobalThrottled(false);
            }
            @Override
            public void onStartTrackingTouch(SeekBar sb) { userDraggingGlobal = true; }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userDraggingGlobal = false;
                emitGlobalThrottled(true);
            }
        });

        LinearLayout ssRow = new LinearLayout(ctx);
        ssRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] ssLabels = {"原生 1.0×", "高清 1.5×", "锐利 2.0×", "极限 3.0×"};
        for (int i = 0; i < 4; i++) {
            final float sval = presetSsVals[i];
            TextView chip = makePillChip(ssLabels[i]);
            chip.setOnClickListener(v -> {
                curSupersample = sval;
                bindingUi = true;
                seekSs.setProgress(Math.round((sval - 1.0f) * 10f));
                bindingUi = false;
                updateGlobalWidgetsVisual();
                emitGlobalThrottled(true);
            });
            presetSsBtns[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(30), 1f);
            if (i < 3) clp.rightMargin = dp(6);
            ssRow.addView(chip, clp);
        }
        secSs.addView(ssRow);
        body.addView(secSs, sec3Lp);

        bindState(AuraService.latestPanelState);
        return rootCard;
    }

    public void bindState(PanelState st) {
        if (rootCard == null || st == null) return;
        main.post(() -> {
            if (!userDraggingGlobal) {
                bindingUi = true;
                curStrength = st.strengthPct;
                curMinAspect = st.minAspect;
                curSupersample = st.supersample;
                seekStrength.setProgress(Math.max(0, Math.min(150, curStrength)));
                seekSs.setProgress(Math.max(0, Math.min(20, Math.round((curSupersample - 1.0f) * 10f))));
                bindingUi = false;
            }
            txtStatusPill.setText(String.format(Locale.US,
                    "SpaceFlinger v2.0 · 配置 v%d · %s",
                    st.version, AuraService.isDaemonConnected ? "Root 已连接" : "等待守护进程"));
            updateGlobalWidgetsVisual();
            rebuildTasksList(st);
        });
    }

    private void updateGlobalWidgetsVisual() {
        if (txtStrengthVal != null) {
            txtStrengthVal.setText(PanelState.describeStrength(curStrength));
        }
        for (int i = 0; i < presetStrengthBtns.length; i++) {
            boolean active = (Math.abs(curStrength - presetStrengthVals[i]) <= 2);
            stylePillChip(presetStrengthBtns[i], active, 0xFF0284C7);
        }
        int bucket = PanelState.aspectBucket(curMinAspect);
        for (int i = 0; i < aspectBtns.length; i++) {
            stylePillChip(aspectBtns[i], i == bucket, 0xFF2563EB);
        }
        if (txtSsVal != null) {
            txtSsVal.setText(String.format(Locale.US, "%.1f× (上限 4096px)", curSupersample));
        }
        for (int i = 0; i < presetSsBtns.length; i++) {
            boolean active = Math.abs(curSupersample - presetSsVals[i]) < 0.06f;
            stylePillChip(presetSsBtns[i], active, 0xFF7C3AED);
        }
    }

    private void rebuildTasksList(PanelState st) {
        if (tasksContainer == null) return;
        tasksContainer.removeAllViews();

        int visibleCount = st.tasks.size();
        txtTasksHeader.setText(String.format(Locale.US,
                "单窗口独立覆盖 (%d 个窗口 · 持久保存)", visibleCount));

        Set<String> shownKeys = new HashSet<>();
        if (st.tasks.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("未检测到运行中的 Home Space 窗口，点击右上角「刷新」重试");
            empty.setTextColor(0xFF94A3B8);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            empty.setPadding(dp(4), dp(6), dp(4), dp(6));
            tasksContainer.addView(empty);
        } else {
            for (PanelState.TaskEntry task : st.tasks) {
                shownKeys.add(task.pkg);
                shownKeys.add("task:" + task.taskId);
                tasksContainer.addView(buildTaskRow(task));
            }
        }

        // Show saved offline package overrides so user can remove stale rules easily
        boolean headerAdded = false;
        for (Map.Entry<String, Integer> entry : st.savedRules.entrySet()) {
            String key = entry.getKey();
            if (shownKeys.contains(key)) continue;
            if (!headerAdded) {
                TextView sub = new TextView(ctx);
                sub.setText("已保存的离线窗口规则");
                sub.setTextColor(0xFF94A3B8);
                sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                sub.setPadding(0, dp(8), 0, dp(4));
                tasksContainer.addView(sub);
                headerAdded = true;
            }
            tasksContainer.addView(buildSavedOfflineRow(key, entry.getValue()));
        }
    }

    private View buildTaskRow(PanelState.TaskEntry task) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        row.setBackground(makeRoundedBg(
                task.focused ? 0xCC1E293B : 0xAA182232,
                task.focused ? 0x6638BDF8 : 0x26FFFFFF,
                14, 1));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = dp(6);
        row.setLayoutParams(rLp);

        // Top info line: App name + Focused badge + current override status
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        String appName = resolveAppLabel(task.pkg);
        TextView nameTv = new TextView(ctx);
        nameTv.setText(task.focused ? ("★ " + appName + " (焦点)") : appName);
        nameTv.setTextColor(task.focused ? 0xFFE0F2FE : Color.WHITE);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setSingleLine(true);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(ctx);
        if (task.overrideVal < 0) {
            badge.setText("跟随全局");
            badge.setTextColor(0xFF94A3B8);
        } else if (task.overrideVal == 0) {
            badge.setText("强制平面");
            badge.setTextColor(0xFFFBBF24);
        } else {
            badge.setText("自定义 " + task.overrideVal + "%");
            badge.setTextColor(0xFF34D399);
        }
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(badge);
        row.addView(top);

        // Subtitle: TaskId + dimensions
        TextView sub = new TextView(ctx);
        sub.setText(task.resolutionLabel() + (task.visible ? "" : " · 后台"));
        sub.setTextColor(0xFF94A3B8);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        row.addView(sub);

        // Mode selector pills: Auto / Flat / Custom
        LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = dp(6);

        TextView btnAuto = makePillChip("自动");
        TextView btnFlat = makePillChip("强制平面");
        TextView btnCustom = makePillChip(task.overrideVal > 0 ? ("自定义 " + task.overrideVal + "%") : "自定义");

        stylePillChip(btnAuto, task.overrideVal < 0, 0xFF334155);
        stylePillChip(btnFlat, task.overrideVal == 0, 0xFFD97706);
        stylePillChip(btnCustom, task.overrideVal > 0, 0xFF059669);

        final String ruleKey = (task.pkg != null && !task.pkg.isEmpty()) ? task.pkg : ("task:" + task.taskId);

        btnAuto.setOnClickListener(v -> actions.onOverrideChanged(ruleKey, -1));
        btnFlat.setOnClickListener(v -> actions.onOverrideChanged(ruleKey, 0));
        btnCustom.setOnClickListener(v -> {
            int initPct = (task.overrideVal > 0) ? task.overrideVal : Math.max(50, Math.min(130, curStrength > 0 ? curStrength : 100));
            actions.onOverrideChanged(ruleKey, initPct);
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, dp(28), 1f);
        p1.rightMargin = dp(5);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, dp(28), 1f);
        p2.rightMargin = dp(5);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, dp(28), 1.15f);
        modeRow.addView(btnAuto, p1);
        modeRow.addView(btnFlat, p2);
        modeRow.addView(btnCustom, p3);
        row.addView(modeRow, mLp);

        // Inline custom curvature slider when Custom mode is active for this window
        if (task.overrideVal > 0) {
            LinearLayout customBar = new LinearLayout(ctx);
            customBar.setOrientation(LinearLayout.HORIZONTAL);
            customBar.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cbLp.topMargin = dp(6);

            SeekBar sb = new SeekBar(ctx);
            sb.setMax(140); // 0..140 => 10%..150%
            sb.setProgress(Math.max(0, Math.min(140, task.overrideVal - 10)));

            TextView valTv = new TextView(ctx);
            valTv.setText(task.overrideVal + "%");
            valTv.setTextColor(0xFF34D399);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            valTv.setTypeface(Typeface.DEFAULT_BOLD);
            valTv.setGravity(Gravity.END);

            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    int pct = 10 + progress;
                    valTv.setText(pct + "%");
                    badge.setText("自定义 " + pct + "%");
                    btnCustom.setText("自定义 " + pct + "%");
                    if (fromUser) {
                        long now = System.currentTimeMillis();
                        if (now - lastOvSendMs >= 65L) {
                            lastOvSendMs = now;
                            actions.onOverrideChanged(ruleKey, pct);
                        }
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    actions.onOverrideChanged(ruleKey, 10 + seekBar.getProgress());
                }
            });

            customBar.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            customBar.addView(valTv, new LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(customBar, cbLp);
        }

        return row;
    }

    private View buildSavedOfflineRow(String key, int val) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(6), dp(10), dp(6));
        row.setBackground(makeRoundedBg(0x88151D2B, 0x22FFFFFF, 10, 1));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = dp(4);
        row.setLayoutParams(rLp);

        TextView label = new TextView(ctx);
        String name = key.startsWith("task:") ? key : resolveAppLabel(key);
        label.setText(name + " · " + (val == 0 ? "强制平面" : (val + "%")));
        label.setTextColor(0xFFCBD5E1);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clear = makeIconChip("清除", 0xFF334155, 0xFFFCA5A5);
        clear.setOnClickListener(v -> actions.onOverrideChanged(key, -1));
        row.addView(clear);
        return row;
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

    private String resolveAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "未知窗口";
        String cached = appLabelCache.get(pkg);
        if (cached != null) return cached;
        String label = pkg;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) label = cs.toString();
        } catch (Throwable ignored) {
            int lastDot = pkg.lastIndexOf('.');
            if (lastDot >= 0 && lastDot + 1 < pkg.length()) {
                label = pkg.substring(lastDot + 1);
            }
        }
        appLabelCache.put(pkg, label);
        return label;
    }

    private LinearLayout makeSectionCard() {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(makeRoundedBg(0x99192334, 0x22FFFFFF, 16, 1));
        return card;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFE2E8F0);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView makePillChip(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setSingleLine(true);
        stylePillChip(tv, false, 0xFF0284C7);
        return tv;
    }

    private void stylePillChip(TextView tv, boolean active, int activeColor) {
        if (tv == null) return;
        tv.setTextColor(active ? Color.WHITE : 0xFFCBD5E1);
        tv.setBackground(makeRoundedBg(
                active ? activeColor : 0xAA243044,
                active ? 0x66FFFFFF : 0x22FFFFFF,
                14, 1));
    }

    private TextView makeIconChip(String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(11), dp(6), dp(11), dp(6));
        tv.setBackground(makeRoundedBg(bgColor, 0x33FFFFFF, 12, 1));
        return tv;
    }

    private GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            d.setStroke(dp(strokeDp), strokeColor);
        }
        return d;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}
