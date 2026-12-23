package com.liskovsoft.smartyoutubetv2.common.misc;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class FilteredGroupTrackerTest {
    private final FilteredGroupTracker mTracker = new FilteredGroupTracker();
    private final List<Video> mVideos = new ArrayList<>();
    private final VideoGroup mGroup = VideoGroup.from(mVideos);

    @Test
    public void groupIsLoadedUntilItIsFilled() {
        assertTrue(loadPage(9));
        assertFalse("Still loading", mTracker.start(mGroup));
        assertFalse(loadPage(1));
        assertTrue(mTracker.start(mGroup));
    }

    @Test
    public void scrollingLoadsNewVideosEvenIfTheGroupIsAlreadyFilled() {
        loadPage(20);
        mTracker.start(mGroup);

        assertTrue(loadPage(9));
        assertFalse(loadPage(1));
    }

    @Test
    public void loadingStopsWhenNothingMatches() {
        assertTrue(loadPage(0));
        assertTrue(loadPage(0));
        assertFalse(loadPage(0));
    }

    @Test
    public void scrollingStopsWhenNothingMatches() {
        loadPage(20);
        mTracker.start(mGroup);

        assertTrue(loadPage(0));
        assertTrue(loadPage(0));
        assertFalse(loadPage(0));
    }

    @Test
    public void onlyOnePageIsLoadedPerScrollAfterNothingMatched() {
        loadPage(0);
        loadPage(0);
        loadPage(0);

        mTracker.start(mGroup);
        assertFalse(loadPage(0));

        mTracker.start(mGroup);
        assertTrue(loadPage(1));
    }

    @Test
    public void pageWithMatchesResetsTheEmptyOnes() {
        loadPage(0);
        loadPage(0);

        assertTrue(loadPage(1));
        assertTrue(loadPage(0));
        assertTrue(loadPage(0));
        assertFalse(loadPage(0));
    }

    @Test
    public void numberOfPagesIsLimited() {
        mTracker.start(mGroup);
        int pages = 1;

        while (loadPage(pages % 3 == 0 ? 1 : 0)) {
            pages++;
        }

        assertEquals(10, pages);
    }

    private boolean loadPage(int newVideos) {
        for (int i = 0; i < newVideos; i++) {
            mVideos.add(new Video());
        }

        return mTracker.shouldContinue(mGroup);
    }
}
