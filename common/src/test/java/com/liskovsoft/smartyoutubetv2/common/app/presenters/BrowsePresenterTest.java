package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.reactivex.subjects.PublishSubject;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = BrowsePresenterTest.ShadowPresenter.class)
public class BrowsePresenterTest {
    private final List<PublishSubject<MediaGroup>> requests = new ArrayList<>();
    private BrowsePresenter presenter;

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.getApplication());
        ShadowPresenter.service = (ContentService) Proxy.newProxyInstance(
                ContentService.class.getClassLoader(), new Class<?>[]{ContentService.class},
                (proxy, method, args) -> {
                    if ("continueGroupObserve".equals(method.getName())) {
                        PublishSubject<MediaGroup> request = PublishSubject.create();
                        requests.add(request);
                        return request;
                    }
                    return null;
                });
        presenter = BrowsePresenter.instance(RuntimeEnvironment.getApplication());
    }

    @Test
    public void repeatedFocusEventsShareAPageButOtherRowsCanLoad() {
        VideoGroup first = VideoGroup.from(page("first"));
        VideoGroup second = VideoGroup.from(page("second"));

        for (int i = 0; i < 10; i++) {
            scroll(first);
        }
        assertEquals(1, requests.size());
        scroll(second);
        assertEquals(2, requests.size());
    }

    @Test
    public void finishingFailingOrLeavingTheViewAllowsAnotherAttempt() {
        VideoGroup row = VideoGroup.from(page("first"));
        scroll(row);
        requests.get(0).onComplete();
        scroll(row);
        requests.get(1).onError(new IllegalStateException("offline"));
        scroll(row);
        presenter.onViewDestroyed();
        assertFalse(requests.get(2).hasObservers());
        scroll(row);
        assertEquals(4, requests.size());
    }

    @Test
    public void aShortPageCanTriggerTheNextBeforeTheFirstCompletes() {
        VideoGroup row = VideoGroup.from(page("first"));
        scroll(row);
        MediaGroup next = page("next");
        requests.get(0).onNext(next);
        assertSame(next, row.getMediaGroup());
        assertEquals(2, requests.size());
        requests.get(0).onComplete();
        scroll(row);
        assertEquals(2, requests.size());
    }

    private void scroll(VideoGroup row) {
        Video video = new Video();
        video.setGroup(row);
        presenter.onScrollEnd(video);
    }

    private static MediaGroup page(String key) {
        YouTubeMediaGroup page = new YouTubeMediaGroup(MediaGroup.TYPE_HOME);
        page.setMediaItems(Collections.emptyList());
        page.setNextPageKey(key);
        return page;
    }

    @Implements(value = BasePresenter.class, isInAndroidSdk = false)
    public static class ShadowPresenter {
        static ContentService service;

        @Implementation
        protected ContentService getContentService() {
            return service;
        }

        @Implementation
        public Object getView() {
            return Proxy.newProxyInstance(BrowseView.class.getClassLoader(), new Class<?>[]{BrowseView.class},
                    (proxy, method, args) -> null);
        }
    }
}
