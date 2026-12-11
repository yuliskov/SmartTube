package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Shuffled play order of one playlist.<br/>
 * Every video plays once per round, in the order shown to the user. Videos are matched by videoId.
 */
final class ShuffleOrder {
    private final Random mRandom;
    private final List<Video> mOrder = new ArrayList<>();
    private String mPlaylistId;
    private String mTitle;
    private int mPosition = -1;

    ShuffleOrder() {
        this(new Random());
    }

    ShuffleOrder(Random random) {
        mRandom = random;
    }

    /**
     * New round: the current video first, the other playable ones after it in random order.
     */
    void start(String playlistId, String title, List<Video> videos, Video current) {
        List<Video> pool = new ArrayList<>();
        addPlayable(pool, videos, Collections.singletonList(current));

        mOrder.clear();
        mOrder.add(current);
        Collections.shuffle(pool, mRandom);
        mOrder.addAll(pool);
        mPosition = 0;
        mPlaylistId = playlistId;
        mTitle = title;
    }

    /**
     * Same videos, new order (the previous round is over).
     */
    void restart(Video current) {
        start(mPlaylistId, mTitle, new ArrayList<>(mOrder), current);
    }

    void clear() {
        mOrder.clear();
        mPosition = -1;
        mPlaylistId = null;
        mTitle = null;
    }

    boolean isEmpty() {
        return mOrder.isEmpty();
    }

    boolean belongsTo(Video video) {
        return video != null && mPlaylistId != null && mPlaylistId.equals(video.playlistId);
    }

    boolean contains(Video video) {
        return video != null && indexOf(video.videoId) != -1;
    }

    /**
     * Follow the playback (next video, or a jump to another item of the row).
     */
    void moveTo(Video video) {
        int index = video != null ? indexOf(video.videoId) : -1;
        if (index != -1) {
            mPosition = index;
        }
    }

    /**
     * Null when the round is over.
     */
    Video next() {
        int nextIndex = mPosition + 1;
        return nextIndex < mOrder.size() ? mOrder.get(nextIndex) : null;
    }

    /**
     * The current video followed by the ones still to play.
     */
    List<Video> upcoming() {
        if (mPosition < 0) {
            return new ArrayList<>(mOrder);
        }

        return new ArrayList<>(mOrder.subList(mPosition, mOrder.size()));
    }

    String getTitle() {
        return mTitle;
    }

    /**
     * Add more of the playlist at random positions among the videos still to play.
     *
     * @return number of added videos
     */
    int mix(List<Video> videos) {
        List<Video> fresh = new ArrayList<>();
        addPlayable(fresh, videos, mOrder);

        for (Video video : fresh) {
            int from = mPosition + 1;
            int index = from + mRandom.nextInt(mOrder.size() - from + 1);
            mOrder.add(index, video);
        }

        return fresh.size();
    }

    /**
     * Playable, not duplicated videos that aren't in {@code exclude}.
     */
    private static void addPlayable(List<Video> target, List<Video> videos, List<Video> exclude) {
        if (videos == null) {
            return;
        }

        for (Video video : videos) {
            if (video == null || video.videoId == null || video.isUpcoming ||
                    indexOf(target, video.videoId) != -1 || indexOf(exclude, video.videoId) != -1) {
                continue;
            }

            target.add(video);
        }
    }

    private int indexOf(String videoId) {
        return indexOf(mOrder, videoId);
    }

    private static int indexOf(List<Video> videos, String videoId) {
        if (videos == null) {
            return -1;
        }

        for (int i = 0; i < videos.size(); i++) {
            if (Helpers.equals(videos.get(i).videoId, videoId)) {
                return i;
            }
        }

        return -1;
    }
}
