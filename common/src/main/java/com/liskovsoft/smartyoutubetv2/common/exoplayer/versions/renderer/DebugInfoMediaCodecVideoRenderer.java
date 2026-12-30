package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer;

import android.content.Context;
import android.media.MediaCodec;
import android.os.Build.VERSION;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Surface;
import androidx.annotation.Nullable;
import com.google.android.exoplayer2.ExoPlaybackException;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.decoder.DecoderInputBuffer;
import com.google.android.exoplayer2.drm.DrmSessionManager;
import com.google.android.exoplayer2.drm.FrameworkMediaCrypto;
import com.google.android.exoplayer2.mediacodec.MediaCodecInfo;
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector;
import com.google.android.exoplayer2.util.MimeTypes;
import com.google.android.exoplayer2.video.MediaCodecVideoRenderer;
import com.google.android.exoplayer2.video.VideoRendererEventListener;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.ExoUtils;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;

import java.nio.ByteBuffer;

public class DebugInfoMediaCodecVideoRenderer extends MediaCodecVideoRenderer {
    private static final String TAG = DebugInfoMediaCodecVideoRenderer.class.getSimpleName();
    private int mFrameIndex;
    private boolean mIsSetOutputSurfaceWorkaroundEnabled;
    private OutputFpsLimiter mFpsLimiter = new OutputFpsLimiter(OutputFpsLimiter.AUTO);
    private Format mInputFormat;
    private float mDecodeBudget;

    // Exo 2.9
    //public DebugInfoMediaCodecVideoRenderer(Context context, MediaCodecSelector mediaCodecSelector, long allowedJoiningTimeMs,
    //                                     @Nullable DrmSessionManager<FrameworkMediaCrypto> drmSessionManager, boolean playClearSamplesWithoutKeys,
    //                                     @Nullable Handler eventHandler, @Nullable VideoRendererEventListener eventListener,
    //                                     int maxDroppedFramesToNotify) {
    //    super(context, mediaCodecSelector, allowedJoiningTimeMs, drmSessionManager, playClearSamplesWithoutKeys, eventHandler, eventListener,
    //            maxDroppedFramesToNotify);
    //}

    // Exo 2.10, 2.11
    public DebugInfoMediaCodecVideoRenderer(Context context, MediaCodecSelector mediaCodecSelector, long allowedJoiningTimeMs,
                                            @Nullable DrmSessionManager<FrameworkMediaCrypto> drmSessionManager, boolean playClearSamplesWithoutKeys, boolean enableDecoderFallback, @Nullable Handler eventHandler, @Nullable VideoRendererEventListener eventListener, int maxDroppedFramesToNotify) {
        super(context, mediaCodecSelector, allowedJoiningTimeMs, drmSessionManager, playClearSamplesWithoutKeys, enableDecoderFallback, eventHandler, eventListener, maxDroppedFramesToNotify);
    }

    // Exo 2.12, 2.13
    //public DebugInfoMediaCodecVideoRenderer(Context context, MediaCodecSelector mediaCodecSelector, long allowedJoiningTimeMs,
    //                                     boolean enableDecoderFallback, @Nullable Handler eventHandler,
    //                                     @Nullable VideoRendererEventListener eventListener, int maxDroppedFramesToNotify) {
    //    super(context, mediaCodecSelector, allowedJoiningTimeMs, enableDecoderFallback, eventHandler, eventListener, maxDroppedFramesToNotify);
    //}

    @Override
    protected CodecMaxValues getCodecMaxValues(
            MediaCodecInfo codecInfo, Format format, Format[] streamFormats) {
        ExoUtils.updateVideoDecoderInfo(codecInfo);

        return super.getCodecMaxValues(codecInfo, format, streamFormats);
    }

    // Measure real fps.
    // Note, that you can't accurate measure frame rate because actual frame rate is the average frame rate for the whole video track!
    // 29.97fps test: https://www.youtube.com/watch?v=LXb3EKWsInQ (Costa Rica)
    // More info: https://github.com/google/ExoPlayer/issues/4088
    //@Override
    //protected void renderOutputBuffer(MediaCodec codec, int index, long presentationTimeUs) {
    //    super.renderOutputBuffer(codec, index, presentationTimeUs);
    //}
    //
    //@Override
    //protected void renderOutputBufferV21(MediaCodec codec, int index, long presentationTimeUs, long releaseTimeNs) {
    //    super.renderOutputBufferV21(codec, index, presentationTimeUs, releaseTimeNs);
    //
    //    mFrameIndex++;
    //
    //    Log.d(TAG, "Real fps: %s", 1_000_000f / (presentationTimeUs / mFrameIndex));
    //}

