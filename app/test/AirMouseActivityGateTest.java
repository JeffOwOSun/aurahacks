import com.xreal.aurahacks.AirMouseActivityGate;
import com.xreal.aurahacks.AirMouseActivityGate.Transition;

/**
 * Pure JVM unit tests for AirMouseActivityGate (flat-on-desk 350ms sleep,
 * inactivity 1200ms sleep, typing vibration rejection, and instant lift/touch wake).
 */
public final class AirMouseActivityGateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if ((expected == null && actual != null) || (expected != null && !expected.equals(actual))) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        AirMouseActivityGate g = new AirMouseActivityGate();

        // 1. Starts SLEEPING and stays sleeping while flat on desk
        assertTrue(!g.isActive(), "must start sleeping");
        assertEquals(Transition.NONE, g.update(1000, 0.01f, 0.99f, 0.0, 0.0, false, true), "flat idle stays asleep");
        assertTrue(!g.isActive(), "still sleeping");

        // 2. Rejects desk typing vibrations (brief gyro spike with < 1 deg angular displacement)
        for (int i = 0; i < 20; i++) {
            long t = 1100 + i * 25L;
            double jitter = (i % 2 == 0) ? 0.008 : -0.008; // ~0.45 deg wobble
            assertEquals(Transition.NONE, g.update(t, 0.55f, 0.985f, jitter, jitter, false, true),
                    "typing vibration must not wake");
        }
        assertTrue(!g.isActive(), "typing vibration kept gate sleeping");

        // 3. Lifting Puck off flat desk wakes immediately
        assertEquals(Transition.WOKE, g.update(2000, 0.35f, 0.82f, 0.05, 0.20, false, true), "lift wakes");
        assertTrue(g.isActive(), "now active after lift");
        assertEquals("", g.getSleepReason(), "empty sleep reason while active");

        // 4. Setting Puck flat face-up sleeps within 350 ms (not at 300 ms)
        assertEquals(Transition.NONE, g.update(2100, 0.03f, 0.98f, 0.05, 0.01, false, true), "flat 0ms");
        assertEquals(Transition.NONE, g.update(2400, 0.02f, 0.99f, 0.05, 0.01, false, true), "flat 300ms");
        assertTrue(g.isActive(), "still active before 350ms");
        assertEquals(Transition.SLEPT_FLAT, g.update(2460, 0.02f, 0.99f, 0.05, 0.01, false, true), "flat 360ms sleeps");
        assertTrue(!g.isActive(), "sleeping after flat");
        assertEquals("FLAT_DESK", g.getSleepReason(), "flat desk reason");

        // 5. Touching touchpad while flat wakes immediately and keeps awake while touched
        assertEquals(Transition.WOKE, g.update(3000, 0.01f, 0.99f, 0.05, 0.01, true, true), "touch wakes even flat");
        assertTrue(g.isActive(), "active on touch");
        assertEquals(Transition.NONE, g.update(5000, 0.01f, 0.99f, 0.05, 0.01, true, true), "stays active while touched");
        assertTrue(g.isActive(), "touch prevents flat/idle sleep");

        // 6. Flat face-down (ngz = -0.98) also sleeps rapidly in 350 ms once touch released
        assertEquals(Transition.NONE, g.update(5100, 0.02f, -0.98f, 0.05, 0.01, false, true), "face-down 0ms");
        assertEquals(Transition.SLEPT_FLAT, g.update(5460, 0.02f, -0.98f, 0.05, 0.01, false, true), "face-down sleeps");
        assertTrue(!g.isActive(), "sleeping face-down");

        // 7. Deliberate wrist rotation (> 5 deg + > 0.25 rad/s) wakes even near-flat
        assertEquals(Transition.WOKE, g.update(6000, 0.45f, 0.95f, 0.22, 0.05, false, true), "deliberate rot wakes");
        assertTrue(g.isActive(), "active after deliberate rotation");

        // 8. Stationary in tilted hand/stand sleeps after 1200 ms (not at 1000 ms)
        assertEquals(Transition.NONE, g.update(6100, 0.03f, 0.55f, 0.22, 0.25, false, true), "tilted idle 0ms");
        assertEquals(Transition.NONE, g.update(7100, 0.04f, 0.55f, 0.22, 0.25, false, true), "tilted idle 1000ms");
        assertTrue(g.isActive(), "still active before 1200ms");
        assertEquals(Transition.SLEPT_IDLE, g.update(7310, 0.04f, 0.55f, 0.22, 0.25, false, true), "tilted idle 1210ms sleeps");
        assertTrue(!g.isActive(), "sleeping after inactivity");
        assertEquals("IDLE", g.getSleepReason(), "idle reason");

        // 9. Disabling autoSleep immediately wakes and keeps awake
        assertEquals(Transition.WOKE, g.update(8000, 0.0f, 0.99f, 0.22, 0.25, false, false), "autoSleep=false wakes");
        assertTrue(g.isActive(), "active with autoSleep disabled");
        assertEquals(Transition.NONE, g.update(12000, 0.0f, 0.99f, 0.22, 0.25, false, false), "stays active when disabled");
        assertTrue(g.isActive(), "never sleeps when disabled");

        System.out.println("ALL_AIR_MOUSE_ACTIVITY_GATE_TESTS_PASSED");
    }
}
