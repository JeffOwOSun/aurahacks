package com.xreal.aurahacks;

import java.util.Locale;

/**
 * Pure-Java human-friendly label, aspect ratio, sharpness, and gesture copy mapper for
 * AuraHacks Android XR Native UI (v1.5, Rule #11: Zero Internal System IDs in Primary UI).
 *
 * Zero android.* dependencies so UiLabelsTest compiles and runs directly on standard JVM
 * across both English and Simplified Chinese locales.
 */
public final class UiLabels {

    private UiLabels() {}

    public static boolean isChinese(Locale locale) {
        return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
    }

    /**
     * Maps a package name + optional PackageManager label to a clean consumer app name.
     * Never exposes raw dotted package names, WiredMirrorGen3, or "Task #N".
     */
    public static String friendlyAppName(String pkg, String pmLabel) {
        return friendlyAppName(pkg, pmLabel, Locale.SIMPLIFIED_CHINESE);
    }

    public static String friendlyAppName(String pkg, String pmLabel, Locale locale) {
        boolean zh = isChinese(locale);
        String p = (pkg == null) ? "" : pkg.trim();
        String lower = p.toLowerCase(Locale.US);
        if (lower.contains("wiredmirror")) {
            return zh ? "Mac 有线投屏" : "Mac Wired Display";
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
            return zh ? "空间窗口" : "Spatial window";
        }
        int dot = p.lastIndexOf('.');
        String seg = (dot >= 0 && dot + 1 < p.length()) ? p.substring(dot + 1) : p;
        if (seg.isEmpty()) return zh ? "空间窗口" : "Spatial window";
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

    /** Clean aspect category tag for window subtitles (e.g. "超宽屏"/"Ultrawide", "16:10", "16:9"). */
    public static String aspectCategoryLabel(int width, int height) {
        return aspectCategoryLabel(width, height, Locale.SIMPLIFIED_CHINESE);
    }

    public static String aspectCategoryLabel(int width, int height, Locale locale) {
        if (width <= 0 || height <= 0) return "";
        boolean zh = isChinese(locale);
        float r = (float) width / (float) height;
        if (r >= 3.1f) return zh ? "32:9 双屏" : "32:9 Dual";
        if (r >= 2.05f) return zh ? "超宽屏" : "Ultrawide";
        if (r >= 1.72f && r <= 1.84f) return "16:9";
        if (r >= 1.52f && r <= 1.68f) return "16:10";
        if (r >= 1.25f && r <= 1.42f) return "4:3";
        if (r < 0.90f) return zh ? "竖屏" : "Portrait";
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
     * Rule #11 compliant window subtitle: e.g. "3440 × 1440 · Ultrawide" / "3440 × 1440 · 超宽屏"
     * (NEVER includes "Task #").
     */
    public static String windowResolutionSubtitle(int width, int height, boolean visible) {
        return windowResolutionSubtitle(width, height, visible, Locale.SIMPLIFIED_CHINESE);
    }

    public static String windowResolutionSubtitle(int width, int height, boolean visible, Locale locale) {
        boolean zh = isChinese(locale);
        if (width <= 0 || height <= 0) {
            if (zh) return visible ? "活动窗口" : "后台窗口";
            return visible ? "Active window" : "Background window";
        }
        String asp = aspectCategoryLabel(width, height, locale);
        String base = width + " × " + height + (asp.isEmpty() ? "" : (" · " + asp));
        if (visible) return base;
        return base + (zh ? " · 后台" : " · Background");
    }

    /** Clean consumer curvature label (omits technical "(R≈D)" formula). */
    public static String friendlyStrengthLabel(int pct) {
        return friendlyStrengthLabel(pct, Locale.SIMPLIFIED_CHINESE);
    }

    public static String friendlyStrengthLabel(int pct, Locale locale) {
        boolean zh = isChinese(locale);
        if (pct <= 0) return zh ? "0% · 纯平面" : "0% · Flat";
        if (pct < 65) return pct + (zh ? "% · 柔和曲面" : "% · Gentle curve");
        if (pct <= 105) return pct + (zh ? "% · 眼心等距" : "% · Equidistant");
        return pct + (zh ? "% · 强包裹沉浸" : "% · Deep wrap");
    }

    public static String friendlyHzLabel(String mode) {
        return friendlyHzLabel(mode, Locale.SIMPLIFIED_CHINESE);
    }

    public static String friendlyHzLabel(String mode, Locale locale) {
        if (mode == null || mode.isEmpty() || "auto".equalsIgnoreCase(mode)) {
            return isChinese(locale) ? "自动" : "Auto";
        }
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
        return wiredSignalTitle(connected, w, h, fps, Locale.SIMPLIFIED_CHINESE);
    }

    public static String wiredSignalTitle(boolean connected, int w, int h, int fps, Locale locale) {
        boolean zh = isChinese(locale);
        if (!connected) return zh ? "未连接电脑" : "No computer connected";
        if (w > 0 && h > 0) {
            String asp = wiredAspectShort(w, h);
            StringBuilder sb = new StringBuilder();
            sb.append(zh ? "当前已连接电脑 · " : "Computer connected · ").append(w).append(" × ").append(h);
            if (fps > 0) sb.append(" @ ").append(fps).append(" Hz");
            if (!asp.isEmpty()) sb.append(" (").append(asp).append(")");
            return sb.toString();
        }
        return zh ? "当前已连接电脑" : "Computer connected";
    }

    public static String wiredSignalSubtitle(boolean connected, boolean enhancedEdid) {
        return wiredSignalSubtitle(connected, enhancedEdid, Locale.SIMPLIFIED_CHINESE);
    }

    public static String wiredSignalSubtitle(boolean connected, boolean enhancedEdid, Locale locale) {
        boolean zh = isChinese(locale);
        if (!connected) {
            return zh
                    ? "使用支持视频传输的 USB-C 线连接 Mac 或 Windows 后自动识别"
                    : "Connect a Mac or Windows PC with a video-capable USB-C cable to detect automatically";
        }
        if (enhancedEdid) {
            return zh
                    ? "USB-C 视频输入稳定，支持高刷超宽屏显示"
                    : "USB-C video input active with high-refresh ultrawide & 4K modes";
        }
        return zh
                ? "USB-C 视频输入稳定，当前使用原生 1080p 规格"
                : "USB-C video input active using Standard 1080p EDID";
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
        return sharpnessVisualImpact(ss, Locale.SIMPLIFIED_CHINESE);
    }

    public static String sharpnessVisualImpact(float ss, Locale locale) {
        int b = sharpnessBucket(ss);
        if (isChinese(locale)) {
            if (b == 0) return "标准像素渲染，观影清晰，凑近阅读桌面小字略柔和";
            if (b == 1) return "网页与文档文字边缘更平整，清晰度均衡提升";
            if (b == 2) return "放大或凑近观看桌面与文档小字锐利无锯齿";
            return "接近 4K 级极限锐度，适合密集代码与精细排版";
        }
        if (b == 0) return "Standard pixel density; clear for video, slightly soft on small desktop text";
        if (b == 1) return "Cleaner edges on web pages and documents with balanced clarity";
        if (b == 2) return "Crisp, alias-free fine text when leaning in or reading desktop apps";
        return "Near-4K maximum sharpness for dense code and fine typography";
    }

    public static String sharpnessPowerImpact(float ss) {
        return sharpnessPowerImpact(ss, Locale.SIMPLIFIED_CHINESE);
    }

    public static String sharpnessPowerImpact(float ss, Locale locale) {
        int b = sharpnessBucket(ss);
        if (isChinese(locale)) {
            if (b == 0) return "最低功耗与发热 · 续航优先 · 90Hz 全程轻松";
            if (b == 1) return "功耗几乎无感 · 90Hz 稳定流畅 · 日常均衡";
            if (b == 2) return "功耗小幅增加 · 90Hz 稳定流畅 · 办公推荐";
            return "渲染负载与发热略高 · 建议搭配硬件旁路充电";
        }
        if (b == 0) return "Lowest power & heat · battery priority · effortless 90Hz";
        if (b == 1) return "Negligible power overhead · steady 90Hz · everyday balance";
        if (b == 2) return "Modest power increase · steady 90Hz · recommended for work";
        return "Higher GPU load & warmth · pair with Hardware Bypass Charging";
    }

    public static String friendlyModuleChipLabel(String status) {
        return friendlyModuleChipLabel(status, Locale.SIMPLIFIED_CHINESE);
    }

    public static String friendlyModuleChipLabel(String status, Locale locale) {
        boolean zh = isChinese(locale);
        if (status == null) return zh ? "未检测" : "Not checked";
        String s = status.trim().toLowerCase(Locale.US);
        if ("ok".equals(s) || "cached".equals(s)) return zh ? "正常" : "Healthy";
        if ("partial".equals(s)) return zh ? "部分降级" : "Degraded";
        if ("disabled".equals(s)) return zh ? "已停用" : "Disabled";
        if ("skipped".equals(s)) return zh ? "已回退" : "Fallback";
        if ("failed".equals(s) || "error".equals(s)) return zh ? "异常已回退" : "Fallback";
        return zh ? "未检测" : "Not checked";
    }

    public static String formatBytes(long bytes) {
        return formatBytes(bytes, Locale.SIMPLIFIED_CHINESE);
    }

    public static String formatBytes(long bytes, Locale locale) {
        if (bytes <= 0L) return isChinese(locale) ? "未知大小" : "Unknown size";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    /** Translates daemon gesture IDs (1..20) cleanly to English or Chinese for the touchpad overlay badge. */
    public static String formatGestureLabel(int gestId, String daemonLabel, Locale locale) {
        boolean zh = isChinese(locale);
        switch (gestId) {
            case 1:  return zh ? "左键单击" : "Left click";
            case 2:  return zh ? "右键" : "Right click";
            case 3:  return zh ? "双击" : "Double click";
            case 4:  return zh ? "长按右键" : "Long-press right click";
            case 5:  return zh ? "拖动中" : "Dragging";
            case 6:  return zh ? "拖动结束" : "Drag released";
            case 7:  return zh ? "侧边滚动" : "Side scroll";
            case 8:  return zh ? "双指滚动" : "Two-finger scroll";
            case 9:  return zh ? "掌心防误触" : "Palm rejected";
            case 10: return zh ? "左键单击" : "Left click";
            case 11: return zh ? "右键" : "Right click";
            case 12: return zh ? "横向滚动" : "Horizontal scroll";
            case 13: return zh ? "光标已居中" : "Pointer recentered";
            case 14: return zh ? "切换激光指针" : "Pointer toggled";
            case 15: return zh ? "触控滑屏" : "Touch swipe";
            case 16: return zh ? "重压右键" : "Force right click";
            case 17: return zh ? "重压居中" : "Force recenter";
            case 18: return zh ? "旋腕缩放" : "Wrist-roll zoom";
            case 19: return zh ? "竖持休眠锁定" : "Vertical sleep lock";
            case 20: return zh ? "已唤醒" : "Pointer awake";
            default:
                return (daemonLabel != null) ? daemonLabel : "";
        }
    }
}
