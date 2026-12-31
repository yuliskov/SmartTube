package com.liskovsoft.smartyoutubetv2.common.misc;

import androidx.annotation.Nullable;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.HashMap;
import java.util.Map;

/**
 * What the app itself knows about the playlists of a video.<br/>
 * YouTube reports the old state for a while after an edit (especially for Watch later).
 */
public final class PlaylistState {
    private static final long EDIT_VALID_MS = 10 * 60 * 1_000;
    private static final Map<String, Edit> sEdits = new HashMap<>();

    private static final class Edit {
        final boolean isAdded;
        final long timeMs = System.currentTimeMillis();

        Edit(boolean isAdded) {
            this.isAdded = isAdded;
        }
    }

    private PlaylistState() {
    }

    public static synchronized void onEdit(@Nullable Video video, @Nullable String playlistId, boolean isAdded) {
        if (video != null && video.videoId != null && playlistId != null) {
            sEdits.put(key(video, playlistId), new Edit(isAdded));
        }
    }

    public static synchronized void onEditFailed(@Nullable Video video, @Nullable String playlistId) {
        if (video != null) {
            sEdits.remove(key(video, playlistId));
        }
    }

    public static synchronized void clear() {
        sEdits.clear();
    }

    /**
     * No need to ask the server
     */
    public static boolean isKnown(@Nullable Video video, @Nullable String playlistId) {
        return getLocal(video, playlistId) != null;
    }

    /**
     * @param isSelected the state reported by the server
     */
    public static boolean contains(@Nullable Video video, @Nullable String playlistId, boolean isSelected) {
        Boolean local = getLocal(video, playlistId);
        return local != null ? local : isSelected;
    }

    private static synchronized @Nullable Boolean getLocal(@Nullable Video video, @Nullable String playlistId) {
        if (video == null || video.videoId == null || playlistId == null) {
            return null;
        }

        String key = key(video, playlistId);
        Edit edit = sEdits.get(key);

        if (edit != null) {
            if (System.currentTimeMillis() - edit.timeMs < EDIT_VALID_MS) {
                return edit.isAdded;
            }
            sEdits.remove(key);
        }

        // The video is opened from this playlist
        return Helpers.equals(video.playlistId, playlistId) ? true : null;
    }

    private static String key(Video video, String playlistId) {
        return playlistId + "/" + video.videoId;
    }
}
