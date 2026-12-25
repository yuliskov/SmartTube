package com.liskovsoft.smartyoutubetv2.tv.ui.playback.other;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

import com.liskovsoft.sharedutils.helpers.KeyHelpers;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.misc.GestureIndicator;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;

/**
 * Hold OK (or Space/Enter) to play at 2x speed while the button is held, like on the YouTube website.
 * <br/>
 * A short press is replayed unchanged, so the configured OK behavior still works.
 * Only active while the video is playing and the player UI is hidden.
 */
public class HoldToSpeedUpHandler {
    private static final long HOLD_THRESHOLD_MS = 400;
    private static final float BOOST_SPEED = 2.0f;
    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private PlaybackView mView;
    private KeyEvent mPendingDown;
    private boolean mIsBoosted;
    private float mSavedSpeed = 1.0f;
    private final Runnable mEngage = this::engage;

    public interface KeyDispatcher {
        boolean dispatch(KeyEvent event);
    }

    public HoldToSpeedUpHandler(Context context) {
        mContext = context;
    }

    /**
     * @return true if the event was consumed
     */
    public boolean onKeyEvent(KeyEvent event, PlaybackView view, KeyDispatcher passThrough) {
        if (event == null || !KeyHelpers.isConfirmKey(event.getKeyCode())) {
            return false;
        }

        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) {
                // Swallow auto-repeat while we are tracking the hold
                return mPendingDown != null || mIsBoosted;
            }

            if (mIsBoosted || mPendingDown != null || !isEligible(view)) {
                return mIsBoosted;
            }

            mView = view;
            mPendingDown = new KeyEvent(event);
            mHandler.postDelayed(mEngage, HOLD_THRESHOLD_MS);
            return true;
        }

        if (event.getAction() == KeyEvent.ACTION_UP) {
            mHandler.removeCallbacks(mEngage);

            if (mIsBoosted) {
                restore();
                return true;
            }

            if (mPendingDown != null) {
                // Short press: replay the original key down, then let the key up go through normally
                KeyEvent down = mPendingDown;
                mPendingDown = null;
                passThrough.dispatch(down);
            }
        }

        return false;
    }

    /**
     * Call when the player loses focus (pause, PIP etc.) so the boost never sticks.
     */
    public void reset() {
        mHandler.removeCallbacks(mEngage);
        mPendingDown = null;

        if (mIsBoosted) {
            restore();
        }
    }

    private void engage() {
        mPendingDown = null;

        if (!isEligible(mView)) {
            return;
        }

        mSavedSpeed = mView.getSpeed();
        mView.setSpeed(BOOST_SPEED);
        mIsBoosted = true;
        // Stays on screen for the whole hold (a toast would time out)
        if (mContext instanceof Activity) {
            GestureIndicator.show((Activity) mContext, "2x  \u25B6\u25B6", GestureIndicator.POSITION_TOP, 0);
        }
    }

    private void restore() {
        mIsBoosted = false;

        if (mContext instanceof Activity) {
            GestureIndicator.hide((Activity) mContext);
        }

        if (mView != null && mSavedSpeed > 0) {
            mView.setSpeed(mSavedSpeed);
        }

        mView = null;
    }

    private boolean isEligible(PlaybackView view) {
        return view != null
                && PlayerData.instance(mContext).isHoldOkSpeedBoostEnabled()
                && !view.isOverlayShown()
                && view.isPlaying()
                && !view.isInPIPMode();
    }
}
