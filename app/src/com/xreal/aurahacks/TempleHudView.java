package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

/**
 * XREAL Native-Style 3-Mode Temple Button HUD:
 *   [ 亮度 (Brightness) | 电致变 (Electrochromic) | 音量 (Volume) ]
 * Small temple button (MACRO_1) cycles the selected mode; +/- adjusts it.
 */
public class TempleHudView extends View {

    public static final int MODE_BRIGHTNESS = 0;
    public static final int MODE_DIMMING = 1;
    public static final int MODE_VOLUME = 2;

    private static final int DEFAULT_BORDER_COLOR = Color.argb(170, 79, 195, 247);

    private int activeMode = MODE_BRIGHTNESS;
    private int brightnessPct = 55;
    private int volumePct = 50;
    private int dimmingIndex = 0;
    private int dimmingLevels = 5;
    private String overrideBanner = "";
    private String overrideSubtitle = "";
    private int bannerAccentColor = DEFAULT_BORDER_COLOR;

    private boolean visibleState = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideRunnable = () -> {
        visibleState = false;
        overrideBanner = "";
        overrideSubtitle = "";
        bannerAccentColor = DEFAULT_BORDER_COLOR;
        animate().alpha(0f).setDuration(260).start();
    };

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subtitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float dp;

    public TempleHudView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;

