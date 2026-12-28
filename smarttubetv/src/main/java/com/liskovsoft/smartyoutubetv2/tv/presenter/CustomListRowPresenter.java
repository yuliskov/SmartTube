package com.liskovsoft.smartyoutubetv2.tv.presenter;

import androidx.leanback.widget.ListRowPresenter;
import androidx.leanback.widget.ShadowOverlayHelper;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

public class CustomListRowPresenter extends ListRowPresenter {
    private int mChildRoundedCornerRadius;

    public CustomListRowPresenter() {
        super(ViewUtil.FOCUS_ZOOM_FACTOR, ViewUtil.FOCUS_DIMMER_ENABLED);
        setSelectEffectEnabled(ViewUtil.ROW_SELECT_EFFECT_ENABLED);
    }

    /**
     * Custom radius of the child rounded corners (0 - leanback default).<br/>
     * NOTE: the row's dynamic shadow replaces the child's outline provider, so cards can't round themselves.<br/>
     * Call before the rows are created. Requires {@link #enableChildRoundedCorners(boolean)}.
     */
    public void setChildRoundedCornerRadius(int radiusPx) {
        mChildRoundedCornerRadius = radiusPx;
    }

    @Override
    protected ShadowOverlayHelper.Options createShadowOverlayOptions() {
        if (mChildRoundedCornerRadius > 0) {
            return new ShadowOverlayHelper.Options().roundedCornerRadius(mChildRoundedCornerRadius);
        }

        return super.createShadowOverlayOptions();
    }
}
