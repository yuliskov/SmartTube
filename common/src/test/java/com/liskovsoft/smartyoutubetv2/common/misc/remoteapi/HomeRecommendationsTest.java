package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import static com.liskovsoft.smartyoutubetv2.common.misc.remoteapi.RemoteContentTest.*;
import static org.junit.Assert.*;

import android.content.Context;
import android.os.SystemClock;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.BlockedChannelData;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.json.JSONArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class HomeRecommendationsTest {
    private Context context;
    private HomeRecommendations home;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        GlobalPreferences.instance(context);
        home = new HomeRecommendations();
        home.observe(context);
    }

    @After
    public void tearDown() {
        GeneralData.instance(context).setChildModeEnabled(false);
        BlockedChannelData.instance(context).removeChannel("blocked", "Blocked");
        BlockedChannelData.instance(context).removeListener(home);
    }

    @Test
    public void findsVideosPastEmptyShelvesAndAppliesTheTvFiltersInOrder() throws Exception {
        Video channel = new Video();
        channel.channelId = "channel";
        Video blocked = video("forbidden");
        blocked.channelId = "blocked";
        Video future = video("future");
        future.isUpcoming = true;
        Video movie = video("movie");
        movie.isMovie = true;
        Video first = video("first");
        first.author = "Creator";
        first.bgImageUrl = "large/first";
        Video second = video("second");
        second.isLive = true;

        BlockedChannelData.instance(context).addChannel("blocked", "Blocked");
        YouTubeMediaGroup news = group(MediaGroup.TYPE_HOME, video("hidden"));
        news.setTitle("Top News");
        JSONArray result = home.accept(context, home.revision(), Arrays.asList(
                null, group(MediaGroup.TYPE_HOME), news, group(MediaGroup.TYPE_HOME, channel),
                group(MediaGroup.TYPE_HOME, blocked, movie, future, first),
                group(MediaGroup.TYPE_HOME, first, second)));
        assertIds(result, "first", "second");
        assertEquals("Creator", result.getJSONObject(0).getString("author"));
        assertEquals("large/first", result.getJSONObject(0).getString("thumbnail_url"));
        assertTrue(result.getJSONObject(1).getBoolean("is_live"));
        assertIds(home.cached(context), "first", "second");
    }

    @Test
    public void visibleRowsWinOverInFlightFetchAndRefreshAtRowZero() throws Exception {
        long request = home.revision();
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("on-screen")), null, 0));
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("more")), null, 1));
        assertIds(home.accept(context, request, Collections.singletonList(
                group(MediaGroup.TYPE_HOME, video("late")))), "on-screen", "more");
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("refreshed")), null, 0));
        assertIds(home.cached(context), "refreshed");
    }

    @Test
    public void continuationStaysInItsShelfAndCannotReplaceANewerHome() throws Exception {
        VideoGroup first = VideoGroup.from(group(MediaGroup.TYPE_HOME, video("first")), null, 0);
        home.recordRow(first);
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("third"), video("fourth")), null, 1));
        VideoGroup.from(first, group(MediaGroup.TYPE_HOME, video("second"), video("third")));
        home.recordContinuation(first);
        assertIds(home.cached(context), "first", "second", "third", "fourth");
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("new")), null, 0));
        home.recordContinuation(first);
        assertIds(home.cached(context), "new");
    }

    @Test
    public void aLaterVisibleShelfWinsWhenTheFirstShelfWasEmpty() throws Exception {
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME), null, 0));
        long revision = home.revision();
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("visible")), null, 1));
        assertIds(home.accept(context, revision, Collections.singletonList(
                group(MediaGroup.TYPE_HOME, video("late")))), "visible");
    }

    @Test
    public void switchingProfilesAndBlockingChannelsInvalidateEvenWhileLoading() throws Exception {
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("old")), null, 0));
        long request = home.revision();
        AppPrefs.instance(context).onAccountChanged(null);
        assertNull(home.cached(context));
        assertIds(home.accept(context, request, Collections.singletonList(group(MediaGroup.TYPE_HOME, video("late")))));
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, video("new")), null, 0));
        BlockedChannelData.instance(context).addChannel("blocked", "Blocked");
        assertNull(home.cached(context));
        GeneralData.instance(context).setChildModeEnabled(true);
        assertIds(home.cached(context));
        assertIds(home.accept(context, home.revision(), Collections.singletonList(group(MediaGroup.TYPE_HOME, video("x")))));
    }

    @Test
    public void emptyResultsCanRetryAndCacheIsBoundedAndExpires() throws Exception {
        assertIds(home.accept(context, home.revision(), Collections.emptyList()));
        assertNull(home.cached(context));
        Video[] many = new Video[60];
        for (int i = 0; i < many.length; i++) {
            many[i] = video("v" + i);
        }
        home.recordRow(VideoGroup.from(group(MediaGroup.TYPE_HOME, many), null, 0));
        assertEquals(50, home.cached(context).length());
        SystemClock.sleep(TimeUnit.MINUTES.toMillis(5));
        assertNull(home.cached(context));
    }
}
