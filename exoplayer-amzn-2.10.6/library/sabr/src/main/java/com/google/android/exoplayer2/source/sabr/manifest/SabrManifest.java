package com.google.android.exoplayer2.source.sabr.manifest;

import android.os.SystemClock;
import android.util.Base64;
import android.util.Pair;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.offline.FilterableManifest;
import com.google.android.exoplayer2.offline.StreamKey;
import com.google.android.exoplayer2.source.sabr.SabrDirectUrls;
import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;
import com.google.android.exoplayer2.source.sabr.SabrHeldStart;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrStreamError;
import com.google.android.exoplayer2.source.sabr.parser.misc.EnabledTrackTypes;
import com.google.android.exoplayer2.source.sabr.parser.misc.Utils;
import com.google.android.exoplayer2.source.sabr.parser.models.FormatSelector;
import com.google.android.exoplayer2.source.sabr.parser.models.SabrFormatMetadata;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.BufferedRange;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.ClientAbrState;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.TimeRange;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.VideoPlaybackAbrRequest;
import com.google.protobuf.ByteString;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Represents a SABR media presentation
 */
public class SabrManifest implements FilterableManifest<SabrManifest> {
    private static final String TAG = SabrManifest.class.getSimpleName();

    /**
     * The {@code availabilityStartTime} value in milliseconds since epoch, or {@link C#TIME_UNSET} if
     * not present.
     */
    public final long availabilityStartTimeMs;

    /**
     * The duration of the presentation in milliseconds, or {@link C#TIME_UNSET} if not applicable.
     */
    public final long durationMs;

    /**
     * The {@code minBufferTime} value in milliseconds, or {@link C#TIME_UNSET} if not present.
     */
    public final long minBufferTimeMs;

    /**
     * The {@code timeShiftBufferDepth} value in milliseconds, or {@link C#TIME_UNSET} if not
     * present.
     */
    public final long timeShiftBufferDepthMs;

    /**
     * The {@code suggestedPresentationDelay} value in milliseconds, or {@link C#TIME_UNSET} if not
     * present.
     */
    public final long suggestedPresentationDelayMs;

    /**
     * The {@code publishTime} value in milliseconds since epoch, or {@link C#TIME_UNSET} if
     * not present.
     */
    public final long publishTimeMs;

    public final List<Period> periods;

    /**
     * Whether the manifest has value "dynamic" for the {@code type} attribute.
     */
    public final boolean dynamic;

    /**
     * The {@code minimumUpdatePeriod} value in milliseconds, or {@link C#TIME_UNSET} if not
     * applicable.
     */
    public final long minUpdatePeriodMs;

    @Nullable public final String visitorCookie;

    /**
     * Of {@link #liveSegmentTargetDurationSec}: the stream isn't live
     */
    public static final int NOT_LIVE = -1;

    /**
     * A live stream's segment length (see SabrManifestParser), {@link #NOT_LIVE} for a video or a finished stream
     */
    public final int liveSegmentTargetDurationSec;
    /**
     * Of a live stream: its DVR is turned off (see isPinnedToLiveEdge)
     */
    private final boolean isLiveDvrDisabled;

    /**
     * A new session asked for (see requestSessionRefresh) and not given in this long: it failed
     */
    @VisibleForTesting
    static final long SESSION_REFRESH_TIMEOUT_MS = 30_000;
    /**
     * Asked for again this soon after a new session was swapped in: it didn't help
     */
    @VisibleForTesting
    static final long MIN_SESSION_LIFETIME_MS = 60_000;
    /**
     * A renewal for crawling requests (see requestSessionRenewal) isn't asked for again this soon: a line that slowed for good crawls
     * with every session, and each ask is a player request
     */
    @VisibleForTesting
    static final long MIN_RENEWAL_INTERVAL_MS = 2 * 60_000;

    private final String videoId;
    /**
     * The player answer's, as it gave it: its first session's (see SabrHeldStart)
     */
    @Nullable private final String signedUrl;
    /**
     * The streams' session: replaced when they're fetched again (see refreshSession, requestSessionRefresh)
     */
    private SabrCdnSelector cdnSelector;
    private volatile String videoPlaybackUstreamerConfig;
    /**
     * Decoded once for the session's requests (see getDecodedUstreamerConfig): each carries it. Null till the first one.
     */
    @Nullable private ByteString decodedUstreamerConfig;
    @Nullable private volatile SabrDirectUrls directUrls;
    private volatile String poToken;
    private final ClientInfo clientInfo;
    private final Map<Integer, SabrStream> sabrStreams;
    /**
     * The host each track's stream went back from last while the other track's stayed (see #maybeMoveBack), by the track's type
     */
    private final Map<Integer, String> movedBackHosts = new HashMap<>();
    private int sabrRequestNumber = -1;
    private final FormatSelector emptySelector;
    @Nullable private SessionRefresher sessionRefresher;
    /**
     * Of any track, with any session (see #onMediaLoaded)
     */
    private volatile boolean isMediaLoaded;
    /**
     * Of the session in use: the next one's is one more (see getSessionId)
     */
    private int sessionId;
    /**
     * When the session in use was swapped in (SystemClock#elapsedRealtime), -1 for the first one
     */
    private long sessionStartMs = -1;
    /**
     * How the session in use came, one of the SESSION_ constants (see describeRequest). A refusal 38-95 ms into a new session
     * (0CW972QK, H8ZP1GPV) didn't come again with sessions the app asked for in a burst of seeks on the emulator (2026-11-23): the
     * server's asks, with their reload token, were the difference left.
     */
    private volatile String sessionOrigin = SESSION_FIRST;
    /**
     * Of the session being asked for (see requestSessionRefresh)
     */
    private String pendingSessionOrigin;
    static final String SESSION_FIRST = "first";
    static final String SESSION_ASKED = "server-asked";
    static final String SESSION_ASKED_WITH_TOKEN = "server-asked with a token";
    static final String SESSION_REFETCHED = "refetched";
    static final String SESSION_RENEWED = "renewed";
    /**
     * Why a session asked for for crawling requests wasn't swapped in (see SessionRenewalListener)
     */
    public static final String RENEWAL_NONE_CAME = "none came";
    public static final String RENEWAL_CAME_LATE = "came after another one was swapped in";
    @Nullable private static volatile SessionRenewalListener sessionRenewalListener;
    /**
     * When the new session being asked for was (SystemClock#elapsedRealtime), -1 for none
     */
    private long sessionRefreshStartMs = -1;
    /**
     * When the renewal under way for crawling requests was asked for (see requestSessionRenewal), -1 for none; when the last one was, -1
     * for none yet
     */
    private long sessionRenewalStartMs = -1;
    private long lastRenewalAskMs = -1;
    /**
     * A new session was asked for and not had, or didn't help: the next ask for one fails the stream, which the app reloads with the
     * video. Not after another one was swapped in (see refreshSession).
     */
    private boolean isSessionRefreshFailed;
    /**
     * Of each track, its last request (see describeRequest): what one the server refused asked for (see SabrProtocolError#setRequest).
     * Made on the loading threads.
     */
    private final Map<Integer, String> lastRequests = new ConcurrentHashMap<>();

