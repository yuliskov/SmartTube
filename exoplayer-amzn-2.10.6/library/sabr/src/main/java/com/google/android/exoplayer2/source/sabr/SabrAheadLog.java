package com.google.android.exoplayer2.source.sabr;

import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What the playback asked for beside the player's own requests, for the app's diagnostics: the blocks an edge was made to cache (see
 * SabrCacheWarmer), and the responses asked for ahead (see SabrVodPrefetcher). ZD2DGF9V's start and V69CZSBF's stall (66 of the warmer's
 * threads alive) couldn't tell whether they helped the player or slowed it. Of the last playback begun.
 */
public final class SabrAheadLog {
    private static volatile Requests sWarmed = new Requests();
    private static volatile Requests sPrefetched = new Requests();

    /**
     * The requests of one kind
     */
    public static final class Requests {
        private final Set<String> hosts = new LinkedHashSet<>();
        private long startMs = -1;
        private long lastMs = -1;
        private int askedCount;
        private int answeredCount;
        private int openCount;
        private long bytes;
        private long waitMs;

        synchronized void onAsked(@Nullable String host) {
            long nowMs = SystemClock.elapsedRealtime();
            startMs = startMs < 0 ? nowMs : startMs;
            lastMs = nowMs;
            askedCount++;
            openCount++;

            if (host != null) {
                hosts.add(host);
            }
        }

        synchronized void onBytes(long count) {
            bytes += count;
        }

        /**
         * @param waitMs how long it took
         */
        synchronized void onEnded(boolean isAnswered, long waitMs) {
            lastMs = SystemClock.elapsedRealtime();
            openCount--;

            if (isAnswered) {
                answeredCount++;
                this.waitMs += waitMs;
            }
        }

        /**
         * When the first one was made (see SystemClock#elapsedRealtime), -1 for none
         */
        public synchronized long getStartMs() {
            return startMs;
        }

        /**
         * When the last one was made or ended
         */
        public synchronized long getLastMs() {
            return lastMs;
        }

        public synchronized int getAskedCount() {
            return askedCount;
        }

        public synchronized int getAnsweredCount() {
            return answeredCount;
        }

        /**
         * Not answered yet
         */
        public synchronized int getOpenCount() {
            return openCount;
        }

        /**
         * Of the blocks, what the edges were made to cache; of the responses, what came
         */
        public synchronized long getBytes() {
            return bytes;
        }

        /**
         * How long an answered one took on average, -1 for none
         */
        public synchronized long getAverageMs() {
            return answeredCount > 0 ? waitMs / answeredCount : -1;
        }

        /**
         * The servers they were asked of, in the order first asked
         */
        public synchronized List<String> getHosts() {
            return new ArrayList<>(hosts);
        }
    }

    private SabrAheadLog() {
    }

    /**
     * Another playback, or the same one loaded again
     */
    static void reset() {
        sWarmed = new Requests();
        sPrefetched = new Requests();
    }

    /**
     * The blocks the edges were made to cache (see SabrCacheWarmer)
     */
    public static Requests getWarmed() {
        return sWarmed;
    }

    /**
     * The responses asked for ahead (see SabrVodPrefetcher)
     */
    public static Requests getPrefetched() {
        return sPrefetched;
    }
}
