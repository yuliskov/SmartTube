package com.liskovsoft.smartyoutubetv2.common.misc;

import android.app.Activity;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AddDevicePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.SignInPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.sharedutils.misc.WeakHashSet;

import java.lang.ref.WeakReference;
import java.util.Random;

public class ScreensaverManager {
    private static final String TAG = ScreensaverManager.class.getSimpleName();
    private static final int MODE_SCREENSAVER = 0;
    private static final int MODE_SCREEN_OFF = 1;
    private static final long ARTWORK_TICK_MS = 5_000;
    private static final int ARTWORK_DRIFT_TICKS = 12; // move the artwork once a minute (burn-in protection)
    private static final WeakHashSet<ScreensaverManager> sInstances = new WeakHashSet<>();
    private static boolean sLockInstance;
    private final WeakReference<Activity> mActivity;
    private final WeakReference<View> mDimContainer;
    private final Runnable mDimScreen = this::dimScreen;
    private final Runnable mUndimScreen = this::undimScreen;
    private final Runnable mUnlockInstance = () -> sLockInstance = false;
    private final Runnable mArtworkTick = this::onArtworkTick;
    private final Random mRandom = new Random();
    private String mArtworkVideoId;
    private int mArtworkTicks;
    private int mMode = MODE_SCREENSAVER;
    private boolean mIsScreenOff;
    private boolean mIsBlocked;
    // Distinct from mIsBlocked: lifecycle suspension stops all screensaver management while
    // the host activity is not in the foreground. Blocked only suppresses user-facing dimming.
    private boolean mIsSuspended;
    private final Runnable mTimeoutHandler = () -> {
        // Playing the video and dialog overlay isn't shown
        if (getViewManager().getTopView() != PlaybackView.class || !getTweaksData().isScreenOffTimeoutEnabled()) {
            return;
        }

        if (!getAppDialogPresenter().isDialogShown()) {
            doScreenOff();
        } else {
            // showing dialog... or recheck...
            enableTimeout();
        }
    };

    public ScreensaverManager(Activity activity) {
        mActivity = new WeakReference<>(activity);
        mDimContainer = new WeakReference<>(createDimContainer(activity));
        enable();
        addToRegistry();
    }

    private View createDimContainer(Activity activity) {
        View rootView = activity.getWindow().getDecorView().getRootView();

        View dimContainer = rootView.findViewById(R.id.dim_container);

        if (dimContainer == null) {
            LayoutInflater layoutInflater = activity.getLayoutInflater();
            dimContainer = layoutInflater.inflate(R.layout.dim_container, null);
            if (rootView instanceof ViewGroup) {
                // NOTE: zoom will be bugged! Frames on top and bottom.
                // Add negative margin to fix un-proper viewport positioning on some devices
                // NOTE: below code is not working!!!
                // NOTE: comment out code below if you don't want this
                //LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                //        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT);
                //params.setMargins(-30, -30, -30, -30);
                //((ViewGroup) rootView).addView(dimContainer, params);

                ((ViewGroup) rootView).addView(dimContainer);
            }
        }

        return dimContainer;
    }

    /**
     * Screen off check
     */
    public void enableChecked() {
        // Fix dialog dimming when using the play button on the remote controller.
        // NOTE: only the last activity will show dimming and in our case the last one is PlaybackActivity
        if (mMode == MODE_SCREEN_OFF || getAppDialogPresenter().isDialogShown()) {
            return;
        }

        enable();
    }

    /**
     * Screen off check
     */
    public void disableChecked() {
        if (mMode == MODE_SCREEN_OFF) {
            return;
        }

        disable();
    }

