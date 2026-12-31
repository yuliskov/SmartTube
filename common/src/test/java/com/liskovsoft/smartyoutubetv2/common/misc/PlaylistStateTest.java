package com.liskovsoft.smartyoutubetv2.common.misc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlaylistStateTest {
    private static final String WATCH_LATER = "WL";

    @Before
    @After
    public void reset() {
        PlaylistState.clear();
    }

    @Test
    public void ownEditWinsOverTheOutdatedServerState() {
        Video video = video("video1", null);

        PlaylistState.onEdit(video, WATCH_LATER, true);
        assertTrue(PlaylistState.contains(video, WATCH_LATER, false));

        PlaylistState.onEdit(video, WATCH_LATER, false);
        assertFalse(PlaylistState.contains(video, WATCH_LATER, true));
    }

    @Test
    public void videoOpenedFromThePlaylistIsInThePlaylist() {
        Video video = video("video1", WATCH_LATER);

        assertTrue(PlaylistState.isKnown(video, WATCH_LATER));
        assertTrue(PlaylistState.contains(video, WATCH_LATER, false));

        PlaylistState.onEdit(video, WATCH_LATER, false);
        assertFalse(PlaylistState.contains(video, WATCH_LATER, false));
    }

    @Test
    public void otherVideosAndPlaylistsUseTheServerState() {
        PlaylistState.onEdit(video("video1", null), WATCH_LATER, true);

        assertFalse(PlaylistState.isKnown(video("video2", null), WATCH_LATER));
        assertFalse(PlaylistState.isKnown(video("video1", null), "PL1"));
        assertTrue(PlaylistState.contains(video("video2", null), WATCH_LATER, true));
        assertFalse(PlaylistState.contains(video("video2", null), WATCH_LATER, false));
    }

    @Test
    public void failedEditIsForgotten() {
        Video video = video("video1", null);

        PlaylistState.onEdit(video, WATCH_LATER, true);
        PlaylistState.onEditFailed(video, WATCH_LATER);

        assertFalse(PlaylistState.isKnown(video, WATCH_LATER));
    }

    private static Video video(String videoId, String playlistId) {
        Video video = new Video();
        video.videoId = videoId;
        video.playlistId = playlistId;
        return video;
    }
}
