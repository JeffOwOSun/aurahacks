package com.xreal.aurahacks;

/**
 * Pure, deterministic activity & posture gate for the Puck 3DoF Absolute Laser Pointer.
 *
 * Ensures the Puck NEVER steals Hand Tracking when sitting flat on a desk or left idle:
 *  - Starts SLEEPING so an untouched Puck on a table stays completely off.
 *  - Flat on desk (|ngz| > 0.945, within ~19 deg of horizontal, face-up or face-down)
 *    + low gyro (< 0.09 rad/s) + no finger on pad for >= 350 ms -> SLEEP immediately.
 *  - Stationary in any posture (gyro < 0.10 rad/s) + no finger on pad for >= 1200 ms -> SLEEP.
 *  - Wakes instantaneously on touchpad touch, lifting/tilting off a flat desk (> 25 deg),
 *    or deliberate wrist rotation (> 4.9 deg displacement + > 0.25 rad/s), while ignoring
 *    keyboard typing vibrations on the same table (< 1 deg net rotation).
 */
public final class AirMouseActivityGate {
    public enum Transition {
        NONE,
        WOKE,
        SLEPT_FLAT,
        SLEPT_IDLE
    }

    private static final float FLAT_NGZ_THRESH = 0.945f;     // ~19 deg from horizontal
    private static final float LIFTED_NGZ_THRESH = 0.900f;   // ~25.8 deg tilt off flat desk
    private static final float STILL_FLAT_GYRO = 0.09f;      // rad/s (~5.2 deg/s)
    private static final float STILL_IDLE_GYRO = 0.10f;      // rad/s (~5.7 deg/s)
    private static final float WAKE_GYRO_LIFT = 0.22f;       // rad/s
    private static final float WAKE_GYRO_ROT = 0.25f;        // rad/s
    private static final float WAKE_DISP_LIFT = 0.070f;      // ~4.0 deg
    private static final float WAKE_DISP_ROT = 0.085f;       // ~4.9 deg
    private static final long FLAT_SLEEP_MS = 350L;
    private static final long IDLE_SLEEP_MS = 1200L;

    private boolean active = false;
    private String sleepReason = "IDLE";
    private long flatStillSinceMs = 0L;
    private long idleStillSinceMs = 0L;
    private boolean hasSleepPose = false;
    private double sleepYawRad = 0.0;
    private double sleepPitchRad = 0.0;

    public boolean isActive() {
        return active;
    }

    public String getSleepReason() {
        return active ? "" : sleepReason;
    }

    public void resetToSleeping(double yawRad, double pitchRad) {
        active = false;
        sleepReason = "IDLE";
        flatStillSinceMs = 0L;
        idleStillSinceMs = 0L;
        sleepYawRad = yawRad;
        sleepPitchRad = pitchRad;
        hasSleepPose = true;
    }

    private static double wrapPi(double a) {
        while (a > Math.PI) a -= 2.0 * Math.PI;
        while (a < -Math.PI) a += 2.0 * Math.PI;
        return a;
    }

    public Transition update(long nowMs, float gyroMagRadS, float ngz,
                             double yawRad, double pitchRad,
                             boolean touchActive, boolean autoSleepEnabled) {
        if (!autoSleepEnabled) {
            flatStillSinceMs = 0L;
            idleStillSinceMs = 0L;
            if (!active) {
                active = true;
                sleepReason = "";
                return Transition.WOKE;
            }
            return Transition.NONE;
        }

        float absNgz = Math.abs(ngz);

        if (!active) {
            if (!hasSleepPose) {
                sleepYawRad = yawRad;
                sleepPitchRad = pitchRad;
                hasSleepPose = true;
            }
            double dYaw = wrapPi(yawRad - sleepYawRad);
            double dPitch = pitchRad - sleepPitchRad;
            double angDisp = Math.hypot(dYaw, dPitch);

            boolean liftedWake = (absNgz < LIFTED_NGZ_THRESH)
                    && (gyroMagRadS >= WAKE_GYRO_LIFT || angDisp >= WAKE_DISP_LIFT);
            boolean deliberateRotWake = (angDisp >= WAKE_DISP_ROT && gyroMagRadS >= WAKE_GYRO_ROT);

            if (touchActive || liftedWake || deliberateRotWake) {
                active = true;
                sleepReason = "";
                flatStillSinceMs = 0L;
                idleStillSinceMs = 0L;
                return Transition.WOKE;
            }
            return Transition.NONE;
        }

        // Currently ACTIVE: touchpad interaction always keeps Air Mouse awake
        if (touchActive) {
            flatStillSinceMs = 0L;
            idleStillSinceMs = 0L;
            return Transition.NONE;
        }

        // 1. Flat on desk (face-up or face-down) + still -> rapid 350ms sleep!
        if (absNgz >= FLAT_NGZ_THRESH && gyroMagRadS < STILL_FLAT_GYRO) {
            if (flatStillSinceMs == 0L) flatStillSinceMs = nowMs;
            if ((nowMs - flatStillSinceMs) >= FLAT_SLEEP_MS) {
                active = false;
                sleepReason = "FLAT_DESK";
                flatStillSinceMs = 0L;
                idleStillSinceMs = 0L;
                sleepYawRad = yawRad;
                sleepPitchRad = pitchRad;
                hasSleepPose = true;
                return Transition.SLEPT_FLAT;
            }
        } else {
            flatStillSinceMs = 0L;
        }

        // 2. Stationary in any posture (not actively moving) -> 1200ms auto-sleep!
        if (gyroMagRadS < STILL_IDLE_GYRO) {
            if (idleStillSinceMs == 0L) idleStillSinceMs = nowMs;
            if ((nowMs - idleStillSinceMs) >= IDLE_SLEEP_MS) {
                active = false;
                sleepReason = "IDLE";
                flatStillSinceMs = 0L;
                idleStillSinceMs = 0L;
                sleepYawRad = yawRad;
                sleepPitchRad = pitchRad;
                hasSleepPose = true;
                return Transition.SLEPT_IDLE;
            }
        } else {
            idleStillSinceMs = 0L;
        }

        return Transition.NONE;
    }
}
