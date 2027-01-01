package com.google.android.exoplayer2.source.sabr.parser;

import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.extractor.ExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.BrokenResponseError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.PoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrStreamError;
import com.google.android.exoplayer2.source.sabr.parser.misc.Utils;
import com.google.android.exoplayer2.source.sabr.parser.models.ConsumedRange;
import com.google.android.exoplayer2.source.sabr.parser.models.FormatSelector;
import com.google.android.exoplayer2.source.sabr.parser.models.Segment;
import com.google.android.exoplayer2.source.sabr.parser.models.SelectedFormat;
import com.google.android.exoplayer2.source.sabr.parser.parts.FormatInitializedSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSeekSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentDataSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentEndSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentInitSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart.PoTokenStatus;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessFormatInitializationMetadataResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessLiveMetadataResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessMediaEndResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessMediaHeaderResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessMediaResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessSabrSeekResult;
import com.google.android.exoplayer2.source.sabr.parser.results.ProcessStreamProtectionStatusResult;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.LiveMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.NextRequestPolicy;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.SabrContextSendingPolicy;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.SabrContextUpdate;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.SabrSeek;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamProtectionStatus;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamProtectionStatus.Status;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.SabrContext;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.TimeRange;
import com.google.protobuf.ByteString;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class SabrProcessor {
    private static final String TAG = SabrProcessor.class.getSimpleName();
    private static final int NO_VALUE = -1;
    private final String videoPlaybackUstreamerConfig;
    private final ClientInfo clientInfo;
    private FormatSelector formatSelector;
    private final int liveSegmentTargetDurationToleranceMs;
    private final int liveSegmentTargetDurationSec;
    private long playerTimeMs;
    /**
     * Replaced when the streams are fetched again (see SabrManifest#refreshSession, #requestSessionRefresh). Read on the loader's thread.
     */
    private volatile String poToken;
    private final boolean postLive;
    private final String videoId;
    private final long durationMs;
    private final Map<Long, Segment> partialSegments;
    private final Map<FormatId, SelectedFormat> selectedFormats;
    private Status streamProtectionStatus;
    private boolean isLive;
    private volatile LiveMetadata liveMetadata; // read on the playback thread too (see getLiveHeadSequenceNumber)
    private long totalDurationMs;
    private NextRequestPolicy nextRequestPolicy;
    private final Map<Integer, SabrContextUpdate> sabrContextUpdates;
    private final Set<Integer> sabrContextsToSend;
    private final Map<Integer, MediaHeader> initializedFormats;
    /**
     * The newest media segment's header of each format as soon as it's read, its media still to come, with its start and duration (of a
     * live stream, estimated when the header has none). Cleared by a reset (a seek). See getNewestHeader.
     */
    private final Map<Integer, MediaHeader> newestHeaders = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * Of the response being read, the first media segment's header of each format that ended in it: a response can bring several
     * segments (0FGP15AC: a resume at 0:38 had its video chunk "from 0:42.5", its last segment's start). Cleared as a response begins
     * (see SabrStream#onResponseStart) and by a reset. See getResponseFirstHeader.
     */
    private final Map<Integer, MediaHeader> responseFirstHeaders = new java.util.concurrent.ConcurrentHashMap<>();
    private final FormatSelector emptySelector;
    private volatile SabrStreamError unthrownError;

    public SabrProcessor(
            @NonNull String videoPlaybackUstreamerConfig,
            @NonNull ClientInfo clientInfo,
            int liveSegmentTargetDurationSec,
            int liveSegmentTargetDurationToleranceMs,
            long playerTimeMs,
            String poToken,
            boolean postLive,
            String videoId,
            long durationMs
    ) {
        this.videoPlaybackUstreamerConfig = videoPlaybackUstreamerConfig;
        this.poToken = poToken;
        this.clientInfo = clientInfo;
        this.liveSegmentTargetDurationSec = liveSegmentTargetDurationSec != NO_VALUE ? liveSegmentTargetDurationSec : 5;
        this.liveSegmentTargetDurationToleranceMs = liveSegmentTargetDurationToleranceMs != NO_VALUE ? liveSegmentTargetDurationToleranceMs : 100;
        if (this.liveSegmentTargetDurationToleranceMs >= (this.liveSegmentTargetDurationSec * 1_000) / 2) {
            throw new IllegalArgumentException("liveSegmentTargetDurationToleranceMs must be less than half of liveSegmentTargetDurationSec in milliseconds");
        }
        this.playerTimeMs = playerTimeMs != NO_VALUE ? playerTimeMs : 0;
        if (this.playerTimeMs < 0) {
            throw new IllegalArgumentException("start_time_ms must be greater than or equal to 0");
        }

        this.postLive = postLive;
        isLive = false;
        this.videoId = videoId;
        this.durationMs = durationMs;

        //audioFormatSelector = audioSelection;
        //videoFormatSelector = videoSelection;
        //captionFormatSelector = captionSelection;

        // IMPORTANT: initialized formats is assumed to contain only ACTIVE formats
        selectedFormats = new java.util.concurrent.ConcurrentHashMap<>(); // read on other threads too (see #getFormatId)

        partialSegments = new HashMap<>();
        totalDurationMs = NO_VALUE;
        sabrContextsToSend = new HashSet<>();
        sabrContextUpdates = new HashMap<>();
        initializedFormats = new HashMap<>();
        emptySelector = new FormatSelector("ignore", true);
        initializeFormatSelector();
    }

    public long getPlayerTimeMs() {
        return playerTimeMs;
    }

    public void setPlayerTimeMs(long playerTimeMs) {
        this.playerTimeMs = playerTimeMs;
    }

    private void initializeFormatSelector() {
        if (formatSelector == null) {
            formatSelector = emptySelector;
        }

        //int enabledTrackTypesBitfield = 0;  // Audio+Video

        //if (videoFormatSelector.discardMedia) {
        //    enabledTrackTypesBitfield = 1; // Audio only
        //}
        //
        //if (!captionFormatSelector.discardMedia) {
        //    // SABR does not support caption-only or audio+captions only - can only get audio+video with captions
        //    // If audio or video is not selected, the tracks will be initialized but marked as buffered.
        //    enabledTrackTypesBitfield = 7;
        //}
        //
        //Log.d(TAG, "Starting playback at: %sms", playerTimeMs);
        //clientAbrState = ClientAbrState.newBuilder()
        //        .setPlayerTimeMs(playerTimeMs)
        //        .setEnabledTrackTypesBitfield(enabledTrackTypesBitfield)
        //        .setDrcEnabled(false) // Required to stream DRC formats
        //        .build();
    }

    public ProcessMediaHeaderResult processMediaHeader(MediaHeader mediaHeader) {
        if (mediaHeader.hasVideoId() && videoId != null && !Helpers.equals(mediaHeader.getVideoId(), videoId)) {
            throw new SabrStreamError(
                    String.format("Received unexpected MediaHeader for video %s (expecting %s)", mediaHeader.getVideoId(), videoId));
        }

        if (!mediaHeader.hasFormatId()) {
            throw new SabrStreamError(String.format("FormatId not found in MediaHeader (media_header=%s)", mediaHeader));
        }

        // MOD: triggered even when no match found (probably multi thread issue?)
        // Guard. This should not happen, except if we don't clear partial segments
        //if (partialSegments.containsKey(Utils.toLong(mediaHeader.getHeaderId()))) {
        //    throw new SabrStreamError(String.format("Header ID %s already exists", mediaHeader.getHeaderId()));
        //}

        SelectedFormat initializedFormat = selectedFormats.get(mediaHeader.getFormatId());

        if (initializedFormat == null) {
            throw new SabrStreamError(String.format("Initialized format not found for %s", mediaHeader.getFormatId()));
        }

        if (mediaHeader.hasCompressionAlgorithm()) {
            // Unknown when this is used, but it is not supported currently
            throw new SabrStreamError(String.format("Compression not supported in MediaHeader (media_header=%s)", mediaHeader));
        }

        int sequenceNumber = mediaHeader.hasSequenceNumber() ? mediaHeader.getSequenceNumber() : NO_VALUE;
        boolean isInitSegment = mediaHeader.getIsInitSeg();

        if (sequenceNumber == NO_VALUE && !isInitSegment) {
            throw new SabrStreamError(String.format("Sequence number not found in MediaHeader (media_header=%s)", mediaHeader));
        }

        initializedFormat.sequenceLmt = mediaHeader.hasSequenceLmt() ? mediaHeader.getSequenceLmt() : NO_VALUE;

        TimeRange timeRange = mediaHeader.hasTimeRange() ? mediaHeader.getTimeRange() : null;
        long startMs = mediaHeader.hasStartMs() ? mediaHeader.getStartMs()
                : timeRange != null && timeRange.hasStartTicks() && timeRange.hasTimescale()
                    ? Utils.ticksToMs(timeRange.getStartTicks(), timeRange.getTimescale())
                : 0;

        // Calculate duration of this segment
        // For videos, either duration_ms or time_range should be present
        // For live streams, calculate segment duration based on live metadata target segment duration
        long actualDurationMs = mediaHeader.hasDurationMs() ? mediaHeader.getDurationMs()
                : timeRange != null && timeRange.hasDurationTicks() && timeRange.hasTimescale()
                    ? Utils.ticksToMs(timeRange.getDurationTicks(), timeRange.getTimescale())
                : NO_VALUE;

        int estimatedDurationMs = NO_VALUE;
        if (isLive()) {
            // Underestimate the duration of the segment slightly as
            // the real duration may be slightly shorter than the target duration.
            estimatedDurationMs = (getLiveSegmentTargetDurationSec() * 1_000) - getLiveSegmentTargetDurationToleranceMs();
        } else if (isInitSegment) {
            estimatedDurationMs = 0;
        }

        long durationMs = actualDurationMs != NO_VALUE ? actualDurationMs : estimatedDurationMs;

        // Guard: Bail out if we cannot determine the duration, which we need to progress.
        if (durationMs == NO_VALUE) {
            throw new SabrStreamError(
                    String.format("Cannot determine duration of segment %s (media_header=%s)", sequenceNumber, mediaHeader));
        }

        // Known before its media: a prefetch goes on from it at once (initializedFormats has it only at its MEDIA_END)
        boolean hasStart = mediaHeader.hasStartMs() || timeRange != null && timeRange.hasStartTicks() && timeRange.hasTimescale();

        if (!isInitSegment && hasStart) {
            newestHeaders.put(mediaHeader.getItag(), mediaHeader.toBuilder()
                    .setStartMs(startMs)
                    .setDurationMs(durationMs)
                    .build());
        }

        long estimatedContentLength = NO_VALUE;
        if (isLive() && !mediaHeader.hasContentLength() && mediaHeader.hasBitrateBps()) {
            estimatedContentLength = (long) Math.ceil(mediaHeader.getBitrateBps() * ((double) durationMs / 1_000));
        }

        Segment segment = new Segment(
                mediaHeader,
                mediaHeader.getFormatId(),
                isInitSegment,
                durationMs,
                mediaHeader.hasStartRange() ? mediaHeader.getStartRange() : NO_VALUE,
                sequenceNumber,
                mediaHeader.hasContentLength() ? mediaHeader.getContentLength() : estimatedContentLength,
                estimatedContentLength != NO_VALUE,
                startMs,
                initializedFormat,
                actualDurationMs == 0 || actualDurationMs == NO_VALUE,
                initializedFormat.discard,
                false,
                mediaHeader.hasSequenceLmt() ? mediaHeader.getSequenceLmt() : NO_VALUE
        );

        partialSegments.put(Utils.toLong(mediaHeader.getHeaderId()), segment);

        ProcessMediaHeaderResult result = new ProcessMediaHeaderResult();

        if (!segment.discard) {
            result.sabrPart = new MediaSegmentInitSabrPart(
                    segment.initializedFormat.formatSelector,
                    segment.formatId,
                    playerTimeMs > 0 ? playerTimeMs : NO_VALUE,
                    segment.sequenceNumber,
                    segment.initializedFormat.totalSegments,
                    segment.durationMs,
                    segment.durationEstimated,
                    segment.startRange,
                    segment.startMs,
                    segment.isInitSegment,
                    segment.contentLength,
                    segment.contentLengthEstimated
            );
        }

        Log.d(TAG, "Initialized Media Header %s for sequence %s. Segment: %s",
                Utils.toLong(mediaHeader.getHeaderId()), sequenceNumber, segment);

        return result;
    }

    public ProcessMediaResult processMedia(long headerId, int contentLength, ExtractorInput data) throws IOException, InterruptedException {
        Segment segment = partialSegments.get(headerId);
        if (segment == null) {
            Log.e(TAG, "Header ID %s not found", headerId);
            throw newHeaderNotFoundError(headerId);
        }

        int segmentStartBytes = segment.receivedDataLength;
        segment.receivedDataLength += contentLength;

        ProcessMediaResult result = new ProcessMediaResult();

        if (!segment.discard) {
            Log.d(TAG, "processMedia: part created. contentLength: %s", contentLength);
            result.sabrPart = new MediaSegmentDataSabrPart(
                    segment.initializedFormat.formatSelector,
                    segment.formatId,
                    segment.sequenceNumber,
                    segment.isInitSegment,
                    segment.initializedFormat.totalSegments,
                    segment.startMs,
                    data,
                    contentLength,
                    segmentStartBytes
            );
        } else {
            Log.d(TAG, "processMedia: part discarded. contentLength: %s, itag: %s", contentLength, segment.formatId.getItag());
            data.skipFully(contentLength);
        }

        return result;
    }

    /**
     * Media of a segment the response didn't announce: the response is out of step, not a server that said no. As a SabrStreamError, its
     * chunk was never loaded again, and the app took it for a refusal and made a new poToken, with 26 s still buffered (APVV5MR8 #1:
     * the two tries before ended early).
     */
    private static BrokenResponseError newHeaderNotFoundError(long headerId) {
        return new BrokenResponseError(String.format("Header ID %s not found in partial segments", headerId));
    }

    public ProcessMediaEndResult processMediaEnd(long headerId) {
        Segment segment = partialSegments.remove(headerId);
        if (segment == null) {
            Log.e(TAG, "Header ID %s not found", headerId);
            throw newHeaderNotFoundError(headerId);
        }

        if (!segment.mediaHeader.getIsInitSeg()) {
            MediaHeader mediaHeader = segment.mediaHeader;
            TimeRange timeRange = mediaHeader.hasTimeRange() ? mediaHeader.getTimeRange() : null;
            // Its start given as a time range only (see processMediaHeader). A live header with no start keeps none: the buffered range
            // goes by the segment numbers then (see SabrManifest#createPartialBufferRange).
            boolean isStartInRange = !mediaHeader.hasStartMs() && timeRange != null && timeRange.hasStartTicks() && timeRange.hasTimescale();
            // A live segment's header has no duration: the estimate is kept (see processMediaHeader)
            boolean isDurationMissing = !mediaHeader.hasDurationMs() && segment.durationMs > 0;

            // Kept with the start and the duration worked out for it: the next request asks for the time it ends at (see
            // getSegmentStartTimeMs), its start plus its duration. ANDROID_VR's headers give both only as a time range (start_ticks,
            // duration_ticks, timescale), and each request asked for 0 + 0: the server sent segment 1 again every time, the buffer never
            // grew past the first answer's 35 s, and the video stalled and reloaded every 35-40 s (ANDROID_VR_PICO, 2026-12-18).
            if (isStartInRange || isDurationMissing) {
                MediaHeader.Builder builder = mediaHeader.toBuilder();

                if (isStartInRange) {
                    builder.setStartMs(segment.startMs);
                }

                if (isDurationMissing) {
                    builder.setDurationMs(segment.durationMs);
                }

                mediaHeader = builder.build();
            }

            initializedFormats.put(mediaHeader.getItag(), mediaHeader);

            if (!responseFirstHeaders.containsKey(mediaHeader.getItag())) {
                responseFirstHeaders.put(mediaHeader.getItag(), mediaHeader);
            }
        }

        Log.d(TAG, "MediaEnd for %s (sequence %s, data length = %s)",
                segment.formatId, segment.sequenceNumber, segment.receivedDataLength);

        // MOD: remove. receivedDataLength != segment.contentLength
        //if (segment.contentLength != -1 && segment.receivedDataLength != segment.contentLength) {
        //    if (segment.contentLengthEstimated) {
        //        Log.d(TAG, "Content length for %s (sequence %s) was estimated, " +
        //                "estimated %s bytes, got %s bytes",
        //                segment.formatId, segment.sequenceNumber, segment.contentLength, segment.receivedDataLength);
        //    } else {
        //        throw new SabrStreamError(String.format("Content length mismatch for %s (sequence %s): " +
        //                "expected %s bytes, got %s bytes",
        //                segment.formatId, segment.sequenceNumber, segment.contentLength, segment.receivedDataLength));
        //    }
        //}

        ProcessMediaEndResult result = new ProcessMediaEndResult();

        // Only count received segments as new segments if they are not consumed.
        // Discarded segments that are not consumed are considered new segments.
        if (!segment.consumed) {
            result.isNewSegment = true;
        }

        // Return the segment here instead of during MEDIA part(s) because:
        // 1. We can validate that we received the correct data length
        // 2. In the case of a retry during segment media, the partial data is not sent to the consumer
        if (!segment.discard) {
            // This needs to be yielded AFTER we have processed the segment
            // So the consumer can see the updated consumed ranges and use them for e.g. syncing between concurrent streams
            result.sabrPart = new MediaSegmentEndSabrPart(
                    segment.initializedFormat.formatSelector,
                    segment.formatId,
                    segment.sequenceNumber,
                    segment.isInitSegment,
                    segment.initializedFormat.totalSegments,
                    segment.startMs,
                    segment.durationMs
            );
        } else {
            Log.d(TAG, "Discarding media for %s", segment.initializedFormat.formatId);
        }

        if (segment.isInitSegment) {
            segment.initializedFormat.initSegment = segment;
            // Do not create a consumed range for init segments
            return result;
        }

        if (segment.initializedFormat.currentSegment != null && isLive()) {
            Segment previousSegment = segment.initializedFormat.currentSegment;
            Log.d(TAG, "Previous segment %s for format %s " +
                    "estimated duration difference from this segment (%s): %sms",
                    previousSegment.sequenceNumber, segment.formatId, segment.sequenceNumber,
                    segment.startMs - (previousSegment.startMs + previousSegment.durationMs));
        }

        segment.initializedFormat.currentSegment = segment;

        if (segment.consumed) {
            // Segment is already consumed, do not create a new consumed range. It was probably discarded.
            // This can be expected to happen in the case of video-only, where we discard the audio track (and mark it as entirely buffered)
            // We still want to create/update consumed range for discarded media IF it is not already consumed
            Log.d(TAG, "%s} segment %s already consumed, not creating or updating consumed range (discard=%s)",
                    segment.formatId, segment.sequenceNumber, segment.discard);
            return result;
        }

        // Try to find a consumed range for this segment in sequence
        ConsumedRange consumedRange =
                Helpers.findFirst(segment.initializedFormat.consumedRanges, cr -> cr.endSequenceNumber == segment.sequenceNumber - 1);

        if (consumedRange == null) {
            // Create a new consumed range starting from this segment
            segment.initializedFormat.consumedRanges.add(new ConsumedRange(
                    segment.startMs,
                    segment.durationMs,
                    segment.sequenceNumber,
                    segment.sequenceNumber
            ));
            Log.d(TAG, "Created new consumed range for %s %s",
                    segment.initializedFormat.formatId, segment.initializedFormat.consumedRanges.get(segment.initializedFormat.consumedRanges.size() - 1));
            return result;
        }

        // Update the existing consumed range to include this segment
        consumedRange.endSequenceNumber = segment.sequenceNumber;
        consumedRange.durationMs = (segment.startMs - consumedRange.startTimeMs) + segment.durationMs;

        // TODO: Conduct a seek on consumed ranges

        return result;
    }

    public ProcessStreamProtectionStatusResult processStreamProtectionStatus(StreamProtectionStatus streamProtectionStatus) {
        this.streamProtectionStatus = streamProtectionStatus.hasStatus() ? streamProtectionStatus.getStatus() : null;
        Status status = streamProtectionStatus.getStatus();
        String poToken = this.poToken;
        PoTokenStatus resultStatus = null;

        if (status == Status.OK) {
            resultStatus = poToken != null ? PoTokenStatus.OK : PoTokenStatus.NOT_REQUIRED;
        } else if (status == Status.ATTESTATION_PENDING) {
            resultStatus = poToken != null ? PoTokenStatus.PENDING : PoTokenStatus.PENDING_MISSING;
        } else if (status == Status.ATTESTATION_REQUIRED) {
            resultStatus = poToken != null ? PoTokenStatus.INVALID : PoTokenStatus.MISSING;
        } else {
            Log.w(TAG, "Received an unknown StreamProtectionStatus: %s", streamProtectionStatus);
        }

        ProcessStreamProtectionStatusResult result = new ProcessStreamProtectionStatusResult();

        if (resultStatus != null) {
            result.sabrPart = new PoTokenStatusSabrPart(resultStatus);
        }

        // NOTE: PoToken attestation may fail a few times before passing, so a failure isn't proof it won't succeed.
        this.unthrownError = status != Status.OK ? new PoTokenError(resultStatus) : null;

        return result;
    }

    public ProcessFormatInitializationMetadataResult processFormatInitializationMetadata(FormatInitializationMetadata formatInitMetadata) {
        ProcessFormatInitializationMetadataResult result = new ProcessFormatInitializationMetadataResult();

        if (formatInitMetadata.hasFormatId() && selectedFormats.containsKey(formatInitMetadata.getFormatId())) {
            Log.d(TAG, "Format %s already initialized", formatInitMetadata.getFormatId());
            return result;
        }

        if (formatInitMetadata.hasVideoId() && videoId != null && !formatInitMetadata.getVideoId().equals(videoId)) {
            throw new SabrStreamError(String.format("Received unexpected Format Initialization Metadata for video" +
                    "  %s (expecting %s)", formatInitMetadata.getVideoId(), videoId));
        }

        FormatSelector formatSelector = matchFormatSelector(formatInitMetadata);

        if (formatSelector == null) {
            // Should not happen. If we ignored the format the server may refuse to send us any more data
            throw new SabrStreamError(String.format("Received format %s but it does not match any format selector", formatInitMetadata.getFormatId()));
        }

        // Guard: Check if the format selector is already in use by another initialized format.
        // This can happen when the server changes the format to use (e.g. changing quality).
        //
        // Changing a format will require adding some logic to handle inactive formats.
        // Given we only provide one FormatId currently, and this should not occur in this case,
        // we will mark this as not currently supported and bail.
        for (SelectedFormat selectedFormat : selectedFormats.values()) {
            if (selectedFormat.formatSelector == formatSelector && !formatSelector.isDiscardMedia()) {
                throw new SabrStreamError("Server changed format. Changing formats is not currently supported");
            }
        }

        long durationMs = Utils.ticksToMs(
                formatInitMetadata.hasDurationUnits() ? formatInitMetadata.getDurationUnits() : -1,
                formatInitMetadata.hasDurationTimescale() ? formatInitMetadata.getDurationTimescale() : -1
        );

        long totalSegments = formatInitMetadata.hasEndSegmentNumber() ? formatInitMetadata.getEndSegmentNumber() : -1;

        if (totalSegments == -1 && liveMetadata != null && liveMetadata.hasHeadSequenceNumber()) {
            totalSegments = liveMetadata.getHeadSequenceNumber();
        }

        SelectedFormat initializedFormat = new SelectedFormat(
                formatInitMetadata.hasFormatId() ? formatInitMetadata.getFormatId() : null,
                durationMs,
                formatInitMetadata.hasEndTimeMs() ? formatInitMetadata.getEndTimeMs() : -1,
                formatInitMetadata.hasMimeType() ? formatInitMetadata.getMimeType() : null,
                formatInitMetadata.hasVideoId() ? formatInitMetadata.getVideoId() : null,
                formatSelector,
                totalSegments,
                formatSelector.isDiscardMedia()
        );

        totalDurationMs = Math.max(
                totalDurationMs != -1 ? totalDurationMs : 0,
                Math.max(formatInitMetadata.hasEndTimeMs() ? formatInitMetadata.getEndTimeMs() : 0, durationMs != -1 ? durationMs : 0)
        );

        if (initializedFormat.discard) {
            // Mark the entire format as buffered into oblivion if we plan to discard all media.
            // This stops the server sending us any more data for this format.
            // Note: Using JS_MAX_SAFE_INTEGER but could use any maximum value as long as the server accepts it.
            initializedFormat.consumedRanges.clear();
            initializedFormat.consumedRanges.add(new ConsumedRange(
                    0,
                    Integer.MAX_VALUE, // ((long) Math.pow(2, 53)) - 1
                    0,
                    Integer.MAX_VALUE // ((long) Math.pow(2, 53)) - 1
            ));
        }

        if (formatInitMetadata.hasFormatId()) {
            selectedFormats.put(formatInitMetadata.getFormatId(), initializedFormat);
            Log.d(TAG, "Initialized Format: %s", initializedFormat.formatId);
        }

        if (!initializedFormat.discard) {
            result.sabrPart = new FormatInitializedSabrPart(
                    formatInitMetadata.hasFormatId() ? formatInitMetadata.getFormatId() : null,
                    formatSelector,
                    formatInitMetadata.hasEndTimeMs() ? formatInitMetadata.getEndTimeMs() : -1
            );
        }

        return result;
    }

    public void processNextRequestPolicy(NextRequestPolicy nextRequestPolicy) {
        this.nextRequestPolicy = nextRequestPolicy;
        Log.d(TAG, "Registered new NextRequestPolicy: %s", nextRequestPolicy);
    }

    public ProcessLiveMetadataResult processLiveMetadata(LiveMetadata liveMetadata) {
        this.liveMetadata = liveMetadata;

        if (liveMetadata.hasHeadSequenceTimeMs()) {
            totalDurationMs = liveMetadata.getHeadSequenceTimeMs();
        }

        // If we have a head sequence number, we need to update the total sequences for each initialized format
        // For livestreams, it is not available in the format initialization metadata
        if (liveMetadata.hasHeadSequenceNumber()) {
            for (SelectedFormat izf : selectedFormats.values()) {
                izf.totalSegments = liveMetadata.getHeadSequenceNumber();
            }
        }

        ProcessLiveMetadataResult result = new ProcessLiveMetadataResult();

        // If the current player time is less than the min dvr time, simulate a server seek to the min dvr time.
        // The server SHOULD send us a SABR_SEEK part in this case, but it does not always happen (e.g. ANDROID_VR)
        // The server SHOULD NOT send us segments before the min dvr time, so we should assume that the player time is correct.
        long minSeekableTimeMs = Utils.ticksToMs(liveMetadata.hasMinSeekableTimeTicks() ? liveMetadata.getMinSeekableTimeTicks() : -1,
                liveMetadata.hasMinSeekableTimescale() ? liveMetadata.getMinSeekableTimescale() : -1);
        if (minSeekableTimeMs != -1 && playerTimeMs > 0 && playerTimeMs < minSeekableTimeMs) {
            Log.d(TAG, "Player time %s is less than min seekable time %s, simulating server seek",
                    playerTimeMs, minSeekableTimeMs);
            playerTimeMs = minSeekableTimeMs;
            for (SelectedFormat izf : selectedFormats.values()) {
                izf.currentSegment = null; // Clear the current segment as we expect segments to no longer be in order.
                result.seekSabrParts.add(
                        new MediaSeekSabrPart(
                                MediaSeekSabrPart.Reason.SERVER_SEEK,
                                izf.formatId,
                                izf.formatSelector
                        )
                );
            }
        }

        return result;
    }

    public ProcessSabrSeekResult processSabrSeek(SabrSeek sabrSeek) {
        long seekTo = Utils.ticksToMs(sabrSeek.hasSeekMediaTime() ? sabrSeek.getSeekMediaTime() : -1, sabrSeek.hasSeekMediaTimescale() ? sabrSeek.getSeekMediaTimescale() : -1);
        if (seekTo == -1) {
            throw new SabrStreamError(String.format("Server sent a SabrSeek part that is missing required seek data: %s", sabrSeek));
        }
        Log.d(TAG, "Seeking to %sms", seekTo);
        playerTimeMs = seekTo;

        ProcessSabrSeekResult result = new ProcessSabrSeekResult();

        // Clear latest segment of each initialized format
        // as we expect them to no longer be in order.
        for (SelectedFormat initializedFormat : selectedFormats.values()) {
            initializedFormat.currentSegment = null;
            result.seekSabrParts.add(
                    new MediaSeekSabrPart(
                            MediaSeekSabrPart.Reason.SERVER_SEEK,
                            initializedFormat.formatId,
                            initializedFormat.formatSelector
                    )
            );
        }
        return result;
    }

    public void processSabrContextUpdate(SabrContextUpdate sabrCtxUpdate) {
        if (!sabrCtxUpdate.hasType() || !sabrCtxUpdate.hasValue() || !sabrCtxUpdate.hasWritePolicy()) {
            Log.w(TAG, "Received an invalid SabrContextUpdate, ignoring");
            return;
        }

        if (sabrCtxUpdate.getWritePolicy() == SabrContextUpdate.SabrContextWritePolicy.SABR_CONTEXT_WRITE_POLICY_KEEP_EXISTING
                && sabrContextUpdates.containsKey(sabrCtxUpdate.getType())) {
            Log.d(TAG, "Received a SABR Context Update with write_policy=KEEP_EXISTING" +
                    " matching an existing SABR Context Update. Ignoring update");
            return;
        }

        Log.w(TAG, "Received a SABR Context Update. YouTube is likely trying to force ads on the client. " +
                "This may cause issues with playback.");

        sabrContextUpdates.put(sabrCtxUpdate.getType(), sabrCtxUpdate);
        if (sabrCtxUpdate.hasSendByDefault()) {
            sabrContextsToSend.add(sabrCtxUpdate.getType());
        }
        Log.d(TAG, "Registered SabrContextUpdate %s", sabrCtxUpdate);
    }

    public void processSabrContextSendingPolicy(SabrContextSendingPolicy sabrCtxSendingPolicy) {
        for (int startType : sabrCtxSendingPolicy.getStartPolicyList()) {
            if (!sabrContextsToSend.contains(startType)) {
                Log.d(TAG, "Server requested to enable SABR Context Update for type %s", startType);
                sabrContextsToSend.add(startType);
            }
        }

        for (int stopType : sabrCtxSendingPolicy.getStopPolicyList()) {
            if (!sabrContextsToSend.contains(stopType)) {
                Log.d(TAG, "Server requested to disable SABR Context Update for type %s", stopType);
                sabrContextsToSend.remove(stopType);
            }
        }

        for (int discardType : sabrCtxSendingPolicy.getDiscardPolicyList()) {
            if (!sabrContextsToSend.contains(discardType)) {
                Log.d(TAG, "Server requested to discard SABR Context Update for type %s", discardType);
                sabrContextUpdates.remove(discardType);
            }
        }
    }

    /**
     * What the server told the stream to send with its requests from now on: the contexts, and its last policy's cookie. For another
     * stream of the same session and track (see SabrHeldStart).
     */
    public static final class SessionState {
        private final Map<Integer, SabrContextUpdate> contextUpdates;
        private final Set<Integer> contextsToSend;
        @Nullable
        private final NextRequestPolicy policy;

        private SessionState(Map<Integer, SabrContextUpdate> contextUpdates, Set<Integer> contextsToSend,
                             @Nullable NextRequestPolicy policy) {
            this.contextUpdates = new HashMap<>(contextUpdates);
            this.contextsToSend = new HashSet<>(contextsToSend);
            this.policy = policy;
        }
    }

    public SessionState getSessionState() {
        // Not its wait: it's of the answer it came in
        return new SessionState(sabrContextUpdates, sabrContextsToSend,
                nextRequestPolicy != null ? nextRequestPolicy.toBuilder().clearBackoffTimeMs().build() : null);
    }

    /**
     * Before the stream's first request
     */
    public void setSessionState(SessionState state) {
        sabrContextUpdates.putAll(state.contextUpdates);
        sabrContextsToSend.addAll(state.contextsToSend);
        nextRequestPolicy = state.policy;
    }

    public boolean isLive() {
        return liveMetadata != null || isLive;
    }

    public long getLiveHeadSequenceNumber() {
        LiveMetadata metadata = liveMetadata;
        return metadata != null && metadata.hasHeadSequenceNumber() ? metadata.getHeadSequenceNumber() : -1;
    }

    public long getLiveHeadTimeMs() {
        LiveMetadata metadata = liveMetadata;
        return metadata != null && metadata.hasHeadSequenceTimeMs() ? metadata.getHeadSequenceTimeMs() : -1;
    }

    public void setLive(boolean isLive) {
        this.isLive = isLive;
    }

    /**
     * Of the streams fetched again (see SabrManifest#refreshSession, #requestSessionRefresh): the requests from now on send it
     */
    public void setPoToken(@Nullable String poToken) {
        this.poToken = poToken;
    }

    public int getLiveSegmentTargetDurationToleranceMs() {
        return liveSegmentTargetDurationToleranceMs;
    }

    public int getLiveSegmentTargetDurationSec() {
        return liveSegmentTargetDurationSec;
    }

    public long getSegmentStartTimeMs(int iTag) {
        MediaHeader mediaHeader = initializedFormats.get(iTag);

        if (mediaHeader == null || mediaHeader.getStartMs() == -1) {
            return 0;
        }

        return mediaHeader.getStartMs() + mediaHeader.getDurationMs();
    }

    /**
     * False until a media segment is received for the format (or after {@link #reset(int)}).
     */
    public boolean hasSegmentStartTime(int iTag) {
        MediaHeader mediaHeader = initializedFormats.get(iTag);

        return mediaHeader != null && mediaHeader.getStartMs() != -1;
    }

    public long getSegmentDurationMs(int iTag) {
        MediaHeader mediaHeader = initializedFormats.get(iTag);

        if (mediaHeader == null) {
            return 0;
        }

        return mediaHeader.getDurationMs();
    }

    public int getBackoffTimeMs() {
        return nextRequestPolicy != null ? nextRequestPolicy.getBackoffTimeMs() : 0;
    }

    public SabrStreamError getUnthrownError() {
        return unthrownError;
    }

    //private List<FormatId> createSelectedFormatIds() {
    //    List<FormatId> result = new ArrayList<>();
    //
    //    for (SelectedFormat selectedFormat : selectedFormats.values()) {
    //        result.add(selectedFormat.formatId);
    //    }
    //
    //    return result;
    //}

    public StreamerContext createStreamerContext() {
        StreamerContext.Builder builder = StreamerContext.newBuilder()
                .setPlaybackCookie(
                        nextRequestPolicy != null ?
                                nextRequestPolicy.getPlaybackCookie().toByteString() : ByteString.EMPTY
                )
                .setClientInfo(clientInfo)
                .addAllSabrContexts(createSabrContexts())
                .addAllUnsentSabrContexts(createUnsentSabrContexts());

        if (poToken != null && !poToken.isEmpty()) {
            builder.setPoToken(ByteString.copyFrom(Base64.decode(poToken, Base64.URL_SAFE)));
        }

        return builder.build();
    }

    private List<SabrContext> createSabrContexts() {
        List<SabrContext> result = new ArrayList<>();

        for (SabrContextUpdate context : sabrContextUpdates.values()) {
            if (sabrContextsToSend.contains(context.getType())) {
                result.add(
                        SabrContext.newBuilder()
                            .setType(context.getType())
                            .setValue(context.getValue())
                            .build()
                );
            }
        }

        return result;
    }

    private List<Integer> createUnsentSabrContexts() {
        List<Integer> result = new ArrayList<>();

        for (Integer contextType : sabrContextsToSend) {
            if (!sabrContextUpdates.containsKey(contextType)) {
                result.add(contextType);
            }
        }

        return result;
    }

    private FormatSelector matchFormatSelector(FormatInitializationMetadata formatInitMetadata) {
        if (formatSelector == null) {
            return null;
        }

        if (formatSelector.match(formatInitMetadata.getFormatId(), formatInitMetadata.getMimeType())) {
            return formatSelector;
        }

        // Some SABR responses contain initialization data for the other enabled
        // track even when this chunk source requested only audio or only video.
        // Keep the server informed that the format was consumed, but do not pass
        // cross-track media to this source's extractor.
        return emptySelector;
    }

    public @NonNull FormatSelector getFormatSelector() {
        return formatSelector;
    }

    public void setFormatSelector(FormatSelector formatSelector) {
        this.formatSelector = formatSelector;
        initializeFormatSelector();
    }

    /**
     * The sequence number of the format's last segment, as its server said (FormatInitializationMetadata's end_segment_number), of the
     * format whose segment was read last for the itag, before one the format it was told of: -1 when not told. A video's segments are
     * numbered from 1, so it's their count too (fix6370, fix56 logs: 26 formats loaded to their end, the last sequence number each time
     * equal to it, none past it). A live stream's is its head's (see processLiveMetadata), not its end.
     */
    public long getEndSegmentNumber(int iTag) {
        MediaHeader mediaHeader = initializedFormats.get(iTag);
        SelectedFormat format = mediaHeader != null && mediaHeader.hasFormatId() ? selectedFormats.get(mediaHeader.getFormatId().toString())
                : getSelectedFormat(iTag);

        return format != null && format.totalSegments > 0 ? format.totalSegments : -1;
    }

    /**
     * Where the format's media ends, in the media's time, as its server said with its init segment (FormatInitializationMetadata's end
     * time and duration, the shorter): -1 when not told
     */
    public long getEndTimeMs(int iTag) {
        SelectedFormat format = getSelectedFormat(iTag);

        if (format == null || format.durationMs <= 0 || format.endTimeMs <= 0) {
            return format != null ? Math.max(-1, Math.max(format.durationMs, format.endTimeMs)) : -1;
        }

        return Math.min(format.durationMs, format.endTimeMs);
    }

    public @NonNull Map<Integer, MediaHeader> getInitializedFormats() {
        return initializedFormats;
    }

    /**
     * The newest media segment's header read for the format since the last reset, its media maybe still to come; null for none
     */
    @Nullable
    public MediaHeader getNewestHeader(int iTag) {
        return newestHeaders.get(iTag);
    }

    /**
     * The format's id as the server's metadata has it: a media header is of the format by it. Null before it came.
     */
    @Nullable
    public FormatId getFormatId(int iTag) {
        SelectedFormat format = getSelectedFormat(iTag);

        return format != null ? format.formatId : null;
    }

    /**
     * The sounds of a video in several languages (or with its voices boosted) have one itag, and the ones played before are kept: the one
     * selected now
     */
    @Nullable
    private SelectedFormat getSelectedFormat(int iTag) {
        FormatId selectedId = formatSelector != null ? formatSelector.getSelectedFormatId() : null;
        SelectedFormat result = null;
        int count = 0;

        for (SelectedFormat format : selectedFormats.values()) {
            if (format.formatId == null || format.formatId.getItag() != iTag) {
                continue;
            }

            if (selectedId != null && selectedId.getXtags().equals(format.formatId.getXtags())) {
                return format;
            }

            result = format;
            count++;
        }

        return count == 1 ? result : null;
    }

    /**
     * Of the response being read (or the last one read), the first media segment's header of the format that ended in it; null for none
     */
    @Nullable
    public MediaHeader getResponseFirstHeader(int iTag) {
        return responseFirstHeaders.get(iTag);
    }

    public void onResponseStart() {
        responseFirstHeaders.clear();
    }

    public void reset(int iTag) {
        newestHeaders.remove(iTag);
        responseFirstHeaders.remove(iTag);
        MediaHeader mediaHeader = initializedFormats.get(iTag);

        if (mediaHeader != null) {
            MediaHeader newHeader = mediaHeader.toBuilder()
                    .setStartMs(-1)
                    .setSequenceNumber(0)
                    .build();
            initializedFormats.put(iTag, newHeader);
        }
    }
}
