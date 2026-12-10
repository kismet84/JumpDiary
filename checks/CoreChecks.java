import com.jumpdiary.app.core.CameraPause;
import com.jumpdiary.app.core.FootTracker;
import com.jumpdiary.app.core.JumpDetector;
import com.jumpdiary.app.core.PracticeCountdown;
import com.jumpdiary.app.core.Training;
import com.jumpdiary.app.core.TrainingBackup;
import com.jumpdiary.app.core.TrainingFeedback;
import com.jumpdiary.app.core.TrainingFeedback.Cue;
import com.jumpdiary.app.core.TrainingRecord;
import com.jumpdiary.app.core.TrainingTrends;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

public final class CoreChecks {
    private static int assertions;

    public static void main(String[] args) throws IOException {
        timedWindowAndQualification();
        manualAndCameraCounts();
        goalEndsExactlyOnce();
        interruptionsPreserveResults();
        completeJumpCycleCountsOnlyOnce();
        missingFramesAndSingleFootStayUncounted();
        countdownJumpCannotLeakIntoSession();
        lowHopsAfterInitialHighHops();
        fastHopsWithSparseFramesAndDrift();
        stationaryNoiseAndSingleFootDoNotCount();
        soloStartBeforeSteppingIntoFrame();
        countdownWaitsAgainAfterLeavingFrame();
        blocksStartWithoutReadyFrameAtZero();
        cancellationAndManualStart();
        voiceTimingAndTargetMilestones();
        trackingLossAndRecoveryAreDebounced();
        backupRoundTripPreservesCorrectedRecords();
        malformedBackupIsRejectedBeforeRestore();
        comparableTrendsExcludeIncompleteAndMismatchedRuns();
        fiveSecondsOutOfFrameFreezesAndResumesWholeSession();
        returningEarlyResetsTheAbsenceTimer();
        missingFramesAndShortTimedSessionsUseTheirDeadlines();
        feetOnlyTrackingCountsTwoFootBouncesWithoutABody();
        feetOnlyTrackingRejectsEmptyFramesAndSingleFootMotion();
        spokenStartCountdownHasFiveSteps();
        System.out.println("Passed " + assertions + " assertions across 25 scenarios.");
    }

    private static void timedWindowAndQualification() {
        var plan = new Training.Plan(Training.Mode.TIMED, 60, 100);
        var session = new Training.Session(plan, 1000);
        session.addRep(999, true);
        session.addRep(1000, true);
        session.addRep(60_999, true);
        session.addRep(61_000, true);
        session.tick(60_999);
        check(session.result() == null, "timer remains active before its deadline");
        session.tick(61_001);
        check(session.result().cameraCount() == 2, "landing window includes start and excludes deadline");
        check(session.result().durationMs() == 60_000, "timer records the configured duration");
        check(plan.verdict(session.result().reason(), 99) == Training.Verdict.MISSED, "99 is below goal");
        check(plan.verdict(session.result().reason(), 100) == Training.Verdict.PASSED, "100 meets goal");
        var withoutGoal = new Training.Plan(Training.Mode.TIMED, 30, 0);
        check(withoutGoal.verdict(Training.Finish.TIME, 0) == Training.Verdict.RECORDED,
                "a timed run with no minimum only records its result");
    }

    private static void manualAndCameraCounts() {
        var plan = new Training.Plan(Training.Mode.FREE, 0, 0);
        var session = new Training.Session(plan, 0);
        session.addRep(200, true);
        session.addRep(500, false);
        session.tick(10_000);
        check(session.result() == null, "free jump never times out");
        session.stop(15_000, false);
        check(session.result().cameraCount() == 1, "human taps never become machine counts");
        check(session.result().draftCount() == 2, "both count sources are included");
        check(plan.verdict(session.result().reason(), 2) == Training.Verdict.RECORDED, "free jump has no result goal");
    }

    private static void goalEndsExactlyOnce() {
        var plan = new Training.Plan(Training.Mode.TARGET, 0, 2);
        var session = new Training.Session(plan, 0);
        session.addRep(400, true);
        session.addRep(800, true);
        session.addRep(900, true);
        session.stop(1200, false);
        check(session.result().reason() == Training.Finish.TARGET, "goal closes the session");
        check(session.result().draftCount() == 2, "late frames don't change a closed session");
        check(session.result().durationMs() == 800, "goal uses the qualifying landing time");
        check(plan.verdict(Training.Finish.TARGET, 1) == Training.Verdict.MISSED,
                "correcting an AI overcount changes the verdict");
        check(plan.verdict(Training.Finish.STOPPED, 1) == Training.Verdict.MISSED,
                "a target stopped early keeps its result and remains below goal");
    }

