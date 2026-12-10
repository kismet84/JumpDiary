package com.jumpdiary.app.core;

/** Emits each training milestone once and tracks sustained periods without reliable camera frames. */
public final class TrainingFeedback {
    public enum Cue {
        TEN_SECONDS, FIVE, FOUR, THREE, TWO, ONE, START, TEN_REPS, TIME_DONE, TARGET_REACHED,
        RETURN_TO_FRAME, CONTINUE, PAUSED, RESUMED
    }

    public record Update(Cue milestone, Cue tracking) {}

    private static final long LOSS_CONFIRM_MS = 1000L;
    private static final long RECOVERY_CONFIRM_MS = 250L;
    private final Training.Plan plan;
    private int lastSeconds;
    private int lastRepsRemaining;
    private long lostSince = -1L;
    private long recoveredSince = -1L;
    private int interruptions;
    private boolean trackingInterrupted;

    public TrainingFeedback(Training.Plan plan) {
        this.plan = plan;
        lastSeconds = plan.seconds();
        lastRepsRemaining = plan.goal();
    }

    public Update update(long now, long elapsed, int repetitions, boolean camera, boolean reliable) {
        Cue tracking = trackingCue(now, camera, reliable);
        return new Update(milestone(elapsed, repetitions), tracking);
    }

    public int interruptions() {
        return interruptions;
    }

    public boolean trackingInterrupted() {
        return trackingInterrupted;
    }

    public static Cue countdown(int second) {
        return switch (second) {
            case 5 -> Cue.FIVE;
            case 4 -> Cue.FOUR;
            case 3 -> Cue.THREE;
            case 2 -> Cue.TWO;
            case 1 -> Cue.ONE;
            default -> throw new IllegalArgumentException("倒数秒数无效");
        };
    }

    public static Cue completion(Training.Finish finish) {
        return switch (finish) {
            case TIME -> Cue.TIME_DONE;
            case TARGET -> Cue.TARGET_REACHED;
            default -> null;
        };
    }

    private Cue milestone(long elapsed, int repetitions) {
        return switch (plan.mode()) {
            case TIMED -> timedCue(elapsed);
            case TARGET -> targetCue(repetitions);
            case FREE -> null;
        };
    }

    private Cue timedCue(long elapsed) {
        long remaining = Math.max(0L, plan.seconds() * 1000L - elapsed);
        int seconds = (int) ((remaining + 999L) / 1000L);
        if (seconds >= lastSeconds) {
            return null;
        }
        lastSeconds = seconds;
        return switch (seconds) {
            case 10 -> Cue.TEN_SECONDS;
            case 3 -> Cue.THREE;
            case 2 -> Cue.TWO;
            case 1 -> Cue.ONE;
            default -> null;
        };
    }

    private Cue targetCue(int repetitions) {
        int remaining = plan.goal() - repetitions;
        if (remaining >= lastRepsRemaining) {
            return null;
        }
        lastRepsRemaining = remaining;
        return remaining == 10 ? Cue.TEN_REPS : null;
    }

    private Cue trackingCue(long now, boolean camera, boolean reliable) {
        if (!camera) {
            lostSince = -1L;
            recoveredSince = -1L;
            trackingInterrupted = false;
            return null;
        }
        if (!reliable) {
            recoveredSince = -1L;
            if (lostSince < 0L) {
                lostSince = now;
            }
            if (!trackingInterrupted && now - lostSince >= LOSS_CONFIRM_MS) {
                trackingInterrupted = true;
                interruptions++;
                return Cue.RETURN_TO_FRAME;
            }
        } else {
            lostSince = -1L;
            if (trackingInterrupted) {
                if (recoveredSince < 0L) {
                    recoveredSince = now;
                }
                if (now - recoveredSince >= RECOVERY_CONFIRM_MS) {
                    trackingInterrupted = false;
                    recoveredSince = -1L;
                    return Cue.CONTINUE;
                }
            }
        }
        return null;
    }
}