    public void enable() {
        if (mIsSuspended) {
            return;
        }

        if (mIsBlocked) {
            Log.d(TAG, "Screensaver blocked!");
            return;
        }

        Log.d(TAG, "Enable screensaver");

        disable();
        int delayMs = getGeneralData().getScreensaverTimeoutMs() == GeneralData.SCREENSAVER_TIMEOUT_NEVER ?
                10_000 :
                getGeneralData().getScreensaverTimeoutMs();
        Utils.postDelayed(mDimScreen, delayMs);
    }

    public void disable() {
        if (mIsSuspended) {
            return;
        }

        if (mIsBlocked) {
            Log.d(TAG, "Screensaver blocked!");
            return;
        }

        Log.d(TAG, "Disable screensaver");
        mMode = MODE_SCREENSAVER;
        Utils.removeCallbacks(mDimScreen);
        Utils.postDelayed(mUndimScreen, 0);
    }

    public void doScreenOff() {
        // Ignore suspend if dialog is opened to apply settings immediately
        if (mIsSuspended && !getAppDialogPresenter().isDialogShown()) {
            return;
        }

        // NOTE: disable will create infinite loop
        //disable();
        mMode = MODE_SCREEN_OFF;
        Utils.removeCallbacks(mUndimScreen);
        Utils.postDelayed(mDimScreen, 0);
    }

    /**
     * Stop managing the screensaver while the host activity is not in the foreground.
     * Distinct from {@link #setBlocked(boolean)}: blocked only suppresses user-facing dimming,
     * while suspension always releases wake suppression and ignores later playback events.
     */
    public void suspend() {
        mIsSuspended = true;
        // Leave mUnlockInstance queued so the shared registry lock cannot be stranded.
        Utils.removeCallbacks(mDimScreen, mUndimScreen, mTimeoutHandler, mArtworkTick);
        if (!mIsBlocked) {
            hideDimOverlay();
        }
        enableSystemScreensaver();
    }

    /**
     * Resume the existing dimming policy after the host activity returns to the foreground.
     */
    public void resume() {
        mIsSuspended = false;
        enable();
        if (mIsBlocked) {
            disableSystemScreensaver();
        }
    }

    /**
     * Idempotent cleanup for activity destruction. Releases suppression and drops this instance
     * from the shared registry without cancelling an in-flight registry unlock.
     */
    public void cleanup() {
        suspend();
        sInstances.remove(this);
    }

    public boolean isScreenOff() {
        return mIsScreenOff;
    }

    public void setBlocked(boolean blocked) {
        mIsBlocked = blocked;
    }

    private void enableTimeout() {
        // Playing the video and dialog overlay isn't shown
        if (getViewManager().getTopView() != PlaybackView.class || !getTweaksData().isScreenOffTimeoutEnabled()) {
            disableTimeout();
            return;
        }

        Log.d(TAG, "Starting auto hide ui timer...");
        disableTimeout();
        Utils.postDelayed(mTimeoutHandler, getTweaksData().getScreenOffTimeoutSec() * 1_000L);
    }

    private void disableTimeout() {
        Log.d(TAG, "Stopping auto hide ui timer...");
        Utils.removeCallbacks(mTimeoutHandler);
    }

    private void dimScreen() {
        showHide(true);
    }

    private void undimScreen() {
        showHide(false);
    }

    private void showHide(boolean show) {
        showHideScreensaver(show);
        showHideDimming(show);
    }

