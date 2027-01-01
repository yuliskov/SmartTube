package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.extractor.ChunkIndex;
import com.google.android.exoplayer2.source.TrackGroup;
import com.google.android.exoplayer2.source.chunk.Chunk;
import com.google.android.exoplayer2.source.chunk.ChunkHolder;
import com.google.android.exoplayer2.source.chunk.MediaChunk;
import com.google.android.exoplayer2.source.sabr.manifest.AdaptationSet;
import com.google.android.exoplayer2.source.sabr.manifest.Period;
import com.google.android.exoplayer2.source.sabr.manifest.Representation;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.manifest.SegmentBase.SegmentTemplate;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.VideoPlaybackAbrRequest;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;
import com.google.android.exoplayer2.trackselection.FixedTrackSelection;
import com.google.android.exoplayer2.upstream.Allocation;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DefaultAllocator;
import com.google.android.exoplayer2.upstream.HttpDataSource.HttpDataSourceException;
import com.google.android.exoplayer2.upstream.LoaderErrorThrower;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.util.MimeTypes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.Field;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A video whose edge hasn't cached it: each response is paced at 10 to 28 Mbit/s, so the next ones are asked for while the player loads
 * one, as long as fewer at a time are too slow
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrVodPrefetcherTest {
    private static final String SABR_URL = "https://rr1---sn-primary.googlevideo.com/videoplayback?source=youtube";
    private static final int ITAG = 315;
    private static final int MB = 1024 * 1024;
    private static final int SEGMENT_MS = 4_171;
    private static final int SEGMENT_BYTES = 2 * MB; // 4 Mbit/s
    private static final int MAX_BUFFER_BYTES = 128 * MB;

    @After
    public void tearDown() {
        DefaultSabrChunkSource.setBufferLimits(30_000, MAX_BUFFER_BYTES);
        SabrVodPrefetcher.Speed.resetLine();
        GoogleVideoHosts.clearFailedNetworks();
    }

    @Test
    public void aResponseHoldsWholeSegmentsUntilMoreThanFiveSecondsAfterTheTimeAskedFor() {
        assertEquals(4, SabrVodPrefetcher.getNextResponseIndex(index(20, 5_067, 1), 3));
        assertEquals(5, SabrVodPrefetcher.getNextResponseIndex(index(20, 5_000, 1), 3)); // two
        assertEquals(5, SabrVodPrefetcher.getNextResponseIndex(index(20, 4_171, 1), 3));

        // The end of the video
        assertEquals(20, SabrVodPrefetcher.getNextResponseIndex(index(20, 4_171, 1), 19));
        assertEquals(20, SabrVodPrefetcher.getNextResponseIndex(index(20, 4_171, 1), 20));
    }

    /**
     * Xu4QvXqRGh0, 2026-12-23: asked for 900 s, a segment that ended at 900.8 s and the next one came. The one asked for ahead was the
     * second of them, loaded twice.
     */
    @Test
    public void aSeeksResponseHoldsWholeSegmentsFromTheTimeOfTheSeek() {
        ChunkIndex index = index(20, 5_800, 1); // the 4th is of 17.4 s to 23.2 s

        assertEquals(4, SabrVodPrefetcher.getNextResponseIndex(index, 3, 17_400_000));
        assertEquals(4, SabrVodPrefetcher.getNextResponseIndex(index, 3, 18_100_000));
        assertEquals(5, SabrVodPrefetcher.getNextResponseIndex(index, 3, 18_300_000));
        assertEquals(5, SabrVodPrefetcher.getNextResponseIndex(index, 3, 23_100_000));
    }

    @Test
    public void whatTheNextSegmentsNeedIsTakenFromTheirSizes() {
        assertEquals(8_000_000, SabrVodPrefetcher.getBitrate(index(20, 5_000, 5_000_000), 10));
        assertEquals(0, SabrVodPrefetcher.getBitrate(index(20, 5_000, 5_000_000), 20));
    }

    @Test
    public void aFastResponseNeedsNoOtherAtTheSameTime() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000)); // not known yet

        load(speed, 85, 1);

        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000));
    }

    @Test
    public void pacedResponsesAddUp() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();

        load(speed, 25, 1);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0)); // it's tried: the playback will stall anyway
        // Still faster than the video plays: two responses of 5 s take 8 s, if they don't add up
        assertFalse(isPrefetchNeeded(speed, 20_000_000, 7_900_000));
        assertTrue(isPrefetchNeeded(speed, 20_000_000, 8_100_000));
        assertFalse(isPrefetchNeeded(speed, 12_000_000, 20_000_000)); // plenty

        load(speed, 22, 2);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
        assertTrue(isPrefetchNeeded(speed, 20_000_000, 0));
        assertFalse(isPrefetchNeeded(speed, 12_000_000, 20_000_000));
    }

    /**
     * Two responses only take from each other
     */
    @Test
    public void aSlowConnectionGetsOneResponseAtATime() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 25, 1);
        load(speed, 12, 2);

        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000));

        load(speed, 25, 1);
        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000));
        advance(22_000);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 20_000_000)); // tried again

        load(speed, 12, 2);
        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000));
        // The next video doesn't try it as it starts either
        SabrVodPrefetcher.Speed next = new SabrVodPrefetcher.Speed();
        load(next, 25, 1);
        assertFalse(isPrefetchNeeded(next, 30_000_000, 20_000_000));
        advance(280_000);
        assertFalse(isPrefetchNeeded(next, 30_000_000, 20_000_000));
        advance(12_000);
        assertTrue(isPrefetchNeeded(next, 30_000_000, 20_000_000));
        load(next, 24, 2); // they add up now: the next time they don't is a first one again
        assertTrue(isPrefetchNeeded(next, 30_000_000, 20_000_000));

        for (int i = 0; i < 4; i++) {
            load(next, 12, 2);
        }

        assertFalse(isPrefetchNeeded(next, 30_000_000, 20_000_000));
        advance(30_000);
        assertTrue(isPrefetchNeeded(next, 30_000_000, 20_000_000));
    }

    /**
     * Someone else needs the connection now
     */
    @Test
    public void responsesThatNoLongerAddUpEndThePrefetch() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 25, 1);
        load(speed, 24, 2);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 20_000_000));

        for (int i = 0; i < 4; i++) {
            load(speed, 12, 2);
        }

        assertFalse(isPrefetchNeeded(speed, 30_000_000, 20_000_000));
    }

    @Test
    public void thePlayerReadsAResponseWhileItComes() throws Exception {
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), new SabrVodPrefetcher.Speed());
        DataSource dataSource = prefetched(fetch, new RecordingDataSource(null));
        byte[] media = new byte[150_000]; // over two blocks
        for (int i = 0; i < media.length; i++) {
            media[i] = (byte) (i * 31);
        }

        fetch.append(media, 1_000);
        dataSource.open(spec());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[40_000];
        out.write(buffer, 0, dataSource.read(buffer, 0, buffer.length));
        assertEquals(1_000, out.size());

        byte[] rest = new byte[media.length - 1_000];
        System.arraycopy(media, 1_000, rest, 0, rest.length);
        fetch.append(rest, rest.length);
        fetch.finish(null);
        int read;
        while ((read = dataSource.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
            out.write(buffer, 0, read);
        }

        assertArrayEquals(media, out.toByteArray());
    }

    @Test
    public void aFailedFetchIsAskedAgain() throws Exception {
        SabrVodPrefetcher prefetcher = prefetcher(new RecordingFactory(null), allocator());
        RecordingDataSource upstream = new RecordingDataSource(new byte[] {9});
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);

        DataSource dataSource = prefetcher.dataSourceFor(ITAG, 7, upstream);
        dataSource.open(spec());
        byte[] buffer = new byte[4];

        assertEquals(1, dataSource.read(buffer, 0, 4));
        assertEquals(9, buffer[0]);
        assertEquals(1, upstream.opened);
    }

    /**
     * As when the server refuses them: the player would wait for each in vain. Not one alone: the next ones may come.
     */
    @Test
    public void failedFetchesPauseThePrefetch() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 25, 1);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));

        SabrVodPrefetcher.Fetch canceled = fetch(allocator(), speed);
        canceled.cancel();
        canceled.load(new RecordingDataSource(null));
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));

        fetch(allocator(), speed).load(new RecordingDataSource(null));
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
        speed.onHit(); // the player read another
        fetch(allocator(), speed).load(new RecordingDataSource(null));
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
        fetch(allocator(), speed).load(new RecordingDataSource(null));
        assertFalse(isPrefetchNeeded(speed, 30_000_000, 0));
    }

    /**
     * The player's turn comes to each that failed: it isn't read
     */
    @Test
    public void theTurnOfAFailedFetchIsNoHit() throws Exception {
        RecordingFactory factory = new RecordingFactory(null);
        SabrVodPrefetcher prefetcher = prefetcher(factory, allocator());
        load(prefetcher.dataSourceFor(ITAG, 5, new PacedDataSource(8 * MB, 25)));

        for (int i = 7; i < 9; i++) {
            assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));
            prefetcher.prefetch(prefetcher.getGeneration(), ITAG, i, spec(), MB);
            factory.awaitClosed();
            Thread.sleep(50); // it's failed once it's closed
            prefetcher.dataSourceFor(ITAG, i, new RecordingDataSource(null));
        }

        assertFalse(prefetcher.isNeeded(30_000_000, 0, MB));
    }

    /**
     * 0J3yd0_IIf8, 2026-12-23: 28 MB that had come were asked for again as the response before them timed out
     */
    @Test
    public void whatCameIsKeptAsTheStreamLeavesItsNetwork() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3});
        SabrVodPrefetcher prefetcher = prefetcher(factory, allocator());
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        factory.awaitClosed();
        factory.hold();
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 9, spec(), MB); // stands still
        advance(3_000);
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 11, spec(), MB); // just asked for

        prefetcher.onNetworkLeft();

        DataSource kept = prefetcher.dataSourceFor(ITAG, 7, new RecordingDataSource(null));
        assertTrue(kept instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertEquals(3, load(kept));
        assertFalse(prefetcher.dataSourceFor(ITAG, 9, new RecordingDataSource(null)) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertEquals(11, prefetcher.getLastSequenceNumber());
        factory.release();
    }

    /**
     * As the player's own request that breaks: the chunk source moves to another media network, and the rest is asked for
     */
    @Test
    public void aFetchThatBreaksFailsTheLoadWithItsError() throws Exception {
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), new SabrVodPrefetcher.Speed());
        RecordingDataSource upstream = new RecordingDataSource(new byte[] {9});
        DataSource dataSource = prefetched(fetch, upstream);
        IOException error = new IOException("test");
        fetch.append(new byte[] {1, 2}, 2);
        dataSource.open(spec());
        fetch.finish(error);
        byte[] buffer = new byte[4];
        assertEquals(2, dataSource.read(buffer, 0, 4));

        try {
            dataSource.read(buffer, 0, 4);
            fail();
        } catch (IOException e) {
            assertSame(error, e);
        }

        // Retried: what came isn't kept
        dataSource.close();
        dataSource.open(spec());
        assertEquals(1, upstream.opened);
    }

    /**
     * The player has read nothing of it yet
     */
    @Test
    public void aFetchThatBrokeBeforeItsTurnIsAskedAgain() throws Exception {
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), new SabrVodPrefetcher.Speed());
        RecordingDataSource upstream = new RecordingDataSource(new byte[] {9});
        DataSource dataSource = prefetched(fetch, upstream);
        fetch.append(new byte[] {1, 2}, 2);
        fetch.finish(new IOException("test"));

        dataSource.open(spec());

        assertEquals(1, dataSource.read(new byte[4], 0, 4));
        assertEquals(1, upstream.opened);
    }

    /**
     * It fails, and the player asks itself. An error the thread doesn't catch would end the app.
     */
    @Test
    public void noMemoryForAFetchFailsItAlone() throws Exception {
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), new SabrVodPrefetcher.Speed());
        RecordingDataSource noMemory = new RecordingDataSource(new byte[1]) {
            @Override
            public int read(byte[] buffer, int offset, int readLength) {
                throw new OutOfMemoryError("test");
            }
        };

        fetch.load(noMemory);

        assertFalse(fetch.awaitStart());
    }

    /**
     * A response of a demanding scene is bigger than what may be kept of it: the rest comes once the player's turn is at it
     */
    @Test
    public void aFullResponseWaitsForThePlayer() throws Exception {
        DefaultAllocator allocator = allocator();
        RecordingFactory factory = new RecordingFactory(new byte[4 * MB]);
        SabrVodPrefetcher prefetcher = new SabrVodPrefetcher(factory, null, dataSource -> dataSource, allocator, 2 * MB);
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), 4 * MB);
        awaitAllocated(allocator, MB); // half of the player's limit
        Thread.sleep(300);
        assertEquals(MB, allocator.getTotalBytesAllocated());
        assertFalse(factory.sources.get(0).isClosed);

        DataSource dataSource = prefetcher.dataSourceFor(ITAG, 7, new RecordingDataSource(null));

        assertEquals(4 * MB, load(dataSource));
        assertEquals(0, allocator.getTotalBytesAllocated());
        factory.awaitClosed();
    }

    /**
     * The player's own buffer has it all: nothing more is kept beside it, till it has played some
     */
    @Test
    public void whatsKeptCountsTowardThePlayersLimit() throws Exception {
        DefaultAllocator allocator = allocator();
        List<Allocation> buffered = new ArrayList<>();
        for (int i = 0; i < 2 * MB / 65_536; i++) {
            buffered.add(allocator.allocate());
        }
        RecordingFactory factory = new RecordingFactory(new byte[MB / 2]);
        SabrVodPrefetcher prefetcher = new SabrVodPrefetcher(factory, null, dataSource -> dataSource, allocator, 2 * MB);
        load(prefetcher.dataSourceFor(ITAG, 5, new PacedDataSource(8 * MB, 25)));
        assertFalse(prefetcher.isNeeded(30_000_000, 0, MB / 2));

        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB / 2); // it had room when it was asked for
        awaitAllocated(allocator, 2 * MB + 65_536);
        Thread.sleep(300);
        assertFalse(factory.sources.get(0).isClosed);

        for (Allocation allocation : buffered) {
            allocator.release(allocation);
        }
        factory.awaitClosed();
        assertEquals(MB / 2, allocator.getTotalBytesAllocated());
    }

    /**
     * As when the user pauses: the player's buffer is full. It asks itself when it goes on, and that's no reason to stop the prefetch.
     */
    @Test
    public void aFullResponseIsDroppedWhenThePlayerDoesntRead() throws Exception {
        DefaultAllocator allocator = allocator();
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 25, 1);
        SabrVodPrefetcher.Fetch fetch = new SabrVodPrefetcher.Fetch(7, 4 * MB, spec(), allocator, speed, full -> false);
        Thread thread = new Thread(() -> fetch.load(new RecordingDataSource(new byte[4 * MB])));
        thread.start();
        awaitWaiting(thread);
        assertEquals(65_536, allocator.getTotalBytesAllocated());

        // While it waits, the player's own is the only one that loads
        load(speed, 25, 1);
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));

        advance(20_000);
        thread.join(5_000);

        assertFalse(fetch.awaitStart());
        assertEquals(0, allocator.getTotalBytesAllocated());
        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
    }

    /**
     * On its host, as the player's own that crawls: the chunk ends with what came, and the stream moves on (see
     * DefaultSabrChunkSource#onChunkLoadCompleted). A paced one stands still for a second between its blocks, and isn't cut.
     */
    @Test
    public void aResponseThatCrawlsAsThePlayerWaitsIsEnded() throws Exception {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), speed);
        DataSource dataSource = prefetched(fetch, new RecordingDataSource(null));
        fetch.append(new byte[2 * MB], 2 * MB);
        dataSource.open(spec());
        readAll(dataSource, 2 * MB);

        for (int i = 0; i < 10; i++) { // 17 Mbit/s
            advance(1_000);
            fetch.append(new byte[2 * MB], 2 * MB);
            readAll(dataSource, 2 * MB);
            advance(900);
            assertEquals(-1, fetch.getCrawlBitrate());
            advance(-900);
        }

        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
        int slow = 0;

        for (; slow < 20 && fetch.getCrawlBitrate() < 0; slow++) { // 2 Mbit/s
            advance(500);
            fetch.append(new byte[125_000], 125_000);
            readAll(dataSource, 125_000);
        }

        assertTrue(String.valueOf(slow), slow >= 6 && slow <= 11);

        try {
            dataSource.read(new byte[1], 0, 1);
            fail();
        } catch (HttpDataSourceException e) {
            assertTrue(e.getCause() instanceof SocketTimeoutException);
            assertTrue(e.getCause().getMessage(), e.getCause().getMessage().startsWith("crawled at "));
            assertTrue(e.getCause().getMessage(), e.getCause().getMessage().endsWith(" kbps (rr1---sn-primary.googlevideo.com)"));
            // What the SABR adapters end a chunk with
            assertSame(e, SabrStream.getConnectionError(new IllegalStateException(e)));
        }

        assertTrue(isPrefetchNeeded(speed, 30_000_000, 0));
        speed.onMiss(); // the next one too
        assertFalse(isPrefetchNeeded(speed, 30_000_000, 0));
    }

    /**
     * It waited for room, not for the server
     */
    @Test
    public void aResponseThatWaitedForThePlayerDoesntCrawl() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        SabrVodPrefetcher.Fetch fetch = fetch(allocator(), speed);
        fetch.append(new byte[MB], MB);
        advance(15_000);
        assertTrue(fetch.getCrawlBitrate() >= 0);

        fetch.onTurn();

        assertEquals(-1, fetch.getCrawlBitrate());
        fetch.append(new byte[2 * MB], 2 * MB);
        assertEquals(-1, fetch.getCrawlBitrate());
    }

    /**
     * Each block once: one given back twice would be in two responses
     */
    @Test
    public void whatThePlayerHasReadIsGivenBackOnce() throws Exception {
        DefaultAllocator allocator = allocator();
        SabrVodPrefetcher.Fetch fetch = fetch(allocator, new SabrVodPrefetcher.Speed());
        fetch.append(new byte[100_000], 100_000); // two blocks
        assertEquals(2 * 65_536, allocator.getTotalBytesAllocated());

        assertEquals(65_536, fetch.read(new byte[MB], 0, MB));
        assertEquals(65_536, allocator.getTotalBytesAllocated());
        fetch.cancel();
        fetch.cancel();
        fetch.append(new byte[100_000], 100_000);

        assertEquals(0, allocator.getTotalBytesAllocated());
    }

    /**
     * Its load was canceled before it began: the chunk won't close it
     */
    @Test
    public void aSeekDropsTheResponseGivenToAChunkThatNeverLoaded() throws Exception {
        SabrVodPrefetcher prefetcher = prefetcher(new RecordingFactory(new byte[] {1}), allocator());
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        RecordingDataSource upstream = new RecordingDataSource(new byte[] {9});
        DataSource dataSource = prefetcher.dataSourceFor(ITAG, 7, upstream);

        prefetcher.clear();

        dataSource.open(spec());
        assertEquals(1, upstream.opened); // not from the fetch
    }

    /**
     * One more than is known not to be plenty, till it's known too
     */
    @Test
    public void asManyResponsesAsArePlentyAreAskedForAtATime() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        assertEquals(1, speed.getResponseCount(28_000_000, 0));
        load(speed, 16, 1);
        assertEquals(2, speed.getResponseCount(28_000_000, 0));
        load(speed, 14, 2);
        assertEquals(3, speed.getResponseCount(28_000_000, 0));
        load(speed, 13, 3);
        load(speed, 13, 3);
        assertEquals(4, speed.getResponseCount(28_000_000, 0));
        load(speed, 13, 4);
        load(speed, 13, 4);
        assertEquals(4, speed.getResponseCount(28_000_000, 0));

        // A calmer scene
        assertEquals(3, speed.getResponseCount(19_000_000, 0));
        assertEquals(2, speed.getResponseCount(13_000_000, 0));
        assertEquals(1, speed.getResponseCount(8_000_000, 0));
    }

    /**
     * The first response was slow, the ones after it are cached: they go on one at a time
     */
    @Test
    public void oneIsEnoughAgainWhenItsShareOfTwoIs() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        assertEquals(2, speed.getResponseCount(28_000_000, 0));
        load(speed, 55, 2);
        assertEquals(2, speed.getResponseCount(28_000_000, 0));

        load(speed, 60, 2);
        load(speed, 60, 2);

        assertEquals(1, speed.getResponseCount(28_000_000, 0));
    }

    /**
     * Two came faster than one, but not by much, and just keep up: the connection may be the limit. With little buffered, a third that took
     * from them would stall the playback.
     */
    @Test
    public void oneMoreWaitsForTheBufferWhenTheConnectionMayBeTheLimit() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        load(speed, 11, 2);

        assertEquals(2, speed.getResponseCount(22_000_000, 14_000_000));
        assertEquals(3, speed.getResponseCount(22_000_000, 15_000_000));
        assertEquals(3, speed.getResponseCount(23_000_000, 0)); // it stalls anyway
    }

    /**
     * A connection of 30 Mbit/s: two paced responses fill it, a third takes from them
     */
    @Test
    public void aResponseMoreThatDoesntAddUpIsLeftOut() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        load(speed, 15, 2);
        assertEquals(3, speed.getResponseCount(35_000_000, 0));
        load(speed, 10, 3);
        load(speed, 10, 3);

        assertEquals(2, speed.getResponseCount(35_000_000, 0));
        assertEquals(2, speed.getResponseCount(35_000_000, 0));
        advance(30_000);
        assertEquals(3, speed.getResponseCount(35_000_000, 0)); // tried again
    }

    /**
     * The first block of one more takes a second or two to come: no gain in its first seconds says nothing
     */
    @Test
    public void oneMoreIsGivenTimeToComeFaster() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        speed.onStart();
        speed.onStart();

        for (int ms = 0; ms < 2_000; ms += 100) {
            advance(100);
            speed.onRead(16 * 12_500);
        }

        assertEquals(2, speed.getResponseCount(35_000_000, 0));

        for (int ms = 0; ms < 5_000; ms += 100) {
            advance(100);
            speed.onRead((ms < 1_000 ? 16 : 32) * 12_500);
        }

        assertEquals(3, speed.getResponseCount(35_000_000, 0));
    }

    /**
     * 0J3yd0_IIf8, 2026-12-23: the responses asked for ahead took 3 s each, and the speed of two at a time was never known: the first
     * seconds of each were left out
     */
    @Test
    public void shortResponsesTellTheSpeedToo() {
        SabrVodPrefetcher.Speed speed = new SabrVodPrefetcher.Speed();
        load(speed, 16, 1);
        speed.onStart();

        for (int i = 0; i < 5; i++) {
            speed.onStart();

            for (int ms = 0; ms < 1_800; ms += 100) {
                advance(100);
                speed.onRead(32 * 12_500);
            }

            speed.onEnd();
        }

        assertEquals(3, speed.getResponseCount(35_000_000, 0));
    }

    @Test
    public void theResponsesAheadAreReadInTheirOrder() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[1]);
        SabrVodPrefetcher prefetcher = prefetcher(factory, allocator());
        assertEquals(-1, prefetcher.getLastSequenceNumber());
        load(prefetcher.dataSourceFor(ITAG, 5, new PacedDataSource(8 * MB, 25)));
        assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 9, spec(), MB);
        assertEquals(9, prefetcher.getLastSequenceNumber());

        // The response before was shorter than expected
        assertFalse(prefetcher.dataSourceFor(ITAG, 6, new RecordingDataSource(null)) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertTrue(prefetcher.dataSourceFor(ITAG, 7, new RecordingDataSource(null)) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertEquals(9, prefetcher.getLastSequenceNumber());
        assertTrue(prefetcher.dataSourceFor(ITAG, 9, new RecordingDataSource(null)) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertEquals(-1, prefetcher.getLastSequenceNumber());
    }

    /**
     * Two are tried at first: the player's own and one ahead, till that one came
     */
    @Test
    public void noMoreAreAskedForThanLoadAtATime() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[1]).hold();
        DefaultAllocator allocator = allocator();
        SabrVodPrefetcher prefetcher = new SabrVodPrefetcher(factory, null, dataSource -> dataSource, allocator, MAX_BUFFER_BYTES);
        load(prefetcher.dataSourceFor(ITAG, 5, new PacedDataSource(8 * MB, 25)));
        assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        assertFalse(prefetcher.isNeeded(30_000_000, 0, MB));

        factory.release();
        awaitAllocated(allocator, 65_536);
        for (int i = 0; i < 500 && !prefetcher.isNeeded(30_000_000, 0, MB); i++) {
            Thread.sleep(10);
        }

        assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));
        // Not one that doesn't fit beside it
        assertFalse(prefetcher.isNeeded(30_000_000, 0, MAX_BUFFER_BYTES / 2));
    }

    /**
     * A stall tells by its reads whether the load it waits for trickles in (see the app's LoadsInFlight)
     */
    @Test
    public void thePlayersReadsAreTracked() throws Exception {
        List<DataSource> tracked = new ArrayList<>();
        SabrVodPrefetcher prefetcher = new SabrVodPrefetcher(new RecordingFactory(new byte[] {1}), null, dataSource -> {
            tracked.add(dataSource);
            return dataSource;
        }, allocator(), MAX_BUFFER_BYTES);
        prefetcher.dataSourceFor(ITAG, 5, new RecordingDataSource(null));
        assertTrue(tracked.isEmpty()); // the player's own: tracked by its engine's source
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        load(prefetcher.dataSourceFor(ITAG, 7, new RecordingDataSource(null)));

        assertEquals(1, tracked.size());
        assertEquals(Uri.parse(SABR_URL), tracked.get(0).getUri());
    }

    /**
     * The response held more segments than it should have: the one asked for ahead would be loaded twice each time. Once isn't each time.
     */
    @Test
    public void responsesThatWerentNeededPauseThePrefetch() {
        SabrVodPrefetcher prefetcher = prefetcher(new RecordingFactory(new byte[1]), allocator());
        load(prefetcher.dataSourceFor(ITAG, 6, new PacedDataSource(8 * MB, 25)));
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 7, spec(), MB);
        prefetcher.dataSourceFor(ITAG, 8, new RecordingDataSource(null));
        assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));

        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 9, spec(), MB);
        prefetcher.dataSourceFor(ITAG, 9, new RecordingDataSource(null)); // read
        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 10, spec(), MB);
        prefetcher.dataSourceFor(ITAG, 11, new RecordingDataSource(null));
        assertTrue(prefetcher.isNeeded(30_000_000, 0, MB));

        prefetcher.prefetch(prefetcher.getGeneration(), ITAG, 12, spec(), MB);
        prefetcher.dataSourceFor(ITAG, 13, new RecordingDataSource(null));
        assertFalse(prefetcher.isNeeded(30_000_000, 0, MB));
    }

    /**
     * By the times of the index, and the player's next request gets its response
     */
    @Test
    public void theNextResponseIsAskedForWhileThePlayerLoadsOne() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3}).hold();
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 6); // Mbit/s, for a video of 4
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        assertTrue(factory.sources.isEmpty()); // the speed isn't known yet
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1, 2);
        load(loadingDataSource(first));

        MediaChunk second = nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first)); // segments 3 and 4

        assertEquals(1, factory.sources.size());
        assertEquals(4 * SEGMENT_MS, playerTimeMs(factory, 0)); // 5 and 6
        factory.release();
        factory.awaitClosed();
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 3, 4);
        load(loadingDataSource(second));
        MediaChunk third = nextChunk(source, 0, 4 * SEGMENT_MS * 1_000L, Arrays.asList(first, second));
        DataSource prefetched = loadingDataSource(third);
        prefetched.open(third.dataSpec);
        assertEquals(3, prefetched.read(new byte[16], 0, 16));
    }

    /**
     * Xu4QvXqRGh0, 2026-12-23: the first response after a start took 13 s for a segment of 5.7 s. Looked at only once it was loaded, the
     * next one was asked for as the playback stalled.
     */
    @Test
    public void theNextResponseIsAskedForWhileASlowFirstOneLoads() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3}).hold();
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 3); // Mbit/s, for a video of 4: 11 s for the two segments
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        DataSource dataSource = watchedDataSource(first);
        long startMs = SystemClock.elapsedRealtime();
        dataSource.open(first.dataSpec);
        byte[] buffer = new byte[65_536];
        int size = 0;

        while (factory.sources.isEmpty() && size < 2 * SEGMENT_BYTES) {
            size += dataSource.read(buffer, 0, buffer.length);

            if (size == buffer.length) {
                assertTrue(factory.sources.isEmpty());
                receiveHeader(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1); // its media is still to come
            }
        }

        long askedMs = SystemClock.elapsedRealtime() - startMs;
        assertTrue(String.valueOf(askedMs), askedMs >= 2_000 && askedMs < 3_000);
        assertEquals(1, factory.sources.size());
        // Its own second segment, to come at the same time: it isn't read past its first
        assertEquals(SEGMENT_MS, playerTimeMs(factory, 0));
        assertEquals(1, manifest.getSabrStream(C.TRACK_TYPE_VIDEO).getResponseLastSequenceNumber());
        factory.release();
    }

    /**
     * 0ptB7yhfDSU, 2026-12-24: the first response was asked for before the direct URL was known, and took 7 s for its second segment, whose
     * blocks were there after 3
     */
    @Test
    public void aFirstResponseEndsBeforeASegmentThatsReadByItsBlocks() throws Exception {
        SabrManifest manifest = manifest();
        manifest.setDirectUrls(new FakeUrls("https://rr1---sn-primary.googlevideo.com/videoplayback?itag=315"));
        SabrStream stream = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[1]), 60); // fast enough: nothing is asked for ahead
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, 5 * SEGMENT_BYTES));
        List<Runnable> tasks = new ArrayList<>();
        SabrCacheWarmer warmer = new SabrCacheWarmer(new RecordingFactory(new byte[1]), tasks::add);
        source.enableCacheWarming(warmer);
        warmer.onSlow();
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        DataSource dataSource = watchedDataSource(first);
        dataSource.open(first.dataSpec);
        byte[] buffer = new byte[65_536];
        dataSource.read(buffer, 0, buffer.length);
        receiveHeader(stream, 1); // its media is still to come
        advance(500);
        dataSource.read(buffer, 0, buffer.length);
        assertEquals(-1, stream.getResponseLastSequenceNumber());
        tasks.remove(0).run(); // the URL came: the blocks are asked for, none is there yet

        advance(500);
        dataSource.read(buffer, 0, buffer.length);

        assertEquals(1, stream.getResponseLastSequenceNumber());
    }

    /**
     * Its second segment comes already: the one after it is asked for, and it's read to its end
     */
    @Test
    public void aFirstResponseAtItsLastSegmentIsReadToItsEnd() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3}).hold();
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 3);
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        DataSource dataSource = watchedDataSource(first);
        dataSource.open(first.dataSpec);
        SabrStream stream = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        receiveHeader(stream, 1);
        dataSource.read(new byte[1], 0, 1);
        receiveHeader(stream, 2);
        byte[] buffer = new byte[65_536];

        while (factory.sources.isEmpty() && dataSource.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // read on
        }

        assertEquals(1, factory.sources.size());
        assertEquals(2 * SEGMENT_MS, playerTimeMs(factory, 0)); // 3 and 4
        assertEquals(-1, stream.getResponseLastSequenceNumber());
        factory.release();
    }

    /**
     * Its load, canceled, may still read on
     */
    @Test
    public void aChunkBeforeASeekAsksForNoMore() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3}).hold();
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 3);
        MediaChunk before = nextChunk(source, 0, 0, Collections.emptyList());
        DataSource dataSource = watchedDataSource(before);
        dataSource.open(before.dataSpec);
        receiveHeader(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1);

        nextChunk(source, 100_000_000, 100_000_000, Collections.emptyList());
        byte[] buffer = new byte[65_536];
        while (dataSource.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // read on
        }

        assertTrue(factory.sources.isEmpty());
        factory.release();
    }

    @Test
    public void nothingIsAskedForAheadOfAFastResponse() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();

        thirdChunk(source(manifest, factory, 12), manifest, factory, 0);

        assertTrue(factory.sources.isEmpty());
    }

    /**
     * The user's setting for little memory, e.g. 5 s: the player wouldn't load the next response either
     */
    @Test
    public void nothingIsAskedForPastThePlayersBuffer() throws Exception {
        DefaultSabrChunkSource.setBufferLimits(5_000, MAX_BUFFER_BYTES);
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();

        thirdChunk(source(manifest, factory, 3), manifest, factory, 0);

        assertTrue(factory.sources.isEmpty());
    }

    @Test
    public void aSeekDropsWhatsAskedForAhead() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 3);
        MediaChunk third = thirdChunk(source, manifest, factory, 0);
        assertTrue(loadingDataSource(third) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 5, 6);
        int asked = factory.sources.size();
        assertTrue(String.valueOf(asked), asked >= 2); // segments 5 and 6, 7 and 8

        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList()); // back to the start
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1, 2);
        load(loadingDataSource(first));
        MediaChunk second = nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first));

        assertFalse(loadingDataSource(second) instanceof SabrVodPrefetcher.PrefetchedDataSource);
        assertEquals(4 * SEGMENT_MS, playerTimeMs(factory, asked)); // 5 and 6 again
    }

    /**
     * Once a response came too slowly, the edge is asked to cache the next minute's segments (see SabrCacheWarmer)
     */
    @Test
    public void theEdgeIsAskedToCacheTheSegmentsAheadOfASlowResponse() throws Exception {
        RecordingFactory warmed = warm(5 * SEGMENT_BYTES);

        assertEquals(3 * SEGMENT_MS, playerTimeMs(warmed, 0));
        assertEquals(4 * SEGMENT_MS, playerTimeMs(warmed, 1));
        assertEquals(12, warmed.sources.size()); // the 15th begins at 58.4 s
        assertTrue(warmed.sources.get(0).isClosed);
    }

    /**
     * An uncached segment comes fast enough for it: the connection is the slow one, and has no room for more
     */
    @Test
    public void theEdgeIsntAskedToCacheALowBitratesSegments() throws Exception {
        assertTrue(warm(SEGMENT_BYTES).sources.isEmpty());
    }

    /**
     * @param bytes a segment's
     * @return what the edge was asked for once a response came at 3 Mbit/s
     */
    private static RecordingFactory warm(int bytes) throws Exception {
        RecordingFactory warmed = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[] {1, 2, 3}), 3);
        source.enableCacheWarming(new SabrCacheWarmer(warmed, Runnable::run));
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, bytes));
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1, 2);
        assertTrue(warmed.sources.isEmpty());
        load(loadingDataSource(first));

        nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first)); // from the third on, which it asks for itself

        return warmed;
    }

    /**
     * Its own response's first bytes take a second, the ones after it aren't known to be uncached before
     */
    @Test
    public void aSeeksSegmentsAreCachedFromTheSeekOn() throws Exception {
        RecordingFactory warmed = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[] {1, 2, 3}), 3);
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, 5 * SEGMENT_BYTES));
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        SabrCacheWarmer warmer = new SabrCacheWarmer(warmed, Runnable::run);
        source.enableCacheWarming(warmer);
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1, 2);
        load(loadingDataSource(first));
        nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first));
        advance(30_000); // answered at once, the first ones were taken for cached
        warmer.onSlow();
        int asked = warmed.sources.size();

        nextChunk(source, 50 * SEGMENT_MS * 1_000L, 50 * SEGMENT_MS * 1_000L, Collections.emptyList());

        assertTrue(warmed.sources.size() > asked);
        assertEquals(51 * SEGMENT_MS, playerTimeMs(warmed, asked));
    }

    /**
     * An uncached segment's first bytes took up to 4 s, and its speed is known a second later (2026-12-23): its blocks are asked for
     * once the start's request isn't answered in half a second
     */
    @Test
    public void aStartThatIsntAnsweredSoonIsHelped() throws Exception {
        RecordingFactory warmed = new RecordingFactory(new byte[1]);
        SabrManifest manifest = manifest();
        manifest.setDirectUrls(new FakeUrls("https://rr1---sn-primary.googlevideo.com/videoplayback?itag=315"));
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[1]), 30);
        source.enableCacheWarming(new SabrCacheWarmer(warmed, Runnable::run));
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, 5 * SEGMENT_BYTES)); // 20 Mbit/s

        watchedDataSource(nextChunk(source, 0, 0, Collections.emptyList())).open(spec());
        Thread.sleep(700);
        assertTrue(warmed.sources.isEmpty()); // answered

        CountDownLatch answer = new CountDownLatch(1);
        MediaChunk seek = nextChunk(source, 100_000_000, 100_000_000, Collections.emptyList());
        DataSource dataSource = setUpstream(watchedDataSource(seek), new RecordingDataSource(null) {
            @Override
            public long open(DataSpec dataSpec) {
                try {
                    answer.await();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return C.LENGTH_UNSET;
            }
        });
        Thread thread = new Thread(() -> {
            try {
                dataSource.open(spec());
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        thread.start();

        for (int i = 0; i < 300 && warmed.sources.isEmpty(); i++) {
            Thread.sleep(10);
        }

        long offset = 23L * 5 * SEGMENT_BYTES; // the segment of 95.9 s to 100.1 s
        assertEquals("range=" + offset + "-" + offset, warmed.sources.get(0).dataSpec.uri.toString().split("&")[1]);
        answer.countDown();
        thread.join();
    }

    /**
     * Bd8Fu_uDBk0, 2026-12-23: the start was moved to its URL's second server for a slow answer, which fetches what it hasn't cached at 19
     * to 34 Mbit/s in all, and the playback stalled. The first one had the segments seconds later, asked for by their blocks.
     */
    @Test
    public void aStreamGoesBackToTheServerThatHasItsSegments() throws Exception {
        RecordingFactory warmed = new RecordingFactory(new byte[1]);
        SabrManifest manifest = manifest(SABR_URL + "&fvip=2&mn=sn-primary,sn-other");
        manifest.setDirectUrls(new FakeUrls("https://rr1---sn-primary.googlevideo.com/videoplayback?itag=315"));
        SabrStream stream = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        assertTrue(manifest.maybeUseNextCdn(stream.getUrl()));
        assertEquals("r2---sn-other.googlevideo.com", GoogleVideoHosts.getHost(stream.getUrl()));
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[1]), 3);
        source.enableCacheWarming(new SabrCacheWarmer(warmed, Runnable::run));
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, 5 * SEGMENT_BYTES));
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        assertEquals("r2---sn-other.googlevideo.com", first.dataSpec.uri.getHost());
        DataSource dataSource = watchedDataSource(first);
        dataSource.open(first.dataSpec);
        byte[] buffer = new byte[65_536];
        dataSource.read(buffer, 0, buffer.length);
        receiveHeader(stream, 1);

        try {
            for (boolean isWarmed = false; dataSource.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT; ) {
                if (!isWarmed && !warmed.sources.isEmpty()) {
                    isWarmed = true;

                    try {
                        Thread.sleep(1_200); // it hangs for a moment more
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt(); // left
                    }
                }
            }
            fail();
        } catch (HttpDataSourceException e) {
            String message = e.getCause().getMessage();
            assertTrue(message, message.startsWith("segment 1: ") && message.endsWith(" KB read, 10240 there (r2---sn-other.googlevideo.com)"));
            assertFalse(e.getCause() instanceof SocketTimeoutException); // it would leave the server it goes back to
        }

        assertEquals("rr1---sn-primary.googlevideo.com", GoogleVideoHosts.getHost(stream.getUrl()));
        assertFalse(GoogleVideoHosts.isNetworkFailed(stream.getUrl())); // the next videos may use it
        MediaChunk rest = nextChunk(source, 0, 1_000_000, Collections.singletonList(first));
        assertEquals("rr1---sn-primary.googlevideo.com", rest.dataSpec.uri.getHost());
    }

    /**
     * Neither server has it whole: it's read by its blocks, from whichever has each first (see SabrDirectSegment)
     */
    @Test
    public void aSegmentOnItsWayToTheServersIsReadBlockByBlock() throws Exception {
        SabrManifest manifest = manifest();
        manifest.setDirectUrls(new FakeUrls("https://rr1---sn-primary.googlevideo.com/videoplayback?itag=315"));
        DefaultSabrChunkSource source = source(manifest, new RecordingFactory(new byte[1]), 3);
        List<Runnable> tasks = new ArrayList<>();
        source.enableCacheWarming(new SabrCacheWarmer(new RecordingFactory(new byte[1]), tasks::add));
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, 5 * SEGMENT_BYTES));
        MediaChunk first = nextChunk(source, 0, 0, Collections.emptyList());
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 1, 2);
        load(loadingDataSource(first));
        MediaChunk second = nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first));
        assertFalse(getField(loadingDataSource(second), "upstream") instanceof SabrDirectSegment); // not asked for yet
        tasks.remove(0).run(); // the URL came, no block yet

        MediaChunk third = nextChunk(source, 0, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first));

        assertTrue(getField(loadingDataSource(third), "upstream") instanceof SabrDirectSegment);
        MediaHeader header = (MediaHeader) getField(getField(loadingDataSource(third), "upstream"), "header");
        assertEquals(3, header.getSequenceNumber());
        assertEquals(2 * SEGMENT_MS, header.getStartMs());
        assertEquals(SEGMENT_MS, header.getDurationMs());
        assertEquals(2L * 5 * SEGMENT_BYTES, header.getStartRange());
        assertEquals(5 * SEGMENT_BYTES, header.getContentLength());
    }

    /**
     * Of 12 videos never watched before, 2026-12-23: the init segment was up to 5 s sooner on the server that wasn't asked. A first try, or
     * the load itself, waits on its thread: it's interrupted, and the load goes on.
     */
    @Test
    public void aHeldInitRequestIsLeftForTheServerThatHasIt() throws Exception {
        String url = SABR_URL + "&fvip=2&mh=ab&mn=sn-primary,sn-other&lsparams=mn,mh&lsig=x";
        SabrManifest manifest = manifest(url);
        manifest.setDirectUrls(new FakeUrls("https://rr1---sn-primary.googlevideo.com/videoplayback?itag=315&fvip=2&mn=sn-primary,sn-other"
                + "&lsparams=mn&lsig=y"));
        HeldDataSource held = new HeldDataSource();
        DefaultSabrChunkSource source = new DefaultSabrChunkSource(
                new LoaderErrorThrower.Dummy(), manifest, 0, new int[] {0},
                new FixedTrackSelection(new TrackGroup(manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format), 0),
                C.TRACK_TYPE_VIDEO, held, 0, 1, false, Collections.emptyList(), null);
        source.enableVodPrefetch(new RecordingFactory(new byte[1]), null, dataSource -> dataSource, allocator());
        List<String> asked = Collections.synchronizedList(new ArrayList<>());
        source.enableCacheWarming(new SabrCacheWarmer(() -> new RecordingDataSource(new byte[1]) {
            @Override
            public long open(DataSpec dataSpec) throws IOException {
                asked.add(dataSpec.uri.toString());

                if (dataSpec.uri.getHost().startsWith("rr1")) {
                    throw new IOException("timeout");
                }

                return super.open(dataSpec);
            }
        }, Runnable::run));
        nextChunk(source, 100_000_000, 100_000_000, Collections.emptyList()); // where the playback begins
        Chunk init = source.newInitializationChunk(source.representationHolders[0], held,
                manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format, 0, null, null, null);
        Field field = Chunk.class.getDeclaredField("dataSource");
        field.setAccessible(true);
        DataSource dataSource = (DataSource) field.get(init);
        new Thread(() -> {
            held.awaitOpening();
            held.nextHost.onBodyHeld();
        }).start();
        dataSource.open(init.dataSpec);

        assertFalse(Thread.currentThread().isInterrupted());
        assertEquals(Collections.singletonList("rr1---sn-primary.googlevideo.com"), held.hosts);
        assertTrue(getField(getField(dataSource, "dataSource"), "upstream") instanceof SabrDirectSegment);
        MediaHeader header = (MediaHeader) getField(getField(getField(dataSource, "dataSource"), "upstream"), "header");
        assertTrue(header.getIsInitSeg());
        assertEquals(1, header.getContentLength());
        assertTrue(asked.toString(), asked.contains("https://r2---sn-other.googlevideo.com/videoplayback?itag=315&fvip=2&mh=ab&mn=sn-primary,"
                + "sn-other&lsparams=mn,mh&lsig=x&fallback_count=1&range=0-0"));
        assertEquals(3, asked.size()); // the first server's once more, in the middle of the video nothing after it
    }

    /**
     * Its request is held till the load's thread is interrupted
     */
    private static final class HeldDataSource extends RecordingDataSource implements SabrNextHost.Receiver {
        final List<String> hosts = Collections.synchronizedList(new ArrayList<>());
        private final CountDownLatch opening = new CountDownLatch(1);
        volatile SabrNextHost nextHost;

        HeldDataSource() {
            super(new byte[1]);
        }

        void awaitOpening() {
            try {
                opening.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            hosts.add(dataSpec.uri.getHost());
            opening.countDown();

            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); // as the app's (see SabrInitRetryDataSource)
            }

            throw new InterruptedIOException();
        }

        @Override
        public void setNextHost(@Nullable SabrNextHost nextHost) {
            this.nextHost = nextHost;
        }
    }

    @Test
    public void theEndOfThePlaybackDropsWhatsAskedForAhead() throws Exception {
        RecordingFactory factory = new RecordingFactory(new byte[] {1, 2, 3});
        SabrManifest manifest = manifest();
        DefaultSabrChunkSource source = source(manifest, factory, 3);
        MediaChunk third = thirdChunk(source, manifest, factory, 0);
        assertTrue(factory.sources.size() >= 2); // segments 7 and 8 too
        receive(manifest.getSabrStream(C.TRACK_TYPE_VIDEO), 5, 6);

        source.release();

        MediaChunk next = nextChunk(source, 0, 6 * SEGMENT_MS * 1_000L, Collections.singletonList(third));
        assertFalse(loadingDataSource(next) instanceof SabrVodPrefetcher.PrefetchedDataSource);
    }

    /**
     * Loads two responses after a start, two segments each: the speed is known then
     */
    private static MediaChunk thirdChunk(DefaultSabrChunkSource source, SabrManifest manifest, RecordingFactory factory,
                                         long playbackPositionUs) throws Exception {
        SabrStream stream = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        MediaChunk first = nextChunk(source, playbackPositionUs, 0, Collections.emptyList());
        receive(stream, 1, 2);
        load(loadingDataSource(first));
        MediaChunk second = nextChunk(source, playbackPositionUs, 2 * SEGMENT_MS * 1_000L, Collections.singletonList(first));
        factory.awaitClosed(); // what's asked for ahead by now would else load at the same time, or not
        receive(stream, 3, 4);
        load(loadingDataSource(second));

        return nextChunk(source, playbackPositionUs, 4 * SEGMENT_MS * 1_000L, Arrays.asList(first, second));
    }

    /**
     * Responses that load at the same time, for 8 s
     *
     * @param mbits each one's speed
     */
    private static void load(SabrVodPrefetcher.Speed speed, int mbits, int count) {
        for (int i = 0; i < count; i++) {
            speed.onStart();
        }
        for (int ms = 0; ms < 8_000; ms += 100) {
            advance(100);
            for (int i = 0; i < count; i++) {
                speed.onRead(mbits * 100_000 / 8);
            }
        }
        for (int i = 0; i < count; i++) {
            speed.onEnd();
        }
    }

    private static int load(DataSource dataSource) {
        try {
            dataSource.open(spec());
            byte[] buffer = new byte[MB / 2];
            int size = 0;
            for (int read; (read = dataSource.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT; ) {
                size += read;
            }
            dataSource.close();
            return size;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void readAll(DataSource dataSource, int bytes) throws IOException {
        byte[] buffer = new byte[bytes];
        for (int size = 0; size < bytes; ) {
            size += dataSource.read(buffer, 0, bytes - size);
        }
    }

    private static boolean isPrefetchNeeded(SabrVodPrefetcher.Speed speed, long videoBitrate, long bufferedUs) {
        return speed.getResponseCount(videoBitrate, bufferedUs) > 1;
    }

    private static DefaultAllocator allocator() {
        return new DefaultAllocator(true, 65_536);
    }

    private static SabrVodPrefetcher prefetcher(DataSource.Factory factory, DefaultAllocator allocator) {
        return new SabrVodPrefetcher(factory, null, dataSource -> dataSource, allocator, MAX_BUFFER_BYTES);
    }

    private static SabrVodPrefetcher.Fetch fetch(DefaultAllocator allocator, SabrVodPrefetcher.Speed speed) {
        return new SabrVodPrefetcher.Fetch(7, MB, spec(), allocator, speed, fetch -> true);
    }

    private static DataSource prefetched(SabrVodPrefetcher.Fetch fetch, DataSource upstream) {
        return new SabrVodPrefetcher.PrefetchedDataSource(fetch, dataSource -> dataSource, upstream);
    }

    private static void awaitAllocated(DefaultAllocator allocator, int bytes) throws Exception {
        for (int i = 0; i < 500 && allocator.getTotalBytesAllocated() < bytes; i++) {
            Thread.sleep(10);
        }
        assertEquals(bytes, allocator.getTotalBytesAllocated());
    }

    private static void awaitWaiting(Thread thread) throws Exception {
        for (int i = 0; i < 500 && thread.getState() != Thread.State.TIMED_WAITING; i++) {
            Thread.sleep(10);
        }
        assertEquals(Thread.State.TIMED_WAITING, thread.getState());
    }

    private static void advance(long ms) {
        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + ms);
    }

    private static ChunkIndex index(int segments, int segmentMs, int bytes) {
        int[] sizes = new int[segments];
        long[] offsets = new long[segments];
        long[] durationsUs = new long[segments];
        long[] timesUs = new long[segments];
        for (int i = 0; i < segments; i++) {
            sizes[i] = bytes;
            offsets[i] = (long) i * bytes;
            durationsUs[i] = segmentMs * 1_000L;
            timesUs[i] = i * segmentMs * 1_000L;
        }
        return new ChunkIndex(sizes, offsets, durationsUs, timesUs);
    }

    private static long playerTimeMs(RecordingFactory factory, int i) throws Exception {
        RecordingDataSource source = factory.sources.get(i);
        for (int k = 0; k < 200 && source.dataSpec == null; k++) { // opened on the prefetch's thread
            Thread.sleep(10);
        }
        return VideoPlaybackAbrRequest.parseFrom(source.dataSpec.httpBody).getClientAbrState().getPlayerTimeMs();
    }

    /**
     * What the chunk loads from
     */
    private static DataSource loadingDataSource(Chunk chunk) throws Exception {
        return (DataSource) getField(watchedDataSource(chunk), "upstream");
    }

    /**
     * The one around it that asks for more while it's read
     */
    private static DataSource watchedDataSource(Chunk chunk) throws Exception {
        Field field = Chunk.class.getDeclaredField("dataSource");
        field.setAccessible(true);
        DataSource dataSource = (DataSource) getField(field.get(chunk), "dataSource"); // within the chunk's StatsDataSource
        assertTrue(dataSource instanceof SabrLivePrefetcher.FirstSegmentDataSource);
        return dataSource;
    }

    /**
     * The chunk's requests are answered by it
     */
    private static DataSource setUpstream(DataSource watched, DataSource upstream) throws Exception {
        Field check = watched.getClass().getDeclaredField("check");
        check.setAccessible(true);
        return new SabrLivePrefetcher.FirstSegmentDataSource(upstream,
                (SabrLivePrefetcher.FirstSegmentDataSource.Check) check.get(watched));
    }

    private static final class FakeUrls implements SabrDirectUrls {
        private final String url;

        FakeUrls(String url) {
            this.url = url;
        }

        @Override
        public String getUrl(int itag, long lastModified, @Nullable String xtags) {
            assertEquals(ITAG, itag);
            return url;
        }

        @Override
        public long getInitBytes(int itag, long lastModified, @Nullable String xtags) {
            return 1;
        }

        @Override
        public void onRefused(String url) {
            throw new AssertionError();
        }
    }

    private static Object getField(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static MediaChunk nextChunk(DefaultSabrChunkSource source, long playbackPositionUs, long loadPositionUs,
                                        List<MediaChunk> queue) {
        ChunkHolder out = new ChunkHolder();
        source.getNextChunk(playbackPositionUs, loadPositionUs, queue, out);
        return (MediaChunk) out.chunk;
    }

    /**
     * The stream receives a response up to the first bytes of the segment
     */
    private static void receiveHeader(SabrStream sabrStream, int sequence) throws Exception {
        receive(sabrStream, false, sequence);
    }

    /**
     * The stream receives a response with these segments
     */
    private static void receive(SabrStream sabrStream, int... sequences) throws Exception {
        receive(sabrStream, true, sequences);
    }

    private static void receive(SabrStream sabrStream, boolean isEnded, int... sequences) throws Exception {
        FormatId formatId = FormatId.newBuilder().setItag(ITAG).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part(out, UMPPartId.FORMAT_INITIALIZATION_METADATA, FormatInitializationMetadata.newBuilder()
                .setFormatId(formatId).setMimeType("video/webm; codecs=\"vp9\"").build().toByteArray());
        for (int i = 0; i < sequences.length; i++) {
            part(out, UMPPartId.MEDIA_HEADER, MediaHeader.newBuilder().setHeaderId(i).setItag(ITAG).setFormatId(formatId)
                    .setSequenceNumber(sequences[i]).setStartMs((sequences[i] - 1) * SEGMENT_MS).setDurationMs(SEGMENT_MS)
                    .build().toByteArray());
            part(out, UMPPartId.MEDIA, new byte[] {(byte) i, 7, 7});
            if (isEnded) {
                part(out, UMPPartId.MEDIA_END, new byte[] {(byte) i});
            }
        }

        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(out.toByteArray()).build());
        byte[] buffer = new byte[16];
        while (input.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // the segments' media
        }
    }

    private static void part(ByteArrayOutputStream out, int partId, byte[] payload) throws Exception {
        out.write(partId);
        out.write(payload.length);
        out.write(payload);
    }

    private static SabrManifest manifest() {
        return manifest(SABR_URL);
    }

    private static SabrManifest manifest(String sabrUrl) {
        Format video = Format.createVideoContainerFormat(String.valueOf(ITAG), null, MimeTypes.VIDEO_WEBM, MimeTypes.VIDEO_VP9, null,
                null, 4_000_000, 3_840, 2_160, 60, null, 0, 0, false, C.TIME_UNSET);
        Representation representation = Representation.newInstance(video, sabrUrl,
                new SegmentTemplate(null, 1, 0, 0, C.INDEX_UNSET, 5_000_000L, null, null, null));
        Period period = new Period("test", 0,
                Collections.singletonList(new AdaptationSet(0, C.TRACK_TYPE_VIDEO, Collections.singletonList(representation))));
        return new SabrManifest(
                C.TIME_UNSET, 100L * SEGMENT_MS, 1_500, false,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                Collections.singletonList(period), sabrUrl, "", null, "test",
                ClientInfo.getDefaultInstance(), null, -1);
    }

    /**
     * @param mbits how fast the player's own requests are answered: two segments each
     */
    private static DefaultSabrChunkSource source(SabrManifest manifest, RecordingFactory factory, int mbits) {
        AdaptationSet adaptationSet = manifest.getPeriod(0).adaptationSets.get(0);
        DefaultSabrChunkSource source = new DefaultSabrChunkSource(
                new LoaderErrorThrower.Dummy(), manifest, 0, new int[] {0},
                new FixedTrackSelection(new TrackGroup(adaptationSet.representations.get(0).format), 0), C.TRACK_TYPE_VIDEO,
                new PacedDataSource(2 * SEGMENT_BYTES, mbits), 0, 1, false, Collections.emptyList(), null);
        source.enableVodPrefetch(factory, null, dataSource -> dataSource, allocator());
        source.representationHolders[0].extractorWrapper.seekMap(index(100, SEGMENT_MS, SEGMENT_BYTES)); // the init segment came
        return source;
    }

    private static DataSpec spec() {
        return new DataSpec(Uri.parse(SABR_URL));
    }

    /**
     * Its sources answer with the response, or fail for none
     */
    private static final class RecordingFactory implements DataSource.Factory {
        @Nullable private final byte[] response;
        final List<RecordingDataSource> sources = Collections.synchronizedList(new ArrayList<>());
        private CountDownLatch held = new CountDownLatch(0);

        RecordingFactory(@Nullable byte[] response) {
            this.response = response;
        }

        @Override
        public DataSource createDataSource() {
            CountDownLatch held = this.held;
            RecordingDataSource source = new RecordingDataSource(response) {
                @Override
                public int read(byte[] buffer, int offset, int readLength) {
                    try {
                        held.await();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    return super.read(buffer, offset, readLength);
                }
            };
            sources.add(source);
            return source;
        }

        /**
         * Its responses don't come till they're released
         */
        RecordingFactory hold() {
            held = new CountDownLatch(1);
            return this;
        }

        void release() {
            held.countDown();
        }

        void awaitClosed() throws Exception {
            for (RecordingDataSource source : new ArrayList<>(sources)) {
                for (int i = 0; i < 500 && !source.isClosed; i++) {
                    Thread.sleep(10);
                }
                assertTrue(source.isClosed);
            }
        }
    }

    private static class RecordingDataSource implements DataSource {
        @Nullable private final byte[] response;
        volatile int opened;
        volatile boolean isClosed;
        @Nullable volatile DataSpec dataSpec;
        private int position;

        RecordingDataSource(@Nullable byte[] response) {
            this.response = response;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            this.dataSpec = dataSpec;
            opened++;
            if (response == null) {
                throw new IOException("test");
            }
            position = 0;
            return response.length;
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) {
            if (response == null || position >= response.length) {
                return C.RESULT_END_OF_INPUT;
            }
            int length = Math.min(readLength, response.length - position);
            System.arraycopy(response, position, buffer, offset, length);
            position += length;
            return length;
        }

        @Nullable
        @Override
        public Uri getUri() {
            DataSpec dataSpec = this.dataSpec;
            return dataSpec != null ? dataSpec.uri : null;
        }

        @Override
        public void close() {
            isClosed = true;
        }
    }

    /**
     * Its response takes its time
     */
    private static final class PacedDataSource extends RecordingDataSource {
        private final int mbits;

        PacedDataSource(int bytes, int mbits) {
            super(new byte[bytes]);
            this.mbits = mbits;
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) {
            int read = super.read(buffer, offset, readLength);
            if (read > 0) {
                advance(read * 8L / (mbits * 1_000L));
            }
            return read;
        }
    }
}
