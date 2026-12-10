package com.jumpdiary.app.core;

/** Pauses an active session after five continuous seconds without the participant in frame. */
public final class CameraPause {
    public static final long ABSENCE_MS = 5_000L;
    private static final long MAX_FRAME_GAP_MS = 650L;
    private static final long RECOVERY_MS = 250L;

    private long lastFrameAt;
    private long absentSince = -1L;
    private long readySince = -1L;

    public CameraPause(long startedAt) {
        lastFrameAt = startedAt;
    }

    public void onFrame(Training.Session session, long time, boolean visible, boolean ready) {
        if (time < lastFrameAt) {
            return;
        }
        update(session, time);
        lastFrameAt = time;
        if (!visible) {
            if (absentSince < 0L) {
                absentSince = time;
            }
            readySince = -1L;
            return;
        }
        absentSince = -1L;
        if (session.isPaused() && ready) {
            if (readySince < 0L) {
                readySince = time;
            }
            if (time - readySince >= RECOVERY_MS) {
                session.resume(time);
                readySince = -1L;
            }
        } else {
            readySince = -1L;
        }
    }

    /** Also handles a stalled frame stream, since a missing camera callback cannot establish presence. */
    public void update(Training.Session session, long now) {
        if (now - lastFrameAt >= MAX_FRAME_GAP_MS) {
            if (absentSince < 0L) {
                absentSince = lastFrameAt + MAX_FRAME_GAP_MS;
            }
            readySince = -1L;
        }
        if (absentSince >= 0L && now - absentSince >= ABSENCE_MS) {
            session.pause(absentSince + ABSENCE_MS);
        }
    }
}
