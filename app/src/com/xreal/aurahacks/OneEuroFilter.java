package com.xreal.aurahacks;

/**
 * Adaptive 2D angular One-Euro Filter (Casiez et al., CHI 2012) for 3DoF Air Mouse pointing.
 *
 * Pure Java (zero android.* dependencies) so it can be unit-tested directly on a standard JVM.
 *
 * Features:
 *  - Circular yaw (+/- PI) unwrapping so crossing the +/-180 deg seam never produces a jump.
 *  - Isotropic 2D angular speed estimation (hypot(dYaw, dPitch)) driving adaptive cutoff:
 *      fc = minCutoff + beta * speed
 *    so stationary hand tremor (8-12 Hz) is heavily attenuated while fast wrist flicks
 *    track with sub-15 ms lag.
 *  - Soft radial low-speed hysteresis deadband (deadbandRad when speed < deadbandSpeedRadPerSec)
 *    that erases micro pixel shimmer without sticking or popping on slow sweeps.
 */
public final class OneEuroFilter {
    public static final double DEFAULT_MIN_CUTOFF_HZ = 1.35;
    public static final double DEFAULT_BETA = 14.0;
    public static final double DEFAULT_D_CUTOFF_HZ = 1.0;
    public static final double DEFAULT_DEADBAND_RAD = 0.0007;
    public static final double DEFAULT_DEADBAND_SPEED_RAD_S = 0.06;

    private static final double TWO_PI = 2.0 * Math.PI;
    private static final double MAX_DT_SEC = 0.25;
    private static final double MIN_DT_SEC = 1e-6;

    private final double minCutoffHz;
    private final double beta;
    private final double dCutoffHz;
    private final double deadbandRad;
    private final double deadbandSpeedRadPerSec;

    private boolean initialized = false;
    private long lastTimestampNs = 0L;

    private double rawYawUnwrapped = 0.0;
    private double lastRawPitch = 0.0;
    private double filtYawUnwrapped = 0.0;
    private double filtPitch = 0.0;
    private double outYawUnwrapped = 0.0;
    private double outPitch = 0.0;
    private double dYaw = 0.0;
    private double dPitch = 0.0;
    private double lastFilteredSpeed = 0.0;

    public OneEuroFilter() {
        this(
                DEFAULT_MIN_CUTOFF_HZ,
                DEFAULT_BETA,
                DEFAULT_D_CUTOFF_HZ,
                DEFAULT_DEADBAND_RAD,
                DEFAULT_DEADBAND_SPEED_RAD_S
        );
    }

    public OneEuroFilter(
            double minCutoffHz,
            double beta,
            double dCutoffHz,
            double deadbandRad,
            double deadbandSpeedRadPerSec
    ) {
        if (minCutoffHz <= 0.0 || dCutoffHz <= 0.0) {
            throw new IllegalArgumentException("Cutoff frequencies must be positive");
        }
        if (beta < 0.0 || deadbandRad < 0.0 || deadbandSpeedRadPerSec < 0.0) {
            throw new IllegalArgumentException("Filter parameters must be non-negative");
        }
        this.minCutoffHz = minCutoffHz;
        this.beta = beta;
        this.dCutoffHz = dCutoffHz;
        this.deadbandRad = deadbandRad;
        this.deadbandSpeedRadPerSec = deadbandSpeedRadPerSec;
    }

    public static double wrapPi(double angleRad) {
        double a = angleRad;
        while (a > Math.PI) a -= TWO_PI;
        while (a < -Math.PI) a += TWO_PI;
        return a;
    }

    private static double alpha(double cutoffHz, double dtSec) {
        double tau = 1.0 / (TWO_PI * cutoffHz);
        return dtSec / (dtSec + tau);
    }

    /** Clears filter state so the next sample snaps immediately with zero lag. */
    public synchronized void reset() {
        initialized = false;
        lastTimestampNs = 0L;
        rawYawUnwrapped = 0.0;
        lastRawPitch = 0.0;
        filtYawUnwrapped = 0.0;
        filtPitch = 0.0;
        outYawUnwrapped = 0.0;
        outPitch = 0.0;
        dYaw = 0.0;
        dPitch = 0.0;
        lastFilteredSpeed = 0.0;
    }

    /** Snaps immediately to the given pose (e.g., on pickup / wake). */
    public synchronized void reset(long timestampNs, double yawRad, double pitchRad) {
        snapInternal(timestampNs, yawRad, pitchRad);
    }