    private void showHideDimming(boolean show) {
        Activity activity = mActivity.get();
        View dimContainer = mDimContainer.get();

        if (activity == null || dimContainer == null) {
            return;
        }

        if (!show) {
            enableTimeout();
        }

        // Disable dimming on certain circumstances
        if (show && mMode == MODE_SCREENSAVER &&
                (       isPlaying() ||
                        isSigning() ||
                        getGeneralData().getScreensaverTimeoutMs() == GeneralData.SCREENSAVER_TIMEOUT_NEVER
                )
        ) {
            return;
        }

        int screenOffColor = Utils.getColor(activity, R.color.black, getTweaksData().getScreenOffDimmingPercents());
        //int screenOffColorResId = getPlayerTweaksData().getScreenOffDimmingPercents() == 50 ? DIM_50 : DIM_100;
        int screensaverColor = Utils.getColor(activity, R.color.black, getGeneralData().getScreensaverDimmingPercents());
        //int screensaverColorResId = getGeneralData().getScreensaverMode() == GeneralData.SCREENSAVER_MODE_NORMAL ? DIM_50 : DIM_100;

        dimContainer.setBackgroundColor(mMode == MODE_SCREENSAVER ? screensaverColor : screenOffColor);
        //dimContainer.setBackgroundResource(mMode == MODE_SCREENSAVER ? screensaverColorResId : screenOffColorResId);
        dimContainer.setVisibility(show ? View.VISIBLE : View.GONE);

        // Ambient dimming: keep the artwork of the current video visible on top of the dimmed player
        showHideArtwork(show && mMode == MODE_SCREEN_OFF && getTweaksData().isScreenOffArtworkEnabled());

        mIsScreenOff = mMode == MODE_SCREEN_OFF && getTweaksData().getScreenOffDimmingPercents() == 100 && show;

        if (mIsScreenOff) {
            hidePlayerOverlay();
        }

        notifyRegistry();
    }

    private void showHideScreensaver(boolean show) {
        Activity activity = mActivity.get();

        if (activity == null) {
            return;
        }

        if (sLockInstance) {
            Helpers.enableScreensaver(activity);
            return;
        }

        // Disable screensaver on certain circumstances
        // Fix screen off before the video started
        if (show && (isPlaying() || isSigning() || getGeneralData().isScreensaverDisabled() || (mMode == MODE_SCREEN_OFF && getPosition() == 0))) {
            Helpers.disableScreensaver(activity);
            return;
        }

        if (show) {
            Helpers.enableScreensaver(activity);
        } else {
            Helpers.disableScreensaver(activity);
        }
    }

    private boolean isPlaying() {
        Activity activity = mActivity.get();

        if (activity == null) {
            return false;
        }

        PlaybackView playbackView = PlaybackPresenter.instance(activity).getView();
        return playbackView != null && !playbackView.isEmbedMuted() && playbackView.isPlaying();
    }

    private long getPosition() {
        Activity activity = mActivity.get();

        if (activity == null) {
            return 0;
        }

        PlaybackView playbackView = PlaybackPresenter.instance(activity).getView();
        // Fix screen off before the video started
        return playbackView != null ? playbackView.getPositionMs() : 0;
    }

    private boolean isSigning() {
        Activity activity = mActivity.get();

        if (activity == null) {
            return false;
        }

        return SignInPresenter.instance(activity).getView() != null || AddDevicePresenter.instance(activity).getView() != null;
    }

    private void hidePlayerOverlay() {
        Activity activity = mActivity.get();

        if (activity == null) {
            return;
        }

        PlaybackView playbackView = PlaybackPresenter.instance(activity).getView();

        if (playbackView != null) {
            playbackView.showOverlay(false);
        }
    }

    /**
     * Hide the dim overlay without going through {@link #undimScreen()}, which would
     * reacquire wake suppression via {@link Helpers#disableScreensaver(Activity)}.
     */
    private void hideDimOverlay() {
        View dimContainer = mDimContainer.get();

        if (dimContainer != null) {
            dimContainer.setVisibility(View.GONE);
        }

        showHideArtwork(false);

        mIsScreenOff = false;
    }

    private void showHideArtwork(boolean show) {
        View dimContainer = mDimContainer.get();
        View container = dimContainer != null ? dimContainer.findViewById(R.id.dim_artwork_container) : null;

        Utils.removeCallbacks(mArtworkTick);

        if (container == null) {
            return;
        }

        if (!show) {
            container.setVisibility(View.GONE);
            mArtworkVideoId = null;
            return;
        }

        mArtworkTicks = 0;
        // Dim the artwork too, following the dimming amount (60% -> ~0.6, 100% -> 0.3)
        container.setAlpha(Math.max(0.3f, 1f - getTweaksData().getScreenOffDimmingPercents() * 0.007f));
        bindArtwork(container, true);
        Utils.postDelayed(mArtworkTick, ARTWORK_TICK_MS);
    }

