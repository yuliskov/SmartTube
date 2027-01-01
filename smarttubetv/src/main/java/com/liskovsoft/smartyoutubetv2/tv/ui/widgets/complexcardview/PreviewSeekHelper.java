package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview;

import android.view.KeyEvent;

/**
 * Seek arithmetic for the inline card video preview (FF/REW keys). No Android state, unit-testable.
 */
public final class PreviewSeekHelper {
    /** One physical FF/REW press moves the preview by this amount. */
    public static final long STEP_MS = 10_000;
    /**
     * Forward seeks stop this far before the end. Reaching the end would fire the player's
     * "playback ended" logic (for the embed player: close the preview or load the next queued item),
     * which a seek key must never trigger.
     */
    public static final long END_GUARD_MS = 1_000;
    /** Returned when the seek must not happen. */
    public static final long NO_SEEK = -1;

    private PreviewSeekHelper() {
    }

    public static boolean isSeekKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    public static long deltaFor(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? STEP_MS : -STEP_MS;
    }

    /**
     * @param positionMs current position, negative = unknown
     * @param durationMs duration, negative or zero = unknown (e.g. still loading, C.TIME_UNSET mapped to -1)
     * @param deltaMs    signed seek amount
     * @return target position, or {@link #NO_SEEK} when nothing should be done
     */
    public static long computeTarget(long positionMs, long durationMs, long deltaMs) {
        if (positionMs < 0 || deltaMs == 0) {
            return NO_SEEK;
        }

        boolean durationKnown = durationMs > 0;

        if (deltaMs > 0) {
            // Never seek forward blindly: the end is unknown.
            if (!durationKnown) {
                return NO_SEEK;
            }
            long maxTarget = Math.max(0, durationMs - END_GUARD_MS);
            if (positionMs >= maxTarget) {
                return NO_SEEK;
            }
            // Overflow-safe: positionMs < maxTarget, so compare the remaining room instead of adding first
            return deltaMs >= maxTarget - positionMs ? maxTarget : positionMs + deltaMs;
        }

        // Backward: 0 is always a valid floor, even when the duration is unknown.
        long start = durationKnown ? Math.min(positionMs, durationMs) : positionMs;
        if (start == 0) {
            return NO_SEEK;
        }
        return -deltaMs >= start ? 0 : start + deltaMs;
    }
}
