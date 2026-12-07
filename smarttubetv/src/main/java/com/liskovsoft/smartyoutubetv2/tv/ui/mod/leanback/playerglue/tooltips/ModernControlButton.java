package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tooltips;

import android.graphics.PorterDuff;
import androidx.core.content.ContextCompat;
import androidx.leanback.widget.Action;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tooltips.ControlButtonPresenterSelector.ActionViewHolder;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions.ChannelAction;

/**
 * Modern player button: bare icon, white circle on focus with a dark icon on it.<br/>
 * All buttons have the same size (as in the classic layout).
 */
final class ModernControlButton {
    private ModernControlButton() {
    }

    static void onCreate(ActionViewHolder vh) {
        if (vh.mFocusableView instanceof FocusAwareImageView) {
            // NOTE: OnFocusChangeListener is replaced by the tooltips
            ((FocusAwareImageView) vh.mFocusableView).setFocusCallback(hasFocus -> updateIconTint(vh, hasFocus));
        }
    }

    static void onBind(ActionViewHolder vh, Action action) {
        // Channel avatar is a picture: don't paint it over
        vh.mTintIconOnFocus = !(action instanceof ChannelAction);
        updateIconTint(vh, vh.mFocusableView.hasFocus());
    }

    private static void updateIconTint(ActionViewHolder vh, boolean focused) {
        if (focused && vh.mTintIconOnFocus) {
            vh.mIcon.setColorFilter(ContextCompat.getColor(vh.mIcon.getContext(), R.color.modern_player_button_focused_icon),
                    PorterDuff.Mode.SRC_IN);
        } else {
            vh.mIcon.clearColorFilter();
        }
    }
}
