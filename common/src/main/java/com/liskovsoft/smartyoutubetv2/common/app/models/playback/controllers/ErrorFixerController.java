package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.annotation.SuppressLint;

import com.google.android.exoplayer2.source.sabr.parser.exceptions.PoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrStreamError;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.misc.BufferingDetector;
import com.liskovsoft.smartyoutubetv2.common.misc.BufferingDetector.OnLongBuffering;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.util.List;

public class ErrorFixerController extends BasePlayerController implements OnLongBuffering {
    private static final String TAG = ErrorFixerController.class.getSimpleName();
    private static final long STREAM_END_THRESHOLD_MS = 180_000;
    private static final long VIDEO_END_THRESHOLD_MS = 3_000;
    private static final int MAX_SABR_ERROR_FIX_ATTEMPTS = 1;
    private static final int MAX_FORMAT_ERROR_RETRY_ATTEMPTS = 3;
    private final BufferingDetector mBufferingDetector = new BufferingDetector(this);
    private VideoLoaderController mVideoLoaderController;
    private String mSabrErrorFixVideoId;
    private int mSabrErrorFixAttempts;
    private Video mFormatErrorVideo;
    private int mFormatErrorAttempts;

    @Override
    public void onInit() {
        mVideoLoaderController = getController(VideoLoaderController.class);
    }

    @Override
    public void onEngineError(int type, int rendererIndex, Throwable error) {
        Log.e(TAG, "Player error occurred: %s. Trying to fix…", type);

        mBufferingDetector.reset();
        runEngineErrorAction(type, rendererIndex, error);
    }

    @Override
    public void onTickle() {
        handleTickleErrorsIfNeeded();
    }

    private void handleTickleErrorsIfNeeded() {
        // Handle only those errors that happened without a buffering
        if (getPlayer() == null || !getPlayer().getPlayWhenReady() || getPlayer().isPlaying() || mBufferingDetector.isBuffering()) {
            return;
        }

        handleUnthrownErrors();
    }

    @Override
    public void onLongBuffering() {
        if (getPlayer() == null || !getPlayer().getPlayWhenReady()) {
            return;
        }

        if (handleUnthrownErrors()) {
            return;
        }

        if (isStreamEnded() || isVideoNearEnd()) {
            // SABR may never deliver the tail of the last segment, so the engine never reaches STATE_ENDED.
            // Reloading here restarts the video from 0 (position near the end is treated as 'watched').
            getMainController().onPlayEnd();
        } else if (isOfflineVideo() && isSubtitlesEnabled()) {
            // Long loading subtitles cause hangs
            disableSubtitles();
            mVideoLoaderController.reloadVideo();
        } else if (isOfflineVideo() && !mBufferingDetector.isPlayable()) {
            int requiredEngine = PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP;
            int customDns = PlayerTweaksData.DNS_TYPE_GOOGLE;
            boolean isCustomEngineEnabled = getPlayerTweaksData().getPlayerDataSource() == requiredEngine;
            boolean isCustomDnsEnabled = getPlayerTweaksData().getPreferredDnsType() == customDns;
            boolean isCustomDnsActive = isCustomEngineEnabled && isCustomDnsEnabled;
            if (getPlayer().getPositionMs() == 0 && !isCustomDnsActive && !getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
                // Exclude possible PoToken errors. Upon resume there's no 60 sec PoToken attestation window, so a resumed video fails instantly.
                // Wrong DNS resolving could cause hanging at start
                // Do switch to only engine that respects custom DNS settings
                MessageHelpers.showLongMessage(getContext(), "Fixing incorrect DNS resolution. App restart needed...");
                getPlayerTweaksData().setPlayerDataSource(requiredEngine);
                getPlayerTweaksData().setPreferredDnsType(customDns);
                if (!isCustomDnsEnabled) {
                    // Restart app to reinit OkHttp internal objects
                    Utils.restartTheApp(getContext());
                } else {
                    mVideoLoaderController.restartEngine();
                }
            } else {
                // Also, some clients like ANDROID_REEL may just hang at start
                MessageHelpers.showLongMessage(getContext(), "Fixing stalled client...");
                YouTubeServiceManager.instance().switchNextClientNow();
                mVideoLoaderController.reloadVideo();
            }
        } else {
            // NOTE: The bug. Avoid calling reloadVideo() after lowering the quality.
            // This will change current format to 'Disabled'. Do restartEngine() instead.
            //lowerVideoQuality();
            //mVideoLoaderController.restartEngine();

            YouTubeServiceManager.instance().invalidateFormatCache();
            mVideoLoaderController.reloadVideo();
        }
    }

