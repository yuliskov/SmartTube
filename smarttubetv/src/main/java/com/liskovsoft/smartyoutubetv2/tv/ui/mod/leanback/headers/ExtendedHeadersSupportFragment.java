package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.headers;

import android.content.res.Resources;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.View.OnLayoutChangeListener;
import android.view.ViewGroup;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.ViewTreeObserver;
import androidx.core.content.ContextCompat;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.GlassDrawable;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.GlassSourceLayout;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.leanback.app.HeadersSupportFragment;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.Row;
import androidx.leanback.widget.RowHeaderPresenter;
import androidx.leanback.widget.VerticalGridView;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.KeyHelpers;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

public class ExtendedHeadersSupportFragment extends HeadersSupportFragment {
    public interface OnHeaderLongPressedListener {
        /**
         * Called when a header item has been long pressed.
         *
         * @param viewHolder Row ViewHolder object corresponding to the selected Header.
         * @param row Row object corresponding to the selected Header.
         */
        void onHeaderLongPressed(RowHeaderPresenter.ViewHolder viewHolder, Row row);
    }

    private OnHeaderLongPressedListener mOnHeaderLongPressedListener;
    private GlassDrawable mGlass;
    private GlassSourceLayout mGlassSource;
    // Keeps the blurred backdrop aligned while the panel slides
    private final ViewTreeObserver.OnPreDrawListener mGlassPositionListener = () -> {
        if (mGlass != null) {
            mGlass.checkPosition();
        }
        return true;
    };

    public ExtendedHeadersSupportFragment() {
        Helpers.setField(this, "mAdapterListener", mCustomAdapterListener);
    }

    public void setOnHeaderLongPressedListener(OnHeaderLongPressedListener listener) {
        mOnHeaderLongPressedListener = listener;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (ModernUi.isEnabled()) {
            // Floating panel highlights the focused item with a pill, no zoom
            setItemScaleEnabled(false);
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (ModernUi.isEnabled()) {
            applyFloatingPanelStyle(view);
        }
    }

    @Override
    public void onDestroyView() {
        View view = getView();

        if (view != null) {
            view.getViewTreeObserver().removeOnPreDrawListener(mGlassPositionListener);
        }

        if (mGlass != null) {
            mGlass.release();
            mGlass = null;
        }

        super.onDestroyView();
    }

    /**
     * Glass panel: takes a blurred copy of the content. Call it right before the panel slides in.
     */
    public void captureGlassBackdrop() {
        if (mGlass != null) {
            mGlass.capture(getActivity());
        }
    }

    /**
     * Glass panel: content blurred live behind the panel (Android 12+, the snapshot is used otherwise)
     */
    public void setGlassSource(GlassSourceLayout source) {
        mGlassSource = source;

        if (mGlass != null) {
            mGlass.setSource(source);
        }
    }

    @Override
    public void setAlignment(int windowAlignOffsetTop) {
        super.setAlignment(windowAlignOffsetTop);

        VerticalGridView grid = getVerticalGridView();

        if (ModernUi.isEnabled() && grid != null) {
            // Panel list starts at the top and scrolls only when needed, keeping the focused item centered
            grid.setItemAlignmentOffset(0);
            grid.setItemAlignmentOffsetPercent(50f);
            grid.setWindowAlignmentOffset(0);
            grid.setWindowAlignmentOffsetPercent(50f);
            grid.setWindowAlignment(VerticalGridView.WINDOW_ALIGN_BOTH_EDGE);
        }
    }

    /**
     * Turns the full height header column into a rounded floating panel
     */
    private void applyFloatingPanelStyle(View root) {
        Resources res = root.getResources();
        int margin = res.getDimensionPixelSize(R.dimen.modern_nav_panel_margin);
        int paddingVertical = res.getDimensionPixelSize(R.dimen.modern_nav_panel_padding_vertical);
        int paddingHorizontal = res.getDimensionPixelSize(R.dimen.modern_nav_panel_padding_horizontal);

        // Frosted glass: blurred copy of the content behind the panel (see captureGlassBackdrop)
        mGlass = new GlassDrawable(root,
                res.getDimension(R.dimen.modern_nav_panel_corner_radius),
                ContextCompat.getColor(root.getContext(), R.color.modern_nav_glass_tint),
                ContextCompat.getColor(root.getContext(), R.color.modern_nav_panel_bg),
                ContextCompat.getColor(root.getContext(), R.color.modern_nav_glass_highlight),
                ContextCompat.getColor(root.getContext(), R.color.modern_nav_glass_stroke),
                res.getDimension(R.dimen.modern_nav_glass_stroke_width));
        mGlass.setSource(mGlassSource);
        root.setBackground(mGlass);
        root.getViewTreeObserver().addOnPreDrawListener(mGlassPositionListener);
        root.setPadding(0, paddingVertical, 0, paddingVertical);

        if (Build.VERSION.SDK_INT >= 21) {
            root.setElevation(res.getDimension(R.dimen.modern_nav_panel_elevation));
            root.setClipToOutline(true); // keep items inside rounded corners
        }

        ViewGroup.LayoutParams lp = root.getLayoutParams();
        if (lp instanceof MarginLayoutParams) {
            ((MarginLayoutParams) lp).topMargin = margin;
            ((MarginLayoutParams) lp).bottomMargin = margin;
        }
        if (lp instanceof FrameLayout.LayoutParams) {
            // Panel shrinks to its items (see fitPanelToContent) and stays vertically centered
            ((FrameLayout.LayoutParams) lp).gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        }
        root.setLayoutParams(lp);

        View fadingEdge = root.findViewById(R.id.fade_out_edge);
        if (fadingEdge != null) {
            fadingEdge.setVisibility(View.GONE);
        }

        VerticalGridView grid = getVerticalGridView();
        if (grid != null) {
            grid.setBackgroundColor(Color.TRANSPARENT); // panel draws the background
            grid.setVerticalSpacing(res.getDimensionPixelSize(R.dimen.modern_nav_item_spacing));
            grid.setPadding(paddingHorizontal, grid.getPaddingTop(), paddingHorizontal, grid.getPaddingBottom());
            ViewGroup.LayoutParams gridLp = grid.getLayoutParams();
            gridLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            grid.setLayoutParams(gridLp);

            // Runs on every grid layout pass, including the ones caused by adding/removing sections
            grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitPanelToContent(root, grid));
        }
    }