    /**
     * Asks for the player response again when the server asks for it (see SabrReloadPlayerError), e.g. as the session expires about
     * 6 h into a video
     */
    public interface SessionRefresher {
        /**
         * Called on the playback thread, once per ask: the player response is fetched on another thread, and its session given to
         * the callback.
         *
         * @param reloadPlaybackToken the server's, for the player request (see ReloadPlayerResponse), null if it gave none
         */
        void refresh(@Nullable String reloadPlaybackToken, SessionCallback callback);
    }

    public interface SessionCallback {
        /**
         * On any thread
         *
         * @param session null when there's none (e.g. the fetch failed)
         * @return whether it was swapped in: not one of another client, without the stream's formats, or late
         */
        boolean onSession(@Nullable SabrSession session);
    }

    public SabrManifest(
            long availabilityStartTimeMs,
            long durationMs,
            long minBufferTimeMs,
            boolean dynamic,
            long minUpdatePeriodMs,
            long timeShiftBufferDepthMs,
            long suggestedPresentationDelayMs,
            long publishTimeMs,
            List<Period> periods,
            String serverAbrStreamingUrl,
            String videoPlaybackUstreamerConfig,
            String poToken,
            String videoId,
            ClientInfo clientInfo) {
        this(
                availabilityStartTimeMs, durationMs, minBufferTimeMs, dynamic, minUpdatePeriodMs,
                timeShiftBufferDepthMs, suggestedPresentationDelayMs, publishTimeMs, periods,
                serverAbrStreamingUrl, videoPlaybackUstreamerConfig, poToken, videoId, clientInfo,
                null);
    }

    public SabrManifest(
            long availabilityStartTimeMs,
            long durationMs,
            long minBufferTimeMs,
            boolean dynamic,
            long minUpdatePeriodMs,
            long timeShiftBufferDepthMs,
            long suggestedPresentationDelayMs,
            long publishTimeMs,
            List<Period> periods,
            String serverAbrStreamingUrl,
            String videoPlaybackUstreamerConfig,
            String poToken,
            String videoId,
            ClientInfo clientInfo,
            @Nullable String visitorCookie) {
        this(
                availabilityStartTimeMs, durationMs, minBufferTimeMs, dynamic, minUpdatePeriodMs,
                timeShiftBufferDepthMs, suggestedPresentationDelayMs, publishTimeMs, periods,
                serverAbrStreamingUrl, videoPlaybackUstreamerConfig, poToken, videoId, clientInfo,
                visitorCookie, NOT_LIVE);
    }

    public SabrManifest(
            long availabilityStartTimeMs,
            long durationMs,
            long minBufferTimeMs,
            boolean dynamic,
            long minUpdatePeriodMs,
            long timeShiftBufferDepthMs,
            long suggestedPresentationDelayMs,
            long publishTimeMs,
            List<Period> periods,
            String serverAbrStreamingUrl,
            String videoPlaybackUstreamerConfig,
            String poToken,
            String videoId,
            ClientInfo clientInfo,
            @Nullable String visitorCookie,
            int liveSegmentTargetDurationSec) {
        this(
                availabilityStartTimeMs, durationMs, minBufferTimeMs, dynamic, minUpdatePeriodMs,
                timeShiftBufferDepthMs, suggestedPresentationDelayMs, publishTimeMs, periods,
                serverAbrStreamingUrl, videoPlaybackUstreamerConfig, poToken, videoId, clientInfo,
                visitorCookie, liveSegmentTargetDurationSec, false);
    }

    public SabrManifest(
            long availabilityStartTimeMs,
            long durationMs,
            long minBufferTimeMs,
            boolean dynamic,
            long minUpdatePeriodMs,
            long timeShiftBufferDepthMs,
            long suggestedPresentationDelayMs,
            long publishTimeMs,
            List<Period> periods,
            String serverAbrStreamingUrl,
            String videoPlaybackUstreamerConfig,
            String poToken,
            String videoId,
            ClientInfo clientInfo,
            @Nullable String visitorCookie,
            int liveSegmentTargetDurationSec,
            boolean isLiveDvrDisabled) {
        this.liveSegmentTargetDurationSec = liveSegmentTargetDurationSec;
        this.isLiveDvrDisabled = isLiveDvrDisabled;
        this.availabilityStartTimeMs = availabilityStartTimeMs;
        this.durationMs = durationMs;
        this.minBufferTimeMs = minBufferTimeMs;
        this.dynamic = dynamic;
        this.minUpdatePeriodMs = minUpdatePeriodMs;
        this.timeShiftBufferDepthMs = timeShiftBufferDepthMs;
        this.suggestedPresentationDelayMs = suggestedPresentationDelayMs;
        this.publishTimeMs = publishTimeMs;
        this.periods = periods;
        this.videoId = videoId;
        this.signedUrl = serverAbrStreamingUrl;
        this.cdnSelector = new SabrCdnSelector(serverAbrStreamingUrl);
        this.videoPlaybackUstreamerConfig = videoPlaybackUstreamerConfig;
        this.clientInfo = clientInfo;
        this.poToken = poToken;
        this.visitorCookie = visitorCookie;
        this.sabrStreams = new HashMap<>();
        this.emptySelector = new FormatSelector("ignored", true);
    }

    public final int getPeriodCount() {
        return periods.size();
    }

    public final Period getPeriod(int index) {
        return periods.get(index);
    }

    public final long getPeriodDurationMs(int index) {
        return index == periods.size() - 1
                ? (durationMs == C.TIME_UNSET ? C.TIME_UNSET : (durationMs - periods.get(index).startMs))
                : (periods.get(index + 1).startMs - periods.get(index).startMs);
    }

    public final long getPeriodDurationUs(int index) {
        return C.msToUs(getPeriodDurationMs(index));
    }

    @Override
    public SabrManifest copy(List<StreamKey> streamKeys) {
        return null;
    }

    /**
     * A live stream's, not a finished one's (see {@link #liveSegmentTargetDurationSec})
     */
    public final boolean isLive() {
        return liveSegmentTargetDurationSec != NOT_LIVE;
    }