    private static void interruptionsPreserveResults() {
        var plan = new Training.Plan(Training.Mode.TIMED, 60, 1);
        var session = new Training.Session(plan, 0);
        session.addRep(500, true);
        session.stop(1200, true);
        check(session.result().draftCount() == 1, "interruptions keep accrued reps");
        check(plan.verdict(session.result().reason(), 1) == Training.Verdict.INCOMPLETE,
                "an interrupted timed run does not meet the full duration");
    }

    private static void completeJumpCycleCountsOnlyOnce() {
        var detector = calibratedDetector();
        check(!detector.accept(sample(520, .36f, .75f, .75f)).counted(), "takeoff is not a rep");
        check(!detector.accept(sample(580, .35f, .72f, .73f)).counted(), "apex is not a rep");
        check(detector.accept(sample(640, .40f, .80f, .80f)).counted(), "first landing counts");
        check(!detector.accept(sample(640, .40f, .80f, .80f)).counted(), "duplicate frame is ignored");
        check(!detector.accept(sample(700, .40f, .80f, .80f)).counted(), "standing adds nothing");
        check(!detector.accept(sample(770, .35f, .74f, .74f)).counted(), "second ascent is not a rep");
        check(detector.accept(sample(870, .40f, .80f, .80f)).counted(), "second landing also counts");
    }

    private static void missingFramesAndSingleFootStayUncounted() {
        var detector = calibratedDetector();
        detector.accept(sample(520, .38f, .76f, .80f));
        check(!detector.accept(sample(630, .40f, .80f, .80f)).counted(), "one foot stays on the ground");
        detector.accept(sample(680, .36f, .74f, .75f));
        var afterGap = detector.accept(sample(1010, .40f, .80f, .80f));
        check(afterGap.ready() && !afterGap.counted(), "a jump started before a long frame gap is ignored");
        detector.accept(sample(1090, .36f, .74f, .75f));
        check(detector.accept(sample(1180, .40f, .80f, .80f)).counted(), "the next full jump after the gap counts");
    }

    private static void countdownJumpCannotLeakIntoSession() {
        var detector = calibratedDetector();
        detector.accept(sample(520, .36f, .74f, .75f));
        detector.beginCounting();
        check(!detector.accept(sample(690, .40f, .80f, .80f)).counted(), "pre-start takeoff is ignored");
    }

    private static void lowHopsAfterInitialHighHops() {
        int counted = replay(108, 320, 40, .2f, false);
        System.out.println("Replay with 108 cycles in the generated trajectory: " + counted);
        check(counted == 108, "low hops keep counting after the first high hops");
    }

    private static void fastHopsWithSparseFramesAndDrift() {
        int counted = replay(54, 300, 65, .15f, true);
        System.out.println("Sparse replay with 54 cycles and framing drift: " + counted);
        check(counted >= 51 && counted <= 54, "sparse frames and small framing drift do not stop the counter");
    }

    private static int replay(int reps, int periodMs, int stepMs, float scale, boolean addDrift) {
        var detector = new JumpDetector();
        int counted = 0;
        for (int time = 0; time <= 500 + reps * periodMs + stepMs; time += stepMs) {
            int active = Math.max(0, time - 500);
            int rep = active / periodMs;
            double phase = (double) (active % periodMs) / periodMs;
            float pulse = phase < .55 && rep < reps ? (float) Math.sin(phase * Math.PI / .55) : 0f;
            float drift = addDrift ? .017f * Math.min(1f, active / (float) (reps * periodMs)) : 0f;
            float lift = pulse * scale * (rep < 5 ? .17f : .083f);
            var frame = new JumpDetector.Sample(time, .42f - .48f * lift - drift,
                    .80f - lift - drift, .80f - .97f * lift - drift, scale);
            if (detector.accept(frame).counted()) {
                counted++;
            }
        }
        return counted;
    }