        bgPaint.setColor(Color.argb(232, 12, 18, 28));
        borderPaint.setColor(DEFAULT_BORDER_COLOR);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.6f * dp);

        pillPaint.setColor(Color.argb(220, 24, 96, 148));

        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTextSize(13f * dp);
        titlePaint.setFakeBoldText(true);

        subtitlePaint.setTextAlign(Paint.Align.CENTER);
        subtitlePaint.setTextSize(11.5f * dp);
        subtitlePaint.setColor(Color.argb(215, 212, 228, 242));

        accentBarPaint.setColor(DEFAULT_BORDER_COLOR);

        valPaint.setTextAlign(Paint.Align.CENTER);
        valPaint.setTextSize(11.5f * dp);

        barBgPaint.setColor(Color.argb(90, 255, 255, 255));
        barFillPaint.setColor(Color.rgb(79, 195, 247));

        hintPaint.setColor(Color.argb(145, 195, 220, 240));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(9.5f * dp);

        setAlpha(1f);
    }

    public boolean isHudVisible() {
        return visibleState;
    }

    public int getActiveMode() {
        return activeMode;
    }

    public void showHud(int mode, int brightPct, int dimIdx, int dimLvls, int volPct) {
        this.activeMode = mode;
        this.brightnessPct = Math.max(0, Math.min(100, brightPct));
        this.dimmingIndex = Math.max(0, dimIdx);
        this.dimmingLevels = Math.max(2, dimLvls);
        this.volumePct = Math.max(0, Math.min(100, volPct));
        this.overrideBanner = "";
        this.overrideSubtitle = "";
        this.bannerAccentColor = DEFAULT_BORDER_COLOR;
        reveal(3200L);
    }

    public void showBanner(String msg) {
        showBanner(msg, "", DEFAULT_BORDER_COLOR, 1800L);
    }

    public void showBanner(String title, String subtitle, int accentColor, long durationMs) {
        this.overrideBanner = (title != null) ? title : "";
        this.overrideSubtitle = (subtitle != null) ? subtitle : "";
        this.bannerAccentColor = accentColor;
        reveal(Math.max(800L, durationMs));
    }

    private void reveal(long durationMs) {
        visibleState = true;
        animate().cancel();
        setAlpha(1f);
        handler.removeCallbacks(hideRunnable);
        handler.postDelayed(hideRunnable, durationMs);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Draw cleanly near the TOP center of the full-FOV (1920x1200) transparent canvas
        // so temple button adjustments & toasts never block the center of vision.
        boolean isBanner = !overrideBanner.isEmpty();
        boolean hasSub = isBanner && !overrideSubtitle.isEmpty();
        float targetH = isBanner ? (hasSub ? 82f * dp : 62f * dp) : 114f * dp;
        float boxW = Math.min(w - 16f * dp, 430f * dp);
        float boxH = Math.min(h - 16f * dp, targetH);
        float left = (w - boxW) * 0.5f;
        float top = Math.min(44f * dp, Math.max(4f * dp, h - boxH - 4f * dp));
        rect.set(left, top, left + boxW, top + boxH);
        float rad = 18f * dp;

        borderPaint.setColor(isBanner ? bannerAccentColor : DEFAULT_BORDER_COLOR);
        canvas.drawRoundRect(rect, rad, rad, bgPaint);
        canvas.drawRoundRect(rect, rad, rad, borderPaint);

        if (isBanner) {
            accentBarPaint.setColor(bannerAccentColor);
            float barL = rect.left + 12f * dp;
            float barT = rect.top + 14f * dp;
            float barB = rect.bottom - 14f * dp;
            canvas.drawRoundRect(barL, barT, barL + 4f * dp, barB, 2f * dp, 2f * dp, accentBarPaint);

            titlePaint.setColor(Color.WHITE);
            titlePaint.setTextSize(15.5f * dp);
            if (hasSub) {
                canvas.drawText(overrideBanner, rect.centerX() + 4f * dp, rect.top + 34f * dp, titlePaint);
                canvas.drawText(overrideSubtitle, rect.centerX() + 4f * dp, rect.top + 59f * dp, subtitlePaint);
            } else {
                canvas.drawText(overrideBanner, rect.centerX() + 4f * dp, rect.centerY() + 5.5f * dp, titlePaint);
            }
            return;
        }

        String dimLabel = (dimmingLevels == 5)
                ? ((dimmingIndex + 1) + "/5 · " + (10 + dimmingIndex * 20) + "%")
                : ((dimmingIndex + 1) + " / " + dimmingLevels);
        String[] names = {"☀ 亮度", "◐ 电致变", "♪ 音量"};
        String[] vals = {
                brightnessPct + "%",
                dimLabel,
                volumePct + "%"
        };

        float innerPad = 10f * dp;
        float tabW = (rect.width() - innerPad * 2f) / 3f;
        float tabTop = rect.top + 8f * dp;
        float tabBottom = rect.top + 52f * dp;

        for (int i = 0; i < 3; i++) {
            float l = rect.left + innerPad + i * tabW + 3f * dp;
            float r = l + tabW - 6f * dp;
            boolean sel = (i == activeMode);
            if (sel) {
                if (i == MODE_BRIGHTNESS) pillPaint.setColor(Color.argb(230, 217, 130, 20));
                else if (i == MODE_DIMMING) pillPaint.setColor(Color.argb(230, 94, 53, 177));
                else pillPaint.setColor(Color.argb(230, 2, 136, 209));
                canvas.drawRoundRect(l, tabTop, r, tabBottom, 12f * dp, 12f * dp, pillPaint);
            }
            float cx = (l + r) * 0.5f;
            titlePaint.setTextSize(12.5f * dp);
            titlePaint.setColor(sel ? Color.WHITE : Color.argb(165, 200, 220, 240));
            canvas.drawText(names[i], cx, tabTop + 19f * dp, titlePaint);

            valPaint.setColor(sel ? Color.argb(245, 255, 255, 255) : Color.argb(125, 180, 200, 220));
            canvas.drawText(vals[i], cx, tabTop + 36f * dp, valPaint);
        }

        // Progress bar for active mode
        float barL = rect.left + 18f * dp;
        float barR = rect.right - 18f * dp;
        float barY = tabBottom + 9f * dp;
        float barH = 5f * dp;
        canvas.drawRoundRect(barL, barY, barR, barY + barH, 3f * dp, 3f * dp, barBgPaint);

        float frac;
        if (activeMode == MODE_BRIGHTNESS) {
            frac = brightnessPct / 100f;
            barFillPaint.setColor(Color.rgb(255, 193, 7));
        } else if (activeMode == MODE_DIMMING) {
            frac = (dimmingIndex + 1f) / Math.max(1f, dimmingLevels);
            barFillPaint.setColor(Color.rgb(179, 136, 255));
        } else {
            frac = volumePct / 100f;
            barFillPaint.setColor(Color.rgb(79, 195, 247));
        }
        canvas.drawRoundRect(barL, barY, barL + (barR - barL) * frac, barY + barH, 3f * dp, 3f * dp, barFillPaint);

        canvas.drawText("小键切项 · +/- 调节 · 长按小键居中", rect.centerX(), rect.bottom - 7f * dp, hintPaint);
    }
}
