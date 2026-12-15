package com.xreal.aurahacks;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Reusable Material 3 Expressive for Android XR controls (pure Android Platform SDK, API 34).
 * Implements XrSwitch, XrSlider, XrSegmentedBar, XrStatusChip, XrExpandableSection,
 * XrSpatialDialog, and grouped preference card/row/button builders.
 */
public final class XrWidgets {

    public static final int BTN_PRIMARY = 0;
    public static final int BTN_TONAL = 1;
    public static final int BTN_SECONDARY = 2;
    public static final int BTN_OUTLINED = 3;
    public static final int BTN_WARN_TONAL = 4;

    public static final int STATUS_OK = 0;
    public static final int STATUS_WARN = 1;
    public static final int STATUS_ERR = 2;
    public static final int STATUS_NEUTRAL = 3;

    private static final PathInterpolator EASE_M3 = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private XrWidgets() {}

    // ---------------- M3 Expressive Pill Switch (52dp x 32dp) ----------------

    public static final class XrSwitch extends View {
        public interface OnCheckedChangeListener {
            void onCheckedChanged(XrSwitch sw, boolean checked);
        }

        private boolean checked;
        private float animProgress; // 0 = off, 1 = on
        private boolean hovered;
        private OnCheckedChangeListener listener;
        private ValueAnimator animator;

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final Path checkPath = new Path();

        public XrSwitch(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(true);
            borderPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            haloPaint.setColor(0x1FA8C7FA);
        }

        public boolean isChecked() {
            return checked;
        }

        public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
            this.listener = l;
        }

        public void setChecked(boolean value) {
            setCheckedInternal(value, true, false);
        }

        public void setCheckedQuiet(boolean value) {
            setCheckedInternal(value, false, false);
        }

        public void toggleFromUser() {
            setCheckedInternal(!checked, true, true);
        }

