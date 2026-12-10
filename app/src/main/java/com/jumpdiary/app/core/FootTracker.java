package com.jumpdiary.app.core;

import java.util.Arrays;

/**
 * Measures both shoe soles against a stationary, empty view of the two placement guides.
 * It uses only the luma image of the feet and does not require upper-body landmarks.
 */
public final class FootTracker {
    public static final int WIDTH = 72;
    public static final int HEIGHT = 96;
    public static final int LEFT_START = 7;
    public static final int LEFT_END = 34;
    public static final int RIGHT_START = 38;
    public static final int RIGHT_END = 65;
    public static final int TOP = 44;
    public static final int BOTTOM = 91;

    private static final long SCENE_SETTLE_MS = 400L;
    private static final int LUMA_THRESHOLD = 19;
    private static final int MIN_FOOT_PIXELS = 16;
    private static final float FOOT_FRAME_SCALE = .28f;

    private final int[] brightnessHistogram = new int[511];
    private byte[] reference;
    private byte[] changingScene;
    private long sceneSince;
    private JumpDetector bounce = new JumpDetector();

    public record Frame(boolean visible, JumpDetector.Observation observation) {}

    private static final Frame NO_FEET = new Frame(false, new JumpDetector.Observation(false, false));

    public Frame accept(byte[] luma, long time) {
        if (luma.length != WIDTH * HEIGHT) {
            throw new IllegalArgumentException("画面大小无效");
        }
        if (reference == null) {
            setReference(luma, time);
            return NO_FEET;
        }
        int offset = estimateBrightnessOffset(luma);
        if (sceneChanged(luma, offset)) {
            rebaseWhenStable(luma, time);
            return NO_FEET;
        }
        changingScene = null;
        if (time - sceneSince < SCENE_SETTLE_MS) {
            return NO_FEET;
        }
        int left = soleRow(luma, offset, LEFT_START, LEFT_END);
        int right = soleRow(luma, offset, RIGHT_START, RIGHT_END);
        if (left < 0 || right < 0) {
            return NO_FEET;
        }

        float leftY = left / (float) HEIGHT;
        float rightY = right / (float) HEIGHT;
        // The midpoint of the soles replaces hip motion for the feet-only bounce detector.
        JumpDetector.Sample sample =
                new JumpDetector.Sample(time, (leftY + rightY) / 2f, leftY, rightY, FOOT_FRAME_SCALE);
        return new Frame(true, bounce.accept(sample));
    }

    public void beginCounting() {
        bounce.beginCounting();
    }

    private void setReference(byte[] luma, long time) {
        reference = luma.clone();
        sceneSince = time;
        changingScene = null;
        bounce = new JumpDetector();
    }

    private int soleRow(byte[] luma, int offset, int from, int to) {
        int sole = -1;
        int pixels = 0;
        int occupiedRows = 0;
        for (int y = BOTTOM - 1; y >= TOP; y--) {
            int count = 0;
            for (int x = from + 1; x < to - 1; x++) {
                int index = y * WIDTH + x;
                if (changed(luma, index, offset)
                        && (changed(luma, index - 1, offset) || changed(luma, index + 1, offset))) {
                    count++;
                }
            }
            if (count >= 3) {
                occupiedRows++;
                pixels += count;
                if (sole < 0 && pixels >= 7) {
                    sole = y;
                }
            }
        }
        int area = (to - from) * (BOTTOM - TOP);
        return pixels >= MIN_FOOT_PIXELS && pixels < area * .60f && occupiedRows >= 3 ? sole : -1;
    }

    private int estimateBrightnessOffset(byte[] luma) {
        Arrays.fill(brightnessHistogram, 0);
        int samples = 0;
        for (int y = 0; y < HEIGHT; y += 3) {
            for (int x = 0; x < WIDTH; x += 3) {
                if (outsideGuides(x, y)) {
                    int i = y * WIDTH + x;
                    brightnessHistogram[difference(luma, reference, i) + 255]++;
                    samples++;
                }
            }
        }
        int half = samples / 2;
        for (int i = 0; i < brightnessHistogram.length; i++) {
            half -= brightnessHistogram[i];
            if (half < 0) {
                return i - 255;
            }
        }
        return 0;
    }

    private boolean sceneChanged(byte[] luma, int offset) {
        int samples = 0;
        int altered = 0;
        for (int y = 0; y < HEIGHT; y += 4) {
            for (int x = 0; x < WIDTH; x += 4) {
                if (outsideGuides(x, y)) {
                    samples++;
                    if (changed(luma, y * WIDTH + x, offset)) {
                        altered++;
                    }
                }
            }
        }
        return altered > samples * .38f;
    }

    private void rebaseWhenStable(byte[] luma, long time) {
        if (changingScene != null) {
            int motion = 0;
            for (int i = 0; i < luma.length; i += 7) {
                if (Math.abs(difference(luma, changingScene, i)) > LUMA_THRESHOLD) {
                    motion++;
                }
            }
            if (motion < luma.length / 84) {
                if (time - sceneSince >= SCENE_SETTLE_MS) {
                    setReference(luma, time);
                }
                return;
            }
        }
        changingScene = luma.clone();
        sceneSince = time;
    }

    private boolean changed(byte[] luma, int index, int offset) {
        return Math.abs(difference(luma, reference, index) - offset) >= LUMA_THRESHOLD;
    }

    private static int difference(byte[] a, byte[] b, int i) {
        return (a[i] & 255) - (b[i] & 255);
    }

    private static boolean outsideGuides(int x, int y) {
        return y >= BOTTOM || x < LEFT_START || x >= RIGHT_END;
    }
}
