package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Explicitly NON-clickable, read-only 2-column EDID comparison table for Page 3 ("有线显示", v1.3):
 * Columns: 分辨率 / 特性 | 原生 EDID | 增强 EDID
 * Highlights the currently active EDID column with a calm tonal wash + "当前生效" pill.
 */
public final class EdidCompareTableView extends LinearLayout {

    private static final String[][] ROWS = {
            {"1920 × 1080", "16:9",          "60 Hz",   "90 / 60 Hz"},
            {"1920 × 1200", "16:10",         "—",       "90 / 60 Hz"},
            {"2560 × 1600", "16:10 · 推荐",  "—",       "60 Hz"},
            {"3440 × 1440", "21:9 超宽",     "—",       "90 / 60 Hz"},
            {"3840 × 2160", "4K · HiDPI",    "—",       "60 / 30 Hz"},
            {"3840 × 1080", "32:9 双屏",     "—",       "60 Hz"},
            {"HDCP 内容保护", "",             "支持",    "完整保留"},
    };

    private static final int ACTIVE_HDR_BG = 0x3D004A77;
    private static final int ACTIVE_CELL_BG = 0x24004A77;
    private static final int HDR_IDLE_BG = 0x06FFFFFF;

    private final LinearLayout stockHdrCell;
    private final LinearLayout enhHdrCell;
    private final TextView stockHdrLabel;
    private final TextView enhHdrLabel;
    private final TextView stockActivePill;
    private final TextView enhActivePill;
    private final TextView[] stockCells = new TextView[ROWS.length];
    private final TextView[] enhCells = new TextView[ROWS.length];

    public EdidCompareTableView(Context ctx) {
        super(ctx);
        setOrientation(VERTICAL);
        setClickable(false);
        setFocusable(false);
        setBackground(XrTheme.roundedBg(ctx, XrTheme.SURFACE_LOW, XrTheme.OUTLINE_VARIANT, XrTheme.R_SUBCARD, 1f));
        setClipToOutline(true);

        // Header Row
        LinearLayout hdrRow = new LinearLayout(ctx);
        hdrRow.setOrientation(HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView specHdr = new TextView(ctx);
        specHdr.setText("分辨率 / 特性");
        specHdr.setTextColor(XrTheme.ON_SURFACE_VARIANT);
        specHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        specHdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        specHdr.setBackgroundColor(HDR_IDLE_BG);
        specHdr.setPadding(XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 12), XrTheme.dp(ctx, 12), XrTheme.dp(ctx, 12));
        hdrRow.addView(specHdr, new LayoutParams(0, LayoutParams.MATCH_PARENT, 44f));

        stockHdrCell = makeHeaderCol(ctx, "原生 EDID");
        stockHdrLabel = (TextView) stockHdrCell.getChildAt(0);
        stockActivePill = (TextView) stockHdrCell.getChildAt(1);
        hdrRow.addView(stockHdrCell, new LayoutParams(0, LayoutParams.MATCH_PARENT, 28f));

        enhHdrCell = makeHeaderCol(ctx, "增强 EDID");
        enhHdrLabel = (TextView) enhHdrCell.getChildAt(0);
        enhActivePill = (TextView) enhHdrCell.getChildAt(1);
        hdrRow.addView(enhHdrCell, new LayoutParams(0, LayoutParams.MATCH_PARENT, 28f));

        addView(hdrRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Data Rows
        for (int i = 0; i < ROWS.length; i++) {
            View sep = new View(ctx);
            sep.setBackgroundColor(XrTheme.OUTLINE_VARIANT);
            addView(sep, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, XrTheme.dp(ctx, 1))));

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(false);
            row.setFocusable(false);

            LinearLayout specCell = new LinearLayout(ctx);
            specCell.setOrientation(HORIZONTAL);
            specCell.setGravity(Gravity.CENTER_VERTICAL);
            specCell.setPadding(XrTheme.dp(ctx, 16), XrTheme.dp(ctx, 11), XrTheme.dp(ctx, 10), XrTheme.dp(ctx, 11));

            TextView mainTv = new TextView(ctx);
            mainTv.setText(ROWS[i][0]);
            mainTv.setTextColor(XrTheme.ON_SURFACE);
            mainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            mainTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            specCell.addView(mainTv);

            if (!ROWS[i][1].isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(ROWS[i][1]);
                subTv.setTextColor(XrTheme.ON_SURFACE_MUTED);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                LayoutParams slp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                slp.leftMargin = XrTheme.dp(ctx, 8);
                specCell.addView(subTv, slp);
            }
            row.addView(specCell, new LayoutParams(0, LayoutParams.MATCH_PARENT, 44f));

            TextView stockTv = makeValueCell(ctx, ROWS[i][2]);
            stockCells[i] = stockTv;
            row.addView(stockTv, new LayoutParams(0, LayoutParams.MATCH_PARENT, 28f));

            TextView enhTv = makeValueCell(ctx, ROWS[i][3]);
            enhCells[i] = enhTv;
            row.addView(enhTv, new LayoutParams(0, LayoutParams.MATCH_PARENT, 28f));

            addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }

