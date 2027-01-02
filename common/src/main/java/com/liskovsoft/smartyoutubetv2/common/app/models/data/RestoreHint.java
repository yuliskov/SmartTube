package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import androidx.annotation.NonNull;

import com.liskovsoft.sharedutils.helpers.Helpers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Where the last selected video was inside its section.<br/>
 * Used to restore the position when the video itself no longer exists (removed, made private, hidden as watched etc).
 */
public class RestoreHint {
    private static final int MAX_NEXT_VIDEOS = 20;
    private static final String DELIM = " "; // can't be a part of the video id
    private final int mPosition;
    private final List<String> mNextVideoIds;

    private RestoreHint(int position, List<String> nextVideoIds) {
        mPosition = position;
        mNextVideoIds = Collections.unmodifiableList(nextVideoIds);
    }

    public static RestoreHint from(Video item) {
        VideoGroup group = item != null ? item.getGroup() : null;
        int position = group != null ? group.indexOf(item) : -1;

        if (position == -1) {
            return null;
        }

        List<String> nextVideoIds = new ArrayList<>();

        for (int i = position + 1; i < group.getSize() && nextVideoIds.size() < MAX_NEXT_VIDEOS; i++) {
            Video video = group.get(i);

            // Streams are always on top. They don't tell anything about the position.
            if (video.videoId != null && !video.isLive && !video.isUpcoming) {
                nextVideoIds.add(video.videoId);
            }
        }

        return new RestoreHint(position, nextVideoIds);
    }

    public static RestoreHint fromString(String spec) {
        if (spec == null) {
            return null;
        }

        String[] split = spec.split(DELIM);
        int position = Helpers.parseInt(split[0], -1);

        if (position == -1) {
            return null;
        }

        List<String> nextVideoIds = new ArrayList<>();

        for (int i = 1; i < split.length; i++) {
            nextVideoIds.add(split[i]);
        }

        return new RestoreHint(position, nextVideoIds);
    }

    public int getPosition() {
        return mPosition;
    }

    /**
     * Closest first
     */
    public List<String> getNextVideoIds() {
        return mNextVideoIds;
    }

    @NonNull
    @Override
    public String toString() {
        StringBuilder result = new StringBuilder().append(mPosition);

        for (String videoId : mNextVideoIds) {
            result.append(DELIM).append(videoId);
        }

        return result.toString();
    }
}
