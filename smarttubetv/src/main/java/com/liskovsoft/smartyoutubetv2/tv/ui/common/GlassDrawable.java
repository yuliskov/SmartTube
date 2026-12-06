package com.liskovsoft.smartyoutubetv2.tv.ui.common;

import android.app.Activity;
import android.graphics.Bitmap;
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
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Frosted glass background (modern layout).<br/>
 * Android has no backdrop blur for views, so a downscaled copy of the window is taken (see {@link #capture}),
 * blurred once and drawn behind the host at its current on-screen position (stays aligned while the host slides).<br/>
 * Until a capture is available (or below Android 8) a solid fallback color is drawn.<br/>
 * Android 12+ with a {@link GlassSourceLayout}: live blur of the content instead (follows every change under the panel).
 */
public class GlassDrawable extends Drawable {
    private static final int DOWNSCALE = 8;
    private static final int BLUR_RADIUS = 4; // in downscaled pixels
    private static final int BLUR_PASSES = 3; // three box blurs look like a gaussian one
    private static final float SATURATION = 1.3f;
    private static final float LIVE_BLUR_RADIUS = 6f; // in downscaled pixels
    private final View mHost;
    private final float mRadius;
    private final int mTintColor;
    private final int mFallbackColor;
    private final Paint mBlurPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int mHighlightColor;
    private final RectF mRect = new RectF();
    private final RectF mStrokeRect = new RectF();
    private final Path mClipPath = new Path();
    private final int[] mLocation = new int[2];
    private final int[] mDrawnLocation = new int[2];
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Bitmap mBlur;
    private float mScaleX;
    private float mScaleY;
    private boolean mCapturing;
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

        ColorMatrix saturation = new ColorMatrix();
        saturation.setSaturation(SATURATION);
        mBlurPaint.setColorFilter(new ColorMatrixColorFilter(saturation));
    }

    /**
     * Content to blur live (Android 12+). The snapshot ({@link #capture}) isn't needed then.
     */
    public void setSource(@Nullable GlassSourceLayout source) {
        mSource = source;
        invalidateSelf();
    }

    private boolean isLive() {
        return mSource != null && GlassSourceLayout.isLiveSupported();
    }

    /**
     * Takes a blurred copy of what's on the screen now. Call it before the host appears.
     */
    public void capture(@Nullable Activity activity) {
        if (Build.VERSION.SDK_INT < 26 || activity == null || mCapturing || isLive()) {
            return;
        }

        Window window = activity.getWindow();
        View decor = window != null ? window.peekDecorView() : null;

        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0) {
            return;
        }

        int width = decor.getWidth();
        int height = decor.getHeight();
        Bitmap bitmap;

        try {
            bitmap = Bitmap.createBitmap(Math.max(1, width / DOWNSCALE), Math.max(1, height / DOWNSCALE), Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return;
        }

        mCapturing = true;

        try {
            // The window is scaled down to fit the bitmap
            PixelCopy.request(window, bitmap, result -> {
                mCapturing = false;

                if (result != PixelCopy.SUCCESS) {
                    bitmap.recycle();
                    return;
                }

                blur(bitmap);
                Bitmap old = mBlur;
                mBlur = bitmap;
                mScaleX = width / (float) bitmap.getWidth();
                mScaleY = height / (float) bitmap.getHeight();
                invalidateSelf();

                if (old != null) {
                    old.recycle();
                }
            }, mHandler);
        } catch (IllegalArgumentException e) {
            // Window has no surface yet
            mCapturing = false;
            bitmap.recycle();
        }
    }

    /**
     * The blurred copy has to follow the host's position. Call it before every frame (see ViewTreeObserver.OnPreDrawListener).
     */
    public void checkPosition() {
        if (mBlur == null && !isLive()) {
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

        if (mBlur != null) {
            mBlur.recycle();
            mBlur = null;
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
        } else if (mBlur != null && !mBlur.isRecycled()) {
            mHost.getLocationInWindow(mDrawnLocation);
            int blurSave = canvas.save();
            // Window coordinates -> host coordinates
            canvas.translate(-mDrawnLocation[0], -mDrawnLocation[1]);
            canvas.scale(mScaleX, mScaleY);
            canvas.drawBitmap(mBlur, 0, 0, mBlurPaint);
            canvas.restoreToCount(blurSave);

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

    private static void blur(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        int[] temp = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);

        for (int i = 0; i < BLUR_PASSES; i++) {
            boxBlur(pixels, temp, width, height, BLUR_RADIUS, true);
            boxBlur(temp, pixels, width, height, BLUR_RADIUS, false);
        }

        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    /**
     * One dimensional box blur with a running sum, edges are clamped
     */
    private static void boxBlur(int[] in, int[] out, int width, int height, int radius, boolean horizontal) {
        int lines = horizontal ? height : width;
        int length = horizontal ? width : height;
        int step = horizontal ? 1 : width;
        int div = radius * 2 + 1;

        for (int line = 0; line < lines; line++) {
            int start = horizontal ? line * width : line;
            int sumR = 0, sumG = 0, sumB = 0;

            for (int i = -radius; i <= radius; i++) {
                int p = in[start + clamp(i, length) * step];
                sumR += (p >> 16) & 0xFF;
                sumG += (p >> 8) & 0xFF;
                sumB += p & 0xFF;
            }

            for (int i = 0; i < length; i++) {
                out[start + i * step] = 0xFF000000 | ((sumR / div) << 16) | ((sumG / div) << 8) | (sumB / div);

                int removed = in[start + clamp(i - radius, length) * step];
                int added = in[start + clamp(i + radius + 1, length) * step];
                sumR += ((added >> 16) & 0xFF) - ((removed >> 16) & 0xFF);
                sumG += ((added >> 8) & 0xFF) - ((removed >> 8) & 0xFF);
                sumB += (added & 0xFF) - (removed & 0xFF);
            }
        }
    }

    private static int clamp(int index, int length) {
        return index < 0 ? 0 : index >= length ? length - 1 : index;
    }
}
