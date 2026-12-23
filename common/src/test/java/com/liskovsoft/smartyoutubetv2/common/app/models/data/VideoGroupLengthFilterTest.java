package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.prefs.VideoLengthData;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoGroupLengthFilterTest {
    private static final long MINUTE_MS = 60_000L;
    private VideoLengthData mData;

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.application);
        mData = VideoLengthData.instance(RuntimeEnvironment.application);
        mData.setMinMinutes(10);
        mData.setMaxMinutes(30);
    }

    @After
    public void tearDown() {
        mData.setMinMinutes(VideoLengthData.NO_LIMIT);
        mData.setMaxMinutes(VideoLengthData.NO_LIMIT);
    }

    @Test
    public void homeContainsOnlyVideosWithinTheLimits() {
        VideoGroup group = createGroup(MediaGroup.TYPE_HOME);

        assertNull(group.findVideoById("short"));
        assertNotNull(group.findVideoById("medium"));
        assertNull(group.findVideoById("long"));
        assertNull(group.findVideoById("live"));
    }

    @Test
    public void homeIsUntouchedWhenTheFilterIsOff() {
        mData.setFilterEnabled(false);

        assertEquals(4, createGroup(MediaGroup.TYPE_HOME).getSize());
    }

    @Test
    public void otherSectionsAreUntouched() {
        for (int type : new int[] {MediaGroup.TYPE_HISTORY, MediaGroup.TYPE_SUBSCRIPTIONS, MediaGroup.TYPE_USER_PLAYLISTS,
                MediaGroup.TYPE_SUGGESTIONS, MediaGroup.TYPE_SEARCH, MediaGroup.TYPE_CHANNEL}) {
            assertEquals("Type " + type, 4, createGroup(type).getSize());
        }
    }

    @Test
    public void homeKeepsTheContinuationButton() {
        MediaItem button = fake(MediaItem.class, "getChannelId", "channel", "getTitle", "More");
        MediaItem channel = fake(MediaItem.class, "getChannelId", "channel2", "getTitle", "Channel", "getCardImageUrl", "https://image");
        VideoGroup group = VideoGroup.from(fake(MediaGroup.class, "getType", MediaGroup.TYPE_HOME,
                "getMediaItems", Arrays.asList(button, channel)));

        assertEquals(1, group.getSize());
        assertEquals("More", group.get(0).getTitle());
    }

    private static VideoGroup createGroup(int type) {
        MediaGroup mediaGroup = fake(MediaGroup.class, "getType", type, "getMediaItems", Arrays.asList(
                createItem("short", 5 * MINUTE_MS),
                createItem("medium", 20 * MINUTE_MS),
                createItem("long", 60 * MINUTE_MS),
                createItem("live", -1)));

        return VideoGroup.from(mediaGroup);
    }

    private static MediaItem createItem(String videoId, long durationMs) {
        return fake(MediaItem.class, "getVideoId", videoId, "getTitle", videoId, "getDurationMs", durationMs);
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
