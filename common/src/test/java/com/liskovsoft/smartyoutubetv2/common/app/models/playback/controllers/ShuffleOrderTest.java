package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ShuffleOrderTest {
    private static final String PLAYLIST = "PLtest";

    @Test
    public void roundPlaysEveryVideoOnceStartingWithCurrent() {
        List<Video> row = videos("a", "b", "c", "d", "e");
        ShuffleOrder order = new ShuffleOrder(new Random(1));

        order.start(PLAYLIST, "Row", row, row.get(2));

        List<Video> upcoming = order.upcoming();
        assertEquals("c", upcoming.get(0).videoId);
        assertEquals(5, upcoming.size());
        assertEquals(new HashSet<>(Arrays.asList("a", "b", "c", "d", "e")), ids(upcoming));

        // Walk the round: every video once, then the round is over
        Set<String> played = new HashSet<>();
        played.add("c");
        Video next;
        while ((next = order.next()) != null) {
            assertTrue("repeated " + next.videoId, played.add(next.videoId));
            order.moveTo(next);
        }
        assertEquals(5, played.size());
    }

    @Test
    public void jumpInsideTheRowSkipsTheVideosBefore() {
        List<Video> row = videos("a", "b", "c", "d");
        ShuffleOrder order = new ShuffleOrder(new Random(2));
        order.start(PLAYLIST, "Row", row, row.get(0));

        Video last = order.upcoming().get(3);
        order.moveTo(last);

        assertNull(order.next());
        assertEquals(1, order.upcoming().size());
    }

    @Test
    public void mixAddsOnlyNewVideosAfterTheCurrentOne() {
        List<Video> row = videos("a", "b", "c");
        ShuffleOrder order = new ShuffleOrder(new Random(3));
        order.start(PLAYLIST, "Row", row, row.get(0));
        order.moveTo(order.upcoming().get(1)); // one video played

        int added = order.mix(videos("b", "d", "e", "e"));

        assertEquals(2, added);
        List<Video> upcoming = order.upcoming();
        assertEquals(4, upcoming.size()); // current + c + d + e (the played one isn't upcoming)
        assertEquals(new HashSet<>(Arrays.asList("d", "e")), intersect(ids(upcoming), "d", "e"));
    }

    @Test
    public void restartKeepsTheVideosAndBelongsToThePlaylist() {
        List<Video> row = videos("a", "b", "c");
        ShuffleOrder order = new ShuffleOrder(new Random(4));
        order.start(PLAYLIST, "Row", row, row.get(0));
        order.moveTo(order.upcoming().get(2));

        order.restart(row.get(1));

        assertEquals("b", order.upcoming().get(0).videoId);
        assertEquals(3, order.upcoming().size());
        assertTrue(order.belongsTo(row.get(0)));

        order.clear();
        assertTrue(order.isEmpty());
        assertFalse(order.belongsTo(row.get(0)));
    }

    private static List<Video> videos(String... ids) {
        List<Video> result = new ArrayList<>();
        for (String id : ids) {
            Video video = new Video();
            video.videoId = id;
            video.playlistId = PLAYLIST;
            result.add(video);
        }
        return result;
    }

    private static Set<String> ids(List<Video> videos) {
        Set<String> result = new HashSet<>();
        for (Video video : videos) {
            result.add(video.videoId);
        }
        return result;
    }

    private static Set<String> intersect(Set<String> ids, String... wanted) {
        Set<String> result = new HashSet<>(Arrays.asList(wanted));
        result.retainAll(ids);
        return result;
    }
}