        private void setCheckedInternal(boolean value, boolean animate, boolean notify) {
            if (this.checked == value && !animate) {
                animProgress = value ? 1f : 0f;
                invalidate();
                return;
            }
            this.checked = value;
            if (animator != null) animator.cancel();
            if (animate) {
                animator = ValueAnimator.ofFloat(animProgress, value ? 1f : 0f);
                animator.setDuration(180L);
                animator.setInterpolator(EASE_M3);
                animator.addUpdateListener(a -> {
                    animProgress = (Float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            } else {
                animProgress = value ? 1f : 0f;
                invalidate();
            }
            if (notify && listener != null) {
                listener.onCheckedChanged(this, checked);
            }
        }

        @Override
        public boolean performClick() {
            super.performClick();
            toggleFromUser();
            return true;
        }

        @Override
        public boolean onHoverEvent(MotionEvent event) {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_HOVER_ENTER) {
                hovered = true;
                invalidate();
            } else if (act == MotionEvent.ACTION_HOVER_EXIT) {
                hovered = false;
                invalidate();
            }
            return super.onHoverEvent(event);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = XrTheme.dp(getContext(), 60); // 52dp track + 4dp halo pad each side
            int h = XrTheme.dp(getContext(), 40); // 32dp track + 4dp halo pad each side
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Context c = getContext();
            float pad = XrTheme.dpf(c, 4f);
            float tw = XrTheme.dpf(c, 52f);
            float th = XrTheme.dpf(c, 32f);
            float r = th * 0.5f;

            if (hovered && isEnabled()) {
                trackRect.set(0f, 0f, tw + pad * 2f, th + pad * 2f);
                canvas.drawRoundRect(trackRect, (th + pad * 2f) * 0.5f, (th + pad * 2f) * 0.5f, haloPaint);
            }

            trackRect.set(pad, pad, pad + tw, pad + th);
            int trackCol = lerpColor(XrTheme.SURFACE_HIGH, XrTheme.PRIMARY, animProgress);
            trackPaint.setColor(trackCol);
            canvas.drawRoundRect(trackRect, r, r, trackPaint);

            float borderW = XrTheme.dpf(c, 2f);
            borderPaint.setStrokeWidth(borderW);
            borderPaint.setColor(lerpColor(XrTheme.OUTLINE_SWITCH_OFF, XrTheme.PRIMARY, animProgress));
            RectF bRect = new RectF(pad + borderW * 0.5f, pad + borderW * 0.5f,
                    pad + tw - borderW * 0.5f, pad + th - borderW * 0.5f);
            canvas.drawRoundRect(bRect, r, r, borderPaint);

            float offCx = pad + XrTheme.dpf(c, 16f);
            float onCx = pad + tw - XrTheme.dpf(c, 16f);
            float cx = offCx + (onCx - offCx) * animProgress;
            float cy = pad + th * 0.5f;
            float thumbR = XrTheme.dpf(c, 8f + 4f * animProgress); // 16dp -> 24dp diameter
            thumbPaint.setColor(lerpColor(XrTheme.ON_SURFACE_VARIANT, XrTheme.ON_PRIMARY, animProgress));
            canvas.drawCircle(cx, cy, thumbR, thumbPaint);

            if (animProgress > 0.35f) {
                float alpha = Math.min(1f, (animProgress - 0.35f) / 0.65f);
                checkPaint.setColor((Math.round(alpha * 255) << 24) | (XrTheme.PRIMARY & 0x00FFFFFF));
                checkPaint.setStrokeWidth(XrTheme.dpf(c, 2.0f));
                float s = XrTheme.dpf(c, 5.2f) * (0.65f + 0.35f * alpha);
                checkPath.reset();
                checkPath.moveTo(cx - s * 0.9f, cy + s * 0.05f);
                checkPath.lineTo(cx - s * 0.2f, cy + s * 0.72f);
                checkPath.lineTo(cx + s * 0.95f, cy - s * 0.65f);
                canvas.drawPath(checkPath, checkPaint);
            }
        }
    }

    // ---------------- M3 Expressive Spatial Slider (56dp hit zone, 12dp track, tick dots) ----------------

    public static final class XrSlider extends View {
        public interface OnValueChangeListener {
            void onValueChanged(XrSlider slider, int value, boolean fromUser);
            default void onTrackingStopped(XrSlider slider, int value) {}
        }

        private int min = 0;
        private int max = 100;
        private int step = 1;
        private int value = 50;
        private int[] ticks = new int[0];
        private boolean hovered;
        private boolean dragging;
        private boolean compact;
        private OnValueChangeListener listener;

        private final Paint trackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handleHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        public XrSlider(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(true);
            trackBgPaint.setColor(XrTheme.SURFACE_HIGHEST);
            trackFillPaint.setColor(XrTheme.PRIMARY);
            handleHaloPaint.setColor(0x24A8C7FA);
            handleBorderPaint.setColor(XrTheme.SURFACE_CONTAINER);
            handlePaint.setColor(XrTheme.PRIMARY);
        }

        public void configure(int min, int max, int step, int initialValue, int... ticks) {
            this.min = min;
            this.max = Math.max(min + 1, max);
            this.step = Math.max(1, step);
            this.ticks = ticks != null ? ticks : new int[0];
            setValueQuiet(initialValue);
        }

        public int getValue() {
            return value;
        }

        public void setOnValueChangeListener(OnValueChangeListener l) {
            this.listener = l;
        }

        public void setCompact(boolean compact) {
            this.compact = compact;
            requestLayout();
            invalidate();
        }

        public void setValueQuiet(int v) {
            int clamped = clampStep(v);
            if (this.value != clamped) {
                this.value = clamped;
                invalidate();
            }
        }

        public void setValueFromProgram(int v, boolean notify) {
            int clamped = clampStep(v);
            this.value = clamped;
            invalidate();
            if (notify && listener != null) {
                listener.onValueChanged(this, value, false);
            }
        }

        private int clampStep(int v) {
            int c = Math.max(min, Math.min(max, v));
            if (step > 1) {
                c = min + Math.round((float) (c - min) / step) * step;
                c = Math.max(min, Math.min(max, c));
            }
            return c;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = XrTheme.dp(getContext(), compact ? 34 : 48);
            setMeasuredDimension(w, h);
        }

        @Override
        public boolean onHoverEvent(MotionEvent event) {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_HOVER_ENTER) {
                hovered = true;
                invalidate();
            } else if (act == MotionEvent.ACTION_HOVER_EXIT) {
                hovered = false;
                invalidate();
            }
            return super.onHoverEvent(event);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return false;
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                updateFromTouchX(event.getX());
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                updateFromTouchX(event.getX());
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                updateFromTouchX(event.getX());
                if (listener != null) listener.onTrackingStopped(this, value);
                invalidate();
                return true;
            }
            return super.onTouchEvent(event);
        }

