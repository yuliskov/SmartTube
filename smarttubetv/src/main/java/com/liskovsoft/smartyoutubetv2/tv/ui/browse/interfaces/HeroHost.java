package com.liskovsoft.smartyoutubetv2.tv.ui.browse.interfaces;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

/**
 * Screen that can show the hero header (backdrop + info of the focused video) behind its content.
 */
public interface HeroHost {
    /**
     * Show the hero. The owner is the section fragment that feeds the videos.
     */
    void showHero(Object owner);

    /**
     * Hide the hero, but only if it still belongs to the given owner.
     */
    void hideHero(Object owner);

    void setHeroVideo(Video video);

    /**
     * Start of the hero text (e.g. right of the Channels avatar rail). Reset to the default by {@link #showHero(Object)}.
     */
    void setHeroContentStart(int startPx);
}
