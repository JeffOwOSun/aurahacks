package com.xreal.aurahacks;

import java.util.Locale;

/**
 * Pure-Java human-friendly label, aspect ratio, and sharpness copy mapper for
 * AuraHacks Android XR Native UI (v1.3, Rule #11: Zero Internal System IDs in Primary UI).
 *
 * Zero android.* dependencies so UiLabelsTest compiles and runs directly on standard JVM.
 */
public final class UiLabels {

    private UiLabels() {}

    /**
     * Maps a package name + optional PackageManager label to a clean consumer app name.
     * Never exposes raw dotted package names, WiredMirrorGen3, or "Task #N".
     */
    public static String friendlyAppName(String pkg, String pmLabel) {
        String p = (pkg == null) ? "" : pkg.trim();
        String lower = p.toLowerCase(Locale.US);
        if (lower.contains("wiredmirror")) {
            return "Mac 有线投屏";
        }
        if ("com.android.chrome".equals(lower) || lower.endsWith(".chrome")) {
            return "Chrome";
        }
        if (lower.contains("youtube")) {
            return "YouTube XR";
        }
        if ("com.xreal.aurahacks".equals(lower)) {
            return "AuraHacks";
        }
        if (pmLabel != null) {
            String trimmed = pmLabel.trim();
            if (!trimmed.isEmpty() && !trimmed.equals(p) && !looksLikeRawPackage(trimmed)
                    && !trimmed.startsWith("Task #")) {
                return trimmed;
            }
        }
        if (p.isEmpty() || p.startsWith("task:")) {
            return "空间窗口";
        }
        int dot = p.lastIndexOf('.');
        String seg = (dot >= 0 && dot + 1 < p.length()) ? p.substring(dot + 1) : p;
        if (seg.isEmpty()) return "空间窗口";
        return Character.toUpperCase(seg.charAt(0)) + seg.substring(1);
    }

