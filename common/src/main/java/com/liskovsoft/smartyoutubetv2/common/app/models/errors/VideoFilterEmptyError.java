package com.liskovsoft.smartyoutubetv2.common.app.models.errors;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.VideoFilterPresenter;

public class VideoFilterEmptyError implements ErrorFragmentData {
    private final Context mContext;

    public VideoFilterEmptyError(Context context) {
        mContext = context;
    }

    @Override
    public void onAction() {
        VideoFilterPresenter.instance(mContext).disableFilter();
    }

    @Override
    public String getMessage() {
        return mContext.getString(R.string.video_filter_nothing_found);
    }

    @Override
    public String getActionText() {
        return mContext.getString(R.string.video_filter_turn_off);
    }
}
