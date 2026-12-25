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

    private static void dropForSeconds(OutputFpsLimiter limiter, int seconds, int dropsPerSecond) {
        for (int i = 0; i < seconds * dropsPerSecond; i++) {
            limiter.onDropped(1, i * 1_000L / dropsPerSecond);
        }
    }

    @Test
    public void capsAt60() {
        assertEquals(60, play(new OutputFpsLimiter(), 60, 2), 1);
        assertEquals(60, play(new OutputFpsLimiter(), 60, 1.5f), 1);
        assertEquals(60, play(new OutputFpsLimiter(), 60, 1.25f), 1);
    }

    @Test
    public void keepsAllFramesBelowCap() {
        assertEquals(60, play(new OutputFpsLimiter(), 30, 2), 0.1f);
        assertEquals(60, play(new OutputFpsLimiter(), 60, 1), 0.1f);
    }

    @Test
    public void stepsDownOnSustainedDrops() {
        OutputFpsLimiter limiter = new OutputFpsLimiter();
        dropForSeconds(limiter, 10, 20);
        assertEquals(OutputFpsLimiter.MIN_FPS, limiter.getFps(), 0);
        assertEquals(45, play(limiter, 60, 2), 1);
    }

    @Test
    public void ignoresShortBurstAndRareDrops() {
        OutputFpsLimiter limiter = new OutputFpsLimiter();
        limiter.onDropped(100, 0);
        dropForSeconds(limiter, 60, 2);
        assertEquals(OutputFpsLimiter.MAX_FPS, limiter.getFps(), 0);
    }

    @Test
    public void seekBackIsNotSkipped() {
        OutputFpsLimiter limiter = new OutputFpsLimiter();
        limiter.onOutput(60_000_000, 2);
        assertFalse(limiter.shouldSkip(10_000_000, 2));
    }
}