    /**
     * Sizes the floating panel to its items, so a short section list (e.g. sections hidden in settings)
     * gives a short, centered panel. Falls back to full height when the items don't fit.
     */
    private void fitPanelToContent(View root, VerticalGridView grid) {
        ViewGroup.LayoutParams lp = root.getLayoutParams();
        View dock = (View) root.getParent();

        if (!(lp instanceof MarginLayoutParams) || dock == null || dock.getHeight() == 0 || grid.getAdapter() == null) {
            return;
        }

        int itemCount = grid.getAdapter().getItemCount();

        if (itemCount == 0) {
            return;
        }

        Resources res = root.getResources();
        View firstChild = grid.getChildAt(0);
        int itemHeight = firstChild != null && firstChild.getHeight() > 0 ?
                firstChild.getHeight() : res.getDimensionPixelSize(R.dimen.modern_nav_item_height);
        int spacing = grid.getVerticalSpacing();

        int contentHeight = itemCount * itemHeight + (itemCount - 1) * spacing
                + grid.getPaddingTop() + grid.getPaddingBottom()
                + root.getPaddingTop() + root.getPaddingBottom();
        MarginLayoutParams mlp = (MarginLayoutParams) lp;
        int availableHeight = dock.getHeight() - dock.getPaddingTop() - dock.getPaddingBottom()
                - mlp.topMargin - mlp.bottomMargin;

        int targetHeight = contentHeight < availableHeight ? contentHeight : ViewGroup.LayoutParams.MATCH_PARENT;

        if (lp.height != targetHeight) {
            lp.height = targetHeight;
            // Can't request a layout from inside the layout pass
            root.post(() -> root.setLayoutParams(lp));
        }
    }

    private final ItemBridgeAdapter.AdapterListener mCustomAdapterListener =
            new ItemBridgeAdapter.AdapterListener() {
                @Override
                public void onCreate(final ItemBridgeAdapter.ViewHolder viewHolder) {
                    ItemBridgeAdapter.Wrapper wrapper = (ItemBridgeAdapter.Wrapper) Helpers.getField(ExtendedHeadersSupportFragment.this, "mWrapper");
                    OnLayoutChangeListener layoutChangeListener = (OnLayoutChangeListener) Helpers.getField(ExtendedHeadersSupportFragment.this, "sLayoutChangeListener");

                    View headerView = viewHolder.getViewHolder().view;
                    headerView.setOnClickListener(v -> {
                        OnHeaderClickedListener onHeaderClickedListener =
                                (OnHeaderClickedListener) Helpers.getField(ExtendedHeadersSupportFragment.this, "mOnHeaderClickedListener");
                        if (onHeaderClickedListener != null) {
                            onHeaderClickedListener.onHeaderClicked(
                                    (RowHeaderPresenter.ViewHolder) viewHolder.getViewHolder(),
                                    (Row) viewHolder.getItem());
                        }
                    });

                    // NEW CODE
                    headerView.setOnLongClickListener(v -> {
                        if (mOnHeaderLongPressedListener != null) {
                            mOnHeaderLongPressedListener.onHeaderLongPressed(
                                    (RowHeaderPresenter.ViewHolder) viewHolder.getViewHolder(),
                                    (Row) viewHolder.getItem());
                            return true; // don't provoke single click event
                        }

                        return false; // work as usual
                    });

                    // NEW CODE
                    headerView.setOnKeyListener((v, keyCode, event) -> {
                        if (mOnHeaderLongPressedListener != null) {
                            if (KeyHelpers.isMenuKey(keyCode)) {
                                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                                    mOnHeaderLongPressedListener.onHeaderLongPressed(
                                            (RowHeaderPresenter.ViewHolder) viewHolder.getViewHolder(),
                                            (Row) viewHolder.getItem());
                                }
                            }
                        }

                        return false; // enable navigation events
                    });

                    if (wrapper != null) {
                        viewHolder.itemView.addOnLayoutChangeListener(layoutChangeListener);
                    } else {
                        headerView.addOnLayoutChangeListener(layoutChangeListener);
                    }
                }

            };
}
