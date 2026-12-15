import com.xreal.aurahacks.UiLabels;

import java.util.Locale;

/**
 * Pure-JVM unit tests for UiLabels verifying Rule #11 (zero "Task #", zero raw package names)
 * and clean consumer formatting in BOTH Simplified Chinese and English locales.
 */
public final class UiLabelsTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL (expected false): " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if ((expected == null && actual != null) || (expected != null && !expected.equals(actual))) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // 1. Friendly app names (ZH + EN; never WiredMirrorGen3, never raw package, never Task #)
        assertEquals("Mac 有线投屏",
                UiLabels.friendlyAppName("com.google.android.apps.vr.wiredmirror", "WiredMirrorGen3"),
                "wiredmirror mapped to Mac 有线投屏");
        assertEquals("Mac Wired Display",
                UiLabels.friendlyAppName("com.google.android.apps.vr.wiredmirror", "WiredMirrorGen3", Locale.ENGLISH),
                "wiredmirror mapped to Mac Wired Display in EN");
        assertEquals("Chrome",
                UiLabels.friendlyAppName("com.android.chrome", "Chrome", Locale.ENGLISH),
                "chrome name");
        assertEquals("YouTube XR",
                UiLabels.friendlyAppName("com.google.android.apps.youtube.xr", "YouTube", Locale.ENGLISH),
                "youtube xr name");
        assertEquals("AuraHacks",
                UiLabels.friendlyAppName("com.xreal.aurahacks", "AuraHacks", Locale.ENGLISH),
                "aurahacks name");
        assertEquals("Notes",
                UiLabels.friendlyAppName("com.example.foo.notes", "com.example.foo.notes", Locale.ENGLISH),
                "fallback strips dotted package");
        assertEquals("空间窗口",
                UiLabels.friendlyAppName("task:12", "Task #12"),
                "never emits Task # (ZH)");
        assertEquals("Spatial window",
                UiLabels.friendlyAppName("task:12", "Task #12", Locale.ENGLISH),
                "never emits Task # (EN)");

        // 2. Window subtitles strictly omit Task # (ZH + EN)
        String s1 = UiLabels.windowResolutionSubtitle(3440, 1440, true);
        assertEquals("3440 × 1440 · 超宽屏", s1, "ultrawide subtitle ZH");
        assertFalse(s1.contains("Task"), "no Task # in ultrawide subtitle");

        String s1En = UiLabels.windowResolutionSubtitle(3440, 1440, true, Locale.ENGLISH);
        assertEquals("3440 × 1440 · Ultrawide", s1En, "ultrawide subtitle EN");
        assertFalse(s1En.contains("Task"), "no Task # in EN ultrawide subtitle");

        String s2 = UiLabels.windowResolutionSubtitle(2560, 1600, true);
        assertEquals("2560 × 1600 · 16:10", s2, "16:10 subtitle");

        String s3 = UiLabels.windowResolutionSubtitle(1920, 1080, true);
        assertEquals("1920 × 1080 · 16:9", s3, "16:9 subtitle");

        String s4 = UiLabels.windowResolutionSubtitle(3840, 1080, false);
        assertEquals("3840 × 1080 · 32:9 双屏 · 后台", s4, "32:9 background subtitle ZH");
        assertEquals("3840 × 1080 · 32:9 Dual · Background",
                UiLabels.windowResolutionSubtitle(3840, 1080, false, Locale.ENGLISH),
                "32:9 background subtitle EN");

        String s5 = UiLabels.windowResolutionSubtitle(0, 0, true);
        assertEquals("活动窗口", s5, "zero-dim fallback ZH");
        assertEquals("Active window", UiLabels.windowResolutionSubtitle(0, 0, true, Locale.ENGLISH), "zero-dim fallback EN");
        assertFalse(s5.contains("Task"), "zero-dim has no Task");

        // 3. Curvature label omits (R≈D) jargon (ZH + EN)
        assertEquals("0% · 纯平面", UiLabels.friendlyStrengthLabel(0), "flat ZH");
        assertEquals("0% · Flat", UiLabels.friendlyStrengthLabel(0, Locale.ENGLISH), "flat EN");
        assertEquals("85% · 眼心等距", UiLabels.friendlyStrengthLabel(85), "equidistant clean ZH");
        assertEquals("85% · Equidistant", UiLabels.friendlyStrengthLabel(85, Locale.ENGLISH), "equidistant clean EN");
        assertFalse(UiLabels.friendlyStrengthLabel(100).contains("R≈D"), "no formula jargon ZH");
        assertFalse(UiLabels.friendlyStrengthLabel(100, Locale.ENGLISH).contains("R≈D"), "no formula jargon EN");

        // 4. Wired signal & Hz labels (ZH + EN)
        assertEquals("当前已连接电脑 · 3440 × 1440 @ 90 Hz (21:9)",
                UiLabels.wiredSignalTitle(true, 3440, 1440, 90), "wired 21:9 90Hz ZH");
        assertEquals("Computer connected · 3440 × 1440 @ 90 Hz (21:9)",
                UiLabels.wiredSignalTitle(true, 3440, 1440, 90, Locale.ENGLISH), "wired 21:9 90Hz EN");
        assertEquals("未连接电脑",
                UiLabels.wiredSignalTitle(false, 0, 0, 0), "wired disconnected ZH");
        assertEquals("No computer connected",
                UiLabels.wiredSignalTitle(false, 0, 0, 0, Locale.ENGLISH), "wired disconnected EN");
        assertEquals("自动", UiLabels.friendlyHzLabel("auto"), "hz auto ZH");
        assertEquals("Auto", UiLabels.friendlyHzLabel("auto", Locale.ENGLISH), "hz auto EN");
        assertEquals("90 Hz", UiLabels.friendlyHzLabel("90", Locale.ENGLISH), "hz 90");
        assertEquals(3, UiLabels.hzModeIndex("90"), "hz idx 90");
        assertEquals("72", UiLabels.hzModeFromIndex(2), "hz from idx 2");

        // 5. Sharpness buckets & impact copy (ZH + EN)
        assertEquals(0, UiLabels.sharpnessBucket(1.0f), "ss 1.0");
        assertEquals(1, UiLabels.sharpnessBucket(1.5f), "ss 1.5");
        assertEquals(2, UiLabels.sharpnessBucket(2.0f), "ss 2.0");
        assertEquals(3, UiLabels.sharpnessBucket(3.0f), "ss 3.0");
        assertTrue(UiLabels.sharpnessVisualImpact(2.0f).contains("锐利"), "2.0x visual impact ZH");
        assertTrue(UiLabels.sharpnessVisualImpact(2.0f, Locale.ENGLISH).contains("Crisp"), "2.0x visual impact EN");
        assertTrue(UiLabels.sharpnessPowerImpact(2.0f).contains("90Hz"), "2.0x power impact ZH");
        assertTrue(UiLabels.sharpnessPowerImpact(2.0f, Locale.ENGLISH).contains("90Hz"), "2.0x power impact EN");

        // 6. Consumer module status chip labels (ZH + EN)
        assertEquals("正常", UiLabels.friendlyModuleChipLabel("ok"), "ok ZH");
        assertEquals("Healthy", UiLabels.friendlyModuleChipLabel("ok", Locale.ENGLISH), "ok EN");
        assertEquals("正常", UiLabels.friendlyModuleChipLabel("cached"), "cached ZH");
        assertEquals("部分降级", UiLabels.friendlyModuleChipLabel("partial"), "partial ZH");
        assertEquals("Degraded", UiLabels.friendlyModuleChipLabel("partial", Locale.ENGLISH), "partial EN");
        assertEquals("已停用", UiLabels.friendlyModuleChipLabel("disabled"), "disabled ZH");
        assertEquals("Disabled", UiLabels.friendlyModuleChipLabel("disabled", Locale.ENGLISH), "disabled EN");
        assertEquals("异常已回退", UiLabels.friendlyModuleChipLabel("failed"), "failed ZH");
        assertEquals("Fallback", UiLabels.friendlyModuleChipLabel("failed", Locale.ENGLISH), "failed EN");

        // 7. Gesture badge localization (ZH + EN)
        assertEquals("Left click", UiLabels.formatGestureLabel(1, "左键单击", Locale.ENGLISH), "gesture EN");
        assertEquals("左键单击", UiLabels.formatGestureLabel(1, "左键单击", Locale.SIMPLIFIED_CHINESE), "gesture ZH");
        assertEquals("Force right click", UiLabels.formatGestureLabel(16, "重压右键", Locale.ENGLISH), "force click EN");

        // 8. Byte formatting
        assertEquals("1.42 MB", UiLabels.formatBytes(1488978L, Locale.ENGLISH), "MB format");
        assertEquals("218 KB", UiLabels.formatBytes(223232L, Locale.ENGLISH), "KB format");
        assertEquals("Unknown size", UiLabels.formatBytes(0L, Locale.ENGLISH), "zero bytes EN");

        System.out.println("ALL_UI_LABELS_TESTS_PASSED");
    }
}
