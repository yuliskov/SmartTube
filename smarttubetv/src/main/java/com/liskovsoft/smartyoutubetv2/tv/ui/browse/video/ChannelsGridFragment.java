package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import android.content.Context;
import android.os.Bundle;
import android.util.Pair;
import android.view.View;
import android.widget.FrameLayout;

import androidx.leanback.widget.FocusHighlight;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.VerticalGridPresenter;
import androidx.leanback.widget.VerticalGridView;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.presenter.ModernChannelCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomVerticalGridPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.SearchFieldPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.base.LongClickPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.interfaces.HeroHost;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.ChannelRailView;

/**
 * Channels section of the modern layout: avatar rail (expands with the names when focused, search on top),
 * hero header and home cards, three per row
 */
public class ChannelsGridFragment extends MultiVideoGridFragment {
    private boolean mFocusVideosPending;

    @Override
    protected LongClickPresenter createChannelPresenter() {
        return new ModernChannelCardPresenter();
    }

    @Override
    protected LongClickPresenter createVideoPresenter() {
        return new ChannelVideoCardPresenter();
    }

    @Override
    protected VerticalGridPresenter createChannelGridPresenter() {
        // Left avatar rail: no zoom/shadow, the rail draws the focus pill
        return new CustomVerticalGridPresenter(R.layout.modern_channel_rail, R.id.browse_grid1, FocusHighlight.ZOOM_FACTOR_NONE, false);
    }

    @Override
    protected void onGridPresentersCreated(VerticalGridPresenter presenter1, VerticalGridPresenter presenter2) {
        presenter1.setShadowEnabled(false);
        presenter1.enableChildRoundedCorners(false);
        HeroGridHelper.applyHeroGrid(presenter2, getContext());
    }

    @Override
    protected Presenter createSearchFieldPresenter() {
        return new SearchFieldPresenter(true);
    }

    @Override
    protected boolean isSearchHeaderEnabled() {
        // The search is always at the top of the avatar rail
        return true;
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        VerticalGridView videos = getBrowseGrid2();

        if (videos != null) {
            videos.setPadding(
                    getResources().getDimensionPixelSize(R.dimen.modern_channel_videos_margin_start), videos.getPaddingTop(),
                    getResources().getDimensionPixelSize(R.dimen.modern_channel_videos_margin_end), videos.getPaddingBottom());
            HeroGridHelper.applyHeroAlignment(videos);
        }

        // Expanded rail pushes the videos right (no overlap)
        if (getBrowseGrid1() instanceof ChannelRailView) {
            ((ChannelRailView) getBrowseGrid1()).setOnExpandListener(extraWidthPx -> {
                VerticalGridView grid = getBrowseGrid2();
                View slot = grid != null && grid.getParent() instanceof View ? (View) grid.getParent() : grid;
                if (slot != null) {
                    slot.setTranslationX(extraWidthPx);
                }
            });
        }
    }

    @Override
    public void onStart() {
        super.onStart();

        HeroHost heroHost = HeroGridHelper.getHeroHost(this);
        if (heroHost != null) {
            heroHost.showHero(this);
            heroHost.setHeroContentStart(getResources().getDimensionPixelSize(R.dimen.modern_channel_hero_content_start));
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
    protected boolean onChannelClicked(Video item) {
        // Channel's videos are already shown right of the rail
        mFocusVideosPending = true;
        focusVideos();
        return true;
    }

    @Override
    protected void onVideosAdded() {
        if (mFocusVideosPending) {
            focusVideos();
        }
    }

    @Override
    protected void onVideoSelected(Video item) {
        HeroHost heroHost = HeroGridHelper.getHeroHost(this);
        if (heroHost != null) {
            heroHost.setHeroVideo(item);
        }
    }

    /**
     * Clicked channel: close the rail, move to the first video of the channel (now or once loaded)
     */
    private void focusVideos() {
        VerticalGridView grid = getBrowseGrid2();
        RecyclerView.Adapter<?> adapter = grid != null ? grid.getAdapter() : null;

        if (adapter == null || adapter.getItemCount() == 0) {
            return;
        }

        mFocusVideosPending = false;
        setSelectedPosition2(0);
        grid.requestFocus();
    }

    /**
     * The rail takes only the width of its collapsed panel. Expanded, the videos are moved right.
     */
    @Override
    protected FrameLayout createDockItem(Context context, int position) {
        if (position != 0) {
            return super.createDockItem(context, position);
        }

        int slotWidth = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_slot_width);

        FrameLayout item = new FrameLayout(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                setMeasuredDimension(slotWidth, getMeasuredHeight());
            }
        };
        item.setClipChildren(false);

        return item;
    }

    /**
     * Same cards as on the home rows, but exact size: three of them fit right of the rail
     */
    private static class ChannelVideoCardPresenter extends VideoCardPresenter {
        ChannelVideoCardPresenter() {
            super(true);
        }

        @Override
        protected Pair<Integer, Integer> getCardDimensPx(Context context) {
            return new Pair<>(context.getResources().getDimensionPixelSize(R.dimen.modern_channel_card_width),
                    context.getResources().getDimensionPixelSize(R.dimen.modern_channel_card_height));
        }
    }
}
