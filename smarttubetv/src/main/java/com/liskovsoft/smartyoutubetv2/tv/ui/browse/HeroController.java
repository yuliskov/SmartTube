package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.content.Context;
import android.icu.text.CompactDecimalFormat;
import android.os.Build;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import io.reactivex.disposables.Disposable;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.request.RequestOptions;

/**
 * Hero header of the modern home layout.<br/>
 * Large backdrop of the focused video with its title, info line and description.
 */
public class HeroController {
    private static final String YT_THUMB_MAX_RES = "https://i.ytimg.com/vi/%s/maxresdefault.jpg";
    // Keep decoded size (ImageView scales it), 16 bit colors: backdrop is darkened anyway, saves memory on weak devices
    private static final RequestOptions IMAGE_OPTIONS = new RequestOptions()
            .dontTransform()
            .format(DecodeFormat.PREFER_RGB_565);
    private final View mRoot;
    private final ImageView[] mBackdrops;
    private final TextView mTitle;
    private final TextView mBadge;
    private final TextView mMeta;
    private final TextView mDescription;
    private final View mInfo;
    private final float mInfoShift;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mLoadImage = this::loadImage;
    private final int mFadeDuration;
    private final int mImageDelay;
    private int mFrontBackdrop = -1; // index of the visible backdrop
    private WeakReference<Object> mOwner = new WeakReference<>(null);
    private Video mVideo;
    private String mImageUrl;
    // Likes/dislikes line. Cards don't carry these, so they're fetched per video and kept for the session.
    // No date: the meta line above already has it.
    private static final LruCache<String, Stats> sStatsCache = new LruCache<>(100);
    private final View mStats;
    private final TextView mLikes;
    private final TextView mDislikes;
    private final View mStatsDelim;
    private final Runnable mLoadStats = this::loadStats;
    private final int mStatsDelay;
    private final int mStatsFadeDuration;
    private Disposable mMetadataAction;
    private Disposable mDislikeAction;

    private static class Stats {
        String youTubeLikes;
        String dislikeServiceLikes; // Return YouTube Dislike, used only when YouTube has no count
        String dislikes;
        boolean metadataDone;
        boolean dislikesDone;

        boolean isComplete() {
            return metadataDone && dislikesDone;
        }

        String getLikes() {
            return !TextUtils.isEmpty(youTubeLikes) ? youTubeLikes : dislikeServiceLikes;
        }

        boolean hasData() {
            return !TextUtils.isEmpty(getLikes()) || !TextUtils.isEmpty(dislikes);
        }
    }

    private static final Pattern SHORT_COUNT = Pattern.compile("^([\\d.,\\s\\u00A0]+)([KMBT]?)$");

