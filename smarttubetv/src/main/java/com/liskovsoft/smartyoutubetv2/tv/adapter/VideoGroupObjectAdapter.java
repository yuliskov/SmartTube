package com.liskovsoft.smartyoutubetv2.tv.adapter;

import androidx.leanback.widget.ObjectAdapter;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.PresenterSelector;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public class VideoGroupObjectAdapter extends ObjectAdapter {
    /**
     * Hard cap on the data one adapter keeps alive. Without this, every continuation
     * appends another full page forever and the 384MB Dalvik heap fills up.
     */
    private static final int MAX_GROUPS_PER_ADAPTER = 4;
    private static final int MAX_VIDEOS_PER_GROUP = 200;
    private static final int MAX_ITEMS_PER_ADAPTER = 400;
    private static final List<WeakReference<VideoGroupObjectAdapter>> sAdapterRegistry = new ArrayList<>();
    private static boolean sNotifyingAdapters;
    private boolean mReleased;
    private final List<Video> mVideoItems = new ArrayList<>();
    // CopyOnWriteArrayList to fix Fatal Exception: java.lang.ArrayIndexOutOfBoundsException: length=10; index=-1
    private final List<VideoGroup> mVideoGroups = new CopyOnWriteArrayList<>(); // keep groups from being garbage collected
    // Number of videos of each group already present in mVideoItems. Using the total
    // item count instead caused whole groups to be re-added when a row merged groups.
    private final Map<VideoGroup, Integer> mGroupCounts = new HashMap<>();
    private static final int TYPE_ADD = 0;
    private static final int TYPE_REMOVE = 1;
    private static final int TYPE_SYNC = 2;

    public VideoGroupObjectAdapter(VideoGroup videoGroup, Presenter presenter) {
        super(presenter);

        initData(videoGroup);
    }

    public VideoGroupObjectAdapter(VideoGroup videoGroup, PresenterSelector presenter) {
        super(presenter);

        initData(videoGroup);
    }

    public VideoGroupObjectAdapter(Presenter presenter) {
        this(null, presenter);
    }

    public VideoGroupObjectAdapter(PresenterSelector presenter) {
        this(null, presenter);
    }

    private void initData(VideoGroup videoGroup) {
        pruneRegistry();
        sAdapterRegistry.add(new WeakReference<>(this));

        if (videoGroup != null) {
            add(videoGroup);
        }
    }

    private static void pruneRegistry() {
        int kept = 0;
        for (int i = 0; i < sAdapterRegistry.size(); i++) {
            WeakReference<VideoGroupObjectAdapter> reference = sAdapterRegistry.get(i);
            VideoGroupObjectAdapter adapter = reference.get();
            if (adapter != null && !adapter.mReleased) {
                if (kept != i) {
                    sAdapterRegistry.set(kept, reference);
                }
                kept++;
            }
        }
        sAdapterRegistry.subList(kept, sAdapterRegistry.size()).clear();
    }

    public static void releaseAll(Collection<VideoGroupObjectAdapter> adapters) {
        if (adapters.isEmpty()) {
            return;
        }
        for (VideoGroupObjectAdapter adapter : adapters) {
            adapter.releaseContents();
        }
        pruneRegistry();
    }

    public void release() {
        releaseContents();
        pruneRegistry();
    }

    private void releaseContents() {
        mReleased = true;
        mVideoItems.clear();
        mVideoGroups.clear();
        mGroupCounts.clear();
    }

    @Override
    public int size() {
        return mVideoItems.size();
    }

    @Override
    public Object get(int index) {
        if (index < 0 || index >= mVideoItems.size()) {
            return null;
        }

        return mVideoItems.get(index);
    }

    public List<Video> getAll() {
        return mVideoItems;
    }

    public List<VideoGroup> getAllGroups() {
        return mVideoGroups;
    }

    public void add(VideoGroup group) {
        if (group == null || group.getVideos() == null) {
            return;
        }

        if (group.getAction() == VideoGroup.ACTION_PREPEND) {
            prepend(group); // add at the begin of the existing group
        } else {
            append(group); // add at the end of the the existing group
        }

        notifyOtherAdapters(group, TYPE_ADD);
    }

    public void add(List<Video> videos) {
        if (videos == null || videos.isEmpty()) {
            return;
        }

        add(VideoGroup.from(videos));
    }

    private void prepend(VideoGroup group) {
        List<Video> videos = group.getVideos();
        if (videos == null || videos.isEmpty()) {
            return;
        }

        Integer known = mGroupCounts.get(group);
        if (known != null && videos.size() < known) {
            rebuildItems(true); // group was trimmed externally, resync once
            return;
        }
        if (known != null && videos.size() == known) {
            return; // nothing new since the last append
        }
        if (known == null) {
            mVideoGroups.add(0, group);
        }
        int from = known != null ? known : 0;
        List<Video> fresh = videos.subList(from, videos.size());
        mVideoItems.addAll(0, fresh);
        mGroupCounts.put(group, videos.size());
        notifyItemRangeInserted(0, fresh.size());
        trimToLimit(true);
    }

    private void append(VideoGroup group) {
        List<Video> videos = group.getVideos();
        if (videos == null || videos.isEmpty()) {
            return;
        }

        Integer known = mGroupCounts.get(group);
        if (known != null && videos.size() < known) {
            rebuildItems(false); // group was trimmed externally, resync once
            return;
        }
        if (known != null && videos.size() == known) {
            return; // nothing new since the last append
        }
        if (known == null) {
            mVideoGroups.add(group);
        }
        int from = known != null ? known : 0;
        int begin = mVideoItems.size();
        List<Video> fresh = videos.subList(from, videos.size());
        mVideoItems.addAll(fresh);
        mGroupCounts.put(group, videos.size());
        notifyItemRangeInserted(begin, fresh.size());
        trimToLimit(false);
    }

    /**
     * Keep a rolling window instead of rebuilding the whole list on every feed event.
     * Rebuilding hundreds of items is what made the player hitch for ~1 second when a
     * continuation or a suggestion row arrived mid-playback.
     */
    private void trimToLimit(boolean newestFirst) {
        while (mVideoGroups.size() > MAX_GROUPS_PER_ADAPTER) {
            int idx = newestFirst ? mVideoGroups.size() - 1 : 0;
            VideoGroup dropped = mVideoGroups.remove(idx);
            mGroupCounts.remove(dropped);
        }

        int excess = mVideoItems.size() - MAX_ITEMS_PER_ADAPTER;
        if (excess <= 0) {
            return;
        }

        if (newestFirst) {
            mVideoItems.subList(MAX_ITEMS_PER_ADAPTER, mVideoItems.size()).clear();
            notifyItemRangeRemoved(MAX_ITEMS_PER_ADAPTER, excess);
        } else {
            mVideoItems.subList(0, excess).clear();
            notifyItemRangeRemoved(0, excess);
        }
    }

    /**
     * Rare resync path: a group was trimmed from outside this adapter. Rebuild once,
     * using the same hard caps that keep the heap bounded.
     */
    private void rebuildItems(boolean newestFirst) {
        int oldSize = mVideoItems.size();

        while (mVideoGroups.size() > MAX_GROUPS_PER_ADAPTER) {
            int idx = newestFirst ? mVideoGroups.size() - 1 : 0;
            VideoGroup dropped = mVideoGroups.remove(idx);
            mGroupCounts.remove(dropped);
        }

        mVideoItems.clear();
        mGroupCounts.clear();
        for (VideoGroup group : mVideoGroups) {
            List<Video> videos = group.getVideos();
            if (videos == null || videos.isEmpty()) {
                continue;
            }
            int from = Math.max(0, videos.size() - MAX_VIDEOS_PER_GROUP);
            mVideoItems.addAll(videos.subList(from, videos.size()));
            mGroupCounts.put(group, videos.size());
        }

        if (oldSize > 0) {
            notifyItemRangeRemoved(0, oldSize);
        }
        if (!mVideoItems.isEmpty()) {
            notifyItemRangeInserted(0, mVideoItems.size());
        }
    }

    /**
     * Compare by reference. Because there may be multiple same videos.
     */
    public int indexOf(Video item) {
        // Compare by reference. Because there may be multiple same videos.
        int index = -1;

        for (Video video : mVideoItems) {
            index++;
            if (video == item) {
                return index;
            }
        }

        return -1;
    }

    /**
     * Regular compare. Use with caution!<br/>
     * UI may consists of multiple rows with same video or even multiple videos in the same row.
     */
    public int indexOfAlt(Video item) {
        int index = -1;

        for (Video video : mVideoItems) {
            index++;
            if (video.equals(item)) {
                return index;
            }
        }

        return -1;
    }

    /**
     * Clear takes some time. Do not call it immediately before the add or you'll get an exception!
     * IndexOutOfBoundsException: Invalid item position... GridLayoutManager.getViewForPosition
     */
    public void clear() {
        int itemCount = mVideoItems.size();
        mVideoItems.clear();
        mVideoGroups.clear();
        mGroupCounts.clear();
        if (itemCount != 0) {
            // NOTE: Crashes RecycleView IndexOutOfBoundsException when doing add immediately after clear
            notifyItemRangeRemoved(0, itemCount);
        }
    }

    public void remove(VideoGroup group) {
        for (Video video : group.getVideos()) {
            while (true) { // remove all occurrences of the same element (if present)
                int index = mVideoItems.indexOf(video);
                if (index != -1) {
                    mVideoItems.remove(video);
                    notifyItemRangeRemoved(index, 1);
                    removeFromGroup(video);
                } else {
                    break;
                }
            }
        }

        notifyOtherAdapters(group, TYPE_REMOVE);
    }

    public void removeAuthor(VideoGroup group) {
        String author = group.getVideos().get(0).getAuthor(); // assume same author
        List<Video> result = Helpers.filter(mVideoItems, video -> Helpers.equals(author, video.getAuthor()));
        if (result != null) {
            remove(VideoGroup.from(result));
        }
    }

    public void sync(VideoGroup group) {
        for (Video video : group.getVideos()) {
            // Search for multiple occurrences (e.g. History section)
            for (int i = 0; i < mVideoItems.size(); i++) {
                Video origin = mVideoItems.get(i);
                if (origin.equals(video)) {
                    origin.sync(video);
                    notifyItemRangeChanged(i, 1);
                }
            }
        }

        notifyOtherAdapters(group, TYPE_SYNC);
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    private void removeFromGroup(Video video) {
        if (video != null && video.getGroup() != null) {
            video.getGroup().remove(video);
        }
    }

    private void notifyOtherAdapters(VideoGroup group, int type) {
        if (sNotifyingAdapters) {
            return;
        }

        for (WeakReference<VideoGroupObjectAdapter> reference : sAdapterRegistry) {
            VideoGroupObjectAdapter adapter = reference.get();
            if (adapter == null || adapter == this || adapter.isEmpty()) {
                continue;
            }

            List<VideoGroup> groups = adapter.getAllGroups();

            if (groups.isEmpty()) {
                continue;
            }

            VideoGroup lastGroup = groups.get(groups.size() - 1);
            boolean adapterFound = lastGroup.getId() == group.getId();

            if (adapterFound) {
                sNotifyingAdapters = true;
                try {
                    switch (type) {
                        case TYPE_ADD:
                            adapter.add(group);
                            break;
                        case TYPE_REMOVE:
                            adapter.remove(group);
                            break;
                        case TYPE_SYNC:
                            adapter.sync(group);
                            break;
                    }
                } finally {
                    sNotifyingAdapters = false;
                }
                break;
            }
        }
    }
}
