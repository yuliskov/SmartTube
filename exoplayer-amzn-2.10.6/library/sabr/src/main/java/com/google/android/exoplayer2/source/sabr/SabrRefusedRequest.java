package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The last requests SABR's media server refused with HTTP 401 or 403 (see DefaultSabrChunkSource#onChunkLoadError): what it asked for
 * and how old its session was, kept with the error it came as. A SabrProtocolError carries them itself (see
 * SabrProtocolError#setRequest), a response code can't: the app finds them by the error the player fails with. WVE7ZKDD #1, #2: a 403
 * on a rewind 87 s into the session, and whether the seek or a server change drew it couldn't be told.
 */
public final class SabrRefusedRequest {
    /**
     * The tracks' refusals come together (SGGRGQBK #3: the video and the audio init 403 within 3 ms): the one the player's error is
     * of isn't always the last, and the error told nothing of its request. The last few are kept.
     */
    private static final int MAX_KEPT = 4;
    private static final ArrayDeque<SabrRefusedRequest> sKept = new ArrayDeque<>();

    private final InvalidResponseCodeException error;
    /**
     * What it asked for (see SabrManifest#describeRequest), null when not known
     */
    @Nullable public final String request;
    /**
     * How long before the session in use had been swapped in (see SabrManifest#getSessionAgeMs), -1 for the stream's first one
     */
    public final long sessionAgeMs;

    /**
     * The poToken it carried, null for none: whether there was one, and its age, are told, never the token. KQJRZY6Y #4, #7: TV's first
     * requests of two videos refused with an empty 403 right after another had played on it, and nothing told whether they had one.
     */
    @Nullable public final String poToken;

    private SabrRefusedRequest(InvalidResponseCodeException error, @Nullable String request, long sessionAgeMs, @Nullable String poToken) {
        this.error = error;
        this.request = request;
        this.sessionAgeMs = sessionAgeMs;
        this.poToken = poToken;
    }

    @VisibleForTesting
    static void onLoadError(Throwable error, @Nullable String request, long sessionAgeMs) {
        onLoadError(error, request, sessionAgeMs, null);
    }

    /**
     * A load of the track failed: kept when its server refused it
     */
    static void onLoadError(Throwable error, @Nullable String request, long sessionAgeMs, @Nullable String poToken) {
        InvalidResponseCodeException refusal = findRefusal(error);

        if (refusal != null) {
            synchronized (sKept) {
                sKept.addLast(new SabrRefusedRequest(refusal, request, sessionAgeMs, poToken));

                while (sKept.size() > MAX_KEPT) {
                    sKept.removeFirst();
                }
            }
        }
    }

    /**
     * Of the refusal the error is, or came from: null when it's none, or none of the last ones kept
     */
    @Nullable
    public static SabrRefusedRequest of(@Nullable Throwable error) {
        List<SabrRefusedRequest> kept;

        synchronized (sKept) {
            kept = new ArrayList<>(sKept);
        }

        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            for (int i = kept.size() - 1; i >= 0; i--) {
                if (cause == kept.get(i).error) {
                    return kept.get(i);
                }
            }

            if (cause.getCause() == cause) {
                break;
            }
        }

        return null;
    }

    @Nullable
    private static InvalidResponseCodeException findRefusal(@Nullable Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof InvalidResponseCodeException) {
                int code = ((InvalidResponseCodeException) cause).responseCode;
                return code == 401 || code == 403 ? (InvalidResponseCodeException) cause : null;
            }

            if (cause.getCause() == cause) {
                break;
            }
        }

        return null;
    }

    /**
     * For the tests: none kept
     */
    public static void resetForTesting() {
        synchronized (sKept) {
            sKept.clear();
        }
    }
}