    private static void stationaryNoiseAndSingleFootDoNotCount() {
        var detector = calibratedDetector();
        int counted = 0;
        for (int time = 500; time <= 6500; time += 40) {
            float jitter = .002f * (float) Math.sin(time * .18);
            float oneFoot = (float) Math.max(0, .033f * Math.sin(time * .025));
            if (detector.accept(sample(time, .40f + jitter,
                    .80f - oneFoot + jitter, .80f - jitter)).counted()) {
                counted++;
            }
        }
        check(counted == 0, "jitter and one-foot lifts do not count as two-foot jumps");
    }

    private static void soloStartBeforeSteppingIntoFrame() {
        var start = new PracticeCountdown();
        check(start.update(100, true) == PracticeCountdown.WAITING, "the user can arm the start with an empty frame");
        start.onFrame(300, false);
        check(start.update(310, true) == PracticeCountdown.WAITING, "being in the frame without a ready pose does not start the timer");
        start.onFrame(620, true);
        check(start.update(650, true) == 5650, "a ready pose automatically schedules the full five seconds");
        for (int t = 730; t <= 5650; t += 100) {
            start.onFrame(t, true);
            check(start.update(t, true) == 5650, "continued readiness keeps the original deadline");
        }
        check(start.update(5650, true) == 5650, "starts on the scheduled time without a second tap");
    }

    private static void countdownWaitsAgainAfterLeavingFrame() {
        var start = new PracticeCountdown();
        start.onFrame(100, true);
        check(start.update(120, true) == 5120, "starts the countdown right away if the user is already ready");
        start.onFrame(250, false);
        check(start.update(420, true) == 5120, "a short detection gap doesn't restart the countdown");
        check(start.update(551, true) == PracticeCountdown.WAITING, "a sustained absence returns to waiting");
        start.onFrame(1700, true);
        start.onFrame(1650, false);
        check(start.update(1720, true) == 6720, "re-entry starts a fresh countdown and ignores older frames");
    }

    private static void blocksStartWithoutReadyFrameAtZero() {
        var start = new PracticeCountdown();
        start.onFrame(1000, true);
        check(start.update(1000, true) == 6000, "sets a five-second deadline");
        start.onFrame(5840, true);
        start.onFrame(5950, false);
        check(start.update(5980, true) == 6000, "tolerates a last-minute transient up to the deadline");
        check(start.update(6000, true) == PracticeCountdown.WAITING, "does not start practice on an empty frame");
        start.onFrame(6110, true);
        check(start.update(6120, true) == 11120, "automatically re-arms when a new pose is ready");
    }

    private static void cancellationAndManualStart() {
        var start = new PracticeCountdown();
        check(start.update(200, false) == 5200, "manual mode starts the countdown without pose tracking");
        start.cancel();
        check(start.update(1000, false) == 6000, "cancel clears the prior countdown");
        check(start.update(6000, false) == 6000, "manual mode can begin without camera frames");
    }

    private static void voiceTimingAndTargetMilestones() {
        var timing = new TrainingFeedback(new Training.Plan(Training.Mode.TIMED, 60, 0));
        check(timing.update(0, 0, 0, false, true).milestone() == null, "no early ten-second announcement");
        check(timing.update(50_000, 50_000, 80, false, true).milestone() == Cue.TEN_SECONDS, "ten seconds announced");
        check(timing.update(50_050, 50_050, 80, false, true).milestone() == null, "ten seconds only announced once");
        check(timing.update(57_000, 57_000, 90, false, true).milestone() == Cue.THREE, "three announced");
        check(timing.update(58_000, 58_000, 91, false, true).milestone() == Cue.TWO, "two announced");
        check(timing.update(59_000, 59_000, 92, false, true).milestone() == Cue.ONE, "one announced");
        check(TrainingFeedback.completion(Training.Finish.TIME) == Cue.TIME_DONE, "completion says time is up");
        var target = new TrainingFeedback(new Training.Plan(Training.Mode.TARGET, 0, 100));
        check(target.update(10_000, 10_000, 89, false, true).milestone() == null, "target waits for the tenth remaining rep");
        check(target.update(10_500, 10_500, 90, false, true).milestone() == Cue.TEN_REPS, "ten reps remaining announced");
        check(target.update(10_550, 10_550, 90, false, true).milestone() == null, "target announcement is one-shot");
        check(TrainingFeedback.completion(Training.Finish.TARGET) == Cue.TARGET_REACHED, "goal completion is announced");
        check(TrainingFeedback.completion(Training.Finish.STOPPED) == null, "early stop does not announce completion");
    }

