package com.xreal.aurahacks;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;

import java.util.HashMap;
import java.util.Map;

/**
 * Material 3 Expressive for Android XR — Dark Spatial Glass Design Tokens & Drawable Helpers.
 * Matches docs/design/DESIGN_SYSTEM.md (v1.3) 1:1.
 */
public final class XrTheme {

    // 5-Step Dark Spatial Slate Tonal Ramp (No pure black #000000, no harsh #FFFFFF ink)
    public static final int SURFACE = 0xFF111318;
    public static final int SURFACE_LOW = 0xFF16181E;
    public static final int SURFACE_CONTAINER = 0xFF1B1D22;
    public static final int SURFACE_HIGH = 0xFF262930;
    public static final int SURFACE_HIGHEST = 0xFF31353E;
    public static final int SURFACE_SPECIMEN = 0xFF101217;
    public static final int SURFACE_DRAWER = 0xFF14161B;
    public static final int SURFACE_RIM = 0x1AFFFFFF;     // 10% white specular rim
    public static final int CARD_RIM = 0x0EFFFFFF;        // 5.5% white card edge

    // Single Disciplined Primary Tonal Accent — Google Android XR Blue
    public static final int PRIMARY = 0xFFA8C7FA;
    public static final int PRIMARY_HOVER = 0xFFBCD4FB;
    public static final int ON_PRIMARY = 0xFF062E6F;
    public static final int PRIMARY_CONTAINER = 0xFF004A77;
    public static final int PRIMARY_CONTAINER_HOVER = 0xFF0A5685;
    public static final int ON_PRIMARY_CONTAINER = 0xFFD3E3FD;

    // Anti-Halation Typography & Outlines
    public static final int ON_SURFACE = 0xFFE3E3E8;
    public static final int ON_SURFACE_VARIANT = 0xFF9EA3AE;
    public static final int ON_SURFACE_MUTED = 0xFF757A86;
    public static final int OUTLINE = 0xFF4A505C;
    public static final int OUTLINE_SWITCH_OFF = 0xFF8E9199;
    public static final int OUTLINE_VARIANT = 0x13FFFFFF; // 7.5% white inset hairline

    // Semantic Tonal States (Muted — Zero Neon)
    public static final int OK_BG = 0xFF172B21;
    public static final int OK_FG = 0xFF8FD5A6;
    public static final int OK_DOT = 0xFF6DD58C;

    public static final int WARN_BG = 0xFF322613;
    public static final int WARN_FG = 0xFFF5C77E;
    public static final int WARN_DESC = 0xFFE7D4B5;
    public static final int WARN_DOT = 0xFFF0B454;
    public static final int WARN_BORDER = 0x38F5C77E;
    public static final int WARN_BTN_BG = 0xFF4C391C;
    public static final int WARN_BTN_FG = 0xFFFCE3B7;

    public static final int ERR_BG = 0xFF381C1E;
    public static final int ERR_FG = 0xFFF2B8B5;
    public static final int ERR_DOT = 0xFFE88B86;

    public static final int NEUTRAL_BG = 0xFF232730;
    public static final int NEUTRAL_FG = 0xFFB5BAC6;
    public static final int NEUTRAL_DOT = 0xFF8E94A2;

    // Spatial Interaction State Layers (Gaze + 3DoF Laser + Hand Pinch)
    public static final int HOVER_LAYER = 0x14FFFFFF;     // +8% white hover
    public static final int FOCUS_LAYER = 0x1AFFFFFF;     // +10% white focus
    public static final int RIPPLE_COLOR = 0x26A8C7FA;    // 15% primary ripple
    public static final int GAZE_HALO = 0x4DA8C7FA;       // 30% primary subtle halo

    // Radii (dp)
    public static final int R_PANEL = 32;
    public static final int R_DIALOG = 28;
    public static final int R_CARD = 24;
    public static final int R_SUBCARD = 16;
    public static final int R_APP_ICON = 10;
    public static final int R_PILL = 999;

    private static final Map<String, Drawable> appIconCache = new HashMap<>();

    private XrTheme() {}

