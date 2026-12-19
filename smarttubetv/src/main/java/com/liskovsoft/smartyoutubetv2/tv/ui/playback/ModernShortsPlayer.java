package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;

import com.bumptech.glide.Glide;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.HeroController;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

/**
 * Modern player: Reels-like Shorts player.<br/>
 * Info left of the video (channel, Subscribe under it, title), actions column right of it (like, dislike, comments, more).<br/>
 * Up/Down slide to the previous/next short, OK pauses, Right/Left move to the actions/Subscribe (Up from Subscribe: channel).<br/>
 * More opens a small menu (quality). MENU shows the full player controls.<br/>
 * Active while the video is a short (stays active for the vertical videos that follow it).
 */
final class ModernShortsPlayer {
    private static final int TICK_MS = 100;
    private static final int PLACEHOLDER_TIMEOUT_MS = 6_000;
    private static final int FADE_MS = 200;
    private static final int FOCUS_VIDEO = -1;
    private static final int FOCUS_CHANNEL = 0;
    private static final int FOCUS_SUBSCRIBE = 1;
    private static final int FOCUS_LIKE = 2;
    private static final int FOCUS_DISLIKE = 3;
    private static final int FOCUS_COMMENTS = 4;
    private static final int FOCUS_MORE = 5;
    private static final int FOCUS_MENU_QUALITY = 6;
    private final PlaybackFragment mFragment;
    private final Context mContext;
    private final View mSurfaceRoot;
    private final View mOverlay;
    private final View mFrame;
    private final View mActions;
    private final View mInfo;
    private final ImageView mPlaceholder;
    private final View mCenter;
    private final ImageView mCenterIcon;
    private final View mChannel;
    private final ImageView mAvatar;
    private final TextView mAvatarLetter;
    private final TextView mAuthor;
    private final TextView mSubscribe;
    private final TextView mTitle;
    private final ProgressBar mProgress;
    private final View[] mActionViews;
    private final View mMenu;
    private final View[] mMenuItems;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mTicker = this::tick;
    private final int mAccentColor;
    private boolean mIsActive;
    private boolean mIsControlsAllowed;
    private boolean mIsSliding;
    private boolean mIsCenterPlay;
    private int mFocus = FOCUS_VIDEO;
    private String mVideoId;
    private boolean mIsSourceReady;
    private long mPlaceholderShownMs;
    private int mLikeState;
    private int mDislikeState;
    private int mSubscribeState;
    private int mVideoWidth;
    private int mVideoHeight;

