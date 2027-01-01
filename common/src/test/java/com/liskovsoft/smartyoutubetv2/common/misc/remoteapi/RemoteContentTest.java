package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import android.content.Context;
import android.os.Looper;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SimpleMediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.misc.BrowseProcessorManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.prefs.RemoteApiData;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD.WebSocketFrame;
import io.reactivex.Observable;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class RemoteContentTest {
    private Context context;
    private PlaybackPresenter presenter;
    private PlaybackView player;
    private SuggestionsController controller;
    private MediaItemService service;
    private Video current;
    private RemoteApiData data;
    private RemoteApiServer server;
    private final List<VideoGroup> rows = new ArrayList<>();

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        GlobalPreferences.instance(context);
        presenter = mock(PlaybackPresenter.class);
        player = mock(PlaybackView.class);
        controller = new SuggestionsController();
        controller.setMainController(presenter);
        service = mock(MediaItemService.class);
        ReflectionHelpers.setField(controller, "mMediaItemService", service);
        ReflectionHelpers.setField(controller, "mBrowseProcessor", mock(BrowseProcessorManager.class));
        when(service.getDislikeDataObserve(anyString())).thenReturn(Observable.empty());
        when(presenter.getContext()).thenReturn(context);
        when(presenter.getPlayer()).thenReturn(player);
        when(presenter.getController(SuggestionsController.class)).thenReturn(controller);
        when(player.isEngineInitialized()).thenReturn(true);
        when(player.containsMedia()).thenReturn(true);
        when(player.isSuggestionsEmpty()).thenAnswer(i -> rows.isEmpty());
        when(player.getSuggestionRow(anyInt())).thenAnswer(i -> {
            int index = i.getArgument(0);
            return index < rows.size() ? rows.get(index).getVideos() : null;
        });
        doAnswer(i -> { rows.clear(); return null; }).when(player).clearSuggestions();
        doAnswer(i -> {
            VideoGroup group = i.getArgument(0);
            if (!group.isEmpty()) {
                rows.add(group);
            }
            return null;
        }).when(player).updateSuggestions(any());
        RemoteApiBridge.init(presenter);

        data = mock(RemoteApiData.class);
        when(data.isAllowAllConnections()).thenReturn(true);
        server = new RemoteApiServer(context, "127.0.0.1", 0, data);
        Playlist.instance().clear();
        current = video("current");
        select(current);
    }

    @After
    public void tearDown() {
        GeneralData.instance(context).setChildModeEnabled(false);
        PlayerTweaksData.instance(context).setSuggestionsDisabled(false);
        Playlist.instance().clear();
        RemoteApiBridge.init(null);
    }

    private void select(Video video) {
        controller.onNewVideo(video);
        current = video;
        when(presenter.getVideo()).thenReturn(video);
        when(player.getVideo()).thenReturn(video);
        Playlist.instance().setCurrent(video);
    }

    private void load(Video next, MediaGroup... groups) {
        MediaItemMetadata metadata = mock(MediaItemMetadata.class);
        when(metadata.getTitle()).thenReturn(current.title);
        when(metadata.getVideoId()).thenReturn(current.videoId);
        when(metadata.getSuggestions()).thenReturn(Collections.unmodifiableList(Arrays.asList(groups)));
        when(metadata.getNextVideo()).thenReturn(next == null ? null : SimpleMediaItem.from(next));
        when(service.getMetadataObserve(current.videoId, current.getPlaylistId(), current.playlistIndex, current.playlistParams))
                .thenReturn(Observable.just(metadata));
        controller.onVideoLoaded(current);
    }

    @Test
    public void playbackRowsDriveHttpOrderCountAndBothClickForms() throws Exception {
        Video homeOnly = video("home-only");
        Video twin = video("shared00001");
        VideoGroup home = VideoGroup.from(Arrays.asList(current, twin, homeOnly));
        home.setType(MediaGroup.TYPE_HOME);
        Video queued = video("queued");
        Playlist.instance().add(queued);
        Video chapter = video("not-a-video");
        chapter.isChapter = true;
        Video future = video("future");
        future.isUpcoming = true;
        Video duplicate = video("shared00001");
        duplicate.title = "Related copy";
        load(video("autoplay"), group(MediaGroup.TYPE_SUGGESTIONS, current, video("second"), duplicate, future));
        VideoGroup related = controller.getRelatedVideos().get(0).getGroup();
        Video first = related.findVideoById("shared00001");
        Video second = related.findVideoById("second");
        // Simulate split/reordered rows and an extra appearance in a different section.
        rows.clear();
        rows.add(VideoGroup.from(chapter));
        rows.add(home);
        rows.add(VideoGroup.from(queued));
        rows.add(VideoGroup.from(Arrays.asList(first, second, first)));
        rows.add(related);
        JSONArray json = new JSONArray(request(NanoHTTPD.Method.GET, "/api/content/suggestions", 200));
        assertIds(json, "shared00001", "second");
        assertEquals("Related copy", json.getJSONObject(0).getString("title"));
        JSONObject state = new JSONObject(request(NanoHTTPD.Method.GET, "/api/player", 200));
        assertEquals(json.length(), state.getInt("suggestions_count"));
        assertEquals("queued", state.getJSONObject("next_video").getString("video_id"));
        assertFalse(queued.fromQueue);
        assertSame(queued, controller.getNext());
        assertTrue(queued.fromQueue);
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/1", 200);
        verify(presenter).onSuggestionItemClicked(same(second));
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/shared00001", 200);
        verify(presenter).onSuggestionItemClicked(same(first));
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/2", 400);
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/-1", 400);
        verify(service, times(1)).getMetadataObserve(anyString(), any(), anyInt(), any());
    }

    @Test
    public void autoplayWhileBrowsingUsesNewMetadataThenRefreshesTheTv() throws Exception {
        load(video("old-next"), group(MediaGroup.TYPE_SUGGESTIONS, video("old")));
        long generation = RemoteApiBridge.getPlayerState().getLong("suggestions_generation");
        assertIds(RemoteApiBridge.getSuggestions(), "old");
        when(player.isSuggestionsShown()).thenReturn(true);
        select(video("new-current"));
        assertIds(RemoteApiBridge.getSuggestions());
        load(video("real-next"), group(MediaGroup.TYPE_SUGGESTIONS, video("new")));
        assertEquals("old", rows.get(0).get(0).videoId);
        assertIds(RemoteApiBridge.getSuggestions(), "new");
        JSONObject state = RemoteApiBridge.getPlayerState();
        assertEquals("real-next", state.getJSONObject("next_video").getString("video_id"));
        assertTrue(state.getLong("suggestions_generation") > generation);
        when(player.isSuggestionsShown()).thenReturn(false);
        controller.onControlsShown(false);
        assertEquals("new", rows.get(0).get(0).videoId);
        assertIds(RemoteApiBridge.getSuggestions(), "new");
        controller.onEngineReleased();
        when(player.isEngineInitialized()).thenReturn(false);
        assertIds(RemoteApiBridge.getSuggestions());
        assertEquals(0, RemoteApiBridge.getPlayerState().getInt("suggestions_count"));
        assertFalse(RemoteApiBridge.getPlayerState().has("next_video"));
    }

    @Test
    public void queueContextAndImmutableRemotePlaylistAreKeptOutOfRelatedCards() throws Exception {
        current.isRemote = true;
        current.remotePlaylistId = "PL-example";
        load(video("autoplay"), group(MediaGroup.TYPE_SUGGESTIONS, current, video("queued")),
                group(MediaGroup.TYPE_SUGGESTIONS, video("related")));
        assertIds(RemoteApiBridge.getSuggestions(), "related");
        assertEquals("queued", controller.peekNext().videoId);
        assertEquals("queued", RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
    }

    @Test
    public void remoteFallbackUsesFilteredCardsEvenWhenThePlaylistShelfIsMissing() throws Exception {
        current.isRemote = true;
        current.remotePlaylistId = "PL-missing";
        Video future = video("future");
        future.isUpcoming = true;
        load(null, group(MediaGroup.TYPE_SUGGESTIONS, future, video("first")),
                group(MediaGroup.TYPE_SUGGESTIONS, video("second")));
        assertIds(RemoteApiBridge.getSuggestions(), "first", "second");
        assertNull(Playlist.instance().getNext());
        assertEquals("first", RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
        assertSame(rows.get(0).get(1), controller.getNext());

        current.remotePlaylistId = null;
        load(null, null, group(MediaGroup.TYPE_SUGGESTIONS, current, video("only")));
        assertIds(RemoteApiBridge.getSuggestions(), "only");
        assertEquals("only", controller.peekNext().videoId);
    }

    @Test
    public void queueEditsAfterClearKeepNextAndTheTvLabelInSync() throws Exception {
        load(video("automatic"), group(MediaGroup.TYPE_SUGGESTIONS, video("queued00001"), video("other")));
        RemoteApiBridge.clearQueue();
        assertEquals(0, RemoteApiBridge.getQueue().length());
        RemoteApiBridge.playNext("queued00001");
        Video queued = Playlist.instance().getNext();
        assertSame(current, Playlist.instance().getCurrent());
        assertNotNull(queued);
        assertEquals("Title queued00001", queued.getTitleFull());
        assertFalse(rows.get(0).get(0).isRemote);
        assertFalse(queued.fromQueue);
        verify(player).setNextTitle(same(queued));

        RemoteApiBridge.addToQueue("queued00001");
        assertSame(current, Playlist.instance().getCurrent());
        assertIds(RemoteApiBridge.getQueue(), "current", "queued00001");
        JSONObject state = RemoteApiBridge.getPlayerState();
        assertEquals("Title queued00001", state.getJSONObject("next_video").getString("title"));
        assertEquals("paused", state.getString("state"));
        RemoteApiBridge.playNext("offgrid0001");
        assertEquals("offgrid0001", RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/offgrid0001", 200);
        verify(presenter).onSuggestionItemClicked(same(Playlist.instance().getNext()));
        RemoteApiBridge.removeFromQueue("offgrid0001");
        assertEquals("queued00001", controller.peekNext().videoId);
        RemoteApiBridge.clearQueue();
        assertEquals("automatic", controller.peekNext().videoId);
        assertIds(RemoteApiBridge.getSuggestions(), "queued00001", "other");
    }

    @Test
    public void openingUrlsPreservesThePlaylistAndRejectsUnusableIds() {
        assertFalse(RemoteApiBridge.openVideo(null, null, null, null, null));
        assertFalse(RemoteApiBridge.openVideo("invalid:opaque", null, null, null, null));
        assertFalse(RemoteApiBridge.openVideo(null, "abc", null, null, null));
        assertTrue(RemoteApiBridge.openVideo("https://youtu.be/12345678901?list=PL-example", "", 500L, null, 3));
        verify(presenter).openVideo(argThat((Video v) -> v.isRemote && "12345678901".equals(v.videoId)
                && "PL-example".equals(v.getPlaylistId()) && v.playlistIndex == 3 && v.pendingPosMs == 500));
    }

    @Test
    public void nextCommandUsesTheTvButtonPath() throws Exception {
        VideoLoaderController loader = new VideoLoaderController();
        loader.setMainController(presenter);
        loader.onInit();
        when(presenter.onNextClicked()).thenAnswer(i -> loader.onNextClicked());
        load(video("automatic"), group(MediaGroup.TYPE_SUGGESTIONS, video("related")));
        RemoteApiBridge.playNext("actual-next");
        Video target = Playlist.instance().getNext();
        assertEquals(target.videoId, RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
        request(NanoHTTPD.Method.POST, "/api/player/next", 200);
        verify(presenter).onNextClicked();
        verify(presenter).onNewVideo(same(target));
    }

    @Test
    public void lateLoadedEventCannotClearNewRowsEvenForTheSameVideoId() throws Exception {
        Video previous = current;
        select(video(previous.videoId));
        load(video("new-next"), group(MediaGroup.TYPE_SUGGESTIONS, video("fresh")));
        controller.onVideoLoaded(previous);
        assertIds(RemoteApiBridge.getSuggestions(), "fresh");
        assertEquals("new-next", controller.peekNext().videoId);
        verify(service, times(1)).getMetadataObserve(anyString(), any(), anyInt(), any());
    }

    @Test
    public void homeAndPlaybackHaveIndependentSources() throws Exception {
        RemoteApiBridge.recordHomeRow(context, VideoGroup.from(group(MediaGroup.TYPE_HOME, video("home")), null, 0));
        load(video("next"), group(MediaGroup.TYPE_SUGGESTIONS, video("related")));
        assertIds(new JSONArray(request(NanoHTTPD.Method.GET, "/api/content/recommended", 200)), "home");
        assertIds(new JSONArray(request(NanoHTTPD.Method.GET, "/api/content/suggestions", 200)), "related");
        assertEquals("next", RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
        GeneralData.instance(context).setChildModeEnabled(true);
        assertIds(new JSONArray(request(NanoHTTPD.Method.GET, "/api/content/recommended", 200)));
    }

    @Test
    public void cardEditsInPlaceChangeRevisionAndKeepTheTvCardTitle() throws Exception {
        load(Video.from("one"), group(MediaGroup.TYPE_SUGGESTIONS, video("one")));
        Video card = rows.get(0).get(0);
        assertSame(card, controller.getNextPreview());
        verify(player).setNextTitle(same(card));
        long initial = RemoteApiBridge.getPlayerState().getLong("suggestions_generation");
        ReflectionHelpers.setField(card, "metadataTitle", "Full playback title");
        assertEquals(card.getTitle(), RemoteApiBridge.getSuggestions().getJSONObject(0).getString("title"));
        card.deArrowTitle = "Updated on TV";
        card.altCardImageUrl = "updated.jpg";
        JSONObject result = RemoteApiBridge.getSuggestions().getJSONObject(0);
        assertEquals(card.getTitle(), result.getString("title"));
        assertEquals(card.getCardImageUrl(), result.getString("thumbnail_url"));
        assertTrue(RemoteApiBridge.getPlayerState().getLong("suggestions_generation") > initial);
    }

    @Test
    public void queueMixSectionAndShuffleUseTheSameTargetAsTheTv() throws Exception {
        PlayerTweaksData tweaks = PlayerTweaksData.instance(context);
        boolean previous = tweaks.isSectionPlaylistEnabled();
        tweaks.setSectionPlaylistEnabled(true);
        try {
            Video sectionNext = video("section-next");
            VideoGroup home = VideoGroup.from(Arrays.asList(current, sectionNext));
            home.setType(MediaGroup.TYPE_HOME);
            load(video("automatic"), group(MediaGroup.TYPE_SUGGESTIONS, video("related")));
            assertNext("section-next");
            assertIds(RemoteApiBridge.getSuggestions(), "related");

            current.playlistId = "RDmix";
            Video mixNext = video("mix-next");
            mixNext.playlistId = current.playlistId;
            load(mixNext, group(MediaGroup.TYPE_SUGGESTIONS, current, video("related")));
            assertNext("mix-next");
            Playlist.instance().add(video("queued"));
            assertNext("queued");
            Playlist.instance().removeAllAfterCurrent();
            current.isShuffled = true;
            current.nextMediaItem = SimpleMediaItem.from(video("shuffled"));
            assertNext("shuffled");
            assertIds(RemoteApiBridge.getSuggestions(), "related");
        } finally {
            tweaks.setSectionPlaylistEnabled(previous);
        }
    }

    private void assertNext(String id) throws Exception {
        assertEquals(id, controller.peekNext().videoId);
        assertEquals(id, RemoteApiBridge.getPlayerState().getJSONObject("next_video").getString("video_id"));
        assertEquals(id, controller.getNext().videoId);
    }

    @Test
    public void sameSizeRowReplacementAndContinuationChangeGeneration() throws Exception {
        load(null, group(MediaGroup.TYPE_SUGGESTIONS, video("one")));
        long initial = RemoteApiBridge.getPlayerState().getLong("suggestions_generation");
        assertEquals(initial, RemoteApiBridge.getPlayerState().getLong("suggestions_generation"));
        load(null, group(MediaGroup.TYPE_SUGGESTIONS, video("two")));
        JSONObject replaced = RemoteApiBridge.getPlayerState();
        assertTrue(replaced.getLong("suggestions_generation") > initial);
        VideoGroup.from(rows.get(0), group(MediaGroup.TYPE_SUGGESTIONS, video("three")));
        assertIds(RemoteApiBridge.getSuggestions(), "two", "three");
        assertTrue(RemoteApiBridge.getPlayerState().getLong("suggestions_generation")
                > replaced.getLong("suggestions_generation"));
    }

    @Test
    public void noAdapterUsesLoadedRowsAndRespectsSuggestionControls() throws Exception {
        load(video("autoplay"), group(MediaGroup.TYPE_SUGGESTIONS, video("one"), video("two")));
        rows.clear();
        assertIds(RemoteApiBridge.getSuggestions(), "one", "two");
        PlayerTweaksData.instance(context).setSuggestionsDisabled(true);
        assertIds(RemoteApiBridge.getSuggestions());
        assertFalse(RemoteApiBridge.getPlayerState().has("next_video"));
        PlayerTweaksData.instance(context).setSuggestionsDisabled(false);
        GeneralData.instance(context).setChildModeEnabled(true);
        assertIds(RemoteApiBridge.getSuggestions());
    }

    @Test
    public void numericVideoIdIsNotInterpretedAsAnIndex() throws Exception {
        load(null, group(MediaGroup.TYPE_SUGGESTIONS, video("one"), video("00000000000")));
        request(NanoHTTPD.Method.POST, "/api/content/suggestions/00000000000", 200);
        verify(presenter).onSuggestionItemClicked(same(rows.get(0).get(1)));
    }

    @Test
    public void httpWorkerReadsPlayerOnlyOnMainThread() throws Exception {
        load(null, group(MediaGroup.TYPE_SUGGESTIONS, video("related")));
        when(player.isEngineInitialized()).thenAnswer(i -> {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            return true;
        });
        assertIds(onWorker(RemoteApiBridge::getSuggestions), "related");
    }

    @Test
    public void loopbackHttpAndWebSocketAgreeAcrossEqualSizeAutoplayChanges() throws Exception {
        load(video("next-one"), group(MediaGroup.TYPE_SUGGESTIONS, video("first")));
        server.start();
        try (Socket socket = new Socket("127.0.0.1", server.getListeningPort())) {
            socket.setSoTimeout(4000);
            InputStream input = socket.getInputStream();
            String upgrade = "GET /ws HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\n"
                    + "Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
            socket.getOutputStream().write(upgrade.getBytes(StandardCharsets.US_ASCII));
            StringBuilder headers = new StringBuilder();
            int ch;
            while ((ch = input.read()) != -1 && headers.length() < 4096) {
                headers.append((char) ch);
                if (headers.toString().endsWith("\r\n\r\n")) {
                    break;
                }
            }
            assertTrue(headers.toString(), headers.toString().startsWith("HTTP/1.1 101"));
            assertEquals("hello", new JSONObject(WebSocketFrame.read(input).getTextPayload()).getString("type"));
            JSONObject first = onWorker(() -> readSuggestionsEvent(input));
            assertEquals("current", first.getString("video_id"));
            assertEquals("next-one", first.getJSONObject("next_video").getString("video_id"));
            assertIds(onWorker(this::httpSuggestions), "first");

            select(video("other"));
            load(video("next-two"), group(MediaGroup.TYPE_SUGGESTIONS, video("second")));
            JSONObject second = onWorker(() -> readSuggestionsEvent(input));
            assertEquals("other", second.getString("video_id"));
            assertEquals(1, second.getInt("suggestions_count"));
            assertEquals("next-two", second.getJSONObject("next_video").getString("video_id"));
            assertTrue(second.getLong("suggestions_generation") > first.getLong("suggestions_generation"));
            assertIds(onWorker(this::httpSuggestions), "second");

            // Turning on pairing must invalidate an already-open anonymous socket.
            when(data.isAllowAllConnections()).thenReturn(false);
            WebSocketFrame closed = onWorker(() -> WebSocketFrame.read(input));
            assertEquals(WebSocketFrame.OpCode.Close, closed.getOpCode());
        } finally {
            server.stop();
        }
    }

    private JSONArray httpSuggestions() throws Exception {
        URL url = new URL("http://127.0.0.1:" + server.getListeningPort() + "/api/content/suggestions");
        HttpURLConnection request = (HttpURLConnection) url.openConnection();
        request.setReadTimeout(4000);
        request.setConnectTimeout(4000);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(request.getInputStream(), "UTF-8"))) {
            return new JSONArray(reader.readLine());
        } finally {
            request.disconnect();
        }
    }

    private JSONObject readSuggestionsEvent(InputStream input) throws Exception {
        for (int i = 0; i < 5; i++) {
            WebSocketFrame frame = WebSocketFrame.read(input);
            if (frame.getOpCode() == WebSocketFrame.OpCode.Text) {
                JSONObject message = new JSONObject(frame.getTextPayload());
                if ("suggestions_updated".equals(message.getString("type"))) {
                    return message.getJSONObject("data");
                }
            }
        }
        throw new AssertionError("No suggestions_updated event");
    }

    private static <T> T onWorker(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        new Thread(task).start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            try {
                return task.get(10, TimeUnit.MILLISECONDS);
            } catch (TimeoutException pending) {
                // Drain any UI reads requested by NanoHTTPD on Robolectric's paused looper.
            }
        }
        throw new AssertionError("HTTP worker timed out");
    }

    private String request(NanoHTTPD.Method method, String path, int expectedStatus) throws Exception {
        NanoHTTPD.IHTTPSession session = mock(NanoHTTPD.IHTTPSession.class);
        when(session.getUri()).thenReturn(path);
        when(session.getMethod()).thenReturn(method);
        when(session.getHeaders()).thenReturn(Collections.emptyMap());
        NanoHTTPD.Response response = server.serve(session);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.getData(), "UTF-8"))) {
            String content = reader.readLine();
            assertEquals(content, expectedStatus, response.getStatus().getRequestStatus());
            return content;
        }
    }

    static Video video(String id) {
        Video video = Video.from(id);
        video.title = "Title " + id;
        video.cardImageUrl = "card/" + id;
        return video;
    }

    static YouTubeMediaGroup group(int type, Video... videos) {
        YouTubeMediaGroup group = new YouTubeMediaGroup(type);
        List<MediaItem> items = new ArrayList<>();
        for (Video video : videos) {
            items.add(SimpleMediaItem.from(video));
        }
        group.setMediaItems(items);
        return group;
    }

    static void assertIds(JSONArray array, String... ids) throws Exception {
        assertEquals(array.toString(), ids.length, array.length());
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], array.getJSONObject(i).getString("video_id"));
        }
    }
}
