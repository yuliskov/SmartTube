package com.liskovsoft.smartyoutubetv2.tv.presenter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.leanback.widget.ShadowOverlayHelper;
import androidx.leanback.widget.VerticalGridPresenter;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

public class CustomVerticalGridPresenter extends VerticalGridPresenter {
    private final int mLayoutResId;
    private final int mRootResId;

    public CustomVerticalGridPresenter() {
        this(-1, -1);
    }

    public CustomVerticalGridPresenter(int layoutResId, int rootResId) {
        this(layoutResId, rootResId, ViewUtil.FOCUS_ZOOM_FACTOR, ViewUtil.FOCUS_DIMMER_ENABLED);
    }

    public CustomVerticalGridPresenter(int layoutResId, int rootResId, int focusZoomFactor, boolean useFocusDimmer) {
        super(focusZoomFactor, useFocusDimmer);

        mLayoutResId = layoutResId;
        mRootResId = rootResId;
    }

    private int mChildRoundedCornerRadius;

    /**
     * Custom radius of the child rounded corners (0 - leanback default).<br/>
     * NOTE: the grid's dynamic shadow replaces the child's outline provider, so cards can't round themselves.<br/>
     * Call before the grid is created. Requires {@link #enableChildRoundedCorners(boolean)}.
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

    /**
     * Subclass may override this to inflate a different layout.
     */
    @Override
    protected ViewHolder createGridViewHolder(ViewGroup parent) {
        if (mLayoutResId > 0 && mRootResId > 0) {
            View root = LayoutInflater.from(parent.getContext()).inflate(
                    mLayoutResId, parent, false);
            return new ViewHolder(root.findViewById(mRootResId));
        }

        ViewHolder viewHolder = super.createGridViewHolder(parent);

        // Not working!!!
        // Tweaking grid to fix broken UI layout on some devices like Shield
        //if (viewHolder.getGridView() != null) {
        //    viewHolder.getGridView().setGravity(Gravity.TOP | Gravity.START);
        //    viewHolder.getGridView().setItemViewCacheSize(0);
        //    //viewHolder.getGridView().setItemAlignmentOffsetPercent(0);
        //    //viewHolder.getGridView().setItemAlignmentOffsetWithPadding(true);
        //}

        return viewHolder;
    }
}
