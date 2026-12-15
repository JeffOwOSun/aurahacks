package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Android XR Native v1.5 real-time visualizer of the Puck IQS9150 touchpad (1440 x 2880).
 *
 * Calm spatial glass tokens (zero neon borders / zero rainbow pills / zero Unicode glyph spam):
 *  - Constant dark glass fill 0xD9141519 (r=20dp) + constant 1dp 0x1FFFFFFF specular rim.
 *  - Subtle 0x14FFFFFF frosted palm deadzone edge; shifts to soft coral 0x40F28B82 ONLY while
 *    an active palm contact is being rejected.
 *  - Calm #A8C7FA live finger dot + #F5C77E pressure progress arc; coral dashed ring on palm.
 *  - Single #EC141519 + 1dp 0x1FFFFFFF floating status pill with a 6dp semantic dot.
 *  - Free horizontal (xPct 15..85%) & vertical (yPct 15..92%) placement anywhere in peripheral FOV.
 */
public class TouchpadOverlayView extends View {
    private static final String TAG = "AuraHacks.TPView";

    public static final float TP_MAX_X = 1440f;
    public static final float TP_MAX_Y = 2880f;

    // Must match aura_inputd.c TpState enum
    public static final int TP_IDLE = 0;
    public static final int TP_SINGLE_CANDIDATE = 1;
    public static final int TP_BOTTOM_LEFT = 2;
    public static final int TP_BOTTOM_RIGHT = 3;
    public static final int TP_SIDE_SCROLL = 4;
    public static final int TP_MOVE = 5;
    public static final int TP_LONG_PRESS_FIRED = 6;
    public static final int TP_DOUBLE_TAP_CANDIDATE = 7;
    public static final int TP_DRAGGING = 8;
    public static final int TP_TWO_FINGER_SCROLL = 9;
    public static final int TP_BOTTOM_HSCROLL = 10;
    public static final int TP_AIR_TOGGLE = 11;
    public static final int TP_V2_SCROLL = 12;
    public static final int TP_FORCE_HELD = 13;
    public static final int TP_FORCE_ZOOM = 14;
    public static final int TP_FORCE_RELEASED = 15;

    private static final int PAD_BG = 0xD9141519;
    private static final int PAD_RIM = 0x1FFFFFFF;
    private static final int DEADZONE_IDLE = 0x14FFFFFF;
    private static final int DEADZONE_PALM = 0x40F28B82;
    private static final int BADGE_BG = 0xEC141519;
    private static final int BADGE_RIM = 0x1FFFFFFF;
    private static final int SKY = 0xFFA8C7FA;
    private static final int SKY_HALO = 0x38A8C7FA;
    private static final int AMBER = 0xFFF5C77E;
    private static final int GREEN = 0xFF81C995;
    private static final int CORAL = 0xFFF28B82;
    private static final int INK_PRIMARY = 0xFFF2F4F8;
    private static final int INK_SECONDARY = 0xFFB4BDCC;
    private static final int INK_MUTED = 0xFF8E97A6;

    public static class Finger {
        public int slot;
        public int x;
        public int y;
        public int pressure;
        public int major;
        public boolean isPalm;
    }

    private final List<Finger> fingers = new ArrayList<>();
    private int tpState = TP_IDLE;
    private boolean dragging = false;
    private boolean airMouseOn = true;
    private int longPressPct = 0;
    private String gestureBadge = "";
    private long gestureBadgeUntil = 0;
    private int gestureHighlightZone = 0;
    private boolean overlayEnabled = true;
    private float targetAlpha = 0.58f;
    private int edgeDeadzonePct = 10;
    private int overlayXPct = 50;
    private int overlayYPct = 82;
    private boolean inputV2 = true;
    private boolean rightHanded = true;
    private boolean walkSleeping = false;
    private boolean loggedDrawOnce = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable clearBadgeRunnable = () -> {
        gestureBadge = "";
        gestureHighlightZone = 0;
        invalidate();
    };

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint deadzonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint toggleBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint toggleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint hintPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint palmPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint badgeTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final RectF padRect = new RectF();
    private final RectF tmpRect = new RectF();
    private final float dp;

