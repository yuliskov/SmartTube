package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoLiveDurationTest {
    @Test
    public void endedLiveUsesMetadataDurationInsteadOfElapsedTime() {
        long durationMs = TimeUnit.HOURS.toMillis(4);
        Video video = new Video();
        video.isLive = true;
        video.startTimeMs = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(44);

        video.sync(endedMetadata(durationMs));

        assertTrue(video.isLiveEnd);
        assertEquals(durationMs, video.getLiveDurationMs());
    }

    private static MediaItemMetadata endedMetadata(long durationMs) {
        return (MediaItemMetadata) Proxy.newProxyInstance(
                MediaItemMetadata.class.getClassLoader(),
                new Class<?>[]{MediaItemMetadata.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("isLive")) {
                        return false;
                    }
                    if (method.getName().equals("getDurationMs")) {
                        return durationMs;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    if (method.getReturnType() == long.class) {
                        return 0L;
                    }
                    return null;
                });
    }
}
