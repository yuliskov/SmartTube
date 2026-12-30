package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.CheckResult;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.SeekParameters;
import com.google.android.exoplayer2.extractor.Extractor;
import com.google.android.exoplayer2.extractor.TrackOutput;
import com.google.android.exoplayer2.extractor.rawcc.RawCcExtractor;
import com.google.android.exoplayer2.source.BehindLiveWindowException;
import com.google.android.exoplayer2.source.chunk.BaseMediaChunkOutput;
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
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.trackselection.TrackSelection;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.upstream.LoaderErrorThrower;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.util.Assertions;
import com.google.android.exoplayer2.util.Log;
import com.google.android.exoplayer2.util.MimeTypes;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DefaultSabrChunkSource implements SabrChunkSource {
    public static final class Factory implements SabrChunkSource.Factory {

        private final DataSource.Factory dataSourceFactory;
        private final int maxSegmentsPerLoad;

        public Factory(DataSource.Factory dataSourceFactory) {
            this(dataSourceFactory, 1);
        }

        public Factory(DataSource.Factory dataSourceFactory, int maxSegmentsPerLoad) {
            this.dataSourceFactory = dataSourceFactory;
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
                @Nullable TransferListener transferListener) {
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
            return source;
        }

    }

    private static final String TAG = DefaultSabrChunkSource.class.getSimpleName();
    /**
     * The SabrError of a stream's config the server found malformed (see #onChunkLoadError)
     */
    private static final String MALFORMED_CONFIG = "sabr.malformed_config";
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
     * A live stream's media request comes as fast as the connection goes, as a video's does, when the server's head is this many
     * segments or more past the last one received (see getMediaRequestFlags): the segment asked for ends more than two segments before
     * the live end, and a response's segments (up to SabrLivePrefetcher#MAX_SEGMENTS_PER_RESPONSE) all exist
     */
    /* package */ static final int LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND = 4;
    @Nullable private static volatile LiveHeadWaitListener liveHeadWaitListener;
    @Nullable private static volatile TrackEndListener trackEndListener;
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
     * The next init chunk's request isn't sent before (elapsed realtime), see maybeWaitForInit
     */
    private long nextInitLoadTimeMs = C.TIME_UNSET;
    /**
     * The stream's NextRequestPolicy count when the last init chunk's request was made (see SabrStream#getNextRequestPolicyCount)
     */
    private int initRequestPolicyCount;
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
     * Why it's known (TrackEndListener's REASON_LAST_SEGMENT or REASON_NO_MEDIA)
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
        
        sabrHeaders = new HashMap<>();
        sabrHeaders.put("Content-Type", "application/x-protobuf");
        //sabrHeaders.put("Accept-Encoding", "identity");
        sabrHeaders.put("Accept", "application/vnd.yt-ump");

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

        // A request of the stream that had no answer is sent again on the stream's next host (see moveToNextHost)
        if (stream != null && dataSource instanceof SabrNextHost.Receiver) {
            ((SabrNextHost.Receiver) dataSource).setNextHost(this::moveToNextHost);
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

    /**
     * Of a live stream with segments of up to 2 s: the next ones are asked for while the player loads one (see SabrLivePrefetcher)
     */
    /* package */ void enableLivePrefetch(DataSource.Factory dataSourceFactory, @Nullable TransferListener transferListener) {
        if (sabrStream != null && manifest.isLive()
                && manifest.liveSegmentTargetDurationSec <= SabrLivePrefetcher.MAX_SEGMENT_DURATION_SEC) {
            livePrefetcher = new SabrLivePrefetcher(dataSourceFactory, transferListener);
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

        long bufferedDurationUs = loadPositionUs - playbackPositionUs;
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
            maybeWaitForInit(representationHolder);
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
        maybeWaitForLiveSegment(chunk);
        // FIX: the connection broke in the middle of the response, which ended the chunk early (see
        // SabrFragmentedMp4Adapter, SabrMatroskaAdapter). A media network that stalls is left as after a failed load.
        IOException responseError = sabrStream != null ? sabrStream.pollResponseError() : null;
        if (responseError != null && isEndpointConnectionFailure(chunk, responseError)
                && manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString())) {
            Log.w(TAG, "Requesting the rest of the segment on an alternate media network");
        }
        maybeEndTrack(chunk, responseError);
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
     * the format's last segment ends within a segment (DEFAULT_SEGMENT_DURATION_MS) of the period's end. Not with no segment received
     * since a seek: where the track ends isn't known then. The next getNextChunk tells the end. Not a live stream's: its head waits
     * (see maybeWaitForLiveSegment).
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

        // None since a seek (see SabrStream#reset): where the track's media ends isn't known
        if (periodDurationUs == C.TIME_UNSET || !sabrStream.hasSegmentStartTime(iTag)) {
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
        // Where its last segment ends, as its media header said, in the player's time: -1 with none since a seek
        long offsetMs = representationHolders[trackSelection.getSelectedIndex()].representation.presentationTimeOffsetUs / 1_000;
        long endMs = sabrStream != null && sabrStream.hasSegmentStartTime(iTag) ? sabrStream.getSegmentStartTimeMs(iTag) - offsetMs : -1;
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
        if (cause instanceof SabrReloadPlayerError && cancelable && sabrStream != null
                && manifest.requestSessionRefresh(chunkSessionId, ((SabrReloadPlayerError) cause).reloadPlaybackToken)) {
            Log.w(TAG, "Loading the chunk again with a new SABR session");
            resetSampleDeduplicator(); // the chunk is discarded with its samples
            return true;
        }

        // The server found the stream's config malformed: the same, with a new session asked for (the player response again, its config
        // with it), while the player plays what it buffered. The error was made fatal, and it surfaced only as the playback ran out of
        // its buffer, then the app reloaded the video with a fresh player response, which played on (XHQ422KW #1, #2: 43.6 s and 39.9 s
        // after the refused chunk). Not another protocol error: a fresh session was refused sabr.no_video_selected at once (C407H0FY
        // #6). One asked for too soon after the last is taken as one that didn't help (see SabrManifest#requestSessionRefresh).
        if (cause instanceof SabrProtocolError && MALFORMED_CONFIG.equals(((SabrProtocolError) cause).type) && cancelable
                && sabrStream != null && manifest.requestSessionRefresh(chunkSessionId, null)) {
            Log.w(TAG, "Malformed config: loading the chunk again with a new SABR session");
            resetSampleDeduplicator(); // the chunk is discarded with its samples
            return true;
        }

        if (cause instanceof SabrProtocolError) {
            // What was refused, and whether with a session just fetched again: the error is parsed from the response alone
            ((SabrProtocolError) cause).setRequest(manifest.getLastRequest(trackType), manifest.getSessionAgeMs());
        }

        // Refused with HTTP 401 or 403: the same, kept for the app by the error (see SabrRefusedRequest)
        SabrRefusedRequest.onLoadError(e, manifest.getLastRequest(trackType), manifest.getSessionAgeMs());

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
        if (!(chunk instanceof SingleSampleMediaChunk) && isEndpointConnectionFailure(chunk, e)) {
            if (!ValidatedNetwork.isAvailable()) {
                // Offline: the failure says nothing about the media network, don't leave it or mark it failed
                Log.w(TAG, "No validated network, keeping the SABR media network");
                return false;
            }

            if (manifest.maybeUseNextCdn(chunk.dataSpec.uri.toString())) {
                Log.w(TAG, "Retrying SABR request on an alternate media network");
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
     */
    private void maybeWaitForInit(RepresentationHolder representationHolder) {
        if (sabrStream == null || representationHolder.extractorWrapper == null
                || representationHolder.extractorWrapper.getSampleFormats() != null) {
            return; // the init segment came
        }

        // The wait is the last one asked for: one asked before this request was made isn't its answer's
        int backoffMs = sabrStream.getBackoffTimeMs();

        if (sabrStream.getNextRequestPolicyCount() == initRequestPolicyCount || backoffMs <= 0) {
            return;
        }

        long waitMs = Math.min(backoffMs, MAX_INIT_WAIT_MS);
        nextInitLoadTimeMs = SystemClock.elapsedRealtime() + waitMs;
        Log.d(TAG, "No init segment: the next init request waits " + waitMs + " ms");
    }

    /**
     * A live stream's request for the segment after its newest is answered with no media while that segment doesn't exist (at once,
     * or after the server held it a few seconds). Asked again at once, the same: requests in a loop, tens a second (seen 2026-11-15,
     * the audio track's, until the app reloaded the stream). The next one waits the backoff the server asks for (see
     * NextRequestPolicy), else a quarter of a segment.
     */
    private void maybeWaitForLiveSegment(Chunk chunk) {
        if (!manifest.isLive() || sabrStream == null || !(chunk instanceof MediaChunk) || liveRequestItag == -1) {
            return;
        }

        int itag = liveRequestItag;
        liveRequestItag = -1;

        // After a seek, the stream has none until one comes (see SabrStream#reset)
        if (sabrStream.hasSegmentStartTime(itag) && getLastSequenceNumber(itag) > liveRequestSequenceNumber) {
            return; // a new segment came
        }

        int backoffMs = sabrStream.getBackoffTimeMs();
        long waitMs = backoffMs > 0
                ? Math.min(backoffMs, MAX_LIVE_WAIT_MS)
                : Math.max(MIN_LIVE_WAIT_MS, manifest.liveSegmentTargetDurationSec * 1_000L / 4);
        nextLiveLoadTimeMs = SystemClock.elapsedRealtime() + waitMs;
        Log.d(TAG, "No new live segment: the next request waits " + waitMs + " ms");

        LiveHeadWaitListener listener = liveHeadWaitListener;

        if (listener != null) {
            listener.onLiveHeadWait(trackType, waitMs);
        }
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
        MediaHeader first = stream.getNewestLiveHeader(iTag);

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

            prefetcher.prefetch(iTag, sequenceNumber, () -> {
                // As if the segment before it were the newest one received: its number, and its start about where it should be
                MediaHeader before = last.toBuilder()
                        .setSequenceNumber((int) (sequenceNumber - 1))
                        .setStartMs(last.getStartMs() + offset * targetDurationMs)
                        .build();
                return new DataSpec(
                        Uri.parse(manifest.getRequestUrl(trackType)),
                        DataSpec.HTTP_METHOD_POST,
                        manifest.createLiveRequestAfter(trackType, before).toByteArray(),
                        0, 0, C.LENGTH_UNSET, null, 0, sabrHeaders);
            }, maxPrefetchBytes);
        }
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
     * @return its URL on the host the stream moved to, null for none
     */
    @Nullable
    private String moveToNextHost(String unansweredUrl) {
        SabrManifest manifest = this.manifest;

        if (sabrStream == null || !ValidatedNetwork.isAvailable() || !manifest.maybeUseNextCdn(unansweredUrl)) {
            return null;
        }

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
     * again (6J5HH7NN #1: 609 kbps of 2896, 15 s behind). Never FLAG_AFTER_SEEK: a live stream's first request isn't sent again
     * (see the app's SabrInitRetryDataSource).
     *
     * @param lastSequenceNumber of the format's segment received last, -1 for none since a seek
     * @param headSequenceNumber of the server's newest segment (see SabrStream#getLiveHeadSequenceNumber), -1 before it says
     */
    @DataSpec.Flags
    /* package */ static int getMediaRequestFlags(boolean isLive, boolean isSeek, long lastSequenceNumber, long headSequenceNumber) {
        if (!isLive) {
            return DataSpec.FLAG_MEDIA_AT_LINE_SPEED | (isSeek ? DataSpec.FLAG_AFTER_SEEK : 0);
        }

        boolean isBehindHead = !isSeek && lastSequenceNumber >= 0 && headSequenceNumber >= 0
                && headSequenceNumber - lastSequenceNumber >= LIVE_LINE_SPEED_MIN_SEGMENTS_BEHIND;

        return isBehindHead ? DataSpec.FLAG_MEDIA_AT_LINE_SPEED : 0;
    }

    private static boolean isEndpointConnectionFailure(Chunk chunk, Exception error) {
        if (!(error instanceof IOException) || error instanceof InvalidResponseCodeException) {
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

        // The server asked to wait before it's asked again (see maybeWaitForInit). The chunk is loaded now, its request waits.
        DataSource chunkDataSource = dataSource;
        if (nextInitLoadTimeMs != C.TIME_UNSET) {
            chunkDataSource = new DelayedOpenDataSource(dataSource, nextInitLoadTimeMs);
            nextInitLoadTimeMs = C.TIME_UNSET;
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
                    0, 0, C.LENGTH_UNSET, representation.getCacheKey(), 0,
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
        chunkSessionId = sessionId;

        // A live stream at its head: the next segment doesn't exist yet. The chunk is loaded now, its request waits: a chunk source
        // that gives none isn't asked again until a load ends (the player stalled). Also a seek retried after an answer with no media
        // (see getNextChunk): the seek's target may be the head's next segment.
        DataSource chunkDataSource = maybePrefetch(trackType, iTag, isSeek);
        if (nextLiveLoadTimeMs != C.TIME_UNSET) {
            if (chunkDataSource == dataSource) {
                chunkDataSource = new DelayedOpenDataSource(dataSource, nextLiveLoadTimeMs);
            }
            nextLiveLoadTimeMs = C.TIME_UNSET;
        }

        // Of a live stream: the segment received last before this request, -1 for none since a seek (see SabrStream#reset)
        long liveLastSequenceNumber = manifest.isLive() && !isSeek && sabrStream.hasSegmentStartTime(iTag)
                ? getLastSequenceNumber(iTag) : -1;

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
                // The first after a seek, which the playback waits for: sent again when it isn't answered soon, as an init request is
                // (see the app's SabrInitRetryDataSource). Q3MW53RV #1: both loads after a seek stayed unopened for 6.8 s and 9.6 s,
                // and the stall was called 21 s in. Not a live stream's: its server may hold a request at its head till the segment
                // exists (see maybeWaitForLiveSegment), which isn't a host that doesn't answer. A video's comes as fast as the
                // connection goes, and one that crawls may be ended where it got to (see the app's CrawlCutDataSource): so does a
                // live stream's that is behind its head (see getMediaRequestFlags).
                getMediaRequestFlags(manifest.isLive(), isSeek, liveLastSequenceNumber, sabrStream.getLiveHeadSequenceNumber()),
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
