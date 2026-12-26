package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview;

import static com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview.PreviewSeekHelper.NO_SEEK;
import static com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview.PreviewSeekHelper.computeTarget;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;

import org.junit.Test;

public class PreviewSeekHelperTest {
    private static final long MIN = 60_000;

    @Test
    public void forwardAndBackwardMoveByTenSeconds() {
        assertEquals(40_000, computeTarget(30_000, 10 * MIN, 10_000));
        assertEquals(20_000, computeTarget(30_000, 10 * MIN, -10_000));
    }

    @Test
    public void backwardClampsToZero() {
        assertEquals(0, computeTarget(4_000, 10 * MIN, -10_000));
        assertEquals(NO_SEEK, computeTarget(0, 10 * MIN, -10_000));
    }

    @Test
    public void forwardStopsBeforeTheEnd() {
        long d = 10 * MIN;
        assertEquals(d - PreviewSeekHelper.END_GUARD_MS, computeTarget(d - 5_000, d, 10_000));
        assertEquals(NO_SEEK, computeTarget(d - PreviewSeekHelper.END_GUARD_MS, d, 10_000));
        assertEquals(NO_SEEK, computeTarget(d, d, 10_000));
        assertEquals(NO_SEEK, computeTarget(d + 200, d, 10_000)); // position may slightly exceed duration
    }

    @Test
    public void unknownDurationBlocksForwardOnly() {
        assertEquals(NO_SEEK, computeTarget(30_000, -1, 10_000));
        assertEquals(NO_SEEK, computeTarget(30_000, 0, 10_000));
        assertEquals(20_000, computeTarget(30_000, -1, -10_000));
    }

    @Test
    public void unknownPositionNeverSeeks() {
        assertEquals(NO_SEEK, computeTarget(-1, 10 * MIN, 10_000));
        assertEquals(NO_SEEK, computeTarget(-1, 10 * MIN, -10_000));
    }

    @Test
    public void positionPastDurationRewindsFromDuration() {
        long d = 10 * MIN;
        assertEquals(d - 10_000, computeTarget(d + 200, d, -10_000));
    }

    @Test
    public void shortVideos() {
        assertEquals(NO_SEEK, computeTarget(0, 500, 10_000)); // shorter than the end guard
        assertEquals(2_000, computeTarget(500, 3_000, 10_000));
    }

    @Test
    public void noOverflowOnHugeValues() {
        assertEquals(Long.MAX_VALUE - PreviewSeekHelper.END_GUARD_MS,
                computeTarget(Long.MAX_VALUE - 5_000, Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(0, computeTarget(5_000, Long.MAX_VALUE, Long.MIN_VALUE + 1));
    }

    @Test
    public void keyMapping() {
        assertTrue(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD));
        assertTrue(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_MEDIA_REWIND));
        assertFalse(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_DPAD_LEFT));
        assertFalse(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_DPAD_RIGHT));
        assertFalse(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_DPAD_CENTER));
        assertFalse(PreviewSeekHelper.isSeekKey(KeyEvent.KEYCODE_BACK));
        assertEquals(10_000, PreviewSeekHelper.deltaFor(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD));
        assertEquals(-10_000, PreviewSeekHelper.deltaFor(KeyEvent.KEYCODE_MEDIA_REWIND));
    }
}
