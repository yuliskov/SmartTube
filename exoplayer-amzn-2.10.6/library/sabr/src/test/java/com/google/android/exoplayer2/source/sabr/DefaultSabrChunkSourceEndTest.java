package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.source.TrackGroup;
import com.google.android.exoplayer2.source.chunk.ChunkHolder;
import com.google.android.exoplayer2.source.chunk.ContainerMediaChunk;
import com.google.android.exoplayer2.source.chunk.MediaChunk;
import com.google.android.exoplayer2.source.sabr.manifest.AdaptationSet;
import com.google.android.exoplayer2.source.sabr.manifest.Period;
import com.google.android.exoplayer2.source.sabr.manifest.Representation;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.manifest.SegmentBase.SingleSegmentBase;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;
import com.google.android.exoplayer2.trackselection.FixedTrackSelection;
import com.google.android.exoplayer2.upstream.ByteArrayDataSource;
import com.google.android.exoplayer2.upstream.LoaderErrorThrower;
import com.google.android.exoplayer2.util.MimeTypes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A video's track that ends short of its duration (see DefaultSabrChunkSource#maybeEndTrack). KWBGDHPX: 32 stalls on a video's last
 * frame, each with one video request answered with no media and the last video segment ending 0.7-3.7 s before the position; the
 * player was never told the track's end.
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class DefaultSabrChunkSourceEndTest {
    private static final String SABR_URL = "https://rr1---sn-primary.googlevideo.com/videoplayback?mn=sn-primary%2Csn-secondary";
    private static final int ITAG = 137;
    private static final long DURATION_MS = 60_000;
    private static final long SEGMENT_MS = 2_000;
    private static final byte[] MEDIA_DATA = {5, 6, 7, 8};
    private final SabrManifest mManifest = manifest();
    private final DefaultSabrChunkSource mSource = source(mManifest);
    private final SabrStream mStream = mManifest.getSabrStream(C.TRACK_TYPE_VIDEO);
    private final List<MediaChunk> mQueue = new ArrayList<>();
    private final ChunkHolder mOut = new ChunkHolder();

    @After
    public void tearDown() {
        DefaultSabrChunkSource.setTrackEndListener(null);
    }

    /**
     * The last segment (2 s long) ends 3 s before the duration, and the chunk asked after it is guessed to end 1 s before it, past
     * the 0.7 s the end is told within: its answer has no media, and the same was asked again and again. One such answer is asked
     * again (the server's may be a one-off); the same answer to that is the track's end, not another request.
     */
    @Test
    public void aTrackAnsweredTwiceWithNoMediaNearThePeriodsEndIsEnded() throws Exception {
        loadSegment(55_000);

        next(57_000_000);
        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
        // As its request guessed: the segment before's length after its end
        assertEquals(59_000_000, ((MediaChunk) mOut.chunk).endTimeUs);

        answerWithNoMedia();
        next(59_000_000);
        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);

        answerWithNoMedia();
        next(59_000_000);

        assertTrue(mOut.endOfStream);
        assertNull(mOut.chunk);
    }

    /**
     * In mid-video, answers with no media are asked again, however many: the server may send the media with the next one (KWBGDHPX
     * #78-#82)
     */
    @Test
    public void aTrackAnsweredWithNoMediaFarFromTheEndIsAskedAgain() throws Exception {
        loadSegment(20_000);

        next(22_000_000);
        answerWithNoMedia();
        next(24_000_000);
        answerWithNoMedia();
        next(24_000_000);

        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
    }

    /**
     * The server sent the stream elsewhere with the second answer (a redirect, or the stream left a host that didn't answer): the
     * segment is asked for there
     */
    @Test
    public void anAnswerThatMovedTheStreamIsNotTheEnd() throws Exception {
        loadSegment(55_000);
        next(57_000_000);
        answerWithNoMedia();

        next(59_000_000);
        read(response(new long[0], 12));
        mStream.setServerAbrStreamingUrl("https://rr2---sn-secondary.googlevideo.com/videoplayback?mn=sn-primary%2Csn-secondary");
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        next(59_000_000);

        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
    }

    /**
     * The second one's connection broke before any media came: the response ended early, it wasn't answered with none, and the one
     * after it is the first again
     */
    @Test
    public void aResponseEndedEarlyIsNotTheEnd() throws Exception {
        loadSegment(55_000);
        next(57_000_000);
        answerWithNoMedia();

        next(59_000_000);
        read(response(new long[0], 12));
        mStream.setResponseError(new IOException("unexpected end of stream"));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        next(59_000_000);
        assertFalse(mOut.endOfStream);

        answerWithNoMedia();
        next(59_000_000);

        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
    }

    /**
     * Sent back from the end, the track loads from there: where it ended isn't known from another time
     */
    @Test
    public void aSeekForgetsTheEnd() throws Exception {
        loadSegment(55_000);
        next(57_000_000);
        answerWithNoMedia();
        next(59_000_000);
        answerWithNoMedia();

        mQueue.clear();
        next(10_000_000);

        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
    }

    /**
     * The app is told why each end was told, where the track's last segment ends, and when the track loads again after it
     */
    @Test
    public void theListenerIsToldTheEndAndWhy() throws Exception {
        List<String> told = new ArrayList<>();
        DefaultSabrChunkSource.setTrackEndListener((trackType, reason, endMs, durationMs) ->
                told.add(trackType + " " + reason + " " + endMs + " " + durationMs));
        loadSegment(55_000);
        next(57_000_000);
        answerWithNoMedia();
        next(59_000_000);
        assertTrue(told.isEmpty());

        answerWithNoMedia();
        next(59_000_000);
        assertEquals(Collections.singletonList("2 no_media 57000 60000"), told);

        // Sent back: it loads again
        mQueue.clear();
        next(54_000_000);
        assertEquals("2 null -1 -1", told.get(1));

        // Its segment to 59.5 s: the end is within the tolerance of the duration
        read(response(new long[] {57_500}, 13));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        next(59_500_000);

        assertTrue(mOut.endOfStream);
        assertEquals("2 duration 59500 60000", told.get(2));
        assertEquals(3, told.size());
    }

    /**
     * The server numbers the format's segments and says the last one's number: once it came, the track ends there, with no request
     * answered with no media
     */
    @Test
    public void aTrackEndsWithTheSegmentItsServerNumberedLast() throws Exception {
        List<String> told = new ArrayList<>();
        DefaultSabrChunkSource.setTrackEndListener((trackType, reason, endMs, durationMs) ->
                told.add(trackType + " " + reason + " " + endMs + " " + durationMs));
        next(55_000_000);
        read(response(new long[] {55_000}, 28, 28));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);

        next(57_000_000);

        assertTrue(mOut.endOfStream);
        assertNull(mOut.chunk);
        assertEquals(Collections.singletonList("2 last_segment 57000 60000"), told);
    }

    /**
     * Sent right into the last segment (a seek): it ends there too. Ended by answers with no media, it wasn't: none had come since the
     * seek.
     */
    @Test
    public void aTrackSentIntoItsLastSegmentEndsWithIt() throws Exception {
        // The format's metadata comes once a stream, with its first response
        next(20_000_000);
        read(response(new long[] {20_000}, 11, 28));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        mQueue.clear();

        next(56_000_000);
        read(response(new long[] {55_000}, 28, 28));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        next(57_000_000);

        assertTrue(mOut.endOfStream);
    }

    /**
     * Its last segment's number not reached yet, or the response ended early: not the end
     */
    @Test
    public void aSegmentBeforeTheLastIsntTheEnd() throws Exception {
        next(53_000_000);
        read(response(new long[] {53_000}, 27, 28));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        next(55_000_000);
        assertFalse(mOut.endOfStream);

        read(response(new long[] {55_000}, 28, 28));
        mStream.setResponseError(new IOException("unexpected end of stream"));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
        // Short of the duration by more than the tolerance (see NEAR_END_TOLERANCE_US)
        next(57_000_000);

        assertFalse(mOut.endOfStream);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
    }

    /**
     * A chunk asked from the time (the queue empty), answered with the segment that starts there
     */
    private void loadSegment(long segmentStartMs) throws Exception {
        next(segmentStartMs * 1_000);
        assertTrue(mOut.chunk instanceof ContainerMediaChunk);
        read(response(new long[] {segmentStartMs}, 11));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
    }

    private void answerWithNoMedia() throws Exception {
        read(response(new long[0], 12));
        mSource.onChunkLoadCompleted(mOut.chunk);
        mQueue.add((MediaChunk) mOut.chunk);
    }

    private void next(long loadPositionUs) {
        mOut.clear();
        mSource.getNextChunk(loadPositionUs, loadPositionUs, new ArrayList<>(mQueue), mOut);
    }

    private void read(byte[] response) throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(mStream);
        input.init(new FakeExtractorInput.Builder().setData(response).build());
        byte[] buffer = new byte[16];

        while (input.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // the media isn't looked at
        }
    }

    /**
     * The format's metadata, then a segment of SEGMENT_MS for each start, numbered from the first sequence number
     */
    private static byte[] response(long[] startsMs, int firstSequence) throws Exception {
        return response(startsMs, firstSequence, 100);
    }

    /**
     * @param endSegmentNumber the last segment's number, as the server says it in the format's metadata
     */
    private static byte[] response(long[] startsMs, int firstSequence, int endSegmentNumber) throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId)
                .setMimeType("video/mp4; codecs=\"avc1.640028\"")
                .setEndSegmentNumber(endSegmentNumber)
                .build().toByteArray());

        for (int i = 0; i < startsMs.length; i++) {
            part(out, UMPPartId.MEDIA_HEADER, MediaHeader.newBuilder()
                    .setHeaderId(i)
                    .setItag(ITAG)
                    .setFormatId(formatId)
                    .setSequenceNumber(firstSequence + i)
                    .setStartMs(startsMs[i])
                    .setDurationMs(SEGMENT_MS)
                    .build().toByteArray());
            byte[] media = new byte[1 + MEDIA_DATA.length];
            media[0] = (byte) i;
            System.arraycopy(MEDIA_DATA, 0, media, 1, MEDIA_DATA.length);
            part(out, UMPPartId.MEDIA, media);
            part(out, UMPPartId.MEDIA_END, new byte[] {(byte) i});
        }

        return out.toByteArray();
    }

    /**
     * Ids and sizes below 128: a one-byte varint each
     */
    private static void part(ByteArrayOutputStream out, int partId, byte[] payload) throws Exception {
        out.write(partId);
        out.write(payload.length);
        out.write(payload);
    }

    private static SabrManifest manifest() {
        Format video = Format.createVideoContainerFormat(
                String.valueOf(ITAG), null, MimeTypes.VIDEO_MP4, MimeTypes.VIDEO_H264, null, null,
                1_000_000, 1920, 1080, 30, null, 0, 0);
        Representation representation = Representation.newInstance(video, SABR_URL, new SingleSegmentBase());
        AdaptationSet adaptationSet = new AdaptationSet(0, C.TRACK_TYPE_VIDEO, Collections.singletonList(representation));
        Period period = new Period("test", 0, Arrays.asList(adaptationSet));

        return new SabrManifest(
                C.TIME_UNSET, DURATION_MS, 1_500, false,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                Collections.singletonList(period), SABR_URL, "", null, "test",
                ClientInfo.getDefaultInstance(), (String) null);
    }

    private static DefaultSabrChunkSource source(SabrManifest manifest) {
        AdaptationSet adaptationSet = manifest.getPeriod(0).adaptationSets.get(0);
        Format format = adaptationSet.representations.get(0).format;

        return new DefaultSabrChunkSource(
                new LoaderErrorThrower.Dummy(), manifest, 0, new int[] {0},
                new FixedTrackSelection(new TrackGroup(format), 0), adaptationSet.type,
                new ByteArrayDataSource(new byte[] {0}), 0, 1, false, Collections.emptyList(), null);
    }
}
