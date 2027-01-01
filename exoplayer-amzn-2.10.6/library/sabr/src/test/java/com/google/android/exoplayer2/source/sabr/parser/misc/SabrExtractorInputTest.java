package com.google.android.exoplayer2.source.sabr.parser.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.PoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrProtocolError;
import com.google.android.exoplayer2.source.sabr.parser.models.VideoSelector;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart.PoTokenStatus;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.SabrError;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamProtectionStatus;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamProtectionStatus.Status;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrExtractorInputTest {
    private static final String PO_TOKEN = "dG9rZW4";

    /**
     * Attestation required with the poToken sent: the server rejected it, and won't send media past its grace period
     */
    @Test
    public void aRejectedPoTokenFailsTheLoad() throws Exception {
        assertEquals(PoTokenStatus.INVALID, readFailure(PO_TOKEN, Status.ATTESTATION_REQUIRED).status);
    }

    /**
     * Attestation required with none sent: the client needs one
     */
    @Test
    public void aMissingPoTokenFailsTheLoad() throws Exception {
        assertEquals(PoTokenStatus.MISSING, readFailure(null, Status.ATTESTATION_REQUIRED).status);
    }

    /**
     * A response each, pending and OK go on: the media still comes
     */
    @Test
    public void otherStatusesDontFailTheLoad() throws Exception {
        assertEquals(C.RESULT_END_OF_INPUT, read(PO_TOKEN, Status.ATTESTATION_PENDING));
        assertEquals(C.RESULT_END_OF_INPUT, read(null, Status.ATTESTATION_PENDING));
        assertEquals(C.RESULT_END_OF_INPUT, read(PO_TOKEN, Status.OK));
        assertEquals(C.RESULT_END_OF_INPUT, read(null, Status.OK));
    }

    /**
     * Past its grace period with the poToken's attestation pending, the server answers each request at once with no media: the
     * player stalled at 0:59, and the same client's reload froze there (51AQC7FS, BQ0MY38T). The load fails as the media
     * stops coming, a poToken sent or not.
     */
    @Test
    public void pendingResponsesWithoutMediaFailTheLoad() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));

        assertEquals(PoTokenStatus.PENDING, readFailure(input, statusResponse(Status.ATTESTATION_PENDING)).status);

        SabrExtractorInput withoutPoToken = new SabrExtractorInput(newStream(null));
        readResponse(withoutPoToken, statusResponse(Status.ATTESTATION_PENDING));
        readResponse(withoutPoToken, statusResponse(Status.ATTESTATION_PENDING));

        assertEquals(PoTokenStatus.PENDING_MISSING,
                readFailure(withoutPoToken, statusResponse(Status.ATTESTATION_PENDING)).status);
    }

    /**
     * Media in between: the responses without any were for another reason (e.g. a redirect), and the count starts over
     */
    @Test
    public void mediaBetweenPendingResponsesKeepsTheLoadGoing() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));

        assertArrayEquals(INIT_AND_MEDIA_DATA, readResponse(input, mediaResponse(Status.ATTESTATION_PENDING)));

        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
    }

    /**
     * A seek cancels a chunk partway through a segment, leaving the input undisposed (see ContainerMediaChunk#load), and the next
     * chunk's response is read with it: from its own start, not through the cancelled response's segment. In the app the old segment
     * read the new response through the chunk source's one data source, swallowing its first bytes, and its next part was read out of
     * step: "Unknown part encountered" 95-786 ms after a seek in 15 of 16 cases (V9H5DRS0, AYTTSQJK, FVNAAYZD, RF6HBNNH, F8DMFX2M…).
     */
    @Test
    public void aResponseAfterACancelledOneIsReadFromItsStart() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));
        input.init(new FakeExtractorInput.Builder().setData(mediaResponse(Status.OK)).build());
        input.read(new byte[2], 0, 2); // into the init segment, then cancelled

        assertArrayEquals(INIT_AND_MEDIA_DATA, readResponse(input, mediaResponse(Status.OK)));
    }

    /**
     * An init segment isn't the media: the server sends it past the grace period too (51AQC7FS: both tracks' to the reload at 0:59)
     */
    @Test
    public void anInitSegmentIsntTheMedia() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));

        assertEquals(PoTokenStatus.PENDING, readFailure(input, initSegmentResponse(Status.ATTESTATION_PENDING)).status);
    }

    /**
     * Attested, the server sends the media: a response without any is for another reason
     */
    @Test
    public void okResponsesWithoutMediaDontFailTheLoad() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));

        for (int i = 0; i < 5; i++) {
            readResponse(input, statusResponse(Status.OK));
        }
    }

    /**
     * A live stream's response has none while the segment asked for doesn't exist yet (see DefaultSabrChunkSource)
     */
    @Test
    public void aLiveStreamsPendingResponsesWithoutMediaDontFailTheLoad() throws Exception {
        SabrStream sabrStream = newStream(PO_TOKEN);
        sabrStream.setLive(true);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);

        for (int i = 0; i < 5; i++) {
            readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        }
    }

    /**
     * The init chunk's response isn't a media one: it's cut at its init segment (see theInitChunkReadsUpToItsInitSegment)
     */
    @Test
    public void initResponsesDontCount() throws Exception {
        SabrStream sabrStream = newStream(PO_TOKEN);
        sabrStream.setInitRequest(true);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);

        for (int i = 0; i < 5; i++) {
            readResponse(input, statusResponse(Status.ATTESTATION_PENDING));
        }
    }

    /**
     * Read again past its end (the extractor may), a response is still one
     */
    @Test
    public void aResponseReadPastItsEndIsOne() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream(PO_TOKEN));
        input.init(new FakeExtractorInput.Builder().setData(statusResponse(Status.ATTESTATION_PENDING)).build());

        for (int i = 0; i < 5; i++) {
            assertEquals(C.RESULT_END_OF_INPUT, input.read(new byte[1], 0, 1));
        }

        input.dispose();
        readResponse(input, statusResponse(Status.ATTESTATION_PENDING));

        assertEquals(PoTokenStatus.PENDING, readFailure(input, statusResponse(Status.ATTESTATION_PENDING)).status);
    }

    /**
     * The server refused the request (e.g. its ustreamer config no longer applies): the load fails with what it said
     */
    @Test
    public void aSabrErrorFailsTheLoad() throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(newStream());
        input.init(new FakeExtractorInput.Builder().setData(sabrErrorResponse()).build());

        try {
            input.read(new byte[1], 0, 1);
            fail("No SabrProtocolError");
        } catch (SabrProtocolError e) {
            assertEquals("sabr.malformed_config", e.type);
            assertEquals(2, e.action);
            assertEquals(400, e.statusCode);
        }
    }

    /**
     * A response that has only a SabrError, as the server sends it
     */
    public static byte[] sabrErrorResponse() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.SABR_ERROR, SabrError.newBuilder()
                .setType("sabr.malformed_config")
                .setAction(2)
                .setError(com.google.android.exoplayer2.source.sabr.protos.videostreaming.Error.newBuilder().setStatusCode(400))
                .build().toByteArray());
        return out.toByteArray();
    }

    /**
     * The init chunk's request is answered with the init segment, then a media segment: only the init segment is read, the media
     * segment is left to the media chunk that asks for it
     */
    @Test
    public void theInitChunkReadsUpToItsInitSegment() throws Exception {
        SabrStream sabrStream = newStream();
        sabrStream.setInitRequest(true);
        FakeExtractorInput response = new FakeExtractorInput.Builder().setData(initResponse()).build();

        assertArrayEquals(INIT_DATA, readAll(sabrStream, response));
        // The media segment wasn't downloaded
        assertTrue(response.getPosition() < response.getLength());
    }

    /**
     * A media chunk's response is read whole, an init segment in it too
     */
    @Test
    public void aMediaChunkReadsTheWholeResponse() throws Exception {
        SabrStream sabrStream = newStream();
        sabrStream.setInitRequest(false);
        FakeExtractorInput response = new FakeExtractorInput.Builder().setData(initResponse()).build();
        byte[] expected = Arrays.copyOf(INIT_DATA, INIT_DATA.length + MEDIA_DATA.length);
        System.arraycopy(MEDIA_DATA, 0, expected, INIT_DATA.length, MEDIA_DATA.length);

        assertArrayEquals(expected, readAll(sabrStream, response));
        assertEquals(response.getLength(), response.getPosition());
    }

    /**
     * The next segment comes from another response, asked for at the same time (see DefaultSabrChunkSource.VodAhead): this one ends with
     * the segment before, received whole. The next response is read to its end again.
     */
    @Test
    public void aResponseIsReadUpToTheSegmentItEndsAfter() throws Exception {
        SabrStream sabrStream = newStream();
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(formatResponse(true));
        byte[] next = {11, 12};
        segment(out, MediaHeader.newBuilder().setHeaderId(2).setFormatId(formatId).setItag(ITAG).setSequenceNumber(2).setStartMs(5_000)
                .setDurationMs(5_000).setContentLength(next.length).build(), 2, next);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        FakeExtractorInput response = new FakeExtractorInput.Builder().setData(out.toByteArray()).build();
        input.init(response);
        byte[] buffer = new byte[16];
        assertEquals(INIT_DATA.length, input.read(buffer, 0, INIT_DATA.length));

        sabrStream.endResponseAfter(1);

        assertEquals(MEDIA_DATA.length, input.read(buffer, 0, buffer.length));
        assertEquals(C.RESULT_END_OF_INPUT, input.read(buffer, 0, buffer.length));
        assertEquals(C.RESULT_END_OF_INPUT, input.read(buffer, 0, buffer.length));
        assertTrue(response.getPosition() < response.getLength());
        input.dispose();

        byte[] expected = Arrays.copyOf(INIT_AND_MEDIA_DATA, INIT_AND_MEDIA_DATA.length + next.length);
        System.arraycopy(next, 0, expected, INIT_AND_MEDIA_DATA.length, next.length);
        assertArrayEquals(expected, readResponse(input, out.toByteArray()));
    }

    private static final int ITAG = 315;
    private static final byte[] INIT_DATA = {1, 2, 3, 4};
    private static final byte[] MEDIA_DATA = {5, 6, 7, 8, 9, 10};
    private static final byte[] INIT_AND_MEDIA_DATA = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10};

    private static SabrStream newStream() {
        return newStream(null);
    }

    private static SabrStream newStream(String poToken) {
        SabrStream sabrStream = new SabrStream(
                "https://rr1---sn-primary.googlevideo.com/videoplayback", "", ClientInfo.getDefaultInstance(),
                -1, -1, -1, poToken, false, "test", 60_000);
        sabrStream.setFormatSelector(new VideoSelector("video", false, FormatId.newBuilder().setItag(ITAG).build()));
        return sabrStream;
    }

    /**
     * As the server sends it: the format's metadata, its init segment (header 0), then its first media segment (header 1)
     */
    private static byte[] initResponse() throws Exception {
        return formatResponse(true);
    }

    /**
     * The format's metadata and its init segment (header 0), then with the media, its first media segment (header 1)
     */
    private static byte[] formatResponse(boolean withMedia) throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId)
                .setMimeType("video/webm; codecs=\"vp09.00.51.08\"")
                .setEndSegmentNumber(10)
                .setDurationUnits(50_000)
                .setDurationTimescale(1_000)
                .build().toByteArray());
        segment(out, MediaHeader.newBuilder().setHeaderId(0).setFormatId(formatId).setIsInitSeg(true)
                .setContentLength(INIT_DATA.length).build(), 0, INIT_DATA);

        if (withMedia) {
            segment(out, MediaHeader.newBuilder().setHeaderId(1).setFormatId(formatId).setSequenceNumber(1).setStartMs(0)
                    .setDurationMs(5_000).setContentLength(MEDIA_DATA.length).build(), 1, MEDIA_DATA);
        }

        return out.toByteArray();
    }

    /**
     * A response that has only the StreamProtectionStatus, as the server answers past the grace period
     */
    private static byte[] statusResponse(Status status) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.STREAM_PROTECTION_STATUS, StreamProtectionStatus.newBuilder().setStatus(status).build().toByteArray());
        return out.toByteArray();
    }

    /**
     * The StreamProtectionStatus, the format's metadata, its init segment and its first media segment
     */
    private static byte[] mediaResponse(Status status) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(statusResponse(status));
        out.write(formatResponse(true));
        return out.toByteArray();
    }

    /**
     * The StreamProtectionStatus, the format's metadata and its init segment: no media
     */
    private static byte[] initSegmentResponse(Status status) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(statusResponse(status));
        out.write(formatResponse(false));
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

    private static byte[] readAll(SabrStream sabrStream, FakeExtractorInput response) throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(response);
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[16];
        int read;

        while ((read = input.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
            result.write(buffer, 0, read);
        }

        return result.toByteArray();
    }

    /**
     * As the adapters read a media chunk's response (see SabrMatroskaAdapter): to its end, then the input disposed
     */
    private static byte[] readResponse(SabrExtractorInput input, byte[] response) throws Exception {
        input.init(new FakeExtractorInput.Builder().setData(response).build());
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[16];
        int read;

        try {
            while ((read = input.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
                result.write(buffer, 0, read);
            }
        } finally {
            input.dispose();
        }

        return result.toByteArray();
    }

    private static PoTokenError readFailure(SabrExtractorInput input, byte[] response) throws Exception {
        try {
            readResponse(input, response);
        } catch (PoTokenError e) {
            return e;
        }

        fail("No PoTokenError");
        return null;
    }

    private static PoTokenError readFailure(String poToken, Status status) throws Exception {
        try {
            read(poToken, status);
        } catch (PoTokenError e) {
            return e;
        }

        fail("No PoTokenError for " + status);
        return null;
    }

    /**
     * A response that has only the StreamProtectionStatus
     */
    private static int read(String poToken, Status status) throws Exception {
        SabrStream sabrStream = new SabrStream(
                "https://rr1---sn-primary.googlevideo.com/videoplayback", "", ClientInfo.getDefaultInstance(),
                -1, -1, -1, poToken, false, "test", 60_000);
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        byte[] payload = StreamProtectionStatus.newBuilder().setStatus(status).build().toByteArray();
        // Both are below 128: a one-byte varint each
        byte[] response = new byte[2 + payload.length];
        response[0] = (byte) UMPPartId.STREAM_PROTECTION_STATUS;
        response[1] = (byte) payload.length;
        System.arraycopy(payload, 0, response, 2, payload.length);

        input.init(new FakeExtractorInput.Builder().setData(response).build());

        return input.read(new byte[1], 0, 1);
    }
}
