package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.text.TextUtils;
import android.util.Pair;

import androidx.core.content.ContextCompat;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.ChapterItem;
import com.liskovsoft.mediaserviceinterfaces.data.DislikeData;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.SeekBarSegment;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.BrowseProcessorManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import io.reactivex.Observable;
import io.reactivex.disposables.Disposable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class SuggestionsController extends BasePlayerController {
    private static final String TAG = SuggestionsController.class.getSimpleName();
    private final List<Disposable> mActions = new ArrayList<>();
    private MediaItemService mMediaItemService;
    private ContentService mContentService;
    private BrowseProcessorManager mBrowseProcessor;
    private Video mNextSectionVideo;
    private int mFocusCount;
    private int mNextRetryCount;
    private List<ChapterItem> mChapters;
    // Keep the actual metadata rows separate from the UI's chapter, queue and section rows.
    // Continuations append to these same groups. Only access them on the player thread.
    private final Set<VideoGroup> mRelatedGroups = new LinkedHashSet<>();
    private MediaItemMetadata mDeferredSuggestions;
    private final Runnable mChapterHandler = this::startChapterNotificationServiceIfNeededInt;
    private static final int MAX_PLAYLIST_CONTINUATIONS = 20;
    private static final int CHAPTER_NOTIFICATION_Id = 565;

    private interface OnVideoGroup {
        void onVideoGroup(VideoGroup group);
    }

    private interface OnMetadata {
        void onMetadata(MediaItemMetadata metadata);
    }

    @Override
    public void onInit() {
        mBrowseProcessor = new BrowseProcessorManager(getContext(), PlaybackPresenter.instance(getContext())::syncItem);
        mMediaItemService = YouTubeServiceManager.instance().getMediaItemService();
        mContentService = YouTubeServiceManager.instance().getContentService();
    }

    @Override
    public void onNewVideo(Video video) {
        // Remote control fix. Slow network fix. Suggestions may still be loading.
        // This could lead to changing current video info (title, id etc) to wrong one.
        clearVideo();
        if (getPlayer() != null) {
            getPlayer().setNextTitle(null);
        }
    }

    /**
     * Improve video load time by running a fetch after load event
     */
    @Override
    public void onVideoLoaded(Video item) {
        loadSuggestions(item);
    }

    // Could make negative impact on the video load time.
    //@Override
    //public void onSourceChanged(Video item) {
    //    loadSuggestions(item);
    //}

    @Override
    public void onEngineReleased() {
        clearVideo();
    }

    @Override
    public void onFinish() {
        clearVideo();
    }

    @Override
    public void onScrollEnd(Video item) {
        if (item == null) {
            Log.e(TAG, "Can't scroll. Video is null.");
            return;
        }

        VideoGroup group = item.getGroup();

        continueGroup(group);
    }

    @Override
    public void onSuggestionItemClicked(Video item) {
        markAsQueueIfNeeded(item);
    }

    @Override
    public void onControlsShown(boolean shown) {
        if (shown) {
            focusCurrentChapter();
        } else if (mDeferredSuggestions != null && getVideo() != null && getPlayer() != null) {
            // Autoplay left the previous rows open while the user was browsing. Refresh
            // them from the loaded metadata as soon as focus leaves the overlay.
            appendSuggestions(getVideo(), mDeferredSuggestions, true);
        } else {
            startChapterNotificationServiceIfNeeded();
        }
    }

    @Override
    public void onSeekEnd() {
        if (getPlayer() == null) {
            return;
        }

        if (getPlayer().isControlsShown()) {
            focusCurrentChapter();
        } else {
            startChapterNotificationServiceIfNeeded();
        }
    }

    @Override
    public void onSeekPositionChanged(long positionMs) {
        if (getPlayer() != null && getPlayer().isControlsShown()) {
            updateSeekPreviewTitle(positionMs);
        }
    }

    public void onNextChapter() {
        if (getPlayer() == null) {
            return;
        }

        ChapterItem nextChapter = getNextChapter();
        getPlayer().setPositionMs(nextChapter != null ? nextChapter.getStartTimeMs() : getPlayer().getDurationMs());
        if (nextChapter != null) {
            MessageHelpers.showMessage(getContext(), nextChapter.getTitle());
        }
    }

    @Override
    public void onTickle() {
        updateLiveDescription();
    }

    private void updateLiveDescription() {
        if (getPlayer() == null || !getPlayer().isPlaying()) {
            return;
        }

        Video video = getVideo();

        if (video == null || !video.isLive || RxHelper.isAnyActionRunning(mActions)) {
            return;
        }

        loadMetadata(video, metadata -> {
            if (getVideo() == video) {
                syncCurrentVideo(metadata, video);
                refreshNextTitle();
            }
        });
    }

    private void continueGroup(VideoGroup group) {
        continueGroup(group, null, true);
    }

    private void continueGroup(VideoGroup group, boolean showLoading) {
        continueGroup(group, null, showLoading);
    }

    private void continueGroup(VideoGroup group, OnVideoGroup callback, boolean showLoading) {
        if (getPlayer() == null || group == null) {
            Log.e(TAG, "Can't continue group. The group is null.");
            return;
        }

        Log.d(TAG, "continueGroup: start continue group: " + group.getTitle());

        if (showLoading) {
            getPlayer().showProgressBar(true);
        }

        MediaGroup mediaGroup = group.getMediaGroup();

        Video current = getVideo();
        Disposable continueAction = mContentService.continueGroupObserve(mediaGroup)
                .subscribe(
                        continueMediaGroup -> {
                            if (getPlayer() == null || current != getVideo()) {
                                return;
                            }
                            getPlayer().showProgressBar(false);

                            VideoGroup videoGroup = VideoGroup.from(group, continueMediaGroup);
                            getPlayer().updateSuggestions(videoGroup);
                            mBrowseProcessor.process(videoGroup);

                            mergeUserAndRemoteQueue(videoGroup);
                            if (current != null && current.isRemote && current.nextMediaItem == null) {
                                refreshNextTitle();
                            }

                            if (callback != null) {
                                callback.onVideoGroup(videoGroup);
                            } else {
                                continueGroupIfNeeded(videoGroup);
                            }
                        },
                        error -> {
                            Log.e(TAG, "continueGroup error: %s", error.getMessage());
                            if (getPlayer() != null) {
                                getPlayer().showProgressBar(false);
                            }
                        },
                        () -> {
                            if (getPlayer() != null) {
                                getPlayer().showProgressBar(false);
                            }
                        }
                );

        mActions.add(continueAction);
    }

    private void syncCurrentVideo(MediaItemMetadata mediaItemMetadata, Video video) {
        if (getPlayer() == null) {
            return;
        }

        video.sync(mediaItemMetadata);
        getPlayer().setVideo(video);
        appendDislikes(video);
    }

    public void loadSuggestions(Video video) {
        if (video == null || video != getVideo() || isEmbedPlayer()) {
            return;
        }

        clearSuggestionsIfNeeded(video);
        loadMetadata(video, metadata -> updateSuggestions(metadata, video));
    }

    private void loadMetadata(Video video, OnMetadata callback) {
        disposeActions();

        if (video == null) {
            Log.e(TAG, "loadSuggestions: video is null");
            return;
        }

        Observable<MediaItemMetadata> observable;

        // NOTE: Load suggestions from mediaItem isn't robust. Because playlistId may be initialized from RemoteControlManager.
        // Video might be loaded from Channels section (has playlistParams)
        observable = mMediaItemService.getMetadataObserve(video.videoId, video.getPlaylistId(), video.playlistIndex, video.playlistParams);

        Disposable metadataAction = observable
                .subscribe(
                        callback::onMetadata,
                        error -> {
                            // Usual errors here is something with title parsing
                            String message = error.getMessage();
                            Log.e(TAG, "loadSuggestions error: %s", message);
                            if (!Helpers.containsAny(message, RxHelper.NULL_RESULT)) {
                                MessageHelpers.showLongMessage(getContext(), "loadSuggestions error: %s", message);
                            }
                            error.printStackTrace();
                        }
                );

        mActions.add(metadataAction);
    }

    public Video getNext() {
        return resolveNext(true);
    }

    /** Inspect the same target as loadNext() without marking a queued video as selected. */
    public Video peekNext() {
        return resolveNext(false);
    }

    private Video resolveNext(boolean selecting) {
        if (getPlayer() == null || getVideo() == null) {
            return null;
        }

        Video result = null;
        Video next = Playlist.instance().getNext();

        if (next != null) {
            if (selecting) {
                next.fromQueue = true;
            }
            result = next;
        } else if (!getVideo().isShuffled &&
                Helpers.startsWith(getVideo().getPlaylistId(), "RD") &&
                getVideo().hasNextPlaylist()) {
            result = Video.from(getVideo().nextMediaItem);
        } else if (mNextSectionVideo != null && !getVideo().isShuffled) {
            result = mNextSectionVideo;
        } else if (getVideo().nextMediaItem != null) {
            result = Video.from(getVideo().nextMediaItem);
        } else if (getVideo().isRemote) {
            // YouTube sometimes omits autoplay at the end of a cast queue. The
            // first related shelf can be at any index, and may contain hidden cards.
            for (Video card : getRelatedVideos()) {
                if (card.isPlayableCard() && !card.videoId.equals(getVideo().videoId)) {
                    return card;
                }
            }
        }

        return result;
    }

    public Video getPrevious() {
        if (getPlayer() == null || getVideo() == null) {
            return null;
        }

        Video result = getPreviousFromGroup(getVideo());

        if (result == null) {
            Video previous = Playlist.instance().getPrevious();

            if (previous != null) {
                previous.fromQueue = true;
                result = previous;
            }
        }

        return result;
    }

    private Video getPreviousFromGroup(Video current) {
        Video result = null;

        if (current != null) {
            VideoGroup group = current.getGroup();

            if (group != null && !group.isEmpty()) {
                Video previous = null;

                for (Video item : group.getVideos()) {
                    if (item.equals(current)) {
                        result = previous;
                        break;
                    }

                    if (item.hasVideo() && !item.isUpcoming) {
                        previous = item;
                    }
                }
            }
        }

        return result;
    }

    private void clearSuggestionsIfNeeded(Video video) {
        if (video == null || getPlayer() == null) {
            return;
        }

        // Frees a lot of memory
        if (video.isRemote || !getPlayer().isSuggestionsShown()) {
            getPlayer().clearSuggestions();
        }
    }

    /** The label and remote state share the same visibility rules as the TV rows. */
    public Video getNextPreview() {
        Video next = peekNext();
        if (next == null || !next.isPlayableCard() || next.videoId.equals(getVideo().videoId)) {
            return null;
        }
        if (!areSuggestionsEnabled() && next != Playlist.instance().getNext() && !getVideo().hasNextPlaylist()) {
            return null;
        }
        if (TextUtils.isEmpty(next.getTitleFull())) {
            for (Video card : getRelatedVideos()) {
                if (next.videoId.equals(card.videoId) && !TextUtils.isEmpty(card.getTitleFull())) {
                    return card;
                }
            }
        }
        return next;
    }

    public void refreshNextTitle() {
        if (getPlayer() != null) {
            getPlayer().setNextTitle(getNextPreview());
        }
    }

    /** The TV grid can split or merge rows. Follow the final adapter order, matching
     * by source group identity so a Home card also present in a related row survives. */
    public List<Video> getRelatedVideos() {
        if (mRelatedGroups.isEmpty() || getPlayer() == null || getVideo() == null
                || (!areSuggestionsEnabled() && !getVideo().hasPlaylist())) {
            return Collections.emptyList();
        }
        List<Video> result = new ArrayList<>();
        if (mDeferredSuggestions == null && !getPlayer().isSuggestionsEmpty()) {
            List<Video> row;
            for (int i = 0; (row = getPlayer().getSuggestionRow(i)) != null; i++) {
                for (Video item : row) {
                    if (item != null && mRelatedGroups.contains(item.getGroup())) {
                        result.add(item);
                    }
                }
            }
        } else {
            // No adapter yet, or it still belongs to the previous video.
            for (VideoGroup group : mRelatedGroups) {
                result.addAll(group.getVideos());
            }
        }
        return result;
    }

    private boolean areSuggestionsEnabled() {
        return !getGeneralData().isChildModeEnabled() && !getPlayerTweaksData().isSuggestionsDisabled();
    }

    private void updateSuggestions(MediaItemMetadata mediaItemMetadata, Video video) {
        // Metadata can finish after a skip, even when both videos have the same ID.
        if (getPlayer() == null || video == null || video != getVideo()) {
            return;
        }

        syncCurrentVideo(mediaItemMetadata, video);
        appendSuggestions(video, mediaItemMetadata, video.isRemote || !getPlayer().isSuggestionsShown());
        callListener(mediaItemMetadata);
    }

    private void appendSuggestions(Video video, MediaItemMetadata mediaItemMetadata, boolean updatePlayer) {
        // The TV can intentionally keep the old overlay open during autoplay. The remote
        // still needs the new video's metadata and must never read the old adapter.
        mDeferredSuggestions = updatePlayer ? null : mediaItemMetadata;
        mRelatedGroups.clear();
        mChapters = mediaItemMetadata.getChapters();

        List<MediaGroup> suggestions = mediaItemMetadata.getSuggestions();
        boolean remoteQueue = video.isRemote && video.remotePlaylistId != null
                && suggestions != null && !suggestions.isEmpty() && isPlaylistRow(video, suggestions.get(0));
        if (updatePlayer) {
            getPlayer().clearSuggestions();
            appendChaptersIfNeeded();
            if (remoteQueue) {
                appendRemoteQueueIfNeeded(video, VideoGroup.from(suggestions.get(0)));
            } else {
                appendPlaybackQueueIfNeeded();
            }
            appendSectionPlaylistIfNeeded(video);
        }

        if (suggestions == null) {
            refreshNextTitle();
            Log.e(TAG, "loadSuggestions: Can't obtain suggestions for video: " + video.getTitle());
            return;
        }

        // Skip a remote playlist by index. The metadata can be cached or read-only.
        int start = remoteQueue ? 1 : 0;
        int end = areSuggestionsEnabled() ? suggestions.size() : Math.min(suggestions.size(), video.hasPlaylist() ? 1 : 0);
        for (int i = start; i < end; i++) {
            MediaGroup group = suggestions.get(i);
            if (group == null || group.isEmpty()) {
                continue;
            }

            // The section playlist is already displayed above the related rows.
            if (i == start && video.isSectionPlaylistEnabled(getContext()) && video.belongsToSamePlaylistGroup()
                    && isPlaylistRow(video, group)) {
                continue;
            }

            VideoGroup videoGroup = VideoGroup.from(group);
            mRelatedGroups.add(videoGroup);
            if (!updatePlayer) {
                continue;
            }

            if (TextUtils.isEmpty(videoGroup.getTitle())) {
                videoGroup.setTitle(getContext().getString(R.string.suggestions));
                if (getPlayerTweaksData().isSuggestionsHorizontallyScrolled()) {
                    videoGroup.setId(videoGroup.getTitle().hashCode()); // merge by the id
                }
            }

            getPlayer().updateSuggestions(videoGroup);
            mBrowseProcessor.process(videoGroup);

            if (i == start) {
                focusAndContinueIfNeeded(videoGroup);
            } else {
                continueGroupIfNeeded(videoGroup);
            }
        }
        refreshNextTitle();
    }

    private boolean isPlaylistRow(Video video, MediaGroup group) {
        if (group == null || group.getMediaItems() == null) {
            return false;
        }
        for (MediaItem item : group.getMediaItems()) {
            if (item != null && ((video.videoId != null && video.videoId.equals(item.getVideoId()))
                    || (video.getPlaylistId() != null && video.getPlaylistId().equals(item.getPlaylistId())))) {
                return true;
            }
        }
        return false;
    }

    private void mergeUserAndRemoteQueue(VideoGroup videoGroup) {
        if (getPlayer() == null || getVideo() == null)
            return;

        Video video = getVideo();
        if (videoGroup.isQueue) {
            Playlist.instance().addAll(videoGroup.getVideos());
            Playlist.instance().setCurrent(video);
            refreshNextTitle();
        }
    }

    private void appendPlaybackQueueIfNeeded() {
        if (getPlayer() == null)
            return;

        Playlist playlist = Playlist.instance();

        if (playlist.hasNext()) {
            List<Video> queue = playlist.getAllAfterCurrent();

            VideoGroup videoGroup = VideoGroup.from(queue);
            videoGroup.setTitle(getContext().getString(R.string.action_playback_queue));
            videoGroup.setId(videoGroup.getTitle().hashCode());
            videoGroup.setType(MediaGroup.TYPE_PLAYBACK_QUEUE);

            getPlayer().updateSuggestions(videoGroup);
        }
    }

    private void appendRemoteQueueIfNeeded(Video video, VideoGroup remoteGroup) {
        if (getPlayer() == null)
            return;

        remoteGroup.removeAllBefore(video);
        remoteGroup.stripPlaylistInfo(); // prefer user queue even when a phone disconnected

        if (remoteGroup.contains(video)) {
            Playlist playlist = Playlist.instance();
            playlist.removeAllAfterCurrent();
            playlist.addAll(remoteGroup.getVideos());
            playlist.setCurrent(video);
            refreshNextTitle();
        }

        remoteGroup.setTitle(getContext().getString(R.string.action_playback_queue));
        remoteGroup.setId(remoteGroup.getTitle().hashCode());
        remoteGroup.setType(MediaGroup.TYPE_PLAYBACK_QUEUE);
        remoteGroup.isQueue = true;

        remoteGroup.setAction(VideoGroup.ACTION_REPLACE);
        getPlayer().updateSuggestions(remoteGroup);

        if (!remoteGroup.contains(video) && remoteGroup.getSize() < 100) {
            continueGroup(remoteGroup, group -> appendRemoteQueueIfNeeded(video, group), false);
        }
    }

    private void addChapterMarkersIfNeeded() {
        if (getPlayer() == null || mChapters == null) {
            return;
        }

        getPlayer().setSeekBarSegments(toSeekBarSegments(mChapters));
    }

    private void appendChapterSuggestionsIfNeeded() {
        if (getPlayer() == null || mChapters == null) {
            return;
        }

        VideoGroup videoGroup = VideoGroup.fromChapters(mChapters, getContext().getString(R.string.chapters));

        getPlayer().updateSuggestions(videoGroup);
    }

    private void startChapterNotificationServiceIfNeeded() {
        if (getPlayerTweaksData().isChapterNotificationEnabled()) {
            Utils.postDelayed(mChapterHandler, 1_000); // small delay to give a chance to complete dialog transitions
        }
    }

    private void startChapterNotificationServiceIfNeededInt() {
        if (getPlayer() == null) {
            return;
        }

        Utils.removeCallbacks(mChapterHandler);

        Pair<ChapterItem, Integer> currentChapter = getCurrentChapter();
        showChapterDialog(currentChapter != null ? currentChapter.first : null);

        if (mChapters == null) {
            return;
        }

        long positionMs = getPlayer().getPositionMs();

        ChapterItem chapter = getNextChapter();

        if (chapter != null) {
            Utils.postDelayed(mChapterHandler, (long) ((chapter.getStartTimeMs() - positionMs) * getPlayer().getSpeed()));
        }
    }

    /**
     * Chapters of the currently playing video (parsed from YouTube metadata),
     * or null when the video has none / nothing is playing. Used by the remote API.
     */
    public List<ChapterItem> getChapters() {
        return mChapters;
    }

    private void appendChaptersIfNeeded() {
        addChapterMarkersIfNeeded();
        appendChapterSuggestionsIfNeeded();
        startChapterNotificationServiceIfNeeded();
        focusCurrentChapter();
    }

    private void appendSectionPlaylistIfNeeded(Video video) {
        if (getPlayer() == null) {
            return;
        }

        if (!video.isSectionPlaylistEnabled(getContext())) {
            // Important fix. Gives priority to playlist or suggestion.
            mNextSectionVideo = null;
            return;
        }

        VideoGroup group = video.getGroup();

        if (group != null) {
            // Make the index consistent with the other sections.
            group.setPosition(-1);
            getPlayer().updateSuggestions(group);
            focusAndContinueIfNeeded(group, () -> findNextSectionVideoIfNeeded(video));
        }
    }

    private void markAsQueueIfNeeded(Video item) {
        List<Video> afterCurrent = Playlist.instance().getAllAfterCurrent();

        if (afterCurrent != null && afterCurrent.contains(item)) {
            item.fromQueue = true;
        }
    }

    private void focusCurrentChapter() {
        if (getPlayer() == null || !getPlayer().isControlsShown()) {
            return;
        }

        List<Video> row = getPlayer().getSuggestionRow(0);

        if (row == null || row.isEmpty() || !row.get(0).isChapter) {
            return;
        }

        Pair<ChapterItem, Integer> currentChapter = getCurrentChapter();

        if (currentChapter != null) {
            getPlayer().focusSuggestedItem(currentChapter.second);
            getPlayer().setSeekPreviewTitle(currentChapter.first.getTitle());
        }
    }

    private void updateSeekPreviewTitle(long positionMs) {
        if (getPlayer() == null || !getPlayer().isControlsShown()) {
            return;
        }

        Pair<ChapterItem, Integer> currentChapter = getCurrentChapter(positionMs);

        if (currentChapter != null) {
            getPlayer().setSeekPreviewTitle(currentChapter.first.getTitle());
        }
    }

    private List<SeekBarSegment> toSeekBarSegments(List<ChapterItem> chapters) {
        if (chapters == null) {
            return null;
        }

        List<SeekBarSegment> result = new ArrayList<>();
        long markLengthMs = getPlayer().getDurationMs() / 10000;

        for (ChapterItem chapter : chapters) {
            if (chapter.getStartTimeMs() == 0) {
                continue;
            }

            SeekBarSegment seekBarSegment = new SeekBarSegment();
            float startRatio = (float) chapter.getStartTimeMs() / getPlayer().getDurationMs(); // Range: [0, 1]
            float endRatio = (float) (chapter.getStartTimeMs() + markLengthMs) / getPlayer().getDurationMs(); // Range: [0, 1]
            seekBarSegment.startProgress = startRatio;
            seekBarSegment.endProgress = endRatio;
            seekBarSegment.color = ContextCompat.getColor(getContext(), R.color.black);
            result.add(seekBarSegment);
        }

        return result;
    }

    /**
     * Most tiny ui has 8 cards in a row or 24 in grid.
     */
    private void continueGroupIfNeeded(VideoGroup group) {
        if (getPlayer() == null) {
            return;
        }

        if (MediaServiceManager.instance().shouldContinueRowGroup(getContext(), group)) {
            continueGroup(group, getPlayer().isSuggestionsShown());
        }
    }

    private void focusAndContinueIfNeeded(VideoGroup group) {
       focusAndContinueIfNeeded(group, () -> {});
    }

    private void focusAndContinueIfNeeded(VideoGroup group, Runnable onDone) {
        if (getPlayer() == null) {
            return;
        }

        Video video = getVideo();

        if (group == null || group.isEmpty() || video == null || !video.hasVideo()) {
            return;
        }

        int index = group.getVideos().indexOf(video);

        if (index >= 0) { // continuation group starts with zero index
            Log.d(TAG, "Found current video index: %s", index);
            Video found = group.getVideos().get(index);
            if (!found.isMix() || video.isSectionPlaylistEnabled(getContext())) {
                getPlayer().focusSuggestedItem(found);
            }
            mFocusCount = 0; // Stop the continuation loop
            onDone.run();
        } else if (mFocusCount > MAX_PLAYLIST_CONTINUATIONS || !video.hasPlaylist()) {
            // Stop the continuation loop. Maybe the video isn't there.
            mFocusCount = 0;
            onDone.run();
        } else {
            // load more and repeat
            continueGroup(group, newGroup -> focusAndContinueIfNeeded(newGroup, onDone), getPlayer().isSuggestionsShown());
            mFocusCount++;
        }
    }

    private void findNextSectionVideoIfNeeded(Video video) {
        //if (getPlayerData().getPlaybackMode() == PlayerConstants.PLAYBACK_MODE_SHUFFLE) {
        //    findRandomSectionVideo(video);
        //} else {
        //    findNextSectionVideo(video);
        //}

        findNextSectionVideo(video);
    }

    private void findRandomSectionVideo(Video video) {
        if (getPlayer() == null) {
            return;
        }

        mNextSectionVideo = null;

        VideoGroup group = video.getGroup();

        if (group == null || group.isEmpty()) {
            return;
        }

        int currentIdx = group.indexOf(video);

        int nextIdx = Utils.getRandomIndex(currentIdx, group.getSize());

        mNextSectionVideo = group.get(nextIdx);
        refreshNextTitle();
    }

    private void findNextSectionVideo(Video video) {
        if (getPlayer() == null) {
            return;
        }

        mNextSectionVideo = null;

        VideoGroup group = video.getGroup();

        if (group == null || group.isEmpty()) {
            return;
        }

        List<Video> videos = group.getVideos();
        boolean found = false;

        for (Video current : videos) {
            if (found && current.hasVideo() && !current.isUpcoming) {
                mNextRetryCount = 0;
                mNextSectionVideo = current;
                refreshNextTitle();
                return;
            }

            if (current.equals(video)) {
                found = true;
            }
        }

        if (mNextRetryCount > 0) {
            mNextRetryCount = 0;
        } else {
            continueGroup(group, continuation -> findNextSectionVideoIfNeeded(video), getPlayer().isSuggestionsShown());
            mNextRetryCount++;
        }
    }

    private void showChapterDialog(ChapterItem chapter) {
        AppDialogPresenter dialogPresenter = AppDialogPresenter.instance(getContext());

        if (dialogPresenter.isDialogShown() && dialogPresenter.getId() != CHAPTER_NOTIFICATION_Id) {
            // Another dialog is opened. Don't distract a user.
            return;
        }

        if (dialogPresenter.isDialogShown() && getPlayer() != null && !getPlayer().isPlaying()) {
            return;
        }

        dialogPresenter.closeDialog(); // remove previous dialog

        if (chapter == null || getPlayer() == null || getPlayer().isOverlayShown() || getPlayer().isInPIPMode() ||
                Utils.isScreenOff(getContext())) {
            return;
        }

        OptionItem acceptOption = UiOptionItem.from(
                chapter.getTitle(),
                option -> {
                    // return to previous dialog or close if no other dialogs in stack
                    dialogPresenter.closeDialog();
                    onNextChapter();
                }
        );

        dialogPresenter.appendSingleButton(acceptOption);

        dialogPresenter.enableTransparent(true);
        dialogPresenter.enableOverlay(true);
        dialogPresenter.enableExpandable(false);
        dialogPresenter.setId(CHAPTER_NOTIFICATION_Id);
        dialogPresenter.showDialog();
    }

    private ChapterItem getNextChapter() {
        if (getPlayer() == null || mChapters == null) {
            return null;
        }

        long positionMs = getPlayer().getPositionMs();
        for (ChapterItem chapter : mChapters) {
            if (chapter.getStartTimeMs() > (positionMs + 3_000)) {
                return chapter;
            }
        }

        return null;
    }

    private Pair<ChapterItem, Integer> getCurrentChapter() {
        if (getPlayer() == null || mChapters == null) {
            return null;
        }

        return getCurrentChapter(getPlayer().getPositionMs());
    }

    private Pair<ChapterItem, Integer> getCurrentChapter(long positionMs) {
        if (mChapters == null) {
            return null;
        }

        ChapterItem currentChapter = null;
        int idx = -1;

        for (ChapterItem chapter : mChapters) {
            if (chapter.getStartTimeMs() > (positionMs + 3_000)) {
                break;
            }
            currentChapter = chapter;
            idx++;
        }

        return currentChapter != null ? new Pair<>(currentChapter, idx) : null;
    }

    private void callListener(MediaItemMetadata mediaItemMetadata) {
        if (mediaItemMetadata != null) {
            getMainController().onMetadata(mediaItemMetadata);
        }
    }

    private void clearVideo() {
        disposeActions();
        mRelatedGroups.clear();
        mDeferredSuggestions = null;
        mFocusCount = 0;
        mNextRetryCount = 0;
        Utils.removeCallbacks(mChapterHandler);
    }

    private void disposeActions() {
        RxHelper.disposeActions(mActions);
        mChapters = null;
        mNextSectionVideo = null;
        if (mBrowseProcessor != null) {
            mBrowseProcessor.dispose();
        }
    }

    private void appendDislikes(Video video) {
        if (video == null) {
            return;
        }

        if (!getPlayerTweaksData().isLikesCounterEnabled()) {
            video.likeCount = null;
            video.dislikeCount = null;
            getPlayer().setVideo(video);
            return;
        }

        Observable<DislikeData> dislikeDataObserve = mMediaItemService.getDislikeDataObserve(video.videoId);

        Disposable dislikeAction = dislikeDataObserve.subscribe(
                dislikeData -> {
                    video.sync(dislikeData);
                    getPlayer().setVideo(video);
                },
                error -> Log.e(TAG, "Dislike not working...")
        );

        mActions.add(dislikeAction);
    }
}
