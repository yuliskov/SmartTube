package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import android.os.Bundle;
import android.view.View;

import androidx.leanback.widget.VerticalGridPresenter;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.interfaces.HeroHost;

/**
 * Subscriptions, History and Playback queue sections of the modern layout: looks like the home screen (hero header, home cards, three per row)
 */
public class SubscriptionsGridFragment extends VideoGridFragment {
    @Override
    protected VideoCardPresenter createCardPresenter() {
        // Same cards as on the home rows
        return new VideoCardPresenter(true);
    }

    @Override
    protected void onGridPresenterCreated(VerticalGridPresenter presenter) {
        HeroGridHelper.applyHeroGrid(presenter, getContext());
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (HeroGridHelper.getHeroHost(this) != null) {
            HeroGridHelper.applyHeroAlignment(getBrowseGrid());
        }
    }

    @Override
    public void onStart() {
        super.onStart();

        HeroHost heroHost = HeroGridHelper.getHeroHost(this);
        if (heroHost != null) {
            heroHost.showHero(this);
        }
    }

    @Override
    public void onStop() {
        HeroHost heroHost = HeroGridHelper.getHeroHost(this);
        if (heroHost != null) {
            heroHost.hideHero(this);
        }

        super.onStop();
    }

    @Override
    protected void onVideoSelected(Video item) {
        HeroHost heroHost = HeroGridHelper.getHeroHost(this);
        if (heroHost != null) {
            heroHost.setHeroVideo(item);
        }
    }
}
