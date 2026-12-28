package com.liskovsoft.smartyoutubetv2.common.exoplayer.other;

import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.StartPlaybackCheck;

/**
 * How much a live stream buffers before its start (or a seek in it) plays where its first media came from past the position asked
 * (its head: a stream with its DVR off, see SabrManifest#isPinnedToLiveEdge, or one the server answers so): a segment more than the
 * whole segments that make MIN_START_US, never less than the player's own (see ExoPlayerInitializer#createLoadControl). It plays as
 * near its end as the server put it, with nothing behind it to load ahead, and started on the player's own 2.5 s the first hiccup
 * drained it. PTVE2AZS: four starts of one stream asked 15.9 s behind the end and played from 4.0 s behind it, and #1 stalled 10.5 s
 * there; 6J5HH7NN 03:21:24 the same, stalled 23 s in. Waited for no longer than the stream takes to make two segments. What's
 * buffered is the media in hand there too: by the time the player asks, its position is where the media begins, not the one asked
 * (three streams with their DVR off on 2026-12-17, 1.2, 4.9 and 14.9 s past it: position 23:59:46.3 for a seek to 23:59:45.0, 1.6
 * then 4.98 s buffered of its first 5 s segment). Only a start whose audio comes last is asked with the gap in it, once, and plays at
 * once as before.
 * <p>
 * Any other start keeps the player's own 2.5 s: a video's was measured on 2026-12-10 and kept, and a live stream served where it was
 * asked buffers its second 2 s segment before it plays, as it always did. So does a rebuffer.
 * <p>
 * Of the source built last (see ExoMediaSourceFactory): told on the main thread, read on the playback one.
 */
public final class LiveStartBuffer {
    /**
     * Whole segments of its stream that make this much, and one more, are what a start at its head buffers: two of 2 s, three of 1 s
     */
    @VisibleForTesting
    static final long MIN_START_US = 2_000_000;
    /**
     * Short of its whole segments by this much, a start at the head plays: a live stream is joined 100 ms into the segment that has its
     * position (see VideoStateController#getLiveJoinMs), and the segment's first keyframe may come a few frames later
     */
    @VisibleForTesting
    static final long JOIN_SLACK_US = 250_000;
    /**
     * Of the player's load control (see #onLimits): what a start and a rebuffer need. ExoPlayer's defaults till told.
     */
    private static volatile long sStartUs = 2_500_000;
    private static volatile long sRebufferUs = 5_000_000;
    /**
     * How long the segments of the live stream playing are, C.TIME_UNSET for a video or when not known (e.g. a DASH or HLS URL)
     */
    private static volatile long sSegmentUs = C.TIME_UNSET;
    /**
     * The stream's server plays it at one position only (see SabrManifest#isPinnedToLiveEdge)
     */
    private static volatile boolean sIsHeadOnly;
    /**
     * The first media loaded began more than a segment past the position asked (see #onFirstMedia)
     */
    private static volatile boolean sIsFromHead;
    /**
     * Since when the start has the player's own (SystemClock#elapsedRealtime), -1 while it hasn't: the head's segment more is waited
     * for from then (see #shouldStart)
     */
    private static volatile long sReadyAtMs = -1;

    private LiveStartBuffer() {
    }

    /**
     * The player's own limits (see ExoPlayerInitializer#createLoadControl)
     */
    public static void onLimits(int bufferForPlaybackMs, int bufferForPlaybackAfterRebufferMs) {
        sStartUs = C.msToUs(bufferForPlaybackMs);
        sRebufferUs = C.msToUs(bufferForPlaybackAfterRebufferMs);
    }

    /**
     * A source is built for the player
     *
     * @param segmentDurationUs how long a live stream's segments are, C.TIME_UNSET (or none above 0) for a video, a stream that ended
     *                          or a source whose segments aren't known
     * @param isHeadOnly the stream's server plays it at one position only, whatever time is asked
     */
    public static void onSource(long segmentDurationUs, boolean isHeadOnly) {
        sSegmentUs = segmentDurationUs > 0 ? segmentDurationUs : C.TIME_UNSET;
        sIsHeadOnly = segmentDurationUs > 0 && isHeadOnly;
        sIsFromHead = false;
        sReadyAtMs = -1;
    }

    /**
     * A track's first media segment loaded (see VideoStarts#onLoad): one that begins more than a segment past the position asked came
     * from the stream's head, not from where it was asked
     *
     * @param askedMs where the playback was sent, -1 for not known
     * @param mediaStartMs where the segment begins as its server said, -1 for not known
     */
    public static void onFirstMedia(long askedMs, long mediaStartMs) {
        long segmentUs = sSegmentUs;

        if (segmentUs > 0 && askedMs >= 0 && mediaStartMs >= 0 && C.msToUs(mediaStartMs - askedMs) > segmentUs) {
            sIsFromHead = true;
        }
    }

    /**
     * Whether a start or a seek's buffering plays (see TimedLoadControl#shouldStartPlayback), on the playback thread: the load
     * control's own answer for anything but a live stream played at its head whose segments are known. What it needed is told to the
     * start's record (see StartPlaybackCheck).
     *
     * @param canStart the load control's own answer
     * @param playoutBufferedUs what's buffered, at the playback's speed
     * @param nowMs SystemClock#elapsedRealtime
     */
    static boolean shouldStart(boolean canStart, long playoutBufferedUs, long nowMs) {
        long segmentUs = sSegmentUs;

        if (segmentUs <= 0 || !(sIsHeadOnly || sIsFromHead)) {
            return canStart;
        }

        long startUs = sStartUs;
        long readyAtMs = sReadyAtMs;

        if (playoutBufferedUs < startUs) {
            // Not there yet, or sent elsewhere since (a seek): the wait for the segment more begins anew
            sReadyAtMs = readyAtMs = -1;
        } else if (readyAtMs < 0) {
            sReadyAtMs = readyAtMs = nowMs;
        }

        // The segment more, while the stream may still be making it: one that hasn't come in two segments' time isn't waited for
        if (readyAtMs >= 0 && nowMs - readyAtMs >= 2 * C.usToMs(segmentUs)) {
            return canStart;
        }

        long neededUs = getHeadStartUs(startUs, sRebufferUs, segmentUs);
        StartPlaybackCheck.onLoadControl(playoutBufferedUs, neededUs);

        // Below its own time, the load control's yes is its byte target's (the buffer is full): never held past that
        return playoutBufferedUs >= neededUs || canStart && playoutBufferedUs < startUs;
    }

    /**
     * What a live start needs where its first media came from the stream's head: a segment more than the whole segments that make
     * MIN_START_US, less the join's slack, e.g. 3.75 s of 2 s segments, 2.75 s of 1 s ones. No more than a rebuffer's less the slack
     * (4.75 s of 5 s segments, the one the head gave), and never less than the player's own.
     */
    @VisibleForTesting
    static long getHeadStartUs(long startUs, long rebufferUs, long segmentUs) {
        long headUs = Math.min((getSegments(segmentUs) + 1) * segmentUs, Math.max(rebufferUs, startUs)) - JOIN_SLACK_US;

        return Math.max(headUs, startUs);
    }

    private static long getSegments(long segmentUs) {
        return Math.max(1, (MIN_START_US + segmentUs - 1) / segmentUs);
    }

    @VisibleForTesting
    static void resetForTesting() {
        sStartUs = 2_500_000;
        sRebufferUs = 5_000_000;
        onSource(C.TIME_UNSET, false);
    }
}
