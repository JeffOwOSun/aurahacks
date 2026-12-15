package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * Top-down concave spatial curvature diagram matching DESIGN_SYSTEM.md §4.4 (v1.3):
 *  - User sits at BOTTOM (92, 59.5) facing UPWARD (head circle + visor arc + FOV cone).
 *  - Screen sits ABOVE anchored at center (92, 16) and bends CONCAVE around the user
 *    (wings drop DOWNWARD yEnd = 16 + sag > 16; quadratic control point yc = 16 - sag < 16).
 */
public final class CurvedDiagramView extends View {

    private int strengthPct = 85;

    private final Paint conePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint visorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arcPath = new Path();
    private final Path conePath = new Path();
    private final Path visorPath = new Path();

    public CurvedDiagramView(Context ctx) {
        super(ctx);
        conePaint.setStyle(Paint.Style.FILL);
        conePaint.setColor(0x14A8C7FA); // subtle 8% primary FOV cone

        rayPaint.setStyle(Paint.Style.STROKE);
        rayPaint.setColor(0x47A8C7FA);
        rayPaint.setStrokeWidth(XrTheme.dpf(ctx, 1f));
        rayPaint.setPathEffect(new DashPathEffect(
                new float[]{ XrTheme.dpf(ctx, 3f), XrTheme.dpf(ctx, 3f) }, 0f));

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setColor(XrTheme.PRIMARY);
        arcPaint.setStrokeWidth(XrTheme.dpf(ctx, 3f));
        arcPaint.setStrokeCap(Paint.Cap.ROUND);

        wingPaint.setStyle(Paint.Style.FILL);
        wingPaint.setColor(XrTheme.ON_PRIMARY_CONTAINER);

        visorPaint.setStyle(Paint.Style.STROKE);
        visorPaint.setColor(XrTheme.PRIMARY);
        visorPaint.setStrokeWidth(XrTheme.dpf(ctx, 1.8f));
        visorPaint.setStrokeCap(Paint.Cap.ROUND);

        headPaint.setStyle(Paint.Style.FILL);
        headPaint.setColor(XrTheme.ON_SURFACE_VARIANT);

        labelPaint.setColor(XrTheme.ON_SURFACE_MUTED);
        labelPaint.setTextSize(XrTheme.dpf(ctx, 9.5f));
    }

    public void setStrengthPct(int pct) {
        int c = Math.max(0, Math.min(150, pct));
        if (this.strengthPct != c) {
            this.strengthPct = c;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(XrTheme.dp(getContext(), 184), XrTheme.dp(getContext(), 72));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float sx = getWidth() / 184f;
        float sy = getHeight() / 72f;

        // Exact §4.4 panel-anchored concave Bézier math
        float t = strengthPct / 150f;
        float sag = t * 24f;
        float inset = t * 8f;
        float x1 = (22f + inset) * sx;
        float x2 = (162f - inset) * sx;
        float cx = 92f * sx;
        float yEnd = (16f + sag) * sy;
        float yc = (16f - sag) * sy;
        float eyeY = 53f * sy;

        // Translucent FOV cone from user visor up to screen wings
        conePath.reset();
        conePath.moveTo(cx, eyeY);
        conePath.lineTo(x1, yEnd);
        conePath.quadTo(cx, yc, x2, yEnd);
        conePath.close();
        canvas.drawPath(conePath, conePaint);

        // Dashed sightlines
        canvas.drawLine(cx, eyeY, x1, yEnd, rayPaint);
        canvas.drawLine(cx, eyeY, x2, yEnd, rayPaint);

        // Concave screen arc (center pinned at y=16, wings wrap down toward bottom user)
        arcPath.reset();
        arcPath.moveTo(x1, yEnd);
        arcPath.quadTo(cx, yc, x2, yEnd);
        canvas.drawPath(arcPath, arcPaint);

        // Wing endpoint dots
        float wr = 2.2f * sx;
        canvas.drawCircle(x1, yEnd, wr, wingPaint);
        canvas.drawCircle(x2, yEnd, wr, wingPaint);

        // Bottom user visor arc (facing upward) & head dot
        visorPath.reset();
        visorPath.moveTo(84.5f * sx, 54.5f * sy);
        visorPath.quadTo(cx, 49.5f * sy, 99.5f * sx, 54.5f * sy);
        canvas.drawPath(visorPath, visorPaint);
        canvas.drawCircle(cx, 59.5f * sy, 4.8f * sx, headPaint);

        // Quiet spatial labels
        canvas.drawText(getContext().getString(R.string.curved_diagram_screen), 10f * sx, 13f * sy, labelPaint);
        canvas.drawText(getContext().getString(R.string.curved_diagram_view), 103f * sx, 63f * sy, labelPaint);
    }
}
