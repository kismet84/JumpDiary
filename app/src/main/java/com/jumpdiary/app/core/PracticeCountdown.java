package com.jumpdiary.app.core;

/** Starts an armed practice once a recent camera frame shows the participant is ready. */
public final class PracticeCountdown {
    public static final long WAITING = -1;
    private static final long COUNTDOWN_MS = 5000;
    private static final long READY_FRAME_MAX_AGE_MS = 450;

    private long lastFrameAt = WAITING;
    private long lastReadyAt = WAITING;
    private boolean latestFrameReady;
    private long startsAt = WAITING;

    public void onFrame(long time, boolean ready) {
        if (time < lastFrameAt) {
            return;
        }
        lastFrameAt = time;
        latestFrameReady = ready;
        if (ready) {
            lastReadyAt = time;
        }
    }

    /** Called only after the user requests a start. The returned time shares the app's monotonic clock. */
    public long update(long now, boolean usesCamera) {
        if (usesCamera) {
            boolean recentPose = lastReadyAt != WAITING && now - lastReadyAt < READY_FRAME_MAX_AGE_MS;
            boolean needsReadyFrame = startsAt == WAITING || now >= startsAt;
            if (!recentPose || (needsReadyFrame && !latestFrameReady)) {
                cancel();
                return WAITING;
            }
        }
        if (startsAt == WAITING) {
            startsAt = now + COUNTDOWN_MS;
        }
        return startsAt;
    }

    public void cancel() {
        startsAt = WAITING;
    }
}
