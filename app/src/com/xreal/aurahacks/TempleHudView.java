package com.xreal.aurahacks;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * AuraHacks HUD v1.5 — XREAL One Pro-Inspired 3 Circular Progress Rings (Zero Text)
 * with Fixed-Layout +Z Focus Pop, plus Compact Android XR Native Status Banner Toasts.
 *
 * Locked v1.5 Spec (Style B + XR Sky Blue #A8C7FA):
 *  - Invariant outer dark-glass capsule (244dp x 82dp, r=41dp) centered at (W/2, 76dp).
 *    NEVER changes width or shifts horizontally when cycling modes.
 *  - 3 fixed ring centers: cx = [W/2 - 76dp, W/2, W/2 + 76dp], cy = 76dp.
 *  - 2-pass draw order: inactive rings first at 1.0x; active ring LAST on top scaling
 *    1.0x -> 1.18x in-place with cast drop-shadow, subtle sky halo, elevated #1D2028 disc,
 *    3.5dp visual #A8C7FA ring, and bright monochrome VectorDrawable icon.
 *  - Brightness & Volume: smooth continuous circular arc (-90 deg start, Cap.ROUND).
 *  - Electrochromic Dimming: discrete segmented arcs (2..5 segments, 16 deg gap).
 *  - Status Banner Toast: compact stadium pill (0xE6141519 + 1dp 0x1FFFFFFF rim, zero neon
 *    border), left 38dp circular tonal badge (16% fill + 20dp monochrome icon), left-aligned text.
 */
public class TempleHudView extends View {

    public static final int MODE_BRIGHTNESS = 0;
    public static final int MODE_DIMMING = 1;
    public static final int MODE_VOLUME = 2;

    public static final int ACCENT_SKY = 0xFFA8C7FA;
    public static final int ACCENT_GREEN = 0xFF81C995;
    public static final int ACCENT_CORAL = 0xFFF28B82;

    private static final int CAPSULE_BG = 0xE6141519;
    private static final int CAPSULE_RIM = 0x1FFFFFFF;
    private static final int ACTIVE_DISC_BG = 0xF51D2028;
    private static final int ACTIVE_DISC_RIM = 0x47A8C7FA;

    private static final int TRACK_INACTIVE = 0x17FFFFFF;
    private static final int TRACK_ACTIVE = 0x24FFFFFF;
    private static final int PROG_INACTIVE = 0x57A8C7FA;
    private static final int PROG_ACTIVE = 0xFFA8C7FA;

    private static final int ICON_INACTIVE = 0xFF8E97A6;
    private static final int ICON_ACTIVE = 0xFFF2F4F8;
    private static final int ICON_MUTED = 0xFFB4BDCC;

    private static final int TEXT_PRIMARY = 0xFFF2F4F8;
    private static final int TEXT_SECONDARY = 0xFFB4BDCC;

    private int activeMode = MODE_BRIGHTNESS;
    private int brightnessPct = 55;
    private int volumePct = 50;
    private int dimmingIndex = 0;
    private int dimmingLevels = 5;

    private String overrideBanner = "";
    private String overrideSubtitle = "";
    private int bannerIconRes = R.drawable.ic_hud_pointer;
    private int bannerAccentColor = ACCENT_SKY;

    private final float[] activeWeight = new float[]{1f, 0f, 0f};
    private final float[] animStartWeight = new float[]{1f, 0f, 0f};
    private ValueAnimator focusAnimator;

    private boolean visibleState = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideRunnable = () -> {
        visibleState = false;
        overrideBanner = "";
        overrideSubtitle = "";
        bannerIconRes = R.drawable.ic_hud_pointer;
        bannerAccentColor = ACCENT_SKY;
        animate().alpha(0f).setDuration(240L).start();
    };

    private final float dp;
    private final Paint capsuleBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capsuleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeDiscPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringProgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subtitlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rect = new RectF();
    private final RectF ringOval = new RectF();

    private final Drawable iconBrightness;
    private final Drawable iconDimming;
    private final Drawable iconVolHigh;
    private final Drawable iconVolLow;
    private final Drawable iconVolMute;
    private Drawable cachedBannerIcon;
    private int cachedBannerIconRes = 0;

    public TempleHudView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;

        capsuleBgPaint.setStyle(Paint.Style.FILL);
        capsuleBgPaint.setColor(CAPSULE_BG);

        capsuleRimPaint.setStyle(Paint.Style.STROKE);
        capsuleRimPaint.setStrokeWidth(1f * dp);
        capsuleRimPaint.setColor(CAPSULE_RIM);

        shadowPaint.setStyle(Paint.Style.FILL);
        shadowPaint.setShader(new RadialGradient(
                0f, 4f * dp, 31f * dp,
                new int[]{0xB8000000, 0x44000000, 0x00000000},
                new float[]{0f, 0.58f, 1f},
                Shader.TileMode.CLAMP
        ));

        haloPaint.setStyle(Paint.Style.FILL);
        haloPaint.setShader(new RadialGradient(
                0f, 0f, 31f * dp,
                new int[]{0x28A8C7FA, 0x00A8C7FA},
                new float[]{0.35f, 1f},
                Shader.TileMode.CLAMP
        ));

        activeDiscPaint.setStyle(Paint.Style.FILL);
        activeDiscPaint.setColor(ACTIVE_DISC_BG);

        activeRimPaint.setStyle(Paint.Style.STROKE);
        activeRimPaint.setStrokeWidth(1f * dp);
        activeRimPaint.setColor(ACTIVE_DISC_RIM);

        ringTrackPaint.setStyle(Paint.Style.STROKE);
        ringTrackPaint.setStrokeCap(Paint.Cap.ROUND);

        ringProgPaint.setStyle(Paint.Style.STROKE);
        ringProgPaint.setStrokeCap(Paint.Cap.ROUND);

        badgeFillPaint.setStyle(Paint.Style.FILL);

        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        titlePaint.setColor(TEXT_PRIMARY);
        titlePaint.setTextAlign(Paint.Align.LEFT);
        titlePaint.setTextSize(15f * dp);
        titlePaint.setTypeface(med);

        subtitlePaint.setColor(TEXT_SECONDARY);
        subtitlePaint.setTextAlign(Paint.Align.LEFT);
        subtitlePaint.setTextSize(13f * dp);

        iconBrightness = loadMutableIcon(context, R.drawable.ic_hud_brightness);
        iconDimming = loadMutableIcon(context, R.drawable.ic_hud_dimming);
        iconVolHigh = loadMutableIcon(context, R.drawable.ic_hud_vol_high);
        iconVolLow = loadMutableIcon(context, R.drawable.ic_hud_vol_low);
        iconVolMute = loadMutableIcon(context, R.drawable.ic_hud_vol_mute);

        setAlpha(1f);
    }

    private static Drawable loadMutableIcon(Context ctx, int resId) {
        Drawable raw = ctx.getDrawable(resId);
        return (raw != null) ? raw.mutate() : null;
    }

    public boolean isHudVisible() {
        return visibleState;
    }

    public int getActiveMode() {
        return activeMode;
    }

    public void showHud(int mode, int brightPct, int dimIdx, int dimLvls, int volPct) {
        int clampedMode = Math.max(0, Math.min(2, mode));
        boolean modeChanged = (clampedMode != this.activeMode);
        boolean wasVisibleRing = visibleState && overrideBanner.isEmpty();

        this.activeMode = clampedMode;
        this.brightnessPct = Math.max(0, Math.min(100, brightPct));
        this.dimmingLevels = Math.max(2, Math.min(5, dimLvls));
        this.dimmingIndex = Math.max(0, Math.min(this.dimmingLevels - 1, dimIdx));
        this.volumePct = Math.max(0, Math.min(100, volPct));
        this.overrideBanner = "";
        this.overrideSubtitle = "";

        if (!wasVisibleRing) {
            if (focusAnimator != null) focusAnimator.cancel();
            for (int i = 0; i < 3; i++) {
                activeWeight[i] = (i == clampedMode) ? 1f : 0f;
            }
        } else if (modeChanged) {
            animateFocusTo(clampedMode);
        }

        reveal(3200L);
    }

    public void showBanner(String msg) {
        showBanner(msg, "", R.drawable.ic_hud_pointer, ACCENT_SKY, 1800L);
    }

    public void showBanner(String title, String subtitle, int iconResId, int accentColor, long durationMs) {
        this.overrideBanner = (title != null) ? title : "";
        this.overrideSubtitle = (subtitle != null) ? subtitle : "";
        this.bannerIconRes = (iconResId != 0) ? iconResId : R.drawable.ic_hud_pointer;
        this.bannerAccentColor = accentColor;
        if (cachedBannerIconRes != this.bannerIconRes) {
            cachedBannerIconRes = this.bannerIconRes;
            cachedBannerIcon = loadMutableIcon(getContext(), this.bannerIconRes);
        }
        reveal(Math.max(800L, durationMs));
    }

    private void animateFocusTo(int targetMode) {
        if (focusAnimator != null) focusAnimator.cancel();
        for (int i = 0; i < 3; i++) {
            animStartWeight[i] = activeWeight[i];
        }
        focusAnimator = ValueAnimator.ofFloat(0f, 1f);
        focusAnimator.setDuration(180L);
        focusAnimator.setInterpolator(new OvershootInterpolator(0.6f));
        focusAnimator.addUpdateListener(a -> {
            float p = (Float) a.getAnimatedValue();
            for (int i = 0; i < 3; i++) {
                float end = (i == targetMode) ? 1f : 0f;
                activeWeight[i] = animStartWeight[i] + (end - animStartWeight[i]) * p;
            }
            invalidate();
        });
        focusAnimator.start();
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
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (focusAnimator != null) focusAnimator.cancel();
        handler.removeCallbacks(hideRunnable);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (!overrideBanner.isEmpty()) {
            drawBannerToast(canvas, w, h);
        } else {
            drawCircularRingsHud(canvas, w, h);
        }
    }

    private void drawCircularRingsHud(Canvas canvas, float w, float h) {
        // Invariant outer capsule: 244dp x 82dp, r=41dp, centered at (W/2, 76dp)
        float capW = Math.min(w - 24f * dp, 244f * dp);
        float capH = 82f * dp;
        float cy = Math.min(76f * dp, Math.max(capH * 0.5f + 8f * dp, h - capH * 0.5f - 8f * dp));
        float cxMid = w * 0.5f;

        rect.set(cxMid - capW * 0.5f, cy - capH * 0.5f, cxMid + capW * 0.5f, cy + capH * 0.5f);
        float capRad = capH * 0.5f;
        canvas.drawRoundRect(rect, capRad, capRad, capsuleBgPaint);
        canvas.drawRoundRect(rect, capRad, capRad, capsuleRimPaint);

        // 3 fixed absolute ring centers (pitch = 76dp) — NEVER move on mode switch!
        float pitch = Math.min(76f * dp, (capW - 64f * dp) * 0.5f);
        float[] centers = new float[]{ cxMid - pitch, cxMid, cxMid + pitch };

        // Strict 2-pass draw order: inactive slots first, active slot LAST on top (+Z pop)
        for (int i = 0; i < 3; i++) {
            if (i != activeMode) {
                drawRingSlot(canvas, i, centers[i], cy, activeWeight[i]);
            }
        }
        drawRingSlot(canvas, activeMode, centers[activeMode], cy, activeWeight[activeMode]);
    }

    private void drawRingSlot(Canvas canvas, int slot, float cx, float cy, float weight) {
        float tClamped = Math.max(0f, Math.min(1f, weight));
        float scale = 1.0f + 0.18f * Math.max(0f, weight);

        canvas.save();
        if (scale != 1.0f) {
            canvas.scale(scale, scale, cx, cy);
        }

        // Cast drop-shadow + subtle sky ambient halo + elevated disc as focus approaches 1.0
        if (tClamped > 0.01f) {
            canvas.save();
            canvas.translate(cx, cy);
            shadowPaint.setAlpha(Math.round(255f * tClamped));
            canvas.drawCircle(0f, 4f * dp, 31f * dp, shadowPaint);
            haloPaint.setAlpha(Math.round(255f * tClamped));
            canvas.drawCircle(0f, 0f, 31f * dp, haloPaint);
            canvas.restore();

            float rDisc = 25f * dp;
            activeDiscPaint.setColor(withScaledAlpha(ACTIVE_DISC_BG, tClamped));
            canvas.drawCircle(cx, cy, rDisc, activeDiscPaint);

            activeRimPaint.setColor(withScaledAlpha(ACTIVE_DISC_RIM, tClamped));
            canvas.drawCircle(cx, cy, rDisc - 0.5f * dp, activeRimPaint);
        }

        // Ring geometry: R_ring = 21.8dp, stroke 2.0dp -> 2.97dp pre-scale (= 3.5dp visual at 1.18x)
        float rRing = 21.8f * dp;
        float strokePx = (2.0f + 0.97f * tClamped) * dp;
        ringTrackPaint.setStrokeWidth(strokePx);
        ringTrackPaint.setColor(lerpColor(TRACK_INACTIVE, TRACK_ACTIVE, tClamped));

        ringProgPaint.setStrokeWidth(strokePx);
        boolean isVolMuted = (slot == MODE_VOLUME && volumePct <= 0);
        int activeProgCol = isVolMuted ? TRACK_ACTIVE : PROG_ACTIVE;
        ringProgPaint.setColor(lerpColor(PROG_INACTIVE, activeProgCol, tClamped));

        ringOval.set(cx - rRing, cy - rRing, cx + rRing, cy + rRing);

        if (slot == MODE_DIMMING) {
            int n = Math.max(2, Math.min(5, dimmingLevels));
            float gapDeg = 16f;
            float pitchDeg = 360f / n;
            float sweepDeg = pitchDeg - gapDeg;
            for (int k = 0; k < n; k++) {
                float startDeg = -90f + k * pitchDeg + gapDeg * 0.5f;
                Paint p = (k <= dimmingIndex) ? ringProgPaint : ringTrackPaint;
                canvas.drawArc(ringOval, startDeg, sweepDeg, false, p);
            }
        } else {
            int pct = (slot == MODE_BRIGHTNESS) ? brightnessPct : volumePct;
            canvas.drawCircle(cx, cy, rRing, ringTrackPaint);
            if (pct > 0) {
                float sweep = 360f * (pct / 100f);
                canvas.drawArc(ringOval, -90f, sweep, false, ringProgPaint);
            }
        }

        // Center 20dp monochrome VectorDrawable (23.6dp visual at 1.18x)
        Drawable icon = iconForSlot(slot);
        if (icon != null) {
            int targetTint = isVolMuted ? ICON_MUTED : ICON_ACTIVE;
            int tint = lerpColor(ICON_INACTIVE, targetTint, tClamped);
            icon.setTint(tint);
            int half = Math.round(10f * dp);
            int icx = Math.round(cx);
            int icy = Math.round(cy);
            icon.setBounds(icx - half, icy - half, icx + half, icy + half);
            icon.draw(canvas);
        }

        canvas.restore();
    }

    private Drawable iconForSlot(int slot) {
        if (slot == MODE_BRIGHTNESS) return iconBrightness;
        if (slot == MODE_DIMMING) return iconDimming;
        if (volumePct <= 0) return iconVolMute;
        if (volumePct <= 45) return iconVolLow;
        return iconVolHigh;
    }

    private void drawBannerToast(Canvas canvas, float w, float h) {
        boolean hasSub = !overrideSubtitle.isEmpty();
        float titleW = titlePaint.measureText(overrideBanner);
        float subW = hasSub ? subtitlePaint.measureText(overrideSubtitle) : 0f;
        float textW = Math.max(titleW, subW);

        float maxBoxW = Math.min(w - 24f * dp, 448f * dp);
        float minBoxW = Math.min(maxBoxW, 280f * dp);
        float boxW = Math.max(minBoxW, Math.min(maxBoxW, textW + 92f * dp));
        float boxH = (hasSub ? 68f : 56f) * dp;
        float left = (w - boxW) * 0.5f;
        float top = Math.min(40f * dp, Math.max(8f * dp, h - boxH - 8f * dp));
        rect.set(left, top, left + boxW, top + boxH);
        float rad = boxH * 0.5f;

        // Calm Android XR dark-glass stadium pill — ZERO neon border, ZERO left stripe
        canvas.drawRoundRect(rect, rad, rad, capsuleBgPaint);
        canvas.drawRoundRect(rect, rad, rad, capsuleRimPaint);

        // Left 38dp circular tonal badge (16% semantic fill + 20dp monochrome icon)
        float badgeR = 19f * dp;
        float badgeCx = rect.left + 15f * dp + badgeR;
        float badgeCy = rect.centerY();
        badgeFillPaint.setColor((0x29 << 24) | (bannerAccentColor & 0x00FFFFFF));
        canvas.drawCircle(badgeCx, badgeCy, badgeR, badgeFillPaint);

        if (cachedBannerIcon == null) {
            cachedBannerIcon = loadMutableIcon(getContext(), bannerIconRes);
            cachedBannerIconRes = bannerIconRes;
        }
        if (cachedBannerIcon != null) {
            cachedBannerIcon.setTint(bannerAccentColor);
            int half = Math.round(10f * dp);
            int icx = Math.round(badgeCx);
            int icy = Math.round(badgeCy);
            cachedBannerIcon.setBounds(icx - half, icy - half, icx + half, icy + half);
            cachedBannerIcon.draw(canvas);
        }

        // Left-aligned text column (badgeRight + 14dp), safely ellipsized inside pill
        float textX = badgeCx + badgeR + 14f * dp;
        float availW = Math.max(40f * dp, rect.right - 20f * dp - textX);
        String drawTitle = TextUtils.ellipsize(overrideBanner, titlePaint, availW, TextUtils.TruncateAt.END).toString();
        Paint.FontMetrics tfm = titlePaint.getFontMetrics();
        if (hasSub) {
            String drawSub = TextUtils.ellipsize(overrideSubtitle, subtitlePaint, availW, TextUtils.TruncateAt.END).toString();
            Paint.FontMetrics sfm = subtitlePaint.getFontMetrics();
            float titleY = rect.centerY() - 3f * dp - tfm.descent * 0.5f;
            float subY = rect.centerY() + 14f * dp - sfm.descent * 0.2f;
            canvas.drawText(drawTitle, textX, titleY, titlePaint);
            canvas.drawText(drawSub, textX, subY, subtitlePaint);
        } else {
            float titleY = rect.centerY() - (tfm.ascent + tfm.descent) * 0.5f;
            canvas.drawText(drawTitle, textX, titleY, titlePaint);
        }
    }

    private static int withScaledAlpha(int argb, float factor) {
        int baseA = (argb >>> 24) & 0xFF;
        int a = Math.max(0, Math.min(255, Math.round(baseA * factor)));
        return (a << 24) | (argb & 0x00FFFFFF);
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