        setActiveEnhanced(true);
    }

    private LinearLayout makeHeaderCol(Context ctx, String title) {
        LinearLayout cell = new LinearLayout(ctx);
        cell.setOrientation(HORIZONTAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(XrTheme.dp(ctx, 8), XrTheme.dp(ctx, 12), XrTheme.dp(ctx, 8), XrTheme.dp(ctx, 12));

        TextView label = new TextView(ctx);
        label.setText(title);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        cell.addView(label);

        TextView pill = new TextView(ctx);
        pill.setText("当前生效");
        pill.setTextColor(XrTheme.ON_PRIMARY_CONTAINER);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pill.setPadding(XrTheme.dp(ctx, 7), XrTheme.dp(ctx, 2), XrTheme.dp(ctx, 7), XrTheme.dp(ctx, 2));
        pill.setBackground(XrTheme.roundedBg(ctx, XrTheme.PRIMARY_CONTAINER, 0, XrTheme.R_PILL, 0f));
        LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = XrTheme.dp(ctx, 6);
        cell.addView(pill, plp);

        return cell;
    }

    private TextView makeValueCell(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setPadding(XrTheme.dp(ctx, 8), XrTheme.dp(ctx, 11), XrTheme.dp(ctx, 8), XrTheme.dp(ctx, 11));
        return tv;
    }

    public void setActiveEnhanced(boolean enhanced) {
        stockHdrCell.setBackgroundColor(enhanced ? HDR_IDLE_BG : ACTIVE_HDR_BG);
        stockHdrLabel.setTextColor(enhanced ? XrTheme.ON_SURFACE_VARIANT : XrTheme.PRIMARY);
        stockActivePill.setVisibility(enhanced ? GONE : VISIBLE);

        enhHdrCell.setBackgroundColor(enhanced ? ACTIVE_HDR_BG : HDR_IDLE_BG);
        enhHdrLabel.setTextColor(enhanced ? XrTheme.PRIMARY : XrTheme.ON_SURFACE_VARIANT);
        enhActivePill.setVisibility(enhanced ? VISIBLE : GONE);

        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        for (int i = 0; i < ROWS.length; i++) {
            stockCells[i].setBackgroundColor(enhanced ? 0x00000000 : ACTIVE_CELL_BG);
            stockCells[i].setTextColor(enhanced ? XrTheme.ON_SURFACE_MUTED : XrTheme.ON_SURFACE);
            stockCells[i].setTypeface(enhanced ? Typeface.DEFAULT : med);

            enhCells[i].setBackgroundColor(enhanced ? ACTIVE_CELL_BG : 0x00000000);
            enhCells[i].setTextColor(enhanced ? XrTheme.ON_SURFACE : XrTheme.ON_SURFACE_MUTED);
            enhCells[i].setTypeface(enhanced ? med : Typeface.DEFAULT);
        }
    }
}
