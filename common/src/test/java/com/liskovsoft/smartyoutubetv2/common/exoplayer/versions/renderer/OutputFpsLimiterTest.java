package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class OutputFpsLimiterTest {
    /** Plays 10 real seconds and returns the average on-screen fps. */
    private static float play(OutputFpsLimiter limiter, float videoFps, float speed) {
        int shown = 0;
        int total = Math.round(videoFps * speed * 10);
        for (int i = 0; i < total; i++) {
            long ptsUs = (long) (i * 1_000_000d / videoFps);
            if (!limiter.shouldSkip(ptsUs, speed)) {
                limiter.onOutput(ptsUs, speed);
                shown++;
            }
        }
        return shown / 10f;
    }

    private static void dropForSeconds(OutputFpsLimiter limiter, long startMs, int seconds, int dropsPerSecond) {
        for (int i = 0; i < seconds * dropsPerSecond; i++) {
            limiter.onDropped(1, startMs + i * 1_000L / dropsPerSecond);
        }
    }

    private static OutputFpsLimiter steppedDown() {
        OutputFpsLimiter limiter = new OutputFpsLimiter(OutputFpsLimiter.AUTO);
        limiter.setSpeed(2, 0);
        dropForSeconds(limiter, 5_000, 10, 20);
        assertEquals(OutputFpsLimiter.MIN_FPS, limiter.getFps(), 0);
        return limiter;
    }

    @Test
    public void capsAt60() {
        assertEquals(60, play(new OutputFpsLimiter(OutputFpsLimiter.AUTO), 60, 2), 1);
        assertEquals(60, play(new OutputFpsLimiter(OutputFpsLimiter.AUTO), 60, 1.5f), 1);
        assertEquals(60, play(new OutputFpsLimiter(OutputFpsLimiter.AUTO), 60, 1.25f), 1);
    }

    @Test
    public void keepsAllFramesBelowCap() {
        assertEquals(60, play(new OutputFpsLimiter(OutputFpsLimiter.AUTO), 30, 2), 0.1f);
        assertEquals(60, play(new OutputFpsLimiter(OutputFpsLimiter.AUTO), 60, 1), 0.1f);
    }

    @Test
    public void stepsDownOnSustainedDrops() {
        assertEquals(45, play(steppedDown(), 60, 2), 1);
    }

    @Test
    public void ignoresStartBurstsAndRareDrops() {
        OutputFpsLimiter limiter = new OutputFpsLimiter(OutputFpsLimiter.AUTO);
        limiter.setSpeed(2, 0);
        dropForSeconds(limiter, 0, 9, 20); // 5 s of them are the start
        limiter.onDropped(100, 20_000);
        dropForSeconds(limiter, 30_000, 60, 2);
        assertEquals(OutputFpsLimiter.MAX_FPS, limiter.getFps(), 0);
    }

    @Test
    public void retriesMaxFpsLaterEachTime() {
        OutputFpsLimiter limiter = steppedDown();
        for (int i = 0; i < 5; i++) play(limiter, 60, 2); // 50 s
        assertEquals(OutputFpsLimiter.MIN_FPS, limiter.getFps(), 0);
        for (int i = 0; i < 2; i++) play(limiter, 60, 2);
        assertEquals(OutputFpsLimiter.MAX_FPS, limiter.getFps(), 0);

        dropForSeconds(limiter, 100_000, 10, 20);
        for (int i = 0; i < 10; i++) play(limiter, 60, 2); // 100 s
        assertEquals(OutputFpsLimiter.MIN_FPS, limiter.getFps(), 0);
    }

    @Test
    public void capSurvivesNextVideoButNotSpeedChange() {
        OutputFpsLimiter limiter = steppedDown();
        limiter.setSpeed(1, 20_000);
        limiter.onPositionReset(20_000);
        limiter.setSpeed(2, 20_100);
        assertEquals(OutputFpsLimiter.MIN_FPS, limiter.getFps(), 0);
        limiter.setSpeed(1.5f, 21_000);
        assertEquals(OutputFpsLimiter.MAX_FPS, limiter.getFps(), 0);
    }

    @Test
    public void fixedAndDisabledCapsIgnoreDrops() {
        for (int[] pair : new int[][] {{OutputFpsLimiter.OFF, 180}, {120, 120}, {60, 60}, {45, 45}, {30, 30}, {24, 24}}) {
            OutputFpsLimiter limiter = new OutputFpsLimiter(pair[0]);
            limiter.setSpeed(3, 0);
            dropForSeconds(limiter, 5_000, 10, 20);
            limiter.reset();
            assertEquals(pair[1], play(limiter, 60, 3), 1);
        }
    }

    @Test
    public void seekBackIsNotSkipped() {
        OutputFpsLimiter limiter = new OutputFpsLimiter(OutputFpsLimiter.AUTO);
        limiter.onOutput(60_000_000, 2);
        assertFalse(limiter.shouldSkip(10_000_000, 2));
    }
}
