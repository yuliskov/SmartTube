package com.liskovsoft.smartyoutubetv2.common.exoplayer;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.liskovsoft.googlecommon.common.helpers.ConnectionErrors;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The read timeout of the media's requests, fitted to the path. Short at first, so a request that hangs at a start is tried again before
 * the long buffering's 20 s (see ExoMediaSourceFactory#SABR_READ_TIMEOUT_MS). After a request timed out, or an answer came at half the
 * short limit or later, the requests get the long one for KEEP_MS: 8NH2G7GE's start took 57 s on a slow path, four answers cut at 4.0 s
 * where the next ones came at 3.8-4.0 s, each retry paying another 2-8 s connect. The SABR init retry's wait goes by the answers' times
 * too (see #getInitRetryMs): the China paths' answers came in 2-3 s, and the 2.5 s retry sent each init twice. Not a timeout of a
 * connection never made (its connect or TLS handshake): a path that blocks some handshakes lets a new connection through, and a longer
 * wait only makes each blocked one cost 12 s (see #onError).
 */
public final class AdaptiveReadTimeout {
    /**
     * The long limit, of a slow path
     */
    public static final int STRETCHED_MS = 12_000;
    /**
     * After the last slow answer or timeout, the requests get the long limit this long
     */
    @VisibleForTesting
    static final long KEEP_MS = 5 * 60 * 1_000;
    /**
     * The answers' times the SABR init retry goes by (see #getInitRetryMs)
     */
    private static final int MAX_OPENS = 8;
    private static final long MAX_INIT_RETRY_MS = 8_000;
    private static final ArrayDeque<Long> sOpenMs = new ArrayDeque<>();
    /**
     * After a first try cut short answered before the try sent again (see #onInitRetryTooSoon), the first tries are waited for longer
     * this long
     */
    @VisibleForTesting
    static final long INIT_RETRY_FLOOR_KEEP_MS = 10 * 60 * 1_000;
    /**
     * The wait such an answer asked for (see #onInitRetryTooSoon), and the elapsed realtime of the last one, -1 for none
     */
    private static long sInitRetryFloorMs;
    private static long sInitRetryFloorAtMs = -1;
    /**
     * A media request's connection this slow to connect, or slower, is a slow path's (see #onConnected): half the short limit
     */
    @VisibleForTesting
    static final long SLOW_CONNECT_MS = 2_000;
    /**
     * The line's speed taken with no response of it yet (see #isInitReadToEnd)
     */
    private static final long UNKNOWN_LINE_KBPS = 5_000;
    /**
     * The elapsed realtime of the last slow answer or timeout, -1 for none
     */
    private static long sSlowAtMs = -1;
    /**
     * The elapsed realtime of the last slow connect (see #onConnected), -1 for none
     */
    private static long sSlowConnectAtMs = -1;
    @VisibleForTesting
    static Clock sClock = SystemClock::elapsedRealtime;
    /**
     * Of the OkHttp call opening on this thread (see Connections' listener): false from its start, or a connect of its, till its request
     * is sent, true once it is (a connection was made, and its answer is waited for). Null for a source whose engine tells neither (Cronet,
     * the default one): its timeout is read from the exception (see #isConnectionNotMade).
     */
    private static final ThreadLocal<Boolean> sIsSent = new ThreadLocal<>();
    /**
     * Where a timeout before the connection was made came (see #getTimeoutPhase)
     */
    public static final String TIMEOUT_CONNECT = "connect";
    public static final String TIMEOUT_TLS = "TLS handshake";

    @VisibleForTesting
    interface Clock {
        long now();
    }

    private AdaptiveReadTimeout() {
    }

    /**
     * Requests get the long limit now
     */
    public static synchronized boolean isStretched() {
        return sSlowAtMs >= 0 && sClock.now() - sSlowAtMs <= KEEP_MS;
    }

    /**
     * A request's answer (its headers) came this long after it was made, with the short limit given
     */
    static synchronized void onOpened(long openMs, int shortLimitMs) {
        sOpenMs.addLast(openMs);

        if (sOpenMs.size() > MAX_OPENS) {
            sOpenMs.removeFirst();
        }

        if (openMs >= shortLimitMs / 2) {
            sSlowAtMs = sClock.now();
        }
    }

    /**
     * A request timed out waiting for its answer or its body, on a connection that was made
     */
    static synchronized void onTimedOut() {
        sSlowAtMs = sClock.now();
    }

    /**
     * An OkHttp call began on this thread, or began a connect: its request isn't sent yet (see Connections' listener)
     */
    public static void onCallConnecting() {
        sIsSent.set(Boolean.FALSE);
    }

    /**
     * The OkHttp call's request was sent on its connection: what's waited for from now is its answer (see Connections' listener)
     */
    public static void onRequestSent() {
        sIsSent.set(Boolean.TRUE);
    }

    /**
     * The timeout came before a connection was made: a connect or a TLS handshake that never finished. Of the OkHttp calls, the listener
     * tells (see #sIsSent). Of the default engine's, its exception: "connect timed out", or a read timeout thrown inside the TLS handshake.
     * 6F45BBA7: 14 handshakes timed out at 12.0-12.3 s under the long limit, where each one that went through took 61-493 ms; 7GQ6ESED's
     * starts took 9.1 s under the short limit and 30-38 s under the long one, on the same network minutes apart; 02RM5P3H 6.7 s and 35 s.
     *
     * @param isSent the listener's (see #sIsSent), null for an engine that tells nothing
     */
    @VisibleForTesting
    static boolean isConnectionNotMade(IOException e, @Nullable Boolean isSent) {
        if (isSent != null) {
            return !isSent;
        }

        return getTimeoutPhase(e) != null;
    }

    /**
     * Of a timeout before its connection was made, as its exception tells it: TIMEOUT_CONNECT ("connect timed out", or one thrown in the
     * socket's connect), TIMEOUT_TLS (a read timeout thrown in the TLS handshake). Null for another timeout (its answer's, its body's),
     * and for an error that isn't one.
     */
    @Nullable
    public static String getTimeoutPhase(IOException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                String message = cause.getMessage();

                if (message != null && (message.startsWith("connect timed out") || message.startsWith("failed to connect"))) {
                    return TIMEOUT_CONNECT;
                }

                for (StackTraceElement frame : cause.getStackTrace()) {
                    String method = frame.getMethodName();

                    if (method.contains("Handshake") || method.equals("connectTls")) {
                        return TIMEOUT_TLS;
                    }

                    if (method.equals("connectSocket")) {
                        return TIMEOUT_CONNECT;
                    }
                }
            }

            if (cause.getCause() == cause) {
                break;
            }
        }

        return null;
    }

    /**
     * A media request's connection connected this long after its first address was tried (see Connections): SLOW_CONNECT_MS or more is a
     * slow path's, and the requests after it get the long limit. Z6EFKABX 17:05:09: connects of 2.8-4.2 s at a start, then three answers
     * cut at 4.0 s, each opened before the first of them timed out, which alone gave the long limit.
     */
    public static synchronized void onConnected(long connectMs) {
        if (connectMs >= SLOW_CONNECT_MS) {
            sSlowAtMs = sClock.now();
            sSlowConnectAtMs = sSlowAtMs;
        }
    }

    /**
     * A connection took SLOW_CONNECT_MS or more in the last KEEP_MS: a new one costs more than reading a segment (see
     * SabrExtractorInput#setInitReadPolicy)
     */
    public static synchronized boolean isConnectSlow() {
        return sSlowConnectAtMs >= 0 && sClock.now() - sSlowConnectAtMs <= KEEP_MS;
    }

    /**
     * How long a SABR init request's first try is waited for before it's sent again (see SabrInitRetryDataSource): the shortest given,
     * or twice the median of the last answers' times when that's longer, or what a first try that was cut too soon asked for lately
     * (see #onInitRetryTooSoon), MAX_INIT_RETRY_MS at most
     */
    public static synchronized long getInitRetryMs(long shortestMs) {
        long waitMs = shortestMs;

        if (!sOpenMs.isEmpty()) {
            List<Long> sorted = new ArrayList<>(sOpenMs);
            Collections.sort(sorted);
            long medianMs = sorted.get(sorted.size() / 2);
            waitMs = Math.max(waitMs, Math.min(MAX_INIT_RETRY_MS, medianMs * 2));
        }

        if (isInitRetryFloorKept()) {
            waitMs = Math.max(waitMs, sInitRetryFloorMs);
        }

        return waitMs;
    }

    /**
     * A first try that was sent again answered, before the try sent again did, this long after it was made: the path is slow, not
     * stuck, and its answers take about that. The first tries are waited for half as long again from now on, MAX_INIT_RETRY_MS at most,
     * for INIT_RETRY_FLOOR_KEEP_MS, so the next one that slow isn't sent twice. Before, no first try was cut short for 10 minutes after
     * it, and a request that then went unanswered waited the engine's whole timeout: WE0VWJ64 sat 8.0 s on one request four times
     * (12-12 14:36:22, 12-16 12:54:20, 12:55:02, 13:44:22), none sent again, and two inits that took 2.8 s weren't either.
     */
    static synchronized void onInitRetryTooSoon(long answeredMs) {
        long waitMs = Math.min(MAX_INIT_RETRY_MS, answeredMs + answeredMs / 2);

        // The longest asked for lately: a quicker answer after a slow one doesn't shorten it
        if (!isInitRetryFloorKept() || waitMs > sInitRetryFloorMs) {
            sInitRetryFloorMs = waitMs;
        }

        sInitRetryFloorAtMs = sClock.now();
    }

    /**
     * Under the class's lock
     */
    private static boolean isInitRetryFloorKept() {
        return sInitRetryFloorAtMs >= 0 && sClock.now() - sInitRetryFloorAtMs <= INIT_RETRY_FLOOR_KEEP_MS;
    }

    @VisibleForTesting
    public static synchronized void reset() {
        sOpenMs.clear();
        sSlowAtMs = -1;
        sSlowConnectAtMs = -1;
        sInitRetryFloorMs = 0;
        sInitRetryFloorAtMs = -1;
    }

    /**
     * Each request of a source opened with the short or the long limit, as the path's been lately
     *
     * @param shortSource of the short limit
     * @param longSource of STRETCHED_MS
     */
    public static DataSource.Factory wrap(DataSource.Factory shortSource, DataSource.Factory longSource, int shortLimitMs) {
        return () -> new Source(shortSource.createDataSource(), longSource.createDataSource(), shortLimitMs);
    }

    private static final class Source implements DataSource {
        private final DataSource mShort;
        private final DataSource mLong;
        private final int mShortLimitMs;
        @Nullable
        private DataSource mOpened;

        Source(DataSource shortSource, DataSource longSource, int shortLimitMs) {
            mShort = shortSource;
            mLong = longSource;
            mShortLimitMs = shortLimitMs;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            mShort.addTransferListener(transferListener);
            mLong.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            boolean isStretched = isStretched();
            DataSource source = isStretched ? mLong : mShort;
            mOpened = source;
            long startMs = sClock.now();
            sIsSent.set(null);

            try {
                long length = source.open(dataSpec);
                // With the long limit too: a slow answer says it's still needed
                onOpened(sClock.now() - startMs, mShortLimitMs);

                return length;
            } catch (IOException e) {
                onError(e, isConnectionNotMade(e, sIsSent.get()));
                throw e;
            } finally {
                sIsSent.remove();
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            DataSource source = mOpened;

            if (source == null) {
                throw new IOException("Not opened");
            }

            try {
                return source.read(buffer, offset, readLength);
            } catch (IOException e) {
                // Its body's: the connection was made
                onError(e, false);
                throw e;
            }
        }

        @Nullable
        @Override
        public Uri getUri() {
            DataSource source = mOpened;
            return source != null ? source.getUri() : null;
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            DataSource source = mOpened;
            return source != null ? source.getResponseHeaders() : Collections.emptyMap();
        }

        @Override
        public void close() throws IOException {
            DataSource source = mOpened;
            mOpened = null;

            if (source != null) {
                source.close();
            }
        }

        /**
         * @param isConnectionNotMade the timeout was its connect's or its TLS handshake's (see #isConnectionNotMade): the short limit stays
         */
        private static void onError(IOException e, boolean isConnectionNotMade) {
            if (!isConnectionNotMade && ConnectionErrors.TIMED_OUT.equals(ConnectionErrors.describe(e))) {
                onTimedOut();
            }
        }
    }
}
