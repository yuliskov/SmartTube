package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * Where the segment of each SABR media request began, as its media header said, in the player's time: put when its chunk loaded (see
 * DefaultSabrChunkSource#onChunkLoadCompleted), taken by the app with the load's completion, which the player tells after. A chunk's
 * own times are guessed when it's asked for (the end of the segment before: a video's first is 0:00 whatever the position), and the app's
 * start record tells where each track's first segment began (1K88X8R9 #1: a live seek's audio began 4.9 s past its target, and whether a
 * video segment was skipped wasn't known). By the request's URL, unique by its request number (rn). No Android dependency.
 */
public final class SabrSegmentTimes {
    /**
     * Kept, the oldest dropped past it: one not taken (e.g. its completion told to no one) doesn't pile up
     */
    @VisibleForTesting
    static final int MAX_REQUESTS = 16;
    private static final LinkedHashMap<String, Long> sStartMs = new LinkedHashMap<>();

    private SabrSegmentTimes() {
    }

    /**
     * @param startMs where its segment began in the player's time, ignored when negative
     */
    static synchronized void put(@Nullable String requestUrl, long startMs) {
        if (requestUrl == null || startMs < 0) {
            return;
        }

        sStartMs.put(requestUrl, startMs);
        Iterator<String> oldest = sStartMs.keySet().iterator();

        while (sStartMs.size() > MAX_REQUESTS && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    /**
     * Where the request's segment began in the player's time, -1 for not known (not a SABR media request, or no segment came). Taken:
     * asked again, -1.
     */
    public static synchronized long take(@Nullable String requestUrl) {
        Long startMs = requestUrl != null ? sStartMs.remove(requestUrl) : null;

        return startMs != null ? startMs : -1;
    }

    @VisibleForTesting
    public static synchronized void clearForTesting() {
        sStartMs.clear();
    }
}