    private static void trackingLossAndRecoveryAreDebounced() {
        var feedback = new TrainingFeedback(new Training.Plan(Training.Mode.FREE, 0, 0));
        feedback.update(0, 0, 3, true, false);
        check(feedback.update(999, 999, 3, true, false).tracking() == null, "brief detection failure is quiet");
        check(feedback.update(1000, 1000, 3, true, false).tracking() == Cue.RETURN_TO_FRAME, "sustained loss prompts a return");
        check(feedback.update(1600, 1600, 3, true, false).tracking() == null, "same interruption prompts only once");
        check(feedback.interruptions() == 1 && feedback.trackingInterrupted(), "one confirmed interruption is retained");
        feedback.update(2000, 2000, 3, true, true);
        check(feedback.update(2180, 2180, 3, true, false).tracking() == null, "a single good pose does not trigger recovery");
        feedback.update(2300, 2300, 3, true, true);
        check(feedback.update(2550, 2550, 4, true, true).tracking() == Cue.CONTINUE, "stable tracking prompts the user to continue");
        check(feedback.update(2660, 2660, 4, true, true).tracking() == null && !feedback.trackingInterrupted(),
                "recovery prompts only once");
        feedback.update(3000, 3000, 4, true, false);
        feedback.update(4000, 4000, 4, true, false);
        check(feedback.update(4200, 4200, 5, false, false).tracking() == null && feedback.interruptions() == 2,
                "switching to manual mode preserves past interruptions without camera prompts");
    }

    private static void backupRoundTripPreservesCorrectedRecords() throws IOException {
        var records = List.of(record(1, 1000, new Training.Plan(Training.Mode.TIMED, 60, 100),
                        Training.Finish.TIME, 60_000, 102, 102, 98, 2),
                record(2, 2000, new Training.Plan(Training.Mode.TARGET, 0, 100),
                        Training.Finish.TARGET, 52_250, 0, 100, 101, 0));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        TrainingBackup.write(output, records);
        var restored = TrainingBackup.read(new ByteArrayInputStream(output.toByteArray()));
        check(records.equals(restored), "backup restores IDs, timing, corrections and interruption counts exactly");
        String withBom = "\ufeff" + output.toString(StandardCharsets.UTF_8);
        check(records.equals(TrainingBackup.read(new ByteArrayInputStream(withBom.getBytes(StandardCharsets.UTF_8)))),
                "UTF-8 CSV with a byte order mark is supported");
    }

    private static void malformedBackupIsRejectedBeforeRestore() throws IOException {
        var entry = record(3, 3000, new Training.Plan(Training.Mode.FREE, 0, 0),
                Training.Finish.STOPPED, 1230, 5, 5, 4, 0);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        TrainingBackup.write(output, List.of(entry));
        String valid = output.toString(StandardCharsets.UTF_8);
        check(rejectedBackup(valid.replace("JumpDiaryBackup,1", "JumpDiaryBackup,2")), "unknown schema is rejected");
        check(rejectedBackup(valid + "malformed,row\n"), "a bad last row prevents a partial import");
        check(rejectedBackup(valid.replace(",FREE,", ",TARGET,")), "invalid training combinations are rejected");
    }

    private static void comparableTrendsExcludeIncompleteAndMismatchedRuns() {
        var sixty = new Training.Plan(Training.Mode.TIMED, 60, 0);
        var thirty = new Training.Plan(Training.Mode.TIMED, 30, 0);
        var hundred = new Training.Plan(Training.Mode.TARGET, 0, 100);
        var fifty = new Training.Plan(Training.Mode.TARGET, 0, 50);
        var earlier = record(1, 1000, sixty, Training.Finish.TIME, 60_000, 99, 99, 97, 1);
        var latest = record(2, 10000, sixty, Training.Finish.TIME, 60_000, 108, 108, 109, 0);
        var goal = record(3, 15000, hundred, Training.Finish.TARGET, 50_980, 100, 100, 100, 0);
        var records = List.of(latest, goal, earlier,
                record(4, 12000, sixty, Training.Finish.STOPPED, 31_000, 50, 50, 51, 0),
                record(5, 11000, thirty, Training.Finish.TIME, 30_000, 40, 40, 40, 0),
                record(6, 16000, hundred, Training.Finish.TARGET, 43_020, 100, 100, 96, 0),
                record(7, 17000, fifty, Training.Finish.TARGET, 24_240, 50, 50, 50, 0));
        check(TrainingTrends.recent(records, TrainingTrends.SIXTY_SECONDS, 12).equals(List.of(earlier, latest)),
                "minute trends use confirmed scores in chronological order and only complete 60-second runs");
        check(TrainingTrends.recent(records, TrainingTrends.SIXTY_SECONDS, 1).equals(List.of(latest)), "only the most recent matching results are selected");
        check(TrainingTrends.recent(records, new TrainingTrends.Series(Training.Mode.TARGET, 100), 12).equals(List.of(goal)),
                "target trends exclude another target and results corrected below the goal");
        var halfMinute = new TrainingTrends.Series(Training.Mode.TIMED, 30);
        check(TrainingTrends.recent(records, halfMinute, 12).equals(List.of(records.get(4))),
                "30-second scores have their own trend");
        check(TrainingTrends.choices(records).equals(List.of(TrainingTrends.SIXTY_SECONDS, halfMinute,
                new TrainingTrends.Series(Training.Mode.TARGET, 50), new TrainingTrends.Series(Training.Mode.TARGET, 100))),
                "trend choices are unique and both dimensions can be selected");
    }