    /**
     * The server plays the live stream at one position only, 10 s behind its head, and answers a request for any other time with
     * that one: it can't be rewound. A stream with its DVR turned off (YouTube's "Station" is one), as its answer says (see
     * MediaItemFormatInfo#isLiveDvrDisabled). Not as the server's live metadata says: of such a stream, its seekable span was 0 s
     * most of the time, 5 or 10 s while the playback was behind, and from 0 to its head in the answer to a seek, where a rule on it
     * let the next rewinds through (iioKLQTmkIk, 2026-12-09).
     */
    public final boolean isPinnedToLiveEdge() {
        return isLive() && isLiveDvrDisabled;
    }

    public final String getVideoId() {
        return videoId;
    }

    /**
     * The player answer's URL, as it gave it
     */
    @Nullable
    public final String getSignedUrl() {
        return signedUrl;
    }

    public synchronized SabrStream getSabrStream(int trackType) {
        SabrStream sabrStream = sabrStreams.get(trackType);

        if (sabrStream != null) {
            return sabrStream;
        }

        boolean isLive = isLive();
        sabrStream = new SabrStream(
                cdnSelector.getCurrentUrl(),
                videoPlaybackUstreamerConfig,
                clientInfo,
                isLive ? liveSegmentTargetDurationSec : -1,
                -1,
                -1,
                poToken,
                false,
                videoId,
                durationMs
        );
        // The server's media headers of a live stream have no duration: estimated from the target (see SabrProcessor)
        sabrStream.setLive(isLive);
        SabrStream redirected = sabrStream;
        sabrStream.setOnRedirected((fromUrl, toUrl) -> followRedirect(redirected, fromUrl, toUrl));

        // Of the first session only: its first request was sent ahead of the start (see SabrHeldStart)
        if (!isLive && sessionId == 0) {
            sabrRequestNumber = Math.max(sabrRequestNumber, SabrHeldStart.restore(signedUrl, trackType, sabrStream));
        }

        sabrStreams.put(trackType, sabrStream);

        return sabrStream;
    }

    /**
     * A track's stream was redirected (see SabrStream#processSabrRedirect): the other tracks' streams still at the URL it was sent from
     * go there too. Each walked the same redirect chain on its own before, a request each: WE0VWJ64 12:55:02, the audio hung on a host
     * the video had already been sent away from. One elsewhere by now (its own redirect, a move to the next host) stays where it is.
     * On the redirected track's loader thread.
     */
    private synchronized void followRedirect(SabrStream redirected, @Nullable String fromUrl, String toUrl) {
        if (fromUrl == null) {
            return;
        }

        for (SabrStream sabrStream : sabrStreams.values()) {
            if (sabrStream != redirected && fromUrl.equals(sabrStream.getUrl()) && sabrStream.acceptsUrl(toUrl)) {
                Log.d(TAG, "The other track follows the redirect: %s", toUrl);
                sabrStream.setServerAbrStreamingUrl(toUrl);
            }
        }
    }

    /**
     * Moves all active SABR streams to the next media network advertised by the
     * signed URL. A failure from an earlier in-flight request is also retryable
     * after another track has already advanced the selector.
     */
    public boolean maybeUseNextCdn(String failedUrl) {
        return maybeUseNextCdn(failedUrl, HostFailure.CONNECTION);
    }

    /**
     * @param failure why its host is left: what it may move to depends on it (see SabrCdnSelector#maybeAdvance)
     */
    public synchronized boolean maybeUseNextCdn(String failedUrl, HostFailure failure) {
        GoogleVideoHosts.markHostUnanswered(failedUrl);

        if (maybeMoveBack(failedUrl)) {
            return true;
        }

        String answeringUrl = getAnsweringUrl(failedUrl);
        boolean isAdvanced = cdnSelector.maybeAdvance(failedUrl, failure);

        // Where the other track's loads come from, before the signed URL's next host (see #getAnsweringUrl)
        if (answeringUrl != null && moveFrom(failedUrl, answeringUrl)) {
            return true;
        }

        if (!isAdvanced) {
            return !cdnSelector.isCandidate(failedUrl) && maybeLeaveRedirectTarget(failedUrl);
        }

        String nextUrl = cdnSelector.getCurrentUrl();
        movedBackHosts.clear(); // they go on together

        for (SabrStream sabrStream : sabrStreams.values()) {
            sabrStream.setServerAbrStreamingUrl(nextUrl);
        }

        return true;
    }

    /**
     * The other track's URL, of another server than the failed one, which answered lately (see GoogleVideoHosts#markHostAnswered): null
     * for none. The signed URL's, or one a redirect sent it to, of the same session. 429JEW5D #2: a redirect had sent the video to a third
     * server, which brought its init and its first 1.7 MB in 0.6 s, while the audio's init hung on the signed URL's two, till the reload
     * threw the video away.
     */
    @Nullable
    private String getAnsweringUrl(String failedUrl) {
        String failedHost = GoogleVideoHosts.getHost(failedUrl);

        for (SabrStream sabrStream : sabrStreams.values()) {
            String url = sabrStream.getUrl();

            if (!GoogleVideoHosts.isSameServer(failedHost, GoogleVideoHosts.getHost(url)) && GoogleVideoHosts.isHostAnswering(url)
                    && !GoogleVideoHosts.isNetworkAvoided(url)) {
                return url;
            }
        }

        return null;
    }

    /**
     * The streams still on the failed URL's host go to the other URL
     *
     * @return whether one did
     */
    private boolean moveFrom(String failedUrl, String url) {
        String failedHost = GoogleVideoHosts.getHost(failedUrl);
        boolean isMoved = false;

        for (SabrStream sabrStream : sabrStreams.values()) {
            if (failedHost != null && failedHost.equalsIgnoreCase(GoogleVideoHosts.getHost(sabrStream.getUrl()))
                    && sabrStream.acceptsUrl(url)) {
                sabrStream.setServerAbrStreamingUrl(url);
                isMoved = true;
            }
        }

        if (isMoved) {
            Log.d(TAG, "Going on at %s, which answers the other track", GoogleVideoHosts.getHost(url));
        }

        return isMoved;
    }

    /**
     * A track's request is unanswered on every host it was sent to so far: its stream goes where the other track's loads come from (see
     * #getAnsweringUrl)
     *
     * @return whether it did
     */
    public synchronized boolean followAnsweringTrack(int trackType) {
        SabrStream sabrStream = sabrStreams.get(trackType);
        String url = sabrStream != null ? sabrStream.getUrl() : null;
        String answeringUrl = url != null ? getAnsweringUrl(url) : null;

        return answeringUrl != null && moveFrom(url, answeringUrl);
    }

