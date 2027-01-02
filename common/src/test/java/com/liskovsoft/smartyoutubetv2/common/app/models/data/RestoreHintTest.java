package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class RestoreHintTest {
    private final List<Video> mVideos = new ArrayList<>();
    private VideoGroup mGroup; // the video has only a weak reference to it

    @Test
    public void remembersThePositionAndTheNextVideos() {
        RestoreHint hint = RestoreHint.from(select(1, "a", "b", "c", "d"));

        assertEquals(1, hint.getPosition());
        assertEquals(Arrays.asList("c", "d"), hint.getNextVideoIds());
    }

    @Test
    public void skipsStreams() {
        Video item = select(0, "a", "live", "upcoming", "b");
        mVideos.get(1).isLive = true;
        mVideos.get(2).isUpcoming = true;

        assertEquals(Arrays.asList("b"), RestoreHint.from(item).getNextVideoIds());
    }

    @Test
    public void survivesSaving() {
        RestoreHint hint = RestoreHint.fromString(RestoreHint.from(select(1, "a", "b", "-c_", "d")).toString());

        assertEquals(1, hint.getPosition());
        assertEquals(Arrays.asList("-c_", "d"), hint.getNextVideoIds());
    }

    @Test
    public void emptyWithoutAGroup() {
        assertNull(RestoreHint.from(new Video()));
        assertNull(RestoreHint.fromString(null));
        assertNull(RestoreHint.fromString("null"));
    }

    private Video select(int index, String... videoIds) {
        for (String videoId : videoIds) {
            Video video = new Video();
            video.videoId = videoId;
            mVideos.add(video);
        }
        mGroup = VideoGroup.from(mVideos);
        return mVideos.get(index);
    }
}
