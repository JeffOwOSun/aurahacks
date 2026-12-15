import com.xreal.aurahacks.OneEuroFilter;

/**
 * Pure JVM unit tests for OneEuroFilter:
 *  1. 10 Hz hand tremor attenuation (> 70%)
 *  2. Fast 1.5 rad/s flick tracking lag (< 15 ms)
 *  3. +/- PI circular yaw wraparound with zero discontinuity
 *  4. reset() snaps immediately on pickup with zero lag
 *  5. Low-speed hysteresis deadband suppresses micro-shimmer without sticking
 */
public final class OneEuroFilterTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void testHandTremorAttenuation() {
        OneEuroFilter f = new OneEuroFilter();
        double dt = 0.005; // 200 Hz
        double freqHz = 10.0;
        double ampRad = 0.0035; // ~0.20 deg high-frequency wrist tremor
        double baseYaw = 0.40;
        double basePitch = -0.15;

        long tsNs = 1_000_000_000L;
        double rawSumSq = 0.0;
        double filtSumSq = 0.0;
        int measured = 0;

        // 2.0 seconds (400 samples); skip first 0.5s startup transient
        for (int i = 0; i < 400; i++) {
            double t = i * dt;
            double noiseY = ampRad * Math.sin(2.0 * Math.PI * freqHz * t);
            double noiseP = ampRad * Math.cos(2.0 * Math.PI * freqHz * t);
            f.filter(tsNs, baseYaw + noiseY, basePitch + noiseP);
            tsNs += 5_000_000L;

            if (i >= 100) {
                double errRawY = noiseY;
                double errRawP = noiseP;
                double errFiltY = OneEuroFilter.wrapPi(f.getYawRad() - baseYaw);
                double errFiltP = f.getPitchRad() - basePitch;
                rawSumSq += errRawY * errRawY + errRawP * errRawP;
                filtSumSq += errFiltY * errFiltY + errFiltP * errFiltP;
                measured++;
            }
        }