    /**
     * Same style for every count: "2.3K" or "2,345" (Return YouTube Dislike) -> "2,3 tis." like YouTube's own text.<br/>
     * Text that's already localized (e.g. "2,3 tis.") is kept.
     */
    private static String localizeCount(String count) {
        if (count == null || Build.VERSION.SDK_INT < 24) {
            return count;
        }

        Matcher matcher = SHORT_COUNT.matcher(count.trim());

        if (!matcher.matches()) {
            return count;
        }

        // ServiceHelper.prettyCount: "#0.#" + suffix (the only separator is the decimal one) or "#,##0" (only grouping separators)
        String number = matcher.group(1).replaceAll("[\\s\\u00A0]", "");
        String suffix = matcher.group(2);

        try {
            double value;

            if (suffix.isEmpty()) {
                value = Long.parseLong(number.replaceAll("[.,]", ""));
            } else {
                int power = "K".equals(suffix) ? 1 : "M".equals(suffix) ? 2 : "B".equals(suffix) ? 3 : 4;
                value = Double.parseDouble(number.replace(',', '.')) * Math.pow(1000, power);
            }

            return CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).format(value);
        } catch (RuntimeException e) {
            return count;
        }
    }

    private HeroController(View root) {
        mRoot = root;
        mBackdrops = new ImageView[] {root.findViewById(R.id.hero_backdrop_1), root.findViewById(R.id.hero_backdrop_2)};
        mTitle = root.findViewById(R.id.hero_title);
        mBadge = root.findViewById(R.id.hero_badge);
        mMeta = root.findViewById(R.id.hero_meta);
        mStats = root.findViewById(R.id.hero_stats);
        mLikes = root.findViewById(R.id.hero_likes);
        mDislikes = root.findViewById(R.id.hero_dislikes);
        mStatsDelim = root.findViewById(R.id.hero_stats_delim);
        mDescription = root.findViewById(R.id.hero_description);
        mInfo = root.findViewById(R.id.hero_info);
        mInfoShift = root.getResources().getDimension(R.dimen.modern_hero_info_shift);
        mFadeDuration = root.getResources().getInteger(R.integer.modern_hero_fade_duration);
        mImageDelay = root.getResources().getInteger(R.integer.modern_hero_image_delay);
        mStatsDelay = root.getResources().getInteger(R.integer.modern_hero_stats_delay);
        mStatsFadeDuration = root.getResources().getInteger(R.integer.modern_hero_stats_fade_duration);
    }

    /**
     * Inflates the hero as the bottom-most layer of the given container
     */
    public static HeroController attach(ViewGroup container) {
        View root = LayoutInflater.from(container.getContext()).inflate(R.layout.modern_hero, container, false);
        container.addView(root, 0);
        return new HeroController(root);
    }

    /**
     * Title, meta and stats of the video (moved together with the content, see StaticNavigation)
     */
    View getInfoView() {
        return mInfo;
    }

    public void show(Object owner) {
        if (owner != mOwner.get()) {
            // New section. Don't show info of the previous one.
            clear();
        }

        mOwner = new WeakReference<>(owner);
        setContentStart(mRoot.getResources().getDimensionPixelSize(R.dimen.modern_hero_content_margin_start));
        mRoot.setVisibility(View.VISIBLE);
    }

    /**
     * Start margin of the info text
     */
    public void setContentStart(int startPx) {
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mInfo.getLayoutParams();

        if (params.getMarginStart() != startPx) {
            params.setMarginStart(startPx);
            mInfo.setLayoutParams(params);
        }
    }

    public void hide(Object owner) {
        if (owner == mOwner.get()) {
            // Keep the owner: same section coming back (e.g. after playback) keeps its info without flicker
            mRoot.setVisibility(View.GONE);
        }
    }

    public void setVideo(Video video) {
        if (video == null || video == mVideo) {
            return;
        }

        boolean hasText = mVideo != null;
        mVideo = video;
        cancelStats(); // results of the previous video are ignored anyway, don't waste traffic on them

        if (hasText && mRoot.getVisibility() == View.VISIBLE) {
            animateText();
        } else {
            applyText(video);
        }

        // Don't hammer the network while the user scrolls through the cards
        mHandler.removeCallbacks(mLoadImage);
        mHandler.postDelayed(mLoadImage, mImageDelay);
    }

    /**
     * Old info fades out, new one fades in moving up a bit.<br/>
     * Fast scrolling cancels the fade out, so the text is updated only once the user stops.
     */
    private void animateText() {
        Context context = mRoot.getContext();
        int outDuration = context.getResources().getInteger(R.integer.modern_hero_text_out_duration);
        int inDuration = context.getResources().getInteger(R.integer.modern_hero_text_in_duration);

        mInfo.animate().cancel();
        mInfo.animate()
                .alpha(0f)
                .setStartDelay(0)
                .setDuration(outDuration)
                .setInterpolator(new LinearInterpolator())
                .withEndAction(() -> {
                    if (mVideo == null) {
                        return;
                    }

                    applyText(mVideo);
                    mInfo.setTranslationY(mInfoShift);
                    mInfo.animate()
                            .alpha(1f)
                            .translationY(0)
                            .setStartDelay(0)
                            .setDuration(inDuration)
                            .setInterpolator(new DecelerateInterpolator())
                            .withEndAction(null)
                            .start();
                })
                .start();
    }

    private void resetTextAnimation() {
        mInfo.animate().cancel();
        mInfo.setAlpha(1f);
        mInfo.setTranslationY(0);
    }

    private void applyText(Video video) {
        Context context = mRoot.getContext();

        mTitle.setText(video.getTitle());
        setTextOrHide(mMeta, video.getSecondTitle());
        setTextOrHide(mDescription, video.description);
        applyStats(video);

        String badge = video.hasNewContent ? context.getString(R.string.badge_new_content) :
                video.isLive ? context.getString(R.string.badge_live) :
                video.isShorts ? context.getString(R.string.header_shorts).toUpperCase() :
                video.badge;
        setTextOrHide(mBadge, badge);
        mBadge.setBackgroundResource(video.hasNewContent || video.isLive || video.isUpcoming ?
                R.drawable.modern_hero_chip_live_bg : R.drawable.modern_hero_chip_bg);
    }

    public void release() {
        mHandler.removeCallbacks(mLoadImage);
        cancelStats();
        resetTextAnimation();
        mVideo = null;
        mOwner.clear();
    }

    private void clear() {
        mHandler.removeCallbacks(mLoadImage);
        cancelStats();
        resetTextAnimation();
        mVideo = null;
        mImageUrl = null;
        mTitle.setText(null);
        setTextOrHide(mMeta, null);
        setTextOrHide(mBadge, null);
        setTextOrHide(mDescription, null);
        mStats.setVisibility(View.GONE);

        for (ImageView backdrop : mBackdrops) {
            backdrop.animate().cancel();
            backdrop.setAlpha(0f);
        }
        mFrontBackdrop = -1;
    }

    private void applyStats(Video video) {
        cancelStats();

        if (!video.hasVideo()) {
            mStats.setVisibility(View.GONE);
            return;
        }

        Stats stats = sStatsCache.get(video.videoId);

        if (stats != null && stats.isComplete() && stats.hasData()) {
            bindStats(stats);
            mStats.setVisibility(View.VISIBLE);
        } else if (stats != null && stats.isComplete()) {
            mStats.setVisibility(View.GONE); // nothing to show for this video
        } else {
            // Keep the line's space while loading, so the description doesn't jump when the stats arrive
            mLikes.setText(null);
            mLikes.setVisibility(View.VISIBLE); // holds the line height (text + icon)
            mDislikes.setText(null);
            mStats.setVisibility(View.INVISIBLE);
        }

        if (stats == null || !stats.isComplete()) {
            mHandler.postDelayed(mLoadStats, mStatsDelay);
        }
    }

    private void loadStats() {
        if (mVideo == null || !mVideo.hasVideo()) {
            return;
        }

        String videoId = mVideo.videoId;
        Stats cached = sStatsCache.get(videoId);
        Stats stats = cached != null ? cached : new Stats();
        sStatsCache.put(videoId, stats);

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();

        if (!stats.metadataDone) {
            mMetadataAction = service.getMetadataObserve(videoId).subscribe(
                    metadata -> {
                        stats.youTubeLikes = localizeCount(metadata.getLikeCount()); // exact count from YouTube
                        stats.metadataDone = true;
                        onStatsLoaded(videoId, stats);
                    },
                    error -> {
                        stats.metadataDone = true;
                        onStatsLoaded(videoId, stats);
                    });
        }

        if (!stats.dislikesDone) {
            // Return YouTube Dislike (same source the player uses)
            mDislikeAction = service.getDislikeDataObserve(videoId).subscribe(
                    dislikeData -> {
                        stats.dislikeServiceLikes = localizeCount(dislikeData.getLikeCount());
                        stats.dislikes = localizeCount(dislikeData.getDislikeCount());
                        stats.dislikesDone = true;
                        onStatsLoaded(videoId, stats);
                    },
                    error -> {
                        stats.dislikesDone = true;
                        onStatsLoaded(videoId, stats);
                    });
        }
    }

    private void onStatsLoaded(String videoId, Stats stats) {
        if (stats.isComplete() && !stats.hasData()) {
            // Probably a network error. Try again next time.
            sStatsCache.remove(videoId);
        }

        if (mVideo == null || !videoId.equals(mVideo.videoId)) {
            return;
        }

        if (!stats.isComplete()) {
            // Wait for both sources: showing the first one and then switching to the other one flickers
            return;
        }

        if (!stats.hasData()) {
            mStats.setVisibility(View.GONE);
            return;
        }

        boolean wasEmpty = mStats.getVisibility() != View.VISIBLE;
        bindStats(stats);
        mStats.setVisibility(View.VISIBLE);

        if (wasEmpty) {
            mStats.setAlpha(0f);
            mStats.animate().alpha(1f).setStartDelay(0).setDuration(mStatsFadeDuration).start();
        }
    }

    private void bindStats(Stats stats) {
        setTextOrHide(mLikes, stats.getLikes());
        setTextOrHide(mDislikes, stats.dislikes);
        mStatsDelim.setVisibility(mLikes.getVisibility() == View.VISIBLE && mDislikes.getVisibility() == View.VISIBLE ?
                View.VISIBLE : View.GONE);
    }

    private void cancelStats() {
        mHandler.removeCallbacks(mLoadStats);
        RxHelper.disposeActions(mMetadataAction, mDislikeAction);
        mMetadataAction = null;
        mDislikeAction = null;
        mStats.animate().cancel();
        mStats.setAlpha(1f);
    }

    private void loadImage() {
        if (mVideo == null) {
            return;
        }

        String primaryUrl = getHighResImageUrl(mVideo);
        String fallbackUrl = getFallbackImageUrl(mVideo);
        String url = primaryUrl != null ? primaryUrl : fallbackUrl;

        if (url == null || url.equals(mImageUrl)) {
            return;
        }

        mImageUrl = url;

        // Load into the hidden backdrop, then fade it in above the visible one
        int backIndex = mFrontBackdrop == 0 ? 1 : 0;
        ImageView back = mBackdrops[backIndex];
        back.animate().cancel();
        back.setAlpha(0f);

        RequestListener<Drawable> listener = new RequestListener<Drawable>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, Target<Drawable> target, boolean isFirstResource) {
                return false;
            }

            @Override
            public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean isFirstResource) {
                if (url.equals(mImageUrl)) {
                    mHandler.post(() -> crossFadeTo(backIndex));
                }
                return false;
            }
        };

        RequestBuilder<Drawable> request = Glide.with(back)
                .load(url)
                .apply(IMAGE_OPTIONS)
                .listener(listener);

        if (primaryUrl != null && fallbackUrl != null) {
            // Max res thumbnail doesn't exist for every video
            request = request.error(Glide.with(back).load(fallbackUrl).apply(IMAGE_OPTIONS).listener(listener));
        }

        request.into(back);
    }

    private void crossFadeTo(int index) {
        if (mFrontBackdrop == index) {
            return;
        }

        ImageView front = mBackdrops[index];
        front.bringToFront();
        front.animate().alpha(1f).setStartDelay(0).setDuration(mFadeDuration).start();

        if (mFrontBackdrop != -1) {
            ImageView old = mBackdrops[mFrontBackdrop];
            old.animate().alpha(0f).setStartDelay(mFadeDuration).setDuration(0).start();
        }

        mFrontBackdrop = index;
    }

    private static String getHighResImageUrl(Video video) {
        // Live streams and custom (clickbait-free) thumbnails have no usable max res image
        if (video.videoId == null || video.isLive || video.isUpcoming || video.altCardImageUrl != null) {
            return null;
        }

        return String.format(YT_THUMB_MAX_RES, video.videoId);
    }

    private static String getFallbackImageUrl(Video video) {
        String url = video.getCardImageUrl();
        return url != null ? url : video.bgImageUrl;
    }

    private static void setTextOrHide(TextView view, CharSequence text) {
        if (TextUtils.isEmpty(text)) {
            view.setText(null);
            view.setVisibility(View.GONE);
        } else {
            view.setText(text);
            view.setVisibility(View.VISIBLE);
        }
    }
}