    private static boolean rejectedBackup(String content) {
        try {
            TrainingBackup.read(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
            return false;
        } catch (IOException invalid) {
            return true;
        }
    }

    private static TrainingRecord record(int id, long date, Training.Plan plan, Training.Finish finish,
                                         long duration, int camera, int draft, int confirmed, int interruptions) {
        return new TrainingRecord(new UUID(0L, id).toString(), date, plan, finish,
                duration, camera, draft, confirmed, interruptions);
    }

    private static void fiveSecondsOutOfFrameFreezesAndResumesWholeSession() {
        var session = new Training.Session(new Training.Plan(Training.Mode.TIMED, 12, 0), 1000);
        var camera = new CameraPause(1000);
        camera.onFrame(session, 1550, true, true);
        session.addRep(1590, true);
        camera.onFrame(session, 2000, false, false);
        camera.update(session, 6999);
        check(!session.isPaused(), "the timer runs until the full five-second absence");
        camera.update(session, 7000);
        check(session.isPaused() && session.elapsed(9000) == 6000,
                "after five seconds the clock holds exactly at the pause boundary");
        session.addRep(8400, true);
        check(session.count() == 1 && session.deadline() == Long.MAX_VALUE,
                "paused sessions reject repetitions and cannot expire");
        camera.onFrame(session, 9000, true, true);
        camera.onFrame(session, 9249, true, true);
        check(session.isPaused(), "the timer waits for stable recognition on return");
        camera.onFrame(session, 9250, true, true);
        check(!session.isPaused() && session.deadline() == 15250, "resumes from the remaining active duration");
        session.addRep(9249, true);
        session.addRep(9400, true);
        session.tick(15250);
        check(session.result().durationMs() == 12000 && session.result().cameraCount() == 2,
                "only active time and current-segment repetitions are saved");
    }

    private static void returningEarlyResetsTheAbsenceTimer() {
        var session = new Training.Session(new Training.Plan(Training.Mode.FREE, 0, 0), 0);
        var camera = new CameraPause(0);
        camera.onFrame(session, 200, false, false);
        camera.onFrame(session, 4900, true, true);
        camera.onFrame(session, 5000, false, false);
        camera.update(session, 9999);
        check(!session.isPaused(), "independent absences are not added together");
        camera.update(session, 10000);
        check(session.isPaused() && session.elapsed(12000) == 10000, "second absence pauses at its own five seconds");
        session.stop(12500, false);
        check(session.result().durationMs() == 10000, "ending while paused excludes only the paused period");
    }

    private static void missingFramesAndShortTimedSessionsUseTheirDeadlines() {
        var target = new Training.Session(new Training.Plan(Training.Mode.TARGET, 0, 2), 0);
        var camera = new CameraPause(0);
        camera.onFrame(target, 400, true, true);
        target.addRep(800, true);
        camera.update(target, 6050);
        check(target.isPaused() && target.elapsed(8000) == 6050, "stalled camera stream also freezes the timer");
        camera.onFrame(target, 7000, true, true);
        camera.onFrame(target, 7250, true, true);
        target.addRep(7650, true);
        check(target.result().reason() == Training.Finish.TARGET && target.result().durationMs() == 6450,
                "target completion reports only time before pause and after resume");
        var shortRun = new Training.Session(new Training.Plan(Training.Mode.TIMED, 4, 0), 0);
        var shortCamera = new CameraPause(0);
        shortCamera.onFrame(shortRun, 300, false, false);
        shortCamera.update(shortRun, 5300);
        check(shortRun.result().reason() == Training.Finish.TIME && !shortRun.isPaused(),
                "a timed goal that completed before the five-second boundary remains complete");
    }

    private static void feetOnlyTrackingCountsTwoFootBouncesWithoutABody() {
        var tracker = new FootTracker();
        for (int t = 0; t <= 420; t += 35) {
            check(!tracker.accept(feetImage(false, false, 0, 0, 0), t).visible(),
                    "the empty scene does not report feet");
        }
        FootTracker.Frame frame = null;
        for (int t = 455; t <= 875; t += 35) {
            frame = tracker.accept(feetImage(true, true, 0, 0, 0), t);
        }
        check(frame != null && frame.visible() && frame.observation().ready(),
                "two stable feet alone qualify for camera readiness");
        tracker.beginCounting();
        int count = 0;
        int t = 910;
        for (int rep = 0; rep < 24; rep++) {
            for (int lift : new int[]{0, 2, 4, 5, 4, 1, 0, 0}) {
                if (tracker.accept(feetImage(true, true, lift, lift, rep >= 12 ? 16 : 0), t)
                        .observation().counted()) {
                    count++;
                }
                t += 35;
            }
        }
        check(count == 24, "24 lower-frame-only jumps count correctly, including a brightness change");
    }

    private static void feetOnlyTrackingRejectsEmptyFramesAndSingleFootMotion() {
        var tracker = new FootTracker();
        tracker.accept(feetImage(false, false, 0, 0, 0), 0);
        check(!tracker.accept(feetImage(true, false, 0, 0, 0), 500).visible(), "one foot does not qualify");
        for (int t = 550; t <= 1000; t += 50) {
            tracker.accept(feetImage(true, true, 0, 0, 0), t);
        }
        int t = 1050;
        for (int lift : new int[]{0, 2, 5, 4, 1, 0}) {
            var frame = tracker.accept(feetImage(true, true, 0, lift, 0), t);
            check(!frame.observation().counted(), "moving only one foot does not count");
            t += 45;
        }
        check(!tracker.accept(feetImage(false, false, 0, 0, 12), t).visible(),
                "leaving the two guides can trigger the camera absence timer");
    }

    private static void spokenStartCountdownHasFiveSteps() {
        check(List.of(TrainingFeedback.countdown(5), TrainingFeedback.countdown(4),
                        TrainingFeedback.countdown(3), TrainingFeedback.countdown(2), TrainingFeedback.countdown(1))
                        .equals(List.of(Cue.FIVE, Cue.FOUR, Cue.THREE, Cue.TWO, Cue.ONE)),
                "all five countdown cues are selected in order");
        var shortPractice = new TrainingFeedback(new Training.Plan(Training.Mode.TIMED, 10, 0));
        check(shortPractice.update(6000, 0, 0, false, true).milestone() == null,
                "initial ten-second duration does not interrupt the spoken start");
    }

    private static byte[] feetImage(boolean left, boolean right, int leftLift, int rightLift, int ambient) {
        byte[] image = new byte[FootTracker.HEIGHT * FootTracker.WIDTH];
        Arrays.fill(image, (byte) (142 + ambient));
        if (left) drawShoe(image, 14, 80 - leftLift, 55 + ambient);
        if (right) drawShoe(image, 45, 80 - rightLift, 62 + ambient);
        return image;
    }

    private static void drawShoe(byte[] image, int x, int bottom, int luma) {
        for (int y = bottom - 8; y <= bottom; y++) {
            Arrays.fill(image, y * FootTracker.WIDTH + x, y * FootTracker.WIDTH + x + 12, (byte) luma);
        }
    }

    private static JumpDetector calibratedDetector() {
        var detector = new JumpDetector();
        for (int time = 0; time <= 450; time += 50) {
            detector.accept(sample(time, .40f, .80f, .80f));
        }
        return detector;
    }

    private static JumpDetector.Sample sample(long time, float hip, float left, float right) {
        return new JumpDetector.Sample(time, hip, left, right, .20f);
    }

    private static void check(boolean condition, String description) {
        assertions++;
        if (!condition) {
            throw new AssertionError(description);
        }
    }
}