    /**
     * Follows the next track of a playlist and slowly moves the artwork around.
     */
    private void onArtworkTick() {
        View dimContainer = mDimContainer.get();
        View container = dimContainer != null ? dimContainer.findViewById(R.id.dim_artwork_container) : null;

        if (container == null || dimContainer.getVisibility() != View.VISIBLE || container.getVisibility() != View.VISIBLE) {
            return;
        }

        bindArtwork(container, false);

        if (++mArtworkTicks % ARTWORK_DRIFT_TICKS == 0) {
            driftArtwork(container, dimContainer);
        }

        Utils.postDelayed(mArtworkTick, ARTWORK_TICK_MS);
    }

    private void bindArtwork(View container, boolean force) {
        Activity activity = mActivity.get();
        Video video = activity != null ? PlaybackPresenter.instance(activity).getVideo() : null;

        if (video == null) {
            container.setVisibility(View.GONE);
            mArtworkVideoId = null;
            return;
        }

        if (!force && TextUtils.equals(video.videoId, mArtworkVideoId)) {
            return;
        }

        mArtworkVideoId = video.videoId;

        TextView title = container.findViewById(R.id.dim_artwork_title);
        TextView subtitle = container.findViewById(R.id.dim_artwork_subtitle);
        ImageView artwork = container.findViewById(R.id.dim_artwork);

        title.setText(video.getTitleFull());
        subtitle.setText(video.getAuthor());

        int radiusPx = (int) (12 * activity.getResources().getDisplayMetrics().density);

        try {
            Glide.with(activity)
                    .load(video.getCardImageUrl())
                    .transform(new CenterCrop(), new RoundedCorners(radiusPx))
                    .into(artwork);
        } catch (IllegalArgumentException e) {
            // You cannot start a load for a destroyed activity
            Log.e(TAG, e.getMessage());
        }

        container.setVisibility(View.VISIBLE);
    }

    private void driftArtwork(View container, View parent) {
        float maxX = Math.max(0, (parent.getWidth() - container.getWidth()) / 2f) * 0.8f;
        float maxY = Math.max(0, (parent.getHeight() - container.getHeight()) / 2f) * 0.8f;

        container.animate()
                .translationX((mRandom.nextFloat() * 2 - 1) * maxX)
                .translationY((mRandom.nextFloat() * 2 - 1) * maxY)
                .setDuration(3_000)
                .start();
    }

    private void enableSystemScreensaver() {
        Activity activity = mActivity.get();

        if (activity != null) {
            Helpers.enableScreensaver(activity);
        }
    }

    private void disableSystemScreensaver() {
        Activity activity = mActivity.get();

        if (activity != null) {
            Helpers.disableScreensaver(activity);
        }
    }

    private void addToRegistry() {
        sInstances.add(this);
    }

    private void notifyRegistry() {
        if (mIsSuspended || sLockInstance) {
            return;
        }

        sLockInstance = true;

        sInstances.forEach(item -> {
            if (item != this) {
                item.disableChecked();
            }
        });

        Utils.postDelayed(mUnlockInstance, 0);
    }

    private AppDialogPresenter getAppDialogPresenter() {
        return AppDialogPresenter.instance(mActivity.get());
    }

    private ViewManager getViewManager() {
        return ViewManager.instance(mActivity.get());
    }

    private PlayerTweaksData getTweaksData() {
        return PlayerTweaksData.instance(mActivity.get());
    }

    private GeneralData getGeneralData() {
        return GeneralData.instance(mActivity.get());
    }
}
