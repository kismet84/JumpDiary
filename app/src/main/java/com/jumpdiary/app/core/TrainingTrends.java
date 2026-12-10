package com.jumpdiary.app.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

public final class TrainingTrends {
    public record Series(Training.Mode mode, int value) {
        public boolean timed() {
            return mode == Training.Mode.TIMED;
        }

        public String title() {
            return timed() ? value + " 秒跳绳次数" : "跳满 " + value + " 下的用时";
        }

        boolean includes(TrainingRecord entry) {
            return timed() ? isCompleteTimed(entry, value) : isCompletedTarget(entry, value);
        }
    }

    public static final Series SIXTY_SECONDS = new Series(Training.Mode.TIMED, 60);

    private static boolean isCompleteTimed(TrainingRecord entry, int seconds) {
        return entry.plan().mode() == Training.Mode.TIMED && entry.plan().seconds() == seconds
                && entry.finish() == Training.Finish.TIME;
    }

    public static boolean isCompleteMinute(TrainingRecord entry) {
        return isCompleteTimed(entry, SIXTY_SECONDS.value());
    }

    public static boolean isCompletedTarget(TrainingRecord entry, int goal) {
        return entry.plan().mode() == Training.Mode.TARGET && entry.plan().goal() == goal
                && entry.finish() == Training.Finish.TARGET && entry.confirmedCount() >= goal;
    }

    public static List<Series> choices(List<TrainingRecord> records) {
        TreeSet<Integer> seconds = new TreeSet<>();
        TreeSet<Integer> targets = new TreeSet<>();
        for (TrainingRecord record : records) {
            switch (record.plan().mode()) {
                case TIMED -> seconds.add(record.plan().seconds());
                case TARGET -> targets.add(record.plan().goal());
                case FREE -> { }
            }
        }
        List<Series> choices = new ArrayList<>();
        choices.add(SIXTY_SECONDS);
        seconds.remove(SIXTY_SECONDS.value());
        for (int value : seconds) {
            choices.add(new Series(Training.Mode.TIMED, value));
        }
        for (int value : targets) {
            choices.add(new Series(Training.Mode.TARGET, value));
        }
        return choices;
    }

    /** Returns the most recent comparable results in chronological order. */
    public static List<TrainingRecord> recent(List<TrainingRecord> records, Series series, int limit) {
        List<TrainingRecord> matches = new ArrayList<>();
        for (TrainingRecord record : records) {
            if (series.includes(record)) {
                matches.add(record);
            }
        }
        matches.sort(Comparator.comparingLong(TrainingRecord::date).thenComparing(TrainingRecord::id));
        return new ArrayList<>(matches.subList(Math.max(0, matches.size() - limit), matches.size()));
    }

    private TrainingTrends() {}
}