    private ModernShortsPlayer(PlaybackFragment fragment, View root) {
        mFragment = fragment;
        mContext = root.getContext();
        mAccentColor = ModernUi.getAccentColor(mContext);
        mSurfaceRoot = root.findViewById(R.id.surface_root);

        // Above the video, below the subtitles and the player controls
        ViewGroup parent = (ViewGroup) mSurfaceRoot.getParent();
        mOverlay = LayoutInflater.from(mContext).inflate(R.layout.modern_shorts_overlay, parent, false);
        parent.addView(mOverlay, parent.indexOfChild(mSurfaceRoot) + 1);

        mFrame = mOverlay.findViewById(R.id.shorts_frame);
        mActions = mOverlay.findViewById(R.id.shorts_actions);
        mInfo = mOverlay.findViewById(R.id.shorts_info);
        mPlaceholder = mOverlay.findViewById(R.id.shorts_placeholder);
        mCenter = mOverlay.findViewById(R.id.shorts_center);
        mCenterIcon = mOverlay.findViewById(R.id.shorts_center_icon);
        mChannel = mOverlay.findViewById(R.id.shorts_channel);
        mAvatar = mOverlay.findViewById(R.id.shorts_avatar);
        mAvatarLetter = mOverlay.findViewById(R.id.shorts_avatar_letter);
        mAuthor = mOverlay.findViewById(R.id.shorts_author);
        mSubscribe = mOverlay.findViewById(R.id.shorts_subscribe);
        mTitle = mOverlay.findViewById(R.id.shorts_title);
        mProgress = mOverlay.findViewById(R.id.shorts_progress);

        mActionViews = new View[] {
                mOverlay.findViewById(R.id.shorts_like), mOverlay.findViewById(R.id.shorts_dislike),
                mOverlay.findViewById(R.id.shorts_comments), mOverlay.findViewById(R.id.shorts_more)
        };
        setActionIcon(FOCUS_COMMENTS, R.drawable.modern_shorts_ic_comment);
        setActionIcon(FOCUS_MORE, R.drawable.modern_shorts_ic_more);
        mActionViews[0].setLayoutParams(withoutTopMargin(mActionViews[0]));

        mMenu = mOverlay.findViewById(R.id.shorts_menu);
        mMenuItems = new View[] {mOverlay.findViewById(R.id.shorts_menu_quality)};
        setMenuItem(mMenuItems[0], R.drawable.lb_ic_hq, R.string.action_high_quality);
        GradientDrawable menu = new GradientDrawable();
        menu.setCornerRadius(mContext.getResources().getDimension(R.dimen.modern_shorts_menu_corner_radius));
        menu.setColor(ContextCompat.getColor(mContext, R.color.modern_nav_panel_bg));
        menu.setStroke(Math.max(1, (int) mContext.getResources().getDisplayMetrics().density),
                ContextCompat.getColor(mContext, R.color.modern_nav_panel_stroke));
        mMenu.setBackground(menu);

        GradientDrawable center = new GradientDrawable();
        center.setShape(GradientDrawable.OVAL);
        center.setColor(0x66000000);
        mCenter.setBackground(center);

        mSurfaceRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> mOverlay.post(this::syncFrame));
        mOverlay.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                mOverlay.post(this::syncFrame);
            }
        });

        updateStates();
    }

    @Nullable
    static ModernShortsPlayer create(PlaybackFragment fragment, @Nullable View root) {
        if (!ModernUi.isEnabled() || root == null || root.findViewById(R.id.surface_root) == null) {
            return null;
        }

        return new ModernShortsPlayer(fragment, root);
    }

    /**
     * Full player controls are hidden while the shorts player is active (MENU or More shows them).
     */
    boolean blocksControls() {
        return mIsActive && !mIsControlsAllowed;
    }

    void onControlsHidden() {
        if (mIsControlsAllowed) {
            mIsControlsAllowed = false;
            mOverlay.animate().alpha(1f).setDuration(FADE_MS).start();
        }
    }

    void setVideo(Video video) {
        if (video == null) {
            return;
        }

        if (video.isShorts && !mIsActive) {
            setActive(true);
        }

        if (!mIsActive) {
            return;
        }

        if (!video.videoId.equals(mVideoId)) {
            mVideoId = video.videoId;
            showPlaceholder(video.getCardImageUrl());
            mAvatar.setImageDrawable(null);
            mLikeState = mDislikeState = mSubscribeState = PlayerUI.BUTTON_OFF;
        }

        String author = video.getAuthor();
        mAuthor.setText(author);
        mAvatarLetter.setText(author != null && !author.isEmpty() ? author.substring(0, 1).toUpperCase() : null);
        mTitle.setText(video.getTitle());
        if (video.isSubscribed) {
            mSubscribeState = PlayerUI.BUTTON_ON;
        }
        setActionText(FOCUS_LIKE, HeroController.localizeCount(video.likeCount));
        setActionText(FOCUS_DISLIKE, HeroController.localizeCount(video.dislikeCount));
        updateStates();
    }

    void setButtonState(int buttonId, int buttonState) {
        if (buttonId == R.id.action_thumbs_up) {
            mLikeState = buttonState;
        } else if (buttonId == R.id.action_thumbs_down) {
            mDislikeState = buttonState;
        } else if (buttonId == R.id.action_subscribe) {
            mSubscribeState = buttonState;
        } else {
            return;
        }

        if (mIsActive) {
            updateStates();
        }
    }

    void setChannelIcon(String iconUrl) {
        if (!mIsActive) {
            return;
        }

        if (iconUrl == null) {
            mAvatar.setImageDrawable(null);
            return;
        }

        Glide.with(mContext)
                .load(iconUrl)
                .apply(ViewUtil.glideOptions().circleCrop())
                .into(mAvatar);
    }

    void onVideoSizeChanged(int width, int height) {
        mVideoWidth = width;
        mVideoHeight = height;

        // Stays on the vertical videos that follow a short (the next ones aren't always marked as shorts)
        if (mIsActive && width > height) {
            Video video = mFragment.getVideo();

            if (video == null || !video.isShorts) {
                setActive(false);
                return;
            }
        }

        mOverlay.post(this::syncFrame);
    }

    void onVideoLoaded() {
        mIsSourceReady = true;
    }

    /**
     * Called before the player handles the key.
     * @return true if the key is handled here
     */
    boolean onKey(KeyEvent event) {
        if (!mIsActive || mIsControlsAllowed) {
            return false;
        }

        int keyCode = event.getKeyCode();
        boolean isDown = event.getAction() == KeyEvent.ACTION_DOWN;

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (isDown) {
                    onUpDown(keyCode == KeyEvent.KEYCODE_DPAD_DOWN, event.getRepeatCount() > 0);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (isDown) {
                    onLeftRight(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (isDown && event.getRepeatCount() == 0) {
                    onClick();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (!isDown) {
                    showControls();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (mFocus == FOCUS_VIDEO) {
                    return false; // exit the player
                }
                if (!isDown) {
                    setFocus(isMenuOpen() ? FOCUS_MORE : FOCUS_VIDEO); // menu closes to the More button
                }
                return true;
        }

        return false;
    }

    private void onUpDown(boolean down, boolean isRepeat) {
        if (mFocus == FOCUS_VIDEO) {
            if (!isRepeat) {
                slide(down);
            }
        } else if (isMenuOpen()) {
            return; // one item
        } else if (mFocus >= FOCUS_LIKE) {
            setFocus(Math.max(FOCUS_LIKE, Math.min(FOCUS_MORE, mFocus + (down ? 1 : -1))));
        } else {
            setFocus(down ? FOCUS_SUBSCRIBE : FOCUS_CHANNEL); // Subscribe is under the channel
        }
    }

    private void onLeftRight(boolean right) {
        switch (mFocus) {
            case FOCUS_VIDEO:
                setFocus(right ? FOCUS_LIKE : FOCUS_SUBSCRIBE);
                break;
            case FOCUS_SUBSCRIBE:
            case FOCUS_CHANNEL:
                if (right) {
                    setFocus(FOCUS_VIDEO); // the video is right of the info
                }
                break;
            case FOCUS_MENU_QUALITY:
                if (!right) {
                    setFocus(FOCUS_MORE);
                }
                break;
            default: // actions column
                if (!right) {
                    setFocus(FOCUS_VIDEO);
                }
                break;
        }
    }

    private void onClick() {
        switch (mFocus) {
            case FOCUS_VIDEO:
                boolean play = !mFragment.getPlayWhenReady();
                mFragment.setPlayWhenReady(play);
                flashCenter(play);
                break;
            case FOCUS_CHANNEL:
                clickButton(R.id.action_channel, PlayerUI.BUTTON_OFF);
                break;
            case FOCUS_SUBSCRIBE:
                clickButton(R.id.action_subscribe, mSubscribeState);
                break;
            case FOCUS_LIKE:
                clickButton(R.id.action_thumbs_up, mLikeState);
                break;
            case FOCUS_DISLIKE:
                clickButton(R.id.action_thumbs_down, mDislikeState);
                break;
            case FOCUS_COMMENTS:
                clickButton(R.id.action_chat, PlayerUI.BUTTON_OFF);
                break;
            case FOCUS_MORE:
                setFocus(FOCUS_MENU_QUALITY);
                break;
            case FOCUS_MENU_QUALITY:
                setFocus(FOCUS_MORE);
                clickButton(R.id.lb_control_high_quality, PlayerUI.BUTTON_OFF);
                break;
        }
    }

    private boolean isMenuOpen() {
        return mFocus == FOCUS_MENU_QUALITY;
    }

    private void clickButton(int buttonId, int buttonState) {
        PlaybackPresenter.instance(mContext).onButtonClicked(buttonId, buttonState);
    }

    private void showControls() {
        setFocus(FOCUS_VIDEO);
        mIsControlsAllowed = true;
        mOverlay.animate().alpha(0f).setDuration(FADE_MS).start(); // full controls replace the overlay
        mFragment.showControls(true);
    }

    /**
     * Slide only (no peeking): current short leaves, the next one comes in from the other side.
     */
    private void slide(boolean next) {
        if (mIsSliding) {
            return;
        }

        mIsSliding = true;
        float distance = mOverlay.getHeight();
        long outDuration = mContext.getResources().getInteger(R.integer.modern_shorts_slide_out_duration);
        long inDuration = mContext.getResources().getInteger(R.integer.modern_shorts_slide_in_duration);

        mCenter.animate().cancel();
        mCenter.setAlpha(0);
        mIsCenterPlay = false;

        animateSlide(next ? -distance : distance, outDuration, () -> {
            // The new short comes in covered by its thumbnail (see setVideo). The same one comes back when there's nothing more.
            if (next) {
                mFragment.skipToNext();
            } else {
                // Previous restarts the video after the first seconds: go to the previous short instead
                mFragment.setPositionMs(0);
                mFragment.skipToPrevious();
            }

            mSurfaceRoot.setTranslationY(next ? distance : -distance);
            mFrame.setTranslationY(next ? distance : -distance);
            mInfo.setTranslationY(next ? distance : -distance);
            animateSlide(0, inDuration, () -> mIsSliding = false);
        });
    }

    /**
     * The info belongs to the short: it slides with the video
     */
    private void animateSlide(float translationY, long duration, Runnable endAction) {
        mSurfaceRoot.animate().translationY(translationY).setDuration(duration).start();
        mInfo.animate().translationY(translationY).setDuration(duration).start();
        mFrame.animate().translationY(translationY).setDuration(duration).withEndAction(endAction).start();
    }

    private void setActive(boolean active) {
        if (mIsActive == active) {
            return;
        }

        mIsActive = active;
        mIsControlsAllowed = false;
        mFocus = FOCUS_VIDEO;
        mIsSliding = false;
        mSurfaceRoot.animate().cancel();
        mFrame.animate().cancel();
        mInfo.animate().cancel();
        mSurfaceRoot.setTranslationY(0);
        mFrame.setTranslationY(0);
        mInfo.setTranslationY(0);
        mOverlay.animate().cancel();
        mOverlay.setAlpha(1f);
        mOverlay.setVisibility(active ? View.VISIBLE : View.GONE);
        mHandler.removeCallbacks(mTicker);

        if (active) {
            mFragment.hideControlsOverlay(false);
            syncFrame();
            updateStates();
            mHandler.post(mTicker);
        } else {
            mVideoId = null;
        }
    }

    private void showPlaceholder(@Nullable String imageUrl) {
        mIsSourceReady = false;
        mPlaceholderShownMs = System.currentTimeMillis();
        mPlaceholder.animate().cancel();
        mPlaceholder.setAlpha(1f);
        mPlaceholder.setVisibility(View.VISIBLE);

        if (imageUrl != null) {
            Glide.with(mContext)
                    .load(imageUrl)
                    .apply(ViewUtil.glideOptions())
                    .into(mPlaceholder);
        } else {
            mPlaceholder.setImageDrawable(null);
        }
    }

    private void tick() {
        if (!mIsActive) {
            return;
        }

        long durationMs = mFragment.getDurationMs();
        long positionMs = mFragment.getPositionMs();
        mProgress.setProgress(durationMs > 0 && positionMs > 0 ? (int) Math.min(1000, positionMs * 1000 / durationMs) : 0);

        // Covers the previous short until the first frame of the new one
        if (mPlaceholder.getVisibility() == View.VISIBLE && mPlaceholder.getAlpha() == 1f && !mIsSliding && mFragment.isPlaying()
                && (mIsSourceReady || System.currentTimeMillis() - mPlaceholderShownMs > PLACEHOLDER_TIMEOUT_MS)) {
            mPlaceholder.animate().alpha(0f).setDuration(FADE_MS)
                    .withEndAction(() -> mPlaceholder.setVisibility(View.GONE)).start();
        }

        // Play icon stays while paused (also when paused/resumed with the media keys)
        boolean paused = !mFragment.getPlayWhenReady() && !mIsSliding && mPlaceholder.getVisibility() != View.VISIBLE;

        if (paused && !mIsCenterPlay) {
            flashCenter(false);
        } else if (!paused && mIsCenterPlay) {
            mIsCenterPlay = false;
            mCenter.animate().alpha(0f).setStartDelay(0).setDuration(FADE_MS).start();
        }

        mHandler.postDelayed(mTicker, TICK_MS);
    }

    /**
     * Play: pause icon blinks. Pause: play icon stays (see {@link #tick}).
     */
    private void flashCenter(boolean play) {
        mIsCenterPlay = !play;
        mCenter.animate().cancel();
        mCenterIcon.setImageResource(play ? R.drawable.modern_shorts_ic_pause : R.drawable.modern_shorts_ic_play);
        mCenter.setAlpha(1f);

        if (play) {
            mCenter.animate().alpha(0f).setStartDelay(400).setDuration(FADE_MS).start();
        }
    }

    /**
     * Frame follows the video. Actions column sits next to its right edge, the info next to its left edge, both aligned to its bottom.
     */
    private void syncFrame() {
        int parentWidth = mOverlay.getWidth();
        int parentHeight = mOverlay.getHeight();

        if (parentWidth == 0 || parentHeight == 0) {
            return;
        }

        int width = mSurfaceRoot.getWidth();
        int height = mSurfaceRoot.getHeight();

        // Size not known yet: assume a 9:16 short
        if (mVideoWidth == 0 || mVideoHeight == 0 || width == 0 || height == 0) {
            height = parentHeight;
            width = Math.min(parentWidth, height * 9 / 16);
        }

        FrameLayout.LayoutParams frameParams = (FrameLayout.LayoutParams) mFrame.getLayoutParams();

        if (frameParams.width != width || frameParams.height != height) {
            frameParams.width = width;
            frameParams.height = height;
            mFrame.setLayoutParams(frameParams);
        }

        int margin = mContext.getResources().getDimensionPixelSize(R.dimen.modern_shorts_actions_margin);
        int actionsWidth = mContext.getResources().getDimensionPixelSize(R.dimen.modern_shorts_action_size);
        int frameRight = (parentWidth + width) / 2;
        int frameBottom = (parentHeight + height) / 2;
        FrameLayout.LayoutParams actionsParams = (FrameLayout.LayoutParams) mActions.getLayoutParams();
        int left = Math.min(frameRight + margin, parentWidth - actionsWidth - margin);
        int bottom = parentHeight - frameBottom + margin;

        if (actionsParams.leftMargin != left || actionsParams.bottomMargin != bottom) {
            actionsParams.leftMargin = left;
            actionsParams.bottomMargin = bottom;
            mActions.setLayoutParams(actionsParams);
        }

        // Info: as wide as the empty space left of the video allows, ending at the video
        int frameLeft = (parentWidth - width) / 2;
        int maxInfoWidth = mContext.getResources().getDimensionPixelSize(R.dimen.modern_shorts_info_max_width);
        int infoWidth = Math.max(0, Math.min(maxInfoWidth, frameLeft - margin * 2));
        FrameLayout.LayoutParams infoParams = (FrameLayout.LayoutParams) mInfo.getLayoutParams();
        int infoLeft = Math.max(margin, frameLeft - margin - infoWidth);

        if (infoParams.width != infoWidth || infoParams.leftMargin != infoLeft || infoParams.bottomMargin != bottom) {
            infoParams.width = infoWidth;
            infoParams.leftMargin = infoLeft;
            infoParams.bottomMargin = bottom;
            mInfo.setLayoutParams(infoParams);
        }

        // More menu: right of the column, level with the More button (the column's last item)
        FrameLayout.LayoutParams menuParams = (FrameLayout.LayoutParams) mMenu.getLayoutParams();
        mMenu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        mActions.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); // counts are next to the icons
        int columnWidth = Math.max(actionsWidth, mActions.getMeasuredWidth());
        int menuLeft = Math.min(left + columnWidth + margin, parentWidth - mMenu.getMeasuredWidth() - margin);

        if (menuParams.leftMargin != menuLeft || menuParams.bottomMargin != bottom) {
            menuParams.leftMargin = menuLeft;
            menuParams.bottomMargin = bottom;
            mMenu.setLayoutParams(menuParams);
        }
    }

    private void setFocus(int focus) {
        mFocus = focus;
        updateStates();
    }

    private void updateStates() {
        int white = ContextCompat.getColor(mContext, R.color.modern_player_button_focused_bg);
        int dark = ContextCompat.getColor(mContext, R.color.modern_player_button_focused_icon);

        // Actions: white circle when selected, faint one otherwise
        setActionIcon(FOCUS_LIKE, mLikeState == PlayerUI.BUTTON_ON ? R.drawable.modern_shorts_ic_liked : R.drawable.modern_hero_ic_like);
        setActionIcon(FOCUS_DISLIKE, mDislikeState == PlayerUI.BUTTON_ON ? R.drawable.modern_shorts_ic_disliked : R.drawable.modern_hero_ic_dislike);

        for (int i = 0; i < mActionViews.length; i++) {
            int focus = FOCUS_LIKE + i;
            boolean selected = mFocus == focus;
            boolean on = (focus == FOCUS_LIKE && mLikeState == PlayerUI.BUTTON_ON) || (focus == FOCUS_DISLIKE && mDislikeState == PlayerUI.BUTTON_ON);
            View circle = mActionViews[i].findViewById(R.id.shorts_action_circle);
            ImageView icon = mActionViews[i].findViewById(R.id.shorts_action_icon);
            circle.setBackground(selected ? createCircle(white) : null);
            ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(selected ? dark : on ? mAccentColor : white));
        }

        // Subscribe: outlined pill (filled when selected), like the Follow button of Reels
        boolean subscribed = mSubscribeState == PlayerUI.BUTTON_ON;
        mSubscribe.setText(subscribed ? R.string.subscribed_to_channel : R.string.action_subscribe);
        mSubscribe.setTextColor(mFocus == FOCUS_SUBSCRIBE ? dark : white);
        mSubscribe.setBackground(mFocus == FOCUS_SUBSCRIBE ? createPill(white, 0) : createPill(subscribed ? 0x33FFFFFF : 0, 0xCCFFFFFF));

        mChannel.setBackground(mFocus == FOCUS_CHANNEL ? createPill(white, 0) : null);
        mAuthor.setTextColor(mFocus == FOCUS_CHANNEL ? dark : white);

        // More menu: white pill on the selected row
        if (isMenuOpen() && mMenu.getVisibility() != View.VISIBLE) {
            mMenu.setVisibility(View.VISIBLE);
            syncFrame();
        } else if (!isMenuOpen()) {
            mMenu.setVisibility(View.GONE);
        }

        for (int i = 0; i < mMenuItems.length; i++) {
            boolean selected = mFocus == FOCUS_MENU_QUALITY + i;
            mMenuItems[i].setBackground(selected ? createPill(white, 0) : null);
            ImageViewCompat.setImageTintList(mMenuItems[i].findViewById(R.id.shorts_menu_icon), ColorStateList.valueOf(selected ? dark : white));
            ((TextView) mMenuItems[i].findViewById(R.id.shorts_menu_text)).setTextColor(selected ? dark : white);
        }
    }

    private static void setMenuItem(View item, int iconResId, int titleResId) {
        ((ImageView) item.findViewById(R.id.shorts_menu_icon)).setImageResource(iconResId);
        ((TextView) item.findViewById(R.id.shorts_menu_text)).setText(titleResId);
    }

    private GradientDrawable createCircle(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        return drawable;
    }

    private GradientDrawable createPill(int color, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(mContext.getResources().getDisplayMetrics().density * 100);
        drawable.setColor(color);

        if (strokeColor != 0) {
            drawable.setStroke(Math.max(1, (int) mContext.getResources().getDisplayMetrics().density), strokeColor);
        }

        return drawable;
    }

    private void setActionIcon(int focus, int iconResId) {
        ImageView icon = mActionViews[focus - FOCUS_LIKE].findViewById(R.id.shorts_action_icon);
        icon.setImageResource(iconResId);
    }

    private void setActionText(int focus, @Nullable String text) {
        TextView view = mActionViews[focus - FOCUS_LIKE].findViewById(R.id.shorts_action_text);
        // Space is kept while the count is loading: the column doesn't jump
        view.setText(text != null && !text.isEmpty() ? text : " ");
        view.setVisibility(View.VISIBLE);
    }

    private static ViewGroup.LayoutParams withoutTopMargin(View view) {
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
        params.topMargin = 0;
        return params;
    }
}
