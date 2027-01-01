package com.liskovsoft.smartyoutubetv2.common.prefs;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VideoLengthDataTest {
    private static final long MINUTE_MS = 60_000L;
    private VideoLengthData mData;

    @Before
    public void setUp() throws Exception {
        AppPrefs.instance(RuntimeEnvironment.application).setData("VideoLengthData", "");
        resetInstance();
        mData = VideoLengthData.instance(RuntimeEnvironment.application);
    }

    @After
    public void tearDown() throws Exception {
        // The filter affects other tests
        ShadowLooper.runUiThreadTasks(); // pending save
        AppPrefs.instance(RuntimeEnvironment.application).setData("VideoLengthData", "");
        resetInstance();
    }

    @Test
    public void filterIsOffByDefault() {
        assertFalse(mData.isFilterEnabled());
        assertFalse(mData.isHidden(MINUTE_MS));
        assertFalse(mData.isHidden(-1));
        assertTrue(mData.isHideUnknownLengthEnabled());
    }

    @Test
    public void minimumHidesShorterVideosOnly() {
        mData.setMinMinutes(10);

        assertTrue(mData.isHidden(10 * MINUTE_MS - 1_000));
        assertFalse(mData.isHidden(10 * MINUTE_MS));
        assertFalse(mData.isHidden(600 * MINUTE_MS));
    }

    @Test
    public void maximumHidesLongerVideosOnly() {
        mData.setMaxMinutes(30);

        assertFalse(mData.isHidden(1_000));
        assertFalse(mData.isHidden(30 * MINUTE_MS));
        assertTrue(mData.isHidden(30 * MINUTE_MS + 1_000));
    }

    @Test
    public void unknownLengthCanBeKept() {
        mData.setMinMinutes(10);

        // -1: no time badge, 0: the badge isn't a time (e.g. LIVE)
        assertTrue(mData.isHidden(-1));
        assertTrue(mData.isHidden(0));

        mData.setHideUnknownLengthEnabled(false);

        assertFalse(mData.isHidden(-1));
        assertFalse(mData.isHidden(0));
        assertTrue(mData.isHidden(9 * MINUTE_MS));
    }

    @Test
    public void disabledFilterRemembersItsLimits() {
        mData.setMinMinutes(10);
        mData.setMaxMinutes(30);
        mData.setFilterEnabled(false);

        assertFalse(mData.isHidden(MINUTE_MS));

        mData.setFilterEnabled(true);

        assertEquals(10, mData.getMinMinutes());
        assertEquals(30, mData.getMaxMinutes());
        assertTrue(mData.isHidden(MINUTE_MS));
    }

    @Test
    public void removingTheLastLimitTurnsTheFilterOff() {
        mData.setMinMinutes(10);
        mData.setMinMinutes(VideoLengthData.NO_LIMIT);

        assertFalse(mData.isFilterEnabled());
    }

    @Test
    public void removingOneLimitKeepsTheOther() {
        mData.setMinMinutes(10);
        mData.setMaxMinutes(30);
        mData.setMaxMinutes(VideoLengthData.NO_LIMIT);

        assertEquals(10, mData.getMinMinutes());
        assertTrue(mData.isFilterEnabled());

        mData.setMaxMinutes(30);
        mData.setFilterEnabled(false);
        mData.setMinMinutes(VideoLengthData.NO_LIMIT);

        assertEquals(30, mData.getMaxMinutes());
        assertFalse(mData.isFilterEnabled());

        mData.setMinMinutes(10);
        mData.setFilterEnabled(false);
        mData.setMaxMinutes(VideoLengthData.NO_LIMIT);

        assertFalse(mData.isFilterEnabled());
    }

    @Test
    public void unsetMinimumIsRestored() throws Exception {
        mData.setMaxMinutes(30);
        restart();

        assertEquals(30, mData.getMaxMinutes());
        assertEquals(VideoLengthData.NO_LIMIT, mData.getMinMinutes());
    }

    @Test
    public void unsetMaximumIsRestored() throws Exception {
        mData.setMinMinutes(10);
        mData.setHideUnknownLengthEnabled(false); // saved after the maximum, so the maximum is saved as null
        restart();

        assertEquals(VideoLengthData.NO_LIMIT, mData.getMaxMinutes());
        assertFalse(mData.isHidden(20 * MINUTE_MS));
    }

    @Test
    public void raisingTheMinimumMovesTheMaximum() {
        mData.setMaxMinutes(30);
        mData.setMinMinutes(20);

        assertEquals(30, mData.getMaxMinutes());

        mData.setMinMinutes(30);

        assertEquals(30, mData.getMinMinutes());
        assertEquals(45, mData.getMaxMinutes());
    }

    @Test
    public void loweringTheMaximumMovesTheMinimum() {
        mData.setMinMinutes(10);
        mData.setMaxMinutes(15);

        assertEquals(10, mData.getMinMinutes());

        mData.setMaxMinutes(10);

        assertEquals(5, mData.getMinMinutes());
        assertEquals(10, mData.getMaxMinutes());
    }

    @Test
    public void limitIsRemovedWhenThereIsNoRoomLeft() {
        mData.setMaxMinutes(120);
        mData.setMinMinutes(120);

        assertEquals(VideoLengthData.NO_LIMIT, mData.getMaxMinutes());

        mData.setMaxMinutes(1);

        assertEquals(VideoLengthData.NO_LIMIT, mData.getMinMinutes());
    }

    private void restart() throws Exception {
        ShadowLooper.runUiThreadTasks();
        resetInstance();
        mData = VideoLengthData.instance(RuntimeEnvironment.application);
    }

    private static void resetInstance() throws Exception {
        Field instance = VideoLengthData.class.getDeclaredField("sInstance");
        instance.setAccessible(true);
        instance.set(null, null);
    }
}
