package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs;

import com.liskovsoft.smartyoutubetv2.common.prefs.VideoLengthData;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoFilterPresenterTest {
    @After
    public void tearDown() {
        setLimits(VideoLengthData.NO_LIMIT, VideoLengthData.NO_LIMIT);
    }

    @Test
    public void labelDescribesTheLimits() {
        assertEquals("10–30", getLabel(10, 30));
        assertEquals("≥10", getLabel(10, VideoLengthData.NO_LIMIT));
        assertEquals("≤30", getLabel(VideoLengthData.NO_LIMIT, 30));
    }

    private static String getLabel(int min, int max) {
        setLimits(min, max);
        return VideoFilterPresenter.instance(RuntimeEnvironment.application).getLimitsLabel();
    }

    private static void setLimits(int min, int max) {
        VideoLengthData data = VideoLengthData.instance(RuntimeEnvironment.application);
        data.setMinMinutes(min);
        data.setMaxMinutes(max);
    }
}
