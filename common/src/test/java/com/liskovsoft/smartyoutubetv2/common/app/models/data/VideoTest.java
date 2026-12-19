package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoTest {
    @Test
    public void getTitleFullUsesRealTitleWhenPlayabilityReasonIsOk() {
        Video video = new Video();
        video.title = "Real Video Title";

        video.sync(formatInfo("OK", false));

        assertEquals("Real Video Title", video.getTitleFull());
    }

    @Test
    public void getTitleFullShowsPlayabilityReasonWhenUnplayable() {
        Video video = new Video();
        video.title = "Real Video Title";

        video.sync(formatInfo("This video is unavailable", true));

        assertEquals("This video is unavailable", video.getTitleFull());
    }

    private static MediaItemFormatInfo formatInfo(String reason, boolean unplayable) {
        return (MediaItemFormatInfo) Proxy.newProxyInstance(
                MediaItemFormatInfo.class.getClassLoader(),
                new Class<?>[] {MediaItemFormatInfo.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    Class<?> type = method.getReturnType();
                    if ("getPlayabilityReason".equals(name)) {
                        return reason;
                    }
                    if ("isUnplayable".equals(name)) {
                        return unplayable;
                    }
                    if ("isLive".equals(name)) {
                        return false;
                    }
                    if (type == boolean.class) {
                        return false;
                    }
                    if (type == float.class) {
                        return 1.0f;
                    }
                    if (type == long.class) {
                        return 0L;
                    }
                    if (type == int.class) {
                        return 0;
                    }
                    if (type == short.class) {
                        return (short) 0;
                    }
                    if (type == byte.class) {
                        return (byte) 0;
                    }
                    if (type == char.class) {
                        return '\0';
                    }
                    return null;
                });
    }
}