    /**
     * A track's stream goes to one of the signed URL's hosts, which has what it asks for next (see SabrCacheWarmer): from its other one, or
     * from where a redirect sent it. The other track's stays, its file is another. The host's network isn't failed, if it was left for
     * slow answers before: the next videos would skip it.
     *
     * @return whether it's on it now
     */
    public synchronized boolean moveToHost(int trackType, String host) {
        SabrStream sabrStream = sabrStreams.get(trackType);
        String url = cdnSelector.getUrl(host);

        if (sabrStream == null || url == null) {
            return false;
        }

        GoogleVideoHosts.clearNetworkFailed(url);

        if (!host.equalsIgnoreCase(GoogleVideoHosts.getHost(sabrStream.getUrl()))) {
            sabrStream.setServerAbrStreamingUrl(url);
        }

        return true;
    }

    /**
     * The failed host is the one a track went to alone (see #moveToHost): it goes on where the other is. Not one a redirect sent there,
     * whose URL is the redirect's, not the signed one: see SabrCdnSelector#maybeAdvance.
     */
    private boolean maybeMoveBack(String failedUrl) {
        String failedHost = GoogleVideoHosts.getHost(failedUrl);
        String movedUrl = failedHost != null ? cdnSelector.getUrl(failedHost) : null;
        String url = cdnSelector.getCurrentUrl();

        if (movedUrl == null || movedUrl.equals(url)) {
            return false;
        }

        boolean isMoved = false;

        for (Map.Entry<Integer, SabrStream> entry : sabrStreams.entrySet()) {
            if (movedUrl.equals(entry.getValue().getUrl())) {
                entry.getValue().setServerAbrStreamingUrl(url);
                movedBackHosts.put(entry.getKey(), failedHost);
                isMoved = true;
            }
        }

        if (isMoved) {
            GoogleVideoHosts.markNetworkFailed(failedUrl);
        }

        return isMoved;
    }

    /**
     * Another URL of the same video on each of the hosts the streams can go to (see SabrCdnSelector#toHosts, #moveToHost)
     */
    public synchronized List<String> toHosts(String url) {
        return cdnSelector.toHosts(url);
    }

    /**
     * The host the streams were moved off (see #maybeUseNextCdn) answered after all: the ones still where they were moved to go back.
     * One a redirect sent elsewhere since stays there. Before, they all stayed at the next host, and the first media requests waited for
     * its lookup and its connect with the first host connected and answering: BPD3603V, 1.4-1.6 s of lookup, then a TLS handshake that
     * never ended (zPNfXds21bc, left after 5.7 s); 21 more starts on 7 devices. A track that went back from it alone returns alone: the
     * other's stream was never moved off it.
     *
     * @param trackType of the request that was answered
     */
    public synchronized void returnToCdn(int trackType, String answeredUrl) {
        String answeredHost = GoogleVideoHosts.getHost(answeredUrl);

        if (answeredHost != null && answeredHost.equalsIgnoreCase(movedBackHosts.remove(trackType))) {
            moveToHost(trackType, answeredHost);
            return;
        }

        String movedToHost = GoogleVideoHosts.getHost(cdnSelector.getCurrentUrl());

        if (!cdnSelector.returnTo(answeredUrl)) {
            return;
        }

        String url = cdnSelector.getCurrentUrl();

        for (SabrStream sabrStream : sabrStreams.values()) {
            if (movedToHost != null && movedToHost.equalsIgnoreCase(GoogleVideoHosts.getHost(sabrStream.getUrl()))) {
                sabrStream.setServerAbrStreamingUrl(url);
            }
        }
    }

    /**
     * The failed host is one a redirect sent a stream to: the streams still there go on elsewhere (see
     * SabrCdnSelector#leaveRedirectTarget). None there any more (the other track's failure moved them, or a redirect): asked again where
     * its stream is now, as a stale failure of the signed URL's host is (see SabrCdnSelector#maybeAdvance).
     */
    private boolean maybeLeaveRedirectTarget(String failedUrl) {
        String failedHost = GoogleVideoHosts.getHost(failedUrl);

        if (failedHost == null) {
            return false;
        }

        List<SabrStream> onFailedHost = new ArrayList<>();

        for (SabrStream sabrStream : sabrStreams.values()) {
            if (failedHost.equalsIgnoreCase(GoogleVideoHosts.getHost(sabrStream.getUrl()))) {
                onFailedHost.add(sabrStream);
            }
        }

        if (onFailedHost.isEmpty()) {
            return true;
        }

        String nextUrl = cdnSelector.leaveRedirectTarget(failedUrl);

        if (nextUrl == null) {
            return false;
        }

        Log.w(TAG, "The host a redirect sent the stream to failed, going on at %s", GoogleVideoHosts.getHost(nextUrl));
        boolean isMoved = false;

        for (SabrStream sabrStream : onFailedHost) {
            if (sabrStream.acceptsUrl(nextUrl)) {
                sabrStream.setServerAbrStreamingUrl(nextUrl);
                isMoved = true;
            }
        }

        // None could go there (e.g. a live stream's of another broadcast): the load's error goes to the player's policy, as before, not
        // asked again at once of the same host
        return isMoved;
    }

    /**
     * For a video its edge hasn't cached (see SabrCacheWarmer), null for none
     */
    public void setDirectUrls(@Nullable SabrDirectUrls directUrls) {
        this.directUrls = directUrls;
    }

    @Nullable
    public SabrDirectUrls getDirectUrls() {
        return directUrls;
    }

    public synchronized void setSessionRefresher(@Nullable SessionRefresher refresher) {
        sessionRefresher = refresher;
    }

    /**
     * Of the session the requests are made with now: a request answered with an ask for a new one tells which it was made with (see
     * requestSessionRefresh)
     */
    public synchronized int getSessionId() {
        return sessionId;
    }

    /**
     * A segment of one of its tracks came
     */
    public void onMediaLoaded() {
        isMediaLoaded = true;
    }

    /**
     * Its server gave media, with this session or one before: one that asks for the player response again before that gives this video to
     * the client in no session (see DefaultSabrChunkSource#onChunkLoadError)
     */
    public boolean isMediaLoaded() {
        return isMediaLoaded;
    }

