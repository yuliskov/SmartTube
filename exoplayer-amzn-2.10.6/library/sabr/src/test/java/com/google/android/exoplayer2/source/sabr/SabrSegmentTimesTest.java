package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Test;

/**
 * 1K88X8R9 #1: a live seek's audio began 4.9 s past its target, and the chunks' own times, guessed when asked for, couldn't tell whether a
 * video segment was skipped. Each request's segment start, as its media header said, is taken once with its load's completion.
 */
public class SabrSegmentTimesTest {
    private static final String URL = "https://rr1---sn-a.googlevideo.com/videoplayback?sabr=1&rn=";

    @After
    public void tearDown() {
        SabrSegmentTimes.clearForTesting();
    }

    @Test
    public void aRequestsSegmentStartIsTakenOnce() {
        SabrSegmentTimes.put(URL + 3, 652_000);

        assertEquals(-1, SabrSegmentTimes.take(URL + 4));
        assertEquals(652_000, SabrSegmentTimes.take(URL + 3));
        assertEquals(-1, SabrSegmentTimes.take(URL + 3));
        assertEquals(-1, SabrSegmentTimes.take(null));
    }

    @Test
    public void noneKeptForAStartNotKnownOrNoRequest() {
        SabrSegmentTimes.put(URL + 3, -1);
        SabrSegmentTimes.put(null, 5_000);

        assertEquals(-1, SabrSegmentTimes.take(URL + 3));
    }

    /**
     * One not taken (its completion told to no one) doesn't pile up: the oldest go past the most
     */
    @Test
    public void theOldestAreDroppedPastTheMost() {
        for (int i = 0; i <= SabrSegmentTimes.MAX_REQUESTS; i++) {
            SabrSegmentTimes.put(URL + i, i * 5_000L);
        }

        assertEquals(-1, SabrSegmentTimes.take(URL + 0));
        assertEquals(5_000, SabrSegmentTimes.take(URL + 1));
    }
}
