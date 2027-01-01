package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;

import java.util.LinkedHashMap;
import java.util.List;

/** One player-thread view of the TV's related cards and the separate Next button target. */
final class UpNext {
    private final LinkedHashMap<String, Video> mItems = new LinkedHashMap<>();
    final Video next;

    static UpNext read(PlaybackPresenter presenter) {
        PlaybackView player = presenter != null ? presenter.getPlayer() : null;
        Video current = player != null && player.isEngineInitialized() && !player.isEmbed()
                ? presenter.getVideo() : null;
        SuggestionsController controller = current != null ? presenter.getController(SuggestionsController.class) : null;
        if (controller == null) {
            return new UpNext(null, null, null);
        }

        return new UpNext(current.videoId, controller.getNextPreview(), controller.getRelatedVideos());
    }

    private UpNext(String currentId, Video target, List<Video> related) {
        if (related != null) {
            for (Video video : related) {
                if (video != null && video.isPlayableCard() && !video.videoId.equals(currentId) && !mItems.containsKey(video.videoId)) {
                    mItems.put(video.videoId, video);
                }
            }
        }

        // Queue, mix or section playback can legitimately lead somewhere else. Never
        // insert that target into the TV's rows or shift the client's card indexes.
        next = target;
    }

    Iterable<Video> items() {
        return mItems.values();
    }

    int size() {
        return mItems.size();
    }

    Video get(String id) {
        return mItems.get(id);
    }

    Video get(int index) {
        if (index < 0 || index >= mItems.size()) {
            return null;
        }
        for (Video item : mItems.values()) {
            if (index-- == 0) {
                return item;
            }
        }
        return null;
    }
}