    public TouchpadOverlayView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);

        bgPaint.setColor(PAD_BG);
        bgPaint.setStyle(Paint.Style.FILL);

        deadzonePaint.setColor(DEADZONE_IDLE);
        deadzonePaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(PAD_RIM);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1f * dp);

        zoneLinePaint.setColor(0x24FFFFFF);
        zoneLinePaint.setStyle(Paint.Style.STROKE);
        zoneLinePaint.setStrokeWidth(1f * dp);
        zoneLinePaint.setPathEffect(new DashPathEffect(new float[]{4f * dp, 4f * dp}, 0));

        zoneFillPaint.setStyle(Paint.Style.FILL);
        toggleBgPaint.setStyle(Paint.Style.FILL);
        toggleBorderPaint.setStyle(Paint.Style.STROKE);
        toggleBorderPaint.setStrokeWidth(1f * dp);

        labelPaint.setColor(INK_PRIMARY);
        labelPaint.setTextSize(10.5f * dp);
        labelPaint.setTypeface(med);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        hintPaint.setColor(INK_MUTED);
        hintPaint.setTextSize(8.8f * dp);
        hintPaint.setTextAlign(Paint.Align.CENTER);

        fingerFillPaint.setStyle(Paint.Style.FILL);
        fingerRingPaint.setStyle(Paint.Style.STROKE);
        fingerRingPaint.setStrokeWidth(1.8f * dp);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(2.8f * dp);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(AMBER);

        palmPaint.setStyle(Paint.Style.STROKE);
        palmPaint.setStrokeWidth(1.6f * dp);
        palmPaint.setColor(CORAL);
        palmPaint.setPathEffect(new DashPathEffect(new float[]{4f * dp, 3f * dp}, 0));

        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(BADGE_BG);

        badgeRimPaint.setStyle(Paint.Style.STROKE);
        badgeRimPaint.setStrokeWidth(1f * dp);
        badgeRimPaint.setColor(BADGE_RIM);

        badgeDotPaint.setStyle(Paint.Style.FILL);

        badgeTextPaint.setColor(INK_PRIMARY);
        badgeTextPaint.setTextSize(10.5f * dp);
        badgeTextPaint.setTypeface(med);
        badgeTextPaint.setTextAlign(Paint.Align.LEFT);

        setAlpha(targetAlpha);
    }

    public void setAirMouseState(boolean on) {
        if (this.airMouseOn != on) {
            this.airMouseOn = on;
            invalidate();
        }
    }

    public void setPositionPct(int xPct, int yPct) {
        int cx = Math.max(15, Math.min(85, xPct));
        int cy = Math.max(15, Math.min(92, yPct));
        if (this.overlayXPct != cx || this.overlayYPct != cy) {
            this.overlayXPct = cx;
            this.overlayYPct = cy;
            loggedDrawOnce = false;
            invalidate();
        }
    }

    public void setEdgeDeadzonePct(int pct) {
        int clamped = Math.max(0, Math.min(24, pct));
        if (this.edgeDeadzonePct != clamped) {
            this.edgeDeadzonePct = clamped;
            invalidate();
        }
    }

    public void setInputV2Config(boolean v2, boolean rightHand) {
        if (this.inputV2 != v2 || this.rightHanded != rightHand) {
            this.inputV2 = v2;
            this.rightHanded = rightHand;
            invalidate();
        }
    }

    public void setWalkSleeping(boolean sleeping) {
        if (this.walkSleeping != sleeping) {
            this.walkSleeping = sleeping;
            invalidate();
        }
    }

    public void setOverlayConfig(boolean enabled, boolean always) {
        this.overlayEnabled = enabled;
        setAlpha(enabled ? targetAlpha : 0f);
        invalidate();
    }

    public void setTargetAlpha(float a) {
        this.targetAlpha = Math.max(0.20f, Math.min(0.95f, a));
        if (overlayEnabled) {
            setAlpha(this.targetAlpha);
        }
    }

    public void updateTouchFrame(int state, boolean isDragging, int lpPct, boolean isAirOn, List<Finger> newFingers) {
        if (!overlayEnabled) return;
        this.tpState = state;
        this.dragging = isDragging;
        this.longPressPct = lpPct;
        this.airMouseOn = isAirOn;
        this.fingers.clear();
        this.fingers.addAll(newFingers);
        animate().cancel();
        setAlpha(targetAlpha);
        invalidate();
    }

    public void showGesture(int gestId, String label) {
        if (!overlayEnabled) return;
        this.gestureBadge = (label != null) ? label : "";
        this.gestureBadgeUntil = System.currentTimeMillis() + 1250L;
        if (gestId == 10 || gestId == 1) gestureHighlightZone = 1;
        else if (gestId == 11 || gestId == 2 || gestId == 4 || gestId == 16) gestureHighlightZone = 2;
        else if (gestId == 7 || gestId == 15 || gestId == 8) gestureHighlightZone = 3;
        else if (gestId == 12) gestureHighlightZone = 4;
        else if (gestId == 5 || gestId == 13 || gestId == 17 || gestId == 18) gestureHighlightZone = 5;
        else if (gestId == 14 || gestId == 19 || gestId == 20) gestureHighlightZone = 6;
        else gestureHighlightZone = 0;

        animate().cancel();
        setAlpha(targetAlpha);
        handler.removeCallbacks(clearBadgeRunnable);
        handler.postDelayed(clearBadgeRunnable, 1250L);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        Context ctx = getContext();
        float topBadgeH = 24f * dp;
        float padMargin = 4f * dp;

        // Compact touchpad parked cleanly at user-chosen peripheral (xPct, yPct)
        float boxW = Math.min(w - 16f * dp, 152f * dp);
        float boxH = Math.min(h * 0.38f, 256f * dp);
        float targetCx = w * (overlayXPct / 100f);
        float boxLeft = Math.max(8f * dp, Math.min(w - boxW - 8f * dp, targetCx - boxW * 0.5f));
        float targetBottom = (h >= 600f) ? (h * (overlayYPct / 100f)) : (h - 14f * dp);
        float boxTop = Math.max(8f * dp, Math.min(h - boxH - 8f * dp, targetBottom - boxH));
        float boxRight = boxLeft + boxW;
        float boxBottom = boxTop + boxH;

        if (!loggedDrawOnce) {
            loggedDrawOnce = true;
            Log.i(TAG, String.format("onDraw canvas=%.0fx%.0f box=[%.0f,%.0f..%.0f,%.0f] xy=(%d%%,%d%%) alpha=%.2f",
                    w, h, boxLeft, boxTop, boxRight, boxBottom, overlayXPct, overlayYPct, getAlpha()));
        }

        padRect.set(boxLeft + padMargin, boxTop + topBadgeH + 4f * dp, boxRight - padMargin, boxBottom - padMargin);
        float pw = padRect.width();
        float ph = padRect.height();
        float corner = 20f * dp;

        // 1. Floating Gesture Pill above touchpad (single calm #EC141519 pill + 1dp rim + 6dp semantic dot)
        String activeBadge = (!gestureBadge.isEmpty() && System.currentTimeMillis() <= gestureBadgeUntil)
                ? gestureBadge
                : (dragging ? ctx.getString(R.string.pad_state_dragging) : "");
        if (!activeBadge.isEmpty()) {
            int dotCol;
            if (walkSleeping || gestureHighlightZone == 2 || tpState == TP_FORCE_HELD || tpState == TP_LONG_PRESS_FIRED) {
                dotCol = AMBER;
            } else if (dragging || gestureHighlightZone == 3 || gestureHighlightZone == 4 || gestureHighlightZone == 5) {
                dotCol = GREEN;
            } else {
                dotCol = SKY;
            }
            float maxPillW = Math.min(w - 24f * dp, 210f * dp);
            float availTxt = Math.max(40f * dp, maxPillW - 34f * dp);
            String drawTxt = TextUtils.ellipsize(activeBadge, badgeTextPaint, availTxt, TextUtils.TruncateAt.END).toString();
            float tw = badgeTextPaint.measureText(drawTxt);
            float pillW = Math.min(maxPillW, tw + 34f * dp);
            float cx = Math.max(pillW * 0.5f + 8f * dp, Math.min(w - pillW * 0.5f - 8f * dp, padRect.centerX()));
            tmpRect.set(cx - pillW * 0.5f, boxTop, cx + pillW * 0.5f, boxTop + topBadgeH);
            float pr = topBadgeH * 0.5f;
            canvas.drawRoundRect(tmpRect, pr, pr, badgeBgPaint);
            canvas.drawRoundRect(tmpRect, pr, pr, badgeRimPaint);

            badgeDotPaint.setColor(dotCol);
            canvas.drawCircle(tmpRect.left + 12f * dp, tmpRect.centerY(), 3f * dp, badgeDotPaint);
            Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
            float ty = tmpRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(drawTxt, tmpRect.left + 20f * dp, ty, badgeTextPaint);
        }

        // 2. Calm Dark Glass Pad Background (r=20dp)
        canvas.drawRoundRect(padRect, corner, corner, bgPaint);

        // Exact deadzone & zone coordinates synced 1:1 with aura_inputd.c:
        float dzBase = edgeDeadzonePct / 100f;
        float dzL, dzR, dzY;
        if (inputV2) {
            if (rightHanded) {
                dzR = dzBase;
                dzL = dzBase * 0.35f;
            } else {
                dzL = dzBase;
                dzR = dzBase * 0.35f;
            }
            dzY = dzBase * 0.45f;
        } else {
            dzL = dzBase;
            dzR = dzBase * 0.50f;
            dzY = dzBase * 0.45f;
        }

        float safeL = padRect.left + pw * dzL;
        float safeR = padRect.right - pw * dzR;
        float safeT = padRect.top + ph * dzY;
        float safeB = padRect.bottom - ph * dzY;

        boolean hasActivePalm = false;
        for (Finger f : fingers) {
            if (f.isPalm) {
                hasActivePalm = true;
                break;
            }
        }

        // 3. Subtle Frosted Palm-Rejection Deadzone (coral ONLY on active palm rejection)
        if (edgeDeadzonePct > 0) {
            deadzonePaint.setColor(hasActivePalm ? DEADZONE_PALM : DEADZONE_IDLE);
            canvas.save();
            canvas.clipRect(padRect);
            canvas.drawRect(padRect.left, padRect.top, safeL, padRect.bottom, deadzonePaint);
            canvas.drawRect(safeR, padRect.top, padRect.right, padRect.bottom, deadzonePaint);
            canvas.drawRect(safeL, padRect.top, safeR, safeT, deadzonePaint);
            canvas.drawRect(safeL, safeB, safeR, padRect.bottom, deadzonePaint);
            canvas.restore();
        }

        boolean fullTrackpadMode = (tpState == TP_MOVE || tpState == TP_DRAGGING);
        float safeCx = (safeL + safeR) * 0.5f;
        float safeCy = (safeT + safeB) * 0.5f;
        float safeAvailW = Math.max(40f * dp, (safeR - safeL) - 12f * dp);

        if (walkSleeping) {
            labelPaint.setColor(AMBER);
            drawCenteredClipped(canvas, ctx.getString(R.string.pad_sleep_title), safeCx, safeCy - 5f * dp, safeAvailW, labelPaint);
            hintPaint.setColor(INK_SECONDARY);
            drawCenteredClipped(canvas, ctx.getString(R.string.pad_sleep_sub), safeCx, safeCy + 11f * dp, safeAvailW, hintPaint);
        } else if (inputV2) {
            if (tpState == TP_FORCE_ZOOM) {
                zoneFillPaint.setColor(0x1FA8C7FA);
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(SKY);
                drawCenteredClipped(canvas, ctx.getString(R.string.pad_state_roll_zoom), safeCx, safeCy + 3.5f * dp, safeAvailW, labelPaint);
            } else if (tpState == TP_FORCE_HELD) {
                zoneFillPaint.setColor(0x1FF5C77E);
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(AMBER);
                drawCenteredClipped(canvas, ctx.getString(R.string.pad_state_force_held), safeCx, safeCy + 3.5f * dp, safeAvailW, labelPaint);
            } else if (tpState == TP_V2_SCROLL || tpState == TP_TWO_FINGER_SCROLL) {
                zoneFillPaint.setColor(0x1C81C995);
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(GREEN);
                drawCenteredClipped(canvas, ctx.getString(R.string.pad_state_scroll), safeCx, safeCy + 3.5f * dp, safeAvailW, labelPaint);
            } else if (dragging) {
                labelPaint.setColor(SKY);
                drawCenteredClipped(canvas, ctx.getString(R.string.pad_state_dragging), safeCx, safeCy + 3.5f * dp, safeAvailW, labelPaint);
            } else if (fingers.isEmpty()) {
                // Single whisper-quiet localized 1-line hint (zero 4-line clutter!)
                hintPaint.setColor(INK_MUTED);
                String hint = ctx.getString(airMouseOn ? R.string.pad_hint_v2_air : R.string.pad_hint_v2_pad);
                drawCenteredClipped(canvas, hint, safeCx, safeCy + 3f * dp, safeAvailW, hintPaint);
            }
        } else if (!fullTrackpadMode) {
            float hScrollTopY = padRect.top + ph * (1.0f - dzY - 0.13f);
            float rightScrollX = padRect.left + pw * (1.0f - dzR - 0.18f);
            float toggleRightX = padRect.left + pw * (dzL + 0.38f);
            float toggleBotY = padRect.top + ph * (dzY + 0.13f);

            if (tpState == TP_SIDE_SCROLL || gestureHighlightZone == 3) {
                zoneFillPaint.setColor(0x2481C995);
                canvas.drawRect(rightScrollX, safeT, safeR, hScrollTopY, zoneFillPaint);
            }
            if (tpState == TP_BOTTOM_HSCROLL || gestureHighlightZone == 4) {
                zoneFillPaint.setColor(0x2481C995);
                canvas.drawRect(safeL, hScrollTopY, safeR, safeB, zoneFillPaint);
            }

            tmpRect.set(safeL + 3f * dp, safeT + 3f * dp, toggleRightX - 2f * dp, toggleBotY - 2f * dp);
            toggleBgPaint.setColor(airMouseOn ? 0x2EA8C7FA : 0x1AFFFFFF);
            toggleBorderPaint.setColor(airMouseOn ? 0x4DA8C7FA : 0x24FFFFFF);
            canvas.drawRoundRect(tmpRect, 9f * dp, 9f * dp, toggleBgPaint);
            canvas.drawRoundRect(tmpRect, 9f * dp, 9f * dp, toggleBorderPaint);

            hintPaint.setColor(airMouseOn ? SKY : INK_SECONDARY);
            drawCenteredClipped(canvas,
                    ctx.getString(airMouseOn ? R.string.pad_toggle_air_on : R.string.pad_toggle_air_off),
                    tmpRect.centerX(), tmpRect.centerY() + 3f * dp, Math.max(20f * dp, tmpRect.width() - 4f * dp), hintPaint);

            canvas.drawLine(safeL + 2f, hScrollTopY, safeR - 2f, hScrollTopY, zoneLinePaint);
            canvas.drawLine(rightScrollX, safeT + 2f, rightScrollX, hScrollTopY, zoneLinePaint);

            hintPaint.setColor(INK_MUTED);
            drawCenteredClipped(canvas, ctx.getString(R.string.pad_hscroll),
                    (safeL + safeR) * 0.5f, (hScrollTopY + safeB) * 0.5f + 3f * dp, safeAvailW, hintPaint);
            if (fingers.isEmpty()) {
                drawCenteredClipped(canvas, ctx.getString(R.string.pad_hint_legacy),
                        (safeL + rightScrollX) * 0.5f, (toggleBotY + hScrollTopY) * 0.5f + 3f * dp,
                        Math.max(30f * dp, rightScrollX - safeL - 8f * dp), hintPaint);
            }
        } else {
            labelPaint.setColor(dragging ? SKY : INK_SECONDARY);
            drawCenteredClipped(canvas,
                    ctx.getString(dragging ? R.string.pad_state_dragging : R.string.pad_state_trackpad),
                    padRect.centerX(), padRect.centerY() + 3.5f * dp, safeAvailW, labelPaint);
        }

        // 4. Constant 1dp subtle specular rim (zero neon / rainbow perimeter!)
        canvas.drawRoundRect(padRect, corner, corner, borderPaint);

        // 5. Live touch dots (#A8C7FA dot + #F5C77E pressure arc; coral ring on palm)
        for (Finger f : fingers) {
            float nx = Math.max(0f, Math.min(1f, f.x / TP_MAX_X));
            float ny = Math.max(0f, Math.min(1f, f.y / TP_MAX_Y));
            float fx = padRect.left + nx * pw;
            float fy = padRect.top + ny * ph;

            if (f.isPalm) {
                float r = (10f + Math.min(f.major, 100) * 0.10f) * dp;
                canvas.drawCircle(fx, fy, r, palmPaint);
                float d = 4.0f * dp;
                canvas.drawLine(fx - d, fy - d, fx + d, fy + d, palmPaint);
                canvas.drawLine(fx + d, fy - d, fx - d, fy + d, palmPaint);
            } else {
                float baseR = (8.0f + Math.min(f.pressure, 12000) / 12000f * 7.5f) * dp;
                fingerFillPaint.setColor(SKY_HALO);
                canvas.drawCircle(fx, fy, baseR + 4f * dp, fingerFillPaint);

                fingerRingPaint.setColor(SKY);
                canvas.drawCircle(fx, fy, baseR, fingerRingPaint);

                fingerFillPaint.setColor(INK_PRIMARY);
                canvas.drawCircle(fx, fy, 3.2f * dp, fingerFillPaint);

                if (longPressPct > 0 && (tpState == TP_SINGLE_CANDIDATE || tpState == TP_FORCE_HELD
                        || tpState == TP_FORCE_ZOOM || tpState == TP_FORCE_RELEASED)) {
                    float ar = baseR + 5.0f * dp;
                    tmpRect.set(fx - ar, fy - ar, fx + ar, fy + ar);
                    arcPaint.setColor(AMBER);
                    canvas.drawArc(tmpRect, -90f, 360f * (longPressPct / 100f), false, arcPaint);
                }
            }
        }
    }

    private static void drawCenteredClipped(Canvas canvas, String text, float cx, float y, float maxW, TextPaint paint) {
        if (text == null || text.isEmpty()) return;
        String clipped = TextUtils.ellipsize(text, paint, maxW, TextUtils.TruncateAt.END).toString();
        canvas.drawText(clipped, cx, y, paint);
    }
}
