package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.data.ChapterItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.SearchPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.TrackSelectorUtil;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class RemoteApiBridge {
    private static PlaybackPresenter sPresenter;
    private static List<String> sLastSuggestionKey = Collections.emptyList();
    private static long sSuggestionsGeneration;

    // Bulk playlist-add caps: bound the blocking continuation loop so a huge playlist
    // can't tie up a NanoHTTPD worker thread indefinitely or flood the queue.
    private static final int MAX_PLAYLIST_CONTINUATIONS = 20;
    private static final int MAX_TOTAL_PLAYLIST_ITEMS = 500;

    // Mutated and read from NanoHTTPD request/WebSocket threads; volatile guarantees visibility.
    private static volatile int sZoomPercents = 100;
    private static volatile int sRotationAngle = 0;
    private static volatile boolean sFlipEnabled = false;
    private static volatile float sPreviousVolume = 1.0f;

    public static void init(PlaybackPresenter presenter) {
        sPresenter = presenter;
    }

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    // API commands arrive on NanoHTTPD worker threads, but ExoPlayer and the playback
    // controllers must only be touched from the main thread — calling them off-thread
    // makes commands like next/previous silently fail (or crash). All mutators post here.
    private static void runOnMainThread(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            sMainHandler.post(action);
        }
    }

    private interface Read<T> {
        T get();
    }

    // A state read must see the player, current video and queue at one point in time.
    // Never wait indefinitely for a paused/busy UI thread, or run timed-out work later.
    private static <T> T onMain(Read<T> read) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return read.get();
        }
        FutureTask<T> task = new FutureTask<>(read::get);
        if (!sMainHandler.post(task)) {
            throw new IllegalStateException("Player thread unavailable");
        }
        try {
            return task.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Player request interrupted", e);
        } catch (TimeoutException | ExecutionException e) {
            throw new IllegalStateException("Player request failed", e);
        } finally {
            task.cancel(false);
        }
    }

    private static PlaybackView getPlayer() {
        return sPresenter != null ? sPresenter.getPlayer() : null;
    }

    @FunctionalInterface
    private interface PlayerAction {
        void run(PlaybackView player);
    }

    // Most mutating commands share the same shape: hop to the main thread, grab the
    // player, and no-op if it's gone. This bundles that guard so call sites read as
    // just their payload. (getPlayer() != null also implies sPresenter != null.)
    private static void withPlayerOnMain(PlayerAction action) {
        runOnMainThread(() -> {
            PlaybackView player = getPlayer();
            if (player != null) {
                action.run(player);
            }
        });
    }

    /// Prefer the background image (high-res) over the card image (small grid thumb).
    private static String bestThumbnail(Video video) {
        if (!TextUtils.isEmpty(video.altCardImageUrl)) {
            return video.altCardImageUrl;
        }
        if (video.bgImageUrl != null && !video.bgImageUrl.isEmpty()) {
            return video.bgImageUrl;
        }
        return video.getCardImageUrl();
    }

    // ---- Player State ----

    public static JSONObject getPlayerState() {
        return onMain(RemoteApiBridge::getPlayerStateOnMain);
    }

    private static JSONObject getPlayerStateOnMain() {
        PlaybackView player = getPlayer();
        if (player == null || !player.isEngineInitialized()) {
            try {
                JSONObject state = new JSONObject();
                state.put("state", "idle");
                putSuggestionsState(state, null);
                Playlist playlist = Playlist.instance();
                state.put("queue_size", playlist.getAll().size());
                state.put("queue_index", playlist.getAll().indexOf(playlist.getCurrent()));
                state.put("queue_generation", playlist.getGeneration());
                return state;
            } catch (JSONException e) {
                return null;
            }
        }

        try {
            JSONObject state = new JSONObject();

            if (player.isPlaying()) {
                state.put("state", "playing");
            } else if (player.getPlayWhenReady()) {
                state.put("state", "buffering");
            } else if (player.containsMedia()) {
                state.put("state", "paused");
            } else {
                state.put("state", "idle");
            }

            Video video = sPresenter.getVideo();
            if (video != null) {
                JSONObject videoJson = videoToJson(video);
                videoJson.put("channel_id", video.channelId);
                // The player knows the real, resolved duration; prefer it over the card's.
                videoJson.put("duration_ms", player.getDurationMs());
                videoJson.put("is_shorts", video.isShorts);
                videoJson.put("playlist_id", video.getPlaylistId());
                videoJson.put("playlist_index", video.playlistIndex);
                state.put("video", videoJson);
            }

            state.put("position_ms", player.getPositionMs());
            state.put("duration_ms", player.getDurationMs());
            state.put("speed", player.getSpeed());
            state.put("pitch", player.getPitch());
            state.put("volume", getVolume());

            state.put("selected_tracks", selectedTracksJson(player));

            JSONObject videoTransform = new JSONObject();
            videoTransform.put("resize_mode", player.getResizeMode());
            videoTransform.put("zoom_percents", sZoomPercents);
            videoTransform.put("rotation_angle", sRotationAngle);
            videoTransform.put("flip_enabled", sFlipEnabled);
            state.put("video_transform", videoTransform);

            putSuggestionsState(state, video);

            Playlist playlist = Playlist.instance();
            state.put("queue_size", playlist.getAll().size());
            state.put("queue_index", playlist.getAll().indexOf(playlist.getCurrent()));
            state.put("queue_generation", playlist.getGeneration());

            return state;
        } catch (JSONException e) {
            return null;
        }
    }

    // ---- Transport Controls ----

    public static void handlePlay() {
        withPlayerOnMain(player -> player.setPlayWhenReady(true));
    }

    public static void handlePause() {
        withPlayerOnMain(player -> player.setPlayWhenReady(false));
    }

    public static void handleToggle() {
        withPlayerOnMain(player -> player.setPlayWhenReady(!player.getPlayWhenReady()));
    }

    public static JSONObject handleSeek(long positionMs) {
        withPlayerOnMain(player -> player.setPositionMs(positionMs));
        JSONObject result = new JSONObject();
        try {
            result.put("ok", true);
            result.put("position_ms", positionMs);
        } catch (JSONException e) {
            // JSON construction over constant keys can't fail.
        }
        return result;
    }

    // Rapid next/previous presses arrive before the new video's metadata loads,
    // making VideoLoaderController toast "Please wait while data is loading…".
    // Drop skips that land within the debounce window.
    private static volatile long sLastSkipMs;
    private static final long SKIP_DEBOUNCE_MS = 700;

    private static boolean skipDebounced() {
        long now = System.currentTimeMillis();
        if (now - sLastSkipMs < SKIP_DEBOUNCE_MS) {
            return true;
        }
        sLastSkipMs = now;
        return false;
    }

    public static void handleNext() {
        if (skipDebounced()) {
            return;
        }
        // The TV saves the current position and handles live edge / child mode here.
        withPlayerOnMain(player -> sPresenter.onNextClicked());
    }

    public static void handlePrevious() {
        if (skipDebounced()) {
            return;
        }
        withPlayerOnMain(player -> {
            VideoLoaderController controller = sPresenter.getController(VideoLoaderController.class);
            if (controller != null) {
                controller.loadPrevious();
            }
        });
    }

    public static void handleStop() {
        withPlayerOnMain(PlaybackView::finish);
    }

    public static void handleReload() {
        withPlayerOnMain(PlaybackView::reloadPlayback);
    }

    // ---- Speed / Volume / Pitch ----

    public static float getSpeed() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? player.getSpeed() : 1.0f;
        });
    }

    public static void setSpeed(float speed) {
        withPlayerOnMain(player -> player.setSpeed(speed));
    }

    public static float getVolume() {
        return onMain(() -> {
            // Report the user's intended volume (PlayerData), NOT player.getVolume():
            // VideoStateController multiplies the persisted value by the video's loudness
            // normalization on every load, so reading the effective value back and
            // persisting it again ratchets the volume lower on each video change.
            if (sPresenter != null && sPresenter.getContext() != null) {
                return PlayerData.instance(sPresenter.getContext()).getPlayerVolume();
            }
            PlaybackView player = getPlayer();
            return player != null ? player.getVolume() : 1.0f;
        });
    }

    public static void setVolume(float volume) {
        // Accept both the documented normalized form (0.10) and controller/UI
        // percent values (10). The persisted value is always ExoPlayer's 0..1
        // gain, matching the macOS "10/100" player-volume command.
        float normalized = volume > 1f ? volume / 100f : volume;

        // Clamp to 0..1 (the API contract). Persisting a value > 1.0 arms the
        // VolumeBooster (LoudnessEnhancer) on the next player init — its built-in
        // limiter audibly compresses/"sidechains" the output. 1.0 is the safe max.
        // Math.max/min also coerce a non-finite (NaN/Infinity) input to a sane bound.
        float clamped = Float.isNaN(normalized) ? 1f : Math.max(0f, Math.min(normalized, 1f));
        // Persist independently of the player: VideoStateController re-applies
        // PlayerData's volume on every video load, so without this the API value
        // reverts on the next video — even if no player is attached right now.
        runOnMainThread(() -> {
            PlaybackView player = getPlayer();
            if (player != null) {
                player.setVolume(clamped);
            }
            if (sPresenter != null && sPresenter.getContext() != null) {
                PlayerData.instance(sPresenter.getContext()).setPlayerVolume(clamped);
            }
        });
    }

    public static float getPitch() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? player.getPitch() : 1.0f;
        });
    }

    public static void setPitch(float pitch) {
        withPlayerOnMain(player -> player.setPitch(pitch));
    }

    // ---- Format Listing ----

    public static JSONArray getVideoFormats() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? formatListToJson(player.getVideoFormats()) : new JSONArray();
        });
    }

    public static JSONArray getAudioFormats() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? formatListToJson(player.getAudioFormats()) : new JSONArray();
        });
    }

    public static JSONArray getSubtitleFormats() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? formatListToJson(player.getSubtitleFormats()) : new JSONArray();
        });
    }

    public static JSONObject getSelectedTracks() {
        return onMain(RemoteApiBridge::getSelectedTracksOnMain);
    }

    private static JSONObject getSelectedTracksOnMain() {
        PlaybackView player = getPlayer();
        if (player == null) {
            return new JSONObject();
        }
        try {
            return selectedTracksJson(player);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static JSONObject selectedTracksJson(PlaybackView player) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("video", formatToJsonObject(player.getVideoFormat()));
        result.put("audio", formatToJsonObject(player.getAudioFormat()));
        result.put("subtitle", formatToJsonObject(player.getSubtitleFormat()));
        return result;
    }

    // ---- Format Selection ----

    public static void setVideoFormat(String formatId) {
        withPlayerOnMain(player -> setFormatById(player, player.getVideoFormats(), formatId));
    }

    public static void setAudioFormat(String formatId) {
        withPlayerOnMain(player -> setFormatById(player, player.getAudioFormats(), formatId));
    }

    public static void setSubtitleFormat(String formatId) {
        withPlayerOnMain(player -> {
            if (formatId == null || formatId.isEmpty()) {
                player.setFormat(FormatItem.SUBTITLE_NONE);
                return;
            }
            setFormatById(player, player.getSubtitleFormats(), formatId);
        });
    }

    // Find the format matching formatId in the given list and select it; no-op if absent.
    private static void setFormatById(PlaybackView player, List<FormatItem> formats, String formatId) {
        if (formatId == null) {
            return;
        }
        FormatItem item = findFormatById(formats, formatId);
        if (item != null) {
            player.setFormat(item);
        }
    }

    // ---- Video Transform ----

    public static int getResizeMode() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null ? player.getResizeMode() : 0;
        });
    }

    public static void setResizeMode(int mode) {
        withPlayerOnMain(player -> player.setResizeMode(mode));
    }

    public static int getZoom() {
        return sZoomPercents;
    }

    public static void setZoom(int zoom) {
        // Track the value even when no player is attached so getZoom() stays accurate.
        runOnMainThread(() -> {
            sZoomPercents = zoom;
            PlaybackView player = getPlayer();
            if (player != null) {
                player.setZoomPercents(zoom);
            }
        });
    }

    public static int getRotation() {
        return sRotationAngle;
    }

    public static void setRotation(int angle) {
        runOnMainThread(() -> {
            sRotationAngle = angle;
            PlaybackView player = getPlayer();
            if (player != null) {
                player.setRotationAngle(angle);
            }
        });
    }

    public static boolean getFlip() {
        return sFlipEnabled;
    }

    public static void setFlip(boolean enabled) {
        runOnMainThread(() -> {
            sFlipEnabled = enabled;
            PlaybackView player = getPlayer();
            if (player != null) {
                player.setVideoFlipEnabled(enabled);
            }
        });
    }

    private static void putSuggestionsState(JSONObject state, Video current) throws JSONException {
        UpNext suggestions = UpNext.read(sPresenter);
        // Compare immutable values. DeArrow can change visible titles or thumbnails
        // in place without replacing the Video objects or changing their IDs.
        List<String> key = new ArrayList<>(4 + suggestions.size() * 3);
        key.add(current != null ? current.videoId : null);
        key.add(suggestions.next != null ? suggestions.next.videoId : null);
        key.add(suggestions.next != null ? suggestions.next.getTitleFull() : null);
        key.add(suggestions.next != null ? bestThumbnail(suggestions.next) : null);
        for (Video card : suggestions.items()) {
            key.add(card.videoId);
            key.add(cardTitle(card));
            key.add(bestThumbnail(card));
        }
        if (!sLastSuggestionKey.equals(key)) {
            sLastSuggestionKey = key;
            sSuggestionsGeneration++;
        }
        state.put("suggestions_count", suggestions.size());
        state.put("suggestions_generation", sSuggestionsGeneration);
        if (suggestions.next != null) {
            state.put("next_video", videoToJson(suggestions.next));
        }
    }

    // ---- Content ----

    public static boolean openVideo(String url, String videoId, Long positionMs, String playlistId, Integer playlistIndex) {
        final String resolvedId = TextUtils.isEmpty(videoId) ? extractVideoIdFromUrl(url) : videoId;
        if (resolvedId == null || !resolvedId.matches("[A-Za-z0-9_-]{11}")) {
            return false;
        }
        // No explicit playlist id, but the url may carry one (?list=...) — resolve it.
        final String resolvedPlaylistId = (playlistId == null || playlistId.isEmpty()) && url != null
                ? extractPlaylistIdFromUrl(url) : playlistId;
        return onMain(() -> {
            if (sPresenter == null) {
                throw new IllegalStateException("Player not available");
            }
            Video video = Video.from(resolvedId);

            if (resolvedPlaylistId != null && !resolvedPlaylistId.isEmpty()) {
                video.remotePlaylistId = resolvedPlaylistId;
            }

            if (playlistIndex != null) {
                video.playlistIndex = playlistIndex;
            }

            if (positionMs != null) {
                video.pendingPosMs = positionMs;
            }

            video.isRemote = true;
            sPresenter.openVideo(video);
            return true;
        });
    }

    public static JSONArray getSuggestions() {
        return onMain(() -> {
            JSONArray result = new JSONArray();
            for (Video item : UpNext.read(sPresenter).items()) {
                try {
                    result.put(cardToJson(item));
                } catch (JSONException e) {
                    throw new IllegalStateException("Cannot encode suggestion", e);
                }
            }
            return result;
        });
    }

    public static JSONArray getChapters() {
        return onMain(RemoteApiBridge::getChaptersOnMain);
    }

    private static JSONArray getChaptersOnMain() {
        JSONArray result = new JSONArray();

        if (sPresenter == null) {
            return result;
        }

        SuggestionsController controller = sPresenter.getController(SuggestionsController.class);
        if (controller == null) {
            return result;
        }

        List<ChapterItem> chapters = controller.getChapters();
        if (chapters == null || chapters.isEmpty()) {
            return result;
        }

        // end_ms of each chapter = start of the next one; the last chapter ends at the
        // video duration (when the player can tell us — otherwise omit the field).
        PlaybackView player = getPlayer();
        long durationMs = player != null ? player.getDurationMs() : 0;

        for (int i = 0; i < chapters.size(); i++) {
            ChapterItem chapter = chapters.get(i);
            if (chapter == null) {
                continue;
            }
            try {
                JSONObject json = new JSONObject();
                json.put("title", chapter.getTitle());
                json.put("start_ms", chapter.getStartTimeMs());
                if (i + 1 < chapters.size() && chapters.get(i + 1) != null) {
                    json.put("end_ms", chapters.get(i + 1).getStartTimeMs());
                } else if (durationMs > 0) {
                    json.put("end_ms", durationMs);
                }
                String thumb = chapter.getCardImageUrl();
                if (thumb != null && !thumb.isEmpty()) {
                    json.put("thumbnail_url", thumb);
                }
                result.put(json);
            } catch (JSONException e) {
                // skip this chapter
            }
        }

        return result;
    }

    // ---- Recommended feed (YouTube Home) ----

    private static final HomeRecommendations sHome = new HomeRecommendations();
    private static final Object sHomeFetchLock = new Object();

    public static void recordHomeRow(Context context, VideoGroup row) {
        sHome.observe(context);
        sHome.recordRow(row);
    }

    public static void recordHomeContinuation(VideoGroup row) {
        sHome.recordContinuation(row);
    }

    /** Called on the HTTP worker. Only workers take this lock, never the TV's UI thread. */
    public static JSONArray getRecommended(Context context) {
        synchronized (sHomeFetchLock) {
            long revision = onMain(() -> {
                sHome.observe(context);
                return sHome.revision();
            });
            JSONArray cached = onMain(() -> sHome.cached(context));
            if (cached != null) {
                return cached;
            }

            // getRecommended() in MediaServiceCore only returns row zero. getHome()
            // resolves nested shelves and lets us skip empty and non-video rows.
            List<MediaGroup> groups;
            try {
                groups = YouTubeServiceManager.instance().getContentService().getHome();
            } catch (RuntimeException e) {
                Log.e("RemoteApiBridge", "Home recommendations failed: %s", e.getMessage());
                throw new IllegalStateException("Home recommendations unavailable", e);
            }
            if (groups == null) {
                throw new IllegalStateException("Home recommendations unavailable");
            }
            return onMain(() -> sHome.accept(context, revision, groups));
        }
    }

    public static boolean playSuggestionById(String videoId) {
        return onMain(() -> {
            if (sPresenter == null || videoId == null) {
                return false;
            }
            UpNext suggestions = UpNext.read(sPresenter);
            Video item = suggestions.get(videoId);
            if (item != null) {
                return playSuggestion(item);
            }
            if (suggestions.next != null && videoId.equals(suggestions.next.videoId)) {
                return playSuggestion(suggestions.next);
            }
            // An ID is still unambiguous if the client fetched a previous list.
            Video video = Video.from(videoId);
            video.isRemote = true;
            sPresenter.openVideo(video);
            return true;
        });
    }

    public static boolean playSuggestion(int index) {
        return onMain(() -> playSuggestion(UpNext.read(sPresenter).get(index)));
    }

    private static boolean playSuggestion(Video item) {
        if (item == null) {
            return false;
        }
        item.pendingPosMs = 0;
        // Use the TV click path: save the current position and retain queue/playlist context.
        sPresenter.onSuggestionItemClicked(item);
        return true;
    }

    // ---- Subtitles ----

    public static void toggleSubtitles() {
        withPlayerOnMain(player -> player.showSubtitles(!isSubtitleButtonOn(player)));
    }

    /** Deterministically enable or disable subtitles (closed captions). */
    public static void setSubtitlesEnabled(boolean enabled) {
        withPlayerOnMain(player -> player.showSubtitles(enabled));
    }

    public static boolean areSubtitlesOn() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null && isSubtitleButtonOn(player);
        });
    }

    private static boolean isSubtitleButtonOn(PlaybackView player) {
        return player.getButtonState(
                com.liskovsoft.smartyoutubetv2.common.R.id.lb_control_closed_captioning)
                == PlayerUI.BUTTON_ON;
    }

    // ---- Mute / Unmute ----

    public static void toggleMute() {
        withPlayerOnMain(player -> {
            boolean isMuted = player.getVolume() == 0f;
            if (isMuted && sPreviousVolume > 0f) {
                player.setVolume(sPreviousVolume);
            } else {
                sPreviousVolume = player.getVolume();
                player.setVolume(0f);
            }
        });
    }

    public static boolean isMuted() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null && player.getVolume() == 0f;
        });
    }

    // ---- Picture-in-Picture ----

    /**
     * Toggle Picture-in-Picture: enter if the player is in fullscreen, exit (back to
     * fullscreen) if it's already in PIP. Entering mirrors PlayerUIController.onPipClicked();
     * exiting unblocks the engine and brings the player view back to the foreground via
     * ViewManager.movePlayerToForeground() — the app's own "surface the player" path,
     * which expands it out of the PIP window.
     */
    public static void togglePip() {
        withPlayerOnMain(player -> {
            if (player.isInPIPMode()) {
                player.blockEngine(false);
                Context context = sPresenter.getContext();
                if (context != null) {
                    ViewManager.instance(context).movePlayerToForeground();
                }
            } else {
                player.showOverlay(false);
                player.blockEngine(true);
                player.finish();
            }
        });
    }

    public static boolean isPipActive() {
        return onMain(() -> {
            PlaybackView player = getPlayer();
            return player != null && player.isInPIPMode();
        });
    }

    // ---- Search ----

    public static void search(String query) {
        runOnMainThread(() -> {
            if (sPresenter == null || query == null || query.isEmpty()) {
                return;
            }

            Context context = sPresenter.getContext();
            if (context == null) {
                return;
            }

            SearchPresenter.instance(context).startPlay(query);
        });
    }

    /**
     * Fetch YouTube search results WITHOUT starting playback — unlike search(),
     * which plays the first hit. Blocking network call (same synchronous style
     * as getRecommended()); must be invoked from a worker thread (NanoHTTPD
     * request threads are fine). Items match the /api/content/suggestions shape.
     */
    public static JSONArray searchResults(String query, int limit) {
        JSONArray result = new JSONArray();
        if (query == null || query.isEmpty()) {
            return result;
        }

        try {
            List<MediaGroup> groups = YouTubeServiceManager.instance().getContentService().getSearch(query);
            if (groups != null) {
                for (MediaGroup group : groups) {
                    if (group == null || group.getMediaItems() == null) {
                        continue;
                    }
                    for (MediaItem item : group.getMediaItems()) {
                        if (result.length() >= limit) {
                            return result;
                        }
                        if (item.getVideoId() == null) {
                            continue;
                        }
                        result.put(mediaItemToJson(item));
                    }
                }
            }
        } catch (Exception e) {
            // Network/parse failure — return whatever we collected (possibly empty).
        }

        return result;
    }

    // ---- Queue Management ----

    public static JSONArray getQueue() {
        return onMain(RemoteApiBridge::getQueueOnMain);
    }

    private static JSONArray getQueueOnMain() {
        Playlist playlist = Playlist.instance();
        List<Video> all = playlist.getAll();
        Video current = playlist.getCurrent();

        JSONArray result = new JSONArray();
        for (int i = 0; i < all.size(); i++) {
            Video video = all.get(i);
            try {
                JSONObject item = videoToJson(video);
                item.put("index", i);
                item.put("is_current", video.equals(current));
                result.put(item);
            } catch (JSONException e) {
                // skip
            }
        }
        return result;
    }

    private static void editQueue(Runnable action) {
        runOnMainThread(() -> {
            action.run();
            if (getPlayer() != null) {
                SuggestionsController controller = sPresenter.getController(SuggestionsController.class);
                if (controller != null) {
                    controller.refreshNextTitle();
                }
            }
        });
    }

    private static Playlist queueForInsertion() {
        Playlist playlist = Playlist.instance();
        // A clear during playback drops the cursor. Anchor new entries to the
        // playing video so the very first "play next" can actually be reached.
        PlaybackView player = getPlayer();
        if (playlist.getCurrent() == null && player != null && player.isEngineInitialized()) {
            playlist.setCurrent(sPresenter.getVideo());
        }
        return playlist;
    }

    private static void enqueue(String videoId, boolean next) {
        if (TextUtils.isEmpty(videoId)) {
            return;
        }
        editQueue(() -> {
            Playlist playlist = queueForInsertion();
            if (playlist.getCurrent() != null && videoId.equals(playlist.getCurrent().videoId)) {
                return;
            }
            Video card = UpNext.read(sPresenter).get(videoId);
            Video video = card != null ? card.copyForQueue() : Video.from(videoId);
            video.isRemote = true;
            if (next) {
                playlist.next(video);
            } else {
                playlist.add(video);
            }
        });
    }

    public static void addToQueue(String videoId) {
        enqueue(videoId, false);
    }

    public static void playNext(String videoId) {
        enqueue(videoId, true);
    }

    public static void removeFromQueue(String videoId) {
        editQueue(() -> {
            if (TextUtils.isEmpty(videoId)) {
                return;
            }
            Playlist playlist = Playlist.instance();
            for (Video video : playlist.getAll()) {
                if (videoId.equals(video.videoId)) {
                    playlist.remove(video);
                    break;
                }
            }
        });
    }

    public static void clearQueue() {
        editQueue(() -> Playlist.instance().clear());
    }

    public static void shuffleQueue() {
        editQueue(() -> Playlist.instance().shuffle());
    }

    public static void moveQueueItem(int from, int to) {
        editQueue(() -> Playlist.instance().move(from, to));
    }

    /**
     * Bulk-add a whole playlist to the queue. The playlist's items are fetched
     * synchronously (blocking continuation paging like getRecommended()), so this
     * MUST be called from a worker thread (NanoHTTPD request threads are fine).
     * Only the final Playlist mutation + optional auto-start hops to the main thread.
     */
    public static void addPlaylistToQueue(String playlistId, boolean shuffle) {
        if (playlistId == null || playlistId.isEmpty()) {
            return;
        }

        final List<Video> videos = new ArrayList<>();
        try {
            MediaGroup playlistGroup = resolvePlaylistGroup(playlistId);
            List<MediaItem> items = loadAllPlaylistItems(playlistGroup);
            if (items != null) {
                for (MediaItem item : items) {
                    if (item.getVideoId() == null) {
                        continue;
                    }
                    Video video = Video.from(item);
                    video.isRemote = true;
                    videos.add(video);
                }
            }
        } catch (Exception e) {
            // Network/parse failure — swallow and return (matches getRecommended()).
            return;
        }

        if (videos.isEmpty()) {
            return;
        }

        editQueue(() -> {
            Playlist playlist = queueForInsertion();
            for (Video video : videos) {
                playlist.add(video);
            }
            if (shuffle) {
                playlist.shuffle();
            }

            // Nothing is playing yet — start the first item so the bulk add is audible.
            PlaybackView player = getPlayer();
            if (sPresenter != null && (player == null || !player.containsMedia())) {
                Video current = playlist.getCurrent();
                if (current == null && !playlist.getAll().isEmpty()) {
                    current = playlist.getAll().get(0);
                    playlist.setCurrent(current);
                }
                if (current != null) {
                    current.isRemote = true;
                    sPresenter.openVideo(current);
                }
            }
        });
    }

    /**
     * Resolve a playlist id to its MediaGroup. The playlist row is the first
     * suggestion row in the playlist's metadata that actually has media items.
     * Uses the blocking MediaItemService.getMetadata(...) overload to stay
     * consistent with getRecommended()'s synchronous worker-thread style.
     */
    private static MediaGroup resolvePlaylistGroup(String playlistId) {
        MediaItemMetadata metadata = YouTubeServiceManager.instance()
                .getMediaItemService().getMetadata(null, playlistId, 0, null);
        if (metadata == null || metadata.getSuggestions() == null) {
            return null;
        }
        for (MediaGroup group : metadata.getSuggestions()) {
            List<MediaItem> mediaItems = group.getMediaItems();
            if (mediaItems != null && !mediaItems.isEmpty()) {
                return group;
            }
        }
        return null;
    }

    /**
     * Page through a playlist's continuations (blocking) up to the configured caps,
     * collecting all of its MediaItems.
     */
    private static List<MediaItem> loadAllPlaylistItems(MediaGroup playlistGroup) {
        if (playlistGroup == null) {
            return null;
        }
        List<MediaItem> allItems = new ArrayList<>();
        List<MediaItem> firstItems = playlistGroup.getMediaItems();
        if (firstItems != null) {
            allItems.addAll(firstItems);
        }
        MediaGroup currentGroup = playlistGroup;
        ContentService contentService = YouTubeServiceManager.instance().getContentService();
        for (int i = 0; i < MAX_PLAYLIST_CONTINUATIONS && allItems.size() < MAX_TOTAL_PLAYLIST_ITEMS; i++) {
            try {
                String nextPageKey = currentGroup.getNextPageKey();
                if (nextPageKey == null || nextPageKey.isEmpty()) {
                    break;
                }
                MediaGroup nextGroup = contentService.continueGroup(currentGroup);
                if (nextGroup == null || nextGroup.isEmpty()) {
                    break;
                }
                List<MediaItem> nextItems = nextGroup.getMediaItems();
                if (nextItems != null) {
                    int remaining = MAX_TOTAL_PLAYLIST_ITEMS - allItems.size();
                    if (nextItems.size() > remaining) {
                        allItems.addAll(nextItems.subList(0, remaining));
                        break;
                    }
                    allItems.addAll(nextItems);
                }
                currentGroup = nextGroup;
            } catch (Exception e) {
                break;
            }
        }
        return allItems;
    }

    // ---- System Control ----

    public static void dpad(String key) {
        runOnMainThread(() -> {
            int keyCode;

            switch (key) {
                case "up":
                    keyCode = KeyEvent.KEYCODE_DPAD_UP;
                    break;
                case "down":
                    keyCode = KeyEvent.KEYCODE_DPAD_DOWN;
                    break;
                case "left":
                    keyCode = KeyEvent.KEYCODE_DPAD_LEFT;
                    break;
                case "right":
                    keyCode = KeyEvent.KEYCODE_DPAD_RIGHT;
                    break;
                case "enter":
                    keyCode = KeyEvent.KEYCODE_DPAD_CENTER;
                    break;
                case "back":
                    keyCode = KeyEvent.KEYCODE_BACK;
                    break;
                default:
                    return;
            }

            // Each press is a clean ACTION_DOWN + ACTION_UP. Focus navigation happens on the
            // DOWN (see Utils.sendKey); the UP completes clicks for DPAD_CENTER/ENTER.
            Utils.sendKey(keyCode);
        });
    }

    public static void voice(String action) {
        runOnMainThread(() -> {
            if (sPresenter == null) {
                return;
            }

            Context context = sPresenter.getContext();
            if (context == null) {
                return;
            }

            SearchPresenter searchPresenter = SearchPresenter.instance(context);

            if ("start".equals(action)) {
                searchPresenter.startVoice();
            } else if ("stop".equals(action)) {
                searchPresenter.forceFinish();
            }
        });
    }

    // ---- Helpers ----

    // The fields shared by every video-list endpoint (suggestions, queue, player
    // state). Callers add their own extras (index/is_current, channel_id, …).
    private static String cardTitle(Video video) {
        // The card presenter prefers the original title (or the DeArrow replacement).
        return !TextUtils.isEmpty(video.getTitle()) ? video.getTitle() : video.getTitleFull();
    }

    static JSONObject cardToJson(Video video) throws JSONException {
        return videoToJson(video, cardTitle(video));
    }

    private static JSONObject videoToJson(Video video) throws JSONException {
        // Bare-ID playback may only have a metadata title.
        return videoToJson(video, video.getTitleFull());
    }

    private static JSONObject videoToJson(Video video, String title) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("video_id", video.videoId);
        json.put("title", title);
        json.put("author", video.getAuthor());
        json.put("thumbnail_url", bestThumbnail(video));
        json.put("duration_ms", video.getDurationMs());
        json.put("is_live", video.isLive);
        return json;
    }

    // YouTube-API MediaItem → the same wire shape as videoToJson(), used by the
    // search results. Author falls back to the second title.
    private static JSONObject mediaItemToJson(MediaItem item) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("video_id", item.getVideoId());
        json.put("title", item.getTitle());
        json.put("author", item.getAuthor() != null ? item.getAuthor()
                : (item.getSecondTitle() != null ? item.getSecondTitle().toString() : null));
        String thumb = item.getBackgroundImageUrl() != null
                ? item.getBackgroundImageUrl() : item.getCardImageUrl();
        json.put("thumbnail_url", thumb);
        json.put("duration_ms", item.getDurationMs());
        json.put("is_live", item.isLive());
        return json;
    }

    private static JSONArray formatListToJson(List<FormatItem> formats) {
        JSONArray array = new JSONArray();
        if (formats == null) {
            return array;
        }

        for (FormatItem format : formats) {
            JSONObject json = formatToJsonObject(format);
            if (json != null) {
                array.put(json);
            }
        }

        return array;
    }

    private static JSONObject formatToJsonObject(FormatItem format) {
        if (format == null) {
            return null;
        }

        try {
            JSONObject json = new JSONObject();
            json.put("format_id", format.getFormatId());
            json.put("width", format.getWidth());
            json.put("height", format.getHeight());
            json.put("frame_rate", format.getFrameRate());
            json.put("label", format.getTitle() != null ? format.getTitle().toString() : "");
            json.put("is_selected", format.isSelected());

            MediaTrack track = format.getTrack();
            if (track != null && track.format != null) {
                json.put("codec", TrackSelectorUtil.extractCodec(track.format));
                json.put("bitrate", track.format.bitrate);
            }

            json.put("language", format.getLanguage() != null ? format.getLanguage() : "");

            return json;
        } catch (JSONException e) {
            return null;
        }
    }

    private static FormatItem findFormatById(List<FormatItem> formats, String formatId) {
        if (formats == null || formatId == null) {
            return null;
        }

        for (FormatItem item : formats) {
            if (formatId.equals(item.getFormatId())) {
                return item;
            }
        }

        return null;
    }

    private static String extractVideoIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }

        Uri uri;
        try {
            uri = Uri.parse(url);
        } catch (Exception e) {
            return null;
        }

        if (uri == null || !uri.isHierarchical()) {
            return null;
        }

        String videoId = uri.getQueryParameter("v");

        if (videoId == null) {
            String host = uri.getHost();
            if (host != null && (host.contains("youtu.be") || host.contains("youtube-nocookie.com"))) {
                videoId = uri.getLastPathSegment();
            }
        }

        if (videoId == null) {
            String path = uri.getPath();
            if (path != null && path.contains("/embed/")) {
                int embedIdx = path.indexOf("/embed/") + "/embed/".length();
                if (embedIdx < path.length()) {
                    videoId = path.substring(embedIdx);
                    int slashIdx = videoId.indexOf('/');
                    if (slashIdx > 0) {
                        videoId = videoId.substring(0, slashIdx);
                    }
                }
            }
        }

        if (videoId == null) {
            videoId = uri.getLastPathSegment();
        }

        if (videoId != null && videoId.length() == 11) {
            return videoId;
        }

        return null;
    }

    static String extractPlaylistIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }

        Uri uri;
        try {
            uri = Uri.parse(url);
        } catch (Exception e) {
            return null;
        }

        if (uri == null || !uri.isHierarchical()) {
            return null;
        }

        String playlistId = uri.getQueryParameter("list");
        if (playlistId == null || playlistId.isEmpty()) {
            return null;
        }
        return playlistId;
    }
}
