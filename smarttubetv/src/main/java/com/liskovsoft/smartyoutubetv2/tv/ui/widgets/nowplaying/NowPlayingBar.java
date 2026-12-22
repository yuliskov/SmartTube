package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.nowplaying;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager;
import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * Videoke fork: Aeri-style full-width bar at the bottom of browse/search screens while a song keeps playing in the background.
 * Left: thumbnail + title/artist (OK opens the player). Center: previous / play-pause / next. Right: time.
 */
public class NowPlayingBar extends FrameLayout {
    private static final long REFRESH_MS = 1_000; // player state isn't broadcast, so poll while the screen is shown
    private final Runnable mRefresh = this::refresh;
    private final int mTextColor;
    private final ProgressBar mProgress;
    private final ImageView mThumb;
    private final TextView mTitle;
    private final TextView mAuthor;
    private final ImageView mPlayPause;
    private final TextView mTime;
    private String mThumbUrl;
    private int mPlayIcon;

    public NowPlayingBar(Context context) {
        super(context);
        mTextColor = ContextCompat.getColor(context, Helpers.getThemeAttr(context, R.attr.browseTextColor));
        int bgColor = ContextCompat.getColor(context, Helpers.getThemeAttr(context, R.attr.cardDefaultBackground));
        int softColor = (mTextColor & 0x00FFFFFF) | 0x1F000000;
        setBackgroundColor(bgColor);
        setVisibility(View.GONE);

        // Thin progress line along the top edge
        mProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        mProgress.setMax(1000);
        mProgress.setProgressTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.aeri_accent)));
        mProgress.setProgressBackgroundTintList(ColorStateList.valueOf(softColor));
        addView(mProgress, new LayoutParams(LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP));

        // Left: thumbnail + title/artist
        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(8), dp(6), dp(16), dp(6));
        makeFocusable(info, softColor, dp(10));
        info.setOnClickListener(v -> ViewManager.instance(getContext()).movePlayerToForeground());

        mThumb = new ImageView(context);
        mThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mThumb.setClipToOutline(true);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setCornerRadius(dp(6));
        thumbBg.setColor(softColor);
        mThumb.setBackground(thumbBg);
        info.addView(mThumb, new LinearLayout.LayoutParams(dp(80), dp(45)));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        mTitle = text(context, 16, true);
        mAuthor = text(context, 13, false);
        mAuthor.setAlpha(0.7f);
        texts.addView(mTitle);
        texts.addView(mAuthor);
        mTitle.setMaxWidth(dp(320));
        mAuthor.setMaxWidth(dp(320));
        info.addView(texts, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LayoutParams infoParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        infoParams.leftMargin = dp(24);
        addView(info, infoParams);

        // Center: previous / play-pause / next
        LinearLayout controls = new LinearLayout(context);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(button(context, R.drawable.lb_ic_skip_previous, softColor, false,
                v -> PlaybackPresenter.instance(getContext()).onPreviousClicked()));
        mPlayPause = button(context, R.drawable.lb_ic_pause, softColor, true, v -> togglePlay());
        controls.addView(mPlayPause);
        controls.addView(button(context, R.drawable.lb_ic_skip_next, softColor, false,
                v -> PlaybackPresenter.instance(getContext()).onNextClicked()));
        addView(controls, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Right: time
        mTime = text(context, 14, false);
        mTime.setAlpha(0.7f);
        mTime.setGravity(Gravity.END);
        // Fixed width: the ticking time then only redraws itself instead of re-measuring the whole screen every second
        LayoutParams timeParams = new LayoutParams(dp(140), LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        timeParams.rightMargin = dp(32);
        addView(mTime, timeParams);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mRefresh);
    }

    private void refresh() {
        PlaybackPresenter presenter = PlaybackPresenter.instance(getContext());
        PlaybackView view = presenter.getView();
        Video video = presenter.getVideo();

        // Only while the song plays on behind this screen (sound-only background mode)
        boolean show = view != null && video != null && presenter.isRunningInBackground();

        if (!show && hasFocus()) {
            clearFocus(); // don't leave the remote's focus on a hidden view
        }
        int visibility = show ? View.VISIBLE : View.GONE;
        if (getVisibility() != visibility) {
            setVisibility(visibility);
        }

        if (show) {
            // A video opened from a link has no title until its metadata loads
            setTextIfChanged(mTitle, video.getTitle() != null ? video.getTitle() : getContext().getString(R.string.app_name));
            setTextIfChanged(mAuthor, video.getAuthor() != null ? video.getAuthor() : "");
            int playIcon = presenter.isPlaying() ? R.drawable.lb_ic_pause : R.drawable.lb_ic_play;
            if (playIcon != mPlayIcon) {
                mPlayIcon = playIcon;
                mPlayPause.setImageResource(playIcon);
            }

            long durationMs = view.getDurationMs();
            long positionMs = view.getPositionMs();
            setTextIfChanged(mTime, durationMs > 0 ? toTime(positionMs) + " / " + toTime(durationMs) : "");
            mProgress.setProgress(durationMs > 0 ? (int) (positionMs * 1000 / durationMs) : 0);

            String thumbUrl = video.cardImageUrl != null ? video.cardImageUrl
                    : video.videoId != null ? "https://i.ytimg.com/vi/" + video.videoId + "/mqdefault.jpg" : null; // link-opened videos have no card image
            if (thumbUrl != null && !thumbUrl.equals(mThumbUrl)) {
                mThumbUrl = thumbUrl;
                Glide.with(getContext()).load(mThumbUrl).into(mThumb);
            }
        }

        removeCallbacks(mRefresh);
        postDelayed(mRefresh, REFRESH_MS);
    }

    /** Moves the remote's focus to play/pause; false when the bar isn't shown. */
    public boolean focusControls() {
        return getVisibility() == View.VISIBLE && mPlayPause.requestFocus();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // Screens in the back stack stop polling until shown again
        if (visibility == View.VISIBLE) {
            refresh();
        } else {
            removeCallbacks(mRefresh);
        }
    }

    private static void setTextIfChanged(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) {
            view.setText(text);
        }
    }

    private void togglePlay() {
        PlaybackView view = PlaybackPresenter.instance(getContext()).getView();
        if (view != null) {
            view.setPlayWhenReady(!view.isPlaying());
            refresh();
        }
    }

    private TextView text(Context context, int sizeSp, boolean bold) {
        TextView view = new TextView(context);
        view.setTextColor(mTextColor);
        view.setTextSize(sizeSp);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) {
            view.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        }
        return view;
    }

    private ImageView button(Context context, int iconRes, int softColor, boolean primary, View.OnClickListener listener) {
        ImageView button = new ImageView(context);
        button.setImageResource(iconRes);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setImageTintList(ColorStateList.valueOf(mTextColor));
        makeFocusable(button, softColor, dp(primary ? 26 : 22));
        button.setOnClickListener(listener);
        int size = dp(primary ? 52 : 44);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
        params.leftMargin = params.rightMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    // Soft grey pill behind the focused item, same as the sidebar
    private static void makeFocusable(View view, int softColor, int radius) {
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(radius);
        pill.setColor(softColor);
        view.setFocusable(true);
        view.setClickable(true);
        view.setOnFocusChangeListener((v, hasFocus) -> v.setBackground(hasFocus ? pill : null));
    }

    private static String toTime(long ms) {
        long sec = Math.max(ms, 0) / 1000;
        return String.format("%d:%02d", sec / 60, sec % 60);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
