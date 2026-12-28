package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import androidx.leanback.widget.VerticalGridPresenter;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomVerticalGridPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.ShortsCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;

/**
 * Shorts section of the modern layout: same cards as the Shorts tab of the channel page (title over the picture, rounded).<br/>
 * No hero: vertical pictures don't work as a backdrop.
 */
public class ModernShortsGridFragment extends ShortsGridFragment {
    @Override
    protected VideoCardPresenter createCardPresenter() {
        return new ShortsCardPresenter(true);
    }

    @Override
    protected void onGridPresenterCreated(VerticalGridPresenter presenter) {
        // Column count stays (fitted to the shorts card width), only the rounding changes.
        // Rounding is done by the grid presenter: its dynamic shadow replaces the card's own outline.
        presenter.enableChildRoundedCorners(true);

        if (presenter instanceof CustomVerticalGridPresenter) {
            ((CustomVerticalGridPresenter) presenter).setChildRoundedCornerRadius(
                    getResources().getDimensionPixelSize(R.dimen.modern_card_corner_radius));
        }
    }
}
