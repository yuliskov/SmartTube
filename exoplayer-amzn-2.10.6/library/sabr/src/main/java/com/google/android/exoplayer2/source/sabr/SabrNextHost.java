package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;

/**
 * Moves a SABR stream to its next host (see SabrManifest#maybeUseNextCdn) for a request of it that had no answer, not even its headers,
 * and that a data source sends again before the engine's timeouts (the app's SabrInitRetryDataSource). Given to the data source by the
 * chunk source whose requests it makes (see DefaultSabrChunkSource).
 */
public interface SabrNextHost {
    /**
     * On the load's thread. The stream's next requests go to the host it moves to, the other track's too.
     *
     * @param unansweredUrl the URL of the request that had no answer
     * @return the request's URL on the host the stream moved to; null when it didn't move (no validated network, no other host, a URL
     * the stream doesn't know): it's sent again where it was
     */
    @Nullable
    String moveToNextHost(String unansweredUrl);

    /**
     * As #moveToNextHost, for a host that answered but was slow to connect to: not from the last one back to the first
     */
    @Nullable
    default String leaveSlowHost(String slowUrl) {
        return moveToNextHost(slowUrl);
    }

    /**
     * The request has no answer on the host the stream moved to either: it goes on where the other track's loads come from, when that's
     * another one (see SabrManifest#followAnsweringTrack). On the load's thread.
     *
     * @return the request's URL there, null for no such host
     */
    @Nullable
    default String followAnsweringTrack() {
        return null;
    }

    /**
     * The request that #moveToNextHost moved the stream for was answered after all, before the one sent again was: the stream goes back
     * to its host. On the load's thread.
     *
     * @param answeredUrl the URL given to #moveToNextHost
     */
    default void returnToHost(String answeredUrl) {
    }

    /**
     * On the load's thread. The request's headers came, and its body doesn't in a while: the server fetches it, it hadn't cached it (see
     * SabrCacheWarmer). On a slow connection the body comes with the headers.
     */
    default void onBodyHeld() {
    }

    /**
     * A data source that sends a request with no answer again
     */
    interface Receiver {
        /**
         * @param nextHost of the stream whose requests it makes, null for none: sent again where they were
         */
        void setNextHost(@Nullable SabrNextHost nextHost);
    }
}
