package com.liskovsoft.smartyoutubetv2.common.misc;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Decides how many pages are loaded to fill the groups when most of the videos are filtered out
 */
public class FilteredGroupTracker {
    private static final int MIN_NEW_VIDEOS = 10; // most tiny ui has 8 cards in a row
    // A strict filter may never fill the group
    private static final int MAX_PAGES = 10;
    private static final int MAX_EMPTY_PAGES = 3;
    private final Map<VideoGroup, Progress> mGroups = new HashMap<>();
    private final Set<VideoGroup> mExhaustedGroups = new HashSet<>();

    private static class Progress {
        private final int mInitialSize;
        private int mLastSize;
        private int mPages;
        private int mEmptyPages;

        private Progress(int initialSize) {
            mInitialSize = initialSize;
            mLastSize = initialSize;
        }
    }

    /**
     * Call before loading the next page of the group that is already shown
     * @return false if the group is already loading
     */
    public boolean start(VideoGroup group) {
        if (mGroups.containsKey(group)) {
            return false;
        }

        Progress progress = new Progress(getSize(group));

        // Load only one page per scroll. Every selection in a short row counts as a scroll.
        if (mExhaustedGroups.contains(group)) {
            progress.mEmptyPages = MAX_EMPTY_PAGES - 1;
        }

        mGroups.put(group, progress);
        return true;
    }

    /**
     * Call after each loaded page
     */
    public boolean shouldContinue(VideoGroup group) {
        Progress progress = mGroups.get(group);

        if (progress == null) { // the first page
            progress = new Progress(0);
            mGroups.put(group, progress);
        }

        int size = getSize(group);
        progress.mPages++;
        progress.mEmptyPages = size > progress.mLastSize ? 0 : progress.mEmptyPages + 1;
        progress.mLastSize = size;

        boolean shouldContinue = size - progress.mInitialSize < MIN_NEW_VIDEOS &&
                progress.mPages < MAX_PAGES && progress.mEmptyPages < MAX_EMPTY_PAGES;

        if (progress.mEmptyPages >= MAX_EMPTY_PAGES) {
            mExhaustedGroups.add(group);
        }

        if (!shouldContinue) {
            stop(group);
        }

        return shouldContinue;
    }

    public void stop(VideoGroup group) {
        mGroups.remove(group);
    }

    public void clear() {
        mGroups.clear();
        mExhaustedGroups.clear();
    }

    private static int getSize(VideoGroup group) {
        return Math.max(group.getSize(), 0); // -1 if nothing is added yet
    }
}