        private void updateFromTouchX(float x) {
            float pad = XrTheme.dpf(getContext(), 6f);
            float usable = Math.max(1f, getWidth() - pad * 2f);
            float frac = Math.max(0f, Math.min(1f, (x - pad) / usable));
            int next = clampStep(Math.round(min + frac * (max - min)));
            if (next != value) {
                value = next;
                invalidate();
                if (listener != null) listener.onValueChanged(this, value, true);
            } else {
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Context c = getContext();
            float w = getWidth();
            float h = getHeight();
            float cy = h * 0.5f;
            float pad = XrTheme.dpf(c, 6f);
            float trackH = XrTheme.dpf(c, compact ? 10f : 12f);
            float trackR = trackH * 0.5f;
            float trackL = pad;
            float trackRgt = w - pad;
            float trackW = Math.max(1f, trackRgt - trackL);

            float frac = (float) (value - min) / (float) (max - min);
            float handleX = trackL + frac * trackW;

            // Inactive track
            rect.set(trackL, cy - trackH * 0.5f, trackRgt, cy + trackH * 0.5f);
            canvas.drawRoundRect(rect, trackR, trackR, trackBgPaint);

            // Active fill
            float fillRight = Math.max(trackL + trackH, handleX);
            if (frac > 0.005f) {
                rect.set(trackL, cy - trackH * 0.5f, Math.min(trackRgt, fillRight), cy + trackH * 0.5f);
                canvas.drawRoundRect(rect, trackR, trackR, trackFillPaint);
            }

            // Tick dots
            float tickR = XrTheme.dpf(c, 2.0f);
            for (int tv : ticks) {
                if (tv < min || tv > max) continue;
                float tf = (float) (tv - min) / (float) (max - min);
                float tx = trackL + tf * trackW;
                if (Math.abs(tx - handleX) < XrTheme.dpf(c, 8f)) continue;
                tickPaint.setColor(tv <= value ? 0x8C062E6F : 0x8C9EA3AE);
                canvas.drawCircle(tx, cy, tickR, tickPaint);
            }

            // Clamped vertical pill handle (6dp x 30dp) with 2dp surface cutout border
            float clampedX = Math.max(trackL + XrTheme.dpf(c, 3f),
                    Math.min(trackRgt - XrTheme.dpf(c, 3f), handleX));
            float hw = XrTheme.dpf(c, dragging ? 3.8f : 3.0f);
            float hh = XrTheme.dpf(c, compact ? 12f : 15f);
            float border = XrTheme.dpf(c, 2.2f);

            if (hovered || dragging) {
                rect.set(clampedX - hw - XrTheme.dpf(c, 7f), cy - hh - XrTheme.dpf(c, 5f),
                        clampedX + hw + XrTheme.dpf(c, 7f), cy + hh + XrTheme.dpf(c, 5f));
                canvas.drawRoundRect(rect, XrTheme.dpf(c, 10f), XrTheme.dpf(c, 10f), handleHaloPaint);
            }

            rect.set(clampedX - hw - border, cy - hh - border, clampedX + hw + border, cy + hh + border);
            canvas.drawRoundRect(rect, hw + border, hw + border, handleBorderPaint);

            rect.set(clampedX - hw, cy - hh, clampedX + hw, cy + hh);
            canvas.drawRoundRect(rect, hw, hw, handlePaint);
        }
    }

    // ---------------- M3 Full-Pill Segmented Choice Bar ----------------

    public static final class XrSegmentedBar extends LinearLayout {
        public interface OnSegmentSelectedListener {
            void onSelected(int index, String label);
        }

