package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Modern layout with the static navigation (see {@link com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi#isStaticNavigation}):
 * while the navigation panel is shown, the content and the hero text move right by the panel's width,
 * like the classic layout. The hero backdrop stays (the glass panel blurs it).
 */
final class StaticNavigation {
    private final View[] mViews;
    private final View mPanel;
    private final int mPanelMargin;
    private final int mDefaultPanelWidth;
    private final long mDuration;
    private AnimatorSet mAnimator;
    private boolean mShifted;

    /**
     * @param panel navigation panel (its width is the shift)
     * @param views moved with the panel
     */
    StaticNavigation(View panel, View... views) {
        mPanel = panel;
        mViews = views;
        mPanelMargin = panel.getResources().getDimensionPixelSize(R.dimen.modern_nav_panel_margin);
        mDefaultPanelWidth = panel.getResources().getDimensionPixelSize(R.dimen.modern_nav_item_width) +
                2 * panel.getResources().getDimensionPixelSize(R.dimen.modern_nav_panel_padding_horizontal);
        mDuration = panel.getResources().getInteger(R.integer.modern_static_nav_duration);
    }

    /**
     * @param animate false to jump to the final position (initial state)
     */
    void setPanelShown(boolean shown, boolean animate) {
        if (mShifted == shown) {
            return;
        }

        mShifted = shown;

        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }

        float target = shown ? getShift() : 0;

        if (!animate) {
            for (View view : mViews) {
                if (view != null) {
                    view.setTranslationX(target);
                }
            }
            return;
        }

        List<Animator> animators = new ArrayList<>();
        for (View view : mViews) {
            if (view != null) {
                animators.add(ObjectAnimator.ofFloat(view, View.TRANSLATION_X, target));
            }
        }

        mAnimator = new AnimatorSet();
        mAnimator.playTogether(animators);
        mAnimator.setDuration(mDuration);
        mAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        mAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnimator == animation) {
                    mAnimator = null;
                }
            }
        });
        mAnimator.start();
    }

    void release() {
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
    }

    /**
     * Panel's footprint: the gap from the screen edge + its width
     */
    private int getShift() {
        int width = mPanel != null ? mPanel.getWidth() : 0;
        return mPanelMargin + (width > 0 ? width : mDefaultPanelWidth);
    }
}
