package com.liskovsoft.smartyoutubetv2.tv.ui.common;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Frosted glass background (modern layout).<br/>
 * Android 12+ with a {@link GlassSourceLayout}: live blur of the content behind the host (follows every change under the panel).<br/>
 * Older Android has no live blur (a snapshot gets stale when the content changes), so a solid fallback color is drawn.
 */
public class GlassDrawable extends Drawable {
    private static final int DOWNSCALE = 8;
    private static final float SATURATION = 1.3f;
    private static final float LIVE_BLUR_RADIUS = 6f; // in downscaled pixels
    private final View mHost;
    private final float mRadius;
    private final int mTintColor;
    private final int mFallbackColor;
    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int mHighlightColor;
    private final RectF mRect = new RectF();
    private final RectF mStrokeRect = new RectF();
    private final Path mClipPath = new Path();
    private final int[] mLocation = new int[2];
    private final int[] mDrawnLocation = new int[2];
    private GlassSourceLayout mSource;
    private RenderNode mLiveNode;
    private final int[] mSourceLocation = new int[2];

    public GlassDrawable(View host, float radius, int tintColor, int fallbackColor, int highlightColor, int strokeColor, float strokeWidth) {
        mHost = host;
        mRadius = radius;
        mTintColor = tintColor;
        mFallbackColor = fallbackColor;
        mHighlightColor = highlightColor;
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setColor(strokeColor);
        mStrokePaint.setStrokeWidth(strokeWidth);
    }

    /**
     * Content to blur live (Android 12+)
     */
    public void setSource(@Nullable GlassSourceLayout source) {
        mSource = source;
        invalidateSelf();
    }

    private boolean isLive() {
        return mSource != null && GlassSourceLayout.isLiveSupported();
    }

    /**
     * The live blur has to follow the host's position. Call it before every frame (see ViewTreeObserver.OnPreDrawListener).
     */
    public void checkPosition() {
        if (!isLive()) {
            return;
        }

        mHost.getLocationInWindow(mLocation);

        if (mLocation[0] != mDrawnLocation[0] || mLocation[1] != mDrawnLocation[1]) {
            invalidateSelf();
        }
    }

    public void release() {
        mSource = null;

        if (Build.VERSION.SDK_INT >= 31 && mLiveNode != null) {
            mLiveNode.discardDisplayList();
            mLiveNode = null;
        }
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        mRect.set(bounds);
        mClipPath.reset();
        mClipPath.addRoundRect(mRect, mRadius, mRadius, Path.Direction.CW);
        // Soft light from the top edge
        mHighlightPaint.setShader(new LinearGradient(0, bounds.top, 0, bounds.top + bounds.height() * 0.5f,
                mHighlightColor, mHighlightColor & 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (mRect.isEmpty()) {
            return;
        }

        int save = canvas.save();
        canvas.clipPath(mClipPath);

        if (drawLive(canvas)) {
            mFillPaint.setColor(mTintColor);
        } else {
            mFillPaint.setColor(mFallbackColor);
        }

        canvas.drawRect(mRect, mFillPaint);
        canvas.drawRect(mRect, mHighlightPaint);
        canvas.restoreToCount(save);

        float inset = mStrokePaint.getStrokeWidth() / 2;
        mStrokeRect.set(mRect);
        mStrokeRect.inset(inset, inset);
        canvas.drawRoundRect(mStrokeRect, mRadius, mRadius, mStrokePaint);
    }

    /**
     * Draws the source content, downscaled and blurred on the GPU, at the host's position
     */
    private boolean drawLive(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 31 || !isLive() || !canvas.isHardwareAccelerated()) {
            return false;
        }

        RenderNode content = mSource.getContentNode();
        View root = mHost.getRootView();
        int width = root.getWidth();
        int height = root.getHeight();

        if (content == null || width <= 0 || height <= 0) {
            return false;
        }

        if (mLiveNode == null) {
            mLiveNode = new RenderNode("GlassBlur");
            ColorMatrix saturation = new ColorMatrix();
            saturation.setSaturation(SATURATION);
            mLiveNode.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(saturation)),
                    RenderEffect.createBlurEffect(LIVE_BLUR_RADIUS, LIVE_BLUR_RADIUS, Shader.TileMode.CLAMP)));
        }

        int liveWidth = Math.max(1, width / DOWNSCALE);
        int liveHeight = Math.max(1, height / DOWNSCALE);
        mLiveNode.setPosition(0, 0, liveWidth, liveHeight);
        mSource.getLocationInWindow(mSourceLocation);

        // Window coordinates, downscaled: the blur is cheap and wide
        RecordingCanvas liveCanvas = mLiveNode.beginRecording();
        try {
            liveCanvas.drawColor(0xFF000000);
            liveCanvas.scale(liveWidth / (float) width, liveHeight / (float) height);
            Drawable windowBackground = root.getBackground();
            if (windowBackground != null) {
                windowBackground.draw(liveCanvas);
            }
            liveCanvas.translate(mSourceLocation[0], mSourceLocation[1]);
            liveCanvas.drawRenderNode(content);
        } finally {
            mLiveNode.endRecording();
        }

        mHost.getLocationInWindow(mDrawnLocation);
        int save = canvas.save();
        // Window coordinates -> host coordinates
        canvas.translate(-mDrawnLocation[0], -mDrawnLocation[1]);
        canvas.scale(width / (float) liveWidth, height / (float) liveHeight);
        canvas.drawRenderNode(mLiveNode);
        canvas.restoreToCount(save);

        return true;
    }

    @Override
    public void getOutline(@NonNull Outline outline) {
        outline.setRoundRect(getBounds(), mRadius);
    }

    @Override
    public void setAlpha(int alpha) {
        // Host view alpha is used instead
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        // Not supported
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