        private final boolean compact;
        private final boolean showCheckIcon;
        private final List<LinearLayout> itemViews = new ArrayList<>();
        private final List<ImageView> checkIcons = new ArrayList<>();
        private final List<TextView> labelViews = new ArrayList<>();
        private final List<String> labels = new ArrayList<>();
        private int selectedIndex = 0;
        private OnSegmentSelectedListener listener;

        public XrSegmentedBar(Context ctx, String[] options, int initialIdx, boolean compact) {
            super(ctx);
            this.compact = compact;
            this.showCheckIcon = !compact;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = XrTheme.dp(ctx, compact ? 3 : 4);
            setPadding(pad, pad, pad, pad);
            setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_HIGH, 0x0DFFFFFF, XrTheme.R_PILL, 1f));
            setMinimumHeight(XrTheme.dp(ctx, compact ? 42 : 52));

            for (int i = 0; i < options.length; i++) {
                final int idx = i;
                final String text = options[i];
                labels.add(text);

                LinearLayout pill = new LinearLayout(ctx);
                pill.setOrientation(HORIZONTAL);
                pill.setGravity(Gravity.CENTER);
                pill.setClickable(true);
                pill.setFocusable(true);
                int hPad = XrTheme.dp(ctx, compact ? 11 : 12);
                pill.setPadding(hPad, 0, hPad, 0);

                ImageView checkIv = new ImageView(ctx);
                Drawable chk = XrTheme.tintedIcon(ctx, R.drawable.ic_xr_check, XrTheme.ON_PRIMARY_CONTAINER, 15);
                checkIv.setImageDrawable(chk);
                LayoutParams clp = new LayoutParams(XrTheme.dp(ctx, 15), XrTheme.dp(ctx, 15));
                clp.rightMargin = XrTheme.dp(ctx, 5);
                checkIv.setVisibility(GONE);
                pill.addView(checkIv, clp);

                TextView tv = new TextView(ctx);
                tv.setText(text);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 13.5f : 14f);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                pill.addView(tv);

                pill.setOnClickListener(v -> {
                    if (!isEnabled()) return;
                    if (listener != null) {
                        listener.onSelected(idx, labels.get(idx));
                    }
                });

                LayoutParams plp = new LayoutParams(
                        compact ? LayoutParams.WRAP_CONTENT : 0,
                        XrTheme.dp(ctx, compact ? 36 : 44),
                        compact ? 0f : 1f);
                if (i > 0) plp.leftMargin = XrTheme.dp(ctx, 4);
                addView(pill, plp);

