package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.extractor.DefaultExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.models.VideoSelector;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.TransferListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A segment read by its direct URL from two servers is read as a SABR answer with it is
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrDirectSegmentTest {
    private static final int OFFSET = 1_000;
    private static final int SIZE = 5_000_000;
    private static final FormatId FORMAT = FormatId.newBuilder().setItag(315).setLastModified(7).build();
    private final byte[] file = new byte[OFFSET + SIZE + 1_000];
    private final List<String> requests = new ArrayList<>();
    /**
     * Where the pieces end, the first server's and the second's in turn
     */
    private long[] ends = {OFFSET + 100, OFFSET + 10_000, OFFSET + 3_000_000, OFFSET + SIZE};
    /**
     * The byte the first request of it breaks off at
     */
    private long broken = -1;
    private int missingCount;
    /**
     * The servers whose bytes come at 5 Mbit/s
     */
    private String crawling = "";

    @Test
    public void itsBytesAreTheFilesWhateverThePieces() throws Exception {
        SabrStream stream = stream();

        byte[] media = read(stream, segment());

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertEquals(Arrays.asList("a&range=1000-1099", "b&range=1100-10999", "a&range=11000-3000999", "b&range=3001000-5000999"), requests);
        // As after a SABR answer: the next request goes on from it
        assertEquals(41, stream.getInitializedFormat(315).getSequenceNumber());
        assertEquals(204_000 + 5_100, stream.getSegmentStartTimeMs(315));
    }

    @Test
    public void aPieceThatBreaksOffGoesOnWhereItDid() throws Exception {
        broken = OFFSET + 1_500_000;

        byte[] media = read(stream(), segment());

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertTrue(requests.toString(), requests.contains("a&range=1501000-3000999"));
    }

    @Test
    public void aPieceThatDoesntComeFailsTheLoad() throws Exception {
        ends = new long[] {OFFSET + 100};
        SabrDirectSegment segment = segment();
        segment.open(new DataSpec(Uri.parse("https://s/sabr")));
        byte[] buffer = new byte[1_000];

        try {
            while (segment.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
                // read on
            }
            fail();
        } catch (IOException e) {
            assertEquals("Segment 41 of 315: a piece didn't come (a.googlevideo.com)", e.getMessage());
            assertEquals(1, missingCount); // it was waited for long enough
        }
    }

    /**
     * 45gFHzhFH3k, 2026-12-24: a segment whose blocks were on both servers took over 7 s from one of them
     */
    @Test
    public void aPieceThatCrawlsIsReadOnFromTheOtherServer() throws Exception {
        crawling = "a";
        TwoServers servers = new TwoServers(true);

        byte[] media = read(stream(), segment(servers));

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertEquals(2, requests.size());
        assertEquals("a&range=1000-5000999", requests.get(0));
        assertTrue(requests.toString(), requests.get(1).startsWith("b&range=") && requests.get(1).endsWith("-5000999"));
        assertEquals(1, servers.broken);
    }

    /**
     * A slow connection: the other server's comes no faster
     */
    @Test
    public void aSegmentIsntAskedForOnAndOnWhileBothServersCrawl() throws Exception {
        crawling = "ab";
        TwoServers servers = new TwoServers(true);

        byte[] media = read(stream(), segment(servers));

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertEquals(3, requests.size());
    }

    @Test
    public void aPieceThatCrawlsIsReadOnWhenNoOtherServerHasIt() throws Exception {
        crawling = "a";

        byte[] media = read(stream(), segment(new TwoServers(false)));

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertEquals(1, requests.size());
    }

    /**
     * 0ptB7yhfDSU, 2026-12-24: the first server stood still for 9 s, and the rest was asked of it again after each timeout
     */
    @Test
    public void theRestOfAPieceThatBrokeOffIsTheOtherServers() throws Exception {
        broken = OFFSET + 1_500_000;

        byte[] media = read(stream(), segment(new TwoServers(true)));

        assertArrayEquals(Arrays.copyOfRange(file, OFFSET, OFFSET + SIZE), media);
        assertEquals(Arrays.asList("a&range=1000-5000999", "b&range=1501000-5000999"), requests);
    }

    /**
     * Both have the whole segment, and the other one's is given once a piece broke off
     */
    private static final class TwoServers implements SabrDirectSegment.Pieces {
        private final boolean isOnBoth;
        int broken;

        TwoServers(boolean isOnBoth) {
            this.isOnBoth = isOnBoth;
        }

        @Override
        public SabrDirectSegment.Piece await(long offset, long endOffset) {
            String name = isOnBoth && broken % 2 == 1 ? "b" : "a";

            return new SabrDirectSegment.Piece("https://" + name + ".googlevideo.com/videoplayback?p=" + name, endOffset);
        }

        @Override
        public boolean isElsewhere(SabrDirectSegment.Piece piece, long offset) {
            return isOnBoth;
        }

        @Override
        public void onBroken(SabrDirectSegment.Piece piece) {
            broken++;
        }
    }

    /**
     * k1kpcHGrvgw, 2026-12-23: a server had it 5 s before the init request was answered
     */
    @Test
    public void anInitSegmentIsReadAsAnInitAnswerIs() throws Exception {
        ends = new long[] {10_000};
        SabrStream stream = newStream();
        stream.setInitRequest(true);
        new Random(1).nextBytes(file);
        FormatInitializationMetadata metadata = FormatInitializationMetadata.newBuilder().setFormatId(FORMAT)
                .setMimeType("video/webm").setDurationUnits(600_000).setDurationTimescale(1_000).build();

        byte[] init = read(stream, new SabrDirectSegment(FileDataSource::new, this::getPiece, metadata, 9_000));

        assertArrayEquals(Arrays.copyOfRange(file, 0, 9_000), init);
        assertEquals(Arrays.asList("a&range=0-8999"), requests);
        assertEquals(FORMAT, stream.getFormatId(315)); // it's known by now, for the segments' headers
    }

    private SabrDirectSegment segment() {
        return segment(this::getPiece);
    }

    private SabrDirectSegment segment(SabrDirectSegment.Pieces pieces) {
        new Random(1).nextBytes(file);
        MediaHeader header = MediaHeader.newBuilder().setItag(315).setFormatId(FORMAT).setSequenceNumber(41).setStartMs(204_000)
                .setDurationMs(5_100).build();

        return new SabrDirectSegment(FileDataSource::new, pieces, header, OFFSET, SIZE);
    }

    @Nullable
    private SabrDirectSegment.Piece getPiece(long offset, long endOffset) {
        for (int i = 0; i < ends.length; i++) {
            if (offset < ends[i]) {
                String name = i % 2 == 0 ? "a" : "b";

                return new SabrDirectSegment.Piece("https://" + name + ".googlevideo.com/videoplayback?p=" + name,
                        Math.min(ends[i], endOffset));
            }
        }

        missingCount++;

        return null;
    }

    private static byte[] read(SabrStream stream, DataSource segment) throws Exception {
        segment.open(new DataSpec(Uri.parse("https://s/sabr")));
        SabrExtractorInput input = new SabrExtractorInput(stream);
        input.init(new DefaultExtractorInput(segment, 0, C.LENGTH_UNSET));
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[70_000];

        for (int count; (count = input.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT; ) {
            result.write(buffer, 0, count);
        }

        return result.toByteArray();
    }

    /**
     * That was told of the format by its init answer
     */
    private static SabrStream stream() throws Exception {
        SabrStream stream = newStream();
        byte[] metadata = FormatInitializationMetadata.newBuilder().setFormatId(FORMAT).setMimeType("video/webm; codecs=\"vp9\"").build()
                .toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(UMPPartId.FORMAT_INITIALIZATION_METADATA);
        out.write(metadata.length);
        out.write(metadata);
        SabrExtractorInput input = new SabrExtractorInput(stream);
        input.init(new FakeExtractorInput.Builder().setData(out.toByteArray()).build());
        assertEquals(C.RESULT_END_OF_INPUT, input.read(new byte[1], 0, 1));

        return stream;
    }

    private static SabrStream newStream() {
        SabrStream stream = new SabrStream("https://s/sabr", "", ClientInfo.getDefaultInstance(), -1, -1, -1, null, false, "test", C.TIME_UNSET);
        stream.setFormatSelector(new VideoSelector("video", false, FORMAT));

        return stream;
    }

    private final class FileDataSource implements DataSource {
        private long position;
        private long end;
        private boolean isBroken;
        @Nullable private Uri uri;

        @Override
        public void addTransferListener(TransferListener transferListener) {
        }

        @Override
        public long open(DataSpec dataSpec) {
            uri = dataSpec.uri;
            String url = uri.toString();
            requests.add(url.substring(url.indexOf("?p=") + 3));
            String[] range = url.substring(url.indexOf("range=") + 6).split("-");
            position = Long.parseLong(range[0]);
            end = Long.parseLong(range[1]) + 1;
            isBroken = position < broken && broken < end;

            return end - position;
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            if (isBroken && position == broken) {
                broken = -1;
                throw new IOException("reset");
            }

            if (position == end) {
                return C.RESULT_END_OF_INPUT;
            }

            int count = (int) Math.min(readLength, (isBroken ? broken : end) - position);

            if (crawling.contains(uri.getHost().substring(0, 1))) {
                SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + count * 8L / 5_000);
            }

            System.arraycopy(file, (int) position, buffer, offset, count);
            position += count;

            return count;
        }

        @Nullable
        @Override
        public Uri getUri() {
            return uri;
        }

        @Override
        public void close() {
        }
    }
}
