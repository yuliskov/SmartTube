package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer;

import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;

/**
 * Caps on-screen fps when playing faster than 1x (e.g. 60fps video at 2x = 120fps).<br/>
 * Starts at {@link #MAX_FPS} (matches 60/120 Hz displays), steps down to {@link #MIN_FPS} while the device keeps dropping frames
 * and tries {@link #MAX_FPS} again later. The user can also set a fixed cap or turn it off.
 */
class OutputFpsLimiter {
    static final int AUTO = PlayerTweaksData.SPEED_FPS_LIMIT_AUTO;
    static final int OFF = PlayerTweaksData.SPEED_FPS_LIMIT_OFF;
    static final float MAX_FPS = 60;
    static final float MIN_FPS = 45; // 60 is borderline on Amlogic S905X4 at 2x
    private static final long WINDOW_MS = 1_000;
    private static final int BAD_WINDOW_DROPS = 6; // 10% of MAX_FPS
    private static final int MAX_BAD_WINDOWS = 6;
    private static final long GRACE_MS = 5_000; // drops after start, seek or speed change are normal
    // Counted in frames, not in time, to not run while paused
    private static final int RETRY_FRAMES = (int) MIN_FPS * 60; // 1 min
    private static final int MAX_RETRY_FRAMES = RETRY_FRAMES * 8;
    private static final long TIME_UNSET = Long.MIN_VALUE;
    private final boolean mIsAuto;
    private float mFps;
    private long mNextPtsUs = TIME_UNSET;
    private long mWindowStartMs = TIME_UNSET;
    private int mWindowDrops;
    private int mBadWindows;
    private long mGraceUntilMs = TIME_UNSET;
    private float mSpeed;
    private float mLastFastSpeed;
    private int mRetryFrames = RETRY_FRAMES;
    private int mFramesToRetry;

    /** @param fpsLimit {@link #AUTO}, {@link #OFF} or a fixed fps */
    OutputFpsLimiter(int fpsLimit) {
        mIsAuto = fpsLimit == AUTO;
        mFps = mIsAuto ? MAX_FPS : fpsLimit == OFF ? Float.MAX_VALUE : fpsLimit;
    }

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

        if (mIsAuto && speed > 1 && mFps < MAX_FPS && --mFramesToRetry <= 0) {
            mFps = MAX_FPS;
            mBadWindows = 0;
        }
    }

    void reset() {
        if (!mIsAuto) {
            return;
        }

        mFps = MAX_FPS;
        mRetryFrames = RETRY_FRAMES;
        mBadWindows = 0;
    }

    /** Start or seek. The cap is kept. */
    void onPositionReset(long nowMs) {
        mGraceUntilMs = nowMs + GRACE_MS;
    }

    void setSpeed(float speed, long nowMs) {
        if (speed == mSpeed) {
            return;
        }

        mSpeed = speed;

        // The cap survives 1x: speed is reset for a moment between videos
        if (speed > 1) {
            mGraceUntilMs = nowMs + GRACE_MS;

            if (speed != mLastFastSpeed) {
                mLastFastSpeed = speed;
                reset();
            }
        }
    }

    void onDropped(int count, long nowMs) {
        if (!mIsAuto || nowMs < mGraceUntilMs || mFps == MIN_FPS) {
            return;
        }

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
            mFramesToRetry = mRetryFrames;
            mRetryFrames = Math.min(mRetryFrames * 2, MAX_RETRY_FRAMES);
        }
    }

    private float getIntervalUs(float speed) {
        return 1_000_000 * speed / mFps;
    }
}
