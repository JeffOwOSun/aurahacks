import com.xreal.aurahacks.UiLabels;

/**
 * Pure-JVM unit tests for UiLabels verifying Rule #11 (zero "Task #", zero raw package names)
 * and clean consumer formatting for apps, aspect ratios, wired display signal, and sharpness copy.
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
        // 1. Friendly app names (never WiredMirrorGen3, never raw package, never Task #)
        assertEquals("Mac 有线投屏",
                UiLabels.friendlyAppName("com.google.android.apps.vr.wiredmirror", "WiredMirrorGen3"),
                "wiredmirror mapped to Mac 有线投屏");
        assertEquals("Chrome",
                UiLabels.friendlyAppName("com.android.chrome", "Chrome"),
                "chrome name");
        assertEquals("YouTube XR",
                UiLabels.friendlyAppName("com.google.android.apps.youtube.xr", "YouTube"),
                "youtube xr name");
        assertEquals("AuraHacks",
                UiLabels.friendlyAppName("com.xreal.aurahacks", "AuraHacks"),
                "aurahacks name");
        assertEquals("Notes",
                UiLabels.friendlyAppName("com.example.foo.notes", "com.example.foo.notes"),
                "fallback strips dotted package");
        assertEquals("空间窗口",
                UiLabels.friendlyAppName("task:12", "Task #12"),
                "never emits Task #");

        // 2. Window subtitles strictly omit Task #
        String s1 = UiLabels.windowResolutionSubtitle(3440, 1440, true);
        assertEquals("3440 × 1440 · 超宽屏", s1, "ultrawide subtitle");
        assertFalse(s1.contains("Task"), "no Task # in ultrawide subtitle");

        String s2 = UiLabels.windowResolutionSubtitle(2560, 1600, true);
        assertEquals("2560 × 1600 · 16:10", s2, "16:10 subtitle");

        String s3 = UiLabels.windowResolutionSubtitle(1920, 1080, true);
        assertEquals("1920 × 1080 · 16:9", s3, "16:9 subtitle");

        String s4 = UiLabels.windowResolutionSubtitle(3840, 1080, false);
        assertEquals("3840 × 1080 · 32:9 双屏 · 后台", s4, "32:9 background subtitle");

        String s5 = UiLabels.windowResolutionSubtitle(0, 0, true);
        assertEquals("活动窗口", s5, "zero-dim fallback has no Task #");
        assertFalse(s5.contains("Task"), "zero-dim has no Task");

        // 3. Curvature label omits (R≈D) jargon
        assertEquals("0% · 纯平面", UiLabels.friendlyStrengthLabel(0), "flat");
        assertEquals("85% · 眼心等距", UiLabels.friendlyStrengthLabel(85), "equidistant clean");
        assertFalse(UiLabels.friendlyStrengthLabel(100).contains("R≈D"), "no formula jargon");

        // 4. Wired signal & Hz labels
        assertEquals("当前已连接电脑 · 3440 × 1440 @ 90 Hz (21:9)",
                UiLabels.wiredSignalTitle(true, 3440, 1440, 90), "wired 21:9 90Hz");
        assertEquals("未连接电脑",
                UiLabels.wiredSignalTitle(false, 0, 0, 0), "wired disconnected");
        assertEquals("自动", UiLabels.friendlyHzLabel("auto"), "hz auto");
        assertEquals("90 Hz", UiLabels.friendlyHzLabel("90"), "hz 90");
        assertEquals(3, UiLabels.hzModeIndex("90"), "hz idx 90");
        assertEquals("72", UiLabels.hzModeFromIndex(2), "hz from idx 2");

        // 5. Sharpness buckets & impact copy
        assertEquals(0, UiLabels.sharpnessBucket(1.0f), "ss 1.0");
        assertEquals(1, UiLabels.sharpnessBucket(1.5f), "ss 1.5");
        assertEquals(2, UiLabels.sharpnessBucket(2.0f), "ss 2.0");
        assertEquals(3, UiLabels.sharpnessBucket(3.0f), "ss 3.0");
        assertTrue(UiLabels.sharpnessVisualImpact(2.0f).contains("锐利"), "2.0x visual impact");
        assertTrue(UiLabels.sharpnessPowerImpact(2.0f).contains("90Hz"), "2.0x power impact");

        // 6. Consumer module status chip labels (no emojis, no raw English)
        assertEquals("正常", UiLabels.friendlyModuleChipLabel("ok"), "ok");
        assertEquals("正常", UiLabels.friendlyModuleChipLabel("cached"), "cached");
        assertEquals("部分降级", UiLabels.friendlyModuleChipLabel("partial"), "partial");
        assertEquals("已停用", UiLabels.friendlyModuleChipLabel("disabled"), "disabled");
        assertEquals("异常已回退", UiLabels.friendlyModuleChipLabel("failed"), "failed");

        // 7. Byte formatting
        assertEquals("1.42 MB", UiLabels.formatBytes(1488978L), "MB format");
        assertEquals("218 KB", UiLabels.formatBytes(223232L), "KB format");

        System.out.println("ALL_UI_LABELS_TESTS_PASSED");
    }
}
