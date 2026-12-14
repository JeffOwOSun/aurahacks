import com.xreal.aurahacks.PanelState;

/**
 * Pure JVM unit tests for PanelState stream parser, command builders, and display labels.
 */
public final class PanelStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if ((expected == null && actual != null) || (expected != null && !expected.equals(actual))) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // 1. Stream parser roundtrip
        PanelState.StreamBuilder sb = new PanelState.StreamBuilder();
        assertTrue(sb.feedLine("PANEL_BEGIN 7 115 1.50 2.50") == null, "BEGIN should buffer");
        assertTrue(sb.feedLine("PANEL_RULE com.google.android.apps.vr.wiredmirror 130") == null, "RULE should buffer");
        assertTrue(sb.feedLine("PANEL_RULE com.xreal.aurahacks 0") == null, "RULE 2 should buffer");
        assertTrue(sb.feedLine("PANEL_TASK 35 1 1 3029 852 130 com.google.android.apps.vr.wiredmirror") == null, "TASK 1");
        assertTrue(sb.feedLine("PANEL_TASK 34 0 1 1363 852 0 com.xreal.aurahacks") == null, "TASK 2");
        PanelState st = sb.feedLine("PANEL_END");
        assertTrue(st != null, "END should emit PanelState");

        assertEquals(7, st.version, "version");
        assertEquals(115, st.strengthPct, "strengthPct");
        assertTrue(Math.abs(st.minAspect - 1.50f) < 0.001f, "minAspect");
        assertTrue(Math.abs(st.supersample - 2.50f) < 0.001f, "supersample");
        assertEquals(2, st.savedRules.size(), "savedRules size");
        assertEquals(Integer.valueOf(130), st.savedRules.get("com.google.android.apps.vr.wiredmirror"), "wiredmirror rule");
        assertEquals(Integer.valueOf(0), st.savedRules.get("com.xreal.aurahacks"), "aurahacks flat rule");

        assertEquals(2, st.tasks.size(), "tasks size");
        PanelState.TaskEntry t0 = st.tasks.get(0);
        assertEquals(35, t0.taskId, "t0 taskId");
        assertTrue(t0.focused && t0.visible, "t0 focused/visible");
        assertEquals(130, t0.overrideVal, "t0 overrideVal");
        assertTrue(Math.abs(t0.aspectRatio() - (3029f / 852f)) < 0.01f, "t0 aspect ratio");
        assertEquals("115% · 2.5× · 2覆盖", st.tileSubtitle(), "tileSubtitle");

        // 2. Command builders & clamping
        assertEquals("PANEL_SET 150 1.50 3.00", PanelState.buildPanelSetCmd(220, 1.5f, 4.5f), "clamp upper");
        assertEquals("PANEL_SET 0 0.00 1.00", PanelState.buildPanelSetCmd(-10, -1.0f, 0.2f), "clamp lower");
        assertEquals("PANEL_OV com.xreal.aurahacks auto", PanelState.buildPanelOvCmd("com.xreal.aurahacks", -1), "ov auto");
        assertEquals("PANEL_OV com.xreal.aurahacks 0", PanelState.buildPanelOvCmd("com.xreal.aurahacks", 0), "ov flat");
        assertEquals("PANEL_OV com.xreal.aurahacks 120", PanelState.buildPanelOvCmd("com.xreal.aurahacks", 120), "ov custom");

        // 3. Aspect buckets & strength labels
        assertEquals(0, PanelState.aspectBucket(1.85f), "ultrawide bucket");
        assertEquals(1, PanelState.aspectBucket(1.50f), "16:10 bucket");
        assertEquals(2, PanelState.aspectBucket(0.0f), "all bucket");
        assertTrue(PanelState.describeStrength(0).contains("平面"), "0% label");
        assertTrue(PanelState.describeStrength(100).contains("R≈D"), "100% label");
        assertTrue(PanelState.describeStrength(140).contains("强包裹"), "140% label");

        System.out.println("ALL_PANEL_STATE_TESTS_PASSED");
    }
}
