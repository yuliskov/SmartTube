/*
 * Copyright (C) 2014 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */
package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tooltips;

import android.content.res.Resources;
import android.graphics.PorterDuff;
import android.text.TextUtils;
import androidx.core.content.ContextCompat;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions.ChannelAction;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.leanback.R;
import androidx.leanback.widget.Action;
import androidx.leanback.widget.PlaybackControlsRow;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.PresenterSelector;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions.PaddingAction;

/**
 * Displays primary and secondary controls for a {@link PlaybackControlsRow}.
 *
 * Binds to items of type {@link Action}.
 */
public class ControlButtonPresenterSelector extends PresenterSelector {
    private final ControlButtonPresenter mPrimaryPresenter;
    private final ControlButtonPresenter mSecondaryPresenter;
    private final Presenter[] mPresenters;

    public ControlButtonPresenterSelector(boolean tooltipsEnabled) {
        this(tooltipsEnabled, false);
    }

    /**
     * @param modern bare icons, white circle on focus, bigger play/pause (see {@link com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi})
     */
    public ControlButtonPresenterSelector(boolean tooltipsEnabled, boolean modern) {
        mPrimaryPresenter = new ControlButtonPresenter(modern ?
                com.liskovsoft.smartyoutubetv2.tv.R.layout.modern_control_button : R.layout.lb_control_button_primary);
        mSecondaryPresenter = new ControlButtonPresenter(modern ?
                com.liskovsoft.smartyoutubetv2.tv.R.layout.modern_control_button : R.layout.lb_control_button_secondary);
        mPrimaryPresenter.isModern = mSecondaryPresenter.isModern = modern;
        mPrimaryPresenter.tooltipsEnabled = mSecondaryPresenter.tooltipsEnabled = tooltipsEnabled;
        mPresenters = new Presenter[]{mPrimaryPresenter};
    }

    /**
     * Returns the presenter for primary controls.
     */
    public Presenter getPrimaryPresenter() {
        return mPrimaryPresenter;
    }

    /**
     * Returns the presenter for secondary controls.
     */
    public Presenter getSecondaryPresenter() {
        return mSecondaryPresenter;
    }

    /**
     * Always returns the presenter for primary controls.
     */
    @Override
    public Presenter getPresenter(Object item) {
        return mPrimaryPresenter;
    }

    @Override
    public Presenter[] getPresenters() {
        return mPresenters;
    }

    static class ActionViewHolder extends Presenter.ViewHolder {
        ImageView mIcon;
        TextView mLabel;
        View mFocusableView;
        boolean mTintIconOnFocus; // modern: dark icon on the white focused circle

        public ActionViewHolder(View view) {
            super(view);
            mIcon = (ImageView) view.findViewById(R.id.icon);
            mLabel = (TextView) view.findViewById(R.id.label);
            mFocusableView = view.findViewById(R.id.button);
        }
    }

    public static class ControlButtonPresenter extends Presenter {
        private int mLayoutResourceId;
        private boolean tooltipsEnabled;
        private boolean isModern;

        ControlButtonPresenter(int layoutResourceId) {
            mLayoutResourceId = layoutResourceId;
        }

        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(mLayoutResourceId, parent, false);
            ActionViewHolder vh = new ActionViewHolder(v);

            if (isModern && vh.mFocusableView instanceof FocusAwareImageView) {
                // NOTE: OnFocusChangeListener is replaced by the tooltips
                ((FocusAwareImageView) vh.mFocusableView).setFocusCallback(hasFocus -> updateModernIconTint(vh, hasFocus));
            }

            return vh;
        }

        private static void updateModernIconTint(ActionViewHolder vh, boolean focused) {
            if (focused && vh.mTintIconOnFocus) {
                vh.mIcon.setColorFilter(ContextCompat.getColor(vh.mIcon.getContext(),
                        com.liskovsoft.smartyoutubetv2.tv.R.color.modern_player_button_focused_icon), PorterDuff.Mode.SRC_IN);
            } else {
                vh.mIcon.clearColorFilter();
            }
        }