                itemViews.add(pill);
                checkIcons.add(checkIv);
                labelViews.add(tv);
            }
            setSelectedIndex(initialIdx);
        }

        public void setOnSegmentSelectedListener(OnSegmentSelectedListener l) {
            this.listener = l;
        }

        public int getSelectedIndex() {
            return selectedIndex;
        }

        public void setOptionLabel(int index, String label) {
            if (index >= 0 && index < labels.size()) {
                labels.set(index, label);
                labelViews.get(index).setText(label);
            }
        }

        public void setSelectedIndex(int idx) {
            if (idx < 0 || idx >= itemViews.size()) return;
            selectedIndex = idx;
            Context c = getContext();
            for (int i = 0; i < itemViews.size(); i++) {
                boolean sel = (i == selectedIndex);
                LinearLayout pill = itemViews.get(i);
                TextView tv = labelViews.get(i);
                ImageView iv = checkIcons.get(i);
                if (sel) {
                    pill.setBackground(XrTheme.interactiveBg(c,
                            XrTheme.PRIMARY_CONTAINER, XrTheme.PRIMARY_CONTAINER_HOVER,
                            0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
                    tv.setTextColor(XrTheme.ON_PRIMARY_CONTAINER);
                    iv.setVisibility(showCheckIcon ? VISIBLE : GONE);
                } else {
                    pill.setBackground(XrTheme.interactiveBg(c,
                            0x00000000, XrTheme.HOVER_LAYER,
                            0, 0, XrTheme.R_PILL, 0f));
                    tv.setTextColor(0xFFC4C7D0);
                    iv.setVisibility(GONE);
                }
            }
        }
    }

    // ---------------- Semantic Tonal Status Chip (Dot + Label) ----------------

    public static final class XrStatusChip extends LinearLayout {
        private final View dotView;
        private final TextView labelView;

        public XrStatusChip(Context ctx) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(XrTheme.dp(ctx, 12), 0, XrTheme.dp(ctx, 12), 0);
            setMinimumHeight(XrTheme.dp(ctx, 30));

            dotView = new View(ctx);
            LayoutParams dlp = new LayoutParams(XrTheme.dp(ctx, 7), XrTheme.dp(ctx, 7));
            dlp.rightMargin = XrTheme.dp(ctx, 7);
            addView(dotView, dlp);

            labelView = new TextView(ctx);
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            labelView.setSingleLine(true);
            addView(labelView);

            setState(STATUS_NEUTRAL, ctx.getString(R.string.common_checking), true);
        }

        public void setState(int statusKind, String text) {
            setState(statusKind, text, true);
        }

        public void setState(int statusKind, String text, boolean showDot) {
            int bg, fg, dot;
            if (statusKind == STATUS_OK) {
                bg = XrTheme.OK_BG; fg = XrTheme.OK_FG; dot = XrTheme.OK_DOT;
            } else if (statusKind == STATUS_WARN) {
                bg = XrTheme.WARN_BG; fg = XrTheme.WARN_FG; dot = XrTheme.WARN_DOT;
            } else if (statusKind == STATUS_ERR) {
                bg = XrTheme.ERR_BG; fg = XrTheme.ERR_FG; dot = XrTheme.ERR_DOT;
            } else {
                bg = XrTheme.NEUTRAL_BG; fg = XrTheme.NEUTRAL_FG; dot = XrTheme.NEUTRAL_DOT;
            }
            Context c = getContext();
            setBackground(XrTheme.roundedBg(c, bg, 0, XrTheme.R_PILL, 0f));
            dotView.setBackground(XrTheme.roundedBg(c, dot, 0, XrTheme.R_PILL, 0f));
            dotView.setVisibility(showDot ? VISIBLE : GONE);
            labelView.setText(text);
            labelView.setTextColor(fg);
        }
    }

    // ---------------- Collapsible Progressive-Disclosure Drawer ----------------

    public static final class XrExpandableSection extends LinearLayout {
        private final LinearLayout bodyContainer;
        private final ImageView chevron;
        private final XrStatusChip optionalChip;
        private boolean expanded = false;

        public XrExpandableSection(Context ctx, String title, String subtitle, boolean withStatusChip) {
            super(ctx);
            setOrientation(VERTICAL);

            LinearLayout header = new LinearLayout(ctx);
            header.setOrientation(HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setMinimumHeight(XrTheme.dp(ctx, 66));
            header.setPadding(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 13), XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 13));
            header.setBackground(XrTheme.rowInteractiveBg(ctx));
            header.setClickable(true);
            header.setFocusable(true);

            LinearLayout textCol = new LinearLayout(ctx);
            textCol.setOrientation(VERTICAL);
            TextView t1 = new TextView(ctx);
            t1.setText(title);
            t1.setTextColor(XrTheme.ON_SURFACE);
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            textCol.addView(t1);

            if (subtitle != null && !subtitle.isEmpty()) {
                TextView t2 = new TextView(ctx);
                t2.setText(subtitle);
                t2.setTextColor(XrTheme.ON_SURFACE_VARIANT);
                t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                t2.setPadding(0, XrTheme.dp(ctx, 2), 0, 0);
                textCol.addView(t2);
            }
            header.addView(textCol, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            if (withStatusChip) {
                optionalChip = new XrStatusChip(ctx);
                LayoutParams clp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                clp.rightMargin = XrTheme.dp(ctx, 10);
                header.addView(optionalChip, clp);
            } else {
                optionalChip = null;
            }

            chevron = new ImageView(ctx);
            chevron.setImageDrawable(XrTheme.tintedIcon(ctx, R.drawable.ic_xr_chevron_down,
                    XrTheme.ON_SURFACE_VARIANT, 22));
            header.addView(chevron, new LayoutParams(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 22)));

            addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            bodyContainer = new LinearLayout(ctx);
            bodyContainer.setOrientation(VERTICAL);
            bodyContainer.setBackgroundColor(XrTheme.SURFACE_DRAWER);
            bodyContainer.setVisibility(GONE);

            View topLine = new View(ctx);
            topLine.setBackgroundColor(XrTheme.OUTLINE_VARIANT);
            bodyContainer.addView(topLine, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, XrTheme.dp(ctx, 1))));
            addView(bodyContainer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            header.setOnClickListener(v -> setExpanded(!expanded));
        }

        public LinearLayout getBody() {
            return bodyContainer;
        }

        public XrStatusChip getStatusChip() {
            return optionalChip;
        }

        public void setExpanded(boolean open) {
            expanded = open;
            bodyContainer.setVisibility(open ? VISIBLE : GONE);
            chevron.animate().rotation(open ? 180f : 0f).setDuration(180L).setInterpolator(EASE_M3).start();
        }
    }

    // ---------------- Calm Material 3 Spatial Confirmation Dialog (28dp radius) ----------------

    public static void showSpatialDialog(Context ctx, int iconRes, String title, String body,
                                         String[][] kvRows, String confirmText, Runnable onConfirm) {
        Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_HIGH, XrTheme.SURFACE_RIM, XrTheme.R_DIALOG, 1f));
        card.setPadding(XrTheme.dp(ctx, 26), XrTheme.dp(ctx, 26), XrTheme.dp(ctx, 26), XrTheme.dp(ctx, 22));

        if (iconRes != 0) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(XrTheme.tintedIcon(ctx, iconRes, XrTheme.PRIMARY, 28));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(XrTheme.dp(ctx, 28), XrTheme.dp(ctx, 28));
            ilp.bottomMargin = XrTheme.dp(ctx, 12);
            card.addView(iv, ilp);
        }

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(XrTheme.ON_SURFACE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(titleTv);

        if (body != null && !body.isEmpty()) {
            TextView bodyTv = new TextView(ctx);
            bodyTv.setText(body);
            bodyTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            bodyTv.setLineSpacing(XrTheme.dpf(ctx, 3f), 1f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = XrTheme.dp(ctx, 10);
            blp.bottomMargin = XrTheme.dp(ctx, 18);
            card.addView(bodyTv, blp);
        }

        if (kvRows != null && kvRows.length > 0) {
            LinearLayout kvBox = new LinearLayout(ctx);
            kvBox.setOrientation(LinearLayout.VERTICAL);
            kvBox.setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_CONTAINER, 0, XrTheme.R_SUBCARD, 0f));
            kvBox.setPadding(XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 14), XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 14));
            for (int i = 0; i < kvRows.length; i++) {
                if (kvRows[i] == null || kvRows[i].length < 2) continue;
                LinearLayout r = new LinearLayout(ctx);
                r.setOrientation(LinearLayout.HORIZONTAL);
                TextView kTv = new TextView(ctx);
                kTv.setText(kvRows[i][0]);
                kTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
                kTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                r.addView(kTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView vTv = new TextView(ctx);
                vTv.setText(kvRows[i][1]);
                vTv.setTextColor(XrTheme.ON_SURFACE);
                vTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                vTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                vTv.setGravity(Gravity.END);
                r.addView(vTv);

                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = XrTheme.dp(ctx, 10);
                kvBox.addView(r, rlp);
            }
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            klp.bottomMargin = XrTheme.dp(ctx, 22);
            card.addView(kvBox, klp);
        }

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);

        TextView btnCancel = makeButton(ctx, ctx.getString(R.string.common_cancel), 0, BTN_SECONDARY, false);
        btnCancel.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = XrTheme.dp(ctx, 10);
        actions.addView(btnCancel, clp);

        TextView btnOk = makeButton(ctx, confirmText, 0, BTN_PRIMARY, false);
        btnOk.setOnClickListener(v -> {
            dlg.dismiss();
            if (onConfirm != null) onConfirm.run();
        });
        actions.addView(btnOk);

        card.addView(actions);
        dlg.setContentView(card, new ViewGroup.LayoutParams(XrTheme.dp(ctx, 456), ViewGroup.LayoutParams.WRAP_CONTENT));
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setDimAmount(0.68f);
        }
        dlg.show();
    }

    // ---------------- Layout & Button Factories ----------------

    public static LinearLayout makeSectionHeader(Context ctx, String eyebrow, View trailingAction) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 10));

        TextView tv = new TextView(ctx);
        tv.setText(eyebrow);
        tv.setTextColor(XrTheme.PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (trailingAction != null) {
            row.addView(trailingAction);
        }
        return row;
    }

    public static LinearLayout makePrefCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_CONTAINER, XrTheme.CARD_RIM, XrTheme.R_CARD, 1f));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = XrTheme.dp(ctx, 6);
        card.setLayoutParams(lp);
        return card;
    }

    public static void addInsetDivider(Context ctx, LinearLayout card) {
        View line = new View(ctx);
        line.setBackgroundColor(XrTheme.OUTLINE_VARIANT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, XrTheme.dp(ctx, 1)));
        lp.leftMargin = XrTheme.dp(ctx, 22);
        lp.rightMargin = XrTheme.dp(ctx, 22);
        card.addView(line, lp);
    }

    public static LinearLayout makePrefBlock(Context ctx) {
        LinearLayout block = new LinearLayout(ctx);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 18), XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 18));
        return block;
    }

    public static final class ToggleRowHolder {
        public final LinearLayout row;
        public final TextView titleTv;
        public final TextView subTv;
        public final XrSwitch sw;

        ToggleRowHolder(LinearLayout row, TextView titleTv, TextView subTv, XrSwitch sw) {
            this.row = row;
            this.titleTv = titleTv;
            this.subTv = subTv;
            this.sw = sw;
        }
    }

    public static ToggleRowHolder addToggleRow(Context ctx, LinearLayout parent, boolean addTopDivider,
                                               int iconRes, String title, String subtitle,
                                               boolean initial, View extraRightView,
                                               XrSwitch.OnCheckedChangeListener listener) {
        if (addTopDivider) addInsetDivider(ctx, parent);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(XrTheme.dp(ctx, 66));
        row.setPadding(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 13), XrTheme.dp(ctx, 18), XrTheme.dp(ctx, 13));
        row.setBackground(XrTheme.rowInteractiveBg(ctx));
        row.setClickable(true);
        row.setFocusable(true);

        if (iconRes != 0) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(XrTheme.tintedIcon(ctx, iconRes, XrTheme.ON_SURFACE_VARIANT, 22));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 22));
            ilp.rightMargin = XrTheme.dp(ctx, 16);
            row.addView(iv, ilp);
        }

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(XrTheme.ON_SURFACE);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(t1);

        TextView t2 = null;
        if (subtitle != null && !subtitle.isEmpty()) {
            t2 = new TextView(ctx);
            t2.setText(subtitle);
            t2.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            t2.setSingleLine(true);
            t2.setEllipsize(TextUtils.TruncateAt.END);
            t2.setPadding(0, XrTheme.dp(ctx, 2), 0, 0);
            textCol.addView(t2);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = XrTheme.dp(ctx, 12);
        row.addView(textCol, tlp);

        if (extraRightView != null) {
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.rightMargin = XrTheme.dp(ctx, 10);
            row.addView(extraRightView, elp);
        }

        XrSwitch sw = new XrSwitch(ctx);
        sw.setCheckedQuiet(initial);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);

        row.setOnClickListener(v -> {
            if (sw.isEnabled()) sw.toggleFromUser();
        });

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new ToggleRowHolder(row, t1, t2, sw);
    }

    public static TextView makeButton(Context ctx, String label, int iconRes, int variant, boolean small) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, small ? 13.5f : 14.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        int h = XrTheme.dp(ctx, small ? 40 : 48);
        int hPad = XrTheme.dp(ctx, small ? 16 : 22);
        tv.setMinHeight(h);
        tv.setHeight(h);
        tv.setPadding(hPad, 0, hPad, 0);
        styleButton(tv, variant, true, iconRes);
        return tv;
    }

    public static void styleButton(TextView tv, int variant, boolean enabled, int iconRes) {
        Context c = tv.getContext();
        tv.setEnabled(enabled);
        tv.setAlpha(enabled ? 1f : 0.38f);

        int bg, hoverBg, fg, stroke = 0, hoverStroke = XrTheme.GAZE_HALO;
        float strokeDp = 0f;
        if (variant == BTN_PRIMARY) {
            bg = XrTheme.PRIMARY; hoverBg = XrTheme.PRIMARY_HOVER; fg = XrTheme.ON_PRIMARY;
        } else if (variant == BTN_TONAL) {
            bg = XrTheme.PRIMARY_CONTAINER; hoverBg = XrTheme.PRIMARY_CONTAINER_HOVER; fg = XrTheme.ON_PRIMARY_CONTAINER;
        } else if (variant == BTN_OUTLINED) {
            bg = 0x00000000; hoverBg = XrTheme.HOVER_LAYER; fg = XrTheme.ON_SURFACE;
            stroke = XrTheme.OUTLINE; hoverStroke = XrTheme.PRIMARY; strokeDp = 1f;
        } else if (variant == BTN_WARN_TONAL) {
            bg = XrTheme.WARN_BTN_BG; hoverBg = 0xFF5C4624; fg = XrTheme.WARN_BTN_FG;
            hoverStroke = 0x5CF5C77E;
        } else {
            bg = XrTheme.SURFACE_HIGH; hoverBg = XrTheme.SURFACE_HIGHEST; fg = XrTheme.ON_SURFACE;
        }

        tv.setTextColor(fg);
        tv.setBackground(XrTheme.interactiveBg(c, bg, hoverBg, stroke, hoverStroke, XrTheme.R_PILL, strokeDp));
        if (iconRes != 0) {
            Drawable ic = XrTheme.tintedIcon(c, iconRes, fg, 18);
            tv.setCompoundDrawables(ic, null, null, null);
            tv.setCompoundDrawablePadding(XrTheme.dp(c, 8));
        } else {
            tv.setCompoundDrawables(null, null, null, null);
        }
    }

    public static TextView makeChoiceChip(Context ctx, String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setHeight(XrTheme.dp(ctx, 40));
        tv.setPadding(XrTheme.dp(ctx, 16), 0, XrTheme.dp(ctx, 16), 0);
        styleChoiceChip(tv, false);
        return tv;
    }

    public static void styleChoiceChip(TextView tv, boolean selected) {
        Context c = tv.getContext();
        if (selected) {
            tv.setTextColor(XrTheme.ON_PRIMARY_CONTAINER);
            tv.setBackground(XrTheme.interactiveBg(c,
                    XrTheme.PRIMARY_CONTAINER, XrTheme.PRIMARY_CONTAINER_HOVER,
                    0, XrTheme.GAZE_HALO, XrTheme.R_PILL, 0f));
        } else {
            tv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
            tv.setBackground(XrTheme.interactiveBg(c,
                    0x00000000, XrTheme.HOVER_LAYER,
                    XrTheme.OUTLINE, XrTheme.OUTLINE, XrTheme.R_PILL, 1f));
        }
    }

    public static TextView makeMonoDiagText(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(XrTheme.dpf(ctx, 4f), 1f);
        tv.setPadding(XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 14), XrTheme.dp(ctx, 22), XrTheme.dp(ctx, 18));
        return tv;
    }

    private static int lerpColor(int c0, int c1, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int a0 = (c0 >>> 24) & 0xFF, r0 = (c0 >> 16) & 0xFF, g0 = (c0 >> 8) & 0xFF, b0 = c0 & 0xFF;
        int a1 = (c1 >>> 24) & 0xFF, r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
        int a = Math.round(a0 + (a1 - a0) * k);
        int r = Math.round(r0 + (r1 - r0) * k);
        int g = Math.round(g0 + (g1 - g0) * k);
        int b = Math.round(b0 + (b1 - b0) * k);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
