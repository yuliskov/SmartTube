package com.liskovsoft.smartyoutubetv2.common.misc;

import android.content.Context;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MediaServiceManagerTest {
    private final Context mContext = RuntimeEnvironment.application;
    private final List<Video> mVideos = new ArrayList<>();
    private final VideoGroup mGroup = VideoGroup.from(VideoGroup.from(mVideos), mediaGroup());

    @Test
    public void videosOfPreviousPagesAreCountedOnce() {
        addVideos(2);
        assertTrue(shouldContinueRow());

        addVideos(1);
        assertTrue(shouldContinueRow()); // 3 of 5

        addVideos(2);
        assertFalse(shouldContinueRow());
    }

    @Test
    public void filledGroupIsNotContinued() {
        addVideos(5);
        assertFalse(shouldContinueRow());
    }

    @Test
    public void groupWithoutNewVideosIsNotContinuedEndlessly() {
        int pages = 1;

        while (shouldContinueRow() && pages < 100) {
            pages++;
        }

        assertTrue("Loaded pages: " + pages, pages > 1 && pages < 100);
    }

    private boolean shouldContinueRow() {
        return MediaServiceManager.instance().shouldContinueRowGroup(mContext, mGroup);
    }

    private void addVideos(int count) {
        for (int i = 0; i < count; i++) {
            mVideos.add(new Video());
        }
    }

    private static MediaGroup mediaGroup() {
        return (MediaGroup) Proxy.newProxyInstance(
                MediaGroup.class.getClassLoader(),
                new Class<?>[]{MediaGroup.class},
                (proxy, method, args) -> method.getReturnType() == int.class ? 0 : null);
    }
}
