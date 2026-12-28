package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;

import androidx.annotation.Nullable;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs.ProfileChangeListener;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import java.util.HashMap;
import java.util.Map;

/**
 * Playlists and channels whose videos aren't added to the watch history
 */
public class HistoryExclusionData implements ProfileChangeListener {
    private static final String HISTORY_EXCLUSION_DATA = "history_exclusion_data";
    private static final String PLAYLIST_BROWSE_PREFIX = "VL";
    @SuppressLint("StaticFieldLeak")
    private static HistoryExclusionData sInstance;
    private final AppPrefs mPrefs;
    // id -> title
    private final Map<String, String> mPlaylists = new HashMap<>();
    private final Map<String, String> mChannels = new HashMap<>();
    private final Runnable mPersistStateInt = this::persistStateInt;

    private HistoryExclusionData(Context context) {
        mPrefs = AppPrefs.instance(context);
        mPrefs.addListener(this);
        restoreState();
    }

    public static HistoryExclusionData instance(Context context) {
        if (sInstance == null) {
            sInstance = new HistoryExclusionData(context.getApplicationContext());
        }

        return sInstance;
    }

    /**
     * Playlist id of a playlist card, or null
     */
    public static @Nullable String getPlaylistId(Video item) {
        if (item == null || item.videoId != null || item.isMix()) {
            return null;
        }

        if (item.playlistId != null) {
            return item.playlistId;
        }

        // Playlists from the Playlists section look like channels with the "VL" + playlist id
        if (item.isPlaylistAsChannel() && Helpers.startsWith(item.channelId, PLAYLIST_BROWSE_PREFIX)) {
            return item.channelId.substring(PLAYLIST_BROWSE_PREFIX.length());
        }

        return null;
    }

    /**
     * Channel id of a channel card, or null
     */
    public static @Nullable String getChannelId(Video item) {
        if (item == null || !item.isChannel() || item.isPlaylistAsChannel() || item.isMix()) {
            return null;
        }

        return item.channelId;
    }

    /**
     * Is this a playlist or channel card that can be kept out of history?
     */
    public static boolean canExclude(Video item) {
        return getPlaylistId(item) != null || getChannelId(item) != null;
    }

    /**
     * Is this playlist or channel card kept out of history?
     */
    public boolean contains(Video item) {
        String playlistId = getPlaylistId(item);

        if (playlistId != null) {
            return mPlaylists.containsKey(playlistId);
        }

        String channelId = getChannelId(item);

        return channelId != null && mChannels.containsKey(channelId);
    }

    /**
     * Keep the playlist or channel card out of history, or record it again
     */
    public void setExcluded(Video item, boolean excluded) {
        String playlistId = getPlaylistId(item);
        String channelId = playlistId == null ? getChannelId(item) : null;

        if (playlistId != null) {
            setPlaylistExcluded(playlistId, item.getTitle(), excluded);
        } else {
            setChannelExcluded(channelId, item.getTitle(), excluded);
        }
    }

    /**
     * Should this video (played now or saved in the local history) stay out of history?
     */
    public boolean isExcluded(Video video) {
        if (video == null || isEmpty()) {
            return false;
        }

        String playlistId = video.getPlaylistId();

        return (playlistId != null && mPlaylists.containsKey(playlistId))
                || (video.channelId != null && mChannels.containsKey(video.channelId));
    }

    /**
     * Playlist ids with titles
     */
    public Map<String, String> getPlaylists() {
        return new HashMap<>(mPlaylists);
    }

    /**
     * Channel ids with titles
     */
    public Map<String, String> getChannels() {
        return new HashMap<>(mChannels);
    }

    public void setPlaylistExcluded(String playlistId, String title, boolean excluded) {
        setExcluded(mPlaylists, playlistId, title, excluded);
    }

    public void setChannelExcluded(String channelId, String title, boolean excluded) {
        setExcluded(mChannels, channelId, title, excluded);
    }

    private void setExcluded(Map<String, String> target, String id, String title, boolean excluded) {
        if (id == null) {
            return;
        }

        if (excluded) {
            // Titles are stored next to the ids, so drop the save format delimiters
            target.put(id, title != null ? title.replaceAll("%(AR|OB|PR)%", " ") : id);
        } else {
            target.remove(id);
        }

        persistState();
    }

    public boolean isEmpty() {
        return mPlaylists.isEmpty() && mChannels.isEmpty();
    }

    private synchronized void restoreState() {
        String data = mPrefs.getProfileData(HISTORY_EXCLUSION_DATA);

        String[] split = Helpers.splitData(data);

        mPlaylists.clear();
        mPlaylists.putAll(Helpers.parseMap(split, 0, Helpers::parseStr, Helpers::parseStr));
        mChannels.clear();
        mChannels.putAll(Helpers.parseMap(split, 1, Helpers::parseStr, Helpers::parseStr));
    }

    public void persistNow() {
        Utils.post(mPersistStateInt);
    }

    private void persistState() {
        Utils.postDelayed(mPersistStateInt, 10_000);
    }

    private void persistStateInt() {
        mPrefs.setProfileData(HISTORY_EXCLUSION_DATA, Helpers.mergeData(Helpers.mergeMap(mPlaylists), Helpers.mergeMap(mChannels)));
    }

    @Override
    public void onProfileChanged() {
        restoreState();
    }
}
