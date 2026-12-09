package com.liskovsoft.smartyoutubetv2.common.gentv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class GentvHomeContentSnapshotTest {
    private static final String ACTION_SECRET = "test-secret";

    @Test
    public void buildReturnsBoundedNewestFirstPersonalSnapshot() throws Exception {
        List<State> states = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            Video video = new Video();
            video.videoId = "video_id_" + index;
            video.title = "Video " + index;
            video.secondTitle = "Channel " + index;
            video.cardImageUrl = "https://example.invalid/" + index + ".jpg";
            states.add(new State(video, 1_000L * (index + 1), 10_000L));
        }

        JSONObject snapshot = new JSONObject(GentvHomeContentSnapshot.build(
                states, "org.smarttube.beta", "Continue watching", "Nothing yet", "Nothing here", ACTION_SECRET));
        JSONArray items = snapshot.getJSONArray("items");

        assertEquals(1, snapshot.getInt("protocolMajor"));
        assertEquals("media_row", snapshot.getString("template"));
        assertEquals("personal", snapshot.getString("privacy"));
        assertEquals(6, items.length());
        assertEquals("video_id_7", items.getJSONObject(0).getString("id"));
        assertEquals("video_id_7", GentvHomeContentSnapshot.videoIdFromAction(
                items.getJSONObject(0).getString("actionId"), ACTION_SECRET));
        assertEquals(
                "org.smarttube.beta/com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity",
                items.getJSONObject(0).getString("activity"));
        assertEquals(
                "content://org.smarttube.beta.gentv.images/cover/video_id_7",
                items.getJSONObject(0).getString("image"));
    }

    @Test
    public void buildUsesNineItemMediaGridWhenHostSupportsIt() throws Exception {
        List<State> states = new ArrayList<>();
        for (int index = 0; index < 11; index++) {
            Video video = new Video();
            video.videoId = "grid_video_" + index;
            video.title = "Grid video " + index;
            video.cardImageUrl = "https://example.invalid/grid/" + index + ".jpg";
            states.add(new State(video, 1_000L, 10_000L));
        }

        JSONObject snapshot = new JSONObject(GentvHomeContentSnapshot.build(
                states, "org.smarttube.stable", "Recently watched", "Nothing yet", "Nothing here",
                ACTION_SECRET, true, "More videos", "Earlier watched"));
        JSONArray items = snapshot.getJSONArray("items");

        assertEquals("media_grid", snapshot.getString("template"));
        assertEquals(9, items.length());
        assertFalse(items.getJSONObject(2).has("group"));
        assertEquals("More videos", items.getJSONObject(3).getString("group"));
        assertEquals("Earlier watched", items.getJSONObject(6).getString("group"));
    }

    @Test
    public void buildKeepsCompletedRecentVideosAndCleansForbiddenText() throws Exception {
        Video completed = new Video();
        completed.videoId = "completed_1";
        completed.title = "Completed";

        Video playable = new Video();
        playable.videoId = "playable_1";
        playable.title = "Playable\n\u202e title";

        List<State> states = new ArrayList<>();
        states.add(new State(playable, 2_500, 10_000));
        states.add(new State(completed, 9_900, 10_000));

        JSONObject snapshot = new JSONObject(GentvHomeContentSnapshot.build(
                states, "app.smarttube", "Continue watching", "Nothing yet", "Nothing here", ACTION_SECRET));
        JSONArray items = snapshot.getJSONArray("items");

        assertEquals(2, items.length());
        assertEquals("Completed", items.getJSONObject(0).getString("title"));
        assertEquals(0.99d, items.getJSONObject(0).getDouble("progress"), 0.0001d);
        assertEquals("Playable title", items.getJSONObject(1).getString("title"));
        assertEquals(0.25d, items.getJSONObject(1).getDouble("progress"), 0.0001d);
    }

    @Test
    public void emptySnapshotHasNoActionItems() throws Exception {
        JSONObject snapshot = new JSONObject(GentvHomeContentSnapshot.build(
                Collections.emptyList(), "app.smarttube", "Continue watching", "Nothing yet", "Nothing here", ACTION_SECRET));

        JSONArray items = snapshot.getJSONArray("items");
        assertEquals(1, items.length());
        assertEquals("empty", items.getJSONObject(0).getString("id"));
        assertEquals("Nothing yet", items.getJSONObject(0).getString("title"));
        assertEquals("Nothing here", items.getJSONObject(0).getString("subtitle"));
        assertFalse(items.getJSONObject(0).has("activity"));
        assertFalse(items.getJSONObject(0).has("actionId"));
    }

    @Test
    public void buildSkipsVideoIdsThatCannotBecomeSafeActions() throws Exception {
        Video invalid = new Video();
        invalid.videoId = "bad/id";
        invalid.title = "Must not be shown";

        JSONObject snapshot = new JSONObject(GentvHomeContentSnapshot.build(
                Collections.singletonList(new State(invalid, 1, 10)),
                "app.smarttube", "Continue watching", "Nothing yet", "Nothing here", ACTION_SECRET));

        JSONArray items = snapshot.getJSONArray("items");
        assertEquals(1, items.length());
        assertEquals("empty", items.getJSONObject(0).getString("id"));
    }

    @Test
    public void actionParserOnlyAcceptsBoundedVideoIds() {
        String snapshotJson;
        try {
            Video video = new Video();
            video.videoId = "Abc_123-xyz";
            video.title = "Video";
            snapshotJson = GentvHomeContentSnapshot.build(
                    Collections.singletonList(new State(video, 1, 10)),
                    "app.smarttube", "Continue", "Nothing yet", "Empty", ACTION_SECRET);
            String actionId = new JSONObject(snapshotJson).getJSONArray("items")
                    .getJSONObject(0).getString("actionId");
            assertEquals("Abc_123-xyz", GentvHomeContentSnapshot.videoIdFromAction(actionId, ACTION_SECRET));
            assertNull(GentvHomeContentSnapshot.videoIdFromAction(actionId, "wrong-secret"));
            assertNull(GentvHomeContentSnapshot.videoIdFromAction("v:bad/id:0000000000000000", ACTION_SECRET));
            assertNull(GentvHomeContentSnapshot.videoIdFromAction("other:Abc_123-xyz", ACTION_SECRET));
            assertTrue(actionId.length() <= 80);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }
}