    /**
     * The server asked for the player response again (see ReloadPlayerResponse): it sends no media with this session. A new one is
     * asked for (see SessionRefresher), and swapped in while the player plays what it buffered. Before, the player was failed and
     * the app reloaded the video with it: the playback stopped for about 3 s, and the audio output was closed and opened again
     * (SmartTube #6478, about 6 h into a long video).
     *
     * @param requestSessionId of the session the request was made with (see getSessionId)
     * @return whether the requests wait for the new session, or are made with one already in: false when there's no new one to
     * have here (no refresher, or one failed or didn't help), and the stream fails as before
     */
    public boolean requestSessionRefresh(int requestSessionId, @Nullable String reloadPlaybackToken) {
        SessionRefresher refresher;
        int refreshedSessionId;

        synchronized (this) {
            if (requestSessionId != sessionId) {
                // Made with the session before: the next request has the new one
                return true;
            }

            if (isSessionRefreshPending()) {
                return true; // the other track asked for it
            }

            if (sessionRefresher == null || isSessionRefreshFailed) {
                return false;
            }

            long nowMs = SystemClock.elapsedRealtime();

            // Not one renewed for crawling requests (see requestSessionRenewal): it was fetched with no reload token, which the server may
            // ask for in its own words, and its ask then isn't a sign a session it asked for didn't help
            if (sessionStartMs != -1 && !SESSION_RENEWED.equals(sessionOrigin) && nowMs - sessionStartMs < MIN_SESSION_LIFETIME_MS) {
                Log.e(TAG, "Asked for a new session %s ms after the last one: it didn't help", nowMs - sessionStartMs);
                isSessionRefreshFailed = true;
                return false;
            }

            Log.d(TAG, "Asking for a new session of %s", videoId);
            sessionRefreshStartMs = nowMs;
            pendingSessionOrigin = reloadPlaybackToken != null && !reloadPlaybackToken.isEmpty() ? SESSION_ASKED_WITH_TOKEN : SESSION_ASKED;
            refresher = sessionRefresher;
            refreshedSessionId = sessionId;
        }

        // Not holding the lock: the callback may come at once
        try {
            refresher.refresh(reloadPlaybackToken, session -> onSessionRefreshed(refreshedSessionId, session));
        } catch (RuntimeException e) {
            Log.e(TAG, "Session refresh failed to start: %s", e.getMessage());
            onSessionRefreshed(refreshedSessionId, null);
        }

        synchronized (this) {
            return !isSessionRefreshFailed;
        }
    }

    /**
     * A new session is asked for and not given yet (see requestSessionRefresh): the requests wait for it. One not given in
     * SESSION_REFRESH_TIMEOUT_MS failed.
     */
    public synchronized boolean isSessionRefreshPending() {
        if (sessionRefreshStartMs == -1) {
            return false;
        }

        if (SystemClock.elapsedRealtime() - sessionRefreshStartMs >= SESSION_REFRESH_TIMEOUT_MS) {
            Log.e(TAG, "No new session in %s ms", SESSION_REFRESH_TIMEOUT_MS);
            sessionRefreshStartMs = -1;
            isSessionRefreshFailed = true;
            return false;
        }

        return true;
    }

    /**
     * @param refreshedSessionId of the session in use when the new one was asked for
     * @return whether the session was swapped in
     */
    private synchronized boolean onSessionRefreshed(int refreshedSessionId, @Nullable SabrSession session) {
        if (refreshedSessionId != sessionId || sessionRefreshStartMs == -1) {
            Log.w(TAG, "A new session came after the ask for it timed out, or after another one was swapped in");
            return false;
        }

        sessionRefreshStartMs = -1;
        String rejection = session != null ? getRejection(session) : "none came";

        if (rejection != null) {
            Log.e(TAG, "No new session: %s", rejection);
            isSessionRefreshFailed = true;
            return false;
        }

        refreshSession(session.serverAbrStreamingUrl, session.videoPlaybackUstreamerConfig, session.poToken);
        sessionOrigin = pendingSessionOrigin != null ? pendingSessionOrigin : SESSION_ASKED;

        return true;
    }

    /**
     * The stream's requests crawl on host after host (see the app's CrawlCutDataSource): a new session is asked for before the buffer
     * runs out, and swapped in when it comes while the player plays what it buffered, as a server's ask's is (see requestSessionRefresh).
     * Unlike that one, the requests aren't held for it: this session still answers, slowly. KQTV8EAX #2: 4K60 at 48 Mbps for 3m32s, then
     * a video response crawled at 5.5 Mbps on server 1, the next host's at 1.85 Mbps, and the next one at 280 kbps for 29 s; the buffer
     * ran out, and the reload 26 s into the stall, on other servers, played at once. Once a session, not while a new one is asked for,
     * and not within MIN_RENEWAL_INTERVAL_MS of the last ask.
     *
     * @param requestSessionId of the session the crawling request was made with (see getSessionId)
     * @return whether one was asked for
     */
    public boolean requestSessionRenewal(int requestSessionId) {
        SessionRefresher refresher;
        int renewedSessionId;

        synchronized (this) {
            long nowMs = SystemClock.elapsedRealtime();

            // Made with the session before (one came meanwhile), no refresher, or one asked for already
            if (requestSessionId != sessionId || sessionRefresher == null || isLive() || isSessionRefreshPending()
                    || sessionRenewalStartMs != -1 && nowMs - sessionRenewalStartMs < SESSION_REFRESH_TIMEOUT_MS) {
                return false;
            }

            if (lastRenewalAskMs != -1 && nowMs - lastRenewalAskMs < MIN_RENEWAL_INTERVAL_MS) {
                Log.d(TAG, "Crawling again %s ms after the last renewal: not asked again", nowMs - lastRenewalAskMs);
                return false;
            }

            Log.d(TAG, "The requests of %s crawl on its hosts: asking for a new session", videoId);
            sessionRenewalStartMs = nowMs;
            lastRenewalAskMs = nowMs;
            refresher = sessionRefresher;
            renewedSessionId = sessionId;
        }

        // Not holding the lock: the callback may come at once
        try {
            refresher.refresh(null, session -> onSessionRenewed(renewedSessionId, session));
        } catch (RuntimeException e) {
            Log.e(TAG, "Session renewal failed to start: %s", e.getMessage());
            onSessionRenewed(renewedSessionId, null);
            return false;
        }

        return true;
    }

    /**
     * @param renewedSessionId of the session in use when the renewal was asked for
     * @return whether the session was swapped in
     */
    private boolean onSessionRenewed(int renewedSessionId, @Nullable SabrSession session) {
        String failure = swapInRenewedSession(renewedSessionId, session);
        SessionRenewalListener listener = sessionRenewalListener;

        // Not holding the lock: the listener is the app's
        if (failure != null && listener != null) {
            try {
                listener.onSessionRenewalFailed(failure);
            } catch (RuntimeException e) {
                // The stream goes on without it
                Log.e(TAG, "Session renewal listener failed: %s", e.getMessage());
            }
        }

        return failure == null;
    }

