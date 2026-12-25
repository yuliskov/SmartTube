package com.liskovsoft.smartyoutubetv2.common.misc;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaItem;
import io.reactivex.Observable;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ChannelWatchedFilterTest {
    @Test
    public void skipsWatchedPagesAndRetainsTheOriginalContinuationSource() {
        MediaGroup first = page("first", video("watched", 100));
        MediaGroup second = page("second", video("alsoWatched", 95));
        YouTubeMediaItem partial = video("partial", 80);
        YouTubeMediaItem live = video("live", 100);
        live.setLive(true);
        MediaGroup third = page("third", video("watchedAgain", 100), partial, live);
        AtomicInteger requests = new AtomicInteger();

        MediaGroup filtered = ChannelWatchedFilter.filterPage(first, source -> {
            assertSame(requests.get() == 0 ? first : second, source);
            return Observable.just(requests.getAndIncrement() == 0 ? second : third);
        }).blockingFirst();

        assertEquals(2, requests.get());
        assertEquals(Arrays.asList(partial, live), filtered.getMediaItems());
        assertEquals("third", filtered.getNextPageKey());

        MediaGroup last = page(null, video("unwatched", 0));
        assertSame(last, ChannelWatchedFilter.loadMore(filtered, source -> {
            assertSame(third, source);
            return Observable.just(last);
        }, false).blockingFirst());
    }

    @Test
    public void skipsWatchedPagesWhenLoadingMoreUploads() {
        MediaGroup first = page("first", video("visible", 0));
        MediaGroup second = page("second", video("watched", 100));
        YouTubeMediaItem unwatched = video("unwatched", 0);
        MediaGroup third = page(null, unwatched);

        MediaGroup displayed = ChannelWatchedFilter.filterPage(first, source -> Observable.empty()).blockingFirst();
        MediaGroup more = ChannelWatchedFilter.loadMore(displayed,
                source -> Observable.just(source == first ? second : third), true).blockingFirst();

        assertEquals(Arrays.asList(unwatched), more.getMediaItems());
        assertNull(more.getNextPageKey());
    }

    @Test
    public void stopsWhenTheServiceRepeatsAToken() {
        MediaGroup first = page("repeat", video("watched", 100));
        AtomicInteger requests = new AtomicInteger();

        MediaGroup filtered = ChannelWatchedFilter.filterPage(first, source -> {
            requests.incrementAndGet();
            return Observable.just(page("repeat", video("another", 95)));
        }).blockingFirst();

        assertEquals(1, requests.get());
        assertTrue(filtered.isEmpty());
        assertNull(filtered.getNextPageKey());
        assertFalse(first.isEmpty());
    }

    private static MediaGroup page(String nextKey, MediaItem... items) {
        YouTubeMediaGroup group = new YouTubeMediaGroup(MediaGroup.TYPE_CHANNEL_UPLOADS);
        group.setNextPageKey(nextKey);
        group.setMediaItems(Arrays.asList(items));
        return group;
    }

    private static YouTubeMediaItem video(String id, int watched) {
        YouTubeMediaItem item = new YouTubeMediaItem();
        item.setVideoId(id);
        item.setPercentWatched(watched);
        return item;
    }
}