    public static int dp(Context ctx, float dpVal) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dpVal, ctx.getResources().getDisplayMetrics()));
    }

    public static float dpf(Context ctx, float dpVal) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dpVal, ctx.getResources().getDisplayMetrics());
    }

    public static GradientDrawable roundedBg(Context ctx, int fillColor, int strokeColor,
                                             int radiusDp, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dpf(ctx, radiusDp));
        if (strokeDp > 0f && strokeColor != 0) {
            d.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return d;
    }

    /**
     * Interactive spatial drawable with +8% white hover state, focus ring, and M3 ripple.
     */
    public static Drawable interactiveBg(Context ctx, int normalFill, int hoverFill,
                                         int strokeColor, int hoverStrokeColor,
                                         int radiusDp, float strokeDp) {
        GradientDrawable normal = roundedBg(ctx, normalFill, strokeColor, radiusDp, strokeDp);
        GradientDrawable hovered = roundedBg(ctx, hoverFill,
                hoverStrokeColor != 0 ? hoverStrokeColor : strokeColor,
                radiusDp, hoverStrokeColor != 0 ? Math.max(strokeDp, 1.5f) : strokeDp);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{ android.R.attr.state_hovered }, hovered);
        states.addState(new int[]{ android.R.attr.state_focused }, hovered);
        states.addState(new int[]{}, normal);

        GradientDrawable mask = roundedBg(ctx, 0xFFFFFFFF, 0, radiusDp, 0f);
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE_COLOR), states, mask);
    }

    /**
     * Interactive row surface (transparent at rest, +8% white on gaze/laser hover + ripple).
     */
    public static Drawable rowInteractiveBg(Context ctx) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0x00000000);
        GradientDrawable hovered = new GradientDrawable();
        hovered.setColor(HOVER_LAYER);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{ android.R.attr.state_hovered }, hovered);
        states.addState(new int[]{ android.R.attr.state_focused }, hovered);
        states.addState(new int[]{}, normal);

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE_COLOR), states, mask);
    }

    public static Drawable tintedIcon(Context ctx, int resId, int tintColor, int sizeDp) {
        Drawable raw = ctx.getDrawable(resId);
        if (raw == null) return null;
        Drawable d = raw.mutate();
        d.setTint(tintColor);
        int px = dp(ctx, sizeDp);
        d.setBounds(0, 0, px, px);
        return d;
    }

    /**
     * Loads and caches a full-color 40dp x 40dp rounded-squircle (10dp clip) native Android
     * App Icon via PackageManager.getApplicationIcon(pkg), with a calm vector fallback.
     */
    public static Drawable loadAppIcon(Context ctx, String pkg) {
        String key = (pkg == null) ? "" : pkg;
        Drawable cached = appIconCache.get(key);
        if (cached != null) return cached;

        int sizePx = dp(ctx, 40);
        float radiusPx = dpf(ctx, R_APP_ICON);
        Drawable source = null;
        if (!key.isEmpty() && !key.startsWith("task:")) {
            try {
                PackageManager pm = ctx.getPackageManager();
                source = pm.getApplicationIcon(key);
            } catch (Throwable ignored) {}
        }

        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Path clip = new Path();
        clip.addRoundRect(new RectF(0, 0, sizePx, sizePx), radiusPx, radiusPx, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        if (source != null) {
            source.setBounds(0, 0, sizePx, sizePx);
            source.draw(canvas);
        } else {
            // Calm fallback badge (no emoji)
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(key.toLowerCase(java.util.Locale.US).contains("wiredmirror")
                    ? 0xFF213C70 : SURFACE_HIGH);
            canvas.drawRect(0, 0, sizePx, sizePx, bg);
            Drawable fallback = tintedIcon(ctx,
                    key.toLowerCase(java.util.Locale.US).contains("wiredmirror")
                            ? R.drawable.ic_xr_monitor : R.drawable.ic_xr_layers,
                    PRIMARY, 22);
            if (fallback != null) {
                int pad = (sizePx - dp(ctx, 22)) / 2;
                fallback.setBounds(pad, pad, sizePx - pad, sizePx - pad);
                fallback.draw(canvas);
            }
        }
        canvas.restore();

        // Subtle 1dp 10% white inner rim
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, dpf(ctx, 1f)));
        rim.setColor(SURFACE_RIM);
        float half = rim.getStrokeWidth() * 0.5f;
        canvas.drawRoundRect(new RectF(half, half, sizePx - half, sizePx - half),
                radiusPx, radiusPx, rim);

        Drawable result = new BitmapDrawable(ctx.getResources(), bmp);
        result.setBounds(0, 0, sizePx, sizePx);
        appIconCache.put(key, result);
        return result;
    }

    /** Utility to blend a subtle +8% hover wash over an existing color. */
    public static int blendHover(int baseColor) {
        int r = (baseColor >> 16) & 0xFF;
        int g = (baseColor >> 8) & 0xFF;
        int b = baseColor & 0xFF;
        int a = (baseColor >>> 24) & 0xFF;
        r = Math.min(255, r + (int) ((255 - r) * 0.09f));
        g = Math.min(255, g + (int) ((255 - g) * 0.09f));
        b = Math.min(255, b + (int) ((255 - b) * 0.09f));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static LayerDrawable cardWithRim(Context ctx, int fillColor, int radiusDp) {
        GradientDrawable fill = roundedBg(ctx, fillColor, CARD_RIM, radiusDp, 1f);
        return new LayerDrawable(new Drawable[]{ fill });
    }
}
