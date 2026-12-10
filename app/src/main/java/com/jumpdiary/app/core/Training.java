package com.jumpdiary.app.core;

/** Rules shared by the live timer, result editor and saved history. */
public final class Training {
    public static final int MAX_REPS = 99_999;

    public enum Mode {
        TIMED("限时跳"), FREE("自由跳"), TARGET("目标次数");

        public final String title;

        Mode(String title) {
            this.title = title;
        }
    }

    public enum Finish {
        TIME, TARGET, STOPPED, INTERRUPTED
    }

    public enum Verdict {
        PASSED("已达标"), MISSED("未达目标"), INCOMPLETE("限时训练未完成"), RECORDED("已记录");

        public final String title;

        Verdict(String title) {
            this.title = title;
        }
    }

    public record Plan(Mode mode, int seconds, int goal) {
        public Plan {
            boolean invalid = switch (mode) {
                case TIMED -> seconds < 1 || seconds > 3600 || goal < 0 || goal > MAX_REPS;
                case FREE -> seconds != 0 || goal != 0;
                case TARGET -> seconds != 0 || goal < 1 || goal > MAX_REPS;
            };
            if (invalid) {
                throw new IllegalArgumentException("训练时长或目标无效");
            }
        }

        public Verdict verdict(Finish reason, int confirmedCount) {
            if (mode == Mode.TIMED && reason != Finish.TIME) {
                return Verdict.INCOMPLETE;
            }
            if (goal == 0) {
                return Verdict.RECORDED;
            }
            return confirmedCount >= goal ? Verdict.PASSED : Verdict.MISSED;
        }
    }

    public record Result(Plan plan, Finish reason, long durationMs, int cameraCount, int draftCount) {}

    public static final class Session {
        private final Plan plan;
        private long runningSince;
        private long accumulatedMs;
        private boolean paused;
        private int cameraCount;
        private int totalCount;
        private Result result;

        public Session(Plan plan, long startedAt) {
            this.plan = plan;
            runningSince = startedAt;
        }

        public long elapsed(long now) {
            long elapsed = accumulatedMs + (paused ? 0L : Math.max(0L, now - runningSince));
            return plan.mode() == Mode.TIMED ? Math.min(elapsed, plan.seconds() * 1000L) : elapsed;
        }

        public long deadline() {
            return plan.mode() == Mode.TIMED && !paused
                    ? runningSince + plan.seconds() * 1000L - accumulatedMs
                    : Long.MAX_VALUE;
        }

        public boolean isPaused() {
            return paused;
        }

        public void pause(long time) {
            if (result != null || paused) {
                return;
            }
            if (time >= deadline()) {
                tick(time);
                return;
            }
            accumulatedMs = elapsed(time);
            runningSince = Math.max(runningSince, time);
            paused = true;
        }

        public void resume(long time) {
            if (result == null && paused && time >= runningSince) {
                runningSince = time;
                paused = false;
            }
        }

        public int count() {
            return totalCount;
        }

        public Result result() {
            return result;
        }

        /** The landing frame time is used for camera reps; touch time is used for manual reps. */
        public void addRep(long time, boolean fromCamera) {
            if (result != null || paused || time < runningSince || time >= deadline() || totalCount >= MAX_REPS) {
                return;
            }
            totalCount++;
            if (fromCamera) {
                cameraCount++;
            }
            if (plan.mode() == Mode.TARGET && totalCount >= plan.goal()) {
                finish(time, Finish.TARGET);
            }
        }

        public void tick(long now) {
            if (now >= deadline()) {
                finish(deadline(), Finish.TIME);
            }
        }

        public void stop(long now, boolean interrupted) {
            if (now >= deadline()) {
                tick(now);
            } else {
                finish(now, interrupted ? Finish.INTERRUPTED : Finish.STOPPED);
            }
        }

        private void finish(long now, Finish reason) {
            if (result == null) {
                result = new Result(plan, reason, elapsed(now), cameraCount, totalCount);
            }
        }
    }

    private Training() {}
}
