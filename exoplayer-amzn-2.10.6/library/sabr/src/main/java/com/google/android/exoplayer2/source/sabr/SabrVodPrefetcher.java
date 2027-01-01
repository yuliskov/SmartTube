package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.extractor.ChunkIndex;
import com.google.android.exoplayer2.upstream.Allocation;
import com.google.android.exoplayer2.upstream.Allocator;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.HttpDataSourceException;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.util.Log;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Asks for the next segments of a video (not a live stream's, see SabrLivePrefetcher) while the player loads the ones before, as long as
 * fewer responses at a time are too slow for it. An edge sends what it hasn't cached, as of a rarely watched video, in blocks of 2 MiB,
 * one every 0.5 to 1 s: 10 to 28 Mbit/s however fast the connection is, less than a demanding 4K60 scene needs, and the playback stalled
 * (yuliskov/SmartTube #6700, from Tom0092's branch sabr-vod-prefetch). Responses at the same time add up: on another line, of a 4K60
 * video of 27.7 Mbit/s, one came at 10-22 Mbit/s, two at 24-29, three at 32 and four at 55, and the same spots at 470-600 when asked
 * again (Xu4QvXqRGh0, 2026-12-23).<br/>
 * When the connection itself is the limit they don't add up, and the segment needed first only comes later. So one more at a time is
 * tried, and it goes on if they came faster than without it (see Speed).<br/>
 * The segments are big (10 to 60 MB a response): the player reads a response while it's still coming, and what's read is freed. What
 * isn't read yet is in the player's own allocator, so it counts toward the one limit its buffer has (see #getMaxKeptBytes).<br/>
 * Used on the playback thread, and on the loading thread of the player's request (see DefaultSabrChunkSource.VodAhead).
 */
final class SabrVodPrefetcher {
    private static final String TAG = SabrVodPrefetcher.class.getSimpleName();
    /**
     * At a time at most, the player's own among them
     */
    static final int MAX_RESPONSES = 4;
    /**
     * Only a response that begins less than this after the playback position, or less than the player's own buffer size if that's shorter
     * (see DefaultSabrChunkSource#setBufferLimits), is asked for. It's the player's default buffer size.
     */
    static final long MAX_AHEAD_US = 30_000_000;
    /**
     * A response holds whole segments until there's more than this much media after the time asked for (2026-12-20, with segments of 3 to
     * 7 s). Of a video with segments of exactly 5 s, it's two.
     */
    private static final long RESPONSE_DURATION_US = 5_000_000;
    /**
     * So many responses at a time are plenty when they come this many times faster than the video plays, at up to twice the speed
     */
    private static final int PLENTY = 2;
    /**
     * After MAX_MISSES responses asked for ahead in a row that failed, crawled or weren't needed (see dataSourceFor), or after one more at
     * a time didn't come faster twice in a row. Not after one: a single response that timed out in a scene of 42 Mbit/s left the player's
     * own alone with it, and it stalled (0J3yd0_IIf8, 2026-12-23).
     */
    private static final long PAUSE_MS = 300_000;
    /**
     * After the first time it didn't: a start's device is busy, and may read two no faster than one (Xu4QvXqRGh0, 2026-12-23: 20.8 Mbit/s
     * for 18.1 in the first seconds, where two came at 56 elsewhere in the video)
     */
    private static final long FIRST_PAUSE_MS = 30_000;
    private static final int MAX_MISSES = 2;
    /**
     * A speed is known after this long, and is about the last 5 to 10 s: the blocks come unevenly. That one more at a time doesn't come
     * faster is only told by JUDGED_MS of it, without its first SETTLE_MS: its own first block takes a second or two to come.
     */
    private static final long MIN_MEASURED_MS = 2_000;
    private static final long JUDGED_MS = 5_000;
    private static final long SETTLE_MS = 2_000;
    private static final long MAX_MEASURED_MS = 2 * JUDGED_MS;
    private static final int READ_BUFFER_BYTES = 64 * 1024;
    /**
     * A load waits for the player to read this long at most (see Fetch#awaitRoom). A paused player's buffer is full, and the server
     * wouldn't keep the connection.
     */
    private static final long MAX_HOLD_MS = 20_000;
    /**
     * And looks again this often: the room is the player's buffer's too, which frees it as it plays
     */
    private static final long ROOM_CHECK_MS = 250;
    /**
     * The player waits for the next bytes of a response asked for ahead at most this long: a read times out after 4 s (see
     * ExoMediaSourceFactory)
     */
    private static final long WAIT_MS = 5_000;
    /**
     * A response the player waits for that came CRAWL_RATIO times slower than one alone does, over this long, is ended where it got to, as
     * the app does with the player's own (see its CrawlCutDataSource, which doesn't see this one). Longer than its 3 s: a paced
     * response stands still for up to 1.1 s between its blocks.
     */
    @VisibleForTesting
    static final long CRAWL_WINDOW_MS = 5_000;
    private static final int CRAWL_RATIO = 4;
    /**
     * Of a response whose media network was left: with no byte for this long, it's dropped (see #onNetworkLeft)
     */
    private static final long STUCK_MS = 2_000;
    private static final long SAMPLE_MS = 100;
    private final DataSource.Factory dataSourceFactory;
    @Nullable private final TransferListener transferListener;
    private final Tracker tracker;
    private final Allocator allocator;
    private final long maxBufferBytes;
    private final boolean isEnabled;
    private final Speed speed = new Speed();
    private int itag = -1;
    /**
     * One more each time what's asked for ahead is dropped
     */
    private int generation;
    /**
     * Asked for ahead, in the order of their segments, and the one the player's last request was given
     */
    private final ArrayDeque<Fetch> ahead = new ArrayDeque<>();
    @Nullable private Fetch current;

    /**
     * Told of the player's reads of a response asked for ahead, as of the requests it makes itself: its load waits for them the same way
     */
    interface Tracker {
        DataSource track(DataSource dataSource);
    }

    /**
     * @param allocator the player's, whose bytes its buffer's limit is of
     * @param maxBufferBytes that limit (see DefaultSabrChunkSource#setBufferLimits)
     */
    SabrVodPrefetcher(DataSource.Factory dataSourceFactory, @Nullable TransferListener transferListener, Tracker tracker,
                      Allocator allocator, long maxBufferBytes) {
        this(dataSourceFactory, transferListener, tracker, allocator, maxBufferBytes, true);
    }

    /**
     * @param isEnabled false for a track that needs none asked for ahead, the sound: its responses are only measured
     */
    SabrVodPrefetcher(DataSource.Factory dataSourceFactory, @Nullable TransferListener transferListener, Tracker tracker,
                      Allocator allocator, long maxBufferBytes, boolean isEnabled) {
        this.isEnabled = isEnabled;
        this.dataSourceFactory = dataSourceFactory;
        this.transferListener = transferListener;
        this.tracker = tracker;
        this.allocator = allocator;
        this.maxBufferBytes = maxBufferBytes;
    }

    /**
     * The player's request for a segment: served by the response asked for ahead, if one begins with it
     *
     * @param upstream asked when there's none, or when it failed
     */
    synchronized DataSource dataSourceFor(int itag, long sequenceNumber, DataSource upstream) {
        if (itag != this.itag) {
            clear(); // another format
        }

        current = null;

        while (!ahead.isEmpty() && ahead.peekFirst().sequenceNumber < sequenceNumber) {
            // The response before held more segments than it should have (see getNextResponseIndex): don't load them twice
            Fetch fetch = ahead.removeFirst();
            Log.w(TAG, "Segment " + fetch.sequenceNumber + " asked for ahead isn't needed");
            fetch.cancel();
            speed.onMiss();
        }

        if (!ahead.isEmpty() && ahead.peekFirst().sequenceNumber == sequenceNumber) {
            current = ahead.removeFirst();
            current.onTurn();

            if (!current.isFailed()) {
                speed.onHit();
            }
        }

        DataSource metered = new MeteredDataSource(upstream, speed);

        return current != null ? new PrefetchedDataSource(current, tracker, metered) : metered;
    }

    /**
     * Whether to ask for one more response past the ones asked for (see #getLastSequenceNumber)
     *
     * @param videoBitrate what the next segments need (see getBitrate)
     * @param bufferedUs the media the player has loaded past the playback position
     * @param responseBytes the size of the one that would be asked for (see getResponseBytes)
     */
    synchronized boolean isNeeded(long videoBitrate, long bufferedUs, long responseBytes) {
        int count = isEnabled ? speed.getResponseCount(videoBitrate, bufferedUs) : 1;

        return count > 1 && getLoadingCount() < count && hasRoom(responseBytes);
    }

    /**
     * The player's own, unless it's one asked for ahead that came already, and the ones ahead that didn't
     */
    private int getLoadingCount() {
        int count = current == null || !current.isDone() ? 1 : 0;

        for (Fetch fetch : ahead) {
            if (!fetch.isDone()) {
                count++;
            }
        }

        return count;
    }

    /**
     * All the ones ahead would come to with it fits, or it's the first one: that one waits for the player when it doesn't (see
     * Fetch#awaitRoom)
     */
    private boolean hasRoom(long responseBytes) {
        long expectedBytes = responseBytes;

        for (Fetch fetch : ahead) {
            expectedBytes += Math.max(fetch.getKeptBytes(), fetch.responseBytes);
        }

        return !isFull() && (ahead.isEmpty() || expectedBytes <= getMaxKeptBytes());
    }

    /**
     * What the responses ahead may keep in all: half of the player's buffer limit, so its own loading is never held for them alone (a
     * player with nothing to play whose limit they had filled would wait for ever), and a quarter of the heap's free part more than they
     * keep now
     */
    private long getMaxKeptBytes() {
        Runtime runtime = Runtime.getRuntime();
        long freeBytes = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());

        return Math.min(maxBufferBytes / 2, getKeptBytes() + freeBytes / 4);
    }

    private long getKeptBytes() {
        long bytes = 0;

        for (Fetch fetch : ahead) {
            bytes += fetch.getKeptBytes();
        }

        return bytes;
    }

    private boolean isFull() {
        return getKeptBytes() >= getMaxKeptBytes() || allocator.getTotalBytesAllocated() >= maxBufferBytes;
    }

    /**
     * Asked by the load of a response ahead, before it reads on
     */
    private synchronized boolean hasRoomFor(Fetch fetch) {
        return !ahead.contains(fetch) || !isFull(); // the player's turn is at it: it reads it as it comes
    }

    /**
     * @return the first segment of the last response asked for ahead, -1 for none
     */
    synchronized long getLastSequenceNumber() {
        return ahead.isEmpty() ? -1 : ahead.peekLast().sequenceNumber;
    }

    /**
     * Asks for the response that begins with the segment, one past the ones asked for already
     *
     * @param generation when it was found to be needed (see #getGeneration): it isn't asked for in another
     * @param dataSpec the request for it (see SabrManifest#createLiveRequestAfter)
     * @param responseBytes its size (see getResponseBytes)
     * @return whether it was asked for
     */
    synchronized boolean prefetch(int generation, int itag, long sequenceNumber, DataSpec dataSpec, long responseBytes) {
        if (generation != this.generation) {
            return false;
        }

        DataSource dataSource = dataSourceFactory.createDataSource();

        if (transferListener != null) {
            dataSource.addTransferListener(transferListener); // what's fetched counts in the bandwidth estimate
        }

        Fetch fetch = new Fetch(sequenceNumber, responseBytes, dataSpec, allocator, speed, this::hasRoomFor);
        this.itag = itag;
        ahead.addLast(fetch);
        Log.d(TAG, "Segment " + sequenceNumber + " asked for ahead, " + getLoadingCount() + " responses at a time (" + speed + "), "
                + getKeptBytes() / 1024 + " KB kept");
        Thread thread = new Thread(() -> fetch.load(dataSource), TAG);
        thread.setDaemon(true);
        thread.start();

        return true;
    }

    /**
     * A response at a time comes too slowly for the video
     */
    boolean isSlow(long videoBitrate) {
        return speed.isSlow(videoBitrate);
    }

    /**
     * The last answer took long to begin, as one of an uncached segment does (see SabrCacheWarmer#SLOW_ANSWER_MS)
     */
    boolean isAnswerSlow() {
        return speed.isAnswerSlow();
    }

    synchronized int getGeneration() {
        return generation;
    }

    /**
     * The stream moved to its next media network: what comes from the one before still is the video's, only what stands still there won't
     * come. 28 MB that had come were dropped and asked for again as the response before them timed out, and the playback stalled
     * (0J3yd0_IIf8, 2026-12-23).
     */
    synchronized void onNetworkLeft() {
        for (Iterator<Fetch> it = ahead.iterator(); it.hasNext(); ) {
            Fetch fetch = it.next();

            if (fetch.isStuck()) {
                Log.d(TAG, "Segment " + fetch.sequenceNumber + " asked for ahead stands still: dropped");
                fetch.cancel();
                it.remove();
            }
        }
    }

    /**
     * Which server has a segment (see SabrCacheWarmer#getServer)
     */
    interface Servers {
        /**
         * @param host the server it's asked of now
         */
        @Nullable
        String getServer(long sequenceNumber, @Nullable String host);
    }

    /**
     * The stream goes on at another server: what still comes from one that hasn't its segment, while another has, is dropped, it would
     * take many times as long. The player's own is ended by its reads (see DefaultSabrChunkSource.VodAhead). How fast the ones before
     * came says nothing of the next ones: the first comes alone, and is plenty.
     */
    synchronized void onServerChanged(Servers servers) {
        speed.clear();

        for (Iterator<Fetch> it = ahead.iterator(); it.hasNext(); ) {
            Fetch fetch = it.next();
            String host = fetch.dataSpec.uri.getHost();
            String server = servers.getServer(fetch.sequenceNumber, host);

            if (!fetch.isDone() && server != null && !server.equals(host)) {
                Log.d(TAG, "Segment " + fetch.sequenceNumber + " asked for ahead is cached at " + server + ", not at " + host + ": dropped");
                fetch.cancel();
                it.remove();
            }
        }
    }

    /**
     * Ends the player's own response, if it's one asked for ahead that still comes: a read waiting for it fails at once
     *
     * @return false when it's one the player asks for itself
     */
    synchronized boolean cancelOwn() {
        if (current == null || current.isFailed() || current.isCanceled()) {
            return false;
        }

        current.cancel();
        return true;
    }

    /**
     * The player's own response came to its end already: it only reads it
     */
    synchronized boolean isOwnLoaded() {
        return current != null && current.isDone();
    }

    /**
     * A seek, another format, another session, or the end of the playback: what's asked for ahead won't be read. Nor will the player's last
     * one: a load canceled before it began never closes its data source.
     */
    synchronized void clear() {
        if (current != null) {
            current.cancel();
            current = null;
        }

        for (Iterator<Fetch> it = ahead.iterator(); it.hasNext(); ) {
            it.next().cancel();
            it.remove();
        }

        itag = -1;
        generation++;
    }

    /**
     * @param segmentIndex the first segment of a response, asked for by its start
     * @return the first segment of the response after it, the index's length when there's none
     */
    static int getNextResponseIndex(ChunkIndex index, int segmentIndex) {
        return segmentIndex < index.length ? getNextResponseIndex(index, segmentIndex, index.timesUs[segmentIndex]) : index.length;
    }

    /**
     * @param timeUs what the response was asked for by: a seek's is within its first segment, which counts from there (Xu4QvXqRGh0,
     *               2026-12-23: asked for 900 s, a segment that ended at 900.8 s and the next one came)
     */
    static int getNextResponseIndex(ChunkIndex index, int segmentIndex, long timeUs) {
        long endUs = timeUs + RESPONSE_DURATION_US;

        while (segmentIndex < index.length && index.timesUs[segmentIndex] + index.durationsUs[segmentIndex] <= endUs) {
            segmentIndex++;
        }

        return Math.min(segmentIndex + 1, index.length);
    }

    /**
     * @param segmentIndex the first segment of a response
     * @return its size: its segments', in bytes
     */
    static long getResponseBytes(ChunkIndex index, int segmentIndex) {
        long bytes = 0;

        for (int i = segmentIndex; i < getNextResponseIndex(index, segmentIndex); i++) {
            bytes += index.sizes[i];
        }

        return bytes;
    }

    /**
     * @return what the next MAX_AHEAD_US from the segment on need, in bits per second: scenes differ by several times the format's average
     */
    static long getBitrate(ChunkIndex index, int segmentIndex) {
        long bytes = 0;
        long durationUs = 0;

        for (int i = segmentIndex; i < index.length && durationUs < MAX_AHEAD_US; i++) {
            bytes += index.sizes[i];
            durationUs += index.durationsUs[i];
        }

        return durationUs > 0 ? bytes * 8 * C.MICROS_PER_SECOND / durationUs : 0;
    }

    /**
     * How fast the track's responses come in total, by how many load at a time
     */
    @VisibleForTesting
    static final class Speed {
        /**
         * The first is of one at a time
         */
        private final Rate[] rates = new Rate[MAX_RESPONSES];
        private int loadingCount;
        private long updatedMs;
        /**
         * Nothing is asked for ahead before (elapsed realtime), see #onMiss
         */
        private long pausedUntilMs;
        private int missCount;
        private boolean isAnswerSlow;
        /**
         * No more than sLineCappedCount at a time before (elapsed realtime), of the process: one more took from the others, so the
         * connection was the limit. The next videos' too: each would try it as it starts, and start later for it.
         */
        private static volatile long sLineCappedUntilMs;
        private static volatile int sLineCappedCount;
        /**
         * How often in a row (see FIRST_PAUSE_MS)
         */
        private static volatile int sLineFailures;

        Speed() {
            for (int i = 0; i < rates.length; i++) {
                rates[i] = new Rate(i > 0 ? SETTLE_MS : 0);
            }
        }

        private static final class Rate {
            private final long settleMs;
            /**
             * When so many loaded at a time first, -1 for not yet. Only then: short responses follow each other sooner than they'd settle.
             */
            private long startMs = -1;
            private long bytes;
            private long durationMs;

            Rate(long settleMs) {
                this.settleMs = settleMs;
            }

            void onStart(long nowMs) {
                if (startMs == -1) {
                    startMs = nowMs;
                }
            }

            void add(long bytes, long fromMs, long nowMs) {
                if (startMs == -1 || nowMs <= startMs + settleMs) {
                    return;
                }

                this.bytes += bytes;
                this.durationMs += nowMs - Math.max(fromMs, startMs + settleMs);

                if (this.durationMs > MAX_MEASURED_MS) { // what's older counts less and less
                    this.bytes /= 2;
                    this.durationMs /= 2;
                }
            }

            /**
             * @return in bits per second, 0 for not known
             */
            long getBitrate() {
                return getBitrate(MIN_MEASURED_MS);
            }

            long getBitrate(long minMeasuredMs) {
                return durationMs >= minMeasuredMs ? bytes * 8_000 / durationMs : 0;
            }

            boolean isJudged() {
                return durationMs >= JUDGED_MS;
            }

            void clear() {
                startMs = -1;
                bytes = 0;
                durationMs = 0;
            }
        }

        synchronized void onStart() {
            onRead(0);
            loadingCount++;
            getRate().onStart(updatedMs);
        }

        synchronized void onRead(int bytes) {
            long nowMs = SystemClock.elapsedRealtime();

            if (loadingCount > 0) {
                getRate().add(bytes, updatedMs, nowMs);
            }

            updatedMs = nowMs;
        }

        /**
         * Of as many at a time as load now
         */
        private Rate getRate() {
            return rates[Math.min(loadingCount, rates.length) - 1];
        }

        synchronized void onEnd() {
            onRead(0);
            loadingCount--;
        }

        /**
         * A response asked for ahead failed, crawled or wasn't needed: after MAX_MISSES in a row, nothing is asked for ahead for a while
         */
        synchronized void onMiss() {
            if (++missCount >= MAX_MISSES) {
                missCount = 0;
                pausedUntilMs = SystemClock.elapsedRealtime() + PAUSE_MS;
            }
        }

        /**
         * The player reads one
         */
        synchronized void onHit() {
            missCount = 0;
        }

        synchronized void clear() {
            for (Rate rate : rates) {
                rate.clear();
            }

            isAnswerSlow = false;
        }

        @VisibleForTesting
        static void resetLine() {
            sLineCappedUntilMs = 0;
            sLineFailures = 0;
        }

        private int getMaxCount() {
            long nowMs = SystemClock.elapsedRealtime();

            return nowMs < pausedUntilMs ? 1 : nowMs < sLineCappedUntilMs ? sLineCappedCount : MAX_RESPONSES;
        }

        synchronized void onAnswer(long waitMs) {
            isAnswerSlow = waitMs >= SabrCacheWarmer.SLOW_ANSWER_MS;
        }

        synchronized boolean isAnswerSlow() {
            return isAnswerSlow;
        }

        /**
         * One at a time isn't plenty. Known sooner of one whose answer took long to begin: both say its segment isn't cached.
         */
        synchronized boolean isSlow(long videoBitrate) {
            long bitrate = rates[0].getBitrate(isAnswerSlow ? MIN_MEASURED_MS / 2 : MIN_MEASURED_MS);

            return bitrate != 0 && bitrate < videoBitrate * PLENTY;
        }

        /**
         * One response alone's, in bits per second, 0 for not known
         */
        synchronized long getOneBitrate() {
            return rates[0].getBitrate();
        }

        /**
         * How many responses to load at a time, the player's own among them: the fewest that are plenty, one more than is known not to be
         * till it's known too. See SabrVodPrefetcher#isNeeded.
         */
        synchronized int getResponseCount(long videoBitrate, long bufferedUs) {
            int maxCount = getMaxCount();

            for (int count = 1; count < maxCount; count++) {
                long bitrate = rates[count - 1].getBitrate();
                long moreBitrate = rates[count].getBitrate();

                // Or what so many have of one more is plenty: the speed known of them is an older one, e.g. of the start, whose device was
                // busy, or of the scenes before, which the edge hadn't cached
                if (bitrate == 0 || bitrate >= videoBitrate * PLENTY || moreBitrate * count / (count + 1) >= videoBitrate * PLENTY) {
                    return count;
                }

                boolean isFaster = moreBitrate >= bitrate * getMinGain(count + 1);

                if (moreBitrate == 0 || !isFaster && !rates[count].isJudged()) {
                    // It's tried if the player's own comes in time even when they only take from each other. Or when so many are slower than
                    // the video plays: the playback will stall anyway. Or barely faster, when the last one more came with at least half of
                    // its share: the connection isn't the limit yet.
                    boolean isShared = count > 1 && bitrate >= rates[count - 2].getBitrate() * (1 + 0.5f / (count - 1));

                    return bitrate < videoBitrate || isShared && bitrate < videoBitrate * 3 / 2
                            || bufferedUs >= (count + 1) * RESPONSE_DURATION_US * videoBitrate / bitrate ? count + 1 : count;
                }

                if (!isFaster) {
                    rates[count].clear(); // tried again after the pause
                    sLineCappedCount = count;
                    sLineCappedUntilMs = SystemClock.elapsedRealtime() + (sLineFailures == 0 ? FIRST_PAUSE_MS : PAUSE_MS);
                    sLineFailures++;
                    Log.d(TAG, "No more than " + count + " at a time for a while: " + moreBitrate / 1_000 + " kbps for " + bitrate / 1_000);
                    return count;
                }

                if (rates[count].isJudged()) {
                    sLineFailures = 0;
                }
            }

            return maxCount;
        }

        /**
         * So many responses at a time have to come this many times faster than one fewer. Two: 1.25 to 2.6 times when each is paced, 0.8
         * to 1.14 times when the connection is the limit (2026-12-20). A third adds half as much as they have, a fourth a third: 1.24 and
         * 1.74 times were measured (2026-12-23).
         */
        private static float getMinGain(int count) {
            return 1 + 0.4f / count;
        }

        /**
         * For the log: the Mbit/s of one at a time, two...
         */
        @Override
        public synchronized String toString() {
            StringBuilder result = new StringBuilder();

            for (Rate rate : rates) {
                result.append(result.length() > 0 ? "/" : "").append(rate.getBitrate() / 1_000_000);
            }

            return result.append(" Mbit/s").toString();
        }
    }

    private static final class MeteredDataSource implements DataSource {
        private final DataSource upstream;
        private final Speed speed;
        private boolean isLoading;

        MeteredDataSource(DataSource upstream, Speed speed) {
            this.upstream = upstream;
            this.speed = speed;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            upstream.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            long startMs = SystemClock.elapsedRealtime();
            long length = upstream.open(dataSpec);
            speed.onAnswer(SystemClock.elapsedRealtime() - startMs);
            resume();

            return length;
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            int read = upstream.read(buffer, offset, readLength);

            if (read == C.RESULT_END_OF_INPUT) {
                pause();
            } else if (isLoading) {
                speed.onRead(read);
            }

            return read;
        }

        void resume() {
            if (!isLoading) {
                isLoading = true;
                speed.onStart();
            }
        }

        /**
         * It isn't loading, for now or any more
         */
        void pause() {
            if (isLoading) {
                isLoading = false;
                speed.onEnd();
            }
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
            pause();
            upstream.close();
        }
    }

    /**
     * A response asked for ahead, read once, while it comes
     */
    @VisibleForTesting
    static final class Fetch {
        interface Room {
            boolean hasRoomFor(Fetch fetch);
        }

        final long sequenceNumber;
        /**
         * What it should come to (see getResponseBytes)
         */
        final long responseBytes;
        private final DataSpec dataSpec;
        private final Allocator allocator;
        private final Speed speed;
        private final Room room;
        /**
         * What wasn't read yet
         */
        private final ArrayDeque<Allocation> blocks = new ArrayDeque<>();
        /**
         * How far it got as {when, bytes so far}, the first at or before the start of the last CRAWL_WINDOW_MS once it's that old
         */
        private final ArrayDeque<long[]> samples = new ArrayDeque<>();
        private long size;
        private long position;
        private long lastByteMs = SystemClock.elapsedRealtime();
        private boolean isDone;
        private boolean isCanceled;
        private boolean isAwaitingRoom;
        /**
         * For the diagnostics, the playback's it was asked for in
         */
        private final SabrAheadLog.Requests log = SabrAheadLog.getPrefetched();
        @Nullable private IOException error;

        Fetch(long sequenceNumber, long responseBytes, DataSpec dataSpec, Allocator allocator, Speed speed, Room room) {
            this.sequenceNumber = sequenceNumber;
            this.responseBytes = responseBytes;
            this.dataSpec = dataSpec;
            this.allocator = allocator;
            this.speed = speed;
            this.room = room;
        }

        void load(DataSource upstream) {
            MeteredDataSource dataSource = new MeteredDataSource(upstream, speed);
            long startMs = SystemClock.elapsedRealtime();
            IOException failure = null;
            log.onAsked(dataSpec.uri.getHost());

            try {
                dataSource.open(dataSpec);
                byte[] buffer = new byte[READ_BUFFER_BYTES];
                int read;

                while (!isCanceled() && (read = dataSource.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
                    append(buffer, read);
                    log.onBytes(read);

                    if (!room.hasRoomFor(this)) {
                        dataSource.pause(); // it isn't loading while it waits
                        setAwaitingRoom(true);
                        awaitRoom();
                        setAwaitingRoom(false);
                        dataSource.resume();
                    }
                }

                Log.d(TAG, "Segment " + sequenceNumber + ": " + getSize() + " bytes in "
                        + (SystemClock.elapsedRealtime() - startMs) + " ms" + (isCanceled() ? ", canceled" : ""));
            } catch (IOException | RuntimeException | OutOfMemoryError e) { // the thread's end would be the app's
                failure = e instanceof IOException ? (IOException) e : new IOException(e);
                Log.w(TAG, "Segment " + sequenceNumber + " failed: " + withHost(String.valueOf(e)));

                if (!isCanceled()) {
                    speed.onMiss();
                }
            } finally {
                try {
                    dataSource.close();
                } catch (IOException ignored) {
                    // read already
                }

                log.onEnded(failure == null && !isCanceled(), SystemClock.elapsedRealtime() - startMs);
                finish(failure);
            }
        }

        @VisibleForTesting
        synchronized void append(byte[] data, int length) {
            int blockBytes = allocator.getIndividualAllocationLength();

            for (int copied = 0; copied < length && !isCanceled; ) {
                int blockOffset = (int) (size % blockBytes);

                if (blockOffset == 0) {
                    blocks.addLast(allocator.allocate());
                }

                int count = Math.min(length - copied, blockBytes - blockOffset);
                Allocation block = blocks.getLast();
                System.arraycopy(data, copied, block.data, block.offset + blockOffset, count);
                copied += count;
                size += count;
            }

            lastByteMs = SystemClock.elapsedRealtime();
            addSample();
            notifyAll();
        }

        private synchronized void setAwaitingRoom(boolean isAwaitingRoom) {
            this.isAwaitingRoom = isAwaitingRoom;
            lastByteMs = SystemClock.elapsedRealtime();
        }

        private void addSample() {
            long nowMs = SystemClock.elapsedRealtime();

            if (samples.isEmpty() || nowMs - samples.peekLast()[0] >= SAMPLE_MS) {
                samples.addLast(new long[] {nowMs, size});
            }

            while (samples.size() > 1) {
                long[] first = samples.removeFirst();

                if (samples.peekFirst()[0] > nowMs - CRAWL_WINDOW_MS) {
                    samples.addFirst(first);
                    break;
                }
            }
        }

        /**
         * Its bytes came CRAWL_RATIO times slower than one response alone's do, over its last CRAWL_WINDOW_MS
         *
         * @return how fast, in bits per second, -1 when it doesn't crawl
         */
        @VisibleForTesting
        synchronized long getCrawlBitrate() {
            long nowMs = SystemClock.elapsedRealtime();
            long[] first = samples.peekFirst();

            if (first == null || nowMs - first[0] < CRAWL_WINDOW_MS) {
                return -1;
            }

            long bitrate = (size - first[1]) * 8_000 / (nowMs - first[0]);

            return bitrate * CRAWL_RATIO < speed.getOneBitrate() ? bitrate : -1;
        }

        synchronized long getKeptBytes() {
            return (long) blocks.size() * allocator.getIndividualAllocationLength();
        }

        private synchronized long getSize() {
            return size;
        }

        synchronized boolean isDone() {
            return isDone;
        }

        synchronized boolean isFailed() {
            return error != null;
        }

        /**
         * No byte came for a while, or it failed. Not one that waits for room: it isn't the server that holds it (see #awaitRoom).
         */
        synchronized boolean isStuck() {
            return error != null || !isDone && !isAwaitingRoom && SystemClock.elapsedRealtime() - lastByteMs > STUCK_MS;
        }

        /**
         * The player's request is for it now: it has room. While it waited for it, no byte came: that's no crawl.
         */
        synchronized void onTurn() {
            samples.clear();
            notifyAll();
        }

        /**
         * Till the player has read or played some of what's kept, or its turn is at this one. If it takes too long, the player asks itself
         * later.
         */
        private void awaitRoom() {
            long endMs = SystemClock.elapsedRealtime() + MAX_HOLD_MS;

            while (!isCanceled() && !room.hasRoomFor(this)) { // it takes the prefetcher's lock, so not under this one's
                long leftMs = endMs - SystemClock.elapsedRealtime();

                if (leftMs <= 0) {
                    cancel();
                    return;
                }

                synchronized (this) {
                    try {
                        wait(Math.min(leftMs, ROOM_CHECK_MS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        cancel();
                        return;
                    }
                }
            }
        }

        @VisibleForTesting
        synchronized void finish(@Nullable IOException failure) {
            error = failure;
            isDone = true;
            notifyAll();
        }

        /**
         * Won't be read (any more): its memory is freed. The chunks live till they are played, and their data sources with them.
         */
        synchronized void cancel() {
            isCanceled = true;

            for (Allocation block : blocks) {
                allocator.release(block);
            }

            blocks.clear();
            allocator.trim();
            notifyAll();
        }

        private synchronized boolean isCanceled() {
            return isCanceled;
        }

        /**
         * Waits for the first bytes
         *
         * @return false when it failed (also halfway) or nothing came in time: nothing was read yet, so the player can ask itself
         */
        synchronized boolean awaitStart() throws InterruptedIOException {
            awaitBytes();

            return size > position && error == null && !isCanceled;
        }

        /**
         * @return the bytes read, RESULT_END_OF_INPUT at the response's end
         */
        synchronized int read(byte[] buffer, int offset, int readLength) throws IOException {
            if (size == position && !isDone && !isCanceled) {
                long crawlBitrate = getCrawlBitrate();

                if (crawlBitrate >= 0) {
                    speed.onMiss();
                    throw timeout("crawled at " + crawlBitrate / 1_000 + " kbps");
                }
            }

            awaitBytes();

            if (isCanceled) {
                throw new InterruptedIOException("Segment " + sequenceNumber + " asked for ahead was canceled");
            }

            if (position == size) {
                if (error != null) {
                    throw error;
                }

                if (isDone) {
                    return C.RESULT_END_OF_INPUT;
                }

                speed.onMiss();
                throw timeout("timed out");
            }

            int blockBytes = allocator.getIndividualAllocationLength();
            int blockOffset = (int) (position % blockBytes);
            int count = (int) Math.min(Math.min(readLength, size - position), blockBytes - blockOffset);
            Allocation block = blocks.getFirst();
            System.arraycopy(block.data, block.offset + blockOffset, buffer, offset, count);
            position += count;

            if (blockOffset + count == blockBytes) {
                allocator.release(blocks.removeFirst());
                allocator.trim();
            }

            return count;
        }

        /**
         * As the engine's own: the chunk ends with what came, and the stream asks for the rest on its next media network (see
         * DefaultSabrChunkSource#onChunkLoadCompleted)
         */
        private IOException timeout(String reason) {
            Log.w(TAG, "Segment " + sequenceNumber + " asked for ahead: " + withHost(reason));

            return new HttpDataSourceException(new SocketTimeoutException(withHost(reason)), dataSpec, HttpDataSourceException.TYPE_READ);
        }

        private String withHost(String reason) {
            return reason + " (" + dataSpec.uri.getHost() + ")";
        }

        private void awaitBytes() throws InterruptedIOException {
            long endMs = SystemClock.elapsedRealtime() + WAIT_MS;

            try {
                while (size == position && !isDone && !isCanceled) {
                    long leftMs = endMs - SystemClock.elapsedRealtime();

                    if (leftMs <= 0) {
                        return;
                    }

                    wait(leftMs);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Canceled while waiting for a segment asked for ahead");
            }
        }
    }

    /**
     * The player's reads of a response asked for ahead. It fails to open when that didn't come.
     */
    private static final class FetchDataSource implements DataSource {
        private final Fetch fetch;
        @Nullable private Uri uri;

        FetchDataSource(Fetch fetch) {
            this.fetch = fetch;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            // The fetch's own source has the player's
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            uri = fetch.dataSpec.uri; // the server may be another one's

            // A load retried after an error opens it again (see ContainerMediaChunk#load): it was canceled then
            if (!fetch.awaitStart()) {
                throw new IOException(fetch.withHost("Segment " + fetch.sequenceNumber + " asked for ahead didn't come"));
            }

            return C.LENGTH_UNSET;
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            return readLength == 0 ? 0 : fetch.read(buffer, offset, readLength);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return uri;
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return Collections.emptyMap();
        }

        @Override
        public void close() {
            fetch.cancel();
        }
    }

    /**
     * Reads the response asked for ahead, else (it failed, or didn't come in time) asks upstream
     */
    @VisibleForTesting
    static final class PrefetchedDataSource implements DataSource {
        private final Fetch fetch;
        private final DataSource prefetched;
        private final DataSource upstream;
        private DataSource opened;

        PrefetchedDataSource(Fetch fetch, Tracker tracker, DataSource upstream) {
            this.fetch = fetch;
            this.prefetched = tracker.track(new FetchDataSource(fetch));
            this.upstream = upstream;
            opened = prefetched;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            upstream.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            opened = prefetched;

            try {
                return prefetched.open(dataSpec);
            } catch (InterruptedIOException e) {
                throw e; // the load was canceled
            } catch (IOException e) {
                Log.w(TAG, e.getMessage() + ": asking again");
                fetch.cancel();
                opened = upstream;
                return upstream.open(dataSpec);
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int readLength) throws IOException {
            return opened.read(buffer, offset, readLength);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return opened.getUri();
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return opened.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            opened.close();
        }
    }
}
