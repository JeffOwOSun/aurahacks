package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Spatial real-time visualizer of the Puck IQS9150 touchpad (1440 x 2880).
 *
 * Clean buttonless layout (1:1 synced with aura_inputd.c):
 *  - Outer perimeter rim: Edge Palm-Rejection Deadzone (configurable %, default 10%)
 *  - Top-Left pill (just inside deadzone): Air Mouse ON/OFF toggle
 *  - Right Strip (full height above bottom H-scroll): Single-hand Vertical Scroll (with fling inertia)
 *  - Bottom Strip (just inside bottom deadzone): Single-hand Horizontal Scroll (with fling inertia)
 *  - Huge uncluttered Main Area (NO L/R click buttons!):
 *      1. Click (tap)                  -> Left Click
 *      2. Click & Hold                 -> Right Click
 *      3. Click & AirMouse / TouchMove -> Drag (when AirMouse ON; 1F move when OFF)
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
    private int gestureHighlightZone = 0; // 1=CLICK, 2=RIGHT, 3=RIGHT_SCROLL, 4=BOTTOM_HSCROLL, 5=DRAG, 6=AIR_TOGGLE
    private boolean overlayEnabled = true;
    private boolean centerPosition = true;
    private float targetAlpha = 0.58f;
    private int edgeDeadzonePct = 10;
    private int bottomYPct = 78;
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
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint palmPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF padRect = new RectF();
    private final RectF tmpRect = new RectF();
    private final float dp;

    public TouchpadOverlayView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;

        bgPaint.setColor(Color.argb(128, 10, 16, 26));
        bgPaint.setStyle(Paint.Style.FILL);

        deadzonePaint.setColor(Color.argb(75, 229, 57, 53));
        deadzonePaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(Color.argb(175, 79, 195, 247));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.6f * dp);

        zoneLinePaint.setColor(Color.argb(90, 185, 220, 248));
        zoneLinePaint.setStyle(Paint.Style.STROKE);
        zoneLinePaint.setStrokeWidth(1.0f * dp);
        zoneLinePaint.setPathEffect(new DashPathEffect(new float[]{4f * dp, 4f * dp}, 0));

        zoneFillPaint.setStyle(Paint.Style.FILL);
        toggleBgPaint.setStyle(Paint.Style.FILL);
        toggleBorderPaint.setStyle(Paint.Style.STROKE);
        toggleBorderPaint.setStrokeWidth(1.3f * dp);

        labelPaint.setColor(Color.argb(190, 215, 236, 252));
        labelPaint.setTextSize(9.5f * dp);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        fingerFillPaint.setStyle(Paint.Style.FILL);
        fingerRingPaint.setStyle(Paint.Style.STROKE);
        fingerRingPaint.setStrokeWidth(2f * dp);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(3.2f * dp);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(Color.rgb(255, 183, 77));

        palmPaint.setStyle(Paint.Style.STROKE);
        palmPaint.setStrokeWidth(1.8f * dp);
        palmPaint.setColor(Color.argb(225, 239, 83, 80));
        palmPaint.setPathEffect(new DashPathEffect(new float[]{4f * dp, 3f * dp}, 0));

        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(Color.argb(205, 16, 26, 40));

        badgeTextPaint.setColor(Color.WHITE);
        badgeTextPaint.setTextSize(10.5f * dp);
        badgeTextPaint.setFakeBoldText(true);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);

        setAlpha(targetAlpha);
    }

    public void setAirMouseState(boolean on) {
        if (this.airMouseOn != on) {
            this.airMouseOn = on;
            invalidate();
        }
    }

    public void setCenterPosition(boolean center) {
        if (this.centerPosition != center) {
            this.centerPosition = center;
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

    public void setBottomYPct(int pct) {
        int clamped = Math.max(55, Math.min(96, pct));
        if (this.bottomYPct != clamped) {
            this.bottomYPct = clamped;
            loggedDrawOnce = false;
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
        this.gestureBadge = label;
        this.gestureBadgeUntil = System.currentTimeMillis() + 1250;
        if (gestId == 10 || gestId == 1) gestureHighlightZone = 1;
        else if (gestId == 11 || gestId == 2 || gestId == 4 || gestId == 16) gestureHighlightZone = 2;
        else if (gestId == 7 || gestId == 15) gestureHighlightZone = 3;
        else if (gestId == 12) gestureHighlightZone = 4;
        else if (gestId == 5 || gestId == 13 || gestId == 17 || gestId == 18) gestureHighlightZone = 5;
        else if (gestId == 14 || gestId == 19 || gestId == 20) gestureHighlightZone = 6;
        else gestureHighlightZone = 0;

        animate().cancel();
        setAlpha(targetAlpha);
        handler.removeCallbacks(clearBadgeRunnable);
        handler.postDelayed(clearBadgeRunnable, 1250);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float topBadgeH = 22f * dp;
        float padMargin = 4f * dp;

        // Compact touchpad placed cleanly in the lower portion of the full-FOV (1920x1200) canvas
        float boxW = Math.min(w - 16f * dp, 148f * dp);
        float boxH = Math.min(h * 0.38f, 252f * dp);
        float targetBottom = (h >= 850f) ? (h * (bottomYPct / 100f)) : (h - 14f * dp);
        float boxLeft = centerPosition ? (w - boxW) * 0.5f : (w - boxW - 64f * dp);
        float boxTop = Math.max(4f * dp, targetBottom - boxH);
        float boxRight = boxLeft + boxW;
        float boxBottom = boxTop + boxH;

        if (!loggedDrawOnce) {
            loggedDrawOnce = true;
            Log.i(TAG, String.format("onDraw canvas=%.0fx%.0f box=[%.0f,%.0f..%.0f,%.0f] bottomPct=%d alpha=%.2f",
                    w, h, boxLeft, boxTop, boxRight, boxBottom, bottomYPct, getAlpha()));
        }

        padRect.set(boxLeft + padMargin, boxTop + topBadgeH + 3f * dp, boxRight - padMargin, boxBottom - padMargin);
        float pw = padRect.width();
        float ph = padRect.height();
        float corner = 16f * dp;

        // 1. Floating gesture badge above touchpad
        float badgeCx = padRect.centerX();
        if (!gestureBadge.isEmpty() && System.currentTimeMillis() <= gestureBadgeUntil) {
            float tw = badgeTextPaint.measureText(gestureBadge) + 20f * dp;
            tmpRect.set(badgeCx - tw * 0.5f, boxTop + 1f * dp, badgeCx + tw * 0.5f, boxTop + topBadgeH);
            if (dragging || gestureHighlightZone == 5) {
                badgeBgPaint.setColor(Color.argb(220, 123, 31, 162));
            } else if (gestureHighlightZone == 6) {
                badgeBgPaint.setColor(airMouseOn ? Color.argb(220, 0, 131, 143) : Color.argb(220, 69, 90, 100));
            } else if (gestureHighlightZone == 2) {
                badgeBgPaint.setColor(Color.argb(220, 198, 114, 0));
            } else if (gestureHighlightZone == 3 || gestureHighlightZone == 4) {
                badgeBgPaint.setColor(Color.argb(220, 27, 118, 60));
            } else {
                badgeBgPaint.setColor(Color.argb(220, 2, 119, 189));
            }
            canvas.drawRoundRect(tmpRect, 11f * dp, 11f * dp, badgeBgPaint);
            canvas.drawText(gestureBadge, badgeCx, tmpRect.centerY() + 3.8f * dp, badgeTextPaint);
        } else if (dragging) {
            float tw = badgeTextPaint.measureText("拖动中 (空鼠/触控)") + 18f * dp;
            tmpRect.set(badgeCx - tw * 0.5f, boxTop + 1f * dp, badgeCx + tw * 0.5f, boxTop + topBadgeH);
            badgeBgPaint.setColor(Color.argb(220, 123, 31, 162));
            canvas.drawRoundRect(tmpRect, 11f * dp, 11f * dp, badgeBgPaint);
            canvas.drawText("拖动中 (空鼠/触控)", badgeCx, tmpRect.centerY() + 3.8f * dp, badgeTextPaint);
        }

        // 2. Pad background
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

        float hScrollTopY = padRect.top + ph * (1.0f - dzY - 0.13f);
        float rightScrollX = padRect.left + pw * (1.0f - dzR - 0.18f);
        float toggleRightX = padRect.left + pw * (dzL + 0.38f);
        float toggleBotY = padRect.top + ph * (dzY + 0.13f);

        // 3. Draw outer Edge Palm-Rejection Deadzone rim (subtle red-tinted frame)
        if (edgeDeadzonePct > 0) {
            canvas.save();
            canvas.clipRect(padRect);
            canvas.drawRect(padRect.left, padRect.top, safeL, padRect.bottom, deadzonePaint);
            canvas.drawRect(safeR, padRect.top, padRect.right, padRect.bottom, deadzonePaint);
            canvas.drawRect(safeL, padRect.top, safeR, safeT, deadzonePaint);
            canvas.drawRect(safeL, safeB, safeR, padRect.bottom, deadzonePaint);
            canvas.restore();
        }

        boolean fullTrackpadMode = (tpState == TP_MOVE || tpState == TP_DRAGGING);

        if (walkSleeping) {
            labelPaint.setColor(Color.argb(235, 255, 204, 128));
            labelPaint.setTextSize(10.5f * dp);
            labelPaint.setFakeBoldText(true);
            canvas.drawText("⏸ 竖持休眠锁定", padRect.centerX(), padRect.centerY() - 4f * dp, labelPaint);
            labelPaint.setFakeBoldText(false);
            labelPaint.setTextSize(8.5f * dp);
            labelPaint.setColor(Color.argb(185, 200, 218, 235));
            canvas.drawText("抬起或移动 Puck 自动唤醒", padRect.centerX(), padRect.centerY() + 12f * dp, labelPaint);
        } else if (inputV2) {
            // Clean Zone-Free Input v2 surface (zero spatial strips!)
            float safeCx = (safeL + safeR) * 0.5f;
            float safeCy = (safeT + safeB) * 0.5f;
            if (tpState == TP_FORCE_ZOOM) {
                zoneFillPaint.setColor(Color.argb(72, 171, 71, 188));
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(Color.rgb(234, 128, 252));
                labelPaint.setTextSize(11f * dp);
                labelPaint.setFakeBoldText(true);
                canvas.drawText("⟳ 旋腕缩放表冠", safeCx, safeCy + 4f * dp, labelPaint);
                labelPaint.setFakeBoldText(false);
            } else if (tpState == TP_FORCE_HELD) {
                zoneFillPaint.setColor(Color.argb(65, 255, 167, 38));
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(Color.rgb(255, 204, 128));
                labelPaint.setTextSize(10.5f * dp);
                labelPaint.setFakeBoldText(true);
                canvas.drawText("● 重压锁定（松手右键 / 旋腕缩放）", safeCx, safeCy + 4f * dp, labelPaint);
                labelPaint.setFakeBoldText(false);
            } else if (tpState == TP_V2_SCROLL || tpState == TP_TWO_FINGER_SCROLL) {
                zoneFillPaint.setColor(Color.argb(48, 102, 187, 106));
                canvas.drawRect(safeL, safeT, safeR, safeB, zoneFillPaint);
                labelPaint.setColor(Color.rgb(165, 214, 167));
                labelPaint.setTextSize(10.5f * dp);
                canvas.drawText("↕ 原生触控滑屏 ⇄", safeCx, safeCy + 4f * dp, labelPaint);
            } else if (dragging) {
                labelPaint.setColor(Color.argb(200, 225, 190, 231));
                labelPaint.setTextSize(10.5f * dp);
                canvas.drawText("点按拖动中", safeCx, safeCy + 4f * dp, labelPaint);
            } else if (fingers.isEmpty()) {
                labelPaint.setColor(Color.argb(145, 195, 228, 252));
                labelPaint.setTextSize(8.6f * dp);
                if (airMouseOn) {
                    canvas.drawText("无分区全板 · Input v2", safeCx, safeCy - 22f * dp, labelPaint);
                    canvas.drawText("全板滑=原生触控滑屏 · 轻点=左键", safeCx, safeCy - 6f * dp, labelPaint);
                    canvas.drawText("重压=瞬发右键 · 重压旋腕=缩放", safeCx, safeCy + 10f * dp, labelPaint);
                    canvas.drawText("点一下再按住=拖动 · 边缘过冲自校准", safeCx, safeCy + 26f * dp, labelPaint);
                } else {
                    canvas.drawText("纯触控板模式 · Input v2", safeCx, safeCy - 14f * dp, labelPaint);
                    canvas.drawText("单指=移动 · 双指=2D滚动", safeCx, safeCy + 4f * dp, labelPaint);
                    canvas.drawText("重压=右键 · 点一下再按住=拖动", safeCx, safeCy + 20f * dp, labelPaint);
                }
            }
        } else if (!fullTrackpadMode) {
            // Active scroll zone highlights
            if (tpState == TP_SIDE_SCROLL || gestureHighlightZone == 3) {
                zoneFillPaint.setColor(Color.argb(105, 102, 187, 106));
                canvas.drawRect(rightScrollX, safeT, safeR, hScrollTopY, zoneFillPaint);
            }
            if (tpState == TP_BOTTOM_HSCROLL || gestureHighlightZone == 4) {
                zoneFillPaint.setColor(Color.argb(105, 102, 187, 106));
                canvas.drawRect(safeL, hScrollTopY, safeR, safeB, zoneFillPaint);
            }

            // Top-Left Air Mouse Toggle Pill (inside safe rect)
            tmpRect.set(safeL + 3f * dp, safeT + 3f * dp, toggleRightX - 2f * dp, toggleBotY - 2f * dp);
            boolean toggleActive = (tpState == TP_AIR_TOGGLE || gestureHighlightZone == 6);
            if (airMouseOn) {
                toggleBgPaint.setColor(toggleActive ? Color.argb(205, 0, 188, 212) : Color.argb(118, 0, 151, 167));
                toggleBorderPaint.setColor(Color.argb(225, 128, 222, 234));
            } else {
                toggleBgPaint.setColor(toggleActive ? Color.argb(185, 96, 125, 139) : Color.argb(85, 55, 71, 79));
                toggleBorderPaint.setColor(Color.argb(145, 144, 164, 174));
            }
            canvas.drawRoundRect(tmpRect, 9f * dp, 9f * dp, toggleBgPaint);
            canvas.drawRoundRect(tmpRect, 9f * dp, 9f * dp, toggleBorderPaint);

            labelPaint.setTextSize(8.0f * dp);
            labelPaint.setFakeBoldText(true);
            labelPaint.setColor(airMouseOn ? Color.argb(245, 224, 252, 255) : Color.argb(185, 190, 205, 220));
            canvas.drawText(airMouseOn ? "● 空鼠 开" : "○ 空鼠 关", tmpRect.centerX(), tmpRect.centerY() + 3.0f * dp, labelPaint);
            labelPaint.setFakeBoldText(false);

            // Clean divider dashed lines (ONLY right V-scroll & bottom H-scroll — NO L/R buttons!)
            canvas.drawLine(safeL + 2, hScrollTopY, safeR - 2, hScrollTopY, zoneLinePaint);
            canvas.drawLine(rightScrollX, safeT + 2, rightScrollX, hScrollTopY, zoneLinePaint);

            // Scrollbar labels
            labelPaint.setTextSize(8.8f * dp);
            labelPaint.setColor(Color.argb(180, 185, 238, 200));
            canvas.drawText("⇄ 左右滑", (safeL + safeR) * 0.5f, (hScrollTopY + safeB) * 0.5f + 3.0f * dp, labelPaint);

            float rsCx = (rightScrollX + safeR) * 0.5f;
            float rsCy = (safeT + hScrollTopY) * 0.5f;
            canvas.drawText("↑", rsCx, rsCy - 18f * dp, labelPaint);
            canvas.drawText("滑", rsCx, rsCy + 2f * dp, labelPaint);
            canvas.drawText("↓", rsCx, rsCy + 22f * dp, labelPaint);

            // Subtle main area gesture hint when idle
            if (fingers.isEmpty()) {
                labelPaint.setColor(Color.argb(130, 190, 222, 248));
                labelPaint.setTextSize(8.5f * dp);
                float mainCx = (safeL + rightScrollX) * 0.5f;
                float mainCy = (toggleBotY + hScrollTopY) * 0.5f;
                if (airMouseOn) {
                    canvas.drawText("滑动=移动 · 轻点=左键", mainCx, mainCy - 12f * dp, labelPaint);
                    canvas.drawText("长按=右键 · 双击拖=触控拖", mainCx, mainCy + 2f * dp, labelPaint);
                    canvas.drawText("按住不动+挥空鼠=空鼠拖", mainCx, mainCy + 16f * dp, labelPaint);
                } else {
                    canvas.drawText("滑动=移动 · 轻点=左键", mainCx, mainCy - 6f * dp, labelPaint);
                    canvas.drawText("长按=右键 · 双击按住=拖动", mainCx, mainCy + 10f * dp, labelPaint);
                }
            }
        } else {
            // Pure full-panel surface while moving/dragging
            labelPaint.setColor(dragging ? Color.argb(165, 225, 190, 231) : Color.argb(130, 179, 229, 252));
            labelPaint.setTextSize(10.5f * dp);
            canvas.drawText(dragging ? "拖动中" : "全屏触控板", padRect.centerX(), padRect.centerY() + 3.5f * dp, labelPaint);
        }

        // 4. Outer border color reflects current mode
        if (walkSleeping) {
            borderPaint.setColor(Color.argb(215, 255, 183, 77));
        } else if (dragging || tpState == TP_FORCE_ZOOM) {
            borderPaint.setColor(Color.argb(225, 206, 147, 216));
        } else if (tpState == TP_V2_SCROLL || tpState == TP_SIDE_SCROLL || tpState == TP_BOTTOM_HSCROLL || tpState == TP_TWO_FINGER_SCROLL) {
            borderPaint.setColor(Color.argb(215, 129, 199, 132));
        } else if (tpState == TP_FORCE_HELD || tpState == TP_LONG_PRESS_FIRED) {
            borderPaint.setColor(Color.argb(225, 255, 183, 77));
        } else {
            borderPaint.setColor(Color.argb(175, 79, 195, 247));
        }
        canvas.drawRoundRect(padRect, corner, corner, borderPaint);

        // 5. Draw live fingers (including red X palm markers & Z-axis pressure progress ring!)
        for (Finger f : fingers) {
            float nx = Math.max(0f, Math.min(1f, f.x / TP_MAX_X));
            float ny = Math.max(0f, Math.min(1f, f.y / TP_MAX_Y));
            float fx = padRect.left + nx * pw;
            float fy = padRect.top + ny * ph;

            if (f.isPalm) {
                float r = (10f + Math.min(f.major, 100) * 0.10f) * dp;
                canvas.drawCircle(fx, fy, r, palmPaint);
                float d = 4.2f * dp;
                canvas.drawLine(fx - d, fy - d, fx + d, fy + d, palmPaint);
                canvas.drawLine(fx + d, fy - d, fx - d, fy + d, palmPaint);
            } else {
                float baseR = (8.5f + Math.min(f.pressure, 12000) / 12000f * 8f) * dp;
                int mainColor = (dragging || tpState == TP_FORCE_ZOOM)
                        ? Color.rgb(206, 147, 216)
                        : (tpState == TP_AIR_TOGGLE)
                        ? Color.rgb(0, 229, 255)
                        : (tpState == TP_V2_SCROLL || tpState == TP_SIDE_SCROLL || tpState == TP_BOTTOM_HSCROLL)
                        ? Color.rgb(129, 199, 132)
                        : (tpState == TP_FORCE_HELD || tpState == TP_LONG_PRESS_FIRED)
                        ? Color.rgb(255, 183, 77)
                        : Color.rgb(79, 195, 247);

                fingerFillPaint.setColor(Color.argb(82, Color.red(mainColor), Color.green(mainColor), Color.blue(mainColor)));
                canvas.drawCircle(fx, fy, baseR + 4f * dp, fingerFillPaint);

                fingerRingPaint.setColor(mainColor);
                canvas.drawCircle(fx, fy, baseR, fingerRingPaint);

                fingerFillPaint.setColor(Color.WHITE);
                canvas.drawCircle(fx, fy, 3.5f * dp, fingerFillPaint);

                if (longPressPct > 0 && (tpState == TP_SINGLE_CANDIDATE || tpState == TP_FORCE_HELD || tpState == TP_FORCE_ZOOM || tpState == TP_FORCE_RELEASED)) {
                    float ar = baseR + 5.5f * dp;
                    tmpRect.set(fx - ar, fy - ar, fx + ar, fy + ar);
                    arcPaint.setColor(tpState == TP_FORCE_ZOOM ? Color.rgb(224, 128, 252) : Color.rgb(255, 183, 77));
                    canvas.drawArc(tmpRect, -90f, 360f * (longPressPct / 100f), false, arcPaint);
                }
            }
        }
    }
}
