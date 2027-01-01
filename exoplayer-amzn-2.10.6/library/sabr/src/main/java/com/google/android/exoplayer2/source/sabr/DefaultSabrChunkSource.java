package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.CheckResult;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.SeekParameters;
import com.google.android.exoplayer2.extractor.ChunkIndex;
import com.google.android.exoplayer2.extractor.Extractor;
import com.google.android.exoplayer2.extractor.SeekMap;
import com.google.android.exoplayer2.extractor.TrackOutput;
import com.google.android.exoplayer2.extractor.rawcc.RawCcExtractor;
import com.google.android.exoplayer2.source.BehindLiveWindowException;
import com.google.android.exoplayer2.source.chunk.BaseMediaChunkOutput;
import com.google.android.exoplayer2.source.chunk.BaseMediaChunk;
import com.google.android.exoplayer2.source.chunk.Chunk;
import com.google.android.exoplayer2.source.chunk.ChunkExtractorWrapper;
import com.google.android.exoplayer2.source.chunk.ChunkHolder;
import com.google.android.exoplayer2.source.chunk.ContainerMediaChunk;
import com.google.android.exoplayer2.source.chunk.InitializationChunk;
import com.google.android.exoplayer2.source.chunk.MediaChunk;
import com.google.android.exoplayer2.source.chunk.MediaChunkIterator;
import com.google.android.exoplayer2.source.chunk.SingleSampleMediaChunk;
import com.google.android.exoplayer2.source.sabr.PlayerEmsgHandler.PlayerTrackEmsgHandler;
import com.google.android.exoplayer2.source.sabr.manifest.AdaptationSet;
import com.google.android.exoplayer2.source.sabr.manifest.HostFailure;
import com.google.android.exoplayer2.source.sabr.manifest.RangedUri;
import com.google.android.exoplayer2.source.sabr.manifest.Representation;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.parser.adapter.SabrFragmentedMp4Adapter;
import com.google.android.exoplayer2.source.sabr.parser.adapter.SabrMatroskaAdapter;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.BrokenResponseError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.PoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrProtocolError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrStreamError;
import com.google.android.exoplayer2.source.sabr.parser.models.AudioSelector;
import com.google.android.exoplayer2.source.sabr.parser.models.CaptionSelector;
import com.google.android.exoplayer2.source.sabr.parser.models.FormatSelector;
import com.google.android.exoplayer2.source.sabr.parser.models.VideoSelector;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.trackselection.TrackSelection;
import com.google.android.exoplayer2.upstream.Allocator;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.HttpDataSourceException;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.upstream.Loader;
import com.google.android.exoplayer2.upstream.LoaderErrorThrower;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.util.Assertions;
import com.google.android.exoplayer2.util.Log;
import com.google.android.exoplayer2.util.MimeTypes;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DefaultSabrChunkSource implements SabrChunkSource {
    public static final class Factory implements SabrChunkSource.Factory {

        private final DataSource.Factory dataSourceFactory;
        private final DataSource.Factory vodPrefetchDataSourceFactory;
        private final DataSource.Factory pieceDataSourceFactory;
        private final DataSource.Factory warmingDataSourceFactory;
        private final PrefetchedReadTracker prefetchedReadTracker;
        private final int maxSegmentsPerLoad;

        public Factory(DataSource.Factory dataSourceFactory) {
            this(dataSourceFactory, 1);
        }

        public Factory(DataSource.Factory dataSourceFactory, int maxSegmentsPerLoad) {
            this(dataSourceFactory, dataSourceFactory, dataSourceFactory, dataSourceFactory, dataSource -> dataSource, maxSegmentsPerLoad);
        }

        /**
         * @param vodPrefetchDataSourceFactory for what's asked for ahead of a video: each response on a connection of its own (see
         *                                     SabrVodPrefetcher)
         * @param pieceDataSourceFactory for what an edge has cached, read by the direct URL (see SabrDirectSegment): it waits shorter for its
         *                               next bytes, another edge may have them too
         * @param warmingDataSourceFactory for what an edge is made to cache (see SabrCacheWarmer): it waits longer for an answer
         */
        public Factory(DataSource.Factory dataSourceFactory, DataSource.Factory vodPrefetchDataSourceFactory,
                       DataSource.Factory pieceDataSourceFactory, DataSource.Factory warmingDataSourceFactory,
                       PrefetchedReadTracker prefetchedReadTracker, int maxSegmentsPerLoad) {
            this.dataSourceFactory = dataSourceFactory;
            this.vodPrefetchDataSourceFactory = vodPrefetchDataSourceFactory;
            this.pieceDataSourceFactory = pieceDataSourceFactory;
            this.warmingDataSourceFactory = warmingDataSourceFactory;
            this.prefetchedReadTracker = prefetchedReadTracker;
            this.maxSegmentsPerLoad = maxSegmentsPerLoad;
        }

        @Override
        public SabrChunkSource createSabrChunkSource(
                LoaderErrorThrower manifestLoaderErrorThrower,
                SabrManifest manifest,
                int periodIndex,
                int[] adaptationSetIndices,
                TrackSelection trackSelection,
                int trackType,
                long elapsedRealtimeOffsetMs,
                boolean enableEventMessageTrack,
                List<Format> closedCaptionFormats,
                @Nullable PlayerTrackEmsgHandler playerEmsgHandler,
                @Nullable TransferListener transferListener,
                Allocator allocator) {
            DataSource dataSource = dataSourceFactory.createDataSource();
            if (transferListener != null) {
                dataSource.addTransferListener(transferListener);
            }
            DefaultSabrChunkSource source = new DefaultSabrChunkSource(
                    manifestLoaderErrorThrower,
                    manifest,
                    periodIndex,
                    adaptationSetIndices,
                    trackSelection,
                    trackType,
                    dataSource,
                    elapsedRealtimeOffsetMs,
                    maxSegmentsPerLoad,
                    enableEventMessageTrack,
                    closedCaptionFormats,
                    playerEmsgHandler);
            source.enableLivePrefetch(dataSourceFactory, transferListener);
            source.enableVodPrefetch(vodPrefetchDataSourceFactory, transferListener, prefetchedReadTracker, allocator);
            source.enableCacheWarming(new SabrCacheWarmer(warmingDataSourceFactory));
            source.setPieceDataSourceFactory(pieceDataSourceFactory, prefetchedReadTracker);
            return source;
        }

    }

    /**
     * Wraps the player's reads of a response asked for ahead of a video, e.g. to tell of them as of the requests it makes itself: its
     * load waits for them the same way (see SabrVodPrefetcher)
     */
    public interface PrefetchedReadTracker {
        DataSource track(DataSource dataSource);
    }

    private static final String TAG = DefaultSabrChunkSource.class.getSimpleName();
    /**
     * The SabrError of a stream's config the server found malformed (see #onChunkLoadError)
     */
    private static final String MALFORMED_CONFIG = "sabr.malformed_config";
    private static final String NO_AVAILABLE_FORMATS = "sabr.no_available_formats";
    private static final long LOW_BUFFER_US = 20_000_000;
    /**
     * Answers with no media in a row that are asked again from where the track's media ends (see noteAnswerWithoutMedia)
     */
    private static final int MAX_EMPTY_ANSWERS = 3;
    /**
     * Broken responses in a row whose chunk is loaded again (see onChunkLoadError), then the player's policy decides
     */
    private static final int MAX_BROKEN_RESPONSES = 3;
    private static final long END_OF_STREAM_SEEK_TOLERANCE_US = 500_000L; // 0.5 seconds
    private static final long NEAR_END_TOLERANCE_US = 700_000L; // 0.7 seconds
    /**
     * This many media requests in a row answered with no media near the period's end are the track's end (see maybeEndTrack): one
     * may be the server's, and the same request asked again brings the media
     */
    private static final int END_ANSWERS = 2;
    /**
     * Of a media segment, about: the first media chunk's length, before any segment of its format is received
     */
    private static final long DEFAULT_SEGMENT_DURATION_MS = 5_000;
    /**
     * Of a live stream at its head, the wait for its next segment (see maybeWaitForLiveSegment)
     */
    private static final long MIN_LIVE_WAIT_MS = 250;
    private static final long MAX_LIVE_WAIT_MS = 10_000;
    /**
     * The longest wait the server asks for before an init request is sent again (see maybeWaitForInit): a longer one fails the load
     * (see SabrExtractorInput#MIN_SWALLOW_BACKOFF_MS)
     */
    private static final long MAX_INIT_WAIT_MS = 15_000;
    /**
     * An init request answered this late with no init segment is its server's failure (see maybeWaitForInit)
     */
    private static final long LATE_INIT_ANSWER_MS = 3_000;
    /**
     * A live stream's media request comes as fast as the connection goes, as a video's does, when the server's head is this many
     * segments or more past the last one received (see getMediaRequestFlags): the segment asked for ends more than two segments before
     * the live end, and a response's segments (up to SabrLivePrefetcher#MAX_SEGMENTS_PER_RESPONSE) all exist
     */
    /* package */ static final int LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND = 4;
    /**
     * And the first one after a seek, when the place sought is this long before the head or more (see getLiveSeekFlag)
     */
    private static final long LIVE_SEEK_MIN_BEHIND_MS = 60_000;
    /**
     * How far a segment's start in the format's index may be from its header's, to be the same segment
     */
    private static final long MAX_INDEX_DIFFERENCE_MS = 20;
    @Nullable private static volatile LiveHeadWaitListener liveHeadWaitListener;
    @Nullable private static volatile TrackEndListener trackEndListener;
    private static volatile long maxBufferUs = Long.MAX_VALUE;
    private static volatile long maxBufferBytes = Long.MAX_VALUE;
    private final LoaderErrorThrower manifestLoaderErrorThrower;
    private final int[] adaptationSetIndices;
    private final int trackType;
    private final DataSource dataSource;
    private final long elapsedRealtimeOffsetMs;
    private final int maxSegmentsPerLoad;
    @Nullable private final PlayerTrackEmsgHandler playerTrackEmsgHandler;

    protected final RepresentationHolder[] representationHolders;

    private TrackSelection trackSelection;
    private FormatSelector formatSelector;
    private SabrManifest manifest;
    /**
     * How far past the position the track is loaded, as its next chunk is asked for (see #getNextChunk)
     */
    private long bufferedAheadUs = C.TIME_UNSET;
    /**
     * The media requests answered with no media in a row (see #noteAnswerWithoutMedia)
     */
    private int emptyAnswers;
    /**
     * The responses in a row that were broken (see BrokenResponseError, MAX_BROKEN_RESPONSES)
     */
    private int brokenResponses;
    private int periodIndex;
    private IOException fatalError;
    private boolean missingLastSegment;
    private long liveEdgeTimeUs;

    @Nullable private final SabrStream sabrStream;
    /**
     * By format, the media header whose segment start was last recorded (see recordSegmentStart)
     */
    private final Map<Integer, MediaHeader> recordedSegmentHeaders = new HashMap<>();
    @Nullable private final SabrSampleDeduplicator sampleDeduplicator;
    private final Map<String, String> sabrHeaders;
    private int nexChunkIdx = -1;
    private long pendingSeekTimeUs = C.TIME_UNSET;
    /**
     * Of a live stream: the next media chunk's request isn't sent before (elapsed realtime), see maybeWaitForLiveSegment
     */
    private long nextLiveLoadTimeMs = C.TIME_UNSET;
    /**
     * Of a video: the next media chunk's request isn't sent before (elapsed realtime), see maybeWaitForMedia
     */
    private long nextMediaLoadTimeMs = C.TIME_UNSET;
    /**
     * The next init chunk's request isn't sent before (elapsed realtime), see maybeWaitForInit
     */
    private long nextInitLoadTimeMs = C.TIME_UNSET;
    /**
     * The stream's NextRequestPolicy count when the last init chunk's request was made (see SabrStream#getNextRequestPolicyCount)
     */
    private int initRequestPolicyCount;
    /**
     * When the last init chunk's request was made, any wait the server asked for before it over (elapsed realtime)
     */
    private long initRequestMs = C.TIME_UNSET;
    /**
     * Of the last media chunk's request: its format's itag and the sequence number of the segment received last before it
     */
    private int liveRequestItag = -1;
    private long liveRequestSequenceNumber = -1;
    /**
     * Of a live stream with short segments (see SabrLivePrefetcher), null otherwise
     */
    @Nullable private SabrLivePrefetcher livePrefetcher;
    /**
     * How many segments of the format the last response held (see maybePrefetch): 1 till one says, and after a seek
     */
    private int liveSegmentsPerResponse = 1;
    /**
     * The newest segment's number when the last chunk was made, -1 for none since a seek
     */
    private long livePrefetchSequenceNumber = -1;
    /**
     * Of a video, null otherwise (see SabrVodPrefetcher)
     */
    @Nullable private SabrVodPrefetcher vodPrefetcher;
    @Nullable private SabrCacheWarmer cacheWarmer;
    /**
     * Of what's read by the video's direct URL (see SabrDirectSegment), as of what's asked for ahead
     */
    @Nullable private DataSource.Factory directDataSourceFactory;
    @Nullable private TransferListener directTransferListener;
    /**
     * The video's init segment took long to come, as one of a file its edge hasn't cached does: 1.3 to 4.9 s, a popular one's 14 to 56 ms
     * (2026-12-23)
     */
    private volatile boolean isInitSlow;
    /**
     * It was read by the direct URL, not from a SABR answer (see InitWatch): the server's own numbers of the segments weren't told
     */
    private volatile boolean isInitDirect;
    /**
     * Of the chunk made last (see #onBodyHeld)
     */
    @Nullable private volatile Runnable heldListener;
    /**
     * Of the format's segment before the last chunk that wasn't a seek's
     */
    @Nullable private MediaHeader vodHeader;
    private long lastPlaybackPositionUs;
    private long lastLoadPositionUs;
    /**
     * Of the session the last chunk's request was made with (see SabrManifest#getSessionId): a track loads one chunk at a time, so
     * a failed load is that chunk's
     */
    private int chunkSessionId;
    /**
     * Of a video's track that ends short of the period's duration (see maybeEndTrack): where its media ends, C.TIME_UNSET while not
     * known, and the format it's of. A seek forgets it (see getNextChunk).
     */
    private long trackEndUs = C.TIME_UNSET;
    @Nullable private String trackEndFormatId;
    /**
     * Why it's known (TrackEndListener's REASON_LAST_SEGMENT, REASON_NO_MEDIA or REASON_FORMAT_END)
     */
    private String trackEndReason = TrackEndListener.REASON_NO_MEDIA;
    /**
     * The media requests answered with no media near the period's end, in a row (see maybeEndTrack)
     */
    private int trackEndAnswers;
    /**
     * The player was told the track's end, and no media chunk was made since (see getNextChunk)
     */
    private boolean isTrackEndTold;

    /**
     * @param manifestLoaderErrorThrower Throws errors affecting loading of manifests.
     * @param manifest The initial manifest.
     * @param periodIndex The index of the period in the manifest.
     * @param adaptationSetIndices The indices of the adaptation sets in the period.
     * @param trackSelection The track selection.
     * @param trackType The type of the tracks in the selection.
     * @param dataSource A {@link DataSource} suitable for loading the media data.
     * @param elapsedRealtimeOffsetMs If known, an estimate of the instantaneous difference between
     *     server-side unix time and {@link SystemClock#elapsedRealtime()} in milliseconds, specified
     *     as the server's unix time minus the local elapsed time. If unknown, set to 0.
     * @param maxSegmentsPerLoad The maximum number of segments to combine into a single request. Note
     *     that segments will only be combined if their {@link Uri}s are the same and if their data
     *     ranges are adjacent.
     * @param enableEventMessageTrack Whether to output an event message track.
     * @param closedCaptionFormats The {@link Format Formats} of closed caption tracks to be output.
     * @param playerTrackEmsgHandler The {@link PlayerTrackEmsgHandler} instance to handle emsg
     *     messages targeting the player. Maybe null if this is not necessary.
     */
    public DefaultSabrChunkSource(
            LoaderErrorThrower manifestLoaderErrorThrower,
            SabrManifest manifest,
            int periodIndex,
            int[] adaptationSetIndices,
            TrackSelection trackSelection,
            int trackType,
            DataSource dataSource,
            long elapsedRealtimeOffsetMs,
            int maxSegmentsPerLoad,
            boolean enableEventMessageTrack,
            List<Format> closedCaptionFormats,
            @Nullable PlayerTrackEmsgHandler playerTrackEmsgHandler) {
        this.manifestLoaderErrorThrower = manifestLoaderErrorThrower;
        this.manifest = manifest;
        this.adaptationSetIndices = adaptationSetIndices;
        this.trackSelection = trackSelection;
        this.formatSelector = createFormatSelector(trackType, trackSelection);
        this.trackType = trackType;
        this.dataSource = dataSource;
        this.periodIndex = periodIndex;
        this.elapsedRealtimeOffsetMs = elapsedRealtimeOffsetMs;
        this.maxSegmentsPerLoad = maxSegmentsPerLoad;
        this.playerTrackEmsgHandler = playerTrackEmsgHandler;

        long periodDurationUs = manifest.getPeriodDurationUs(periodIndex);
        liveEdgeTimeUs = C.TIME_UNSET;
        
        sabrHeaders = createSabrHeaders();

        List<Representation> representations = getRepresentations();
        SabrStream stream = null;
        representationHolders = new RepresentationHolder[trackSelection.length()];
        for (int i = 0; i < representationHolders.length; i++) {
            Representation representation = representations.get(trackSelection.getIndexInTrackGroup(i));
            if (stream == null && RepresentationHolder.needsExtractor(representation)) {
                stream = manifest.getSabrStream(trackType);
                stream.setFormatSelector(formatSelector);
            }
            representationHolders[i] =
                    new RepresentationHolder(
                            periodDurationUs,
                            trackType,
                            representation,
                            enableEventMessageTrack,
                            closedCaptionFormats,
                            playerTrackEmsgHandler,
                            stream);
        }
        this.sabrStream = stream;
        this.sampleDeduplicator = stream != null ? new SabrSampleDeduplicator(stream) : null;

        // The server's hold was asked for ahead of the start (see SabrHeldStart): the first init request waits what's left of it
        long nowMs = SystemClock.elapsedRealtime();
        if (stream != null && stream.getHeldUntilMs() != C.TIME_UNSET && stream.getHeldUntilMs() > nowMs) {
            nextInitLoadTimeMs = Math.min(stream.getHeldUntilMs(), nowMs + MAX_INIT_WAIT_MS);
        }

        // A request of the stream that had no answer is sent again on the stream's next host (see moveToNextHost)
        if (stream != null && dataSource instanceof SabrNextHost.Receiver) {
            ((SabrNextHost.Receiver) dataSource).setNextHost(new SabrNextHost() {
                @Nullable
                @Override
                public String moveToNextHost(String unansweredUrl) {
                    return DefaultSabrChunkSource.this.moveToNextHost(unansweredUrl, HostFailure.UNANSWERED);
                }

                @Nullable
                @Override
                public String leaveSlowHost(String slowUrl) {
                    return DefaultSabrChunkSource.this.moveToNextHost(slowUrl, HostFailure.SLOW);
                }

                @Nullable
                @Override
                public String followAnsweringTrack() {
                    SabrManifest manifest = DefaultSabrChunkSource.this.manifest;

                    return manifest.followAnsweringTrack(trackType) ? manifest.getRequestUrl(trackType) : null;
                }

                @Override
                public void returnToHost(String answeredUrl) {
                    DefaultSabrChunkSource.this.manifest.returnToCdn(DefaultSabrChunkSource.this.trackType, answeredUrl);
                }

                @Override
                public void onBodyHeld() {
                    DefaultSabrChunkSource.this.onBodyHeld();
                }
            });
        }

        // Requests that crawl on host after host ask for a new session, swapped in while the player plays what it buffered (see
        // SabrManifest#requestSessionRenewal). Not a live stream's: one of its requests that crawls behind its head is ended and
        // asked again on its next host (see getMediaRequestFlags), with the session it has.
        if (stream != null && !manifest.isLive() && dataSource instanceof SabrSessionRenewal.Receiver) {
            ((SabrSessionRenewal.Receiver) dataSource).setSessionRenewal(new SabrSessionRenewal() {
                @Override
                public int getSessionId() {
                    return DefaultSabrChunkSource.this.manifest.getSessionId();
                }

                @Override
                public int getRequestSessionId() {
                    return chunkSessionId;
                }

                @Override
                public boolean renewSession(int requestSessionId) {
                    return DefaultSabrChunkSource.this.manifest.requestSessionRenewal(requestSessionId);
                }
            });
        }
    }

    /* package */ static Map<String, String> createSabrHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/x-protobuf");
        //headers.put("Accept-Encoding", "identity");
        headers.put("Accept", "application/vnd.yt-ump");

        return headers;
    }

    /**
     * Of a live stream with segments of up to 2 s: the next ones are asked for while the player loads one (see SabrLivePrefetcher)
     */
    /* package */ void enableLivePrefetch(DataSource.Factory dataSourceFactory, @Nullable TransferListener transferListener) {
        if (sabrStream != null && manifest.isLive()
                && manifest.liveSegmentTargetDurationSec <= SabrLivePrefetcher.MAX_SEGMENT_DURATION_SEC) {
            livePrefetcher = new SabrLivePrefetcher(dataSourceFactory, transferListener);
        }
    }

    /**
     * Of a video: while fewer responses at a time are too slow, the next ones are asked for while the player loads one (see
     * SabrVodPrefetcher)
     */
    /* package */ void enableVodPrefetch(DataSource.Factory dataSourceFactory, @Nullable TransferListener transferListener,
                                         PrefetchedReadTracker tracker, Allocator allocator) {
        if (sabrStream != null && !manifest.isLive() && (trackType == C.TRACK_TYPE_VIDEO || trackType == C.TRACK_TYPE_AUDIO)) {
            vodPrefetcher = new SabrVodPrefetcher(dataSourceFactory, transferListener, tracker::track, allocator, maxBufferBytes,
                    trackType == C.TRACK_TYPE_VIDEO);
            directDataSourceFactory = () -> tracker.track(dataSourceFactory.createDataSource());
            directTransferListener = transferListener;
        }
    }

    /**
     * Beside what's asked for ahead (see #enableVodPrefetch): once a response came too slowly, the edge is made to cache the segments ahead
     */
    /* package */ void enableCacheWarming(SabrCacheWarmer cacheWarmer) {
        if (vodPrefetcher != null) {
            this.cacheWarmer = cacheWarmer;
        }
    }

    /**
     * Beside #enableVodPrefetch, whose factory it's otherwise
     */
    /* package */ void setPieceDataSourceFactory(DataSource.Factory pieceDataSourceFactory, PrefetchedReadTracker tracker) {
        if (vodPrefetcher != null) {
            directDataSourceFactory = () -> tracker.track(pieceDataSourceFactory.createDataSource());
        }
    }

    /**
     * On the load's thread, see SabrNextHost#onBodyHeld
     */
    private void onBodyHeld() {
        SabrCacheWarmer warmer = cacheWarmer;
        Runnable heldListener = this.heldListener;

        if (warmer != null) {
            warmer.onHeld();

            if (heldListener != null) {
                heldListener.run();
            }
        }
    }

    /**
     * Of the players' load control: nothing is asked for further ahead than a player buffers, and what's kept of it counts toward the
     * same bytes (see SabrVodPrefetcher)
     */
    public static void setBufferLimits(int maxBufferMs, long maxBufferBytes) {
        maxBufferUs = maxBufferMs * 1_000L;
        DefaultSabrChunkSource.maxBufferBytes = maxBufferBytes;
    }

    /**
     * The player starts or catches up: for so long, what an edge is made to cache far ahead of it waits (see SabrCacheWarmer#holdFor)
     */
    public static void holdCacheWarming(long ms) {
        SabrCacheWarmer.holdFor(ms);
    }

    @Override
    public void release() {
        clearVodPrefetch();

        if (cacheWarmer != null) {
            cacheWarmer.release();
        }
    }

    /**
     * What's asked for ahead won't be read, or was asked of a session that isn't used any more
     */
    private void clearVodPrefetch() {
        if (vodPrefetcher != null) {
            vodPrefetcher.clear();
        }
    }

    private void onVodNetworkLeft() {
        if (vodPrefetcher != null) {
            vodPrefetcher.onNetworkLeft();
        }
    }

    @Override
    public void updateManifest(SabrManifest newManifest, int newPeriodIndex) {
        try {
            manifest = newManifest;
            periodIndex = newPeriodIndex;
            long periodDurationUs = manifest.getPeriodDurationUs(periodIndex);
            List<Representation> representations = getRepresentations();
            for (int i = 0; i < representationHolders.length; i++) {
                Representation representation = representations.get(trackSelection.getIndexInTrackGroup(i));
                representationHolders[i] =
                        representationHolders[i].copyWithNewRepresentation(periodDurationUs, representation);
            }
        } catch (BehindLiveWindowException e) {
            fatalError = e;
        }
    }

    @Override
    public void updateTrackSelection(TrackSelection trackSelection) {
        this.trackSelection = trackSelection;
        this.formatSelector = createFormatSelector(trackType, trackSelection);
    }

    @Override
    public long getAdjustedSeekPositionUs(long positionUs, SeekParameters seekParameters) {
        // Segments are aligned across representations, so any segment index will do.
        //for (RepresentationHolder representationHolder : representationHolders) {
        //    if (representationHolder.segmentIndex != null) {
        //        long segmentNum = representationHolder.getSegmentNum(positionUs);
        //        long firstSyncUs = representationHolder.getSegmentStartTimeUs(segmentNum);
        //        long secondSyncUs =
        //                firstSyncUs < positionUs && segmentNum < representationHolder.getSegmentCount() - 1
        //                        ? representationHolder.getSegmentStartTimeUs(segmentNum + 1)
        //                        : firstSyncUs;
        //        return Util.resolveSeekPositionUs(positionUs, seekParameters, firstSyncUs, secondSyncUs);
        //    }
        //}

        // Clamp a seek target that lands at/past the end of the video. Without this, seeking to
        // exactly periodDurationUs (e.g. the app's "pause on end" logic parking the player at
        // getDurationMs()) leaves nothing left to buffer, so getNextChunk() immediately re-signals
        // endOfStream, which re-triggers STATE_ENDED, which re-triggers that same seek-to-end logic
        // again - an infinite onTracksChanged()/STATE_ENDED loop every time playback reaches the end.
        for (RepresentationHolder representationHolder : representationHolders) {
            long periodDurationUs = representationHolder.periodDurationUs;
            if (periodDurationUs != C.TIME_UNSET && positionUs >= periodDurationUs) {
                // The constant is usually smaller than the real value in sabrStream.getEndOfStreamSeekToleranceMs()
                return Math.max(0, periodDurationUs - END_OF_STREAM_SEEK_TOLERANCE_US);
            }
        }
        // We don't have a segment index to adjust the seek position with yet.
        return positionUs;
    }

    @Override
    public void maybeThrowError() throws IOException {
        if (fatalError != null) {
            throw fatalError;
        } else {
            manifestLoaderErrorThrower.maybeThrowError();
        }
    }

    @Override
    public int getPreferredQueueSize(long playbackPositionUs, List<? extends MediaChunk> queue) {
        if (fatalError != null || trackSelection.length() < 2) {
            return queue.size();
        }
        int preferredQueueSize = trackSelection.evaluateQueueSize(playbackPositionUs, queue);
        if (preferredQueueSize < queue.size() && sampleDeduplicator != null) {
            sampleDeduplicator.reset(); // the queued chunks past the preferred size may be discarded
        }
        return preferredQueueSize;
    }

    @Override
    public void getNextChunk(long playbackPositionUs, long loadPositionUs, List<? extends MediaChunk> queue, ChunkHolder out) {
        if (fatalError != null) {
            return;
        }

        // The server asked for the player response again: the requests wait for the new session (see SabrManifest#requestSessionRefresh)
        if (sabrStream != null && manifest.isSessionRefreshPending()) {
            out.chunk = new SessionWaitChunk(dataSource, trackSelection.getSelectedFormat(), trackSelection.getSelectionReason(),
                    trackSelection.getSelectionData(), manifest);
            return;
        }

        lastPlaybackPositionUs = playbackPositionUs;
        lastLoadPositionUs = loadPositionUs;
        long bufferedDurationUs = loadPositionUs - playbackPositionUs;
        bufferedAheadUs = bufferedDurationUs;
        long timeToLiveEdgeUs = resolveTimeToLiveEdgeUs(playbackPositionUs);
        long presentationPositionUs =
                C.msToUs(manifest.availabilityStartTimeMs)
                        + C.msToUs(manifest.getPeriod(periodIndex).startMs)
                        + loadPositionUs;

        if (playerTrackEmsgHandler != null
                && playerTrackEmsgHandler.maybeRefreshManifestBeforeLoadingNextChunk(
                presentationPositionUs)) {
            return;
        }

        long nowUnixTimeUs = getNowUnixTimeUs();
        MediaChunk previous = queue.isEmpty() ? null : queue.get(queue.size() - 1);
        MediaChunkIterator[] chunkIterators = new MediaChunkIterator[trackSelection.length()];
        //for (int i = 0; i < chunkIterators.length; i++) {
        //    RepresentationHolder representationHolder = representationHolders[i];
        //    if (representationHolder.segmentIndex == null) {
        //        chunkIterators[i] = MediaChunkIterator.EMPTY;
        //    } else {
        //        long firstAvailableSegmentNum =
        //                representationHolder.getFirstAvailableSegmentNum(manifest, periodIndex, nowUnixTimeUs);
        //        long lastAvailableSegmentNum =
        //                representationHolder.getLastAvailableSegmentNum(manifest, periodIndex, nowUnixTimeUs);
        //        long segmentNum =
        //                getSegmentNum(
        //                        representationHolder,
        //                        previous,
        //                        loadPositionUs,
        //                        firstAvailableSegmentNum,
        //                        lastAvailableSegmentNum);
        //        if (segmentNum < firstAvailableSegmentNum) {
        //            chunkIterators[i] = MediaChunkIterator.EMPTY;
        //        } else {
        //            chunkIterators[i] =
        //                    new RepresentationSegmentIterator(
        //                            representationHolder, segmentNum, lastAvailableSegmentNum);
        //        }
        //    }
        //}

        trackSelection.updateSelectedTrack(
                playbackPositionUs, bufferedDurationUs, timeToLiveEdgeUs, queue, chunkIterators);

        RepresentationHolder representationHolder =
                representationHolders[trackSelection.getSelectedIndex()];

        // External captions contain the entire subtitle track in one sample.
        if (representationHolder.extractorWrapper == null && previous != null) {
            out.endOfStream = true;
            return;
        }

        if (representationHolder.extractorWrapper != null) {
            Representation selectedRepresentation = representationHolder.representation;
            RangedUri pendingInitializationUri = null;
            RangedUri pendingIndexUri = null;
            if (representationHolder.extractorWrapper.getSampleFormats() == null) {
                pendingInitializationUri = selectedRepresentation.getInitializationUri();
            }
            // No segment index in SABR
            //if (representationHolder.segmentIndex == null) {
            //    pendingIndexUri = selectedRepresentation.getIndexUri();
            //}
            //if (pendingInitializationUri != null || pendingIndexUri != null) {
            if (pendingInitializationUri != null) {
                // We have initialization and/or index requests to make.
                out.chunk = newInitializationChunk(representationHolder, dataSource,
                        trackSelection.getSelectedFormat(), trackSelection.getSelectionReason(),
                        trackSelection.getSelectionData(), pendingInitializationUri, pendingIndexUri);
                return;
            }
        }

        long periodDurationUs = representationHolder.periodDurationUs;
        boolean periodEnded = periodDurationUs != C.TIME_UNSET;

        if (queue.isEmpty()) {
            trackEndUs = C.TIME_UNSET; // a seek asks for another time: the end found before it isn't known from there
            trackEndAnswers = 0;
        }

        // FIX: fire ending event on a video end
        // Tolerance needed: on some (usually short/sponsor at end) videos, real segment duration falls a fraction
        // of a second short of periodDurationUs, so a strict ">=" never fires and getNextChunk() loops forever
        if (periodEnded && (loadPositionUs + NEAR_END_TOLERANCE_US) >= periodDurationUs) {
            // No segment index in SABR, so we can't compare per-segment boundaries like stock
            // DASH does — comparing loadPositionUs directly against periodDurationUs is the
            // SABR equivalent. Without this, getNextChunk() keeps firing "next chunk" requests
            // past the real end of the video forever, and the player never reaches STATE_ENDED.
            out.endOfStream = true;
            tellTrackEnd(TrackEndListener.REASON_DURATION, periodDurationUs);
            return;
        }

        // FIX: the track ends farther short of the duration than the tolerance, and its server said so (see maybeEndTrack)
        if (periodEnded && trackEndUs != C.TIME_UNSET && trackEndFormatId != null
                && trackEndFormatId.equals(trackSelection.getSelectedFormat().id)) {
            out.endOfStream = true;
            tellTrackEnd(trackEndReason, periodDurationUs);
            return;
        }

        // It loads again after its end was told (a seek back from it)
        if (isTrackEndTold) {
            isTrackEndTold = false;
            TrackEndListener listener = trackEndListener;

            if (listener != null) {
                listener.onTrackEnd(trackType, null, -1, -1);
            }
        }

        //if (representationHolder.getSegmentCount() == 0) {
        //    // The index doesn't define any segments.
        //    out.endOfStream = periodEnded;
        //    return;
        //}

        //long firstAvailableSegmentNum =
        //        representationHolder.getFirstAvailableSegmentNum(manifest, periodIndex, nowUnixTimeUs);
        //long lastAvailableSegmentNum =
        //        representationHolder.getLastAvailableSegmentNum(manifest, periodIndex, nowUnixTimeUs);

        //updateLiveEdgeTimeUs(representationHolder, lastAvailableSegmentNum);

        //long segmentNum =
        //        getSegmentNum(
        //                representationHolder,
        //                previous,
        //                loadPositionUs,
        //                firstAvailableSegmentNum,
        //                lastAvailableSegmentNum);
        //if (segmentNum < firstAvailableSegmentNum) {
        //    // This is before the first chunk in the current manifest.
        //    fatalError = new BehindLiveWindowException();
        //    return;
        //}
        //
        //if (segmentNum > lastAvailableSegmentNum
        //        || (missingLastSegment && segmentNum >= lastAvailableSegmentNum)) {
        //    // The segment is beyond the end of the period.
        //    out.endOfStream = periodEnded;
        //    return;
        //}

        //if (periodEnded && representationHolder.getSegmentStartTimeUs(segmentNum) >= periodDurationUs) {
        //    // The period duration clips the period to a position before the segment.
        //    out.endOfStream = true;
        //    return;
        //}

        //int maxSegmentCount =
        //        (int) Math.min(maxSegmentsPerLoad, lastAvailableSegmentNum - segmentNum + 1);
        //if (periodDurationUs != C.TIME_UNSET) {
        //    while (maxSegmentCount > 1
        //            && representationHolder.getSegmentStartTimeUs(segmentNum + maxSegmentCount - 1)
        //            >= periodDurationUs) {
        //        // The period duration clips the period to a position before the last segment in the range
        //        // [segmentNum, segmentNum + maxSegmentCount - 1]. Reduce maxSegmentCount.
        //        maxSegmentCount--;
        //    }
        //}

        long seekTimeUs = queue.isEmpty() ? loadPositionUs : C.TIME_UNSET;
        if (queue.isEmpty()) {
            nextLiveLoadTimeMs = C.TIME_UNSET; // a seek asks for another time, at once
            nextMediaLoadTimeMs = C.TIME_UNSET;
        }
        if (queue.isEmpty() && sampleDeduplicator != null) {
            sampleDeduplicator.reset(); // nothing is queued
        }
        if (sabrStream != null) {
            if (seekTimeUs != C.TIME_UNSET) {
                pendingSeekTimeUs = seekTimeUs;
            } else if (pendingSeekTimeUs != C.TIME_UNSET) {
                FormatId formatId = formatSelector.getSelectedFormatId();
                if (sabrStream.hasSegmentStartTime(formatId != null ? formatId.getItag() : -1)) {
                    pendingSeekTimeUs = C.TIME_UNSET; // the seek landed
                } else {
                    // FIX: the seek chunk failed (e.g. retried on an alternate media network) before
                    // any segment arrived. The stream time is reset to 0 at this point, so without the
                    // seek target the server would send segments from the start of the video.
                    Log.w(TAG, "Retrying the seek to " + C.usToMs(pendingSeekTimeUs) + "ms");
                    seekTimeUs = pendingSeekTimeUs;
                }
            }
        }
        out.chunk =
                newMediaChunk(
                        representationHolder,
                        dataSource,
                        trackType,
                        trackSelection.getSelectedFormat(),
                        trackSelection.getSelectionReason(),
                        trackSelection.getSelectionData(),
                        C.INDEX_UNSET, // TODO: does sabr has segment num?
                        //segmentNum,
                        //maxSegmentCount,
                        seekTimeUs);
    }

    @Override
    public void onChunkLoadCompleted(Chunk chunk) {
        if (chunk instanceof SessionWaitChunk) {
            return; // it made no request
        }

        brokenResponses = 0;
        boolean isServerLeft = false;

        if (livePrefetcher != null) {
            livePrefetcher.onChunkLoadCompleted();
        }

        if (chunk instanceof InitializationChunk) {
            InitializationChunk initializationChunk = (InitializationChunk) chunk;
            int trackIndex = trackSelection.indexOf(initializationChunk.trackFormat);
            RepresentationHolder representationHolder = representationHolders[trackIndex];
            // The null check avoids overwriting an index obtained from the manifest with one obtained
            // from the stream. If the manifest defines an index then the stream shouldn't, but in cases
            // where it does we should ignore it.
            //if (representationHolder.segmentIndex == null) {
            //    SeekMap seekMap = representationHolder.extractorWrapper.getSeekMap();
            //    if (seekMap != null) {
            //        representationHolders[trackIndex] =
            //                representationHolder.copyWithNewSegmentIndex(
            //                        new SabrWrappingSegmentIndex(
            //                                (ChunkIndex) seekMap,
            //                                representationHolder.representation.presentationTimeOffsetUs));
            //    }
            //}
            isServerLeft = maybeWaitForInit(chunk, representationHolder);
            // What its response held, for the app's start record (see SabrInitParts): an init asked for again says why
            SabrStream sabrStream = this.sabrStream;

            if (sabrStream != null) {
                SabrInitParts.put(chunk.dataSpec.uri.toString(), sabrStream.getInitResponseParts());
            }
        }
        if (playerTrackEmsgHandler != null) {
            playerTrackEmsgHandler.onChunkLoadCompleted(chunk);
        }
        recordSegmentStart(chunk);
        // FIX: the connection broke in the middle of the response, which ended the chunk early (see
        // SabrFragmentedMp4Adapter, SabrMatroskaAdapter). A media network that stalls is left as after a failed load.
        IOException responseError = sabrStream != null ? sabrStream.pollResponseError() : null;
        maybeWaitForLiveSegment(chunk, responseError);
        if (responseError != null && isEndpointConnectionFailure(chunk, responseError)
                && manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString(), getHostFailure(chunk, responseError))) {
            Log.w(TAG, "Requesting the rest of the segment on an alternate media network");
            onVodNetworkLeft();
        }
        // Where the other track goes when its own server doesn't answer (see SabrManifest#maybeUseNextCdn). Not one just left for its
        // answer (see maybeWaitForInit).
        if (sabrStream != null && responseError == null && chunk.bytesLoaded() > 0 && !(chunk instanceof SingleSampleMediaChunk)
                && !isServerLeft) {
            GoogleVideoHosts.markHostAnswered(chunk.getUri().toString());

            if (chunk instanceof MediaChunk) {
                manifest.onMediaLoaded();
            }
        }
        noteLiveSeekEnd(chunk);
        noteAnswerWithoutMedia(chunk);
        maybeEndTrack(chunk, responseError);
        maybeWaitForMedia(chunk, responseError);
    }

    /**
     * FIX: the first chunk of a live stream since a seek has the time asked for and one segment's length (see newMediaChunk), and its
     * server may send another segment. KQJRZY6Y #8: sent 74 s past the live end, it got the newest segment, and the video counted as
     * loaded to 24:01:18 with its media ending at 23:59:54: only the audio was loaded from then on (see CompositeSequenceableLoader).
     * Loaded up to where the segments that came end, it's asked for from there.
     */
    private void noteLiveSeekEnd(Chunk chunk) {
        SabrStream sabrStream = this.sabrStream;

        if (sabrStream == null || !(chunk instanceof BaseMediaChunk) || chunk.trackFormat.id == null
                || ((BaseMediaChunk) chunk).clippedStartTimeUs == C.TIME_UNSET) { // not a seek's
            return;
        }

        int trackIndex = trackSelection.indexOf(chunk.trackFormat);
        int iTag;

        try {
            iTag = Integer.parseInt(chunk.trackFormat.id);
        } catch (NumberFormatException e) {
            return;
        }

        long offsetUs = trackIndex >= 0 ? representationHolders[trackIndex].representation.presentationTimeOffsetUs : 0;

        if (offsetUs == 0 || sabrStream.getResponseFirstHeader(iTag) == null || !sabrStream.hasSegmentStartTime(iTag)) {
            return;
        }

        long endUs = sabrStream.getSegmentStartTimeMs(iTag) * 1_000L - offsetUs;

        if (endUs > 0 && endUs != chunk.endTimeUs) {
            Log.d(TAG, "The seek's segments end at " + C.usToMs(endUs) + " ms, not at " + C.usToMs(chunk.endTimeUs)
                    + " ms as asked for, track=" + trackType);
            ((BaseMediaChunk) chunk).setMediaEndTimeUs(endUs);
        }
    }

    /**
     * FIX: a video's media request answered with no media of its format (e.g. a redirect alone, or none yet). A SABR chunk's times are a
     * guess made with its request, so the track counted a segment as loaded that never came, and the player asked only for the other
     * track, behind that guess (see CompositeSequenceableLoader), till it caught up. ZMRGTQ7C #1: the audio's last load was 25 s old and
     * nothing of it was left, with 9.4 s of video ahead: 7.7 s of silence and a still picture. Loaded up to where its media ends, it's
     * asked for at once. A few in a row only: a server with nothing to give isn't asked in a loop. Not since a seek, where the media's
     * times aren't known, nor a live stream's (see maybeWaitForLiveSegment).
     */
    private void noteAnswerWithoutMedia(Chunk chunk) {
        SabrStream sabrStream = this.sabrStream;

        if (sabrStream == null || manifest.isLive() || !(chunk instanceof MediaChunk) || chunk instanceof SingleSampleMediaChunk
                || chunk.trackFormat.id == null) {
            return;
        }

        int iTag;

        try {
            iTag = Integer.parseInt(chunk.trackFormat.id);
        } catch (NumberFormatException e) {
            return;
        }

        if (sabrStream.getResponseFirstHeader(iTag) != null) {
            emptyAnswers = 0;
            return;
        }

        if (chunk.startTimeUs != C.TIME_UNSET && sabrStream.hasSegmentStartTime(iTag) && ++emptyAnswers <= MAX_EMPTY_ANSWERS) {
            Log.d(TAG, "An answer with no media: asked again from " + C.usToMs(chunk.startTimeUs) + " ms, track=" + trackType);
            ((MediaChunk) chunk).setWithoutMedia();
        }
    }

    /**
     * FIX: a video's track that ends short of the period's duration. SABR has no segment index: the end is told once the load
     * position is within NEAR_END_TOLERANCE_US of the duration (see getNextChunk), and the load position is the last chunk's end as
     * its request guessed it. A track whose last segment ends farther before the duration (a video's picture is often shorter than
     * its sound) is asked for its next segment, and the server answers with no media. The player waited on its last frame for a
     * renderer with nothing to come: KWBGDHPX's 32 end stalls, nine on 12-12 alone, each with one video request answered with no
     * media and the last video segment ending 0.7-3.7 s before the position, ended by the app 20 s (since 32.80.9, 3 s) later and
     * recorded as a stall.
     * <p>
     * The track ends with the segment its server numbered last, received whole (see isLastSegmentReceived): no request more. Short of
     * that number, END_ANSWERS such answers in a row are the track's end: each request was answered whole (no connection error, no
     * response ended early), by the server the stream still asks (not one that sent it elsewhere), with no media of the format, and
     * the format's last segment ends within a segment (DEFAULT_SEGMENT_DURATION_MS) of the period's end. With no segment received
     * since a seek, where the track ends is what its init segment's answer said (see SabrStream#getEndTimeMs): one such answer to a seek
     * past that is enough. DWKAC7K4 #1: a resume at 4:07.8 of a video whose AV1 formats end at 4:04.7 was answered with no media 568
     * times in 20.7 s. The next getNextChunk tells the end. Not a live stream's: its head waits (see maybeWaitForLiveSegment).
     */
    private void maybeEndTrack(Chunk chunk, @Nullable IOException responseError) {
        SabrStream sabrStream = this.sabrStream;

        if (sabrStream == null || manifest.isLive() || !(chunk instanceof MediaChunk)
                || chunk instanceof SingleSampleMediaChunk || chunk.trackFormat.id == null) {
            return;
        }

        int trackIndex = trackSelection.indexOf(chunk.trackFormat);
        String streamUrl = sabrStream.getUrl();
        int iTag;

        try {
            iTag = Integer.parseInt(chunk.trackFormat.id);
        } catch (NumberFormatException e) {
            return;
        }

        // Its last segment came, as its server numbered them: its end, with no request more (see isLastSegmentReceived)
        if (responseError == null && trackIndex >= 0 && isLastSegmentReceived(sabrStream, iTag)) {
            RepresentationHolder holder = representationHolders[trackIndex];

            if (holder.periodDurationUs != C.TIME_UNSET) {
                trackEndUs = sabrStream.getSegmentStartTimeMs(iTag) * 1_000L - holder.representation.presentationTimeOffsetUs;
                trackEndFormatId = chunk.trackFormat.id;
                trackEndReason = TrackEndListener.REASON_LAST_SEGMENT;
                trackEndAnswers = 0;
                Log.d(TAG, "Last segment " + sabrStream.getEndSegmentNumber(iTag) + " received, "
                        + C.usToMs(holder.periodDurationUs - trackEndUs) + " ms before the end: the track ends there, track=" + trackType);
                return;
            }
        }

        // Each request's URL is the stream's with its number added (see SabrManifest#getRequestUrl). Anything but a whole answer
        // with no media from the stream's own server ends the row.
        if (responseError != null || trackIndex < 0 || sabrStream.getResponseFirstHeader(iTag) != null || streamUrl == null
                || !chunk.dataSpec.uri.toString().startsWith(streamUrl)) {
            trackEndAnswers = 0;
            return;
        }

        RepresentationHolder representationHolder = representationHolders[trackIndex];
        long periodDurationUs = representationHolder.periodDurationUs;
        // A video segment's length, about, whatever the track's own (a last one is short, an audio one 10 s): no more of a track
        // is given up than that
        long segmentUs = DEFAULT_SEGMENT_DURATION_MS * 1_000L;

        if (periodDurationUs == C.TIME_UNSET) {
            return;
        }

        // None since a seek (see SabrStream#reset): what its init said
        if (!sabrStream.hasSegmentStartTime(iTag)) {
            long initEndUs = sabrStream.getEndTimeMs(iTag) * 1_000L - representationHolder.representation.presentationTimeOffsetUs;

            if (initEndUs > 0 && pendingSeekTimeUs != C.TIME_UNSET && pendingSeekTimeUs >= initEndUs) {
                trackEndUs = initEndUs;
                trackEndFormatId = chunk.trackFormat.id;
                trackEndReason = TrackEndListener.REASON_FORMAT_END;
                Log.d(TAG, "The seek to " + C.usToMs(pendingSeekTimeUs) + " ms is past the format's end, " + C.usToMs(initEndUs)
                        + " ms: the track ends there, track=" + trackType);
            }

            return;
        }

        long endUs = sabrStream.getSegmentStartTimeMs(iTag) * 1_000L - representationHolder.representation.presentationTimeOffsetUs;

        if (periodDurationUs - endUs > segmentUs) {
            trackEndAnswers = 0;
            return;
        }

        // One such answer isn't the end yet: in mid-video a request answered with no media brought it when asked again (KWBGDHPX
        // #78-#82, #142, each one answer with none), and the track's last seconds would be given up for that. The same answer to
        // the same request asked again is.
        if (++trackEndAnswers < END_ANSWERS) {
            return;
        }

        trackEndUs = endUs;
        trackEndFormatId = chunk.trackFormat.id;
        trackEndReason = TrackEndListener.REASON_NO_MEDIA;
        Log.d(TAG, "No media " + C.usToMs(periodDurationUs - endUs) + " ms before the end: the track ends there, track=" + trackType);
    }

    /**
     * The segment received last of the format is the last its server has (see SabrProcessor#getEndSegmentNumber): its track ends with
     * it, without asking for the next and being answered with no media, twice (see END_ANSWERS), which also left out a track whose end
     * came right after a seek. Not of a live stream, whose number is its head's.
     */
    private boolean isLastSegmentReceived(SabrStream sabrStream, int iTag) {
        if (manifest.isLive() || !sabrStream.hasSegmentStartTime(iTag)) {
            return false;
        }

        long endSegmentNumber = sabrStream.getEndSegmentNumber(iTag);
        long lastSequenceNumber = getLastSequenceNumber(iTag);

        return endSegmentNumber > 0 && lastSequenceNumber >= endSegmentNumber;
    }

    /**
     * The player is told the track's end (see getNextChunk)
     *
     * @param reason one of TrackEndListener's
     */
    private void tellTrackEnd(String reason, long periodDurationUs) {
        isTrackEndTold = true;
        TrackEndListener listener = trackEndListener;

        if (listener == null) {
            return;
        }

        FormatId formatId = formatSelector.getSelectedFormatId();
        int iTag = formatId != null ? formatId.getItag() : -1;
        // Where its last segment ends, as its media header said, in the player's time: with none since a seek, where its format does, -1
        // when it isn't known
        long offsetMs = representationHolders[trackSelection.getSelectedIndex()].representation.presentationTimeOffsetUs / 1_000;
        long endMs = sabrStream != null && sabrStream.hasSegmentStartTime(iTag) ? sabrStream.getSegmentStartTimeMs(iTag) - offsetMs
                : TrackEndListener.REASON_FORMAT_END.equals(reason) ? C.usToMs(trackEndUs) : -1;
        listener.onTrackEnd(trackType, reason, endMs, C.usToMs(periodDurationUs));
    }

    /**
     * Told when a video's or a finished stream's track is told its end (see getNextChunk), and when it loads again after that (a
     * seek back), e.g. for the app's diagnostics: a stall at a video's end didn't say whether each track had been told its end. On
     * the playback thread.
     */
    public interface TrackEndListener {
        /**
         * The load position came within the tolerance of the period's duration
         */
        String REASON_DURATION = "duration";
        /**
         * Short of that, a media request was answered with no media (see maybeEndTrack)
         */
        String REASON_NO_MEDIA = "no_media";
        /**
         * Its last segment, as its server numbered them, was received (see isLastSegmentReceived)
         */
        String REASON_LAST_SEGMENT = "last_segment";
        /**
         * It was sought past its format's end, as the init segment's answer said, and was answered with no media (see maybeEndTrack)
         */
        String REASON_FORMAT_END = "format_end";

        /**
         * @param trackType the chunk source's, e.g. C#TRACK_TYPE_VIDEO
         * @param reason why the end was told, null when the track loads again after it
         * @param endMs where the track's last segment ends in the video's time, -1 when not known (or it loads again)
         * @param durationMs the period's duration, -1 when it loads again
         */
        void onTrackEnd(int trackType, @Nullable String reason, long endMs, long durationMs);
    }

    public static void setTrackEndListener(@Nullable TrackEndListener listener) {
        trackEndListener = listener;
    }

    /**
     * Where the media chunk's first segment began, as its media header said, for the app (see SabrSegmentTimes): its own start was guessed
     * when it was asked for. A response can bring several segments, so it's the first one's of the response, not the format's last
     * (0FGP15AC, PR28S9PF: a start from 0:00 had its video "from 0:03.8"). One that brought none (a live stream's head wait, an answer with
     * no media) has no first header: it's no segment of its own.
     */
    private void recordSegmentStart(Chunk chunk) {
        SabrStream sabrStream = this.sabrStream;

        if (!(chunk instanceof MediaChunk) || chunk instanceof SingleSampleMediaChunk || sabrStream == null || chunk.trackFormat.id == null) {
            return;
        }

        int trackIndex = trackSelection.indexOf(chunk.trackFormat);
        int iTag;

        try {
            iTag = Integer.parseInt(chunk.trackFormat.id);
        } catch (NumberFormatException e) {
            return;
        }

        MediaHeader header = sabrStream.getResponseFirstHeader(iTag);

        if (trackIndex < 0 || header == null || header == recordedSegmentHeaders.get(iTag)) {
            return;
        }

        recordedSegmentHeaders.put(iTag, header);
        long startMs = sabrStream.getFirstSegmentStartMs(iTag);

        if (startMs < 0) {
            return;
        }

        // In the player's time: a live stream's timeline starts at its start segment's (see SabrManifestParser)
        long offsetMs = representationHolders[trackIndex].representation.presentationTimeOffsetUs / 1_000;
        SabrSegmentTimes.put(chunk.dataSpec.uri.toString(), startMs - offsetMs);
    }

    @Override
    public boolean onChunkLoadError(Chunk chunk, boolean cancelable, Exception e, long blacklistDurationMs) {
        Throwable cause = e.getCause();

        if (cause instanceof BrokenResponseError) {
            // What the response was, told with the error (T33S5T0B: a part id of 109 where the response began): its type, and whether it
            // came encoded or short of its length, which an engine's connection may handle unlike another's
            ((BrokenResponseError) cause).setResponse(getResponseHeader(chunk, "Content-Type"), getResponseHeader(chunk, "Content-Encoding"),
                    parseLength(getResponseHeader(chunk, "Content-Length")), chunk.bytesLoaded());

            if (chunk.dataSpec.uri != null) {
                ((BrokenResponseError) cause).setHost(chunk.dataSpec.uri.getHost());
            }
        }

        Log.e(TAG, "Chunk load failed: " + e.getMessage());

        // Which media server said it: what the user is told names it (see SabrStreamError#getHost)
        if (cause instanceof SabrStreamError && chunk.dataSpec.uri != null) {
            ((SabrStreamError) cause).setHost(chunk.dataSpec.uri.getHost());
        }

        // FIX: the server asks for the player response again, e.g. as the session expires about 6 h into a video. The chunk is
        // loaded again with a new session, swapped in while the player plays what it buffered (see SabrManifest#requestSessionRefresh).
        // Before, the player was failed and the app reloaded the video: the playback stopped for about 3 s (SmartTube #6478). One
        // that can't be dropped (the player read from it) is failed as before.
        //
        // Asked for without the server's token: a session fetched with it was refused at its first request each time one is told of,
        // sabr.no_video_selected or no_audio_selected (13 of 13, e.g. XXYQ9VD0 #1, 94BBZWTG #1, #2), and the player response fetched
        // without it played on. Asked again soon after, the stream fails and the app reloads the video with the token.
        //
        // Not before anything played: the client doesn't give this video (8 starts of the 13), and the app asks the next one.
        if (cause instanceof SabrReloadPlayerError && cancelable && sabrStream != null && manifest.isMediaLoaded()
                && manifest.requestSessionRefresh(chunkSessionId, null)) {
            Log.w(TAG, "Loading the chunk again with a new SABR session");
            resetSampleDeduplicator(); // the chunk is discarded with its samples
            return true;
        }

        // The server found the stream's config malformed: the same, with a new session asked for (the player response again, its config
        // with it), while the player plays what it buffered. The error was made fatal, and it surfaced only as the playback ran out of
        // its buffer, then the app reloaded the video with a fresh player response, which played on (XHQ422KW #1, #2: 43.6 s and 39.9 s
        // after the refused chunk). Not another protocol error: a fresh session was refused sabr.no_video_selected at once (C407H0FY
        // #6). One asked for too soon after the last is taken as one that didn't help (see SabrManifest#requestSessionRefresh).
        //
        // Nor one that says it has none of the stream's formats, which its other servers have: 7BXY6FG3 #3, #6, an ISP's cache node a
        // redirect had sent the stream to; the player played its last 25-38 s with nothing loading, then the reload took 36.6 and 6.3 s.
        // Its network is avoided, or the new session's first request would be sent back to it (see GoogleVideoHosts#avoidRedirect).
        if (cause instanceof SabrProtocolError && cancelable && sabrStream != null) {
            String type = ((SabrProtocolError) cause).type;
            boolean isWithoutFormats = NO_AVAILABLE_FORMATS.equals(type);

            if (isWithoutFormats) {
                GoogleVideoHosts.markNetworkAvoided(chunk.dataSpec.uri.toString());
            }

            if ((isWithoutFormats || MALFORMED_CONFIG.equals(type)) && manifest.requestSessionRefresh(chunkSessionId, null)) {
                Log.w(TAG, type + ": loading the chunk again with a new SABR session");
                resetSampleDeduplicator(); // the chunk is discarded with its samples
                return true;
            }
        }

        if (cause instanceof SabrProtocolError) {
            // What was refused, and whether with a session just fetched again: the error is parsed from the response alone
            ((SabrProtocolError) cause).setRequest(manifest.getLastRequest(trackType), manifest.getSessionAgeMs(),
                    manifest.getPoToken());
        }

        // Refused with HTTP 401 or 403: the same, kept for the app by the error (see SabrRefusedRequest)
        SabrRefusedRequest.onLoadError(e, manifest.getLastRequest(trackType), manifest.getSessionAgeMs(), manifest.getPoToken());

        // A reload request is not a transport failure. Handing it back as "handled" would
        // retry the very same request at full speed. Let it fall through to the
        // LoadErrorHandlingPolicy, which fails the load: the app reloads the video with the token.
        if (cause instanceof SabrReloadPlayerError || cause instanceof SabrBackoffError || cause instanceof PoTokenError
                || cause instanceof SabrProtocolError) {
            Log.e(TAG, "SABR control signal, letting the error policy decide: " + cause.getMessage());
            return false;
        }

        if (!cancelable) {
            return false;
        }

        // The response was broken or read out of step (see BrokenResponseError): a new one may not be. The loader never tries one again
        // (it's an UnexpectedLoaderException to it), so the track ended there and the app reloaded the video once its buffer was played
        // (APVV5MR8 #1). On the stream's next host from the second in a row, as the server may be what breaks them.
        //
        // So is one that ended early, in the middle of a part. The loader's own next try goes on where the last one stopped (see
        // ContainerMediaChunk#load), as in a file, but the server makes each SABR answer anew: read from there, it's out of step. That
        // is what broke APVV5MR8 #1's: two EOFExceptions, the second while the bytes of the first try were skipped, then media whose
        // header had been skipped with them.
        if (sabrStream != null && brokenResponses < MAX_BROKEN_RESPONSES
                && (cause instanceof BrokenResponseError || chunk.bytesLoaded() > 0 && hasCause(e, EOFException.class))) {
            brokenResponses++;
            Log.w(TAG, "Broken response " + brokenResponses + ": loading the chunk again");

            if (brokenResponses > 1 && manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString(), HostFailure.SLOW)) {
                onVodNetworkLeft();
            }

            resetSampleDeduplicator(); // the chunk is discarded with its samples
            return true;
        }

        // The server has no such video (HTTP 404), which its other servers may: every client's URLs named it, and each was given up for it.
        // E4BHS0RP #14-#26: the audio, then the video of TV, VISIONOS, TV_SAMSUNG and TV_DOWNGRADED, four requests each, then none played
        // for 34 s, while another server gave the other track at 12-15 Mbps. Avoided, or new formats' stream would start there again.
        // Not a live stream's: a segment not made yet, or gone, is one everywhere.
        if (!(chunk instanceof SingleSampleMediaChunk) && sabrStream != null && !manifest.isLive() && isNotFound(e)) {
            String url = chunk.dataSpec.uri.toString();
            GoogleVideoHosts.markNetworkAvoided(url);

            if (manifest.maybeUseNextCdn(url, HostFailure.UNREACHABLE)) {
                Log.w(TAG, "HTTP 404, retrying the SABR request on an alternate media network");
                onVodNetworkLeft();
                resetSampleDeduplicator(); // the chunk is discarded with its samples
                return true;
            }
        }

        if (!(chunk instanceof SingleSampleMediaChunk) && isEndpointConnectionFailure(chunk, e)) {
            if (!ValidatedNetwork.isAvailable()) {
                // Offline: the failure says nothing about the media network, don't leave it or mark it failed
                Log.w(TAG, "No validated network, keeping the SABR media network");
                return false;
            }

            if (manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString(), getHostFailure(chunk, e))) {
                Log.w(TAG, "Retrying SABR request on an alternate media network");
                onVodNetworkLeft();
                resetSampleDeduplicator(); // the chunk is discarded with its samples
                return true;
            }

            // All representations use the same SABR endpoint. Do not rapidly
            // blacklist qualities when the endpoint itself is unreachable.
            return false;
        }
        if (playerTrackEmsgHandler != null
                && playerTrackEmsgHandler.maybeRefreshManifestOnLoadingError(chunk)) {
            resetSampleDeduplicator(); // the chunk is discarded with its samples
            return true;
        }
        // Workaround for missing segment at the end of the period
        //if (!manifest.dynamic && chunk instanceof MediaChunk
        //        && e instanceof InvalidResponseCodeException
        //        && ((InvalidResponseCodeException) e).responseCode == 404) {
        //    RepresentationHolder representationHolder =
        //            representationHolders[trackSelection.indexOf(chunk.trackFormat)];
        //    int segmentCount = representationHolder.getSegmentCount();
        //    if (segmentCount != SabrSegmentIndex.INDEX_UNBOUNDED && segmentCount != 0) {
        //        long lastAvailableSegmentNum = representationHolder.getFirstSegmentNum() + segmentCount - 1;
        //        if (((MediaChunk) chunk).getNextChunkIndex() > lastAvailableSegmentNum) {
        //            missingLastSegment = true;
        //            return true;
        //        }
        //    }
        //}
        boolean blacklisted = blacklistDurationMs != C.TIME_UNSET
                && trackSelection.blacklist(trackSelection.indexOf(chunk.trackFormat), blacklistDurationMs);
        if (blacklisted) {
            resetSampleDeduplicator(); // the chunk is discarded with its samples
        }
        return blacklisted;
    }

    /**
     * The init chunk's request was answered with no init segment, and the server asked to wait: it holds the stream till a moment it
     * names (each start of a WEB stream on a DuneHD, KKSJMSQX: 0 KB, 3.6 to 4.6 s with no row, then the last 8 waits kept, asked about
     * 60 ms apart, counting down to the moment the media came). The chunk source asks for the init segment again as soon as the answer
     * ends (see getNextChunk), and each time gets the same: the next request waits what was asked for. A wait over MAX_INIT_WAIT_MS
     * fails the load instead (see SabrExtractorInput). A live stream's init too: its own wait is for its media chunks only (see
     * maybeWaitForLiveSegment), and a live stream opened at its head whose inits were answered with no init segment and a 5 s wait
     * asked again at once, 332 requests in 7.4 s, till the user left (electriceel FD9EZWET, RP4vFAkGZTU).
     * <p>
     * One that was held for LATE_INIT_ANSWER_MS or more first isn't that hold, which is told at once: the server tried to get the video and
     * couldn't. The stream goes to its next server, with no wait. D05JQFRW #3: one server answered a video's init three times without its
     * segment, after 7.0, 9.6 and 7.1 s, was asked again after the 2 and 4 s it asked for, and the video never played (#2, #8 the same).
     *
     * @return whether the stream left the server for its answer
     */
    private boolean maybeWaitForInit(Chunk chunk, RepresentationHolder representationHolder) {
        if (sabrStream == null || representationHolder.extractorWrapper == null
                || representationHolder.extractorWrapper.getSampleFormats() != null) {
            return false; // the init segment came
        }

        // The wait is the last one asked for: one asked before this request was made isn't its answer's
        int backoffMs = sabrStream.getBackoffTimeMs();

        if (sabrStream.getNextRequestPolicyCount() == initRequestPolicyCount || backoffMs <= 0) {
            return false;
        }

        long nowMs = SystemClock.elapsedRealtime();

        if (initRequestMs != C.TIME_UNSET && nowMs - initRequestMs >= LATE_INIT_ANSWER_MS && ValidatedNetwork.isAvailable()
                && manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString(), HostFailure.CONNECTION)) {
            Log.w(TAG, "No init segment after " + (nowMs - initRequestMs) + " ms: asking an alternate media network");
            onVodNetworkLeft();
            return true;
        }

        long waitMs = Math.min(backoffMs, MAX_INIT_WAIT_MS);
        nextInitLoadTimeMs = nowMs + waitMs;
        Log.d(TAG, "No init segment: the next init request waits " + waitMs + " ms");

        return false;
    }

    /**
     * A video's media request was answered with no media of its format, and the server asked to wait: asked again before that, it says the
     * same. DWKAC7K4 #1: 568 requests in 20.7 s, each answered with a wait of 2 s. The next one waits what was asked for,
     * MAX_INIT_WAIT_MS at most. An answer that asks for no wait is asked again at once (see noteAnswerWithoutMedia), and so is one that
     * sent the stream to another server.
     */
    private void maybeWaitForMedia(Chunk chunk, @Nullable IOException responseError) {
        SabrStream sabrStream = this.sabrStream;
        String streamUrl = sabrStream != null ? sabrStream.getUrl() : null;

        if (streamUrl == null || responseError != null || manifest.isLive() || !(chunk instanceof MediaChunk)
                || chunk instanceof SingleSampleMediaChunk || chunk.trackFormat.id == null || trackEndUs != C.TIME_UNSET
                || !sabrStream.hasResponsePolicy() || !chunk.dataSpec.uri.toString().startsWith(streamUrl)) {
            return;
        }

        int iTag;

        try {
            iTag = Integer.parseInt(chunk.trackFormat.id);
        } catch (NumberFormatException e) {
            return;
        }

        int backoffMs = sabrStream.getBackoffTimeMs();

        if (backoffMs <= 0 || sabrStream.getResponseFirstHeader(iTag) != null) {
            return;
        }

        long waitMs = Math.min(backoffMs, MAX_INIT_WAIT_MS);
        nextMediaLoadTimeMs = SystemClock.elapsedRealtime() + waitMs;
        Log.d(TAG, "No media: the next request waits " + waitMs + " ms, track=" + trackType);
    }

    /**
     * A live stream's request for the segment after its newest is answered with no media while that segment doesn't exist (at once,
     * or after the server held it a few seconds). Asked again at once, the same: requests in a loop, tens a second (seen 2026-11-15,
     * the audio track's, until the app reloaded the stream). The next one waits the backoff the server asks for (see
     * NextRequestPolicy), else a quarter of a segment.
     *
     * @param responseError what ended its response early, null for one that came whole
     */
    private void maybeWaitForLiveSegment(Chunk chunk, @Nullable IOException responseError) {
        if (!manifest.isLive() || sabrStream == null || !(chunk instanceof MediaChunk) || liveRequestItag == -1) {
            return;
        }

        int itag = liveRequestItag;
        liveRequestItag = -1;

        // After a seek, the stream has none until one comes (see SabrStream#reset)
        if (sabrStream.hasSegmentStartTime(itag) && getLastSequenceNumber(itag) > liveRequestSequenceNumber) {
            return; // a new segment came
        }

        MediaHeader newestHeader = sabrStream.getNewestHeader(itag);
        long newestSequenceNumber = newestHeader != null && newestHeader.hasSequenceNumber() ? newestHeader.getSequenceNumber() : -1;

        if (isLiveSegmentCut(responseError, newestSequenceNumber, liveRequestSequenceNumber, sabrStream.getLiveHeadSequenceNumber())) {
            return;
        }

        int backoffMs = sabrStream.getBackoffTimeMs();
        long waitMs = backoffMs > 0
                ? Math.min(backoffMs, MAX_LIVE_WAIT_MS)
                : Math.max(MIN_LIVE_WAIT_MS, manifest.liveSegmentTargetDurationSec * 1_000L / 4);
        nextLiveLoadTimeMs = SystemClock.elapsedRealtime() + waitMs;
        Log.d(TAG, "No new live segment: the next request waits " + waitMs + " ms");

        LiveHeadWaitListener listener = liveHeadWaitListener;

        if (listener != null) {
            long headTimeMs = sabrStream.getLiveHeadTimeMs();
            long offsetMs = representationHolders.length > 0 ? representationHolders[0].representation.presentationTimeOffsetUs / 1_000 : 0;
            listener.onLiveHead(headTimeMs >= offsetMs ? headTimeMs - offsetMs : -1);
            listener.onLiveHeadWait(trackType, waitMs);
        }
    }

    /**
     * The segment a live stream's request asked for exists, and its response broke off before it came whole (its connection failed, or
     * the app ended one that crawled, see the app's CrawlCutDataSource): it's asked for again at once, as a video's is. Taken for the
     * head's wait, a rewound 4K stream waited 1.25 s for a segment 182 behind the head, and the app, told of a wait there, took the
     * stream for one that ended and reloaded it at its live end (2026-12-21). A response that came whole with no media isn't cut, however
     * far behind the head: asked again at once, it loops.
     *
     * @param newestSequenceNumber of the format's segment whose header came last, its media maybe not, -1 for none since a seek
     * @param lastSequenceNumber of the format's segment received last before the request, -1 for none since a seek
     */
    /* package */ static boolean isLiveSegmentCut(@Nullable IOException responseError, long newestSequenceNumber, long lastSequenceNumber,
                                                  long headSequenceNumber) {
        return responseError != null
                && (newestSequenceNumber > lastSequenceNumber || isBehindLiveHead(lastSequenceNumber, headSequenceNumber));
    }

    /**
     * See LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND. False when either isn't known.
     */
    private static boolean isBehindLiveHead(long lastSequenceNumber, long headSequenceNumber) {
        return lastSequenceNumber >= 0 && headSequenceNumber >= 0
                && headSequenceNumber - lastSequenceNumber >= LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND;
    }

    /**
     * Told when a live stream's request for the segment after its newest got none, the segment not there yet, and the next request
     * waits (see maybeWaitForLiveSegment), e.g. for the app's diagnostics: a start at the head that waited for the stream had no row
     * for it. On the loader's thread.
     */
    public interface LiveHeadWaitListener {
        /**
         * @param trackType the chunk source's, e.g. C#TRACK_TYPE_VIDEO
         * @param waitMs how long the next request waits
         */
        void onLiveHeadWait(int trackType, long waitMs);

        /**
         * Told before each wait: where the newest segment the server has begins, on the player's timeline
         *
         * @param positionMs -1 when the server hasn't said
         */
        default void onLiveHead(long positionMs) {
        }
    }

    public static void setLiveHeadWaitListener(@Nullable LiveHeadWaitListener listener) {
        liveHeadWaitListener = listener;
    }

    /**
     * Of a live stream with short segments: the request for the next segment is served by its response asked for ahead, if any, and
     * the ones after it are asked for, up to the head (see SabrLivePrefetcher)
     *
     * @return the data source of the chunk's request
     */
    private DataSource maybePrefetch(int trackType, int iTag, boolean isSeek) {
        SabrLivePrefetcher prefetcher = livePrefetcher;

        if (prefetcher == null || sabrStream == null) {
            return dataSource;
        }

        if (isSeek) {
            prefetcher.clear(); // another time
            liveSegmentsPerResponse = 1;
            livePrefetchSequenceNumber = -1;

            // A retry at the head waits (see newMediaChunk): nothing after it exists yet. Nor of 1 s segments: a response holds the
            // ones after the one asked for too (see prefetchAhead), so the seek's own brings the next ones, and asking for them as well
            // would load them twice while the start waits
            if (nextLiveLoadTimeMs != C.TIME_UNSET || manifest.liveSegmentTargetDurationSec < 2) {
                return dataSource;
            }

            // Which segment the seek brings first isn't known till it comes. Its number isn't worked out from the target's time: the
            // head's time isn't known here, and from the target duration alone the number drifts (2 s segments of a 29.97 fps stream
            // are 2.002 s), while one off asks for a segment the player doesn't read. The ones after it are asked for as soon as its
            // header is read, while its media loads, not once the chunk is loaded: a live start fetched the 2 s segments it needed one
            // after another, at about a second or more each (CQHM6BGP hMzTblhfTvc: ready at 4068 ms, after a second audio segment
            // that took 1771 ms).
            SabrManifest seekManifest = manifest;
            int bitrate = trackSelection.getSelectedFormat().bitrate;
            return new SabrLivePrefetcher.FirstSegmentDataSource(dataSource,
                    () -> prefetchAfterFirstSegment(prefetcher, seekManifest, trackType, iTag, bitrate));
        }

        MediaHeader last = sabrStream.getInitializedFormat(iTag);

        if (last == null || !sabrStream.hasSegmentStartTime(iTag) || !last.hasSequenceNumber()) {
            return dataSource;
        }

        updateLiveSegmentsPerResponse(last.getSequenceNumber());
        DataSource chunkDataSource = prefetcher.dataSourceFor(iTag, last.getSequenceNumber() + 1L, dataSource);
        long targetDurationMs = manifest.liveSegmentTargetDurationSec * 1_000L;
        int segmentsPerResponse = liveSegmentsPerResponse;
        int maxPrefetchBytes = SabrLivePrefetcher.getMaxResponseBytes(
                trackSelection.getSelectedFormat().bitrate, targetDurationMs, segmentsPerResponse);
        // The one after last is the player's own request
        prefetchAhead(prefetcher, manifest, trackType, iTag, last, 1, segmentsPerResponse, maxPrefetchBytes);

        return chunkDataSource;
    }

    /**
     * On a seek's chunk's loading thread, before each read (see SabrLivePrefetcher.FirstSegmentDataSource): once the seek's first
     * segment came, the ones after it are asked for, the player's next request first
     *
     * @return whether it came
     */
    private boolean prefetchAfterFirstSegment(SabrLivePrefetcher prefetcher, SabrManifest manifest, int trackType, int iTag,
                                              int bitrate) {
        SabrStream stream = Assertions.checkNotNull(sabrStream);
        // Its header, read before its media: the segment ended only at its MEDIA_END, about when the player asks for the next itself
        MediaHeader first = stream.getNewestHeader(iTag);

        if (first == null || !first.hasSequenceNumber()) {
            return false;
        }

        int maxPrefetchBytes = SabrLivePrefetcher.getMaxResponseBytes(bitrate, manifest.liveSegmentTargetDurationSec * 1_000L, 1);
        prefetchAhead(prefetcher, manifest, trackType, iTag, first, 0, 1, maxPrefetchBytes);

        return true;
    }

    /**
     * Asks for PREFETCH_COUNT segments after the newest one received, none past the head
     *
     * @param firstStep of the first one asked for, in responses past the one after last: 0 for that one
     */
    private void prefetchAhead(SabrLivePrefetcher prefetcher, SabrManifest manifest, int trackType, int iTag, MediaHeader last,
                               int firstStep, int segmentsPerResponse, int maxPrefetchBytes) {
        long head = Assertions.checkNotNull(sabrStream).getLiveHeadSequenceNumber();
        long targetDurationMs = manifest.liveSegmentTargetDurationSec * 1_000L;

        for (int k = firstStep; k < firstStep + SabrLivePrefetcher.PREFETCH_COUNT; k++) {
            // A response holds the segments after the one asked for too (3 behind the head of a 1 s stream): the ones asked for ahead
            // are as far apart. One by one, each segment came in 3 responses, and 2 of them weren't read: 3x the bytes for as long as
            // the player stayed behind the head (2026-11-15).
            long offset = (long) k * segmentsPerResponse;
            long sequenceNumber = last.getSequenceNumber() + 1L + offset;

            if (head < 0 || sequenceNumber > head) {
                break; // a later one would be held until it exists
            }

            if (!prefetcher.isWanted(iTag, sequenceNumber)) {
                continue; // no request made for it
            }

            // As if the segment before it were the newest one received: its number, and its start about where it should be
            MediaHeader before = last.toBuilder()
                    .setSequenceNumber((int) (sequenceNumber - 1))
                    .setStartMs(last.getStartMs() + offset * targetDurationMs)
                    .build();
            DataSpec dataSpec = new DataSpec(
                    Uri.parse(manifest.getRequestUrl(trackType)),
                    DataSpec.HTTP_METHOD_POST,
                    manifest.createLiveRequestAfter(trackType, before).toByteArray(),
                    0, 0, C.LENGTH_UNSET, null, 0, sabrHeaders);
            prefetcher.prefetch(iTag, sequenceNumber, dataSpec, maxPrefetchBytes);
        }
    }

    /**
     * Of a video: the request for the next segment is served by its response asked for ahead, if any. While fewer responses at a time
     * are too slow, the ones after it are asked for too: as it's made, and while it loads (see VodAhead, SabrVodPrefetcher).
     *
     * @param seekTimeUs what the chunk is asked for by after a seek or a start, C.TIME_UNSET for the segment after the last one
     * @return the data source of the chunk's request
     */
    private DataSource maybePrefetchVod(SabrVodPrefetcher prefetcher, @Nullable ChunkExtractorWrapper extractorWrapper,
                                        int trackType, int iTag, @Nullable FormatId formatId, long seekTimeUs) {
        SabrStream stream = Assertions.checkNotNull(sabrStream);
        MediaHeader last = seekTimeUs == C.TIME_UNSET ? stream.getInitializedFormat(iTag) : null;

        if (last != null && (!stream.hasSegmentStartTime(iTag) || !last.hasSequenceNumber())) {
            last = null;
        }

        if (last == null) {
            prefetcher.clear(); // a seek or a start: nothing asked for ahead is for it
        }

        ChunkIndex index = getChunkIndex(extractorWrapper);
        VodAhead ahead = index != null ? new VodAhead(prefetcher, cacheWarmer, directDataSourceFactory, directTransferListener, stream,
                manifest, index, isInitDirect, trackType, iTag, formatId, lastPlaybackPositionUs, seekTimeUs) : null;

        if (ahead != null && isInitSlow) {
            isInitSlow = false;
            ahead.expectUncached();
        }

        // First: it may change the server the chunk is asked of
        if (ahead != null && last != null) {
            vodHeader = last;
            ahead.setHeader(last);
            int lastIndex = getSegmentIndex(index, last);
            ahead.setOwnIndex(lastIndex != C.INDEX_UNSET ? lastIndex + 1 : C.INDEX_UNSET);
        } else if (ahead != null && seekTimeUs != C.TIME_UNSET) {
            if (vodHeader != null && vodHeader.getItag() == iTag) {
                ahead.setHeader(vodHeader);
            }

            ahead.setOwnIndex(index.getChunkIndex(seekTimeUs));
        } else if (ahead != null && ahead.headerBefore != null) {
            // The rest of a seek's first segment, whose response broke off or was left
            ahead.setHeader(ahead.headerBefore);
            ahead.setOwnIndex(getSegmentIndex(index, ahead.headerBefore));
        }

        if (ahead != null) {
            ahead.warm(ahead.ownIndex); // not only once its first bytes come
        }

        DataSource direct = ahead != null ? ahead.createDirectSegment() : null;
        // The SABR request's: it waits when its server asked to (see maybeWaitForMedia), a segment asked for ahead or by its URL doesn't
        DataSource sabr = nextMediaLoadTimeMs != C.TIME_UNSET ? new DelayedOpenDataSource(dataSource, nextMediaLoadTimeMs) : dataSource;
        DataSource chunkDataSource = prefetcher.dataSourceFor(iTag, last != null ? last.getSequenceNumber() + 1L : -1,
                direct != null ? direct : sabr);

        if (ahead == null) {
            return chunkDataSource;
        }

        ahead.setDataSource(chunkDataSource, direct != null);
        heldListener = ahead::onHeld;

        if (last != null) {
            ahead.ask(last, 1);
        }

        return new SabrLivePrefetcher.FirstSegmentDataSource(chunkDataSource, ahead);
    }

    /**
     * Of a track's init request that isn't answered in a while: its direct URL is asked for, and the init segment's block of both servers
     * (see SabrCacheWarmer). It's read by the URL as soon as one of them has it (see SabrDirectSegment). Of 12 videos never watched
     * before, the video's was there after 0.4 to 7 s, up to 5 s apart on the two, and the sound's after 0.2 to 24 s, and the request was
     * answered up to 5 s later than that, after its retries (k1kpcHGrvgw, 2026-12-23). The media is asked for as soon as the index is
     * known, and at the file's beginning before.
     */
    private final class InitWatch implements SabrLivePrefetcher.FirstSegmentDataSource.Check {
        /**
         * Of the video for a start there, at most, about 4 s of a 4K60: that the playback begins elsewhere may be told only later
         */
        private static final long MAX_HEAD_BYTES = 6L * SabrCacheWarmer.BLOCK_BYTES;
        private static final int HEAD_S = 4;
        private static final long MAX_HEAD_START_US = 5_000_000;
        private final SabrCacheWarmer warmer;
        private final SabrStream stream;
        private final SabrManifest manifest = DefaultSabrChunkSource.this.manifest;
        private final DataSource.Factory directDataSourceFactory;
        private final Format trackFormat;
        private final long durationUs;
        private final boolean isStart = Math.max(lastPlaybackPositionUs, lastLoadPositionUs) < MAX_HEAD_START_US;
        /**
         * The loader's thread, null when its request is answered
         */
        @Nullable private Thread loadThread;
        private boolean isLeft;

        InitWatch(SabrCacheWarmer warmer, SabrStream stream, DataSource.Factory directDataSourceFactory, Format trackFormat, long durationUs) {
            this.warmer = warmer;
            this.stream = stream;
            this.directDataSourceFactory = directDataSourceFactory;
            this.trackFormat = trackFormat;
            this.durationUs = durationUs;
        }

        @Override
        public boolean run() {
            return true;
        }

        @Override
        public synchronized void onOpening(DataSpec dataSpec) {
            loadThread = Thread.currentThread();
            isLeft = false;
            warmer.later(() -> {
                if (trackFormat.bitrate >= VodAhead.MIN_WARMED_BITRATE && isWaiting()) {
                    prepare();
                }
            }, SabrCacheWarmer.SLOW_ANSWER_MS);
            warmer.later(this::watch, VodAhead.WATCH_MS);
        }

        private synchronized boolean isWaiting() {
            return loadThread != null;
        }

        void prepare() {
            FormatId formatId = stream.getFormatSelector().getSelectedFormatId();

            if (formatId != null) {
                Log.d(TAG, "The init segment isn't cached: track=" + trackType);
                isInitSlow = true;
                warmer.prepare(manifest::toHosts, formatId, isStart && trackType == C.TRACK_TYPE_VIDEO ? getHeadBytes() : 1,
                        manifest.getDirectUrls());
            }
        }

        /**
         * FIX: by the format's bitrate: an init segment held (see #onBodyHeld) had both servers cache 12 MiB of any video, over a minute of
         * a 720p's
         */
        private long getHeadBytes() {
            return trackFormat.bitrate > 0 ? Math.min(MAX_HEAD_BYTES, trackFormat.bitrate / 8L * HEAD_S) : MAX_HEAD_BYTES;
        }

        private synchronized void watch() {
            if (loadThread == null || isLeft) {
                return;
            }

            if (warmer.getCachedInitBytes() > 0 && stream.getFormatId(getITag()) == null) {
                isLeft = true;
                Loader.abortRead(loadThread);
            } else {
                warmer.later(this::watch, VodAhead.WATCH_MS);
            }
        }

        private int getITag() {
            return stream.getFormatSelector().getSelectedFormatId().getItag();
        }

        @Override
        public synchronized void onOpened() {
            loadThread = null;

            if (isLeft) {
                Thread.interrupted(); // it was answered at the same moment
            }
        }

        /**
         * Also of a request that ended neither way (an unexpected exception): it would be watched for ever, and another load ended for it
         */
        @Override
        public synchronized void onClosing() {
            loadThread = null;
        }

        @Nullable
        @Override
        public synchronized DataSource onOpenFailed() {
            loadThread = null;
            long initBytes = warmer.getCachedInitBytes();

            // Also when the request failed by itself, but not for the load's cancel
            if (initBytes <= 0 || !isLeft && Thread.currentThread().isInterrupted()) {
                return null;
            }

            Thread.interrupted(); // the request's, not the load's
            isInitDirect = true;
            FormatInitializationMetadata metadata = FormatInitializationMetadata.newBuilder()
                    .setFormatId(stream.getFormatSelector().getSelectedFormatId())
                    .setMimeType(String.valueOf(trackFormat.containerMimeType))
                    .setEndTimeMs(durationUs / 1_000)
                    .setDurationUnits(durationUs / 1_000)
                    .setDurationTimescale(1_000)
                    .build();

            return new SabrDirectSegment(directDataSourceFactory, warmer, metadata, initBytes);
        }
    }

    /**
     * A response was ended for its segment to be read block by block (see VodAhead#watch)
     */
    private static final class LeftException extends IOException {
        LeftException(String message) {
            super(message);
        }
    }

    /**
     * Asks for the responses after a chunk's own (see SabrVodPrefetcher), as long as they're needed: on the playback thread as the chunk
     * is made, then on its loading thread before its reads, every CHECK_MS. A paced response takes 10 s or more: only looked at between
     * two, the first one after a start or a seek was known to be slow once the player had nothing left to play (Xu4QvXqRGh0, 2026-12-23:
     * 13 s for a segment of 5.7 s, a stall, and 720p for the 1440p60).<br/>
     * That first one often holds two segments, one after the other: the second is asked for apart then, and the first response isn't read
     * past its first segment (0J3yd0_IIf8 at 59:10, 2026-12-23: 2 segments of 50 Mbit/s at 14, over 20 s till it played).
     */
    private static final class VodAhead implements SabrLivePrefetcher.FirstSegmentDataSource.Check, SabrCacheWarmer.Stream {
        private static final long CHECK_MS = 500;
        /**
         * A response is compared with the blocks the servers have this often (see #watch). Behind them by MIN_BEHIND_BYTES so many times in
         * a row, it's left for them.
         */
        private static final long WATCH_MS = 250;
        private static final int MAX_BEHIND = 3;
        private static final long MIN_BEHIND_BYTES = 2 * SabrCacheWarmer.BLOCK_BYTES;
        /**
         * What needs less, a response of what isn't cached is fast enough for, or a few at a time are (see SabrVodPrefetcher). One slower
         * than that is of a slow connection, which has no room for more requests.
         */
        private static final long MIN_WARMED_BITRATE = 8_000_000;
        private final SabrVodPrefetcher prefetcher;
        @Nullable private final SabrCacheWarmer warmer;
        @Nullable private final DataSource.Factory directDataSourceFactory;
        @Nullable private final TransferListener directTransferListener;
        /**
         * A seek since then dropped what was asked for ahead: this chunk's load, canceled, asks for no more
         */
        private volatile int generation;
        private final SabrStream stream;
        private final SabrManifest manifest;
        private final ChunkIndex index;
        /**
         * It's the file's own, whose segments the server numbers from 1 on
         */
        private final boolean isIndexWhole;
        private final int trackType;
        private final int iTag;
        @Nullable private final FormatId formatId;
        /**
         * The first segment of the chunk's response, in the index
         */
        private int ownIndex = C.INDEX_UNSET;
        private final long playbackPositionUs;
        private final long seekTimeUs;
        private final long createdMs = SystemClock.elapsedRealtime();
        /**
         * The newest segment before the chunk's request: a newer one is of its response
         */
        @Nullable private final MediaHeader headerBefore;
        /**
         * Of the response, null till it's read
         */
        @Nullable private MediaHeader firstHeader;
        /**
         * A segment of the format, by which the others' requests are made (see #createRequest)
         */
        @Nullable private volatile MediaHeader knownHeader;
        /**
         * The chunk's
         */
        @Nullable private DataSource dataSource;
        /**
         * Its request, null till it's made and once its answer isn't read any more, and the loader's thread that reads it. Guarded by this,
         * as what ends it is.
         */
        @Nullable private DataSpec request;
        @Nullable private Thread loadThread;
        private volatile boolean isOpened;
        /**
         * The loader's thread waits for its next bytes. Only then, or while the request opens, is it interrupted for the response to end
         * (see #watch), and the interrupt is cleared as that ends: between two reads, the extractor's input takes it for the load's cancel,
         * and the loader throws for a load that wasn't.
         */
        private boolean isReading;
        /**
         * Why it's ended for another server's, null while it isn't
         */
        @Nullable private volatile String leaveReason;
        /**
         * It's read block by block already (see SabrDirectSegment)
         */
        private boolean isDirect;
        /**
         * How much of the response was read, and how much when it was found behind the blocks first, -1 for not found (see #watch)
         */
        private volatile long readBytes;
        /**
         * It was asked for before its server had its first segment: it comes as slowly as that fetches it, to its end, whatever the server has
         * by then (Y6gfoggkqdQ, 2026-12-24: 22 MB in 9 s, both servers had them after 3)
         */
        private boolean isPaced;
        private long behindBytes = -1;
        private int behindCount;
        private long checkedMs;
        private boolean isPrepared;

        VodAhead(SabrVodPrefetcher prefetcher, @Nullable SabrCacheWarmer warmer, @Nullable DataSource.Factory directDataSourceFactory,
                 @Nullable TransferListener directTransferListener, SabrStream stream, SabrManifest manifest, ChunkIndex index,
                 boolean isIndexWhole,
                 int trackType, int iTag, @Nullable FormatId formatId, long playbackPositionUs, long seekTimeUs) {
            this.prefetcher = prefetcher;
            this.warmer = warmer;
            this.directDataSourceFactory = directDataSourceFactory;
            this.directTransferListener = directTransferListener;
            this.generation = prefetcher.getGeneration();
            this.stream = stream;
            this.manifest = manifest;
            this.index = index;
            this.isIndexWhole = isIndexWhole;
            this.trackType = trackType;
            this.iTag = iTag;
            this.formatId = formatId;
            this.playbackPositionUs = playbackPositionUs;
            this.seekTimeUs = seekTimeUs;
            this.headerBefore = stream.getNewestHeader(iTag);
        }

        /**
         * Once it's known (see SabrVodPrefetcher#dataSourceFor, which drops what was asked for ahead of another format)
         */
        void setDataSource(DataSource dataSource, boolean isDirect) {
            this.dataSource = dataSource;
            this.isDirect = isDirect;
            generation = prefetcher.getGeneration();
        }

        /**
         * @return false: it may be needed later in the response
         */
        @Override
        public boolean run() throws IOException {
            if (leaveReason != null) {
                throw createLeaveError(); // between two reads
            }

            if (firstHeader == null) {
                MediaHeader header = stream.getNewestHeader(iTag);
                firstHeader = header != headerBefore ? header : null;
            }

            long nowMs = SystemClock.elapsedRealtime();

            if (firstHeader == null || nowMs - checkedMs < CHECK_MS) {
                return false;
            }

            checkedMs = nowMs;

            if (firstHeader.hasSequenceNumber()) {
                int firstIndex = getSegmentIndex(index, firstHeader);
                setHeader(firstHeader);

                if (firstIndex != C.INDEX_UNSET) {
                    if (!isPrepared && canWarm(firstIndex) && prefetcher.isAnswerSlow() && !warmer.isUncached()) {
                        isPrepared = true;
                        warmer.prepare(this, formatId, 0, manifest.getDirectUrls());
                    }

                    warm(firstIndex);
                }

                ask(firstHeader, 0);
            }

            return false;
        }

        /**
         * A start's or a seek's request, which the playback waits for, isn't answered in a while: of a video whose bitrate an uncached
         * response is too slow for, its segments are asked for by now, not only once its first bytes came. They took up to 4 s
         * (2026-12-23), and its speed is known a second later.
         */
        @Override
        public void onOpening(DataSpec dataSpec) {
            synchronized (this) {
                request = dataSpec;
                loadThread = Thread.currentThread();
                leaveReason = null;
                isOpened = false;
            }

            readBytes = 0;

            if (!canWarm(ownIndex) || isDirect) {
                return;
            }

            String host = dataSpec.uri.getHost();
            isPaced = host != null && !host.equals(warmer.getServer(index, ownIndex, host));

            if (seekTimeUs != C.TIME_UNSET) {
                warmer.later(() -> {
                    if (!isOpened && generation == prefetcher.getGeneration()) {
                        warmer.onSlow();
                        warm(ownIndex);
                    }
                }, SabrCacheWarmer.SLOW_ANSWER_MS);
            }

            warmer.later(this::watch, WATCH_MS);
        }

        @Override
        public synchronized void onOpened() {
            isOpened = true;

            if (leaveReason != null) {
                Thread.interrupted(); // it was answered at the same moment: its first read ends it
            }
        }

        /**
         * On the load's thread, while its request opens: its segments are asked for by then
         */
        void onHeld() {
            if (generation == prefetcher.getGeneration()) {
                warmer.onSlow();
                warm(ownIndex);
            }
        }

        void setOwnIndex(int ownIndex) {
            this.ownIndex = ownIndex;
        }

        /**
         * It isn't waited for its first answer to be slow
         */
        void expectUncached() {
            if (warmer != null) {
                warmer.onSlow();
            }
        }

        /**
         * @param header of a segment of the format
         */
        void setHeader(MediaHeader header) {
            if (getSegmentIndex(index, header) != C.INDEX_UNSET) {
                knownHeader = header;
            }
        }

        /**
         * Once a response came too slowly, the edge is made to cache the segments ahead (see SabrCacheWarmer)
         *
         * @param ownIndex the first segment of the chunk's response, in the index
         */
        void warm(int ownIndex) {
            if (!canWarm(ownIndex) || generation != prefetcher.getGeneration()) {
                return;
            }

            if (isSlow(ownIndex)) {
                warmer.onSlow();
            }

            warmer.warm(this, formatId, index, ownIndex, playbackPositionUs, manifest.getDirectUrls());
            String server = warmer.getServer(index, ownIndex, getHost());

            if (server != null) {
                moveTo(server, ownIndex);
            }
        }

        private boolean canWarm(int segmentIndex) {
            return warmer != null && formatId != null && segmentIndex != C.INDEX_UNSET && segmentIndex < index.length
                    && (warmer.isHeld() || SabrVodPrefetcher.getBitrate(index, segmentIndex) >= MIN_WARMED_BITRATE);
        }

        private boolean isSlow(int segmentIndex) {
            return prefetcher.isSlow(SabrVodPrefetcher.getBitrate(index, segmentIndex));
        }

        /**
         * While the response is read: it hangs on a block its server doesn't have, or comes as slowly as that fetches them, and the servers
         * have much more of its first segment between them. It's ended then, and the segment read block by block. A block of a start's
         * first segment took a server over 9 s, with all of the next ones there, and the playback ran into the gap (Ab5XMoX3NsI at 26:10,
         * 2026-12-23). Or its server has it, and sends nothing: a sound segment's answer was held for 3.7 s (sJCcWAO_t50, 2026-12-23). Or it
         * goes on as it began (see isPaced), unless more was read than there's left. One read block by block already looks after itself (see
         * SabrDirectSegment).
         */
        private void watch() {
            synchronized (this) {
                Thread loadThread = this.loadThread;

                if (request == null || loadThread == null || leaveReason != null || isDirect || generation != prefetcher.getGeneration()
                        || prefetcher.isOwnLoaded()) {
                    return;
                }

                long read = readBytes;
                String host = getResponseHost();
                long available = warmer.getAvailableBytes(index, ownIndex, null);
                long minBehind = Math.min(MIN_BEHIND_BYTES, index.sizes[ownIndex] / 2);
                // Its own server has more as well: it's the connection that's slow, unless nothing came at all, or it was slow before
                boolean isServers = warmer.getAvailableBytes(index, ownIndex, host != null ? host : "") - read >= minBehind;
                boolean isBehind = available - read >= minBehind
                        && (!isServers || read == 0 || isPaced && warmer.isUncached() && read < available - read);

                // It catches up: most of what it was behind came meanwhile
                if (!isBehind || behindBytes != -1 && read - behindBytes > available - read) {
                    behindBytes = -1;
                    behindCount = 0;
                } else if (behindBytes == -1) {
                    behindBytes = read;
                }

                if (!isBehind || ++behindCount < (read == 0 && !isServers ? 1 : MAX_BEHIND) || !warmer.mayLeave(ownIndex)) {
                    warmer.later(this::watch, WATCH_MS);
                    return;
                }

                leaveReason = "segment " + (ownIndex + 1) + ": " + read / 1024 + " KB read, " + available / 1024 + " there (" + host + ")";
                Log.d(TAG, "The response is left, " + leaveReason);

                // Before the cancel: one asked for ahead whose first bytes are waited for is else asked for again itself (see
                // SabrVodPrefetcher.PrefetchedDataSource#open), and that answer waited for
                if (!isOpened) {
                    Loader.abortRead(loadThread);
                    prefetcher.cancelOwn();
                } else if (!prefetcher.cancelOwn() && isReading) {
                    Loader.abortRead(loadThread);
                }
            }
        }

        @Nullable
        private String getResponseHost() {
            Uri uri = dataSource != null ? dataSource.getUri() : null;

            return uri != null ? uri.getHost() : request != null ? request.uri.getHost() : null;
        }

        /**
         * @return the chunk's first segment read block by block, null when it's better asked for (see SabrCacheWarmer#isReadByBlocks), or it
         * can't be
         */
        @Nullable
        DataSource createDirectSegment() {
            if (warmer == null || directDataSourceFactory == null || !canWarm(ownIndex) || !warmer.isReadByBlocks(index, ownIndex)) {
                return null;
            }

            MediaHeader header = createHeader(ownIndex);

            if (header == null) {
                return null;
            }

            DataSource result = new SabrDirectSegment(directDataSourceFactory, warmer, header, index.offsets[ownIndex], index.sizes[ownIndex]);

            if (directTransferListener != null) {
                result.addTransferListener(directTransferListener);
            }

            return result;
        }

        /**
         * As the server's own of the segment, by the index: its times rounded so that the next request asks for what comes after it (see
         * #createRequest)
         *
         * @return null while it isn't known that the index is of the server's segments
         */
        @Nullable
        private MediaHeader createHeader(int segmentIndex) {
            MediaHeader known = knownHeader;
            int knownIndex = known != null ? getSegmentIndex(index, known) : C.INDEX_UNSET;
            boolean isKnown = knownIndex != C.INDEX_UNSET && (!known.hasStartRange() || known.getStartRange() == index.offsets[knownIndex]);

            FormatId formatId = stream.getFormatId(iTag);

            if (formatId == null || !isKnown && !isIndexWhole && stream.getEndSegmentNumber(iTag) != index.length) {
                return null;
            }

            long startMs = index.timesUs[segmentIndex] / 1_000;

            return MediaHeader.newBuilder()
                    .setItag(iTag)
                    .setLmt(formatId.getLastModified())
                    .setFormatId(formatId)
                    .setSequenceNumber(isKnown ? known.getSequenceNumber() + segmentIndex - knownIndex : segmentIndex + 1)
                    .setStartMs(startMs)
                    .setDurationMs((index.timesUs[segmentIndex] + index.durationsUs[segmentIndex] + 999) / 1_000 - startMs)
                    .build();
        }

        /**
         * The stream asks the server for the segment and the ones after it
         *
         * @return whether it does now
         */
        private boolean moveTo(String server, int segmentIndex) {
            if (GoogleVideoHosts.isSameServer(server, getHost())) {
                return true;
            }

            if (!warmer.mayMove(segmentIndex) || !manifest.moveToHost(trackType, server)) {
                return false;
            }

            Log.d(TAG, "Segment " + (segmentIndex + 1) + " is cached at " + server + ": the stream goes on there");
            prefetcher.onServerChanged((sequenceNumber, host) -> {
                MediaHeader header = knownHeader;

                return header != null ? warmer.getServer(index, getSegmentIndex(index, header)
                        + (int) (sequenceNumber - header.getSequenceNumber()), host) : null;
            });

            return true;
        }

        /**
         * Not a failure of its server's: the stream would leave it (see #isEndpointConnectionFailure)
         */
        private IOException createLeaveError() {
            Thread.interrupted(); // the response's, not the load's (see Loader#abortRead)
            DataSpec request = this.request;

            return new HttpDataSourceException(new LeftException(leaveReason), request != null ? request : new DataSpec(Uri.EMPTY),
                    HttpDataSourceException.TYPE_READ);
        }

        @Override
        public boolean isEnded() {
            return leaveReason != null;
        }

        @Override
        public synchronized void onReading() throws IOException {
            if (leaveReason != null) {
                throw createLeaveError(); // since #run
            }

            isReading = true;
        }

        @Override
        public synchronized IOException onReadFailed(IOException error) {
            isReading = false;

            return leaveReason != null ? createLeaveError() : error;
        }

        /**
         * Ended before it was answered: its first segment is read by its blocks instead
         */
        @Nullable
        @Override
        public synchronized DataSource onOpenFailed() {
            // Also when the request failed by itself, but not for the load's cancel
            DataSource direct = leaveReason != null || !Thread.currentThread().isInterrupted() ? createDirectSegment() : null;

            if (direct != null) {
                Thread.interrupted(); // the request's, not the load's
                leaveReason = null;
                isDirect = true;
                dataSource = direct;
            }

            return direct;
        }

        @Override
        public synchronized void onRead(int count) {
            isReading = false;
            readBytes += count;

            if (leaveReason != null) {
                Thread.interrupted(); // its bytes came at the same moment: the next read ends it
            }
        }

        @Override
        public synchronized void onClosing() {
            request = null;
            loadThread = null;

            if (leaveReason != null) {
                Thread.interrupted(); // it ended by itself at the same moment
            }
        }

        @Nullable
        @Override
        public String getHost() {
            return GoogleVideoHosts.getHost(stream.getUrl());
        }

        @Override
        public List<String> toServers(String directUrl) {
            return manifest.toHosts(directUrl);
        }

        @Nullable
        @Override
        public DataSpec createRequest(int segmentIndex) {
            MediaHeader header = knownHeader;

            return header != null ? createRequest(header, segmentIndex,
                    header.getSequenceNumber() + (long) (segmentIndex - getSegmentIndex(index, header))) : null;
        }

        /**
         * @param header of a segment
         * @param offset how many segments after it the chunk's response begins
         */
        void ask(MediaHeader header, int offset) {
            int headerIndex = getSegmentIndex(index, header);

            if (headerIndex == C.INDEX_UNSET || headerIndex + offset >= index.length) {
                return;
            }

            int ownIndex = headerIndex + offset;
            long loadingUs = (SystemClock.elapsedRealtime() - createdMs) * 1_000; // played meanwhile
            long bufferedUs = Math.max(0, index.timesUs[ownIndex] - playbackPositionUs - loadingUs);
            long videoBitrate = SabrVodPrefetcher.getBitrate(index, ownIndex);
            long maxStartUs = playbackPositionUs + Math.min(SabrVodPrefetcher.MAX_AHEAD_US, maxBufferUs);
            // Past the last response asked for: the last one ahead, or the chunk's own
            long lastAsked = prefetcher.getLastSequenceNumber();
            // The second segment of a seek's or a start's own, its media still to come
            boolean isOwnSecond = lastAsked == -1 && seekTimeUs != C.TIME_UNSET && stream.getNewestHeader(iTag) == header;
            int segmentIndex;

            if (lastAsked != -1) {
                segmentIndex = SabrVodPrefetcher.getNextResponseIndex(index, (int) (headerIndex + lastAsked - header.getSequenceNumber()));
            } else if (isOwnSecond) {
                segmentIndex = ownIndex + 1;
            } else if (seekTimeUs != C.TIME_UNSET) {
                segmentIndex = SabrVodPrefetcher.getNextResponseIndex(index, ownIndex, Math.max(seekTimeUs, index.timesUs[ownIndex]));
            } else {
                segmentIndex = SabrVodPrefetcher.getNextResponseIndex(index, ownIndex);
            }

            for (; ; segmentIndex = SabrVodPrefetcher.getNextResponseIndex(index, segmentIndex)) {
                if (segmentIndex >= index.length || index.timesUs[segmentIndex] >= maxStartUs) {
                    return;
                }

                // It's read by its blocks once they're there: the response, asked for before they were, would go on with it as slowly as the
                // edge fetched it for that (0ptB7yhfDSU, 2026-12-24: 7 s for a segment whose blocks were there after 3, a stall)
                if (isOwnSecond && warmer != null && warmer.isAwaited(index, segmentIndex)) {
                    stream.endResponseAfter(header.getSequenceNumber());
                    return;
                }

                long responseBytes = SabrVodPrefetcher.getResponseBytes(index, segmentIndex);

                if (!prefetcher.isNeeded(videoBitrate, bufferedUs, responseBytes) || warmer != null && warmer.isAwaited(index, segmentIndex)) {
                    return;
                }

                long sequenceNumber = header.getSequenceNumber() + (long) (segmentIndex - headerIndex);

                if (!prefetcher.prefetch(generation, iTag, sequenceNumber, createRequest(header, segmentIndex, sequenceNumber),
                        responseBytes)) {
                    return;
                }

                if (isOwnSecond) {
                    isOwnSecond = false;
                    stream.endResponseAfter(header.getSequenceNumber());
                }
            }
        }

        /**
         * As if the segment before it were the newest one received. The server goes by the time asked for, its end: 2 ms too early, and it
         * sends the segment before as well (2026-12-20). Segments differ in length, so the times are the index's, rounded up.
         */
        private DataSpec createRequest(MediaHeader header, int segmentIndex, long sequenceNumber) {
            long beforeStartMs = index.timesUs[segmentIndex - 1] / 1_000;
            MediaHeader before = header.toBuilder()
                    .setSequenceNumber((int) (sequenceNumber - 1))
                    .setStartMs(beforeStartMs)
                    .setDurationMs((index.timesUs[segmentIndex] + 999) / 1_000 - beforeStartMs)
                    .build();

            String server = warmer != null ? warmer.getServer(index, segmentIndex, getHost()) : null;

            return new DataSpec(
                    Uri.parse(server != null && !server.equals(getHost()) ? manifest.getRequestUrl(trackType, server)
                            : manifest.getRequestUrl(trackType)),
                    DataSpec.HTTP_METHOD_POST,
                    manifest.createLiveRequestAfter(trackType, before).toByteArray(),
                    0, 0, C.LENGTH_UNSET, null, 0, createSabrHeaders());
        }
    }

    /**
     * Where the format's segments are, with their sizes: its init segment says. Null for not known.
     */
    @Nullable
    private static ChunkIndex getChunkIndex(@Nullable ChunkExtractorWrapper extractorWrapper) {
        SeekMap seekMap = extractorWrapper != null ? extractorWrapper.getSeekMap() : null;

        return seekMap instanceof ChunkIndex ? (ChunkIndex) seekMap : null;
    }

    /**
     * @return the header's segment in the index, INDEX_UNSET when it isn't there
     */
    private static int getSegmentIndex(@Nullable ChunkIndex index, MediaHeader header) {
        if (index == null || index.length == 0) {
            return C.INDEX_UNSET;
        }

        int segmentIndex = index.getChunkIndex((header.getStartMs() + header.getDurationMs() / 2) * 1_000L);

        return Math.abs(index.timesUs[segmentIndex] / 1_000 - header.getStartMs()) <= MAX_INDEX_DIFFERENCE_MS ? segmentIndex : C.INDEX_UNSET;
    }

    /**
     * The segments the last chunk brought: since the last chunk was made, one loaded (a track loads one at a time). One that brought
     * none (failed, or at the head) says nothing.
     */
    private void updateLiveSegmentsPerResponse(long lastSequenceNumber) {
        long previous = livePrefetchSequenceNumber;
        livePrefetchSequenceNumber = lastSequenceNumber;

        if (previous != -1 && lastSequenceNumber > previous) {
            liveSegmentsPerResponse = (int) Math.min(lastSequenceNumber - previous, SabrLivePrefetcher.MAX_SEGMENTS_PER_RESPONSE);
        }
    }

    private long getLastSequenceNumber(int itag) {
        MediaHeader mediaHeader = sabrStream != null ? sabrStream.getInitializedFormat(itag) : null;

        return mediaHeader != null && mediaHeader.hasSequenceNumber() ? mediaHeader.getSequenceNumber() : -1;
    }

    private void resetSampleDeduplicator() {
        if (sampleDeduplicator != null) {
            sampleDeduplicator.reset();
        }
    }

    /**
     * A request with no answer in a while, not even its headers, sent again before the engine's timeouts (an init request, or the first
     * media request after a seek, see the app's SabrInitRetryDataSource): on the stream's next host, as a load that failed to connect
     * moves there (see onChunkLoadError), and the next requests go there as well, the other track's too. Sent again on the same host, it
     * hung as the first did: both init requests of GCGHXXNM lU4CBJN8QJc and F9roB6vIFBw hung on server 1 (connect 5005 ms, TLS 4044 ms)
     * where server 2 answered in 92-137 ms, and AX3FKJJ1 12-06 14:21's second try was held with the first on server 1 for 3.9 s.
     * Offline, the failure says nothing about the host: it's sent again where it was. On the load's thread.
     *
     * @param failure why the host is left: UNANSWERED, or SLOW for one that answered
     * @return its URL on the host the stream moved to, null for none
     */
    @Nullable
    private String moveToNextHost(String unansweredUrl, HostFailure failure) {
        SabrManifest manifest = this.manifest;

        if (sabrStream == null || !ValidatedNetwork.isAvailable() || !manifest.maybeUseNextCdn(unansweredUrl, failure)) {
            return null;
        }

        onVodNetworkLeft();
        // A new request number, as each request has
        String url = manifest.getRequestUrl(trackType);
        String host = GoogleVideoHosts.getHost(url);

        return host != null && !host.equalsIgnoreCase(GoogleVideoHosts.getHost(unansweredUrl)) ? url : null;
    }

    /**
     * Of a media chunk's request (see DataSpec#FLAG_MEDIA_AT_LINE_SPEED, DataSpec#FLAG_AFTER_SEEK). A video's is always watched for a
     * crawl. A live stream's only when it's behind its head: not a seek's (which segment it brings isn't known till it comes), and the
     * server's head, as its last response said, LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND segments or more past the last one received. At or
     * near its head it's never flagged: its server may hold the request till the segment exists. The head known is the last response's,
     * never past the real one, so a request taken to be behind is. XZ10DNFN #1: a live stream played 16 s behind its end stalled
     * 16.1 s on one video response that came at 563 kbps of 2056 for 16.8 s, where a video's like it is ended after 3 s and asked
     * again (6J5HH7NN #1: 609 kbps of 2896, 15 s behind). Nearer its head, see getWholeSegmentFlag. Never FLAG_AFTER_SEEK: a live
     * stream's first request isn't sent again (see the app's SabrInitRetryDataSource).
     *
     * @param lastSequenceNumber of the format's segment received last, -1 for none since a seek
     * @param headSequenceNumber of the server's newest segment (see SabrStream#getLiveHeadSequenceNumber), -1 before it says
     */
    @DataSpec.Flags
    /* package */ static int getMediaRequestFlags(boolean isLive, boolean isSeek, long lastSequenceNumber, long headSequenceNumber) {
        if (!isLive) {
            return DataSpec.FLAG_MEDIA_AT_LINE_SPEED | (isSeek ? DataSpec.FLAG_AFTER_SEEK : 0);
        }

        return !isSeek && isBehindLiveHead(lastSequenceNumber, headSequenceNumber) ? DataSpec.FLAG_MEDIA_AT_LINE_SPEED : 0;
    }

    /**
     * A live stream's request after a seek (its start's too) to a place far behind its head: the segment there was made long ago, so it
     * comes as fast as the connection goes, as #getMediaRequestFlags says of the requests after it. NXC38RHX #1: a stream resumed two
     * days behind its head had its start's video at 1.2 Mbps of 2.9 for 15 s, four times in a row, and none was ended for the next host.
     *
     * @param mediaTimeUs where to, in the media's time
     * @param headTimeMs the server's newest segment's (see SabrStream#getLiveHeadTimeMs), -1 before it says
     */
    @DataSpec.Flags
    private static int getLiveSeekFlag(SabrManifest manifest, long mediaTimeUs, long headTimeMs) {
        return manifest.isLive() && !manifest.isPinnedToLiveEdge() && headTimeMs >= 0
                && headTimeMs - mediaTimeUs / 1_000 >= LIVE_SEEK_MIN_BEHIND_MS ? DataSpec.FLAG_MEDIA_AT_LINE_SPEED : 0;
    }

    /**
     * Of a live stream's media request at or near its head, not flagged FLAG_MEDIA_AT_LINE_SPEED (see #getMediaRequestFlags,
     * #getLiveSeekFlag): its server may hold it till the segment exists, but the segment is whole then, and comes as fast as the
     * connection goes once it has begun to. AX75NC4R: a start 5 s before the live end had 2.38 of the 2.5 s it needs after 1.9 s, and the
     * rest of the segment crawled for 6.2 s; NXC38RHX: three starts 15 s behind the head at 0.7-1.2 Mbps. Not of a low-latency stream's
     * (segments of 2 s or less): its server may send them as they're made.
     */
    @DataSpec.Flags
    /* package */ static int getWholeSegmentFlag(boolean isLive, int segmentDurationSec, int flags) {
        return isLive && (flags & DataSpec.FLAG_MEDIA_AT_LINE_SPEED) == 0
                && segmentDurationSec > SabrLivePrefetcher.MAX_SEGMENT_DURATION_SEC ? DataSpec.FLAG_WHOLE_SEGMENT : 0;
    }

    /**
     * Of a chunk whose load failed (see #isEndpointConnectionFailure)
     */
    private static HostFailure getHostFailure(Chunk chunk, Exception error) {
        return chunk.bytesLoaded() != 0 ? HostFailure.SLOW : isUnreachable(error) ? HostFailure.UNREACHABLE : HostFailure.CONNECTION;
    }

    /**
     * The network or the server said at once that no connection can be made (see HostFailure#UNREACHABLE), not one that wasn't answered:
     * OkHttp and the platform tell both as a ConnectException, whose cause has the system's code. Cronet has its own codes, in its
     * message.
     */
    private static boolean isUnreachable(Throwable error) {
        boolean isRefused = false;

        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();

            if (cause instanceof SocketTimeoutException || message != null && message.contains("ETIMEDOUT")) {
                return false;
            }

            isRefused |= cause instanceof NoRouteToHostException || cause instanceof ConnectException
                    || message != null && (message.contains("ERR_ADDRESS_UNREACHABLE") || message.contains("ERR_CONNECTION_REFUSED"));

            if (cause.getCause() == cause) {
                break;
            }
        }

        return isRefused;
    }

    /**
     * Of a video's media request made with LOW_BUFFER_US or less of its track ahead (see DataSpec#FLAG_LOW_BUFFER): a dropped TLS
     * handshake takes 4 s to fail, and three in a row outlast it. Not a live stream's: its buffer is always this small, and its server
     * may hold a request at its head.
     */
    @DataSpec.Flags
    /* package */ static int getLowBufferFlag(boolean isLive, long bufferedAheadUs) {
        return !isLive && bufferedAheadUs != C.TIME_UNSET && bufferedAheadUs <= LOW_BUFFER_US ? DataSpec.FLAG_LOW_BUFFER : 0;
    }

    private static boolean isNotFound(Exception error) {
        return error instanceof InvalidResponseCodeException && ((InvalidResponseCodeException) error).responseCode == 404;
    }

    private static boolean isEndpointConnectionFailure(Chunk chunk, Exception error) {
        if (!(error instanceof IOException) || error instanceof InvalidResponseCodeException || hasCause(error, LeftException.class)) {
            return false;
        }

        // FIX: a media network that stalls in the middle of a response (read timeout) is as
        // unusable as one that doesn't answer at all. Retrying the same network keeps stalling.
        return chunk.bytesLoaded() == 0 || hasCause(error, SocketTimeoutException.class);
    }

    /**
     * Of the chunk's response, e.g. "application/vnd.yt-ump" for "Content-Type": null when it had none. The name in any case (OkHttp
     * tells it in lower case).
     */
    @Nullable
    private static String getResponseHeader(Chunk chunk, String name) {
        Map<String, List<String>> headers = chunk.getResponseHeaders();

        if (headers == null) {
            return null;
        }

        for (Map.Entry<String, List<String>> header : headers.entrySet()) {
            if (name.equalsIgnoreCase(header.getKey()) && header.getValue() != null && !header.getValue().isEmpty()) {
                return header.getValue().get(0);
            }
        }

        return null;
    }

    /**
     * -1 for none, or what isn't a number
     */
    private static long parseLength(@Nullable String contentLength) {
        if (contentLength == null) {
            return -1;
        }

        try {
            return Long.parseLong(contentLength.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }

        return false;
    }

    private ArrayList<Representation> getRepresentations() {
        List<AdaptationSet> manifestAdaptationSets = manifest.getPeriod(periodIndex).adaptationSets;
        ArrayList<Representation> representations = new ArrayList<>();
        for (int adaptationSetIndex : adaptationSetIndices) {
            representations.addAll(manifestAdaptationSets.get(adaptationSetIndex).representations);
        }
        return representations;
    }

    private long resolveTimeToLiveEdgeUs(long playbackPositionUs) {
        boolean resolveTimeToLiveEdgePossible = manifest.dynamic && liveEdgeTimeUs != C.TIME_UNSET;
        return resolveTimeToLiveEdgePossible ? liveEdgeTimeUs - playbackPositionUs : C.TIME_UNSET;
    }

    private long getNowUnixTimeUs() {
        if (elapsedRealtimeOffsetMs != 0) {
            return (SystemClock.elapsedRealtime() + elapsedRealtimeOffsetMs) * 1000;
        } else {
            return System.currentTimeMillis() * 1000;
        }
    }

    //private long getSegmentNum(
    //        RepresentationHolder representationHolder,
    //        @Nullable MediaChunk previousChunk,
    //        long loadPositionUs,
    //        long firstAvailableSegmentNum,
    //        long lastAvailableSegmentNum) {
    //    return previousChunk != null
    //            ? previousChunk.getNextChunkIndex()
    //            : Util.constrainValue(
    //            representationHolder.getSegmentNum(loadPositionUs),
    //            firstAvailableSegmentNum,
    //            lastAvailableSegmentNum);
    //}

    //private void updateLiveEdgeTimeUs(
    //        RepresentationHolder representationHolder, long lastAvailableSegmentNum) {
    //    liveEdgeTimeUs = manifest.dynamic
    //            ? representationHolder.getSegmentEndTimeUs(lastAvailableSegmentNum) : C.TIME_UNSET;
    //}

    protected Chunk newInitializationChunk(
            RepresentationHolder representationHolder,
            DataSource dataSource,
            Format trackFormat,
            int trackSelectionReason,
            Object trackSelectionData,
            RangedUri initializationUri,
            RangedUri indexUri) {
        //RangedUri requestUri;
        //String baseUrl = representationHolder.representation.baseUrl;
        //baseUrl = Utils.updateQuery(baseUrl, "rn", sabrStream.getIncSabrRequestNumber());
        //if (initializationUri != null) {
        //    // It's common for initialization and index data to be stored adjacently. Attempt to merge
        //    // the two requests together to request both at once.
        //    requestUri = initializationUri.attemptMerge(indexUri, baseUrl);
        //    if (requestUri == null) {
        //        requestUri = initializationUri;
        //    }
        //} else {
        //    requestUri = indexUri;
        //}
        // NOTE: first protobuf request (before the video start off)
        // MOD: add protobuf data
        //DataSpec dataSpec = new DataSpec(requestUri.resolveUri(baseUrl), requestUri.start,
        //        requestUri.length, representationHolder.representation.getCacheKey());
        chunkSessionId = manifest.getSessionId(); // before the request is made: one swapped in meanwhile is the next one's
        DataSpec dataSpec = new DataSpec(
                //Uri.parse(sabrStream.getRequestUrl()),
                Uri.parse(manifest.getRequestUrl(trackType)),
                DataSpec.HTTP_METHOD_POST,
                //sabrStream.createVideoPlaybackAbrRequest(trackType, true).toByteArray(),
                manifest.createVideoPlaybackAbrRequest(trackType, true).toByteArray(),
                0, 0, C.LENGTH_UNSET,
                //requestUri.start,
                //requestUri.start,
                //requestUri.length,
                representationHolder.representation.getCacheKey(),
                // An init request (e.g. for the app's data source that sends one again when its first try doesn't answer)
                DataSpec.FLAG_INITIALIZATION,
                sabrHeaders);
        Log.e(TAG, "Load init chunk: track=" + trackType + ", rn=" + manifest.getSabrRequestNumber());

        if (sabrStream != null) {
            sabrStream.setInitRequest(true); // read up to the init segment only (see SabrExtractorInput)
            initRequestPolicyCount = sabrStream.getNextRequestPolicyCount();
        }

        initRequestMs = Math.max(SystemClock.elapsedRealtime(), nextInitLoadTimeMs != C.TIME_UNSET ? nextInitLoadTimeMs : 0);

        // The server asked to wait before it's asked again (see maybeWaitForInit). The chunk is loaded now, its request waits.
        DataSource chunkDataSource = dataSource;
        if (nextInitLoadTimeMs != C.TIME_UNSET) {
            chunkDataSource = new DelayedOpenDataSource(dataSource, nextInitLoadTimeMs);
            nextInitLoadTimeMs = C.TIME_UNSET;
        }

        if (cacheWarmer != null && sabrStream != null) {
            InitWatch watch = new InitWatch(cacheWarmer, sabrStream, Assertions.checkNotNull(directDataSourceFactory), trackFormat,
                    representationHolder.periodDurationUs);
            heldListener = watch::prepare;
            chunkDataSource = new SabrLivePrefetcher.FirstSegmentDataSource(chunkDataSource, watch);
        }

        return new InitializationChunk(chunkDataSource, dataSpec, trackFormat,
                trackSelectionReason, trackSelectionData, representationHolder.extractorWrapper);
    }

    protected Chunk newMediaChunk(
            RepresentationHolder representationHolder,
            DataSource dataSource,
            int trackType,
            Format trackFormat,
            int trackSelectionReason,
            Object trackSelectionData,
            long firstSegmentNum,
            //int maxSegmentCount,
            long seekTimeUs) {
        Representation representation = representationHolder.representation;
        if (representationHolder.extractorWrapper == null) {
            DataSpec dataSpec = new DataSpec(
                    Uri.parse(representation.baseUrl), DataSpec.HTTP_METHOD_GET, null,
                    0, 0, C.LENGTH_UNSET, representation.getCacheKey(),
                    // The one request of the track, which the player waits for: sent again when it hangs, as the media's first ones are
                    DataSpec.FLAG_AFTER_SEEK,
                    manifest.visitorCookie != null
                            ? Collections.singletonMap("Cookie", manifest.visitorCookie)
                            : Collections.emptyMap());
            return new SingleSampleMediaChunk(
                    dataSource, dataSpec, trackFormat, trackSelectionReason, trackSelectionData,
                    0, representationHolder.periodDurationUs, 0, trackType, trackFormat);
        }

        SabrStream sabrStream = Assertions.checkNotNull(this.sabrStream);
        sabrStream.setInitRequest(false);
        // A canceled load's (its call aborted by the seek, "Socket closed", see CancelableCalls in the app): not the new chunk's, whose
        // completion would take it as its own, and leave the media network for a chunk that came empty
        sabrStream.pollResponseError();
        boolean isInit = nexChunkIdx == -1;
        FormatId formatId = formatSelector.getSelectedFormatId();
        int iTag = formatId != null ? formatId.getItag() : -1;

        // FIX: seek backwards does infinite loading after 60 second but the buffer is full
        boolean isSeek = seekTimeUs != C.TIME_UNSET; // same condition used for seekTimeUs
        if (isSeek) {
            sabrStream.reset(iTag);
            nexChunkIdx = -1; // or whatever "post-init" value newMediaChunk expects
        }

        // Old code
        //if (nexChunkIdx == -1) {
        //    sabrStream.reset(iTag);
        //}

        nexChunkIdx++;

        //long startTimeMs = sabrStream.getSegmentStartTimeMs(trackType);
        //long durationMs = sabrStream.getSegmentDurationMs(trackType);
        long startTimeMs = sabrStream.getSegmentStartTimeMs(iTag);
        long durationMs = sabrStream.getSegmentDurationMs(iTag);

        // FIX: no media segment of the format received yet (the init chunk stops at its init segment, see SabrExtractorInput):
        // the first media chunk is given a segment's length. Unset times overflow the buffered duration the player computes from
        // them, and it never loads the video again.
        if (durationMs <= 0) {
            // A live stream's is its segment length: its init chunk stops at its first sample (see SabrExtractorInput), before the
            // media segment that told it. 5 s for 1-2 s segments read 3 s buffered that weren't, and the player started on them.
            durationMs = manifest.isLive() && manifest.liveSegmentTargetDurationSec > 0
                    ? manifest.liveSegmentTargetDurationSec * 1_000L : DEFAULT_SEGMENT_DURATION_MS;
        }

        boolean isSabrTimeSet = startTimeMs >= 0 && durationMs > 0;

        // The server's times are the media's: a live stream's timeline starts at its start segment's (see SabrManifestParser), a
        // video's at 0
        long presentationTimeOffsetUs = representation.presentationTimeOffsetUs;
        long startTimeUs = isSabrTimeSet ? startTimeMs * 1_000L - presentationTimeOffsetUs : C.TIME_UNSET;

        // FIX: of a live stream, with no segment of the format received since the seek (see SabrStream#reset): the time asked for,
        // not the media's 0, which is far before the timeline's start (a negative buffered duration)
        if (presentationTimeOffsetUs != 0 && !sabrStream.hasSegmentStartTime(iTag)) {
            long requestedTimeUs = seekTimeUs != C.TIME_UNSET ? seekTimeUs : pendingSeekTimeUs;
            // FIX: just before it, not at it. A seek's first chunk that starts at the reset position is taken by ChunkSampleStream for a
            // reset to a chunk boundary, and the samples before the position aren't marked decode-only (see
            // ChunkSampleStream#continueLoading). The segment that comes holds the position, it starts before it: its video from the
            // keyframe was rendered late and dropped, the picture behind the audio till it caught up (SGR8A33E #4: a 4K60 live start's
            // first 10.5 s showed 481 frames and dropped 275, 2 s more video than it played).
            startTimeUs = requestedTimeUs != C.TIME_UNSET && requestedTimeUs > 0 ? requestedTimeUs - 1 : 0;
        }

        long endTimeUs = isSabrTimeSet ? startTimeUs + (durationMs * 1_000L) : C.TIME_UNSET;
        long clippedEndTimeUs = C.TIME_UNSET;
        int segmentCount = C.INDEX_UNSET; // TODO: replace with SABR value?
        //long startTimeUs = representationHolder.getSegmentStartTimeUs(firstSegmentNum);
        //RangedUri segmentUri = representationHolder.getSegmentUrl(firstSegmentNum);
        //String baseUrl = representation.baseUrl;
        //baseUrl = Utils.updateQuery(baseUrl, "rn", sabrStream.getIncSabrRequestNumber());

        int sessionId = manifest.getSessionId(); // before the request is made: one swapped in meanwhile is the next one's
        if (sessionId != chunkSessionId && livePrefetcher != null) {
            livePrefetcher.clear(); // asked for with the session before
        }
        if (sessionId != chunkSessionId) {
            clearVodPrefetch(); // the same
        }
        chunkSessionId = sessionId;

        // A live stream at its head: the next segment doesn't exist yet. The chunk is loaded now, its request waits: a chunk source
        // that gives none isn't asked again until a load ends (the player stalled). Also a seek retried after an answer with no media
        // (see getNextChunk): the seek's target may be the head's next segment.
        DataSource chunkDataSource = vodPrefetcher != null
                ? maybePrefetchVod(vodPrefetcher, representationHolder.extractorWrapper, trackType, iTag, formatId, seekTimeUs)
                : maybePrefetch(trackType, iTag, isSeek);
        if (nextLiveLoadTimeMs != C.TIME_UNSET) {
            if (chunkDataSource == dataSource) {
                chunkDataSource = new DelayedOpenDataSource(dataSource, nextLiveLoadTimeMs);
            }
            nextLiveLoadTimeMs = C.TIME_UNSET;
        }

        // A video's server asked to wait before it's asked again (see maybeWaitForMedia, maybePrefetchVod)
        if (nextMediaLoadTimeMs != C.TIME_UNSET) {
            if (chunkDataSource == dataSource) {
                chunkDataSource = new DelayedOpenDataSource(dataSource, nextMediaLoadTimeMs);
            }
            nextMediaLoadTimeMs = C.TIME_UNSET;
        }

        // Of a live stream: the segment received last before this request, -1 for none since a seek (see SabrStream#reset)
        long liveLastSequenceNumber = manifest.isLive() && !isSeek && sabrStream.hasSegmentStartTime(iTag)
                ? getLastSequenceNumber(iTag) : -1;

        // The first after a seek, which the playback waits for: sent again when it isn't answered soon, as an init request is
        // (see the app's SabrInitRetryDataSource). Q3MW53RV #1: both loads after a seek stayed unopened for 6.8 s and 9.6 s,
        // and the stall was called 21 s in. Not a live stream's: its server may hold a request at its head till the segment
        // exists (see maybeWaitForLiveSegment), which isn't a host that doesn't answer. A video's comes as fast as the
        // connection goes, and one that crawls may be ended where it got to (see the app's CrawlCutDataSource): so does a
        // live stream's that is behind its head (see getMediaRequestFlags), and one nearer it once it has begun to come.
        int flags = getMediaRequestFlags(manifest.isLive(), isSeek, liveLastSequenceNumber, sabrStream.getLiveHeadSequenceNumber())
                | (isSeek ? getLiveSeekFlag(manifest, seekTimeUs + presentationTimeOffsetUs, sabrStream.getLiveHeadTimeMs()) : 0)
                | getLowBufferFlag(manifest.isLive(), bufferedAheadUs);
        flags |= getWholeSegmentFlag(manifest.isLive(), manifest.liveSegmentTargetDurationSec, flags);

        DataSpec dataSpec = new DataSpec(
                //Uri.parse(sabrStream.getRequestUrl()),
                Uri.parse(manifest.getRequestUrl(trackType)),
                //segmentUri.resolveUri(baseUrl),
                DataSpec.HTTP_METHOD_POST,
                //sabrStream.createVideoPlaybackAbrRequest(trackType, false).toByteArray(),
                manifest.createVideoPlaybackAbrRequest(trackType, false,
                        seekTimeUs != C.TIME_UNSET ? seekTimeUs + presentationTimeOffsetUs : C.TIME_UNSET).toByteArray(),
                0, 0, C.LENGTH_UNSET,
                //segmentUri.start,
                //segmentUri.start,
                //segmentUri.length,
                representation.getCacheKey(),
                flags,
                sabrHeaders);
        if (manifest.isLive()) {
            liveRequestItag = iTag;
            liveRequestSequenceNumber = liveLastSequenceNumber;
        }

        long sampleOffsetUs = -presentationTimeOffsetUs;
        Log.e(TAG, "Load media chunk: track=" + trackType + ", rn=" + manifest.getSabrRequestNumber()
                + ", startTimeMs=" + startTimeMs + ", backoffTimeMs=" + sabrStream.getBackoffTimeMs());
        return new ContainerMediaChunk(
                chunkDataSource,
                dataSpec,
                trackFormat,
                trackSelectionReason,
                trackSelectionData,
                startTimeUs,
                endTimeUs,
                seekTimeUs,
                clippedEndTimeUs,
                firstSegmentNum,
                segmentCount,
                sampleOffsetUs,
                representationHolder.extractorWrapper) {
            @Override
            protected ChunkExtractorWrapper.TrackOutputProvider getTrackOutputProvider(BaseMediaChunkOutput output) {
                // FIX: a response that ends mid-segment makes the server send that segment again
                return sampleDeduplicator != null ? sampleDeduplicator.wrap(this, output) : output;
            }
        };

        //if (representationHolder.extractorWrapper == null) {
        //    long endTimeUs = representationHolder.getSegmentEndTimeUs(firstSegmentNum);
        //    DataSpec dataSpec = new DataSpec(segmentUri.resolveUri(baseUrl),
        //            segmentUri.start, segmentUri.length, representation.getCacheKey());
        //    return new SingleSampleMediaChunk(dataSource, dataSpec, trackFormat, trackSelectionReason,
        //            trackSelectionData, startTimeUs, endTimeUs, firstSegmentNum, trackType, trackFormat);
        //} else {
        //    int segmentCount = 1;
        //    for (int i = 1; i < maxSegmentCount; i++) {
        //        RangedUri nextSegmentUri = representationHolder.getSegmentUrl(firstSegmentNum + i);
        //        RangedUri mergedSegmentUri = segmentUri.attemptMerge(nextSegmentUri, baseUrl);
        //        if (mergedSegmentUri == null) {
        //            // Unable to merge segment fetches because the URIs do not merge.
        //            break;
        //        }
        //        segmentUri = mergedSegmentUri;
        //        segmentCount++;
        //    }
        //    long endTimeUs = representationHolder.getSegmentEndTimeUs(firstSegmentNum + segmentCount - 1);
        //    long periodDurationUs = representationHolder.periodDurationUs;
        //    long clippedEndTimeUs =
        //            periodDurationUs != C.TIME_UNSET && periodDurationUs <= endTimeUs
        //                    ? periodDurationUs
        //                    : C.TIME_UNSET;
        //    // NOTE: next protobuf requests (during the playback)
        //    // MOD: add protobuf data
        //    //DataSpec dataSpec = new DataSpec(segmentUri.resolveUri(baseUrl),
        //    //        segmentUri.start, segmentUri.length, representation.getCacheKey());
        //    int sabrRequestNumber = sabrStream.getIncSabrRequestNumber();
        //    DataSpec dataSpec = new DataSpec(
        //            segmentUri.resolveUri(baseUrl),
        //            DataSpec.HTTP_METHOD_POST,
        //            sabrStream.buildInitVideoPlaybackAbrRequest(trackType).toByteArray(),
        //            0, 0, C.LENGTH_UNSET,
        //            //segmentUri.start,
        //            //segmentUri.start,
        //            //segmentUri.length,
        //            representation.getCacheKey(),
        //            0,
        //            sabrHeaders);
        //    long sampleOffsetUs = -representation.presentationTimeOffsetUs;
        //    return new ContainerMediaChunk(
        //            dataSource,
        //            dataSpec,
        //            trackFormat,
        //            trackSelectionReason,
        //            trackSelectionData,
        //            startTimeUs,
        //            endTimeUs,
        //            seekTimeUs,
        //            clippedEndTimeUs,
        //            firstSegmentNum,
        //            segmentCount,
        //            sampleOffsetUs,
        //            representationHolder.extractorWrapper);
        //}
    }

    private static AudioSelector createAudioSelection(int trackType, TrackSelection trackSelection) {
        if (trackType != C.TRACK_TYPE_AUDIO) {
            return null;
        }

        Format selectedFormat = trackSelection.getSelectedFormat();

        return new AudioSelector("selected_audio", false, selectedFormat);
    }

    private static VideoSelector createVideoSelection(int trackType, TrackSelection trackSelection) {
        if (trackType != C.TRACK_TYPE_VIDEO) {
            return null;
        }

        Format selectedFormat = trackSelection.getSelectedFormat();

        return new VideoSelector("selected_video", false, selectedFormat);
    }

    private static CaptionSelector createCaptionSelection(int trackType, TrackSelection trackSelection) {
        if (trackType != C.TRACK_TYPE_TEXT) {
            return null;
        }

        Format selectedFormat = trackSelection.getSelectedFormat();

        return new CaptionSelector("selected_caption", false, selectedFormat);
    }

    private static FormatSelector createFormatSelector(int trackType, TrackSelection trackSelection) {
        Format selectedFormat = trackSelection.getSelectedFormat();

        switch (trackType) {
            case C.TRACK_TYPE_AUDIO:
                return new FormatSelector("selected_audio", false, selectedFormat);
            case C.TRACK_TYPE_VIDEO:
                return new FormatSelector("selected_video", false, selectedFormat);
            case C.TRACK_TYPE_TEXT:
                return new FormatSelector("selected_caption", false, selectedFormat);
        }

        throw new IllegalStateException("Unknown track type");
    }

    /** {@link MediaChunkIterator} wrapping a {@link RepresentationHolder}. */
    //protected static final class RepresentationSegmentIterator extends BaseMediaChunkIterator {
    //
    //    private final RepresentationHolder representationHolder;
    //
    //    /**
    //     * Creates iterator.
    //     *
    //     * @param representation The {@link RepresentationHolder} to wrap.
    //     * @param firstAvailableSegmentNum The number of the first available segment.
    //     * @param lastAvailableSegmentNum The number of the last available segment.
    //     */
    //    public RepresentationSegmentIterator(
    //            RepresentationHolder representation,
    //            long firstAvailableSegmentNum,
    //            long lastAvailableSegmentNum) {
    //        super(/* fromIndex= */ firstAvailableSegmentNum, /* toIndex= */ lastAvailableSegmentNum);
    //        this.representationHolder = representation;
    //    }
    //
    //    @Override
    //    public DataSpec getDataSpec() {
    //        checkInBounds();
    //        Representation representation = representationHolder.representation;
    //        RangedUri segmentUri = representationHolder.getSegmentUrl(getCurrentIndex());
    //        Uri resolvedUri = segmentUri.resolveUri(representation.baseUrl);
    //        String cacheKey = representation.getCacheKey();
    //        return new DataSpec(resolvedUri, segmentUri.start, segmentUri.length, cacheKey);
    //    }
    //
    //    @Override
    //    public long getChunkStartTimeUs() {
    //        checkInBounds();
    //        return representationHolder.getSegmentStartTimeUs(getCurrentIndex());
    //    }
    //
    //    @Override
    //    public long getChunkEndTimeUs() {
    //        checkInBounds();
    //        return representationHolder.getSegmentEndTimeUs(getCurrentIndex());
    //    }
    //}

    /**
     * Loaded while a new session is asked for (see SabrManifest#requestSessionRefresh): it makes no request, and ends once the session
     * is in or the ask failed. The next chunk is then made with what there is. A chunk source that gives no chunk isn't asked again
     * until a load ends, and the track would load no more.
     */
    /* package */ static final class SessionWaitChunk extends Chunk {
        private static final long POLL_MS = 50;
        private final SabrManifest manifest;
        private volatile boolean canceled;

        SessionWaitChunk(DataSource dataSource, Format trackFormat, int trackSelectionReason, @Nullable Object trackSelectionData,
                         SabrManifest manifest) {
            super(dataSource, new DataSpec(Uri.EMPTY), C.DATA_TYPE_UNKNOWN, trackFormat, trackSelectionReason, trackSelectionData,
                    C.TIME_UNSET, C.TIME_UNSET);
            this.manifest = manifest;
        }

        @Override
        public void cancelLoad() {
            canceled = true;
        }

        /**
         * @throws InterruptedException canceled (the loader interrupts its thread), e.g. by a seek
         */
        @Override
        public void load() throws InterruptedException {
            // It times out (see SabrManifest#isSessionRefreshPending)
            while (!canceled && manifest.isSessionRefreshPending()) {
                Thread.sleep(POLL_MS);
            }
        }
    }

    /**
     * Opens no earlier than a time (elapsed realtime): a live stream's request for a segment that doesn't exist yet (see
     * maybeWaitForLiveSegment), or an init request the server asked to wait for (see maybeWaitForInit). The wait ends early when the
     * load is canceled (the loader interrupts its thread).
     */
    /* package */ static final class DelayedOpenDataSource implements DataSource {
        private final DataSource upstream;
        private final long openNotBeforeMs;

        DelayedOpenDataSource(DataSource upstream, long openNotBeforeMs) {
            this.upstream = upstream;
            this.openNotBeforeMs = openNotBeforeMs;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            upstream.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            long waitMs = openNotBeforeMs - SystemClock.elapsedRealtime();

            if (waitMs > 0) {
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Canceled while waiting to send the request");
                }
            }

            return upstream.open(dataSpec);
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            return upstream.read(buffer, offset, readLength);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return upstream.getUri();
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return upstream.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            upstream.close();
        }
    }

    /** Holds information about a snapshot of a single {@link Representation}. */
    protected static final class RepresentationHolder {

        /* package */ final @Nullable ChunkExtractorWrapper extractorWrapper;

        public final Representation representation;
        //public final @Nullable SabrSegmentIndex segmentIndex;

        private final long periodDurationUs;
        private final long segmentNumShift;

        /* package */ RepresentationHolder(
                long periodDurationUs,
                int trackType,
                Representation representation,
                boolean enableEventMessageTrack,
                List<Format> closedCaptionFormats,
                TrackOutput playerEmsgTrackOutput,
                SabrStream sabrStream) {
            this(
                    periodDurationUs,
                    representation,
                    createExtractorWrapper(
                            trackType,
                            representation,
                            enableEventMessageTrack,
                            closedCaptionFormats,
                            playerEmsgTrackOutput,
                            sabrStream),
                    /* segmentNumShift= */ 0
                    //representation.getIndex()
            );
        }

        private RepresentationHolder(
                long periodDurationUs,
                Representation representation,
                @Nullable ChunkExtractorWrapper extractorWrapper,
                long segmentNumShift
                //@Nullable SabrSegmentIndex segmentIndex
        ) {
            this.periodDurationUs = periodDurationUs;
            this.representation = representation;
            this.segmentNumShift = segmentNumShift;
            this.extractorWrapper = extractorWrapper;
            //this.segmentIndex = segmentIndex;
        }

        @CheckResult
            /* package */ RepresentationHolder copyWithNewRepresentation(
                long newPeriodDurationUs, Representation newRepresentation)
                throws BehindLiveWindowException {

            return new RepresentationHolder(
                    newPeriodDurationUs, newRepresentation, extractorWrapper, segmentNumShift);

            //SabrSegmentIndex oldIndex = representation.getIndex();
            //SabrSegmentIndex newIndex = newRepresentation.getIndex();

            //if (oldIndex == null) {
            //    // Segment numbers cannot shift if the index isn't defined by the manifest.
            //    return new RepresentationHolder(
            //            newPeriodDurationUs, newRepresentation, extractorWrapper, segmentNumShift, oldIndex);
            //}
            //
            //if (!oldIndex.isExplicit()) {
            //    // Segment numbers cannot shift if the index isn't explicit.
            //    return new RepresentationHolder(
            //            newPeriodDurationUs, newRepresentation, extractorWrapper, segmentNumShift, newIndex);
            //}
            //
            //int oldIndexSegmentCount = oldIndex.getSegmentCount(newPeriodDurationUs);
            //if (oldIndexSegmentCount == 0) {
            //    // Segment numbers cannot shift if the old index was empty.
            //    return new RepresentationHolder(
            //            newPeriodDurationUs, newRepresentation, extractorWrapper, segmentNumShift, newIndex);
            //}
            //
            //long oldIndexFirstSegmentNum = oldIndex.getFirstSegmentNum();
            //long oldIndexStartTimeUs = oldIndex.getTimeUs(oldIndexFirstSegmentNum);
            //long oldIndexLastSegmentNum = oldIndexFirstSegmentNum + oldIndexSegmentCount - 1;
            //long oldIndexEndTimeUs =
            //        oldIndex.getTimeUs(oldIndexLastSegmentNum)
            //                + oldIndex.getDurationUs(oldIndexLastSegmentNum, newPeriodDurationUs);
            //long newIndexFirstSegmentNum = newIndex.getFirstSegmentNum();
            //long newIndexStartTimeUs = newIndex.getTimeUs(newIndexFirstSegmentNum);
            //long newSegmentNumShift = segmentNumShift;
            //if (oldIndexEndTimeUs == newIndexStartTimeUs) {
            //    // The new index continues where the old one ended, with no overlap.
            //    newSegmentNumShift += oldIndexLastSegmentNum + 1 - newIndexFirstSegmentNum;
            //} else if (oldIndexEndTimeUs < newIndexStartTimeUs) {
            //    // There's a gap between the old index and the new one which means we've slipped behind the
            //    // live window and can't proceed.
            //    throw new BehindLiveWindowException();
            //} else if (newIndexStartTimeUs < oldIndexStartTimeUs) {
            //    // The new index overlaps with (but does not have a start position contained within) the old
            //    // index. This can only happen if extra segments have been added to the start of the index.
            //    newSegmentNumShift -=
            //            newIndex.getSegmentNum(oldIndexStartTimeUs, newPeriodDurationUs)
            //                    - oldIndexFirstSegmentNum;
            //} else {
            //    // The new index overlaps with (and has a start position contained within) the old index.
            //    newSegmentNumShift +=
            //            oldIndex.getSegmentNum(newIndexStartTimeUs, newPeriodDurationUs)
            //                    - newIndexFirstSegmentNum;
            //}
            //return new RepresentationHolder(
            //        newPeriodDurationUs, newRepresentation, extractorWrapper, newSegmentNumShift, newIndex);
        }

        //@CheckResult
        //    /* package */ RepresentationHolder copyWithNewSegmentIndex(SabrSegmentIndex segmentIndex) {
        //    return new RepresentationHolder(
        //            periodDurationUs, representation, extractorWrapper, segmentNumShift, segmentIndex);
        //}

        //public long getFirstSegmentNum() {
        //    return segmentIndex.getFirstSegmentNum() + segmentNumShift;
        //}
        //
        //public int getSegmentCount() {
        //    return segmentIndex.getSegmentCount(periodDurationUs);
        //}
        //
        //public long getSegmentStartTimeUs(long segmentNum) {
        //    return segmentIndex.getTimeUs(segmentNum - segmentNumShift);
        //}
        //
        //public long getSegmentEndTimeUs(long segmentNum) {
        //    return getSegmentStartTimeUs(segmentNum)
        //            + segmentIndex.getDurationUs(segmentNum - segmentNumShift, periodDurationUs);
        //}
        //
        //public long getSegmentNum(long positionUs) {
        //    return segmentIndex.getSegmentNum(positionUs, periodDurationUs) + segmentNumShift;
        //}
        //
        //public RangedUri getSegmentUrl(long segmentNum) {
        //    return segmentIndex.getSegmentUrl(segmentNum - segmentNumShift);
        //}

        //public long getFirstAvailableSegmentNum(
        //        SabrManifest manifest, int periodIndex, long nowUnixTimeUs) {
        //    if (getSegmentCount() == SabrSegmentIndex.INDEX_UNBOUNDED
        //            && manifest.timeShiftBufferDepthMs != C.TIME_UNSET) {
        //        // The index is itself unbounded. We need to use the current time to calculate the range of
        //        // available segments.
        //        long liveEdgeTimeUs = nowUnixTimeUs - C.msToUs(manifest.availabilityStartTimeMs);
        //        long periodStartUs = C.msToUs(manifest.getPeriod(periodIndex).startMs);
        //        long liveEdgeTimeInPeriodUs = liveEdgeTimeUs - periodStartUs;
        //        long bufferDepthUs = C.msToUs(manifest.timeShiftBufferDepthMs);
        //        return Math.max(
        //                getFirstSegmentNum(), getSegmentNum(liveEdgeTimeInPeriodUs - bufferDepthUs));
        //    }
        //    return getFirstSegmentNum();
        //}
        //
        //public long getLastAvailableSegmentNum(
        //        SabrManifest manifest, int periodIndex, long nowUnixTimeUs) {
        //    int availableSegmentCount = getSegmentCount();
        //    if (availableSegmentCount == SabrSegmentIndex.INDEX_UNBOUNDED) {
        //        // The index is itself unbounded. We need to use the current time to calculate the range of
        //        // available segments.
        //        long liveEdgeTimeUs = nowUnixTimeUs - C.msToUs(manifest.availabilityStartTimeMs);
        //        long periodStartUs = C.msToUs(manifest.getPeriod(periodIndex).startMs);
        //        long liveEdgeTimeInPeriodUs = liveEdgeTimeUs - periodStartUs;
        //        // getSegmentNum(liveEdgeTimeInPeriodUs) will not be completed yet, so subtract one to get
        //        // the index of the last completed segment.
        //        return getSegmentNum(liveEdgeTimeInPeriodUs) - 1;
        //    }
        //    return getFirstSegmentNum() + availableSegmentCount - 1;
        //}

        private static boolean mimeTypeIsWebm(String mimeType) {
            return mimeType.startsWith(MimeTypes.VIDEO_WEBM) || mimeType.startsWith(MimeTypes.AUDIO_WEBM)
                    || mimeType.startsWith(MimeTypes.APPLICATION_WEBM);
        }

        private static boolean mimeTypeIsRawText(String mimeType) {
            return MimeTypes.isText(mimeType) || MimeTypes.APPLICATION_TTML.equals(mimeType);
        }

        private static boolean needsExtractor(Representation representation) {
            String containerMimeType = representation.format.containerMimeType;
            return containerMimeType != null && !mimeTypeIsRawText(containerMimeType);
        }

        private static @Nullable ChunkExtractorWrapper createExtractorWrapper(
                int trackType,
                Representation representation,
                boolean enableEventMessageTrack,
                List<Format> closedCaptionFormats,
                TrackOutput playerEmsgTrackOutput,
                SabrStream sabrStream) {
            String containerMimeType = representation.format.containerMimeType;
            if (!needsExtractor(representation)) {
                return null;
            }

            // MOD: replaced with SabrExtractor
            //Extractor extractor;
            //if (MimeTypes.APPLICATION_RAWCC.equals(containerMimeType)) {
            //    extractor = new RawCcExtractor(representation.format);
            //} else if (mimeTypeIsWebm(containerMimeType)) {
            //    extractor = new MatroskaExtractor(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);
            //} else {
            //    int flags = 0;
            //    if (enableEventMessageTrack) {
            //        flags |= FragmentedMp4Extractor.FLAG_ENABLE_EMSG_TRACK;
            //    }
            //    extractor =
            //            new FragmentedMp4Extractor(
            //                    flags, null, null, null, closedCaptionFormats, playerEmsgTrackOutput);
            //}

            //Extractor extractor = new SabrExtractor(trackType, representation.format, sabrStream);

            Extractor extractor;
            if (MimeTypes.APPLICATION_RAWCC.equals(containerMimeType)) {
                extractor = new RawCcExtractor(representation.format);
            } else if (mimeTypeIsWebm(containerMimeType)) {
                extractor = new SabrMatroskaAdapter(SabrMatroskaAdapter.FLAG_DISABLE_SEEK_FOR_CUES, sabrStream);
            } else {
                int flags = 0;
                if (enableEventMessageTrack) {
                    flags |= SabrFragmentedMp4Adapter.FLAG_ENABLE_EMSG_TRACK;
                }
                extractor =
                        new SabrFragmentedMp4Adapter(
                                flags, null, null, null, closedCaptionFormats, playerEmsgTrackOutput, sabrStream);
            }

            // Prefer drmInitData obtained from the manifest over drmInitData obtained from the stream,
            // as per DASH IF Interoperability Recommendations V3.0, 7.5.3.
            return new ChunkExtractorWrapper(extractor, trackType, representation.format);
        }
    }
}