        /**
         * Modern: play/pause is bigger and always drawn as a circle. Views are reused, so reset for other actions.
         */
        private static void bindModernStyle(ActionViewHolder vh, Action action) {
            boolean isPlayPause = action instanceof PlaybackControlsRow.PlayPauseAction;
            Resources res = vh.view.getResources();
            int buttonSize = res.getDimensionPixelSize(isPlayPause ?
                    com.liskovsoft.smartyoutubetv2.tv.R.dimen.modern_player_play_button_size : com.liskovsoft.smartyoutubetv2.tv.R.dimen.modern_player_button_size);
            int iconSize = res.getDimensionPixelSize(isPlayPause ?
                    com.liskovsoft.smartyoutubetv2.tv.R.dimen.modern_player_play_icon_size : com.liskovsoft.smartyoutubetv2.tv.R.dimen.modern_player_icon_size);

            ViewGroup.LayoutParams buttonLp = vh.mFocusableView.getLayoutParams();
            if (buttonLp.width != buttonSize) {
                buttonLp.width = buttonLp.height = buttonSize;
                vh.mFocusableView.setLayoutParams(buttonLp);
                ViewGroup.LayoutParams iconLp = vh.mIcon.getLayoutParams();
                iconLp.width = iconLp.height = iconSize;
                vh.mIcon.setLayoutParams(iconLp);
            }

            vh.mFocusableView.setBackgroundResource(isPlayPause ?
                    com.liskovsoft.smartyoutubetv2.tv.R.drawable.modern_player_play_button_bg : com.liskovsoft.smartyoutubetv2.tv.R.drawable.modern_player_button_bg);

            // Channel avatar is a picture: don't paint it over
            vh.mTintIconOnFocus = !(action instanceof ChannelAction);
            updateModernIconTint(vh, vh.mFocusableView.hasFocus());
        }

        // Used inside: com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks.ControlBarPresenter.ViewHolder.bindControlToAction()
        // Restore focus: com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks.ControlBar.onRequestFocusInDescendants()
        @Override
        public void onBindViewHolder(ViewHolder viewHolder, Object item) {
            Action action = (Action) item;
            ActionViewHolder vh = (ActionViewHolder) viewHolder;

            vh.mIcon.setImageDrawable(action.getIcon());
            if (isModern) {
                bindModernStyle(vh, action);
            }
            if (action instanceof PaddingAction) {
                int padding = ((PaddingAction) action).getPadding();
                if (padding > 0) {
                    vh.mIcon.setPadding(padding, padding, padding, padding);
                }
            }
            if (vh.mLabel != null) {
                if (action.getIcon() == null) {
                    vh.mLabel.setText(action.getLabel1());
                } else {
                    vh.mLabel.setText(null);
                }
            }
            CharSequence contentDescription = TextUtils.isEmpty(action.getLabel2())
                    ? action.getLabel1() : action.getLabel2();
            if (!TextUtils.equals(vh.mFocusableView.getContentDescription(), contentDescription)) {
                vh.mFocusableView.setContentDescription(contentDescription);
                vh.mFocusableView.sendAccessibilityEvent(
                        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);

                // MOD: enable control tooltips
                if (tooltipsEnabled) {
                    TooltipCompatHandler.setTooltipText(vh.mFocusableView, action.getLabel1());
                }
            }
        }

        @Override
        public void onUnbindViewHolder(ViewHolder viewHolder) {
            ActionViewHolder vh = (ActionViewHolder) viewHolder;
            vh.mIcon.setImageDrawable(null);
            if (vh.mLabel != null) {
                vh.mLabel.setText(null);
            }
            vh.mFocusableView.setContentDescription(null);
        }

        @Override
        public void setOnClickListener(ViewHolder viewHolder,
                                       View.OnClickListener listener) {
            ((ActionViewHolder) viewHolder).mFocusableView.setOnClickListener(listener);
        }

        public void setOnLongClickListener(ViewHolder viewHolder,
                                       View.OnLongClickListener listener) {
            ((ActionViewHolder) viewHolder).mFocusableView.setOnLongClickListener(listener);
        }
    }
}
