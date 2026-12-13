package com.xreal.aurahacks;

/**
 * Recognizes one upright -> face-down -> upright flip cycle on the Puck's touchpad normal.
 * Adapted from hamlet2k/AuraPointer (Apache License 2.0):
 *  - Hold touchpad upright (faceUp >= 0.72 for 100ms) -> READY
 *  - Roll past horizontal (faceUp <= -0.15) -> freezes pointer aiming (HOLD)
 *  - Hold face-down (faceUp <= -0.72 for 180ms) -> waits for return upright
 *  - Return upright (faceUp >= 0.72 for 100ms) within 2.0s total -> TOGGLE pause/resume!
 */
public final class FlipGesture {
    public enum Result { AIM, HOLD, TOGGLE }
    private enum Step { WAIT_UP, READY, TURN_OVER, RETURN_UP }

    private static final float FACE = 0.72f;
    private static final long UP_HOLD_NS = 100_000_000L;
    private static final long DOWN_HOLD_NS = 180_000_000L;
    private static final long MAX_CYCLE_NS = 2_000_000_000L;

    private Step step = Step.WAIT_UP;
    private long previousNs = 0L;
    private long startNs = 0L;
    private long dwellNs = 0L;

    public void reset() {
        step = Step.WAIT_UP;
        previousNs = 0L;
        startNs = 0L;
        dwellNs = 0L;
    }

    public Result sample(long timeNs, float faceUp) {
        if (timeNs <= previousNs || timeNs - previousNs > 250_000_000L) {
            reset();
        }
        previousNs = timeNs;
        if ((step == Step.TURN_OVER || step == Step.RETURN_UP) && (timeNs - startNs) > MAX_CYCLE_NS) {
            reset();
        }
        switch (step) {
            case WAIT_UP:
                if (held(faceUp >= FACE, timeNs, UP_HOLD_NS)) {
                    step = Step.READY;
                }
                return Result.AIM;
            case READY:
                if (faceUp > -0.15f) {
                    return Result.AIM;
                }
                startNs = timeNs;
                dwellNs = 0L;
                step = Step.TURN_OVER;
                return turnOver(timeNs, faceUp);
            case TURN_OVER:
                return turnOver(timeNs, faceUp);
            case RETURN_UP:
                if (held(faceUp >= FACE, timeNs, UP_HOLD_NS)) {
                    reset();
                    return Result.TOGGLE;
                }
                return Result.HOLD;
            default:
                return Result.AIM;
        }
    }

    private Result turnOver(long timeNs, float faceUp) {
        if (faceUp >= FACE) {
            step = Step.READY;
            dwellNs = 0L;
        } else if (held(faceUp <= -FACE, timeNs, DOWN_HOLD_NS)) {
            step = Step.RETURN_UP;
            dwellNs = 0L;
        }
        return Result.HOLD;
    }

    private boolean held(boolean inPose, long timeNs, long durationNs) {
        if (!inPose) {
            dwellNs = 0L;
        } else if (dwellNs == 0L) {
            dwellNs = timeNs;
        }
        return inPose && (timeNs - dwellNs) >= durationNs;
    }
}