    @Override
    public void onBuffering() {
        mBufferingDetector.onStartBuffering();
    }

    @Override
    public void onSeekEnd() {
        mBufferingDetector.reset();
        // Needed to detect additional buffering (e.g. hanged clients).
        // Don't worry this event will be canceled by subsequent onPlay() or onPause() if everything is ok.
        mBufferingDetector.onStartBuffering();
    }

    @Override
    public void onPlay() {
        mBufferingDetector.onStopBuffering();
        resetRetryCounters();
    }

    @Override
    public void onPause() {
        mBufferingDetector.onStopBuffering();
    }

    @Override
    public void onNewVideo(Video item) {
        if (item != mFormatErrorVideo) {
            mFormatErrorVideo = item;
            mFormatErrorAttempts = 0;
        }
        mBufferingDetector.start();
    }

    @Override
    public void onFinish() {
        mBufferingDetector.reset();
        resetRetryCounters();
    }

    @Override
    public void onEngineReleased() {
        mBufferingDetector.reset();
        resetRetryCounters();
    }

    private void resetRetryCounters() {
        mSabrErrorFixVideoId = null;
        mSabrErrorFixAttempts = 0;
        mFormatErrorVideo = null;
        mFormatErrorAttempts = 0;
    }

    private void runEngineErrorAction(int type, int rendererIndex, Throwable error) {
        // Hide begin errors in embed mode (e.g. wrong date/time: unable to connect to...)
        if (isEmbedPlayer() && getPlayer() != null && getPlayer().getPositionMs() == 0) {
            getPlayer().finish();
            return;
        }

        // Url no longer works (e.g. live stream ended) or error on the last segment of a regular video.
        if (isStreamEnded() || isVideoNearEnd()) {
            getMainController().onPlayEnd();
            return;
        }

        // The real error usually is wrapped inside ExoPlayer error wrapper
        if (error != null && error.getCause() != null) {
            error = error.getCause();
        }

        if (applySabrErrorAction(error)) {
            return;
        }

        applyEngineErrorAction(type, rendererIndex, error);
    }
    
    private boolean applySabrErrorAction(Throwable error) {
        Video video = getVideo();

        if (!(error instanceof SabrStreamError) || video == null || checkAttempts(video)) {
            return false;
        }

        if (error instanceof SabrReloadPlayerError) {
            // SABR server sent ReloadPlayerResponse. It won't send any media until the player response is re-fetched with the token.
            SabrReloadPlayerError reloadError = (SabrReloadPlayerError) error;
            YouTubeServiceManager.instance().reloadPlayerResponse(video.videoId, reloadError.reloadPlaybackToken);
        } else if (error instanceof SabrBackoffError) {
            // The server told us to back off, honor it instead of re-requesting
            // immediately - otherwise we burn exactly the waiting period the server asked for.
            // SABR may hang if the server issues a high backoffTime
            YouTubeServiceManager.instance().invalidateFormatCache();
        } else if (error instanceof PoTokenError) {
            // SABR server stopped sending media pending the poToken's attestation
            YouTubeServiceManager.instance().switchNextClient();
        } else {
            return false;
        }

        MessageHelpers.showLongMessage(getContext(), "%s. Attempt: %s", error.getMessage(), mSabrErrorFixAttempts);
        mVideoLoaderController.reloadVideo();
        return true;
    }

    private boolean checkAttempts(Video video) {
        if (!Helpers.equals(video.videoId, mSabrErrorFixVideoId)) {
            mSabrErrorFixVideoId = video.videoId;
            mSabrErrorFixAttempts = 0;
        }

        // Reload doesn't help. Fallback to the common error handling (switch the client).
        return ++mSabrErrorFixAttempts > MAX_SABR_ERROR_FIX_ATTEMPTS;
    }