    private static boolean looksLikeRawPackage(String s) {
        int dots = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.') dots++;
            else if (c == ' ') return false;
        }
        return dots >= 2;
    }

    /** Clean aspect category tag for window subtitles (e.g. "超宽屏", "16:10", "16:9"). */
    public static String aspectCategoryLabel(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        float r = (float) width / (float) height;
        if (r >= 3.1f) return "32:9 双屏";
        if (r >= 2.05f) return "超宽屏";
        if (r >= 1.72f && r <= 1.84f) return "16:9";
        if (r >= 1.52f && r <= 1.68f) return "16:10";
        if (r >= 1.25f && r <= 1.42f) return "4:3";
        if (r < 0.90f) return "竖屏";
        return String.format(Locale.US, "%.1f:1", r);
    }

    /** Short parenthetical aspect tag for wired host display status (e.g. "21:9", "16:10", "16:9"). */
    public static String wiredAspectShort(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        float r = (float) width / (float) height;
        if (r >= 3.1f) return "32:9";
        if (r >= 2.2f) return "21:9";
        if (r >= 1.72f && r <= 1.84f) return "16:9";
        if (r >= 1.52f && r <= 1.68f) return "16:10";
        return String.format(Locale.US, "%.1f:1", r);
    }

    /**
     * Rule #11 compliant window subtitle: e.g. "3440 × 1440 · 超宽屏" (NEVER includes "Task #").
     */
    public static String windowResolutionSubtitle(int width, int height, boolean visible) {
        if (width <= 0 || height <= 0) {
            return visible ? "活动窗口" : "后台窗口";
        }
        String asp = aspectCategoryLabel(width, height);
        String base = width + " × " + height + (asp.isEmpty() ? "" : (" · " + asp));
        return visible ? base : (base + " · 后台");
    }

    /** Clean consumer curvature label (omits technical "(R≈D)" formula). */
    public static String friendlyStrengthLabel(int pct) {
        if (pct <= 0) return "0% · 纯平面";
        if (pct < 65) return pct + "% · 柔和曲面";
        if (pct <= 105) return pct + "% · 眼心等距";
        return pct + "% · 强包裹沉浸";
    }

    public static String friendlyHzLabel(String mode) {
        if (mode == null || mode.isEmpty() || "auto".equalsIgnoreCase(mode)) return "自动";
        if (mode.endsWith("Hz")) return mode;
        return mode + " Hz";
    }

    public static int hzModeIndex(String mode) {
        if ("60".equals(mode)) return 1;
        if ("72".equals(mode)) return 2;
        if ("90".equals(mode)) return 3;
        return 0; // auto
    }

    public static String hzModeFromIndex(int idx) {
        if (idx == 1) return "60";
        if (idx == 2) return "72";
        if (idx == 3) return "90";
        return "auto";
    }

    public static String wiredSignalTitle(boolean connected, int w, int h, int fps) {
        if (!connected) return "未连接电脑";
        if (w > 0 && h > 0) {
            String asp = wiredAspectShort(w, h);
            StringBuilder sb = new StringBuilder();
            sb.append("当前已连接电脑 · ").append(w).append(" × ").append(h);
            if (fps > 0) sb.append(" @ ").append(fps).append(" Hz");
            if (!asp.isEmpty()) sb.append(" (").append(asp).append(")");
            return sb.toString();
        }
        return "当前已连接电脑";
    }

    public static String wiredSignalSubtitle(boolean connected, boolean enhancedEdid) {
        if (!connected) {
            return "使用支持视频传输的 USB-C 线连接 Mac 或 Windows 后自动识别";
        }
        return enhancedEdid
                ? "USB-C 视频输入稳定，支持高刷超宽屏显示"
                : "USB-C 视频输入稳定，当前使用原生 1080p 规格";
    }

    /** Maps supersampling float to 0..3 bucket (1.0x / 1.5x / 2.0x / 3.0x). */
    public static int sharpnessBucket(float ss) {
        if (ss < 1.25f) return 0;
        if (ss < 1.75f) return 1;
        if (ss < 2.50f) return 2;
        return 3;
    }

    public static float sharpnessFromBucket(int bucket) {
        if (bucket == 0) return 1.0f;
        if (bucket == 1) return 1.5f;
        if (bucket == 2) return 2.0f;
        return 3.0f;
    }

    public static String sharpnessVisualImpact(float ss) {
        int b = sharpnessBucket(ss);
        if (b == 0) return "标准像素渲染，观影清晰，凑近阅读桌面小字略柔和";
        if (b == 1) return "网页与文档文字边缘更平整，清晰度均衡提升";
        if (b == 2) return "放大或凑近观看桌面与文档小字锐利无锯齿";
        return "接近 4K 级极限锐度，适合密集代码与精细排版";
    }

    public static String sharpnessPowerImpact(float ss) {
        int b = sharpnessBucket(ss);
        if (b == 0) return "最低功耗与发热 · 续航优先 · 90Hz 全程轻松";
        if (b == 1) return "功耗几乎无感 · 90Hz 稳定流畅 · 日常均衡";
        if (b == 2) return "功耗小幅增加 · 90Hz 稳定流畅 · 办公推荐";
        return "渲染负载与发热略高 · 建议搭配硬件旁路充电";
    }

    public static String friendlyModuleChipLabel(String status) {
        if (status == null) return "未检测";
        String s = status.trim().toLowerCase(Locale.US);
        if ("ok".equals(s) || "cached".equals(s)) return "正常";
        if ("partial".equals(s)) return "部分降级";
        if ("disabled".equals(s)) return "已停用";
        if ("skipped".equals(s)) return "已回退";
        if ("failed".equals(s) || "error".equals(s)) return "异常已回退";
        return "未检测";
    }

    public static String formatBytes(long bytes) {
        if (bytes <= 0L) return "未知大小";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
