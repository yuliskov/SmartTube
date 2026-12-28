package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.cover;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.TimeAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.CircleCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

/**
 * Shown instead of the clip: the track cover with a spinning vinyl record over the blurred background.
 */
public class MusicCoverView extends FrameLayout {
    private static final String COVER_URL = "https://i.ytimg.com/vi/%s/maxresdefault.jpg";
    private static final String COVER_FALLBACK_URL = "https://i.ytimg.com/vi/%s/mqdefault.jpg"; // no black bars, always exists
    private static final int COVER_SIZE_PX = 600;
    private static final int BLUR_WIDTH_PX = 24; // the tiny image becomes blurred when stretched to the screen
    private static final int BLUR_HEIGHT_PX = 14;
    private static final int SLIDE_MS = 900;
    private static final float VINYL_SHIFT = 0.45f; // the visible part of the record relative to the cover size
    private static final float SPIN_DEG_PER_MS = 0.06f; // one turn in 6 sec
    private static final float SPIN_INERTIA_MS = 500;
    private final ImageView mBackground;
    private final FrameLayout mArt;
    private final FrameLayout mVinyl;
    private final ImageView mLabel;
    private final ImageView mCover;
    private final LinearLayout mText;
    private final TextView mTitle;
    private final TextView mAuthor;
    private final TimeAnimator mSpin;
    private final ObjectAnimator mDrift;
    private String mVideoId;
    private boolean mIsPlaying;
    private float mSpinSpeed;

    public MusicCoverView(@NonNull Context context) {
        this(context, null);
    }

    public MusicCoverView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        setBackgroundColor(Color.BLACK);

