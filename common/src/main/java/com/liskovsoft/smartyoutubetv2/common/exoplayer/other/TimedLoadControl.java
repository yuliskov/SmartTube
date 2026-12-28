package com.liskovsoft.smartyoutubetv2.common.exoplayer.other;

import android.os.SystemClock;

import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.LoadControl;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.Renderer;
import com.google.android.exoplayer2.source.TrackGroupArray;
import com.google.android.exoplayer2.trackselection.TrackSelectionArray;
import com.google.android.exoplayer2.upstream.Allocator;
import com.google.android.exoplayer2.util.Util;

/**
 * The player's load control, whose decisions not to load are told to the timing of video starts (see LoadHolds). A source that loads to
 * be prepared always loads till its tracks are selected (see #shouldContinueLoading). And it loads while a renderer starves with the
 * loading held (see #isStarvedLoad).
 */
final class TimedLoadControl implements LoadControl, Player.EventListener {
    /**
     * While a renderer starves with the loading held, the most that's loaded past what was buffered when the hold was first let
     * through (see #isStarvedLoad): two video segments, or one of the audio's. A SABR answer with no media is asked again by the first
     * load let through, and a decoder that shows nothing of what it has isn't given the whole video.
     */
    @VisibleForTesting
    static final long STARVED_LOAD_US = 10_000_000;
    private final LoadControl mLoadControl;
    /**
     * A hold isn't let through with this much in the buffer or more: the heap's share (see ExoPlayerInitializer#applyByteLimit)
     */
    private final long mMaxBufferBytes;
    /**
     * Since the player was prepared or stopped: the tracks were selected, so the byte target is the buffer's (see
     * DefaultLoadControl#onTracksSelected)
     */
    private volatile boolean mIsTracksSelected;
    /**
     * Play is asked and the player buffers (see #onPlayerStateChanged): a renderer has nothing to play from where it is. Told on the
     * main thread, read on the playback one. Each time it begins has its own number.
     */
    private volatile boolean mIsStarving;
    private volatile int mStarveId;
    /**
     * Of the starve whose hold was last let through, on the playback thread: its number, and what was buffered at its first held
     * decision
     */
    private int mStarvedLoadId = -1;
    private long mStarvedBufferedUs = C.TIME_UNSET;

    TimedLoadControl(LoadControl loadControl) {
        this(loadControl, Long.MAX_VALUE);
    }

    /**
     * @param maxBufferBytes with this much in the buffer or more, a hold is never let through for a renderer that starves
     */
    TimedLoadControl(LoadControl loadControl, long maxBufferBytes) {
        mLoadControl = loadControl;
        mMaxBufferBytes = maxBufferBytes;
    }

    /**
     * The player's state, on the main thread: it buffers with play asked while a renderer can't play from where it is (a start, a
     * seek, a stall). Paused, nothing waits for the media.
     */
    @Override
    public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
        boolean isStarving = playWhenReady && playbackState == Player.STATE_BUFFERING;

        if (isStarving && !mIsStarving) {
            mStarveId++; // before the flag: a reader that sees the flag sees this starve's number
        }