        double rawRms = Math.sqrt(rawSumSq / measured);
        double filtRms = Math.sqrt(filtSumSq / measured);
        double attenuation = 1.0 - (filtRms / rawRms);
        assertTrue(attenuation > 0.70,
                "10 Hz tremor attenuation must exceed 70%, got " + String.format("%.1f%%", attenuation * 100.0));
    }

    private static void testFastFlickLowLag() {
        OneEuroFilter f = new OneEuroFilter();
        double dt = 0.005; // 200 Hz
        double velRadPerSec = 1.5; // fast wrist flick (~86 deg/s)
        long tsNs = 2_000_000_000L;

        // Warm up stationary for 0.1s
        for (int i = 0; i < 20; i++) {
            f.filter(tsNs, 0.0, 0.0);
            tsNs += 5_000_000L;
        }

        // Sweep at 1.5 rad/s for 0.35s (70 samples)
        double maxLagMsAfter200ms = 0.0;
        for (int i = 1; i <= 70; i++) {
            double t = i * dt;
            double targetYaw = velRadPerSec * t;
            f.filter(tsNs, targetYaw, 0.0);
            tsNs += 5_000_000L;

            if (t >= 0.20) {
                double posErr = targetYaw - f.getYawRad();
                double lagMs = (posErr / velRadPerSec) * 1000.0;
                if (lagMs > maxLagMsAfter200ms) {
                    maxLagMsAfter200ms = lagMs;
                }
            }
        }

        assertTrue(maxLagMsAfter200ms >= 0.0 && maxLagMsAfter200ms < 15.0,
                "1.5 rad/s flick lag must be < 15 ms, got " + String.format("%.2f ms", maxLagMsAfter200ms));
    }

    private static void testYawWraparoundContinuous() {
        OneEuroFilter f = new OneEuroFilter();
        double dt = 0.005;
        long tsNs = 3_000_000_000L;

        // Sweep right across +PI -> -PI seam
        double angle = Math.PI - 0.12;
        double step = 0.006; // 1.2 rad/s
        f.filter(tsNs, OneEuroFilter.wrapPi(angle), 0.10);
        double prevOut = f.getYawRad();

        for (int i = 1; i <= 45; i++) {
            tsNs += 5_000_000L;
            angle += step;
            double wrappedIn = OneEuroFilter.wrapPi(angle);
            f.filter(tsNs, wrappedIn, 0.10);
            double curOut = f.getYawRad();
            assertTrue(curOut >= -Math.PI - 1e-9 && curOut <= Math.PI + 1e-9,
                    "output yaw must stay in [-PI, PI], got " + curOut);

            double deltaOut = OneEuroFilter.wrapPi(curOut - prevOut);
            assertTrue(deltaOut >= -0.001 && deltaOut < 0.025,
                    "positive seam crossing must be smooth with zero jump, step " + i + " delta=" + deltaOut);
            prevOut = curOut;
        }

        // Sweep back across -PI -> +PI seam
        for (int i = 1; i <= 45; i++) {
            tsNs += 5_000_000L;
            angle -= step;
            double wrappedIn = OneEuroFilter.wrapPi(angle);
            f.filter(tsNs, wrappedIn, 0.10);
            double curOut = f.getYawRad();
            double deltaOut = OneEuroFilter.wrapPi(curOut - prevOut);
            assertTrue(deltaOut <= 0.005 && deltaOut > -0.025,
                    "negative seam crossing must be smooth with zero jump, step " + i + " delta=" + deltaOut);
            prevOut = curOut;
        }
    }

    private static void testResetSnapsImmediatelyOnPickup() {
        OneEuroFilter f = new OneEuroFilter();
        long tsNs = 4_000_000_000L;

        // Settle near (0.0, 0.0)
        for (int i = 0; i < 30; i++) {
            f.filter(tsNs, 0.0, 0.0);
            tsNs += 5_000_000L;
        }
        assertTrue(Math.abs(f.getYawRad()) < 1e-6, "settled near 0");

        // User puts Puck down and picks it up pointing at a completely different direction
        f.reset();
        assertTrue(!f.isInitialized(), "reset clears initialized flag");
        f.filter(tsNs + 5_000_000L, 1.25, -0.42);
        assertTrue(f.isInitialized(), "initialized after first post-reset sample");
        assertTrue(Math.abs(f.getYawRad() - 1.25) < 1e-9,
                "post-reset yaw must snap immediately, got " + f.getYawRad());
        assertTrue(Math.abs(f.getPitchRad() - (-0.42)) < 1e-9,
                "post-reset pitch must snap immediately, got " + f.getPitchRad());
    }

    private static void testLowSpeedMicroShimmerDeadband() {
        OneEuroFilter f = new OneEuroFilter();
        long tsNs = 5_000_000_000L;
        f.filter(tsNs, 0.25, 0.10);

        // Micro-shimmer well below 0.0007 rad must produce zero output drift
        for (int i = 1; i <= 100; i++) {
            tsNs += 5_000_000L;
            double jitter = ((i % 2 == 0) ? 1.0 : -1.0) * 0.0004;
            f.filter(tsNs, 0.25 + jitter, 0.10 - jitter * 0.5);
            assertTrue(Math.abs(f.getYawRad() - 0.25) < 1e-9,
                    "micro-shimmer yaw should be held completely steady, got " + f.getYawRad());
            assertTrue(Math.abs(f.getPitchRad() - 0.10) < 1e-9,
                    "micro-shimmer pitch should be held completely steady, got " + f.getPitchRad());
        }

        // Slow deliberate sweep (0.15 rad/s) must exit deadband cleanly without sticking
        double target = 0.25;
        for (int i = 1; i <= 60; i++) {
            tsNs += 5_000_000L;
            target += 0.15 * 0.005;
            f.filter(tsNs, target, 0.10);
        }
        assertTrue(f.getYawRad() > 0.25 + 0.03,
                "slow deliberate sweep must move smoothly past deadband, got " + f.getYawRad());
    }

    public static void main(String[] args) {
        testHandTremorAttenuation();
        testFastFlickLowLag();
        testYawWraparoundContinuous();
        testResetSnapsImmediatelyOnPickup();
        testLowSpeedMicroShimmerDeadband();
        System.out.println("ALL_ONE_EURO_FILTER_TESTS_PASSED");
    }
}
