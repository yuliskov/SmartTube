package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import android.app.Application;

import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.PlaybackControlsRow;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SimpleMediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.remoteapi.RemoteApiBridge;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.json.JSONArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class PlaybackSuggestionsTest {
    private final Video current = Video.from("current");
    private final ArrayObjectAdapter rows = new ArrayObjectAdapter();
    private final PlaybackFragment fragment = new PlaybackFragment() {
        @Override public Video getVideo() { return current; }
        @Override public boolean isEngineInitialized() { return true; }
    };
    private PlaybackPresenter presenter;
    private Set<VideoGroup> related;

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        GlobalPreferences.instance(app);
        Playlist.instance().clear();
        presenter = mock(PlaybackPresenter.class);
        SuggestionsController controller = new SuggestionsController();
        controller.setMainController(presenter);
        related = ReflectionHelpers.getField(controller, "mRelatedGroups");
        when(presenter.getPlayer()).thenReturn(fragment);
        when(presenter.getContext()).thenReturn(app);
        when(presenter.getVideo()).thenReturn(current);
        when(presenter.getController(SuggestionsController.class)).thenReturn(controller);
        RemoteApiBridge.init(presenter);

        rows.add(new PlaybackControlsRow());
        ReflectionHelpers.setField(fragment, "mRowsAdapter", rows);
        ReflectionHelpers.setField(fragment, "mVideoGroupAdapters", new HashMap<Integer, VideoGroupObjectAdapter>());
        ReflectionHelpers.setField(fragment, "mCardPresenter", new VideoCardPresenter());
    }

    @After
    public void tearDown() {
        RemoteApiBridge.init(null);
    }

    @Test
    public void apiKeepsCardsMovedBetweenRowsByTheLeanbackGrid() throws Exception {
        addRow("Related", "a", "b", "c", "d");
        addRow("Related", "e", "f", "g", "h");
        // The second group is split in two to fill the first row.
        assertEquals(6, ((ListRow) rows.get(1)).getAdapter().size());
        assertEquals(2, ((ListRow) rows.get(2)).getAdapter().size());
        assertRemoteMatchesGrid();
        rows.move(2, 1);
        assertRemoteMatchesGrid();
        assertTrue(RemoteApiBridge.playSuggestion(0));
        verify(presenter).onSuggestionItemClicked(same((Video) ((ListRow) rows.get(1)).getAdapter().get(0)));
    }

    @Test
    public void changesToTheActualAdapterAreReflectedWithoutAnotherMetadataFetch() throws Exception {
        VideoGroup first = addRow("Related", "a", "b");
        addRow("Other", "c", "d");
        assertRemoteMatchesGrid();
        VideoGroup removal = VideoGroup.from(first.get(1));
        removal.setId(first.getId());
        fragment.removeSuggestions(removal);
        assertRemoteMatchesGrid();
        assertEquals(3, RemoteApiBridge.getSuggestions().length());
    }

    private VideoGroup addRow(String title, String... ids) {
        List<MediaItem> items = new ArrayList<>();
        for (String id : ids) {
            Video video = Video.from(id);
            video.title = "Card " + id;
            items.add(SimpleMediaItem.from(video));
        }
        YouTubeMediaGroup mediaGroup = new YouTubeMediaGroup(MediaGroup.TYPE_SUGGESTIONS);
        mediaGroup.setTitle(title);
        mediaGroup.setMediaItems(items);
        VideoGroup group = VideoGroup.from(mediaGroup);
        related.add(group);
        fragment.updateSuggestions(group);
        return group;
    }

    private void assertRemoteMatchesGrid() throws Exception {
        JSONArray actual = RemoteApiBridge.getSuggestions();
        int index = 0;
        for (int i = 1; i < rows.size(); i++) {
            VideoGroupObjectAdapter adapter = (VideoGroupObjectAdapter) ((ListRow) rows.get(i)).getAdapter();
            for (Video card : adapter.getAll()) {
                assertEquals(card.videoId, actual.getJSONObject(index).getString("video_id"));
                assertEquals(card.getTitle(), actual.getJSONObject(index).getString("title"));
                index++;
            }
        }
        assertEquals(index, actual.length());
    }
}
