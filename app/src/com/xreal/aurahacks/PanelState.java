package com.xreal.aurahacks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Snapshot of SpaceFlinger v2.0 adaptive curvature, supersampling, and per-window override state
 * synchronized with native root daemon aura_inputd.
 */
public final class PanelState {

    public static final float ASPECT_ULTRAWIDE = 1.85f;
    public static final float ASPECT_16_10 = 1.50f;
    public static final float ASPECT_ALL = 0.0f;

    public static final class TaskEntry {
        public final int taskId;
        public final boolean focused;
        public final boolean visible;
        public final int width;
        public final int height;
        public final int overrideVal; // -1 = Auto (global), 0 = Force Flat, 1..150 = Custom %
        public final String pkg;

        public TaskEntry(int taskId, boolean focused, boolean visible,
                         int width, int height, int overrideVal, String pkg) {
            this.taskId = taskId;
            this.focused = focused;
            this.visible = visible;
            this.width = width;
            this.height = height;
            this.overrideVal = overrideVal;
            this.pkg = pkg;
        }

        public float aspectRatio() {
            return (height > 0) ? ((float) width / (float) height) : 0f;
        }

        public String resolutionLabel() {
            if (width <= 0 || height <= 0) return "Task #" + taskId;
            return String.format(Locale.US, "Task #%d · %d×%d (%.2f:1)",
                    taskId, width, height, aspectRatio());
        }
    }

    public int version = 1;
    public int strengthPct = 85;
    public float minAspect = ASPECT_16_10;
    public float supersample = 2.0f;
    public final Map<String, Integer> savedRules = new LinkedHashMap<>();
    public final List<TaskEntry> tasks = new ArrayList<>();

    public PanelState copy() {
        PanelState c = new PanelState();
        c.version = this.version;
        c.strengthPct = this.strengthPct;
        c.minAspect = this.minAspect;
        c.supersample = this.supersample;
        c.savedRules.putAll(this.savedRules);
        c.tasks.addAll(this.tasks);
        return c;
    }

    public static String describeStrength(int pct) {
        if (pct <= 0) return "0% · 纯平面";
        if (pct < 65) return pct + "% · 柔和曲面";
        if (pct <= 105) return pct + "% · 眼心等距 (R≈D)";
        return pct + "% · 强包裹沉浸";
    }

    public static int aspectBucket(float minAsp) {
        if (minAsp <= 0.1f) return 2;   // All windows
        if (minAsp <= 1.65f) return 1;  // 16:10+
        return 0;                       // Ultrawide only
    }

    public static String describeAspect(float minAsp) {
        int b = aspectBucket(minAsp);
        if (b == 2) return "全部窗口";
        if (b == 1) return "含 16:10";
        return "仅超宽";
    }

    public String tileSubtitle() {
        String curve = (strengthPct <= 0) ? "平面" : (strengthPct + "%");
        String ss = String.format(Locale.US, "%.1f×", supersample);
        int ov = savedRules.size();
        if (ov > 0) {
            return curve + " · " + ss + " · " + ov + "覆盖";
        }
        return curve + " · " + ss;
    }

    public static String buildPanelSetCmd(int strengthPct, float minAspect, float supersample) {
        int s = Math.max(0, Math.min(150, strengthPct));
        float a = Math.max(0.0f, Math.min(5.0f, minAspect));
        float ss = Math.max(1.0f, Math.min(3.0f, supersample));
        return String.format(Locale.US, "PANEL_SET %d %.2f %.2f", s, a, ss);
    }

    public static String buildPanelOvCmd(String key, int overrideVal) {
        if (overrideVal < 0) {
            return "PANEL_OV " + key + " auto";
        }
        int v = Math.max(0, Math.min(150, overrideVal));
        return "PANEL_OV " + key + " " + v;
    }

    /** Stateful line parser for PANEL_BEGIN / PANEL_RULE / PANEL_TASK / PANEL_END frames. */
    public static final class StreamBuilder {
        private PanelState building;

        public PanelState feedLine(String line) {
            if (line == null) return null;
            if (line.startsWith("PANEL_BEGIN ")) {
                String[] p = line.split(" ");
                building = new PanelState();
                if (p.length >= 5) {
                    try {
                        building.version = Integer.parseInt(p[1]);
                        building.strengthPct = Math.max(0, Math.min(150, Math.round(Float.parseFloat(p[2]))));
                        building.minAspect = Float.parseFloat(p[3]);
                        building.supersample = Float.parseFloat(p[4]);
                    } catch (Throwable ignored) {}
                }
                return null;
            }
            if (building == null) return null;

            if (line.startsWith("PANEL_RULE ")) {
                String[] p = line.split(" ");
                if (p.length >= 3) {
                    try {
                        building.savedRules.put(p[1], Integer.parseInt(p[2]));
                    } catch (Throwable ignored) {}
                }
                return null;
            }
            if (line.startsWith("PANEL_TASK ")) {
                String[] p = line.split(" ");
                if (p.length >= 8) {
                    try {
                        int tid = Integer.parseInt(p[1]);
                        boolean foc = !"0".equals(p[2]);
                        boolean vis = !"0".equals(p[3]);
                        int w = Integer.parseInt(p[4]);
                        int h = Integer.parseInt(p[5]);
                        int ov = Integer.parseInt(p[6]);
                        String pkg = p[7];
                        building.tasks.add(new TaskEntry(tid, foc, vis, w, h, ov, pkg));
                    } catch (Throwable ignored) {}
                }
                return null;
            }
            if (line.startsWith("PANEL_END")) {
                PanelState done = building;
                building = null;
                return done;
            }
            return null;
        }
    }
}
