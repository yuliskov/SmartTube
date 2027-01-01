package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.junit.Before;
import org.junit.Test;
import java.util.Collections;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoGroupTest {
    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.getApplication());
    }

    @Test
    public void aPageDoesNotScanTheWholeRowForEachVideo() {
        CountingList row = new CountingList();
        for (int i = 0; i < 100; i++) {
            row.add(video("old" + i));
        }
        VideoGroup group = VideoGroup.from(row);
        Video[] next = new Video[20];
        for (int i = 0; i < next.length; i++) {
            next[i] = video("new" + i);
        }

        row.reads = 0;
        VideoGroup.from(group, page(next));

        assertEquals(120, group.getSize());
        assertTrue("Row reads: " + row.reads, row.reads <= 2 * group.getSize());
    }

    @Test
    public void duplicatesAndFilteredItemsKeepTheFirstVisibleItemAndItsPosition() {
        Video hidden = video("a");
        hidden.isMovie = true;
        Video mix = video("a");
        mix.badge = "Mix";
        mix.playlistId = "RDxxx";
        VideoGroup group = VideoGroup.from(page(hidden, video("a"), video("a"), video("b")));
        assertEquals(2, group.getSize());
        assertFalse(group.get(0).isMix());
        assertEquals("b", group.get(1).videoId);

        group.remove(group.get(1));
        Video first = video("c");
        first.title = "First";
        Video duplicate = video("c");
        duplicate.title = "Last";
        Video hiddenCopy = video("c");
        hiddenCopy.isMovie = true;
        VideoGroup.from(group, page(video("a"), hiddenCopy, mix, first, mix, video("b"), duplicate));
        assertEquals(4, group.getSize());
        assertTrue(group.get(1).isMix());
        assertEquals("c", group.get(2).videoId);
        assertEquals("First", group.get(2).getTitle());
        assertEquals("b", group.get(3).videoId);
        assertSame(group, group.get(3).getGroup());
    }

    private static Video video(String id) {
        Video video = new Video();
        video.videoId = id;
        return video;
    }

    private static MediaGroup page(Video... videos) {
        YouTubeMediaGroup page = new YouTubeMediaGroup(MediaGroup.TYPE_SUBSCRIPTIONS);
        List<MediaItem> items = new ArrayList<>();
        for (Video video : videos) {
            items.add(SimpleMediaItem.from(video));
        }
        page.setMediaItems(items);
        return page;
    }

    private static class CountingList extends AbstractList<Video> {
        private final List<Video> videos = new ArrayList<>();
        int reads;

        @Override
        public Video get(int index) {
            reads++;
            return videos.get(index);
        }

        @Override
        public int size() {
            return videos.size();
        }

        @Override
        public void add(int index, Video element) {
            videos.add(index, element);
        }
    }

    @Test
    public void removedVideoIsNotAddedAgain() {
        VideoGroup group = VideoGroup.from(new ArrayList<>(Collections.<Video>emptyList()));
        Video video = new Video();
        video.videoId = "video1";

        group.add(video);
        group.removeForever(video);
        group.add(video);

        assertTrue(group.isEmpty());
    }
}