        mIsStarving = isStarving;
    }

    @Override
    public void onPrepared() {
        mIsTracksSelected = false;
        mLoadControl.onPrepared();
    }

    @Override
    public void onTracksSelected(Renderer[] renderers, TrackGroupArray trackGroups, TrackSelectionArray trackSelections) {
        mLoadControl.onTracksSelected(renderers, trackGroups, trackSelections);
        mIsTracksSelected = true;
    }

    @Override
    public void onStopped() {
        mIsTracksSelected = false;
        mLoadControl.onStopped();
    }

    @Override
    public void onReleased() {
        mIsTracksSelected = false;
        mLoadControl.onReleased();
    }

    @Override
    public Allocator getAllocator() {
        return mLoadControl.getAllocator();
    }

    @Override
    public long getBackBufferDurationUs() {
        return mLoadControl.getBackBufferDurationUs();
    }

    @Override
    public boolean retainBackBufferFromKeyframe() {
        return mLoadControl.retainBackBufferFromKeyframe();
    }

    @Override
    public boolean shouldContinueLoading(long bufferedDurationUs, float playbackSpeed) {
        boolean isLoading = mLoadControl.shouldContinueLoading(bufferedDurationUs, playbackSpeed);

        // Asked before the tracks are selected, the source still preparing: DefaultLoadControl's byte target is 0 till they are (see
        // DefaultLoadControl#reset), reached at 0 bytes, and the high buffers put the bytes before the time (see
        // ExoPlayerInitializer#applyByteLimit), so it says no. A DASH or SABR source is prepared without loading, an HLS one loads
        // its first segment to learn its tracks: with the high-bitrate HLS merged in (dash+hls), it never was. 20TP218P: four starts
        // after its playlists loaded, "loading held, buffered 0.0 s, 0 MB" for 11-59 s each, none played.
        if (!isLoading && !mIsTracksSelected) {
            isLoading = true;
        }
        long allocatedBytes = mLoadControl.getAllocator().getTotalBytesAllocated();
        // The control's own decision: a hold let through below is a hold still, its buffer is as full as its limits allow (see
        // ErrorFixerController#checkHeldLoad)

        if (!isLoading && isStarvedLoad(bufferedDurationUs, allocatedBytes)) {
            return true;
        }

        return isLoading;
    }

    /**
     * The loading is held while play is asked and the player buffers: a renderer has nothing to play, and what's buffered is past it.
     * A SABR chunk's times are its request's guess: an answer with no media counts as a segment buffered, and a track that ends short
     * of the video's duration is "buffered" past its end. With the low buffer (it loads below 5 s) that figure stood at 5 s or more
     * with nothing to play, the load never went on, and the source was never asked again, so it told neither its next segment nor its
     * end. KWBGDHPX: 47 stalls with the loading held, all with the low buffer, 46 with 5.0-9.8 s "buffered": 32 at a video's end (20 s
     * on its last frame, 3 s since the end's own check) and 15 in mid-video (20 s each, then a reload). Let through, the source is
     * asked: it tells its end (see DefaultSabrChunkSource#getNextChunk) or loads the segment the answer didn't bring. As later
     * ExoPlayer versions fail on, "Playback stuck buffering and not loading".
     * <p>
     * Not past STARVED_LOAD_US more than was buffered when the starve's first hold was let through, nor with the heap's share of bytes
     * buffered (see ExoPlayerInitializer#applyByteLimit): a renderer that shows nothing of what it has (a stuck decoder, see
     * ErrorFixerController#checkHeldLoad) starves the same way, and more media doesn't help it.
     */
    private boolean isStarvedLoad(long bufferedDurationUs, long allocatedBytes) {
        if (!mIsStarving) {
            return false;
        }

        int starveId = mStarveId;

        if (starveId != mStarvedLoadId) {
            mStarvedLoadId = starveId;
            mStarvedBufferedUs = bufferedDurationUs;
        }

        return allocatedBytes < mMaxBufferBytes && bufferedDurationUs - mStarvedBufferedUs < STARVED_LOAD_US;
    }

    /**
     * A live stream's start at its head, or a seek there, buffers a segment more than the player's 2.5 s (see LiveStartBuffer). Any
     * other start's is the player's own, and so is a rebuffer's.
     */
    @Override
    public boolean shouldStartPlayback(long bufferedDurationUs, float playbackSpeed, boolean rebuffering) {
        boolean canStart = mLoadControl.shouldStartPlayback(bufferedDurationUs, playbackSpeed, rebuffering);

        if (rebuffering) {
            return canStart;
        }

        return LiveStartBuffer.shouldStart(canStart, Util.getPlayoutDurationForMediaDuration(bufferedDurationUs, playbackSpeed),
                SystemClock.elapsedRealtime());
    }
}
