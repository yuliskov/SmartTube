package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.extractor.ChunkIndex;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.upstream.TransferListener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * An edge caches the next segments of a rarely watched video before the player asks for them: asked for once, or by a byte of each block
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrCacheWarmerTest {
    private static final String HOST = "rr1---sn-primary.googlevideo.com";
    private static final String SABR_URL = "https://" + HOST + "/videoplayback?sabr=1&segment=";
    private static final String OTHER_HOST = "r7---sn-other.googlevideo.com";
    private static final String DIRECT_URL = "https://" + HOST + "/videoplayback?itag=315&mn=sn-primary,sn-other&fvip=7";
    private static final FormatId FORMAT = FormatId.newBuilder().setItag(315).setLastModified(7).build();
    private static final int BLOCK = SabrCacheWarmer.BLOCK_BYTES;
    private static final long FAST_MS = 40;
    private static final long SLOW_MS = 900;
    private final FakeServer server = new FakeServer();
    private final SabrCacheWarmer warmer = new SabrCacheWarmer(server, Runnable::run);
    private final FakeUrls urls = new FakeUrls();
    private final FakeStream stream = new FakeStream();

    @Test
    public void nothingIsAskedForWhileTheResponsesComeFastEnough() {
        warm(3, 10_000, urls);

        assertTrue(server.requests.isEmpty());
        assertEquals(0, urls.asked);
    }

    /**
     * The next 20 s of both servers, till it's known which one is faster: then the rest of the minute
     */
    @Test
    public void theBlocksOfTheSegmentsAheadAreAskedForInTheirOrder() {
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(blocks(3, 6), server.requests(HOST).subList(0, 11)); // from 15 to 35 s
        assertEquals(blocks(3, 6), server.requests(OTHER_HOST));
        assertEquals(blocks(3, 14), server.requests(HOST)); // the first is as fast
        assertEquals(1, urls.asked);
        assertEquals(HOST, warmer.getServer(index(), 3, HOST));
        assertEquals(OTHER_HOST, warmer.getServer(index(), 3, OTHER_HOST)); // it has it as well
        assertEquals(HOST, warmer.getServer(index(), 14, OTHER_HOST));
        assertNull(warmer.getServer(index(), 15, HOST));

        server.clear();
        warm(4, 20_000, urls);
        assertEquals(blocks(15, 15).subList(1, 3), server.requests(HOST)); // the new one's, but the one it begins in
        assertTrue(server.requests(OTHER_HOST).isEmpty());
    }

    /**
     * E05kM0wBLsw, 2026-12-23: a median of 1.6 s a block of the first server, of 0.4 s of the second
     */
    @Test
    public void theFasterServerIsAskedForTheSegmentsFurtherAhead() {
        server.otherAnswerMs = SLOW_MS / 2;
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(blocks(3, 6), server.requests(HOST));
        assertEquals(blocks(3, 14), server.requests(OTHER_HOST));
        assertEquals(OTHER_HOST, warmer.getServer(index(), 14, HOST));
    }

    /**
     * Ab5XMoX3NsI at 26:10 on a Shield, 2026-12-23: a block of a start's first segment took the first server over 9 s
     */
    @Test
    public void aSegmentIsLoadedFromTheServerThatHasIt() {
        server.failing.add(HOST + "/" + block(8L * BLOCK)); // of the first segment
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(OTHER_HOST, warmer.getServer(index(), 3, HOST));
        assertEquals(HOST, warmer.getServer(index(), 4, HOST));
    }

    /**
     * One the faster server hasn't got by the time it's needed soon is asked for of the other
     */
    @Test
    public void aSegmentThatIsLateIsAskedForOfTheOtherServer() {
        server.failing.add(HOST + "/" + block(26L * BLOCK)); // of the 11th, from 50 s on
        warmer.onSlow();
        warm(3, 15_000, urls);
        assertNull(warmer.getServer(index(), 10, HOST));
        assertFalse(warmer.isAwaited(index(), 10)); // given up, and the other wasn't asked
        server.clear();

        warm(6, 31_000, urls);

        assertEquals(blocks(10, 10), server.requests(OTHER_HOST));
        assertEquals(OTHER_HOST, warmer.getServer(index(), 10, HOST));
        assertFalse(warmer.isAwaited(index(), 10));
    }

    @Test
    public void aSeekAsksForItsOwnSegments() {
        List<Runnable> tasks = new ArrayList<>();
        SabrCacheWarmer warmer = new SabrCacheWarmer(server, tasks::add);
        warmer.onSlow();
        warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
        tasks.remove(0).run(); // the URL's
        warmer.warm(stream, FORMAT, index(), 50, 250_000_000, urls);
        warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls); // and back
        run(tasks);

        assertEquals(blocks(3, 14), server.requests(HOST));
        assertNull(warmer.getServer(index(), 50, HOST));
        assertEquals(HOST, warmer.getServer(index(), 14, HOST));
    }

    /**
     * The first one sends some videos on to the other: it caches none of it
     */
    @Test
    public void aServerThatSendsItOnIsntAskedAnyMore() {
        server.redirecting = HOST;
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertTrue(String.valueOf(server.requests(HOST).size()), server.requests(HOST).size() < 6);
        assertEquals(OTHER_HOST, warmer.getServer(index(), 3, HOST));
        assertEquals(OTHER_HOST, warmer.getServer(index(), 14, HOST));
    }

    /**
     * Before the index is known: the init segment, and what follows it for a start there
     */
    @Test
    public void theFilesBeginningIsAskedForWithItsInitSegment() {
        warmer.prepare(stream, FORMAT, 1, urls);
        assertEquals(Collections.singletonList(block(0)), server.requests(HOST));
        assertEquals(Collections.singletonList(block(0)), server.requests(OTHER_HOST));
        assertEquals(1_000, warmer.getCachedInitBytes());

        warmer.prepare(stream, FORMAT, 5L * BLOCK, urls);
        assertEquals(5, server.requests(OTHER_HOST).size());
        assertEquals(1, urls.asked);
    }

    /**
     * pgb0ya5O_qU, 2026-12-23: neither server had a segment whole for 26 s, and each of its blocks was on one of them after 5 s
     */
    @Test
    public void aPieceIsFromTheServerThatHasIt() throws Exception {
        server.failing.add(HOST + "/" + block(8L * BLOCK));
        server.failing.add(OTHER_HOST + "/" + block(9L * BLOCK));
        warmer.onSlow();
        warm(3, 15_000, urls);
        long start = 15L * BLOCK / 2;
        long end = 10L * BLOCK;

        assertNull(warmer.getServer(index(), 3, HOST));
        assertTrue(warmer.isAwaited(index(), 3));
        assertEquals(end - start, warmer.getAvailableBytes(index(), 3, null));
        assertEquals(8L * BLOCK - start, warmer.getAvailableBytes(index(), 3, HOST));
        assertEquals(9L * BLOCK - start, warmer.getAvailableBytes(index(), 3, OTHER_HOST));
        SabrDirectSegment.Piece first = warmer.await(start, end);
        assertTrue(first.url, first.url.contains(OTHER_HOST));
        assertEquals(9L * BLOCK, first.endOffset);
        SabrDirectSegment.Piece second = warmer.await(first.endOffset, end);
        assertTrue(second.url, second.url.contains("//" + HOST));
        assertEquals(end, second.endOffset);
    }

    /**
     * 0ptB7yhfDSU, 2026-12-24
     */
    @Test
    public void aPieceIsFromTheServerWhosePiecesDontBreakOff() throws Exception {
        warmer.onSlow();
        warm(3, 15_000, urls);
        long start = 15L * BLOCK / 2;
        long end = 10L * BLOCK;
        SabrDirectSegment.Piece first = warmer.await(start, end);
        assertTrue(first.url, first.url.contains("//" + HOST));
        assertTrue(warmer.isElsewhere(first, start));
        assertFalse(warmer.isElsewhere(first, index().offsets[14])); // only the faster one was asked for it

        warmer.onBroken(first);

        SabrDirectSegment.Piece second = warmer.await(start, end);
        assertTrue(second.url, second.url.contains(OTHER_HOST));
        assertEquals(end, second.endOffset);
        assertTrue(warmer.await(index().offsets[14], index().offsets[14] + 1).url.contains("//" + HOST)); // no other has it
    }

    /**
     * sJCcWAO_t50, 2026-12-23: a server that had a segment held the answer with it for 3.7 s
     */
    @Test
    public void aSegmentWhoseResponseWasLeftIsReadByBlocks() {
        warmer.onSlow();
        warm(3, 15_000, urls);
        assertEquals(HOST, warmer.getServer(index(), 3, HOST));
        assertFalse(warmer.isReadByBlocks(index(), 3));

        assertTrue(warmer.mayLeave(3));

        assertTrue(warmer.isReadByBlocks(index(), 3));
        assertFalse(warmer.isReadByBlocks(index(), 4));
        assertTrue(warmer.mayLeave(3));
        assertFalse(warmer.mayLeave(3));
    }

    @Test
    public void aPieceIsntLongerThanTheServerSendsAtOnce() throws Exception {
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(12L * BLOCK, warmer.await(8L * BLOCK, 30L * BLOCK).endOffset);
    }

    /**
     * An uncached block takes up to 4 s now and then, as long as a read waits: the edge goes on fetching it
     */
    @Test
    public void aBlockThatWasntAnsweredIsAskedForOnceMore() {
        stream.signedOther = null;
        server.failingOnce = block(8L * BLOCK);
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(2, Collections.frequency(server.requests(HOST), block(8L * BLOCK)));
        assertEquals(HOST, warmer.getServer(index(), 3, HOST));
    }

    @Test
    public void aServerThatNeverAnswersABlockIsntSaidToHaveItsSegment() {
        stream.signedOther = null;
        server.failing.add(HOST + "/" + block(8L * BLOCK));
        warmer.onSlow();
        warm(3, 15_000, urls);

        assertEquals(2, Collections.frequency(server.requests(HOST), block(8L * BLOCK)));
        assertNull(warmer.getServer(index(), 3, HOST));
        assertEquals(HOST, warmer.getServer(index(), 4, HOST));
    }

    /**
     * 5 of 30 sessions, 2026-12-23: HTTP 403
     */
    @Test
    public void anotherAnswersUrlIsTriedForARefusedOne() {
        server.refused = DIRECT_URL + "&n=1";
        warmer.onSlow();
        warm(3, 15_000, urls);
        warm(3, 15_000, urls); // the player looks again

        assertTrue(urls.refused >= 1);
        assertTrue(count("n=1") >= 1);
        assertEquals(HOST, warmer.getServer(index(), 3, HOST));
        assertTrue(sabrRequests().isEmpty());
    }

    @Test
    public void theSegmentsAreAskedForOnceWhenTheUrlsAreRefused() {
        server.refused = DIRECT_URL;
        warmer.onSlow();

        for (int i = 0; i < 3; i++) {
            warm(3, 15_000, urls);
        }

        assertTrue(urls.refused >= 3);
        assertEquals(segments(4, 14), sabrRequests());
        assertNull(warmer.getServer(index(), 4, HOST)); // not known when it has them
    }

    @Test
    public void theSegmentsAreAskedForOnceWhenNeitherServerAnswers() {
        server.isDown = true;
        warmer.onSlow();
        warm(3, 15_000, urls);
        int asked = server.requests(HOST).size();
        assertTrue(String.valueOf(asked), asked >= 20 && asked < 25);
        warm(3, 15_000, urls);
        assertEquals(asked, server.requests(HOST).size());

        server.isDown = false;
        server.clear();
        stream.host = OTHER_HOST; // which wasn't asked for them once
        warm(3, 15_000, urls);
        assertEquals(segments(4, 14), sabrRequests());
    }

    /**
     * Not the player's own, which it asks for itself
     */
    @Test
    public void withoutADirectUrlTheSegmentsAheadAreAskedForOnce() {
        warmer.onSlow();
        warm(3, 15_000, null);

        assertEquals(segments(4, 14), server.requests);
        assertEquals(11, server.closed);
        assertEquals(11, server.readBytes); // the first of each

        warm(4, 20_000, null);
        assertEquals(segments(4, 15), server.requests); // only the new one
    }

    @Test
    public void aServerTheStreamCantAskIsNotAskedForBlocks() {
        stream.signedOther = null;
        warmer.onSlow();
        warm(3, 15_000, urls);
        assertEquals(blocks(3, 14), server.requests(HOST));
        assertTrue(server.requests(OTHER_HOST).isEmpty());

        SabrCacheWarmer warmer = new SabrCacheWarmer(server, Runnable::run);
        server.clear();
        stream.signedHost = null;
        stream.host = "rr2---sn-third.googlevideo.com";
        warmer.onSlow();
        warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
        warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
        assertEquals(segments(4, 14), server.requests);
    }

    @Test
    public void anotherServerIsAskedForTheSegmentsAgain() {
        warmer.onSlow();
        warm(3, 15_000, null);
        server.requests.clear();

        stream.host = "rr2---sn-other.googlevideo.com";
        warm(3, 15_000, null);

        assertEquals(segments(4, 14), server.requests);
    }

    /**
     * The connection is the slow one then. It may be of the video's first minutes, which more people watch: looked at again later.
     */
    @Test
    public void cachedSegmentsArentAskedForOnAndOn() {
        for (SabrDirectUrls urls : new SabrDirectUrls[] {null, this.urls}) {
            SabrCacheWarmer warmer = new SabrCacheWarmer(server, Runnable::run);
            server.answerMs = FAST_MS;
            warmer.onSlow();
            warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
            assertFalse(warmer.isUncached());

            warmer.onSlow();
            assertFalse(warmer.isUncached());

            advance(30_000);
            warmer.onSlow();
            assertTrue(warmer.isUncached());
        }
    }

    /**
     * qbr9gYMsUKg, 2026-12-23: a segment begins in the last block of the one before it, which was asked for. Asked for one after the other
     * they were each answered in 25 to 48 ms, and taken for cached.
     */
    @Test
    public void segmentsAskedForOneByOneDontTellThatTheyWereCached() {
        for (SabrDirectUrls urls : new SabrDirectUrls[] {null, this.urls}) {
            SabrCacheWarmer warmer = new SabrCacheWarmer(server, Runnable::run);
            server.answerMs = SLOW_MS;
            warmer.onSlow();
            warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
            server.answerMs = FAST_MS;

            for (int i = 4; i < 20; i++) {
                warmer.warm(stream, FORMAT, index(), i, i * 5_000_000L, urls);
            }

            warmer.warm(stream, FORMAT, index(), 60, 300_000_000, urls); // a seek
            assertTrue(warmer.isUncached());
        }
    }

    /**
     * A server that sent the stream elsewhere each time would keep it from loading. One that did for the next request each time doesn't.
     */
    @Test
    public void theStreamDoesntChangeItsServerOnAndOnForASegment() {
        for (int i = 3; i < 10; i++) {
            assertTrue(warmer.mayMove(i));
        }

        assertTrue(warmer.mayMove(9));
        assertTrue(warmer.mayMove(9));
        assertFalse(warmer.mayMove(9));
        assertFalse(warmer.mayMove(9));
        assertTrue(warmer.mayMove(10));
    }

    @Test
    public void nothingIsAskedForAfterTheEndOfThePlayback() {
        warmer.onSlow();
        warmer.release();
        warm(3, 15_000, urls);

        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void whatsStillToBeAskedForIsntAfterTheEndOfThePlayback() {
        List<Runnable> tasks = new ArrayList<>();
        SabrCacheWarmer warmer = new SabrCacheWarmer(server, tasks::add);
        warmer.onSlow();
        warmer.warm(stream, FORMAT, index(), 3, 15_000_000, urls);
        tasks.remove(0).run(); // the URL's
        assertFalse(tasks.isEmpty());

        warmer.release();
        run(tasks);

        assertTrue(server.requests.isEmpty());
    }

    private void warm(int firstIndex, long positionMs, @Nullable SabrDirectUrls urls) {
        warmer.warm(stream, FORMAT, index(), firstIndex, positionMs * 1_000, urls);
    }

    private static void run(List<Runnable> tasks) {
        while (!tasks.isEmpty()) {
            tasks.remove(0).run();
        }
    }

    /**
     * Of the segments, 5 MiB each
     */
    private static List<String> blocks(int first, int last) {
        List<String> result = new ArrayList<>();
        ChunkIndex index = index();

        for (long i = index.offsets[first] / BLOCK; i * BLOCK < index.offsets[last] + index.sizes[last]; i++) {
            result.add(block(i * BLOCK));
        }

        return result;
    }

    private static String block(long offset) {
        return "range=" + offset + "-" + offset;
    }

    private List<String> sabrRequests() {
        List<String> result = new ArrayList<>();

        for (String request : new ArrayList<>(server.requests)) {
            if (request.startsWith("segment=")) {
                result.add(request);
            }
        }

        return result;
    }

    private int count(String param) {
        int result = 0;

        for (String url : new ArrayList<>(server.urls)) {
            result += url.contains("&" + param + "&") ? 1 : 0;
        }

        return result;
    }

    private static List<String> segments(int first, int last) {
        List<String> result = new ArrayList<>();

        for (int i = first; i <= last; i++) {
            result.add("segment=" + i);
        }

        return result;
    }

    /**
     * 100 segments of 5 s and 5 MiB
     */
    private static ChunkIndex index() {
        int[] sizes = new int[100];
        long[] offsets = new long[100];
        long[] durationsUs = new long[100];
        long[] timesUs = new long[100];

        for (int i = 0; i < 100; i++) {
            sizes[i] = BLOCK / 2 * 5;
            offsets[i] = (long) i * sizes[i];
            durationsUs[i] = 5_000_000;
            timesUs[i] = i * 5_000_000L;
        }

        return new ChunkIndex(sizes, offsets, durationsUs, timesUs);
    }

    private static void advance(long ms) {
        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + ms);
    }

    private static final class FakeUrls implements SabrDirectUrls {
        volatile int asked;
        volatile int refused;

        @Override
        public String getUrl(int itag, long lastModified, @Nullable String xtags) {
            asked++;
            assertEquals(FORMAT.getItag(), itag);
            assertEquals(FORMAT.getLastModified(), lastModified);

            return DIRECT_URL + "&n=" + (refused + 1);
        }

        @Override
        public long getInitBytes(int itag, long lastModified, @Nullable String xtags) {
            return 1_000;
        }

        @Override
        public void onRefused(String url) {
            refused++;
        }
    }

    private static final class FakeStream implements SabrCacheWarmer.Stream {
        String host = HOST;
        @Nullable String signedHost = HOST;
        @Nullable String signedOther = OTHER_HOST;
        @Override
        public String getHost() {
            return host;
        }

        @Override
        public List<String> toServers(String directUrl) {
            List<String> result = new ArrayList<>();

            for (String host : new String[] {signedHost, signedOther}) {
                if (host != null) {
                    result.add(directUrl.replace(HOST, host));
                }
            }

            return result;
        }


        @Override
        public DataSpec createRequest(int segmentIndex) {
            return new DataSpec(Uri.parse(SABR_URL + segmentIndex));
        }
    }

    /**
     * Its requests by their last parameter
     */
    private final class FakeServer implements DataSource.Factory {
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        final List<String> urls = Collections.synchronizedList(new ArrayList<>());
        volatile long answerMs = SLOW_MS;
        volatile int closed;
        volatile int readBytes;
        /**
         * The start of the URLs answered with HTTP 403
         */
        @Nullable volatile String refused;

        /**
         * The other server's, 0 for the same
         */
        volatile long otherAnswerMs;
        /**
         * Its requests are answered by another
         */
        @Nullable volatile String redirecting;
        /**
         * Requests never answered in time, by their server
         */
        final List<String> failing = new ArrayList<>();
        @Nullable String failingOnce;
        volatile boolean isDown;

        /**
         * A server's, but the player's own kind
         */
        List<String> requests(String host) {
            List<String> result = new ArrayList<>();

            for (String url : urls) {
                if (url.startsWith("https://" + host + "/") && url.contains("&range=")) {
                    result.add(url.substring(url.lastIndexOf('&') + 1));
                }
            }

            return result;
        }

        void clear() {
            requests.clear();
            urls.clear();
        }

        @Override
        public DataSource createDataSource() {
            return new DataSource() {
                private Uri uri;

                @Override
                public void addTransferListener(TransferListener transferListener) {
                }

                @Override
                public long open(DataSpec dataSpec) throws IOException {
                    uri = dataSpec.uri;
                    String url = uri.toString();
                    advance(otherAnswerMs > 0 && uri.getHost().equals(OTHER_HOST) ? otherAnswerMs : answerMs);
                    urls.add(url);
                    String request = url.substring(url.lastIndexOf('&') + 1);
                    requests.add(request);

                    if (isDown || failing.contains(uri.getHost() + "/" + request) || request.equals(failingOnce)) {
                        failingOnce = null;
                        throw new IOException("timeout");
                    }

                    if (refused != null && url.startsWith(refused)) {
                        throw new InvalidResponseCodeException(403, null, Collections.emptyMap(), dataSpec);
                    }

                    return C.LENGTH_UNSET;
                }

                private boolean isRead;

                @Override
                public int read(byte[] buffer, int offset, int readLength) {
                    if (isRead) {
                        return C.RESULT_END_OF_INPUT;
                    }

                    isRead = true;
                    readBytes++;
                    return 1;
                }

                @Override
                public Uri getUri() {
                    return uri.getHost().equals(redirecting) ? Uri.parse("https://r9---sn-elsewhere.googlevideo.com/") : uri;
                }

                @Override
                public void close() {
                    closed++;
                }
            };
        }
    }
}
