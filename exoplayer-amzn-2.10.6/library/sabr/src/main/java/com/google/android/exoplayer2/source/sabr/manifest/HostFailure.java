package com.google.android.exoplayer2.source.sabr.manifest;

/**
 * Why a stream's host is left (see SabrManifest#maybeUseNextCdn)
 */
public enum HostFailure {
    /**
     * A request failed before a byte of its answer came: no connection, or none that answers
     */
    CONNECTION,
    /**
     * The network or the server said at once that it can't be connected to ("no route to host", "connection refused"): asked again, it
     * says so again (see SabrCdnSelector#UNREACHABLE_KEEP_MS)
     */
    UNREACHABLE,
    /**
     * A request has no answer yet, and is sent again on another host while it's still waited for (see SabrNextHost#moveToNextHost)
     */
    UNANSWERED,
    /**
     * It answers, slowly: it was slow to connect to, or a response stood still or crawled
     */
    SLOW
}