    /**
     * @return why the session asked for wasn't swapped in, one of the RENEWAL_ reasons or the session's rejection (see getRejection):
     * null when it was
     */
    @Nullable
    private synchronized String swapInRenewedSession(int renewedSessionId, @Nullable SabrSession session) {
        sessionRenewalStartMs = -1;

        if (renewedSessionId != sessionId) {
            Log.w(TAG, "A renewed session came after another one was swapped in");
            return RENEWAL_CAME_LATE;
        }

        String rejection = session != null ? getRejection(session) : RENEWAL_NONE_CAME;

        if (rejection != null) {
            Log.e(TAG, "No renewed session: %s", rejection);
            return rejection;
        }

        refreshSession(session.serverAbrStreamingUrl, session.videoPlaybackUstreamerConfig, session.poToken);
        sessionOrigin = SESSION_RENEWED;

        return null;
    }

    /**
     * Told why a session asked for for crawling requests (see requestSessionRenewal) wasn't swapped in, e.g. for the app's record of the
     * crawl that asked: YB67TAES #2's said a session was asked for 20.5 s before its stall, and nothing said whether one ever came, or
     * why not. One never answered at all tells nothing. On the thread the session's answer came on.
     */
    public interface SessionRenewalListener {
        /**
         * @param reason RENEWAL_NONE_CAME (the player response couldn't be fetched, or had no SABR streams), RENEWAL_CAME_LATE (another
         * session was swapped in before it came), or what was wrong with the session that came: "of the client X, not Y", "of another
         * broadcast", "without the format 248"
         */
        void onSessionRenewalFailed(String reason);
    }

    public static void setSessionRenewalListener(@Nullable SessionRenewalListener listener) {
        sessionRenewalListener = listener;
    }

    /**
     * @return why the streams can't go on with the session, null when they can
     */
    @Nullable
    private String getRejection(SabrSession session) {
        if (session.clientInfo.getClientName() != clientInfo.getClientName()) {
            return String.format("of the client %s, not %s", session.clientInfo.getClientName(), clientInfo.getClientName());
        }

        for (SabrStream sabrStream : sabrStreams.values()) {
            if (!sabrStream.acceptsUrl(session.serverAbrStreamingUrl)) {
                return "of another broadcast";
            }

            for (FormatId formatId : sabrStream.getFormatSelector().formatIds) {
                if (!session.itags.contains(formatId.getItag())) {
                    return String.format("without the format %s", formatId.getItag());
                }
            }
        }

        return null;
    }

    /**
     * The streams fetched again: before they expire (see SabrManifestParser#refresh), or as the server asked (see
     * requestSessionRefresh). The next request of each track goes to their URL with their config and poToken, while the media buffered
     * plays on. A request under way keeps the old ones, and one answered with an ask for a new session is made again with this one.
     * What the server said of the streams so far (e.g. the playback cookie, the formats initialized) stays.
     */
    public synchronized void refreshSession(String serverAbrStreamingUrl, String videoPlaybackUstreamerConfig, @Nullable String poToken) {
        cdnSelector = new SabrCdnSelector(serverAbrStreamingUrl);
        movedBackHosts.clear();
        this.videoPlaybackUstreamerConfig = videoPlaybackUstreamerConfig;
        decodedUstreamerConfig = null;
        this.poToken = poToken;
        String url = cdnSelector.getCurrentUrl();

        for (SabrStream sabrStream : sabrStreams.values()) {
            sabrStream.setServerAbrStreamingUrl(url);
            sabrStream.setPoToken(poToken);
        }

        sessionId++;
        sessionStartMs = SystemClock.elapsedRealtime();
        // Asked for by the server, it's set after this (see onSessionRefreshed)
        sessionOrigin = SESSION_REFETCHED;
        // The requests waiting for a new session (see requestSessionRefresh) go on with this one: the one asked for is dropped when it
        // comes (see onSessionRefreshed)
        sessionRefreshStartMs = -1;
        isSessionRefreshFailed = false;
        Log.d(TAG, "New session swapped in: %s", url);
    }

    private synchronized ByteString getDecodedUstreamerConfig() {
        if (decodedUstreamerConfig == null) {
            decodedUstreamerConfig = ByteString.copyFrom(Base64.decode(videoPlaybackUstreamerConfig, Base64.URL_SAFE));
        }

        return decodedUstreamerConfig;
    }

    public ClientInfo getClientInfo() {
        return clientInfo;
    }

    public int getSabrRequestNumber() {
        return sabrRequestNumber;
    }

    public synchronized String getRequestUrl(int trackType) {
        SabrStream activeStream = sabrStreams.get(trackType);

        if (activeStream == null) {
            throw new IllegalStateException("Active SabrStream not found for track type " + trackType);
        }

        return Utils.updateQuery(activeStream.getUrl(), "rn", ++sabrRequestNumber);
    }

    public SabrStreamError getUnthrownError() {
        for (SabrStream sabrStream : sabrStreams.values()) {
            return sabrStream.getUnthrownError();
        }
        return null;
    }

    /**
     * @param host one of the signed URL's (see #toHosts), for this request alone: the stream stays where it is
     */
    public synchronized String getRequestUrl(int trackType, String host) {
        String url = cdnSelector.getUrl(host);

        return url != null ? Utils.updateQuery(url, "rn", ++sabrRequestNumber) : getRequestUrl(trackType);
    }

    public VideoPlaybackAbrRequest createVideoPlaybackAbrRequest(int trackType, boolean isInit) {
        return createVideoPlaybackAbrRequest(trackType, isInit, C.TIME_UNSET);
    }

    public VideoPlaybackAbrRequest createVideoPlaybackAbrRequest(int trackType, boolean isInit, long seekTimeUs) {
        return createVideoPlaybackAbrRequest(trackType, isInit, seekTimeUs, null);
    }

    /**
     * A live stream's request for the segment after the given one, as if it were the newest received: the player asks for one segment
     * of a track at a time, and an edge answers each in about a second however old it is (see DefaultSabrChunkSource's prefetch)
     *
     * @param lastSegment the format's segment taken as the newest one buffered: its sequence number, start and duration
     */
    public VideoPlaybackAbrRequest createLiveRequestAfter(int trackType, MediaHeader lastSegment) {
        return createVideoPlaybackAbrRequest(trackType, false,
                (lastSegment.getStartMs() + lastSegment.getDurationMs()) * 1_000L, lastSegment);
    }

