package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoGroupDuplicatesTest {
    private final Set<String> mShownVideoIds = new HashSet<>();

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.application);
    }

    @Test
    public void videoIsShownOnlyInTheFirstRow() {
        VideoGroup first = createRow(0, video("a"), video("b"));
        VideoGroup second = createRow(1, video("b"), video("c"));

        assertEquals(Arrays.asList("a", "b"), getIds(first));
        assertEquals(Arrays.asList("c"), getIds(second));
    }

    @Test
    public void sameVideoFromAnotherPlaylistIsDuplicate() {
        createRow(0, video("a"));
        VideoGroup second = createRow(1, video("a", "getPlaylistId", "playlist"), video("b"));

        assertEquals(Arrays.asList("b"), getIds(second));
    }

    @Test
    public void nextPagesSkipVideosFromOtherRows() {
        VideoGroup first = createRow(0, video("a"));
        createRow(1, video("b"));

        VideoGroup.from(first, page(video("b"), video("c")));

        assertEquals(Arrays.asList("a", "c"), getIds(first));
    }

    @Test
    public void nextPagesAreRememberedForOtherRows() {
        VideoGroup first = createRow(0, video("a"));
        VideoGroup.from(first, page(video("b")));

        assertEquals(Arrays.asList("c"), getIds(createRow(1, video("b"), video("c"))));
    }

    @Test
    public void videoHiddenInTheFirstRowIsStillShownInAnotherOne() {
        // Watched videos are hidden in the first row only
        VideoGroup first = createRow(0, video("a", "getPercentWatched", 100), video("b"));
        VideoGroup second = createRow(1, video("a", "getPercentWatched", 100));

        assertEquals(Arrays.asList("b"), getIds(first));
        assertEquals(Arrays.asList("a"), getIds(second));
    }

    @Test
    public void mixIsNotDuplicateOfItsFirstVideo() {
        createRow(0, video("a"));
        VideoGroup second = createRow(1, mix("a"));

        assertEquals(Arrays.asList("a"), getIds(second));
    }

    @Test
    public void mixDoesNotHideItsFirstVideo() {
        createRow(0, mix("a"));
        VideoGroup second = createRow(1, video("a"));

        assertEquals(Arrays.asList("a"), getIds(second));
    }

    @Test
    public void playlistIsNotDuplicateOfItsFirstVideo() {
        createRow(0, video("a"));
        VideoGroup second = createRow(1, video("a", "getType", MediaItem.TYPE_PLAYLIST, "getBadgeText", "50"));

        assertEquals(Arrays.asList("a"), getIds(second));
    }

    @Test
    public void upcomingVideoIsShownOnce() {
        MediaItem upcoming = fake(MediaItem.class, "getVideoId", "a", "getTitle", "a", "getChannelId", "channel",
                "getBadgeText", "UPCOMING", "isUpcoming", true);
        createRow(0, upcoming);

        assertEquals(Arrays.asList("b"), getIds(createRow(1, upcoming, video("b"))));
    }

    @Test
    public void shortIsShownOnce() {
        MediaItem item = fake(MediaItem.class, "getVideoId", "a", "getTitle", "a", "getChannelId", "channel",
                "getBadgeText", "SHORTS", "isShorts", true);
        createRow(0, item);

        assertEquals(Arrays.asList("b"), getIds(createRow(1, item, video("b"))));
    }

    @Test
    public void itemsWithoutVideoAreKept() {
        MediaItem channel = fake(MediaItem.class, "getChannelId", "channel", "getTitle", "Channel", "getCardImageUrl", "url");
        createRow(0, channel);
        VideoGroup second = createRow(1, channel);

        assertEquals(1, second.getSize());
    }

    @Test
    public void rowsWithoutSharedIdsAreIndependent() {
        VideoGroup.from(page(video("a")), null, 0);
        VideoGroup second = VideoGroup.from(page(video("a")), null, 1);

        assertEquals(Arrays.asList("a"), getIds(second));
    }

    private VideoGroup createRow(int position, MediaItem... items) {
        return VideoGroup.from(page(items), null, position, mShownVideoIds);
    }

    private static MediaGroup page(MediaItem... items) {
        return fake(MediaGroup.class, "getType", MediaGroup.TYPE_HOME, "getMediaItems", Arrays.asList(items));
    }

    private static MediaItem video(String videoId, Object... values) {
        List<Object> result = new ArrayList<>(Arrays.asList(values));
        result.addAll(Arrays.asList("getVideoId", videoId, "getTitle", videoId));
        return fake(MediaItem.class, result.toArray());
    }

    private static MediaItem mix(String videoId) {
        return fake(MediaItem.class, "getVideoId", videoId, "getTitle", videoId,
                "getPlaylistId", "mix", "getBadgeText", "Mix");
    }

    private static List<String> getIds(VideoGroup group) {
        List<String> result = new ArrayList<>();
        for (Video video : group.getVideos()) {
            result.add(video.videoId);
        }
        return result;
    }

    /**
     * @param values method name, return value, ...
     */
    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Object... values) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            for (int i = 0; i < values.length; i += 2) {
                if (method.getName().equals(values[i])) {
                    return values[i + 1];
                }
            }

            Class<?> result = method.getReturnType();

            if (method.getName().equals("equals")) {
                return proxy == args[0];
            }

            return result == boolean.class ? (Object) false : result == int.class ? (Object) 0 :
                    result == long.class ? (Object) 0L : result == float.class ? (Object) 0f : null;
        });
    }
}
