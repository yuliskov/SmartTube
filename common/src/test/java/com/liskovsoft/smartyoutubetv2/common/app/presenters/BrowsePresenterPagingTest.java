package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import static org.junit.Assert.assertEquals;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.reactivex.subjects.PublishSubject;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = BrowsePresenterPagingTest.ShadowPresenter.class)
public class BrowsePresenterPagingTest {
    private static final BrowseSection SECTION = new BrowseSection(101, "Playlist", BrowseSection.TYPE_GRID, 0);
    private final List<PublishSubject<MediaGroup>> mRequests = new ArrayList<>();
    private BrowsePresenter mPresenter;

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.getApplication());
        ShadowPresenter.service = (ContentService) Proxy.newProxyInstance(
                ContentService.class.getClassLoader(), new Class<?>[]{ContentService.class},
                (proxy, method, args) -> {
                    if ("continueGroupObserve".equals(method.getName())) {
                        PublishSubject<MediaGroup> request = PublishSubject.create();
                        mRequests.add(request);
                        return request;
                    }
                    return null;
                });
        BrowsePresenter.unhold();
        mPresenter = BrowsePresenter.instance(RuntimeEnvironment.getApplication());
        ReflectionHelpers.setField(mPresenter, "mCurrentSection", SECTION);
    }

    @After
    public void tearDown() {
        BrowsePresenter.unhold();
    }

    @Test
    public void playlistThatStartsOverIsLoadedOnce() {
        VideoGroup group = VideoGroup.from(page("page2"), SECTION);

        scrollToEnd(group);
        answer(0, "page1"); // the last page points to the first one
        scrollToEnd(group);
        answer(1, "page2");
        scrollToEnd(group);

        assertEquals(2, mRequests.size());
    }

    @Test
    public void failedPageCanBeRequestedAgain() {
        VideoGroup group = VideoGroup.from(page("page2"), SECTION);

        scrollToEnd(group);
        mRequests.get(0).onError(new IllegalStateException("offline"));
        scrollToEnd(group);

        assertEquals(2, mRequests.size());
    }

    private void answer(int request, String nextPageKey) {
        mRequests.get(request).onNext(page(nextPageKey));
        mRequests.get(request).onComplete();
    }

    private void scrollToEnd(VideoGroup group) {
        Video video = new Video();
        video.setGroup(group);
        mPresenter.onScrollEnd(video);
    }

    private static MediaGroup page(String nextPageKey) {
        YouTubeMediaGroup page = new YouTubeMediaGroup(MediaGroup.TYPE_CHANNEL_UPLOADS);
        page.setMediaItems(Collections.emptyList());
        page.setNextPageKey(nextPageKey);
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
