package com.jumpdiary.app.core;

import java.util.Objects;
import java.util.UUID;

/** A saved result with an identity that stays the same across backups. */
public record TrainingRecord(String id, long date, Training.Plan plan, Training.Finish finish,
                             long durationMs, int cameraCount, int draftCount, int confirmedCount,
                             int trackingInterruptions) {
    public TrainingRecord {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(finish);
        if (!UUID.fromString(id).toString().equals(id)
                || date < 0 || durationMs < 0
                || !validCount(cameraCount) || !validCount(draftCount) || !validCount(confirmedCount)
                || cameraCount > draftCount || trackingInterruptions < 0) {
            throw new IllegalArgumentException("训练记录数据无效");
        }
        if (plan.mode() == Training.Mode.TIMED && durationMs > plan.seconds() * 1000L) {
            throw new IllegalArgumentException("限时训练时长无效");
        }
        if (finish == Training.Finish.TIME
                && (plan.mode() != Training.Mode.TIMED || durationMs != plan.seconds() * 1000L)) {
            throw new IllegalArgumentException("限时完成记录无效");
        }
        if (finish == Training.Finish.TARGET
                && (plan.mode() != Training.Mode.TARGET || draftCount < plan.goal())) {
            throw new IllegalArgumentException("目标完成记录无效");
        }
    }

    public Training.Verdict verdict() {
        return plan.verdict(finish, confirmedCount);
    }

    private static boolean validCount(int count) {
        return count >= 0 && count <= Training.MAX_REPS;
    }
}
