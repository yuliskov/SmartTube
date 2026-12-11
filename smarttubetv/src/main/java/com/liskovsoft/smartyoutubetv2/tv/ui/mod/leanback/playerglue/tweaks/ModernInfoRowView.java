package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;

/**
 * Modern player: row of channel / like / dislike above the seek bar.<br/>
 * Coming from the seek bar (UP), the focus starts at the first button (the default would pick the last one).
 */
public class ModernInfoRowView extends LinearLayout {
    public ModernInfoRowView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected boolean onRequestFocusInDescendants(int direction, Rect previouslyFocusedRect) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);

            if (child.getVisibility() == View.VISIBLE && child.isFocusable() && child.requestFocus()) {
                return true;
            }
        }

        return super.onRequestFocusInDescendants(direction, previouslyFocusedRect);
    }
}
