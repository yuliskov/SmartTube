package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tooltips;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import androidx.annotation.Nullable;
import android.widget.ImageView;

/**
 * Modern player button. Reports focus changes without using OnFocusChangeListener
 * (the listener slot is taken by {@link TooltipCompatHandler}).
 */
public class FocusAwareImageView extends ImageView {
    public interface FocusCallback {
        void onFocusChanged(boolean hasFocus);
    }

    private FocusCallback mFocusCallback;

    public FocusAwareImageView(Context context) {
        super(context);
    }

    public FocusAwareImageView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public FocusAwareImageView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setFocusCallback(FocusCallback callback) {
        mFocusCallback = callback;
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, @Nullable Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);

        if (mFocusCallback != null) {
            mFocusCallback.onFocusChanged(gainFocus);
        }
    }
}
