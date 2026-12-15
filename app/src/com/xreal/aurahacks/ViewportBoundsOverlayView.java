package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Full-viewport transparent HUD projected on MIRROR_ACCESSIBILITY_OVERLAY (1920x1200 @ 0.68m).
 *
 * Visually projects:
 *  1. Cyan corner brackets around the full 1920x1200 head-following eye viewport + center crosshair
 *  2. Amber/mint dashed rectangle representing aura_inputd's active Air Mouse clamp boundary (vpW x vpH)
 *  3. Red glowing edge bars whenever the virtual cursor clamps against Left/Right/Top/Bottom
 *  4. Live green target reticle showing aura_inputd's internal virtual cursor position (curX, curY)
 *     so the user can directly see any offset between the software clamp box and the real XR mouse cursor!
 */
public class ViewportBoundsOverlayView extends View {

    private static final int CLAMP_LEFT = 1;
    private static final int CLAMP_RIGHT = 2;
    private static final int CLAMP_TOP = 4;
    private static final int CLAMP_BOTTOM = 8;

    private int curX = 0;
    private int curY = 0;
    private int vpW = 2640;
    private int vpH = 1620;
    private int clampMask = 0;
    private boolean clampEnabled = true;

    private final float dp;
    private final Paint eyeFramePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clampBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clampEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boxRect = new RectF();

    public ViewportBoundsOverlayView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;

        eyeFramePaint.setColor(Color.argb(140, 79, 195, 247));
        eyeFramePaint.setStyle(Paint.Style.STROKE);
        eyeFramePaint.setStrokeWidth(2.2f * dp);

        clampBoxPaint.setColor(Color.argb(185, 255, 202, 40));
        clampBoxPaint.setStyle(Paint.Style.STROKE);
        clampBoxPaint.setStrokeWidth(2.2f * dp);
        clampBoxPaint.setPathEffect(new DashPathEffect(new float[]{12f * dp, 8f * dp}, 0));

        clampEdgePaint.setColor(Color.argb(235, 255, 61, 61));
        clampEdgePaint.setStyle(Paint.Style.STROKE);
        clampEdgePaint.setStrokeWidth(5f * dp);
        clampEdgePaint.setStrokeCap(Paint.Cap.ROUND);

        reticlePaint.setColor(Color.argb(225, 105, 240, 174));
        reticlePaint.setStyle(Paint.Style.STROKE);
        reticlePaint.setStrokeWidth(2f * dp);

        reticleFillPaint.setColor(Color.argb(210, 105, 240, 174));
        reticleFillPaint.setStyle(Paint.Style.FILL);

