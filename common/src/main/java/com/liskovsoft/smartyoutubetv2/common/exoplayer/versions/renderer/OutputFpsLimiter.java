package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer;

/**
 * Caps on-screen fps when playing faster than 1x (e.g. 60fps video at 2x = 120fps).<br/>
 * Starts at {@link #MAX_FPS} (matches 60/120 Hz displays) and steps down to {@link #MIN_FPS} once the device keeps dropping frames.
 */
class OutputFpsLimiter {
    static final float MAX_FPS = 60;
    static final float MIN_FPS = 45; // 60 is borderline on Amlogic S905X4 at 2x
    private static final long WINDOW_MS = 1_000;
    private static final int BAD_WINDOW_DROPS = 6; // 10% of MAX_FPS
    private static final int MAX_BAD_WINDOWS = 6; // playback start alone gives up to 4 on Amlogic S905X4
    private static final long TIME_UNSET = Long.MIN_VALUE;
    private float mFps = MAX_FPS;
    private long mNextPtsUs = TIME_UNSET;
    private long mWindowStartMs = TIME_UNSET;
    private int mWindowDrops;
    private int mBadWindows;

    float getFps() {
        return mFps;
    }

    boolean shouldSkip(long ptsUs, float speed) {
        float intervalUs = getIntervalUs(speed);
        float earlyUs = mNextPtsUs - ptsUs;
        // 0.1: tolerate timestamp jitter. Much earlier than expected means a seek back.
        return speed > 1 && mNextPtsUs != TIME_UNSET && earlyUs > 0.1f * intervalUs && earlyUs <= intervalUs;
    }

    void onOutput(long ptsUs, float speed) {
        long intervalUs = (long) getIntervalUs(speed);
        boolean isReset = mNextPtsUs == TIME_UNSET || mNextPtsUs - ptsUs > intervalUs; // first frame or seek back
        // Advance from the schedule, not from the frame. Otherwise 75fps becomes 37.5fps instead of 60fps.
        // A late frame (e.g. after a gap left by the pre-decode dropping) lets the next one through.
        mNextPtsUs = (isReset ? ptsUs : Math.max(mNextPtsUs, ptsUs - intervalUs)) + intervalUs;
    }

    void onDropped(int count, long nowMs) {
        if (mWindowStartMs == TIME_UNSET || nowMs - mWindowStartMs >= WINDOW_MS) {
            boolean isPrevBad = mWindowDrops >= BAD_WINDOW_DROPS && nowMs - mWindowStartMs < 2 * WINDOW_MS;
            mBadWindows = isPrevBad ? mBadWindows : 0;
            mWindowStartMs = nowMs;
            mWindowDrops = 0;
        }

        boolean wasBad = mWindowDrops >= BAD_WINDOW_DROPS;
        mWindowDrops += count;

        if (!wasBad && mWindowDrops >= BAD_WINDOW_DROPS && ++mBadWindows >= MAX_BAD_WINDOWS) {
            mFps = MIN_FPS;
        }
    }

    private float getIntervalUs(float speed) {
        return 1_000_000 * speed / mFps;
    }
}
