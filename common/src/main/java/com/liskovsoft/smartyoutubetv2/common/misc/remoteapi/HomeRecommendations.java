package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import android.content.Context;
import android.os.SystemClock;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.BlockedChannelData;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Bounded, main-thread cache of Home cards, in the same order as the TV. */
final class HomeRecommendations implements AppPrefs.ProfileChangeListener, BlockedChannelData.BlockedChannelListener {
    private static final int MAX_ITEMS = 50;
    private static final long TTL_MS = TimeUnit.MINUTES.toMillis(5);
    private final LinkedHashMap<String, Video> mVideos = new LinkedHashMap<>();
    private boolean mObserving;
    private long mLoadedAt;
    private long mRevision;

    void observe(Context context) {
        if (!mObserving) {
            AppPrefs.instance(context).addListener(this);
            BlockedChannelData.instance(context).addListener(this);
            mObserving = true;
        }
    }

    @Override
    public void onProfileChanged() {
        invalidate();
    }

    @Override
    public void onChanged() {
        invalidate();
    }

    private void invalidate() {
        mRevision++;
        mVideos.clear();
        mLoadedAt = 0;
    }

    long revision() {
        return mRevision;
    }

    void recordRow(VideoGroup row) {
        if (row.getPosition() == 0) {
            invalidate();
        }
        if (row.isEmpty() || mVideos.size() >= MAX_ITEMS) {
            return;
        }
        // Row zero can be empty or filtered. A later on-screen row must also
        // supersede a fetch that began while the cache was still empty.
        mRevision++;
        if (mVideos.isEmpty()) {
            mLoadedAt = SystemClock.elapsedRealtime();
        }
        append(row);
    }

    void recordContinuation(VideoGroup row) {
        // A page for an earlier shelf belongs before the next shelf, even if
        // all 50 slots were already filled. Ignore pages from an old Home load.
        List<Video> cards = new ArrayList<>(mVideos.values());
        int start = 0;
        while (start < cards.size() && cards.get(start).getGroup() != row) {
            start++;
        }
        if (start == cards.size()) {
            return;
        }
        mRevision++;
        for (int i = start; i < cards.size(); i++) {
            mVideos.remove(cards.get(i).videoId);
        }
        append(row);
        for (int i = start; i < cards.size() && mVideos.size() < MAX_ITEMS; i++) {
            Video card = cards.get(i);
            if (card.getGroup() != row) {
                add(card);
            }
        }
    }

    private void append(VideoGroup row) {
        for (Video video : row.getVideos()) {
            add(video);
            if (mVideos.size() == MAX_ITEMS) {
                break;
            }
        }
    }

    private void add(Video video) {
        if (video != null && video.isPlayableCard() && !mVideos.containsKey(video.videoId)) {
            mVideos.put(video.videoId, video);
        }
    }

    // A null result means the caller should fetch Home. An empty array is intentional.
    JSONArray cached(Context context) {
        if (GeneralData.instance(context).isChildModeEnabled()) {
            return new JSONArray();
        }
        if (mVideos.isEmpty() || SystemClock.elapsedRealtime() - mLoadedAt >= TTL_MS) {
            return null;
        }
        JSONArray result = new JSONArray();
        for (Video video : mVideos.values()) {
            try {
                result.put(RemoteApiBridge.cardToJson(video));
            } catch (JSONException e) {
                throw new IllegalStateException("Cannot encode Home card", e);
            }
        }
        return result;
    }

    JSONArray accept(Context context, long revision, List<MediaGroup> groups) {
        // Never publish an old account's response, or overwrite a newer Home refresh.
        if (revision == mRevision && groups != null && !GeneralData.instance(context).isChildModeEnabled()) {
            int position = 0;
            for (MediaGroup group : groups) {
                if (group == null || group.isEmpty() || BrowsePresenter.isHiddenHomeRow(context, group)) {
                    continue;
                }
                recordRow(VideoGroup.from(group, null, position++));
                if (mVideos.size() >= MAX_ITEMS) {
                    break;
                }
            }
        }
        JSONArray result = cached(context);
        return result != null ? result : new JSONArray();
    }
}
