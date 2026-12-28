package com.google.android.exoplayer2.source.sabr.parser.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.models.AudioSelector;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.NextRequestPolicy;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.TimeRange;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;

import java.io.ByteArrayOutputStream;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A live stream's init request answered with no init segment to cut at (see SabrExtractorInput#fetchData): its response carried 256 KB
 * to 15 MB of media, read to its end and thrown away, as an init chunk keeps no samples (4A6ZHHRE iWrLeJy02tk, 6BX0H5B1 vmODopn6HyE).
 * Once the extractor read a sample, the formats came, which is all the init chunk is for: the rest isn't read (see
 * SabrExtractorInput#endInitResponseAtSample, called by the adapters after a read).
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrExtractorInputLiveInitTest {
    private static final int ITAG = 140;
    private static final int SEQUENCE = 3_621;
    private static final long START_MS = 18_089_994;
    private static final byte[] MEDIA_DATA = {5, 6, 7, 8, 9, 10};
    private static final byte[] NEXT_MEDIA_DATA = {11, 12, 13, 14, 15, 16};

    @Test
    public void aLiveInitResponseEndsAtItsFirstSample() throws Exception {
        SabrStream sabrStream = newStream(true);
        sabrStream.setInitRequest(true);
        FakeExtractorInput response = new FakeExtractorInput.Builder().setData(liveResponse(true)).build();
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(response);

        assertEquals(2, input.read(new byte[2], 0, 2)); // a sample of the first segment

        assertTrue(input.endInitResponseAtSample());
        assertEquals(C.RESULT_END_OF_INPUT, input.read(new byte[16], 0, 16));
        // The rest of the first segment and the second one weren't downloaded
        assertTrue(response.getPosition() < response.getLength());
        // Once
        assertFalse(input.endInitResponseAtSample());
    }

    /**
     * Its NextRequestPolicy not come yet: the next request needs its cookie, and its wait is honoured. Read on to it.
     */
    @Test
    public void aLiveInitResponseBeforeItsPolicyIsReadOn() throws Exception {
        SabrStream sabrStream = newStream(true);
        sabrStream.setInitRequest(true);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(liveResponse(false)).build());

        assertEquals(2, input.read(new byte[2], 0, 2));

        assertFalse(input.endInitResponseAtSample());
    }

    /**
     * A media chunk's response is its samples
     */
    @Test
    public void aLiveMediaResponseIsReadOn() throws Exception {
        SabrStream sabrStream = newStream(true);
        sabrStream.setInitRequest(false);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(liveResponse(true)).build());

        assertEquals(2, input.read(new byte[2], 0, 2));

        assertFalse(input.endInitResponseAtSample());
    }

    /**
     * A video's init response is cut at its init segment (see SabrExtractorInputTest#theInitChunkReadsUpToItsInitSegment)
     */
    @Test
    public void aVideosInitResponseIsReadOn() throws Exception {
        SabrStream sabrStream = newStream(false);
        sabrStream.setInitRequest(true);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(videoResponse()).build());

        assertEquals(2, input.read(new byte[2], 0, 2));

        assertFalse(input.endInitResponseAtSample());
    }

    /**
     * A live stream's as SabrStreamLiveTest makes it (2 s segments, no duration), a video's as SabrExtractorInputTest does
     */
    private static SabrStream newStream(boolean isLive) {
        SabrStream sabrStream = new SabrStream(
                "https://rr1---sn-primary.googlevideo.com/videoplayback", "", ClientInfo.getDefaultInstance(),
                isLive ? 2 : -1, -1, -1, null, false, "test", isLive ? C.TIME_UNSET : 60_000);
        sabrStream.setFormatSelector(new AudioSelector("audio", false, FormatId.newBuilder().setItag(ITAG).build()));
        sabrStream.setLive(isLive);
        return sabrStream;
    }

    /**
     * As the server answers a live stream's init request: its policy (unless not yet), the format's metadata, then media segments
     * whose headers have a start but no duration (see SabrStreamLiveTest), no init segment
     */
    private static byte[] liveResponse(boolean withPolicy) throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        if (withPolicy) {
            part(out, UMPPartId.NEXT_REQUEST_POLICY, NextRequestPolicy.newBuilder()
                    .setTargetAudioReadaheadMs(15_000)
                    .build().toByteArray());
        }

        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId)
                .setMimeType("audio/mp4; codecs=\"mp4a.40.2\"")
                .build().toByteArray());
        segment(out, MediaHeader.newBuilder()
                .setHeaderId(0)
                .setItag(ITAG)
                .setFormatId(formatId)
                .setSequenceNumber(SEQUENCE)
                .setStartMs(START_MS)
                .setTimeRange(TimeRange.newBuilder().setStartTicks(START_MS * 44_100 / 1_000).setTimescale(44_100).build())
                .build(), 0, MEDIA_DATA);
        segment(out, MediaHeader.newBuilder()
                .setHeaderId(1)
                .setItag(ITAG)
                .setFormatId(formatId)
                .setSequenceNumber(SEQUENCE + 1)
                .setStartMs(START_MS + 2_000)
                .setTimeRange(TimeRange.newBuilder().setStartTicks((START_MS + 2_000) * 44_100 / 1_000).setTimescale(44_100).build())
                .build(), 1, NEXT_MEDIA_DATA);
        return out.toByteArray();
    }

    /**
     * A video's, with its policy and media segments of a duration (see SabrExtractorInputTest#formatResponse), no init segment
     */
    private static byte[] videoResponse() throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.NEXT_REQUEST_POLICY, NextRequestPolicy.newBuilder()
                .setTargetAudioReadaheadMs(15_000)
                .build().toByteArray());
        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId)
                .setMimeType("audio/mp4; codecs=\"mp4a.40.2\"")
                .setEndSegmentNumber(10)
                .setDurationUnits(50_000)
                .setDurationTimescale(1_000)
                .build().toByteArray());
        segment(out, MediaHeader.newBuilder().setHeaderId(0).setFormatId(formatId).setSequenceNumber(1).setStartMs(0)
                .setDurationMs(5_000).setContentLength(MEDIA_DATA.length).build(), 0, MEDIA_DATA);
        segment(out, MediaHeader.newBuilder().setHeaderId(1).setFormatId(formatId).setSequenceNumber(2).setStartMs(5_000)
                .setDurationMs(5_000).setContentLength(NEXT_MEDIA_DATA.length).build(), 1, NEXT_MEDIA_DATA);
        return out.toByteArray();
    }

    private static void segment(ByteArrayOutputStream out, MediaHeader header, int headerId, byte[] data) throws Exception {
        part(out, UMPPartId.MEDIA_HEADER, header.toByteArray());
        byte[] media = new byte[1 + data.length];
        media[0] = (byte) headerId;
        System.arraycopy(data, 0, media, 1, data.length);
        part(out, UMPPartId.MEDIA, media);
        part(out, UMPPartId.MEDIA_END, new byte[] {(byte) headerId});
    }

    /**
     * Ids and sizes below 128: a one-byte varint each
     */
    private static void part(ByteArrayOutputStream out, int partId, byte[] payload) throws Exception {
        out.write(partId);
        out.write(payload.length);
        out.write(payload);
    }
}
