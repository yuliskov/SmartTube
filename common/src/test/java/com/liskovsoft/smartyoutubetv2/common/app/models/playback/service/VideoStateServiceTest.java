package com.liskovsoft.smartyoutubetv2.common.app.models.playback.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoStateServiceTest {
    private VideoStateService service;
    private AppPrefs prefs;

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.getApplication());
        prefs = AppPrefs.instance(RuntimeEnvironment.getApplication());
        service = VideoStateService.instance(RuntimeEnvironment.getApplication());
    }

    @Test
    public void aRepeatedVideoMovesToTheEndButItsMixStaysInPlace() {
        Video video = video("one");
        Video mix = video("one");
        mix.badge = "Mix";
        mix.playlistId = "RDxxx";
        String data = Helpers.merge("&si;", new State(video, 10, 100), new State(mix, 20, 100),
                new State(video("two"), 30, 100), new State(video, 40, 100));

        prefs.setStateUpdaterData(Helpers.mergeData(data, true));
        service.onProfileChanged();

        List<State> states = service.getStates();
        assertEquals(3, states.size());
        assertTrue(states.get(0).video.isMix());
        assertEquals("two", states.get(1).video.videoId);
        assertFalse(service.getLastState().video.isMix());
        assertEquals(40, service.getLastState().positionMs);
        assertTrue(service.isHistoryBroken());

        prefs.setStateUpdaterData("legacy&sf;42&sf;100&sf;1.0");
        service.onProfileChanged();
        assertEquals(1, service.getStates().size());
        assertEquals("legacy", service.getLastState().video.videoId);
        assertFalse(service.isHistoryBroken());
    }

    @Test
    public void restoringMoreThanFitsKeepsTheSameEntriesAsSaving() {
        StringBuilder data = new StringBuilder();
        service.getStates().clear();
        for (int i = 0; i < 350; i++) {
            State state = new State(video("video" + i), i, 1000);
            if (data.length() > 0) {
                data.append("&si;");
            }
            data.append(state);
            service.getStates().add(state);
        }
        int size = service.getStates().size();
        prefs.setStateUpdaterData(data.toString());
        service.onProfileChanged();

        assertEquals(size, service.getStates().size());
        assertEquals(350 - size, service.getStates().get(0).positionMs);
        assertEquals(349, service.getLastState().positionMs);
    }

    private static Video video(String id) {
        Video video = new Video();
        video.videoId = id;
        return video;
    }
}
