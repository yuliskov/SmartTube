package com.google.android.exoplayer2.source.sabr.parser;

import static org.junit.Assert.assertEquals;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.models.AudioSelector;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;

import java.io.ByteArrayOutputStream;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * Where a response's first segment began (see SabrStream#getFirstSegmentStartMs), for the app's "first chunk … from" (SabrSegmentTimes).
 * 0FGP15AC, PR28S9PF (32.80.7): a resume at 0:38 had its video "from 0:42.5" and a start from 0:00 "from 0:03.8", the last segment's
 * start of a response that brought several.
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrStreamSegmentStartTest {
    private static final int ITAG = 140;
    private static final byte[] MEDIA_DATA = {5, 6, 7, 8};

    @Test
    public void aResponseOfSeveralSegmentsBeganAtItsFirst() throws Exception {
        SabrStream sabrStream = newStream();

        read(sabrStream, response(new long[] {40_000, 42_500}, 1));

        assertEquals(40_000, sabrStream.getFirstSegmentStartMs(ITAG));
        assertEquals(42_500, sabrStream.getInitializedFormat(ITAG).getStartMs());
    }

    @Test
    public void eachResponseHasItsOwnFirstSegment() throws Exception {
        SabrStream sabrStream = newStream();

        read(sabrStream, response(new long[] {0, 2_500}, 1));
        read(sabrStream, response(new long[] {5_000, 7_500}, 3));

        assertEquals(5_000, sabrStream.getFirstSegmentStartMs(ITAG));
    }

    @Test
    public void aResponseWithoutMediaHasNoFirstSegment() throws Exception {
        SabrStream sabrStream = newStream();

        read(sabrStream, response(new long[] {0}, 1));
        read(sabrStream, response(new long[0], 2));

        assertEquals(-1, sabrStream.getFirstSegmentStartMs(ITAG));
    }

    @Test
    public void aResetForgetsTheFirstSegment() throws Exception {
        SabrStream sabrStream = newStream();

        read(sabrStream, response(new long[] {10_000}, 1));
        sabrStream.reset(ITAG);

        assertEquals(-1, sabrStream.getFirstSegmentStartMs(ITAG));
    }

    /**
     * As a start's init response tells it: its first segment is read by the index then (see DefaultSabrChunkSource's VodAhead). Known only
     * from the first segment's end on, it was asked of the one server instead: 5 to 7 s where its blocks were there after 2 (I_aHYfA0AIw,
     * 1r9wSp5HYdY, 2026-12-23).
     */
    @Test
    public void theLastSegmentsNumberIsKnownBeforeTheFirstOne() throws Exception {
        SabrStream sabrStream = newStream();
        assertEquals(-1, sabrStream.getEndSegmentNumber(ITAG));

        read(sabrStream, response(new long[0], 1));
        assertEquals(100, sabrStream.getEndSegmentNumber(ITAG));

        read(sabrStream, response(new long[] {0}, 1));
        assertEquals(100, sabrStream.getEndSegmentNumber(ITAG));
    }

    private static SabrStream newStream() {
        SabrStream sabrStream = new SabrStream(
                "https://rr1---sn-primary.googlevideo.com/videoplayback", "", ClientInfo.getDefaultInstance(),
                5, -1, -1, null, false, "test", C.TIME_UNSET);
        sabrStream.setFormatSelector(new AudioSelector("audio", false, FormatId.newBuilder().setItag(ITAG).build()));
        return sabrStream;
    }

    /**
     * The format's metadata, then a segment of 2.5 s for each start, numbered from the first sequence number
     */
    private static byte[] response(long[] startsMs, int firstSequence) throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId)
                .setMimeType("audio/mp4; codecs=\"mp4a.40.2\"")
                .setEndSegmentNumber(100)
                .build().toByteArray());

        for (int i = 0; i < startsMs.length; i++) {
            part(out, UMPPartId.MEDIA_HEADER, MediaHeader.newBuilder()
                    .setHeaderId(i)
                    .setItag(ITAG)
                    .setFormatId(formatId)
                    .setSequenceNumber(firstSequence + i)
                    .setStartMs(startsMs[i])
                    .setDurationMs(2_500)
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

    private static void read(SabrStream sabrStream, byte[] response) throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(response).build());
        byte[] buffer = new byte[16];

        while (input.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // the media isn't looked at
        }

        input.dispose();
    }
}
