package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionStepper;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.VideoLengthData;

import java.util.ArrayList;
import java.util.List;

public class VideoFilterPresenter extends BasePresenter<Void> {
    private final VideoLengthData mVideoLengthData;
    private boolean mIsChanged;

    private VideoFilterPresenter(Context context) {
        super(context);
        mVideoLengthData = VideoLengthData.instance(context);
    }

    public static VideoFilterPresenter instance(Context context) {
        return new VideoFilterPresenter(context);
    }

    public void show() {
        AppDialogPresenter dialogPresenter = AppDialogPresenter.instance(getContext());

        // The first limit turns the filter on
        if (mVideoLengthData.hasLimits()) {
            appendState(dialogPresenter);
        }

        List<Integer> minLimits = new ArrayList<>(VideoLengthData.LIMITS_MINUTES);
        minLimits.add(0, VideoLengthData.NO_LIMIT);
        appendLimit(dialogPresenter, R.string.video_filter_min, minLimits, true);

        List<Integer> maxLimits = new ArrayList<>(VideoLengthData.LIMITS_MINUTES);
        maxLimits.add(VideoLengthData.NO_LIMIT);
        appendLimit(dialogPresenter, R.string.video_filter_max, maxLimits, false);

        dialogPresenter.appendSingleSwitch(UiOptionItem.from(getContext().getString(R.string.video_filter_hide_unknown), option -> {
            mVideoLengthData.setHideUnknownLengthEnabled(option.isSelected());
            mIsChanged = true;
        }, mVideoLengthData.isHideUnknownLengthEnabled()));

        dialogPresenter.showDialog(getContext().getString(R.string.video_filter), () -> {
            if (mIsChanged) {
                refreshHome();
            }
        });
    }

    /**
     * Turns the filter on/off using the last limits
     */
    public void toggleFilter() {
        if (!mVideoLengthData.hasLimits()) {
            show();
            return;
        }

        mVideoLengthData.setFilterEnabled(!mVideoLengthData.isFilterEnabled());
        refreshHome();
    }

    public void disableFilter() {
        mVideoLengthData.setFilterEnabled(false);
        refreshHome();
    }

    /**
     * Short description of the limits in minutes e.g. 10–30
     */
    public String getLimitsLabel() {
        int min = mVideoLengthData.getMinMinutes();
        int max = mVideoLengthData.getMaxMinutes();

        if (min != VideoLengthData.NO_LIMIT && max != VideoLengthData.NO_LIMIT) {
            return min + "–" + max;
        }

        return min != VideoLengthData.NO_LIMIT ? "≥" + min : "≤" + max;
    }

    /**
     * @param limits ordered from the lowest to the highest one, contains the disabled state
     */
    private void appendLimit(AppDialogPresenter dialogPresenter, int titleResId, List<Integer> limits, boolean isMin) {
        dialogPresenter.appendStepper(getContext().getString(titleResId), new OptionStepper() {
            @Override
            public int getCount() {
                return limits.size();
            }

            @Override
            public int getIndex() {
                return limits.indexOf(getMinutes());
            }

            @Override
            public void setIndex(int index) {
                if (isMin) {
                    mVideoLengthData.setMinMinutes(limits.get(index));
                } else {
                    mVideoLengthData.setMaxMinutes(limits.get(index));
                }
                mIsChanged = true;
            }

            @Override
            public CharSequence getTitle() {
                return getMinutes() == VideoLengthData.NO_LIMIT ? getContext().getString(R.string.option_disabled) :
                        getContext().getString(R.string.video_filter_minutes, getMinutes());
            }

            private int getMinutes() {
                return isMin ? mVideoLengthData.getMinMinutes() : mVideoLengthData.getMaxMinutes();
            }
        });
    }

    private void appendState(AppDialogPresenter dialogPresenter) {
        dialogPresenter.appendStepper(getContext().getString(R.string.video_filter_state), new OptionStepper() {
            @Override
            public int getCount() {
                return mVideoLengthData.hasLimits() ? 2 : 1; // the filter does nothing without the limits
            }

            @Override
            public int getIndex() {
                return mVideoLengthData.isFilterEnabled() ? 1 : 0;
            }

            @Override
            public void setIndex(int index) {
                mVideoLengthData.setFilterEnabled(index == 1);
                mIsChanged = true;
            }

            @Override
            public CharSequence getTitle() {
                return getContext().getString(mVideoLengthData.isFilterEnabled() ? R.string.video_filter_on : R.string.video_filter_off);
            }
        });
    }

    private void refreshHome() {
        BrowsePresenter browsePresenter = BrowsePresenter.instance(getContext());

        if (browsePresenter.isHomeSection()) {
            browsePresenter.refresh(false);
        }
    }
}