        mBackground = new ImageView(context);
        mBackground.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mBackground.setColorFilter(Color.argb(150, 0, 0, 0));
        addView(mBackground, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mArt = new FrameLayout(context);
        mArt.setClipChildren(false);
        addView(mArt);

        mVinyl = new VinylLayout(context);
        mVinyl.setLayerType(View.LAYER_TYPE_HARDWARE, null); // rotate the ready texture
        mLabel = new ImageView(context);
        mVinyl.addView(mLabel);
        mArt.addView(mVinyl);

        mCover = new ImageView(context);
        mCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mArt.addView(mCover);

        mText = new LinearLayout(context);
        mText.setOrientation(LinearLayout.VERTICAL);
        mTitle = createText(context, Color.WHITE);
        mAuthor = createText(context, Color.argb(180, 255, 255, 255));
        mText.addView(mTitle);
        mText.addView(mAuthor);
        addView(mText);

        mSpin = new TimeAnimator();
        mSpin.setTimeListener((animation, totalMs, deltaMs) -> spin(deltaMs));

        mDrift = ObjectAnimator.ofPropertyValuesHolder(mBackground,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1.2f, 1.6f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.2f, 1.6f),
                PropertyValuesHolder.ofFloat(View.ROTATION, -4, 4));
        mDrift.setDuration(20_000);
        mDrift.setRepeatCount(ValueAnimator.INFINITE);
        mDrift.setRepeatMode(ValueAnimator.REVERSE);
        mDrift.setInterpolator(new AccelerateDecelerateInterpolator());
    }

    /**
     * @param video the track or null to hide the cover
     */
    public void update(@Nullable Video video, boolean isPlaying) {
        if (video == null || video.videoId == null) {
            hide();
            return;
        }

        setVisibility(VISIBLE);

        mTitle.setText(video.getTitleFull());
        String author = video.getAuthor();
        mAuthor.setText(author != null ? author.replace(" - Topic", "") : null); // auto-generated music channels

        if (!Helpers.equals(mVideoId, video.videoId)) {
            mVideoId = video.videoId;
            loadCover();
            animateNewTrack();
        }

        setPlaying(isPlaying);
    }

    private void hide() {
        if (getVisibility() == GONE) {
            return;
        }

        setVisibility(GONE);
        stopAnimations();
        mVideoId = null;
        mIsPlaying = false;
    }

    private void loadCover() {
        load(mBackground, new RequestOptions().centerCrop().override(BLUR_WIDTH_PX, BLUR_HEIGHT_PX));
        load(mCover, new RequestOptions().transform(new CenterCrop(), new RoundedCorners(COVER_SIZE_PX / 30)).override(COVER_SIZE_PX));
        load(mLabel, new RequestOptions().transform(new CircleCrop()).override(COVER_SIZE_PX / 3));
    }

    private void load(ImageView view, RequestOptions options) {
        // The application context: the activity may be already destroyed
        Context context = getContext().getApplicationContext();
        Glide.with(context)
                .load(String.format(COVER_URL, mVideoId))
                .apply(options)
                .error(Glide.with(context).load(String.format(COVER_FALLBACK_URL, mVideoId)).apply(options))
                .into(view);
    }

    private void animateNewTrack() {
        mCover.setScaleX(0.7f);
        mCover.setScaleY(0.7f);
        mCover.setAlpha(0f);
        mCover.animate().scaleX(1).scaleY(1).alpha(1).setDuration(SLIDE_MS).setInterpolator(new OvershootInterpolator());
        mText.setAlpha(0f);
        mText.animate().alpha(1).setDuration(SLIDE_MS);
        // The record of the new track slides out from behind the cover
        mIsPlaying = false;
        moveArt(false);
    }

    private void setPlaying(boolean isPlaying) {
        if (mIsPlaying == isPlaying) {
            return;
        }

        mIsPlaying = isPlaying;

        moveArt(true);

        updateAnimations();
    }

    private void updateAnimations() {
        // Don't animate in background (Home button, background playback)
        if (getWindowVisibility() != VISIBLE) {
            mSpin.cancel();
            mDrift.pause();
            return;
        }

        if (mIsPlaying) {
            if (!mSpin.isStarted()) {
                mSpin.start();
            }

            if (mDrift.isPaused()) {
                mDrift.resume();
            } else if (!mDrift.isStarted()) {
                mDrift.start();
            }
        } else {
            mDrift.pause(); // the record stops itself by inertia
        }
    }

    /**
     * Playing: the record is slid out, the cover with the record are centered together.<br/>
     * Paused: the record is hidden, only the cover is centered.
     */
    private void moveArt(boolean animated) {
        int size = mCover.getLayoutParams().width;
        float vinylX = mIsPlaying ? size * VINYL_SHIFT : 0;
        float artX = mIsPlaying ? 0 : size * VINYL_SHIFT / 2;

        if (animated) {
            mVinyl.animate().translationX(vinylX).setDuration(SLIDE_MS).setInterpolator(new AccelerateDecelerateInterpolator());
            mArt.animate().translationX(artX).setDuration(SLIDE_MS).setInterpolator(new AccelerateDecelerateInterpolator());
        } else {
            mVinyl.animate().cancel();
            mArt.animate().cancel();
            mVinyl.setTranslationX(vinylX);
            mArt.setTranslationX(artX);
        }
    }

    private void spin(long deltaMs) {
        float targetSpeed = mIsPlaying ? SPIN_DEG_PER_MS : 0;
        mSpinSpeed += (targetSpeed - mSpinSpeed) * Math.min(1, deltaMs / SPIN_INERTIA_MS);
        mVinyl.setRotation((mVinyl.getRotation() + mSpinSpeed * deltaMs) % 360);

        if (!mIsPlaying && mSpinSpeed < SPIN_DEG_PER_MS / 50) {
            mSpinSpeed = 0;
            mSpin.cancel();
        }
    }

    private void stopAnimations() {
        mSpin.cancel();
        mSpinSpeed = 0;
        mDrift.cancel();
        mVinyl.animate().cancel();
        mArt.animate().cancel();
        mCover.animate().cancel();
        mText.animate().cancel();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);

        if (mDrift != null) { // called from the super constructor on some devices
            updateAnimations();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopAnimations(); // endless animations leak the view
        mVideoId = null;
    }

    /**
     * All sizes depend on the height because the player may be in the PIP window
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);

        int size = h / 2;
        int vinylSize = size * 94 / 100;

        setSize(mCover, size, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        setSize(mVinyl, vinylSize, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        ((LayoutParams) mVinyl.getLayoutParams()).leftMargin = (size - vinylSize) / 2;
        setSize(mLabel, vinylSize / 3, Gravity.CENTER);

        // The free space at the right is for the record
        LayoutParams art = new LayoutParams(Math.round(size * (1 + VINYL_SHIFT)), size, Gravity.CENTER_HORIZONTAL);
        art.topMargin = h * 13 / 100;
        mArt.setLayoutParams(art);

        LayoutParams text = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        text.topMargin = h * 68 / 100;
        text.leftMargin = text.rightMargin = w / 8;
        mText.setLayoutParams(text);
        mTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.05f);
        mAuthor.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.032f);

        moveArt(false);
        post(this::requestLayout); // the params changed inside the layout pass are ignored
    }

    private static void setSize(View view, int size, int gravity) {
        view.setLayoutParams(new LayoutParams(size, size, gravity));
    }

    private static TextView createText(Context context, int color) {
        TextView view = new TextView(context);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private static class VinylLayout extends FrameLayout {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public VinylLayout(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float center = getWidth() / 2f;

            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(Color.rgb(16, 16, 16));
            canvas.drawCircle(center, center, center, mPaint);

            // Grooves
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(Math.max(1, center / 200));
            mPaint.setColor(Color.rgb(42, 42, 42));
            for (float radius = 0.4f; radius < 0.97f; radius += 0.03f) {
                canvas.drawCircle(center, center, center * radius, mPaint);
            }

            // Light reflections. Without them the rotation isn't visible.
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(Color.argb(28, 255, 255, 255));
            canvas.drawArc(0, 0, getWidth(), getHeight(), 20, 28, true, mPaint);
            canvas.drawArc(0, 0, getWidth(), getHeight(), 200, 28, true, mPaint);
        }
    }
}
