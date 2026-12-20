package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;

/**
 * Asks for a new session of a SABR stream whose requests crawl on host after host (see SabrManifest#requestSessionRenewal), and tells
 * which session a request was made with. Given to the data source by the chunk source whose requests it makes (see
 * DefaultSabrChunkSource), as SabrNextHost is.
 */
public interface SabrSessionRenewal {
    /**
     * Of the session the stream's next requests are made with: one more each time a new one is swapped in. On any thread.
     */
    int getSessionId();

    /**
     * Of the session the request being loaded was made with. On the load's thread.
     */
    int getRequestSessionId();

    /**
     * A new session is asked for, and swapped in when it comes while the player plays what it buffered. The requests go on with this one
     * meanwhile. On the load's thread.
     *
     * @param requestSessionId of the session the crawling request was made with (see #getRequestSessionId)
     * @return whether one was asked for
     */
    boolean renewSession(int requestSessionId);

    /**
     * A data source that ends a crawling request (the app's CrawlCutDataSource)
     */
    interface Receiver {
        /**
         * @param renewal of the stream whose requests it makes, null for none (e.g. a live stream's)
         */
        void setSessionRenewal(@Nullable SabrSessionRenewal renewal);
    }
}