    private VideoPlaybackAbrRequest createVideoPlaybackAbrRequest(int trackType, boolean isInit, long seekTimeUs,
                                                                  @Nullable MediaHeader lastSegment) {
        SabrStream activeStream = sabrStreams.get(trackType);

        if (activeStream == null) {
            throw new IllegalStateException("Active SabrStream not found for track type " + trackType);
        }

        Format selectedVideoFormat = getFormatSelector(C.TRACK_TYPE_VIDEO).getSelectedFormat();
        Format selectedAudioFormat = getFormatSelector(C.TRACK_TYPE_AUDIO).getSelectedFormat();
        int height = trackType == C.TRACK_TYPE_VIDEO && selectedVideoFormat != null
                ? selectedVideoFormat.height : -1;
        int bandwidthEstimate = trackType == C.TRACK_TYPE_VIDEO && selectedVideoFormat != null
                ? selectedVideoFormat.bitrate : selectedAudioFormat != null ? selectedAudioFormat.bitrate : -1;

        FormatId formatId = getFormatSelector(trackType).getSelectedFormatId();
        long startTimeMs = isInit ? 0 : seekTimeUs != C.TIME_UNSET
                ? seekTimeUs / 1_000 : activeStream.getSegmentStartTimeMs(formatId != null ? formatId.getItag() : -1);

        ClientAbrState.Builder clientAbrStateBuilder = ClientAbrState.newBuilder()
                .setSabrForceMaxNetworkInterruptionDurationMs(0)
                .setPlaybackRate(1)
                .setPlayerTimeMs(startTimeMs)
                .setClientViewportIsFlexible(false)
                .setBandwidthEstimate(bandwidthEstimate)
                .setDrcEnabled(false)
                .setEnabledTrackTypesBitfield(height != -1 ? EnabledTrackTypes.VIDEO_ONLY : EnabledTrackTypes.AUDIO_ONLY);

        if (height != -1) {
            clientAbrStateBuilder
                    .setStickyResolution(height)
                    .setLastManualSelectedResolution(height);
        }

        // Voice boost is opt-in. Tell the server when the user has picked it.
        if (selectedAudioFormat != null && selectedAudioFormat.isVb) {
            clientAbrStateBuilder.setEnableVoiceBoost(true);
        }

        if (trackType == C.TRACK_TYPE_AUDIO
                && selectedAudioFormat != null
                && selectedAudioFormat.metadata != null) {
            for (int i = 0; i < selectedAudioFormat.metadata.length(); i++) {
                if (selectedAudioFormat.metadata.get(i) instanceof SabrFormatMetadata) {
                    String audioTrackId = ((SabrFormatMetadata)
                            selectedAudioFormat.metadata.get(i)).audioTrackId;

                    if (audioTrackId != null && !audioTrackId.isEmpty()) {
                        clientAbrStateBuilder.setAudioTrackId(audioTrackId);
                    }
                }
            }
        }

        ClientAbrState clientAbrState = clientAbrStateBuilder.build();

        Pair<List<BufferedRange>, FormatId> bufferRanges = addBufferingInfoToAbrRequest(trackType, lastSegment);

        List<FormatId> selectedFormats = createSelectedFormatIds(trackType);

        if (isInit) {
            selectedFormats.clear();
        }

        if (bufferRanges.second != null) {
            selectedFormats.add(0, bufferRanges.second);
        }

        VideoPlaybackAbrRequest request = VideoPlaybackAbrRequest.newBuilder()
                .setClientAbrState(clientAbrState)
                .addAllPreferredVideoFormatIds(getFormatSelector(C.TRACK_TYPE_VIDEO).formatIds)
                .addAllPreferredAudioFormatIds(getFormatSelector(C.TRACK_TYPE_AUDIO).formatIds)
                .addAllPreferredSubtitleFormatIds(getFormatSelector(C.TRACK_TYPE_TEXT).formatIds)
                .addAllSelectedFormatIds(selectedFormats)
                .addAllBufferedRanges(bufferRanges.first)
                .setVideoPlaybackUstreamerConfig(getDecodedUstreamerConfig())
                .setStreamerContext(createStreamerContext(trackType))
                .build();

        lastRequests.put(trackType, describeRequest(request, isInit, getSessionId(), sessionOrigin));

        return request;
    }

    /**
     * The track's last request (see describeRequest), null for none yet
     */
    @Nullable
    public String getLastRequest(int trackType) {
        return lastRequests.get(trackType);
    }

    /**
     * The one the requests carry now, null for none: for what's known of it (e.g. its age), never to be told
     */
    @Nullable
    public String getPoToken() {
        return poToken;
    }

    /**
     * How long ago the session in use was swapped in (see refreshSession), -1 for the stream's first one
     */
    public synchronized long getSessionAgeMs() {
        return sessionStartMs == -1 ? -1 : SystemClock.elapsedRealtime() - sessionStartMs;
    }

    /**
     * The formats a request names, for a refusal's diagnostics: e.g. "init, video 248, audio 251:drc, selected none, session 1 (server-asked)"
     */
    static String describeRequest(VideoPlaybackAbrRequest request, boolean isInit, int sessionId, String sessionOrigin) {
        return (isInit ? "init" : "media")
                + ", video " + describeFormats(request.getPreferredVideoFormatIdsList())
                + ", audio " + describeFormats(request.getPreferredAudioFormatIdsList())
                + ", selected " + describeFormats(request.getSelectedFormatIdsList())
                + ", session " + sessionId + " (" + sessionOrigin + ")";
    }

    /**
     * How the session in use came: first, server-asked (with a token or not), or refetched (see describeRequest)
     */
    public String getSessionOrigin() {
        return sessionOrigin;
    }

    private static String describeFormats(List<FormatId> formats) {
        if (formats.isEmpty()) {
            return "none";
        }

        StringBuilder result = new StringBuilder();

        for (FormatId format : formats) {
            if (result.length() > 0) {
                result.append(' ');
            }

            result.append(format.getItag());

            if (format.hasXtags() && !format.getXtags().isEmpty()) {
                result.append(':').append(format.getXtags());
            }
        }

        return result.toString();
    }

