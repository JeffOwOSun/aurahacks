package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Intuitive live text-clarity preview card for Page 4 ("窗口文字锐度", v1.3):
 * Left: miniature zoomed-in text specimen visibly transitioning softness vs crispness
 *       across 1.0x / 1.5x / 2.0x / 3.0x.
 * Right: 2 scannable honest impact lines ("画面变化" & "功耗与帧率").
 */
public final class SharpnessPreviewView extends LinearLayout {

    private final TextView sampleBigTv;
    private final TextView sampleSmallTv;
    private final TextView visualImpactTv;
    private final TextView powerImpactTv;

    public SharpnessPreviewView(Context ctx) {
        super(ctx);
        setOrientation(HORIZONTAL);
        setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        setPadding(XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 14), XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 14));

        // Left: Specimen tile
        LinearLayout specimenBox = new LinearLayout(ctx);
        specimenBox.setOrientation(VERTICAL);
        specimenBox.setGravity(Gravity.CENTER_VERTICAL);
        specimenBox.setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_SPECIMEN, 0x0FFFFFFF, 12, 1f));
        specimenBox.setPadding(XrTheme.dp(ctx, 14), XrTheme.dp(ctx, 12), XrTheme.dp(ctx, 14), XrTheme.dp(ctx, 12));

        TextView tagTv = new TextView(ctx);
        tagTv.setText(ctx.getString(R.string.sharpness_preview_tag));
        tagTv.setTextColor(XrTheme.ON_SURFACE_MUTED);
        tagTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        specimenBox.addView(tagTv);

        sampleBigTv = new TextView(ctx);
        sampleBigTv.setText(ctx.getString(R.string.sharpness_preview_sample));
        sampleBigTv.setTextColor(XrTheme.ON_SURFACE);
        sampleBigTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        sampleBigTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sampleBigTv.setPadding(0, XrTheme.dp(ctx, 4), 0, 0);
        // Software layer ensures BlurMaskFilter renders cleanly on every GPU
        sampleBigTv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        specimenBox.addView(sampleBigTv);

        sampleSmallTv = new TextView(ctx);
        sampleSmallTv.setText("14:30 · 2560×1600");
        sampleSmallTv.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        sampleSmallTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        sampleSmallTv.setPadding(0, XrTheme.dp(ctx, 2), 0, 0);
        sampleSmallTv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        specimenBox.addView(sampleSmallTv);

        LayoutParams slp = new LayoutParams(XrTheme.dp(ctx, 196), ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = XrTheme.dp(ctx, 16);
        addView(specimenBox, slp);

        // Right: Honest 2-line impact summary
        LinearLayout impacts = new LinearLayout(ctx);
        impacts.setOrientation(VERTICAL);
        impacts.setGravity(Gravity.CENTER_VERTICAL);

        TextView lbl1 = new TextView(ctx);
        lbl1.setText(ctx.getString(R.string.sharpness_lbl_visual));
        lbl1.setTextColor(XrTheme.ON_SURFACE_MUTED);
        lbl1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        impacts.addView(lbl1);

        visualImpactTv = new TextView(ctx);
        visualImpactTv.setTextColor(XrTheme.ON_SURFACE);
        visualImpactTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        visualImpactTv.setPadding(0, XrTheme.dp(ctx, 2), 0, XrTheme.dp(ctx, 10));
        impacts.addView(visualImpactTv);

        TextView lbl2 = new TextView(ctx);
        lbl2.setText(ctx.getString(R.string.sharpness_lbl_power));
        lbl2.setTextColor(XrTheme.ON_SURFACE_MUTED);
        lbl2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl2.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        impacts.addView(lbl2);

        powerImpactTv = new TextView(ctx);
        powerImpactTv.setTextColor(XrTheme.ON_SURFACE);
        powerImpactTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        powerImpactTv.setPadding(0, XrTheme.dp(ctx, 2), 0, 0);
        impacts.addView(powerImpactTv);

        addView(impacts, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setSupersample(2.0f);
    }

    public void setSupersample(float ss) {
        int bucket = UiLabels.sharpnessBucket(ss);
        java.util.Locale loc = LocaleHelper.getActiveLocale(getContext());
        visualImpactTv.setText(UiLabels.sharpnessVisualImpact(ss, loc));
        powerImpactTv.setText(UiLabels.sharpnessPowerImpact(ss, loc));

        if (bucket == 0) {
            float r = Math.max(1f, XrTheme.dpf(getContext(), 1.15f));
            BlurMaskFilter blur = new BlurMaskFilter(r, BlurMaskFilter.Blur.NORMAL);
            sampleBigTv.getPaint().setMaskFilter(blur);
            sampleSmallTv.getPaint().setMaskFilter(blur);
            sampleBigTv.setAlpha(0.78f);
            sampleSmallTv.setAlpha(0.78f);
            sampleBigTv.setTextColor(XrTheme.ON_SURFACE);
        } else if (bucket == 1) {
            float r = Math.max(0.5f, XrTheme.dpf(getContext(), 0.5f));
            BlurMaskFilter blur = new BlurMaskFilter(r, BlurMaskFilter.Blur.NORMAL);
            sampleBigTv.getPaint().setMaskFilter(blur);
            sampleSmallTv.getPaint().setMaskFilter(blur);
            sampleBigTv.setAlpha(0.90f);
            sampleSmallTv.setAlpha(0.90f);
            sampleBigTv.setTextColor(XrTheme.ON_SURFACE);
        } else if (bucket == 2) {
            sampleBigTv.getPaint().setMaskFilter(null);
            sampleSmallTv.getPaint().setMaskFilter(null);
            sampleBigTv.setAlpha(1.0f);
            sampleSmallTv.setAlpha(1.0f);
            sampleBigTv.setTextColor(XrTheme.ON_SURFACE);
        } else {
            sampleBigTv.getPaint().setMaskFilter(null);
            sampleSmallTv.getPaint().setMaskFilter(null);
            sampleBigTv.setAlpha(1.0f);
            sampleSmallTv.setAlpha(1.0f);
            sampleBigTv.setTextColor(0xFFF3F6FC);
        }
        sampleBigTv.invalidate();
        sampleSmallTv.invalidate();
    }
}
