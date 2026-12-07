package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.headers;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import androidx.core.content.ContextCompat;
import androidx.leanback.widget.VerticalGridView;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.GlassDrawable;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.GlassSourceLayout;

/**
 * Modern layout: turns the full height header column into a rounded floating glass panel
 * that shrinks to its items and stays vertically centered.<br/>
 * Does nothing until {@link #attach} is called (classic layout).
 */
final class FloatingNavPanel {
    private View mRoot;
    private VerticalGridView mGrid;
    private GlassDrawable mGlass;
    private GlassSourceLayout mGlassSource;
    private RecyclerView.Adapter<?> mObservedAdapter;
    private final RecyclerView.AdapterDataObserver mPanelSizeObserver = new RecyclerView.AdapterDataObserver() {
        @Override
        public void onChanged() {
            if (mRoot != null) {
                mRoot.post(FloatingNavPanel.this::fitPanelToContent);
            }
        }

        @Override
        public void onItemRangeInserted(int positionStart, int itemCount) {
            onChanged();
        }

        @Override
        public void onItemRangeRemoved(int positionStart, int itemCount) {
            onChanged();
        }
    };
    // Keeps the blurred backdrop aligned while the panel slides
    private final ViewTreeObserver.OnPreDrawListener mGlassPositionListener = () -> {
        if (mGlass != null) {
            mGlass.checkPosition();
        }
        return true;
    };

    void attach(View root, VerticalGridView grid) {
        mRoot = root;
        mGrid = grid;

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

        if (grid != null) {
            grid.setBackgroundColor(Color.TRANSPARENT); // panel draws the background
            grid.setVerticalSpacing(res.getDimensionPixelSize(R.dimen.modern_nav_item_spacing));
            grid.setPadding(paddingHorizontal, grid.getPaddingTop(), paddingHorizontal, grid.getPaddingBottom());
            ViewGroup.LayoutParams gridLp = grid.getLayoutParams();
            gridLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            grid.setLayoutParams(gridLp);

            // Runs on every grid layout pass, including the ones caused by adding/removing sections
            grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                observeAdapter();
                fitPanelToContent();
            });
        }
    }

    void detach() {
        if (mRoot != null) {
            mRoot.getViewTreeObserver().removeOnPreDrawListener(mGlassPositionListener);
        }

        if (mGlass != null) {
            mGlass.release();
            mGlass = null;
        }

        if (mObservedAdapter != null) {
            mObservedAdapter.unregisterAdapterDataObserver(mPanelSizeObserver);
            mObservedAdapter = null;
        }

        mRoot = null;
        mGrid = null;
    }

    boolean isAttached() {
        return mRoot != null;
    }

    /**
     * Glass panel: takes a blurred copy of the content. Call it right before the panel slides in.
     */
    void captureGlassBackdrop(Activity activity) {
        if (mGlass != null) {
            mGlass.capture(activity);
        }
    }

    /**
     * Glass panel: content blurred live behind the panel (Android 12+, the snapshot is used otherwise)
     */
    void setGlassSource(GlassSourceLayout source) {
        mGlassSource = source;

        if (mGlass != null) {
            mGlass.setSource(source);
        }
    }

    /**
     * Panel list starts at the top and scrolls only when needed, keeping the focused item centered
     */
    void applyAlignment(VerticalGridView grid) {
        if (grid == null) {
            return;
        }

        grid.setItemAlignmentOffset(0);
        grid.setItemAlignmentOffsetPercent(50f);
        grid.setWindowAlignmentOffset(0);
        grid.setWindowAlignmentOffsetPercent(50f);
        grid.setWindowAlignment(VerticalGridView.WINDOW_ALIGN_BOTH_EDGE);
    }

    /**
     * The grid has a fixed size: added sections (e.g. after an account switch) are laid out without a layout pass
     * of the grid itself, so the panel would keep its old height until something else relayouts it.
     */
    private void observeAdapter() {
        RecyclerView.Adapter<?> adapter = mGrid != null ? mGrid.getAdapter() : null;

        if (adapter == mObservedAdapter) {
            return;
        }

        if (mObservedAdapter != null) {
            mObservedAdapter.unregisterAdapterDataObserver(mPanelSizeObserver);
        }

        mObservedAdapter = adapter;

        if (adapter != null) {
            adapter.registerAdapterDataObserver(mPanelSizeObserver);
        }
    }

    /**
     * Sizes the floating panel to its items, so a short section list (e.g. sections hidden in settings)
     * gives a short, centered panel. Falls back to full height when the items don't fit.
     */
    private void fitPanelToContent() {
        View root = mRoot;
        VerticalGridView grid = mGrid;

        if (root == null || grid == null) {
            return;
        }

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
}