        pillBgPaint.setColor(Color.argb(135, 10, 16, 26));
        pillBgPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.argb(235, 235, 245, 255));
        textPaint.setTextSize(11.5f * dp);
        textPaint.setFakeBoldText(true);
    }

    public void updateState(int cx, int cy, int w, int h, int mask, boolean enabled) {
        this.curX = cx;
        this.curY = cy;
        this.vpW = Math.max(200, w);
        this.vpH = Math.max(120, h);
        this.clampMask = mask;
        this.clampEnabled = enabled;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 1. Outer eye-following viewport corner brackets (1920x1200 MIRROR_ACCESSIBILITY_OVERLAY)
        float m = 12f * dp;
        float br = 34f * dp;
        // Top-Left
        canvas.drawLine(m, m, m + br, m, eyeFramePaint);
        canvas.drawLine(m, m, m, m + br, eyeFramePaint);
        // Top-Right
        canvas.drawLine(w - m, m, w - m - br, m, eyeFramePaint);
        canvas.drawLine(w - m, m, w - m, m + br, eyeFramePaint);
        // Bottom-Left
        canvas.drawLine(m, h - m, m + br, h - m, eyeFramePaint);
        canvas.drawLine(m, h - m, m, h - m - br, eyeFramePaint);
        // Bottom-Right
        canvas.drawLine(w - m, h - m, w - m - br, h - m, eyeFramePaint);
        canvas.drawLine(w - m, h - m, w - m, h - m - br, eyeFramePaint);

        // Subtle center eye crosshair
        float cx0 = w * 0.5f;
        float cy0 = h * 0.5f;
        float ch = 10f * dp;
        canvas.drawLine(cx0 - ch, cy0, cx0 + ch, cy0, eyeFramePaint);
        canvas.drawLine(cx0, cy0 - ch, cx0, cy0 + ch, eyeFramePaint);

        // 2. Active Air Mouse clamp boundary mapped with empirically measured XR scale:
        //    2704 REL counts/rad => 1920px (0.976 rad) = 2640 REL_X, 1200px (0.641 rad) = 1733 REL_Y
        float sx = w / 2640f;
        float sy = h / 1733f;
        float boxW = Math.min(w - 2 * m, vpW * sx);
        float boxH = Math.min(h - 2 * m, vpH * sy);
        boxRect.set(cx0 - boxW * 0.5f, cy0 - boxH * 0.5f, cx0 + boxW * 0.5f, cy0 + boxH * 0.5f);

        clampBoxPaint.setColor(clampEnabled
                ? Color.argb(185, 255, 202, 40)
                : Color.argb(85, 160, 175, 190));
        canvas.drawRect(boxRect, clampBoxPaint);

        // 3. Highlight whichever boundary edges are actively clamping right now!
        if (clampEnabled && clampMask != 0) {
            if ((clampMask & CLAMP_LEFT) != 0) {
                canvas.drawLine(boxRect.left, boxRect.top, boxRect.left, boxRect.bottom, clampEdgePaint);
            }
            if ((clampMask & CLAMP_RIGHT) != 0) {
                canvas.drawLine(boxRect.right, boxRect.top, boxRect.right, boxRect.bottom, clampEdgePaint);
            }
            if ((clampMask & CLAMP_TOP) != 0) {
                canvas.drawLine(boxRect.left, boxRect.top, boxRect.right, boxRect.top, clampEdgePaint);
            }
            if ((clampMask & CLAMP_BOTTOM) != 0) {
                canvas.drawLine(boxRect.left, boxRect.bottom, boxRect.right, boxRect.bottom, clampEdgePaint);
            }
        }

        // 4. Live virtual cursor marker (where aura_inputd believes the cursor is)
        float vx = Math.max(m, Math.min(w - m, cx0 + curX * sx));
        float vy = Math.max(m, Math.min(h - m, cy0 + curY * sy));
        int dotCol = (clampEnabled && clampMask != 0)
                ? Color.rgb(255, 82, 82)
                : Color.rgb(105, 240, 174);
        reticlePaint.setColor(dotCol);
        reticleFillPaint.setColor(dotCol);
        float r = 11f * dp;
        canvas.drawCircle(vx, vy, r, reticlePaint);
        canvas.drawCircle(vx, vy, 3.2f * dp, reticleFillPaint);
        canvas.drawLine(vx - r - 4f * dp, vy, vx - r + 3f * dp, vy, reticlePaint);
        canvas.drawLine(vx + r - 3f * dp, vy, vx + r + 4f * dp, vy, reticlePaint);
        canvas.drawLine(vx, vy - r - 4f * dp, vx, vy - r + 3f * dp, reticlePaint);
        canvas.drawLine(vx, vy + r - 3f * dp, vx, vy + r + 4f * dp, reticlePaint);

        // 5. Compact top-left diagnostic pill
        Context ctx = getContext();
        StringBuilder edgeSb = new StringBuilder();
        if ((clampMask & CLAMP_LEFT) != 0) edgeSb.append(ctx.getString(R.string.bounds_edge_l));
        if ((clampMask & CLAMP_RIGHT) != 0) edgeSb.append(ctx.getString(R.string.bounds_edge_r));
        if ((clampMask & CLAMP_TOP) != 0) edgeSb.append(ctx.getString(R.string.bounds_edge_t));
        if ((clampMask & CLAMP_BOTTOM) != 0) edgeSb.append(ctx.getString(R.string.bounds_edge_b));
        String edgeStr = edgeSb.length() == 0 ? ctx.getString(R.string.bounds_edge_none) : edgeSb.toString();

        String info = ctx.getString(R.string.bounds_info_fmt,
                ctx.getString(clampEnabled ? R.string.common_enabled : R.string.common_disabled),
                vpW, vpH, curX, curY, edgeStr);
        float tw = textPaint.measureText(info) + 22f * dp;
        float px = cx0 - tw * 0.5f;
        float py = m + 8f * dp;
        float ph = 28f * dp;
        canvas.drawRoundRect(px, py, px + tw, py + ph, 10f * dp, 10f * dp, pillBgPaint);
        canvas.drawText(info, px + 11f * dp, py + 18.5f * dp, textPaint);
    }
}