    /**
     * Adds buffering information to the ABR request for all active formats.<br/><br/>
     *
     * NOTE:
     * On the web, mobile, and TV clients, buffered ranges in combination to player time is what dictates the segments you get.
     * In our case, we are cheating a bit by abusing the player time field (in clientAbrState), setting it to the exact start
     * time value of the segment we want, while YouTube simply uses the actual player time.<br/><br/>
     *
     * We don't have to fully replicate this behavior for two reasons:
     * 1. The SABR server will only send so much segments for a given player time. That means players like Shaka would
     * not be able to buffer more than what the server thinks is enough. It would behave like YouTube's.
     * 2. We don't have to know what segment a buffered range starts/ends at. It is easy to do in Shaka, but not in other players.
     *
     * @return The format to discard (if any) - typically formats that are active but not currently requested.
     */
    private Pair<List<BufferedRange>, FormatId> addBufferingInfoToAbrRequest(int trackType, @Nullable MediaHeader lastSegment) {
        SabrStream activeStream = sabrStreams.get(trackType);

        if (activeStream == null) {
            throw new IllegalStateException("Active SabrStream not found for track type " + trackType);
        }

        FormatId audioFormat = getFormatSelector(C.TRACK_TYPE_AUDIO).getSelectedFormatId();
        FormatId videoFormat = getFormatSelector(C.TRACK_TYPE_VIDEO).getSelectedFormatId();

        FormatId formatToDiscard = null;
        List<BufferedRange> bufferedRanges = new ArrayList<>();

        FormatId currentFormat = trackType == C.TRACK_TYPE_VIDEO ? videoFormat : audioFormat;
        int currentFormatKey = currentFormat != null ? currentFormat.getItag() : -1;

        for (FormatId activeFormat : new FormatId[]{videoFormat, audioFormat}) {
            if (activeFormat == null) {
                continue;
            }

            int activeFormatKey = activeFormat.getItag();
            boolean shouldDiscard = currentFormatKey != activeFormatKey;
            MediaHeader initializedFormat = !shouldDiscard && lastSegment != null ? lastSegment : getInitializedFormat(activeFormatKey);

            BufferedRange bufferedRange = shouldDiscard ? createFullBufferRange(activeFormat) : createPartialBufferRange(initializedFormat);

            if (bufferedRange != null) {
                bufferedRanges.add(bufferedRange);

                if (shouldDiscard) {
                    formatToDiscard = activeFormat;
                }
            }
        }

        return new Pair<>(bufferedRanges, formatToDiscard);
    }

    private @Nullable MediaHeader getInitializedFormat(int iTag) {
        MediaHeader initializedFormat = null;

        for (SabrStream sabrStream : sabrStreams.values()) {
            MediaHeader mediaHeader = sabrStream.getInitializedFormat(iTag);

            if (mediaHeader != null) {
                initializedFormat = mediaHeader;
                break;
            }
        }

        return initializedFormat;
    }

    private @NonNull FormatSelector getFormatSelector(int trackType) {
        SabrStream sabrStream = sabrStreams.get(trackType);

        if (sabrStream == null) {
            return emptySelector;
        }

        return sabrStream.getFormatSelector();
    }

    /**
     * Creates a bogus buffered range for a format. Used when we want to signal to the server to not send any
     * segments for this format.
     * @param format - The format to create a full buffer range for.
     * @return A BufferedRange object indicating the entire format is buffered.
     */
    private BufferedRange createFullBufferRange(@NonNull FormatId format) {
        // FIX: of a live stream, every segment from the first. [MAX, MAX] covered none: its server goes by the segment numbers and
        // sent the other track's segment to each request, which threw it away and never got its own (see yt-dlp's consumed range of a
        // discarded format: sequence numbers 0 to max). A video's keeps [MAX, MAX]: with [0, MAX] its server sent the other
        // track's media headers with no format metadata before them, and the init chunk failed (Initialized format not found).
        return BufferedRange.newBuilder()
                .setFormatId(format)
                .setDurationMs(Integer.MAX_VALUE)
                .setStartTimeMs(0)
                .setStartSegmentIndex(isLive() ? 0 : Integer.MAX_VALUE)
                .setEndSegmentIndex(Integer.MAX_VALUE)
                .setTimeRange(TimeRange.newBuilder()
                        .setDurationTicks(Integer.MAX_VALUE)
                        .setStartTicks(0)
                        .setTimescale(1_000)
                        .build())
                .build();
    }

    /**
     * Creates a buffered range representing a partially buffered format.
     * @param initializedFormat - The format with initialization data.
     * @return A BufferedRange object with segment information, or null if no metadata is available.
     */
    private BufferedRange createPartialBufferRange(MediaHeader initializedFormat) {
        if (initializedFormat == null) {
            return null;
        }

        int sequenceNumber = initializedFormat.hasSequenceNumber() ? initializedFormat.getSequenceNumber() : 1;

        // A live stream's server goes by the times: the segment's own, in ms. With a start at 0 and the duration's ms as ticks of the
        // media's timescale (44100 for audio), the time asked for wasn't buffered, and each request was answered with a seek back to
        // the segment's start and no media (see yt-dlp's buffered ranges)
        if (isLive() && initializedFormat.hasStartMs() && initializedFormat.getStartMs() >= 0) {
            long segmentStartMs = initializedFormat.getStartMs();
            long segmentDurationMs = initializedFormat.hasDurationMs() ? initializedFormat.getDurationMs() : 0;
            return BufferedRange.newBuilder()
                    .setFormatId(initializedFormat.getFormatId())
                    .setStartSegmentIndex(sequenceNumber)
                    .setEndSegmentIndex(sequenceNumber)
                    .setStartTimeMs(segmentStartMs)
                    .setDurationMs(segmentDurationMs)
                    .setTimeRange(TimeRange.newBuilder()
                            .setTimescale(1_000)
                            .setStartTicks(segmentStartMs)
                            .setDurationTicks(segmentDurationMs)
                            .build())
                    .build();
        }

        TimeRange timeRange = initializedFormat.hasTimeRange() ? initializedFormat.getTimeRange() : null;
        int timeScale = timeRange != null && timeRange.hasTimescale() ? timeRange.getTimescale() : 1_000;
        long startMs = initializedFormat.hasStartMs() ? initializedFormat.getStartMs() : 0;
        long durationMs = initializedFormat.hasDurationMs() ? initializedFormat.getDurationMs() : 0;
        return BufferedRange.newBuilder()
                .setFormatId(initializedFormat.getFormatId())
                .setStartSegmentIndex(sequenceNumber) // should be the real start position
                .setEndSegmentIndex(sequenceNumber) // should be the real start position
                .setStartTimeMs(0) // not used
                .setDurationMs(durationMs)
                .setTimeRange(TimeRange.newBuilder()
                        .setTimescale(timeScale)
                        .setStartTicks(0) // not used
                        .setDurationTicks(durationMs)
                        .build())
                .build();
    }

    private List<FormatId> createSelectedFormatIds(int trackType) {
        FormatSelector formatSelector = getFormatSelector(trackType);

        return new ArrayList<>(formatSelector.formatIds);
    }

    private StreamerContext createStreamerContext(int trackType) {
        SabrStream activeStream = sabrStreams.get(trackType);

        if (activeStream == null) {
            throw new IllegalStateException("Active SabrStream not found for track type " + trackType);
        }

        return activeStream.createStreamerContext();
    }
}
