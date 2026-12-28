package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.leanback.widget.VerticalGridPresenter;
import androidx.leanback.widget.VerticalGridView;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomListRowPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomVerticalGridPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.interfaces.HeroHost;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * Modern layout: shared setup of the video grids shown under the hero header
 * (Subscriptions, History and the videos of the Channels section)
 */
public final class HeroGridHelper {
    private HeroGridHelper() {
    }

    /**
     * Not null when the fragment is shown on the home screen with the modern layout
     */
    @Nullable
    static HeroHost getHeroHost(Fragment fragment) {
        Fragment parent = fragment.getParentFragment();
        return ModernUi.isEnabled() && parent instanceof HeroHost ? (HeroHost) parent : null;
    }

    /**
     * Home rows: cards always rounded, bigger radius than the leanback one.<br/>
     * Done by the row presenter: its dynamic shadow replaces the card's own outline.
     */
    public static void applyHeroRows(CustomListRowPresenter presenter, Context context) {
        presenter.enableChildRoundedCorners(true);
        presenter.setChildRoundedCornerRadius(context.getResources().getDimensionPixelSize(R.dimen.modern_card_corner_radius));
    }

    /**
     * Home rows: the rows fragment should be aligned below the hero
     */
    static boolean isHeroRowsAlignment(Fragment fragment, int windowAlignOffsetFromTop) {
        // Integer.MIN_VALUE: alignment not set yet. Not attached: resources unavailable, will be called again from onViewCreated.
        return windowAlignOffsetFromTop != Integer.MIN_VALUE && fragment.isAdded() && getHeroHost(fragment) != null;
    }

    /**
     * Home rows: rows above the focused one are hidden under the hero
     */
    static void clipHeroRows(@Nullable VerticalGridView grid, int rowsTop) {
        if (grid == null) {
            return;
        }

        int clipSlack = grid.getResources().getDimensionPixelSize(R.dimen.modern_hero_rows_clip_slack);
        // No bottom padding: clipping would cut the cards of the last visible row
        grid.setPadding(grid.getPaddingLeft(), rowsTop - clipSlack, grid.getPaddingRight(), 0);
        grid.setClipToPadding(true);
    }

    /**
     * Home cards (bigger than the grid ones), three per row, always rounded.<br/>
     * Rounding is done by the grid presenter: its dynamic shadow replaces the card's own outline.
     */
    public static void applyHeroGrid(VerticalGridPresenter presenter, Context context) {
        presenter.setNumberOfColumns(context.getResources().getInteger(R.integer.modern_hero_grid_columns));
        presenter.enableChildRoundedCorners(true);

        if (presenter instanceof CustomVerticalGridPresenter) {
            ((CustomVerticalGridPresenter) presenter).setChildRoundedCornerRadius(
                    context.getResources().getDimensionPixelSize(R.dimen.modern_card_corner_radius));
        }
    }

    /**
     * Same as the home rows: the grid starts one row lower, leaving room for the hero.<br/>
     * The focused row sits right below the hero, rows above it are hidden under the hero.
     */
    static void applyHeroAlignment(@Nullable VerticalGridView grid) {
        if (grid == null) {
            return;
        }

        applyRowAlignment(grid, grid.getResources().getDimensionPixelSize(R.dimen.modern_hero_rows_top));
    }

    /**
     * The focused row sits at the given distance from the grid's top, rows above it are hidden
     */
    public static void applyRowAlignment(VerticalGridView grid, int rowsTop) {
        // Grid rows have no title: keep visible only the focus zoom of the cards, not the bottom of the row above
        int clipSlack = grid.getResources().getDimensionPixelSize(R.dimen.modern_hero_grid_clip_slack);

        grid.setItemAlignmentOffset(0);
        grid.setItemAlignmentOffsetPercent(0f);
        grid.setWindowAlignmentOffset(rowsTop);
        grid.setWindowAlignmentOffsetPercent(VerticalGridView.WINDOW_ALIGN_OFFSET_PERCENT_DISABLED);
        grid.setWindowAlignment(VerticalGridView.WINDOW_ALIGN_NO_EDGE);
        int clipTop = rowsTop - clipSlack;
        grid.setPadding(grid.getPaddingLeft(), clipTop, grid.getPaddingRight(), 0);

        if (Build.VERSION.SDK_INT >= 18) {
            // Clip only the top (rows scrolled under the hero). Clipping to padding would also cut the zoomed cards at the sides.
            grid.setClipToPadding(false);
            grid.setClipChildren(false);
            grid.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                    v.setClipBounds(new Rect(0, clipTop, right - left, bottom - top)));
        } else {
            grid.setClipToPadding(true);
        }
    }
}
