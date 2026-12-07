package com.liskovsoft.smartyoutubetv2.tv.ui.channel;

import android.os.Bundle;
import androidx.fragment.app.Fragment;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.ChannelPresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.LeanbackActivity;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

public class ChannelActivity extends LeanbackActivity {
    private static final String TAG = ChannelActivity.class.getSimpleName();
    private ChannelFragment mFragment;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(ModernUi.isEnabled() ? R.layout.modern_channel : R.layout.fragment_channel);
        Fragment fragment = getSupportFragmentManager().findFragmentById(R.id.channel_fragment);
        mFragment = fragment instanceof ChannelFragment ? (ChannelFragment) fragment : null; // modern: ModernChannelFragment
    }

    @Override
    public void finishReally() {
        super.finishReally();

        if (mFragment != null) {
            mFragment.onFinish();
        } else {
            ChannelPresenter.instance(this).onFinish();
        }
    }
}
