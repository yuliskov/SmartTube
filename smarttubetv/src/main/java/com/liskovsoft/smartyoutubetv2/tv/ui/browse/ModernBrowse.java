package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.view.View;

import androidx.leanback.app.BrowseSupportFragment;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.interfaces.HeroHost;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.GlassSourceLayout;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.headers.ExtendedHeadersSupportFragment;

/**
 * Modern layout parts of the browse screen: floating glass navigation (or static), hero header.<br/>
 * Every call does nothing with the classic layout.
 */
final class ModernBrowse implements HeroHost {
    private final BrowseSupportFragment mFragment;
    private final NavActionRows mActionRows;
    private HeroController mHero;
    private StaticNavigation mStaticNavigation;

    ModernBrowse(BrowseSupportFragment fragment, NavActionRows actionRows) {
        mFragment = fragment;
        mActionRows = actionRows;
    }

    /**
     * From the fragment's onCreate
     */
    void onCreate() {
        if (!ModernUi.isEnabled()) {
            return;
        }

        // Floating side navigation: slides over the content instead of pushing it aside
        mFragment.enableHeadersOverlay(true, mFragment.getResources().getDimensionPixelSize(R.dimen.modern_nav_panel_margin));
        // Static navigation moves the content aside instead of dimming it
        mFragment.setHeadersOverlayDimEnabled(!ModernUi.isStaticNavigation());
        mFragment.setActionRowFilter(mActionRows::isActionRow);
        mFragment.setBrowseTransitionListener(new BrowseSupportFragment.BrowseTransitionListener() {
            @Override
            public void onHeadersTransitionStart(boolean withHeaders) {
                moveContentAside(withHeaders, true);

                if (withHeaders) {
                    // Frosted glass panel: blur what's on the screen before the panel covers it
                    ((ExtendedHeadersSupportFragment) mFragment.getHeadersSupportFragment()).captureGlassBackdrop();

                    // Panel was left on an action row (e.g. Search): open it on the current section
                    int position = mFragment.getSelectedPosition();
                    if (position >= 0 && mFragment.getHeadersSupportFragment().getSelectedPosition() != position) {
                        mFragment.getHeadersSupportFragment().setSelectedPosition(position, false);
                    }
                } else {
                    mActionRows.closeMenu(); // account menu goes away with the panel
                }
            }

            @Override
            public void onHeadersTransitionStop(boolean withHeaders) {
                moveContentAside(withHeaders, false);
            }
        });
    }

    /**
     * From the fragment's onCreateView
     */
    void onCreateView(View root) {
        if (!ModernUi.isEnabled()) {
            return;
        }

        // Hero + sections: the content blurred live behind the glass navigation panel
        GlassSourceLayout glassSource = GlassSourceLayout.wrap(root.findViewById(R.id.scale_frame));
        mHero = HeroController.attach(glassSource);
        ((ExtendedHeadersSupportFragment) mFragment.getHeadersSupportFragment()).setGlassSource(glassSource);
    }

    /**
     * From the fragment's onDestroyView
     */
    void onDestroyView() {
        if (mHero != null) {
            mHero.release();
            mHero = null;
        }

        if (mStaticNavigation != null) {
            mStaticNavigation.release();
            mStaticNavigation = null;
        }
    }

    /**
     * Static navigation: the content moves right while the panel is shown
     */
    private void moveContentAside(boolean panelShown, boolean animate) {
        View view = mFragment.getView();
        View panel = mFragment.getHeadersSupportFragment().getView();

        if (!ModernUi.isStaticNavigation() || view == null || panel == null) {
            return;
        }

        if (mStaticNavigation == null) {
            mStaticNavigation = new StaticNavigation(panel, view.findViewById(R.id.scale_frame),
                    mHero != null ? mHero.getInfoView() : null);
        }

        mStaticNavigation.setPanelShown(panelShown, animate);
    }

    @Override
    public void showHero(Object owner) {
        if (mHero != null) {
            mHero.show(owner);
        }
    }

    @Override
    public void hideHero(Object owner) {
        if (mHero != null) {
            mHero.hide(owner);
        }
    }

    @Override
    public void setHeroVideo(Video video) {
        if (mHero != null) {
            mHero.setVideo(video);
        }
    }

    @Override
    public void setHeroContentStart(int startPx) {
        if (mHero != null) {
            mHero.setContentStart(startPx);
        }
    }
}
