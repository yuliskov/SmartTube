package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.leanback.widget.AbstractDetailsDescriptionPresenter;
import androidx.leanback.widget.Action;
import androidx.leanback.widget.OnActionClickedListener;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.HeroController;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tooltips.FocusAwareImageView;

import java.util.Arrays;

/**
 * Modern layout (see {@link ModernUi}) of the player controls row: channel/like/dislike above the seek bar,
 * one control row, primary/secondary buttons swapped
 * by chevrons, quality badges, thin accent seek bar.<br/>
 * Kept apart from {@link PlaybackTransportRowPresenter} (a copy of the leanback class) to keep that one close to upstream.
 */
final class ModernTransportRow {
    private final PlaybackTransportRowPresenter.ViewHolder mVh;
    private final ViewGroup mBadges;
    private final TextView mMeta;
    private final View mMore;
    private final View mBack;
    private final View mInfoRow;
    private final View[] mInfoButtons;
    private boolean mSecondaryPage;
    private Action[] mInfoActions; // channel, like, dislike
    private Video mVideo;
    private OnActionClickedListener mInfoListener;

    ModernTransportRow(PlaybackTransportRowPresenter.ViewHolder vh, View rootView) {
        mVh = vh;
        mBadges = rootView.findViewById(R.id.modern_quality_badges);
        mMeta = rootView.findViewById(R.id.modern_meta);
        mMore = rootView.findViewById(R.id.modern_controls_more);
        mBack = rootView.findViewById(R.id.modern_controls_back);
        mInfoRow = rootView.findViewById(R.id.modern_info_row);
        mInfoButtons = new View[] {rootView.findViewById(R.id.modern_info_channel),
                rootView.findViewById(R.id.modern_info_like), rootView.findViewById(R.id.modern_info_dislike)};

        for (int i = 0; i < mInfoButtons.length; i++) {
            initInfoButton(mInfoButtons[i], i);
        }

        initChevron(rootView.findViewById(R.id.modern_controls_more_button), true);
        initChevron(rootView.findViewById(R.id.modern_controls_back_button), false);

        if (vh.mDescriptionViewHolder instanceof AbstractDetailsDescriptionPresenter.ViewHolder) {
            TextView title = ((AbstractDetailsDescriptionPresenter.ViewHolder) vh.mDescriptionViewHolder).getTitle();
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, rootView.getResources().getDimension(R.dimen.modern_player_title_text_size));
            title.setShadowLayer(4, 0, 1, 0x99000000);
        }
    }

    /**
     * Called once the control bars are added: thin rounded bar, accent progress, main buttons shown
     */
    void onRowCreated() {
        Context context = mVh.view.getContext();
        Resources res = context.getResources();
        mVh.mProgressBar.setBarHeight(res.getDimensionPixelSize(R.dimen.modern_player_seek_bar_height));
        mVh.mProgressBar.setActiveBarHeight(res.getDimensionPixelSize(R.dimen.modern_player_seek_bar_active_height));
        mVh.mProgressBar.setActiveRadius(res.getDimensionPixelSize(R.dimen.modern_player_seek_knob_radius));
        mVh.mProgressBar.setProgressColor(ModernUi.getAccentColor(context)); // accent of the color scheme
        mVh.mProgressBar.setSecondaryProgressColor(ContextCompat.getColor(context, R.color.modern_player_seek_buffered));
        mVh.mProgressBar.setBackgroundBarColor(ContextCompat.getColor(context, R.color.modern_player_seek_track));
        showPage(false, false);
    }

    /**
     * Minimal overlay: title + quality badges only. No meta line (channel, date, likes, dislikes, subscribers).
     */
    void onDescriptionBound() {
        if (mVh.mDescriptionViewHolder instanceof AbstractDetailsDescriptionPresenter.ViewHolder) {
            ((AbstractDetailsDescriptionPresenter.ViewHolder) mVh.mDescriptionViewHolder).getSubtitle().setVisibility(View.GONE);
            setMeta(null);
        }
    }

    /**
     * Seek (compact) mode: badges, meta and chevrons are hidden with the description (thumbnails are shown at their place)
     */
    void onControlsModeChanged(boolean compact) {
        setInfoVisible(!compact);

        if (compact) {
            mMore.setVisibility(View.GONE);
            mBack.setVisibility(View.GONE);
        } else {
            showPage(mSecondaryPage, false);
        }
    }

    /**
     * Channel, like, dislike above the seek bar. Same actions (icons, states, clicks) as the classic buttons.
     */
    void setInfo(Action[] actions, Video video, OnActionClickedListener listener) {
        mInfoActions = actions;
        mVideo = video;
        mInfoListener = listener;
        updateInfo();
    }

    void setVideo(Video video) {
        mVideo = video;
        updateInfo();
    }

    void onActionChanged(Action action) {
        if (mInfoActions != null && Arrays.asList(mInfoActions).contains(action)) {
            updateInfo();
        }
    }

    private void initInfoButton(View button, int index) {
        Context context = button.getContext();
        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(context.getResources().getDimension(R.dimen.modern_player_button_size));
        focused.setColor(ContextCompat.getColor(context, R.color.modern_player_button_focused_bg));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        button.setBackground(background);

        button.setOnClickListener(v -> {
            if (mInfoListener != null && mInfoActions != null && mInfoActions[index] != null) {
                mInfoListener.onActionClicked(mInfoActions[index]);
            }
        });
        button.setOnFocusChangeListener((v, hasFocus) -> updateInfoTint(index));
        // DOWN goes to the seek bar right below (the default search skips it and lands on the buttons)
        button.setOnKeyListener((v, keyCode, event) -> keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                && event.getAction() == KeyEvent.ACTION_DOWN && mVh.mProgressBar.requestFocus());
    }

    /**
     * Dark icon and text on the white focused pill. Channel avatar is a picture: not painted over.
     */
    private void updateInfoTint(int index) {
        View button = mInfoButtons[index];
        Context context = button.getContext();
        boolean focused = button.hasFocus();
        int dark = ContextCompat.getColor(context, R.color.modern_player_button_focused_icon);
        ImageView icon = button.findViewById(R.id.modern_info_icon);
        TextView text = button.findViewById(R.id.modern_info_text);

        if (focused && index != 0) {
            icon.setColorFilter(dark, PorterDuff.Mode.SRC_IN);
        } else {
            icon.clearColorFilter();
        }

        text.setTextColor(focused ? dark : ContextCompat.getColor(context, R.color.modern_player_text));
        text.setShadowLayer(focused ? 0 : 2, 0, focused ? 0 : 1, 0x99000000);
    }

    private void updateInfo() {
        if (mInfoRow == null) {
            return;
        }

        if (mInfoActions == null || mVideo == null) {
            mInfoRow.setVisibility(View.GONE);
            return;
        }

        String[] texts = {mVideo.getAuthor(), HeroController.localizeCount(mVideo.likeCount), HeroController.localizeCount(mVideo.dislikeCount)};

        for (int i = 0; i < mInfoButtons.length; i++) {
            Action action = mInfoActions[i];
            View button = mInfoButtons[i];

            if (action == null) {
                button.setVisibility(View.GONE);
                continue;
            }

            button.setVisibility(View.VISIBLE);
            ((ImageView) button.findViewById(R.id.modern_info_icon)).setImageDrawable(action.getIcon());
            TextView text = button.findViewById(R.id.modern_info_text);
            text.setText(texts[i]);
            text.setVisibility(texts[i] != null && !texts[i].isEmpty() ? View.VISIBLE : View.GONE);
            updateInfoTint(i);
        }

        setInfoVisible(isInfoShown());
    }

    private void initChevron(View button, boolean showSecondary) {
        if (button == null) {
            return;
        }

        button.setOnClickListener(v -> showPage(showSecondary, true));

        if (button instanceof FocusAwareImageView) {
            // Dark icon on the white focused circle
            ((FocusAwareImageView) button).setFocusCallback(hasFocus -> {
                if (hasFocus) {
                    ((ImageView) button).setColorFilter(ContextCompat.getColor(button.getContext(),
                            R.color.modern_player_button_focused_icon), PorterDuff.Mode.SRC_IN);
                } else {
                    ((ImageView) button).clearColorFilter();
                }
            });
        }
    }

    /**
     * Shows primary buttons + "more" chevron or "back" chevron + secondary buttons.
     */
    void showPage(boolean secondary, boolean moveFocus) {
        mSecondaryPage = secondary;

        // Visibility of the whole row (compact/seek mode) is handled by setControlsMode
        boolean rowVisible = mVh.mControlsVh == null || mVh.mControlsVh.view.getVisibility() == View.VISIBLE
                || mVh.mSecondaryControlsVh.view.getVisibility() == View.VISIBLE;

        mVh.mControlsDock.setVisibility(secondary ? View.GONE : View.VISIBLE);
        mMore.setVisibility(secondary ? View.GONE : View.VISIBLE);
        mVh.mSecondaryControlsDock.setVisibility(secondary ? View.VISIBLE : View.GONE);
        mBack.setVisibility(secondary ? View.VISIBLE : View.GONE);

        if (moveFocus && rowVisible) {
            if (secondary) {
                // First secondary button (the bar would restore its last focused one). Fallback: the back chevron.
                ViewGroup bar = (ViewGroup) mVh.mSecondaryControlsVh.view;
                if (bar.getChildCount() == 0 || !bar.getChildAt(0).requestFocus()) {
                    mBack.requestFocus();
                }
            } else {
                mMore.requestFocus();
            }
        }
    }

    private void setMeta(CharSequence meta) {
        if (mMeta == null) {
            return;
        }

        mMeta.setText(meta);
        mMeta.setVisibility(isInfoShown() && meta != null && meta.length() > 0 ? View.VISIBLE : View.GONE);
    }

    /**
     * "1080/30/VP9/HDR" -> outlined badges. Plain numbers: resolution (above 120) or frame rate.
     */
    void setQualityBadges(String content, boolean enabled) {
        if (mBadges == null || content == null) {
            return;
        }

        mBadges.removeAllViews();

        if (content.isEmpty() || !enabled) {
            mBadges.setVisibility(View.GONE);
            return;
        }

        Context context = mBadges.getContext();
        Resources res = context.getResources();
        int padH = res.getDimensionPixelSize(R.dimen.modern_player_badge_padding_horizontal);
        int padV = res.getDimensionPixelSize(R.dimen.modern_player_badge_padding_vertical);
        int spacing = res.getDimensionPixelSize(R.dimen.modern_player_badge_spacing);

        for (String item : content.split("/")) {
            String label = item.trim();
            if (label.isEmpty()) {
                continue;
            }
            if (label.matches("\\d{1,5}")) {
                label = Integer.parseInt(label) > 120 ? label + "p" : label + " fps";
            }

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(res.getDimension(R.dimen.modern_player_badge_corner_radius));
            bg.setColor(ContextCompat.getColor(context, R.color.modern_player_badge_bg));
            bg.setStroke(res.getDimensionPixelSize(R.dimen.modern_player_badge_stroke_width),
                    ContextCompat.getColor(context, R.color.modern_player_badge_stroke));

            TextView badge = new TextView(context);
            badge.setText(label);
            badge.setTextColor(ContextCompat.getColor(context, R.color.modern_player_text));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.modern_player_badge_text_size));
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setIncludeFontPadding(false);
            badge.setPadding(padH, padV, padH, padV);
            badge.setBackground(bg);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (mBadges.getChildCount() > 0) {
                lp.setMarginStart(spacing);
            }
            mBadges.addView(badge, lp);
        }

        // Hidden together with the description in the seek (compact) mode
        setInfoVisible(isInfoShown());
    }

    private boolean isInfoShown() {
        return mVh.mDescriptionViewHolder == null || mVh.mDescriptionViewHolder.view.getVisibility() == View.VISIBLE;
    }

    private void setInfoVisible(boolean visible) {
        if (mBadges != null) {
            mBadges.setVisibility(visible && mBadges.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }
        if (mMeta != null) {
            mMeta.setVisibility(visible && mMeta.length() > 0 ? View.VISIBLE : View.GONE);
        }
        if (mInfoRow != null) {
            mInfoRow.setVisibility(visible && mInfoActions != null && mVideo != null ? View.VISIBLE : View.GONE);
        }
    }
}
