package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import org.junit.Test;

import static com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SponsorBlockController.isShortSegment;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SponsorBlockControllerTest {
    @Test
    public void firstPollDoesNotShortenSegmentAtMinimum() {
        // The next segment starts 250 ms after a skip and is first seen 750 ms into playback.
        assertFalse(isShortSegment(5_000, 4_250, 5_000, 1f));
        assertFalse(isShortSegment(5_000, 3_250, 5_000, 2f));
        assertTrue(isShortSegment(4_999, 4_250, 5_000, 1f));
    }

    @Test
    public void lateSeekKeepsRemainingTimeCheck() {
        assertTrue(isShortSegment(5_000, 1, 5_000, 3f));
        assertTrue(isShortSegment(2_000, 1_500, 2_000, 2f));
        assertFalse(isShortSegment(2_000, 1_500, 2_000, 1f));
        assertFalse(isShortSegment(500, 100, 0, 1f));
    }
}
