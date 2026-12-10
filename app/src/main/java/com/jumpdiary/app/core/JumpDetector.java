package com.jumpdiary.app.core;

/** Estimates complete two-foot bounce cycles from the sampled ankle and hip trajectories. */
public final class JumpDetector {
    public record Sample(long timeMs, float hipY, float leftAnkleY, float rightAnkleY, float torsoSize) {}
    public record Observation(boolean ready, boolean counted) {}

    private static final long CALIBRATION_MS = 380;
    private static final long MAX_FRAME_GAP_MS = 220;
    private static final long REACQUIRE_MS = 240;
    private static final long MIN_FALL_MS = 24;
    private static final long MAX_PULSE_MS = 650;
    private static final long MIN_REP_INTERVAL_MS = 145;
    private static final float MIN_LIFT = .043f;
    private static final Observation FINDING_GROUND = new Observation(false, false);
    private static final Observation TRACKING = new Observation(true, false);

    private Sample ground;
    private long stableSince;
    private long lastFrame = -1;
    private long lastLanding = -1;
    private long reacquireSince = -1;
    private long risingSince = -1;
    private float peakFeet;
    private float peakHip;
    private float noise;
    private boolean ready;

    public Observation accept(Sample sample) {
        if (sample.timeMs() <= lastFrame) {
            return ready ? TRACKING : FINDING_GROUND;
        }
        if (ground == null) {
            calibrate(sample);
        } else if (sample.timeMs() - lastFrame > MAX_FRAME_GAP_MS) {
            risingSince = -1;
            if (ready) {
                reacquireSince = sample.timeMs();
            } else {
                calibrate(sample);
            }
        }
        lastFrame = sample.timeMs();

        float scale = ground.torsoSize();
        float hip = (ground.hipY() - sample.hipY()) / scale;
        float left = (ground.leftAnkleY() - sample.leftAnkleY()) / scale;
        float right = (ground.rightAnkleY() - sample.rightAnkleY()) / scale;
        float feet = Math.min(left, right);
        float spread = Math.abs(left - right);
        float liftThreshold = MIN_LIFT + Math.min(.010f, noise);
        if (!ready) {
            if (Math.abs(hip) > .055f || Math.abs(left) > .065f || Math.abs(right) > .065f) {
                calibrate(sample);
            } else if (sample.timeMs() - stableSince >= CALIBRATION_MS) {
                ready = true;
            }
            return ready ? TRACKING : FINDING_GROUND;
        }

        if (reacquireSince >= 0) {
            if (Math.abs(hip) < .17f && Math.abs(left) < .12f && Math.abs(right) < .12f
                    && feet < liftThreshold && Math.abs(sample.torsoSize() - scale) < scale * .30f) {
                ground = sample;
                reacquireSince = -1;
                return TRACKING;
            }
            if (sample.timeMs() - reacquireSince >= REACQUIRE_MS) {
                calibrate(sample);
            }
            return FINDING_GROUND;
        }

        if (risingSince >= 0) {
            peakFeet = Math.max(peakFeet, feet);
            peakHip = Math.max(peakHip, hip);
            long pulseMs = sample.timeMs() - risingSince;
            if (pulseMs > MAX_PULSE_MS) {
                risingSince = -1;
            } else if (pulseMs >= MIN_FALL_MS
                    && peakFeet - feet >= Math.max(.024f, .52f * peakFeet)
                    && hip <= .56f * peakHip + .016f
                    && spread <= Math.max(.08f, .70f * peakFeet)) {
                risingSince = -1;
                updateGround(sample, .28f);
                if (lastLanding < 0 || sample.timeMs() - lastLanding >= MIN_REP_INTERVAL_MS) {
                    lastLanding = sample.timeMs();
                    return new Observation(true, true);
                }
            }
        } else if (feet >= liftThreshold && hip >= .011f && spread < Math.max(.08f, 1.5f * feet)) {
            risingSince = sample.timeMs();
            peakFeet = feet;
            peakHip = hip;
        } else if (spread < .085f && Math.abs(hip) < .16f) {
            // Adapt to gradual position changes only while motion is close to the floor.
            float movement = Math.max(Math.abs(left), Math.abs(right));
            if (movement < .057f) {
                noise += .10f * (Math.min(movement, .022f) - noise);
            }
            if (feet < .65f * liftThreshold) {
                updateGround(sample, .10f);
            }
        }
        return TRACKING;
    }

    /** Discards a takeoff from before the start signal. */
    public void beginCounting() {
        risingSince = -1;
        lastLanding = -1;
    }

    private void calibrate(Sample sample) {
        ground = sample;
        stableSince = sample.timeMs();
        reacquireSince = -1;
        risingSince = -1;
        noise = 0;
        ready = false;
    }

    private void updateGround(Sample sample, float weight) {
        ground = new Sample(sample.timeMs(),
                blend(ground.hipY(), sample.hipY(), weight),
                blend(ground.leftAnkleY(), sample.leftAnkleY(), weight),
                blend(ground.rightAnkleY(), sample.rightAnkleY(), weight),
                blend(ground.torsoSize(), sample.torsoSize(), weight));
    }

    private static float blend(float previous, float current, float weight) {
        return previous + weight * (current - previous);
    }
}
