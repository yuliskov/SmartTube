package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import androidx.leanback.widget.Presenter;

import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.RestoreHint;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.interfaces.VideoGroupPresenter;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class VideoGridFragmentTest {
    private final VideoGridFragment mFragment = new VideoGridFragment();
    private VideoGroup mGroup;
    private Supplier<VideoGroup> mNextPage;
    private int mRequests;
    private int mPages;

    @Before
    public void setUp() {
        GlobalPreferences.instance(RuntimeEnvironment.getApplication());
        mGroup = VideoGroup.from(new ArrayList<>(Collections.singletonList(video("video1"))));
        mNextPage = () -> mGroup;
        Handler handler = new Handler(Looper.getMainLooper());
        // Like a playlist without new items: every request is answered with the same videos
        VideoGroupPresenter presenter = (VideoGroupPresenter) Proxy.newProxyInstance(
                VideoGroupPresenter.class.getClassLoader(), new Class<?>[]{VideoGroupPresenter.class},
                (proxy, method, args) -> {
                    if ("onScrollEnd".equals(method.getName())) {
                        mRequests++;
                        handler.postDelayed(() -> mFragment.update(mNextPage.get()), 100);
                    }
                    return "hasPendingActions".equals(method.getName()) ? false : null;
                });
        ReflectionHelpers.setField(VideoGridFragment.class, mFragment, "mMainPresenter", presenter);
        ReflectionHelpers.setField(VideoGridFragment.class, mFragment, "mGridAdapter", new VideoGroupObjectAdapter(new EmptyPresenter()));
    }

    @Test
    public void stopsLookingForAVideoThatIsNoLongerThere() {
        mFragment.selectItem(video("removed"));
        mFragment.update(mGroup);

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10));

        assertEquals(1, mRequests);
        assertNull(ReflectionHelpers.getField(mFragment, "mSelectedItem"));
    }

    @Test
    public void stopsLookingInAnEndlessSection() {
        mNextPage = this::newPage;
        mFragment.selectItem(video("removed"));
        mFragment.update(newPage());

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10));

        assertEquals(20, mRequests); // 300 videos and one more page
        assertNull(ReflectionHelpers.getField(mFragment, "mSelectedItem"));
    }

    @Test
    public void looksDeeperWhenTheVideoWasFarBelow() {
        mNextPage = this::newPage;
        Video removed = video("removed");
        removed.restoreHint = RestoreHint.fromString("600");
        mFragment.selectItem(removed);
        mFragment.update(newPage());

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10));

        assertEquals(60, mRequests); // 600 + 300 videos and one more page
    }

    @Test
    public void selectsTheNextVideoWhenTheLastSelectedIsGone() {
        mNextPage = this::newPage;
        Video removed = video("removed");
        removed.restoreHint = RestoreHint.fromString("3 removed2 page1_4 page1_5");
        mFragment.selectItem(removed);
        mFragment.update(newPage());

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10));

        assertEquals(1, mRequests);
        assertEquals(19, mFragment.getSelectedPosition());
        assertNull(ReflectionHelpers.getField(mFragment, "mSelectedItem"));
    }

    private VideoGroup newPage() {
        List<Video> videos = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            videos.add(video("page" + mPages + "_" + i));
        }
        mPages++;
        return VideoGroup.from(videos);
    }

    private static Video video(String videoId) {
        Video video = new Video();
        video.videoId = videoId;
        return video;
    }

    private static class EmptyPresenter extends Presenter {
        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent) {
            return new ViewHolder(new View(parent.getContext()));
        }

        @Override
        public void onBindViewHolder(ViewHolder viewHolder, Object item) {
        }

        @Override
        public void onUnbindViewHolder(ViewHolder viewHolder) {
        }
    }
}