    private void applyEngineErrorAction(int type, int rendererIndex, Throwable error) {
        boolean restartEngine = true;
        boolean showMessage = true;
        String errorContent = error != null ? error.getMessage() : null;
        String errorTitle = getErrorTitle(type, rendererIndex);
        String errorMessage = errorTitle + "\n" + errorContent;

        if (Helpers.startsWithAny(errorContent, "Unable to connect to")) {
            // No internet connection or WRONG DATE on the device
            // Recently this message starting to show for other unknown reasons
            if (!getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
                switchNextEngine();
            }
        } else if (error instanceof OutOfMemoryError) {
            if (getPlayerTweaksData().getPlayerDataSource() == PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP) {
                // OkHttp has memory leak problems
                enableFasterDataSource();
            } else if (getPlayerData().getVideoBufferType() == PlayerData.BUFFER_HIGH || getPlayerData().getVideoBufferType() == PlayerData.BUFFER_HIGHEST) {
                getPlayerData().setVideoBufferType(PlayerData.BUFFER_MEDIUM);
            } else {
                lowerVideoQuality(); // NOTE: restart engine required
            }
        } else if (Helpers.containsAny(errorContent, "Exception in CronetUrlRequest") && !getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
            if (getVideo() != null && !getVideo().isLive) { // Finished live stream may provoke errors in Cronet
                getPlayerTweaksData().setPlayerDataSource(PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT);
            } else {
                restartEngine = false;
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_SOURCE && rendererIndex == PlayerEventListener.RENDERER_INDEX_UNKNOWN) {
            // NOTE: Starts with any (url deciphered incorrectly)
            // "Response code: 403" (poToken error, forbidden)
            // "Response code: 404" (not sure whether below helps)
            // "Response code: 503" (not sure whether below helps)
            // "Response code: 400" (not sure whether below helps)
            // "Response code: 429" (subtitle error, too many requests)
            // "Response code: 500" (subtitle error, generic server error)

            // NOTE: Fixing too many requests or network issues
            // NOTE: All these errors have unknown renderer (-1)
            // "Unable to connect to", "Invalid NAL length", "Response code: 421",
            // "Response code: 404", "Response code: 429", "Invalid integer size",
            // "Unexpected ArrayIndexOutOfBoundsException", "Unexpected IndexOutOfBoundsException"

            restartEngine = false;
            showMessage = false;

            boolean isGeneralError = Helpers.startsWithAny(errorContent, "Response code: 429", "Response code: 500");
            if (isGeneralError && isSubtitlesEnabled()) {
                disableSubtitles(); // Response code: 429
            } else if (isGeneralError && getPlayerTweaksData().isHighBitrateFormatsEnabled()) {
                getPlayerTweaksData().setHighBitrateFormatsEnabled(false); // Response code: 429
            } else if (!mBufferingDetector.isPlayable()) { // Response code: 403
                // The stream fails instantly if nParam isn't correct.
                // Note, nParam generation strictly tied to the client but some reported that OkHttp could help.
                YouTubeServiceManager.instance().switchNextClientNow();
                showMessage = true;
            } else {
                YouTubeServiceManager.instance().switchNextClient(); // Response code: 403
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_SUBTITLE) {
            // "Response code: 429" (subtitle error)
            // "Response code: 500" (subtitle error)
            disableSubtitles();
            restartEngine = false;
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_VIDEO) {
            getPlayerData().setTempVideoFormat(FormatItem.VIDEO_FHD_AVC_30);
            if (getPlayerTweaksData().isSWDecoderForced()) {
                getPlayerTweaksData().setSWDecoderForced(false);
            } else {
                restartEngine = false;
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_AUDIO) {
            getPlayerData().setFormat(FormatItem.AUDIO_HQ_MP4A);
            restartEngine = false;
        } else if (type == PlayerEventListener.ERROR_TYPE_UNEXPECTED) {
            if (error instanceof PoTokenError) {
                YouTubeServiceManager.instance().switchNextClient();
            } else if (error instanceof NullPointerException) {
                // SABR extractor throws NPE on subtitle error
                // NOTE: the engine should be restarted
                disableSubtitles();
            } else if (Helpers.startsWithAny(errorContent,
                    "Buffer too small", "Invalid to call at Released state; only valid in executing state")) {
                // IllegalStateException: Buffer too small (5242880 < 7208383)
                // NOTE: The bug. Avoid calling reloadVideo() after lowering the quality.
                // This will change current format to 'Disabled'. Do restartEngine() instead.
                lowerVideoQuality(); // NOTE: restart engine required
            }
        }

        if (showMessage) {
            MessageHelpers.showLongMessage(getContext(), errorMessage);
            if (getPlayer() != null) {
                getPlayer().setTitle(errorContent);
            }
        }

        if (restartEngine) {
            mVideoLoaderController.restartEngine();
        } else {
            // Need at least to reload the video because the player becomes idle after error
            mVideoLoaderController.reloadVideo();
        }
    }

    @SuppressLint("StringFormatMatches")
    private String getErrorTitle(int type, int rendererIndex) {
        String errorTitle;
        int msgResId;

        switch (type) {
            // Some ciphered data could be outdated.
            // Might happen when the app wasn't used quite a long time.
            case PlayerEventListener.ERROR_TYPE_SOURCE:
                switch (rendererIndex) {
                    case PlayerEventListener.RENDERER_INDEX_VIDEO:
                        msgResId = R.string.msg_player_error_video_source;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_AUDIO:
                        msgResId = R.string.msg_player_error_audio_source;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_SUBTITLE:
                        msgResId = R.string.msg_player_error_subtitle_source;
                        break;
                    default:
                        msgResId = R.string.unknown_source_error;
                }
                errorTitle = getContext().getString(msgResId);
                break;
            case PlayerEventListener.ERROR_TYPE_RENDERER:
                switch (rendererIndex) {
                    case PlayerEventListener.RENDERER_INDEX_VIDEO:
                        msgResId = R.string.msg_player_error_video_renderer;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_AUDIO:
                        msgResId = R.string.msg_player_error_audio_renderer;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_SUBTITLE:
                        msgResId = R.string.msg_player_error_subtitle_renderer;
                        break;
                    default:
                        msgResId = R.string.unknown_renderer_error;
                }
                errorTitle = getContext().getString(msgResId);
                break;
            case PlayerEventListener.ERROR_TYPE_UNEXPECTED:
                errorTitle = getContext().getString(R.string.player_unexpected_error);
                break;
            default:
                errorTitle = getContext().getString(R.string.msg_player_error, type);
                break;
        }

        return errorTitle;
    }

    public void runFormatErrorAction(Throwable error) {
        PlaybackView player = getPlayer();
        if (player == null) {
            return;
        }

        if (isEmbedPlayer()) {
            player.finish();
            return;
        }

        String message = error != null ? error.getMessage() : null;
        String className = error != null ? error.getClass().getSimpleName() : "UnknownError";
        String fullMsg = error != null
                ? String.format("loadFormatInfo error: %s: %s", className, Utils.getStackTraceAsString(error))
                : "loadFormatInfo error: unknown";
        Log.e(TAG, fullMsg);

        if (getContext() != null && Utils.fixRetrofitErrors(getContext(), error)) {
            return;
        }

        Video currentVideo = getVideo();
        if (currentVideo != mFormatErrorVideo) {
            mFormatErrorVideo = currentVideo;
            mFormatErrorAttempts = 0;
        }

        if (++mFormatErrorAttempts > MAX_FORMAT_ERROR_RETRY_ATTEMPTS) {
            stopFormatRetryWithError(player, error, className);
            return;
        }

        if (!Helpers.containsAny(message, "fromNullable result is null")) {
            if (getContext() != null) {
                MessageHelpers.showLongMessage(getContext(), fullMsg);
            }
            player.setTitle(fullMsg);
        }

        if (Helpers.containsAny(message, "Unexpected token", "Syntax error", "invalid argument") || // temporal fix
                Helpers.equalsAny(className, "PoTokenException", "BadWebViewException")) {
            YouTubeServiceManager.instance().switchNextClient();
            reloadVideoIfAvailable();
        } else if (Helpers.containsAny(message, "is not defined")) {
            YouTubeServiceManager.instance().invalidateCache();
            reloadVideoIfAvailable();
        } else {
            Log.e(TAG, "Probably no internet connection");
            reloadVideoIfAvailable();
        }
    }

    private void reloadVideoIfAvailable() {
        if (mVideoLoaderController != null) {
            mVideoLoaderController.reloadVideo();
        }
    }

    private void stopFormatRetryWithError(PlaybackView player, Throwable error, String fallbackClassName) {
        player.showProgressBar(false);
        String summary = extractErrorSummary(error, fallbackClassName);
        String title = getContext() != null
                ? getContext().getString(R.string.player_load_failed, summary)
                : summary;
        player.setTitle(title);
        player.showOverlay(true);
        if (getContext() != null) {
            MessageHelpers.showLongMessage(
                    getContext(), "%s\n%s", title, getContext().getString(R.string.msg_cant_load_content));
        }
        Log.e(TAG, "Stopping format info retries after %s attempts: %s", MAX_FORMAT_ERROR_RETRY_ATTEMPTS, summary);
    }

    private static String extractErrorSummary(Throwable error, String fallbackClassName) {
        Throwable root = error;
        for (int i = 0; root != null && root.getCause() != null && root.getCause() != root && i < 8; i++) {
            root = root.getCause();
        }

        if (root == null) {
            return fallbackClassName;
        }

        String rootClass = root.getClass().getSimpleName();
        String rootMsg = root.getMessage();
        if (rootMsg == null || rootMsg.trim().isEmpty()) {
            return rootClass;
        }

        String firstLine = rootMsg.trim().split("\\r?\\n")[0].trim();
        if (firstLine.length() > 100) {
            firstLine = firstLine.substring(0, 97) + "...";
        }
        return rootClass + ": " + firstLine;
    }

    /**
     * Bad idea. Faster source is different among devices
     */
    private void enableFasterDataSource() {
        if (isFasterDataSourceEnabled()) {
            return;
        }

        getPlayerTweaksData().setPlayerDataSource(Utils.getFasterDataSource());
    }

    /**
     * Bad idea. Faster source is different among devices
     */
    private boolean isFasterDataSourceEnabled() {
        int fasterDataSource = Utils.getFasterDataSource();
        return getPlayerTweaksData().getPlayerDataSource() == fasterDataSource;
    }

    private void switchNextEngine() {
        getPlayerTweaksData().setPlayerDataSource(getNextEngine());
    }

    private int getNextEngine() {
        int currentEngine = getPlayerTweaksData().getPlayerDataSource();
        Integer[] engineList = Utils.skipCronet() ?
                new Integer[] { PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT, PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP } :
                new Integer[] { PlayerTweaksData.PLAYER_DATA_SOURCE_CRONET, PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT, PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP };
        return Helpers.getNextValue(engineList, currentEngine);
    }

    private boolean isSubtitlesEnabled() {
        return getPlayer() != null && !FormatItem.SUBTITLE_NONE.equals(getPlayer().getSubtitleFormat());
    }

    private void disableSubtitles() {
        getPlayerData().setSubtitlesPerChannelEnabled(false); // Important!
        getPlayerData().setFormat(FormatItem.SUBTITLE_NONE);
    }

    private boolean isStreamEnded() {
        if (getPlayer() == null || getVideo() == null || !getVideo().isLiveEnd) {
            return false;
        }

        long durationMs = getPlayer().getDurationMs();
        return durationMs > 0 && durationMs - getPlayer().getPositionMs() < STREAM_END_THRESHOLD_MS;
    }

    private boolean isVideoNearEnd() {
        if (getPlayer() == null || !isOfflineVideo()) {
            return false;
        }

        long durationMs = getPlayer().getDurationMs();
        return durationMs > 0 && durationMs - getPlayer().getPositionMs() < VIDEO_END_THRESHOLD_MS;
    }

    private boolean isOfflineVideo() {
        if (getPlayer() == null || getVideo() == null) {
            return false;
        }

        return !getVideo().isLive && !getVideo().isLiveEnd;
    }

    /**
     * NOTE: The bug. Avoid calling reloadVideo() after lowering the quality.<br/>
     * This will change current format to 'Disabled'. Do reloadEngine() instead.
     */
    private void lowerVideoQuality() {
        if (getPlayer() == null) {
            return;
        }

        List<FormatItem> videoFormats = getPlayer().getVideoFormats();

        if (videoFormats == null) {
            return;
        }

        FormatItem videoFormat = getPlayer().getVideoFormat();

        // Limit by 720p
        if (Math.max(videoFormat.getWidth(), videoFormat.getHeight()) <= 1280) {
            return;
        }

        int idx = videoFormats.indexOf(videoFormat);
        int nextIdx = idx + 1;

        if (videoFormats.size() > nextIdx) {
            FormatItem formatItem = videoFormats.get(nextIdx);
            // This helps to persist the format between engine restart
            getPlayerData().setTempVideoFormat(formatItem);
        }
    }

    private boolean handleUnthrownErrors() {
        if (getPlayer() == null) {
            return false;
        }

        Throwable error = getPlayer().getUnthrownError();

        if (error != null) {
            if (error instanceof PoTokenError && getPlayer().getPositionMs() < 58_000) {
                return true;
            }
            runEngineErrorAction(PlayerEventListener.ERROR_TYPE_UNEXPECTED, PlayerEventListener.RENDERER_INDEX_UNKNOWN, error);
            return true;
        }

        return false;
    }
}