    /**
     * Cap on-screen fps (see {@link OutputFpsLimiter}) when playing faster than 1x (e.g. 60fps video at 2x = 120fps -> lags on weak boxes).<br/>
     * Extra frames are skipped without rendering, so the resolution stays the same.
     */
    @Override
    protected boolean processOutputBuffer(long positionUs, long elapsedRealtimeUs, MediaCodec codec, ByteBuffer buffer, int bufferIndex,
                                          int bufferFlags, long bufferPresentationTimeUs, boolean isDecodeOnlyBuffer, boolean isLastBuffer,
                                          Format format) throws ExoPlaybackException {
        float speed = getRendererOperatingRate();
        mFpsLimiter.setSpeed(speed, SystemClock.elapsedRealtime());
        if (!isDecodeOnlyBuffer && !isLastBuffer && mFpsLimiter.shouldSkip(bufferPresentationTimeUs, speed)) {
            skipOutputBuffer(codec, bufferIndex, bufferPresentationTimeUs);
            return true;
        }

        boolean processed = super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags,
                bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format);

        if (processed) {
            mFpsLimiter.onOutput(bufferPresentationTimeUs, speed);
        }

        return processed;
    }

    @Override
    protected void updateDroppedBufferCounters(int droppedBufferCount) {
        super.updateDroppedBufferCounters(droppedBufferCount);

        // A lower cap unloads only the AVC decoder (see shouldSkipInputBuffer). Other codecs would just lose frames.
        if (getRendererOperatingRate() > 1 && isAvc(mInputFormat)) {
            mFpsLimiter.onDropped(droppedBufferCount, SystemClock.elapsedRealtime());
        }
    }

    @Override
    protected void onInputFormatChanged(Format newFormat) throws ExoPlaybackException {
        super.onInputFormatChanged(newFormat);
        mInputFormat = newFormat;

        if (!isAvc(newFormat)) {
            mFpsLimiter.reset();
        }
    }

    @Override
    protected void onPositionReset(long positionUs, boolean joining) throws ExoPlaybackException {
        super.onPositionReset(positionUs, joining);
        mFpsLimiter.onPositionReset(SystemClock.elapsedRealtime());
    }

    private static boolean isAvc(Format format) {
        return format != null && MimeTypes.VIDEO_H264.equals(format.sampleMimeType);
    }

    /**
     * Weak decoders can't do 60fps at 2x (120 decoded fps). For AVC, drop non-reference frames (nal_ref_idc == 0)
     * before decoding, just enough to keep the decode rate near the output fps cap. Resolution stays the same.<br/>
     * VP9/AV1 from YouTube have no such frames, so they aren't affected.
     */
    @Override
    protected boolean shouldSkipInputBuffer(DecoderInputBuffer buffer) {
        float speed = getRendererOperatingRate();
        Format format = mInputFormat;

        if (speed <= 1 || !isAvc(format) || format.frameRate <= 0) {
            mDecodeBudget = 0;
            return false;
        }

        // Fraction of frames we can afford to decode, accumulated per frame (decode order)
        mDecodeBudget = Math.min(mDecodeBudget + mFpsLimiter.getFps() / (format.frameRate * speed), 2); // 2: keep the remainder

        if (mDecodeBudget >= 1 || buffer.isKeyFrame() || !isNonReferenceAvcFrame(buffer)) {
            mDecodeBudget = Math.max(mDecodeBudget - 1, -1);
            return false;
        }

        return true;
    }

    /**
     * Sample data is Annex-B (start codes). Looks at the first slice NAL (type 1 or 5).
     */
    static boolean isNonReferenceAvcFrame(DecoderInputBuffer buffer) {
        ByteBuffer data = buffer.data;
        int end = data.position();
        int zeros = 0;
        for (int i = 0; i < end; i++) {
            int b = data.get(i) & 0xFF;
            if (b == 0) {
                zeros++;
                continue;
            }
            if (b == 1 && zeros >= 2 && i + 1 < end) {
                int header = data.get(i + 1) & 0xFF;
                int type = header & 0x1F;
                if (type == 1 || type == 5) {
                    return (header & 0x60) == 0;
                }
            }
            zeros = 0;
        }
        return false;
    }

    @Override
    protected boolean codecNeedsSetOutputSurfaceWorkaround(String name) {
        // Null surface error on Android 9 (VERSION.SDK_INT >= 28) and above (appears on background audio playback)
        // Need to be enabled on older version of ExoPlayer (e.g. 2.10.6).
        // It's because there's no tweaks for modern devices.
        return mIsSetOutputSurfaceWorkaroundEnabled || super.codecNeedsSetOutputSurfaceWorkaround(name);
    }

    /**
     * Null surface error on Android 9 (VERSION.SDK_INT >= 28) and above (appears on background audio playback)<br/>
     * Need to be enabled on older version of ExoPlayer (e.g. 2.10.6).<br/>
     * It's because there's no tweaks for modern devices.
     */
    public void enableSetOutputSurfaceWorkaround(boolean enable) {
        mIsSetOutputSurfaceWorkaroundEnabled = enable;
    }

    /** @param fpsLimit see {@link PlayerTweaksData#getSpeedFpsLimit()} */
    public void setSpeedFpsLimit(int fpsLimit) {
        mFpsLimiter = new OutputFpsLimiter(fpsLimit);
    }
}
