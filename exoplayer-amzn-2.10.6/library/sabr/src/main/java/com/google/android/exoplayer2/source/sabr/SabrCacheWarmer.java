package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.extractor.ChunkIndex;
import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Has YouTube's edges fetch a track of a rarely watched video into their caches before the player asks for it. An edge fetches what it
 * hasn't cached a block of 2 MiB at a time, 0.5 to 2 s each, 5 to 9 s of a video nobody watched lately, as a response is sent: 10 to
 * 20 Mbit/s, where a cached one comes as fast as the connection goes (see SabrVodPrefetcher, yuliskov/SmartTube #6700). Asked for a byte
 * of each block, by the format's direct URL (see SabrDirectUrls), it fetches the blocks at the same time: 80 to 550 Mbit/s of them
 * (2026-12-23).<br/>
 * Of both servers the video's URLs name. Now and then a block takes one of them far longer: at a 99th percentile of 2.4 to 15 s on the
 * first, 1 to 27 s on the second, by the video, and 1 to 2.6 s on whichever has it sooner. The first one sends some videos on to the second.
 * Of 12 videos never watched before, the first 12 s were there within 2.3 s for 8 and within 10 s for 11 of them on either server, and
 * for 6 on the first alone, however long. Asking the same server again doesn't help: both requests are answered at once. What's needed
 * soon is asked of both, the rest of the one that answers sooner. A segment one of them has is loaded from it (see #getServer), and one
 * that's needed before is read block by block, from whichever has it (see SabrDirectSegment).<br/>
 * Without a direct URL that does, a segment is asked for as the player does, and the request ended at its first byte: the edge goes on
 * fetching it to its end, for nobody, as slowly as it would have sent it.<br/>
 * Only once an answer came slowly, and from then on.
 */
final class SabrCacheWarmer implements SabrDirectSegment.Pieces {
    private static final String TAG = SabrCacheWarmer.class.getSimpleName();
    /**
     * How far past the playback position the segments are asked for: the biggest seen (104 MB) takes the edge about 50 s to send
     */
    private static final long AHEAD_US = 60_000_000;
    /**
     * A segment that begins sooner than this after the playback position, and that no server has yet, is asked for of both
     */
    private static final long BOTH_US = 20_000_000;
    @VisibleForTesting
    static final int BLOCK_BYTES = 2 * 1024 * 1024;
    /**
     * An answer that takes this long to begin is likely of something uncached: 0.5 to 9 s, a cached one's 20 to 180 ms
     */
    static final long SLOW_ANSWER_MS = 500;
    /**
     * When no answer was slow, of all the first ones, the segments were cached already, and a slow response is of a slow connection for
     * CACHED_MS. Told by so many whole segments, asked for at the same time: a segment begins in the last block of the one before it,
     * so asked for one after the other they're all answered at once.
     */
    private static final int JUDGED_SEGMENTS = 3;
    private static final long CACHED_MS = 30_000;
    /**
     * Blocks asked for at a time, of each server. Each takes its time however many are: the next 20 s were there in 6.8 s on average by
     * 12 at a time, in 4.2 s by 32 and in 2.9 s by 64 (2026-12-23). FIX: half as many on a box of 4 cores or fewer, each a connection
     * and a thread of its own: with 80 of them a 4K60 HDR start dropped 160 frames, 0 to 15 in ten starts of the same video on the same
     * box without them (FBX0CWS2 #1), and with 49 another dropped 31 of its first 81 (10J0G11F #1).
     */
    private static final int BLOCK_THREADS = Runtime.getRuntime().availableProcessors() <= 4 ? 16 : 32;
    /**
     * Both servers' blocks, the direct URLs and the segments asked for without one
     */
    private static final int THREADS = 2 * BLOCK_THREADS + 16;
    /**
     * While they're held (see #holdFor), the blocks of the segments that begin this soon after the playback position are asked for all
     * the same: the player may run out of them
     */
    private static final long NEEDED_US = 10_000_000;
    /**
     * After so many blocks in a row with no answer, a server isn't asked for them. Nor after so many it sent on to the other: it keeps
     * none of a video few people watched.
     */
    private static final int MAX_FAILURES = 20;
    private static final int MAX_REDIRECTS = 4;
    /**
     * A segment read block by block is asked for so much at a time at most: the answer to a longer range comes at the video's pace, 40 to
     * 80 Mbit/s, one to 2 MiB at 220 and to 8 MiB at 400 (2026-12-23)
     */
    private static final long MAX_PIECE_BYTES = 8 * 1024 * 1024;
    /**
     * And waits so long for its next one
     */
    private static final long PIECE_WAIT_MS = 15_000;
    /**
     * A server's speed is known after so many blocks
     */
    private static final int MIN_MEASURED = 8;
    /**
     * The direct URL: not asked for yet, asked for, known, none that does
     */
    private static final int URL_UNKNOWN = 0;
    private static final int URL_ASKED = 1;
    private static final int URL_KNOWN = 2;
    private static final int URL_NONE = 3;
    /**
     * Of a refused URL, the next one is of another answer (see SabrDirectUrls#onRefused)
     */
    private static final int MAX_URLS = 3;
    /**
     * The stream changes its server so often for a segment at most: one that sent it elsewhere with no media each time would keep it from
     * loading. Often it does with the media, for the next request (fEpo5g44RlY, 2026-12-23: after most responses).
     */
    private static final int MAX_MOVES = 3;
    private static final int MAX_LEAVES = 2;
    /**
     * See #holdFor
     */
    private static volatile long sHeldUntilMs;
    private static final Executor sExecutor = createExecutor();
    private static final ScheduledExecutorService sTimer = createTimer();
    private final DataSource.Factory dataSourceFactory;
    private final Executor executor;
    /**
     * The ones that are asked for blocks: the first is the one the stream asked as the URL came. None while it isn't known.
     */
    private final List<Server> servers = new ArrayList<>();
    @Nullable private FormatId formatId;
    private int urlState = URL_UNKNOWN;
    private int urlCount;
    /**
     * What it's of (see #findUrl)
     */
    private Servers streamServers;
    /**
     * Of the file's init segment and index (see SabrDirectUrls#getInitBytes), -1 for not known
     */
    private long initBytes = -1;
    /**
     * Where the last segment begins that couldn't be read by its pieces (see #onFailed), -1 for none
     */
    private long unreadableOffset = -1;
    /**
     * How much of the file's beginning is needed: its init segment, and the media after it for a start there (see #prepare)
     */
    private long headBytes;
    /**
     * The first block that isn't needed soon (see NEEDED_US): all are while it isn't known where the playback is
     */
    private int heldBlock = Integer.MAX_VALUE;
    private boolean isResumePosted;
    /**
     * What was asked for last (see #warm)
     */
    @Nullable private Runnable askForMore;
    /**
     * By their number in the format's index, the segments asked for without a direct URL, of which server: another has a cache of its own
     */
    private final BitSet askedSegments = new BitSet();
    @Nullable private String segmentsHost;
    private volatile boolean isHeld;
    private boolean isUncached;
    /**
     * They weren't cached before they were asked for: the video's next ones aren't either
     */
    private boolean isSure;
    private long cachedUntilMs;
    /**
     * The segment the stream changed its server for last, and how often it did
     */
    private int movedSegmentIndex = -1;
    private int moveCount;
    /**
     * The one a response was left for last, and how often
     */
    private int leftSegmentIndex = -1;
    private int leaveCount;
    private volatile boolean isReleased;

    interface Servers {
        /**
         * The direct URL on each server the stream can ask (see SabrManifest#toHosts)
         */
        List<String> toServers(String directUrl);
    }

    /**
     * The video's stream
     */
    interface Stream extends Servers {
        /**
         * The server it asks now
         */
        @Nullable
        String getHost();

        /**
         * The player's own kind of request for a segment, null when none can be made yet
         */
        @Nullable
        DataSpec createRequest(int segmentIndex);
    }

    /**
     * The answer came from another server
     */
    private static final class RedirectedException extends IOException {
        RedirectedException(String host) {
            super("sent on to " + host);
        }
    }

    private static final class Server {
        /**
         * As it was given (see SabrDirectUrls#getUrl), and on this server
         */
        final String directUrl;
        final String url;
        final String host;
        /**
         * By their number in the file: the blocks it was asked for, but the ones given up, and the ones it has
         */
        final BitSet asked = new BitSet();
        final BitSet cached = new BitSet();
        /**
         * To be asked for, in the file's order
         */
        final PriorityQueue<Integer> queue = new PriorityQueue<>();
        /**
         * The ones that weren't answered in time: the edge has it by the next time, likely. After that they're given up.
         */
        final BitSet failed = new BitSet();
        int workerCount;
        /**
         * Of the workers, the ones that didn't take a block yet
         */
        int startingCount;
        int answerCount;
        /**
         * How long its last answers took, the older the less they count
         */
        double waitMs;
        int failureCount;
        int redirectCount;
        /**
         * How many of its pieces broke off (see #onBroken)
         */
        int brokenCount;

        Server(String directUrl, String url, String host) {
            this.directUrl = directUrl;
            this.url = url;
            this.host = host;
        }

        void ask(long startOffset, long endOffset) {
            for (int block = toBlock(startOffset); block <= toBlock(endOffset - 1); block++) {
                if (!asked.get(block) && !failed.get(block)) {
                    asked.set(block);
                    queue.add(block);
                }
            }
        }

        /**
         * It isn't asked for it again: nobody waits for it (see #isOnItsWay)
         */
        void giveUp(int block) {
            asked.clear(block);
            failed.set(block);
        }

        boolean has(long startOffset, long endOffset) {
            return cached.nextClearBit(toBlock(startOffset)) > toBlock(endOffset - 1);
        }

        /**
         * What isn't among these is asked for when it is. The init segment's always is.
         */
        void dropOutside(long startOffset, long endOffset) {
            for (Iterator<Integer> it = queue.iterator(); it.hasNext(); ) {
                int block = it.next();

                if (block != 0 && (block < toBlock(startOffset) || block > toBlock(endOffset - 1))) {
                    asked.clear(block);
                    failed.clear(block);
                    it.remove();
                }
            }
        }

        void addWait(long waitMs) {
            this.waitMs = answerCount == 0 ? waitMs : this.waitMs * 0.9 + waitMs * 0.1;
            answerCount++;
        }

        /**
         * How fast it is is known, or won't be by what it's asked for now
         */
        boolean isMeasured() {
            return answerCount >= MIN_MEASURED || !(asked.isEmpty() && failed.isEmpty()) && isIdle();
        }

        boolean isIdle() {
            return queue.isEmpty() && workerCount == 0;
        }
    }

    private static int toBlock(long offset) {
        return (int) (offset / BLOCK_BYTES);
    }

    SabrCacheWarmer(DataSource.Factory dataSourceFactory) {
        this(dataSourceFactory, sExecutor);
    }

    @VisibleForTesting
    SabrCacheWarmer(DataSource.Factory dataSourceFactory, Executor executor) {
        this.dataSourceFactory = dataSourceFactory;
        this.executor = executor;
    }

    /**
     * FIX: the picture starts or catches up now: the blocks not needed soon wait till it does. A new connection's handshake each, they
     * took the CPU from the decoder and the playback thread (FBX0CWS2 #1, #2: the decoder starved with 15 s buffered, the playback thread
     * held for 380 ms).
     */
    static void holdFor(long ms) {
        sHeldUntilMs = Math.max(sHeldUntilMs, SystemClock.elapsedRealtime() + ms);
    }

    /**
     * An answer came too slowly for the video (see SabrVodPrefetcher#isSlow), or is held
     */
    synchronized void onSlow() {
        if (!isUncached && SystemClock.elapsedRealtime() >= cachedUntilMs) {
            Log.d(TAG, "The segments aren't cached");
            isUncached = true;
            isSure = false;
        }
    }

    synchronized boolean isUncached() {
        return isUncached;
    }

    /**
     * A server held an answer of the track (see SabrNextHost#onBodyHeld): it hadn't cached it, whatever the connection and the bitrate
     */
    void onHeld() {
        isHeld = true;
    }

    boolean isHeld() {
        return isHeld;
    }

    /**
     * The track's init segment is slow to come: it's asked for of both servers, and the media after it for a start there
     *
     * @param headBytes how much of the file's beginning is needed
     */
    synchronized void prepare(Servers servers, FormatId formatId, long headBytes, @Nullable SabrDirectUrls directUrls) {
        if (directUrls == null || isReleased) {
            return;
        }

        setFormat(formatId);
        this.headBytes = Math.max(this.headBytes, headBytes);

        if (urlState == URL_UNKNOWN) {
            findUrl(servers, directUrls);
        } else if (urlState == URL_KNOWN) {
            askForHead(directUrls);
        }
    }

    /**
     * Asks for the segments from the one given on that weren't yet
     *
     * @param formatId of the format the index is of
     * @param firstIndex the player's own, loading or about to
     */
    synchronized void warm(Stream stream, FormatId formatId, ChunkIndex index, int firstIndex, long playbackPositionUs,
                           @Nullable SabrDirectUrls directUrls) {
        if (!isUncached || isReleased) {
            return;
        }

        setFormat(formatId);

        if (directUrls == null) {
            urlState = URL_NONE;
        }

        if (urlState == URL_NONE) {
            askForSegments(stream, firstIndex, getEndIndex(index, firstIndex, playbackPositionUs));
            return;
        }

        // Once the URL is known, and how fast the servers are, more is asked for at once: not only when the player looks again
        askForMore = () -> askForBlocks(index, firstIndex, playbackPositionUs, directUrls);

        if (urlState == URL_UNKNOWN) {
            findUrl(stream, directUrls);
        } else if (urlState == URL_KNOWN) {
            askForMore.run();
        }
    }

    private static int getEndIndex(ChunkIndex index, int firstIndex, long playbackPositionUs) {
        int endIndex = firstIndex;

        while (endIndex < index.length && index.timesUs[endIndex] < playbackPositionUs + AHEAD_US) {
            endIndex++;
        }

        return endIndex;
    }

    private void askForHead(SabrDirectUrls directUrls) {
        for (Server server : servers) {
            server.ask(0, headBytes);
        }

        startWorkers(directUrls);
    }

    private void askForBlocks(ChunkIndex index, int firstIndex, long playbackPositionUs, SabrDirectUrls directUrls) {
        int endIndex = getEndIndex(index, firstIndex, playbackPositionUs);

        if (endIndex == firstIndex) {
            return;
        }

        int neededIndex = firstIndex;

        while (neededIndex < endIndex && index.timesUs[neededIndex] < playbackPositionUs + NEEDED_US) {
            neededIndex++;
        }

        heldBlock = neededIndex > firstIndex ? toBlock(getEndOffset(index, neededIndex - 1) - 1) + 1 : toBlock(index.offsets[firstIndex]);

        for (Server server : servers) {
            server.dropOutside(index.offsets[firstIndex], getEndOffset(index, endIndex - 1)); // of before a seek
        }

        Server faster = getFaster(); // the segments further ahead wait till it's known

        for (int i = firstIndex; i < endIndex; i++) {
            if (isCached(index, i)) {
                continue;
            }

            boolean isForBoth = index.timesUs[i] < playbackPositionUs + BOTH_US;

            for (Server server : servers) {
                if (isForBoth || server == faster) {
                    server.ask(index.offsets[i], getEndOffset(index, i));
                }
            }
        }

        startWorkers(directUrls);
    }

    private static long getEndOffset(ChunkIndex index, int segmentIndex) {
        return index.offsets[segmentIndex] + index.sizes[segmentIndex];
    }

    /**
     * The one whose answers come sooner, null till that's known
     */
    @Nullable
    private Server getFaster() {
        Server result = null;

        for (Server server : servers) {
            if (servers.size() > 1 && !server.isMeasured()) {
                return null;
            }

            if (result == null || server.waitMs < result.waitMs) {
                result = server;
            }
        }

        return result;
    }

    private boolean isCached(ChunkIndex index, int segmentIndex) {
        for (Server server : servers) {
            if (server.has(index.offsets[segmentIndex], getEndOffset(index, segmentIndex))) {
                return true;
            }
        }

        return false;
    }

    /**
     * @param host the server that would be asked for it
     * @return the one that has the whole segment: that one, if it does, null when none is known to
     */
    @Nullable
    synchronized String getServer(ChunkIndex index, int segmentIndex, @Nullable String host) {
        if (segmentIndex < 0 || segmentIndex >= index.length) {
            return null;
        }

        String result = null;

        for (Server server : servers) {
            if (server.has(index.offsets[segmentIndex], getEndOffset(index, segmentIndex))) {
                if (GoogleVideoHosts.isSameServer(server.host, host)) {
                    return host;
                }

                result = result == null ? server.host : result;
            }
        }

        return result;
    }

    /**
     * @return how many bytes the track's init segment and its index are, once a server has them, -1 before
     */
    synchronized long getCachedInitBytes() {
        if (initBytes > 0 && unreadableOffset != 0) {
            for (Server server : servers) {
                if (server.has(0, initBytes)) {
                    return initBytes;
                }
            }
        }

        return -1;
    }

    /**
     * Whether a segment is on its way to a server's cache: it can be read block by block (see #await), a response with it would only come
     * slowly
     */
    synchronized boolean isAwaited(ChunkIndex index, int segmentIndex) {
        if (!isUncached || segmentIndex < 0 || segmentIndex >= index.length || isCached(index, segmentIndex)) {
            return false;
        }

        for (int block = toBlock(index.offsets[segmentIndex]); block <= toBlock(getEndOffset(index, segmentIndex) - 1); block++) {
            if (!isOnItsWay(block)) {
                return false;
            }
        }

        return true;
    }

    /**
     * A server was asked for it and will have it, or does. Not one given up: a segment waited for it for ever, load after load.
     */
    private boolean isOnItsWay(int block) {
        for (Server server : servers) {
            if (server.asked.get(block)) {
                return true;
            }
        }

        return false;
    }

    /**
     * @param host the one server that's meant, null for the servers between them
     * @return how many of the segment's bytes, from its first on, it has: none of one that can't be read (see #onFailed)
     */
    synchronized long getAvailableBytes(ChunkIndex index, int segmentIndex, @Nullable String host) {
        long start = index.offsets[segmentIndex];
        long end = getEndOffset(index, segmentIndex);
        long offset = start;

        if (start == unreadableOffset) {
            return 0;
        }

        for (SabrDirectSegment.Piece piece = getPiece(offset, end, host); piece != null && offset < end; piece = getPiece(offset, end, host)) {
            offset = piece.endOffset;
        }

        return offset - start;
    }

    @Nullable
    @Override
    public synchronized SabrDirectSegment.Piece await(long offset, long endOffset) throws InterruptedException {
        long endNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PIECE_WAIT_MS);

        while (true) {
            SabrDirectSegment.Piece piece = getPiece(offset, endOffset, null);
            long leftMs = TimeUnit.NANOSECONDS.toMillis(endNs - System.nanoTime());

            if (piece != null || leftMs <= 0 || urlState == URL_NONE || urlState == URL_KNOWN && !isOnItsWay(toBlock(offset)) || isReleased) {
                return piece;
            }

            wait(leftMs);
        }
    }

    @Override
    public synchronized boolean isElsewhere(SabrDirectSegment.Piece piece, long offset) {
        for (Server server : servers) {
            if (!server.url.equals(piece.url) && server.cached.get(toBlock(offset))) {
                return true;
            }
        }

        return false;
    }

    @Override
    public synchronized void onBroken(SabrDirectSegment.Piece piece) {
        for (Server server : servers) {
            if (server.url.equals(piece.url)) {
                server.brokenCount++;
            }
        }
    }

    /**
     * The segment is asked of the server from then on, as before there were pieces. Read by them again, it would fail again at once (e.g.
     * with the connection down), on and on: a load that ends early is followed by the next one without a wait, a request that fails isn't.
     */
    @Override
    public synchronized void onFailed(long startOffset) {
        unreadableOffset = startOffset;
    }

    /**
     * @param host the one server that's meant, null for each
     * @return the longest one a server has from the byte on, of the one whose pieces broke off the least, null when none has it
     */
    @Nullable
    private SabrDirectSegment.Piece getPiece(long offset, long endOffset, @Nullable String host) {
        SabrDirectSegment.Piece result = null;
        int brokenCount = 0;

        for (Server server : servers) {
            if (host != null && !GoogleVideoHosts.isSameServer(server.host, host)) {
                continue;
            }

            int block = toBlock(offset);
            long end = offset;

            while (end < endOffset && end - offset < MAX_PIECE_BYTES && server.cached.get(block)) {
                end = Math.min((long) ++block * BLOCK_BYTES, endOffset);
            }

            if (end > offset && (result == null || server.brokenCount < brokenCount
                    || server.brokenCount == brokenCount && end > result.endOffset)) {
                result = new SabrDirectSegment.Piece(server.url, end);
                brokenCount = server.brokenCount;
            }
        }

        return result;
    }

    /**
     * Whether a response may be left for the segment's blocks: it's taken to be
     */
    synchronized boolean mayLeave(int segmentIndex) {
        if (segmentIndex != leftSegmentIndex) {
            leftSegmentIndex = segmentIndex;
            leaveCount = 0;
        }

        return ++leaveCount <= MAX_LEAVES;
    }

    /**
     * Whether the segment is read block by block: neither server has it whole yet, or a response with it was left (see #mayLeave)
     */
    synchronized boolean isReadByBlocks(ChunkIndex index, int segmentIndex) {
        boolean isOne = isAwaited(index, segmentIndex)
                || segmentIndex >= 0 && segmentIndex == leftSegmentIndex && isCached(index, segmentIndex);

        return isOne && index.offsets[segmentIndex] != unreadableOffset;
    }

    /**
     * Whether the stream may change its server for the segment: it's taken to do so
     */
    synchronized boolean mayMove(int segmentIndex) {
        if (segmentIndex != movedSegmentIndex) {
            movedSegmentIndex = segmentIndex;
            moveCount = 0;
        }

        return ++moveCount <= MAX_MOVES;
    }

    /**
     * The end of the playback: nothing more is asked for
     */
    synchronized void release() {
        isReleased = true;
        notifyAll();
    }

    void later(Runnable runnable, long delayMs) {
        sTimer.schedule(runnable, delayMs, TimeUnit.MILLISECONDS);
    }

    private void setFormat(FormatId formatId) {
        if (formatId.equals(this.formatId)) {
            return;
        }

        this.formatId = formatId;
        askForMore = null;
        heldBlock = Integer.MAX_VALUE;
        headBytes = 0;
        unreadableOffset = -1;
        forgetServers();
        askedSegments.clear();
        urlState = URL_UNKNOWN;
        urlCount = 0;
    }

    private void findUrl(Servers streamServers, SabrDirectUrls directUrls) {
        FormatId formatId = this.formatId;
        this.streamServers = streamServers;
        urlState = URL_ASKED;
        urlCount++;
        executor.execute(() -> {
            long startMs = SystemClock.elapsedRealtime();
            String url = directUrls.getUrl(formatId.getItag(), formatId.getLastModified(), getXtags(formatId));
            long initBytes = url != null ? directUrls.getInitBytes(formatId.getItag(), formatId.getLastModified(), getXtags(formatId)) : -1;
            List<Server> servers = new ArrayList<>();

            for (String serverUrl : url != null ? streamServers.toServers(url) : Collections.<String>emptyList()) {
                servers.add(new Server(url, serverUrl, Uri.parse(serverUrl).getHost()));
            }

            Log.d(TAG, (servers.isEmpty() ? "No direct URL the stream can follow" : "The direct URL, " + servers.size() + " servers") + " ("
                    + (url != null ? Uri.parse(url).getHost() : null) + ") after " + (SystemClock.elapsedRealtime() - startMs) + " ms");

            synchronized (this) {
                if (!formatId.equals(this.formatId)) {
                    return;
                }

                forgetServers();
                this.servers.addAll(servers);
                this.initBytes = initBytes;
                urlState = servers.isEmpty() ? URL_NONE : URL_KNOWN;

                if (urlState == URL_KNOWN && headBytes > 0) {
                    askForHead(directUrls);
                }

                if (urlState == URL_KNOWN && askForMore != null) {
                    askForMore.run();
                }

                notifyAll();
            }
        });
    }

    private void startWorkers(SabrDirectUrls directUrls) {
        for (Server server : new ArrayList<>(servers)) {
            if (isHeldBack(server, directUrls)) {
                continue;
            }

            // Not counting the ones that wait for an answer: it may take seconds, and be of before a seek
            while (server.workerCount < BLOCK_THREADS && server.startingCount < server.queue.size()) {
                server.workerCount++;
                server.startingCount++;
                executor.execute(() -> askForBlocks(server, directUrls));
            }
        }
    }

    /**
     * The server's next block isn't needed soon, nor are the ones after it, and the picture starts (see #holdFor): asked for after that
     */
    private boolean isHeldBack(Server server, SabrDirectUrls directUrls) {
        Integer block = server.queue.peek();
        long heldMs = sHeldUntilMs - SystemClock.elapsedRealtime();

        if (block == null || block < heldBlock || heldMs <= 0) {
            return false;
        }

        if (!isResumePosted) {
            isResumePosted = true;
            later(() -> {
                synchronized (this) {
                    isResumePosted = false;

                    if (!isReleased) {
                        startWorkers(directUrls);
                    }
                }
            }, heldMs);
        }

        return true;
    }

    private void askForBlocks(Server server, SabrDirectUrls directUrls) {
        for (boolean isStarting = true; ; isStarting = false) {
            Integer block;

            synchronized (this) {
                server.startingCount -= isStarting ? 1 : 0;
                block = isReleased || !servers.contains(server) || isHeldBack(server, directUrls) ? null : server.queue.poll();

                if (block == null) {
                    server.workerCount--;
                    return;
                }
            }

            SabrAheadLog.Requests log = SabrAheadLog.getWarmed();
            log.onAsked(server.host);
            long startMs = SystemClock.elapsedRealtime();
            IOException error = askForByte(server, (long) block * BLOCK_BYTES);
            log.onEnded(error == null, SystemClock.elapsedRealtime() - startMs);

            if (error == null) {
                log.onBytes(BLOCK_BYTES);
            }

            if (isRefused(error)) {
                directUrls.onRefused(server.directUrl); // it may wait for an answer: not with the lock the playback thread needs
            }

            onBlock(server, block, SystemClock.elapsedRealtime() - startMs, error, directUrls);
        }
    }

    /**
     * The URL itself, not one of its servers
     */
    private static boolean isRefused(@Nullable IOException error) {
        return error instanceof InvalidResponseCodeException && ((InvalidResponseCodeException) error).responseCode == 403;
    }

    /**
     * @return why it wasn't answered, null when it was
     */
    @Nullable
    private IOException askForByte(Server server, long offset) {
        DataSource dataSource = dataSourceFactory.createDataSource();

        try {
            dataSource.open(new DataSpec(Uri.parse(server.url + "&range=" + offset + "-" + offset)));
            byte[] buffer = new byte[16];

            while (dataSource.read(buffer, 0, buffer.length) > 0) {
                // to its end: the connection is used again
            }

            String host = dataSource.getUri() != null ? dataSource.getUri().getHost() : null;

            return host == null || GoogleVideoHosts.isSameServer(host, server.host) ? null : new RedirectedException(host);
        } catch (IOException e) {
            return e;
        } catch (RuntimeException e) {
            return new IOException(e);
        } finally {
            close(dataSource);
        }
    }

    private synchronized void onBlock(Server server, int block, long waitMs, @Nullable IOException error, SabrDirectUrls directUrls) {
        if (!servers.contains(server)) {
            return; // of a format or an answer before
        }

        if (error instanceof RedirectedException && servers.size() > 1) {
            server.giveUp(block);
            notifyAll(); // see #await

            if (++server.redirectCount >= MAX_REDIRECTS) {
                Log.d(TAG, "Not asked any more: " + error.getMessage() + " (" + server.host + ")");
                drop(server);
            }

            return;
        }

        server.addWait(waitMs);

        if (server.answerCount == MIN_MEASURED && askForMore != null) {
            askForMore.run();
        }

        // One the only server sends on is there by its URL all the same
        if (error == null || error instanceof RedirectedException) {
            server.failureCount = 0;
            server.cached.set(block);
            notifyAll(); // see #await

            if (server.queue.isEmpty() || server.answerCount % MIN_MEASURED == 0) {
                Log.d(TAG, server.cached.cardinality() + " blocks are cached (" + server.host + "), " + server.queue.size() + " to go, "
                        + Math.round(server.waitMs) + " ms each");
            }

            // By the first server's: the other may have cached none of a video the first has
            if (server == servers.get(0)) {
                onAnswer(waitMs, server.queue.isEmpty() && server.workerCount <= 1);
            }

            return;
        }

        Log.w(TAG, "Block " + block + ": " + withHost(error, Uri.parse(server.url)));

        if (isRefused(error)) {
            forgetServers();

            if (urlCount < MAX_URLS) {
                findUrl(streamServers, directUrls); // at once: a segment may be waiting for it
            } else {
                urlState = URL_NONE;
                notifyAll();
            }
        } else if (error instanceof InvalidResponseCodeException) {
            drop(server);
        } else if (++server.failureCount >= MAX_FAILURES) {
            drop(server);
        } else if (!server.failed.get(block)) {
            server.failed.set(block);
            server.queue.add(block);
        } else {
            server.giveUp(block);
            notifyAll(); // see #await
        }
    }

    private void forgetServers() {
        for (Server server : servers) {
            server.queue.clear();
        }

        servers.clear();
    }

    private void drop(Server server) {
        server.queue.clear();
        servers.remove(server);

        if (servers.isEmpty()) {
            urlState = URL_NONE;
        } else if (askForMore != null) {
            askForMore.run(); // of the other: what was asked of this one alone
        }

        notifyAll(); // see #await
    }

    /**
     * @param isLast of the ones asked for at a time
     */
    private synchronized void onAnswer(long waitMs, boolean isLast) {
        if (waitMs >= SLOW_ANSWER_MS) {
            isSure = true;
            isUncached = true;
        } else if (!isSure && isLast && isUncached) {
            Log.d(TAG, "The segments are cached");
            isUncached = false;
            cachedUntilMs = SystemClock.elapsedRealtime() + CACHED_MS;
        }
    }

    /**
     * By requests ended at their first byte. Not the player's own: asking for it again wouldn't bring it sooner.
     */
    private void askForSegments(Stream stream, int firstIndex, int endIndex) {
        String host = stream.getHost();

        if (host != null && !host.equals(segmentsHost)) {
            askedSegments.clear();
            segmentsHost = host;
        }

        List<Integer> segmentIndexes = new ArrayList<>();
        List<DataSpec> dataSpecs = new ArrayList<>();

        for (int i = firstIndex; i < endIndex; i++) {
            if (!askedSegments.get(i) && i != firstIndex) {
                DataSpec dataSpec = stream.createRequest(i);

                if (dataSpec == null) {
                    return;
                }

                segmentIndexes.add(i);
                dataSpecs.add(dataSpec);
            }

            askedSegments.set(i);
        }

        // Never 0 when there are too few to tell
        AtomicInteger left = new AtomicInteger(segmentIndexes.size() >= JUDGED_SEGMENTS ? segmentIndexes.size() : Integer.MAX_VALUE);

        for (int i = 0; i < segmentIndexes.size(); i++) {
            int segmentIndex = segmentIndexes.get(i);
            DataSpec dataSpec = dataSpecs.get(i);
            executor.execute(() -> askForSegment(segmentIndex, dataSpec, left));
        }
    }

    private void askForSegment(int segmentIndex, DataSpec dataSpec, AtomicInteger left) {
        if (isReleased) {
            return;
        }

        long startMs = SystemClock.elapsedRealtime();
        DataSource dataSource = dataSourceFactory.createDataSource();
        SabrAheadLog.Requests log = SabrAheadLog.getWarmed();
        log.onAsked(dataSpec.uri.getHost());
        boolean isAnswered = false;

        try {
            dataSource.open(dataSpec);
            dataSource.read(new byte[1], 0, 1);
            isAnswered = true;
            long waitMs = SystemClock.elapsedRealtime() - startMs;
            Log.d(TAG, "Segment " + (segmentIndex + 1) + " asked for once, answered in " + waitMs + " ms");
            onAnswer(waitMs, left.decrementAndGet() == 0);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Segment " + (segmentIndex + 1) + " asked for once: " + withHost(e, dataSpec.uri));
        } finally {
            log.onEnded(isAnswered, SystemClock.elapsedRealtime() - startMs);
            close(dataSource);
        }
    }

    @Nullable
    private static String getXtags(FormatId formatId) {
        return formatId.hasXtags() && !formatId.getXtags().isEmpty() ? formatId.getXtags() : null;
    }

    /**
     * By its cause: a failed connection's own message has the whole URL
     */
    private static String withHost(Exception e, Uri uri) {
        return (e.getCause() != null ? e.getCause() : e) + " (" + uri.getHost() + ")";
    }

    private static void close(DataSource dataSource) {
        try {
            dataSource.close();
        } catch (IOException | RuntimeException ignored) {
            // its answer isn't read
        }
    }

    private static ScheduledExecutorService createTimer() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, TAG + "-timer");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static Executor createExecutor() {
        AtomicInteger count = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), runnable -> {
            Thread thread = new Thread(() -> {
                // FIX: after the player's own threads: at theirs, they took the CPU a start needed (see BLOCK_THREADS)
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                runnable.run();
            }, TAG + "-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