    /** Filters a new sample using monotonic sensor timestamps in nanoseconds. */
    public synchronized void filter(long timestampNs, double rawYawRad, double rawPitchRad) {
        if (!initialized) {
            snapInternal(timestampNs, rawYawRad, rawPitchRad);
            return;
        }
        double dtSec = (timestampNs - lastTimestampNs) * 1e-9;
        lastTimestampNs = timestampNs;
        if (dtSec <= MIN_DT_SEC) {
            return;
        }
        if (dtSec > MAX_DT_SEC) {
            snapInternal(timestampNs, rawYawRad, rawPitchRad);
            return;
        }
        stepInternal(dtSec, rawYawRad, rawPitchRad);
    }

    /** Filters a new sample using an explicit time step in seconds (convenient for tests). */
    public synchronized void filterDt(double dtSec, double rawYawRad, double rawPitchRad) {
        if (!initialized) {
            snapInternal(0L, rawYawRad, rawPitchRad);
            return;
        }
        if (dtSec <= MIN_DT_SEC) {
            return;
        }
        if (dtSec > MAX_DT_SEC) {
            snapInternal(0L, rawYawRad, rawPitchRad);
            return;
        }
        stepInternal(dtSec, rawYawRad, rawPitchRad);
    }

    private void snapInternal(long timestampNs, double yawRad, double pitchRad) {
        double wYaw = wrapPi(yawRad);
        initialized = true;
        lastTimestampNs = timestampNs;
        rawYawUnwrapped = wYaw;
        lastRawPitch = pitchRad;
        filtYawUnwrapped = wYaw;
        filtPitch = pitchRad;
        outYawUnwrapped = wYaw;
        outPitch = pitchRad;
        dYaw = 0.0;
        dPitch = 0.0;
        lastFilteredSpeed = 0.0;
    }

    private void stepInternal(double dtSec, double rawYawRad, double rawPitchRad) {
        // Circular yaw unwrapping relative to previous raw yaw
        double prevWrapped = wrapPi(rawYawUnwrapped);
        double dYawRaw = wrapPi(rawYawRad - prevWrapped);
        double curYawUnwrapped = rawYawUnwrapped + dYawRaw;
        rawYawUnwrapped = curYawUnwrapped;

        double rawDYaw = dYawRaw / dtSec;
        double rawDPitch = (rawPitchRad - lastRawPitch) / dtSec;
        lastRawPitch = rawPitchRad;

        double aD = alpha(dCutoffHz, dtSec);
        dYaw += aD * (rawDYaw - dYaw);
        dPitch += aD * (rawDPitch - dPitch);

        double speed = Math.hypot(dYaw, dPitch);
        lastFilteredSpeed = speed;

        double cutoff = minCutoffHz + beta * speed;
        double aX = alpha(cutoff, dtSec);

        filtYawUnwrapped += aX * (curYawUnwrapped - filtYawUnwrapped);
        filtPitch += aX * (rawPitchRad - filtPitch);

        // Soft radial low-speed hysteresis deadband (continuous exit, zero pop)
        if (deadbandRad > 0.0 && deadbandSpeedRadPerSec > 0.0 && speed < deadbandSpeedRadPerSec) {
            double r = deadbandRad * (1.0 - (speed / deadbandSpeedRadPerSec));
            double errY = filtYawUnwrapped - outYawUnwrapped;
            double errP = filtPitch - outPitch;
            double dist = Math.hypot(errY, errP);
            if (dist > r) {
                double move = (dist - r) / dist;
                outYawUnwrapped += errY * move;
                outPitch += errP * move;
            }
        } else {
            outYawUnwrapped = filtYawUnwrapped;
            outPitch = filtPitch;
        }

        // Keep unwrapped angles bounded while preserving exact relative offsets
        if (Math.abs(filtYawUnwrapped) > 4.0 * Math.PI) {
            double shift = Math.rint(filtYawUnwrapped / TWO_PI) * TWO_PI;
            rawYawUnwrapped -= shift;
            filtYawUnwrapped -= shift;
            outYawUnwrapped -= shift;
        }
    }

    public synchronized boolean isInitialized() {
        return initialized;
    }

    public synchronized double getYawRad() {
        return wrapPi(outYawUnwrapped);
    }

    public synchronized double getPitchRad() {
        return outPitch;
    }

    public synchronized double getFilteredSpeedRadPerSec() {
        return lastFilteredSpeed;
    }
}
