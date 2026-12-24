package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerEngine;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import io.reactivex.Observable;
import io.reactivex.disposables.Disposable;

public class SabrRefresherController extends BasePlayerController {
    private static final String TAG = VideoLoaderController.class.getSimpleName();
    /**
     * Played again this close to when its streams expire (YouTube gives them about 6 h), the video's are fetched again first. Resumed
     * 7.6 min before, a video played 8 min and the server stopped it for a reload (FARAJV5R #100). See onPlay.
     */
    @VisibleForTesting
    static final long RESUME_REFRESH_BEFORE_EXPIRY_MS = 30 * 60_000;
    /**
     * While a SABR video plays, this long before its streams expire they're fetched again and played on with, without a reload (see
     * refreshStreamsWhilePlaying). The cached formats are fetched again from then too (see MediaItemFormatInfo#STREAMS_EXPIRE_MARGIN_MS).
     */
    @VisibleForTesting
    static final long STREAMS_REFRESH_BEFORE_EXPIRY_MS = MediaItemFormatInfo.STREAMS_EXPIRE_MARGIN_MS;
    /**
     * With less left, the streams fetched again might come after the ones in use expired: the video is reloaded instead (see onPlay)
     */
    @VisibleForTesting
    static final long MIN_REFRESH_WHILE_PLAYING_MS = 60_000;
    /**
     * After the user's last key, an engine restart with a reason that the keys put off runs (see deferRestartForKeys)
     */
    @VisibleForTesting
    static final long RESTART_AFTER_KEYS_MS = 1_500;
    private VideoStateController mVideoStateController;
    /**
     * The streams of the SABR video playing, fetched again to play on with (see refreshStreams)
     */
    private Disposable mRefreshStreamsAction;
    /**
     * Where the formats in use are from and how they're played (see PlayerFailure#source), of the video in mFormatVideoId
     */
    private String mFormatVideoId;
    private String mFormatClient;
    /**
     * When the streams of the formats in use expire (see MediaItemFormatInfo#getStreamsExpireTimeMs), of the video in mFormatVideoId:
     * 0 when unknown, or once they're being fetched again for it
     */
    private long mStreamsExpireTimeMs;
    /**
     * How long the server gave them, from when they were made: 0 when unknown (see onPlay)
     */
    private long mStreamsLifetimeMs;
    private long mRestartDueMs = -1;
    /**
     * An engine restart with a reason (the error fixer's, see #restartEngine(int, String)) that the user's keys put off (see
     * deferRestartForKeys): when it was due first (elapsed realtime), -1 for none, and how many times it was put off
     */
    private long mRestartFirstDueMs = -1;
    private int mRestartDeferrals;
    private final Runnable mReloadVideo = () -> {
        Video video = getVideo();

        getMainController().onNewVideo(video);
    };
    private final Runnable mRestartEngine = () -> {
        mRestartDueMs = -1;
        // Put off by the user's keys (see deferRestartForKeys): its start says how long
        long deferredMs = mRestartFirstDueMs >= 0 ? Math.max(0, SystemClock.elapsedRealtime() - mRestartFirstDueMs) : 0;
        int deferrals = mRestartDeferrals;
        mRestartFirstDueMs = -1;
        mRestartDeferrals = 0;

        if (getPlayer() != null) {
            Video video = getVideo();

            if (deferrals > 0) {
                Log.d(TAG, "Restarting the engine %s ms late: the user's keys put it off %s times", deferredMs, deferrals);
            }

            getPlayer().restartEngine(); // properly save position of the current track
        }
    };
    /**
     * A live stream that ended, left at its end (see stopPlayback): its player is stopped once the controllers have had the end
     */
    private final Runnable mStopEndedLive = this::stopEndedLive;
    /**
     * The live stream that ended whose player was stopped (see stopEndedLive): a play loads it again. Null for none.
     */
    @Nullable
    private String mStoppedLiveVideoId;
    private final Runnable mRefreshStreams = this::refreshStreamsWhilePlaying;

    @Override
    public void onInit() {
        mVideoStateController = getController(VideoStateController.class);
    }

    @Override
    public void onNewVideo(Video item) {
        disposeActions();
    }

    @Override
    public void onEngineInitialized() {
        if (getPlayer() == null) {
            return;
        }

        disposeActions();
        //VideoStarts.onEngineInitialized();
    }

    @Override
    public void onEngineReleased() {
        disposeActions();
    }

    /**
     * Played again, e.g. after a long pause: when its streams expire before long, the server would refuse the next segment (SABR
     * asks for the player response again, a URL answers 403). Fetched again: a SABR video's while it plays on, when they haven't
     * expired yet; else first, reloaded from where it is.
     */
    @Override
    public void onPlay() {
        Video video = getVideo();

        // Streams given for no longer than that: the ones fetched again would be as close to expiring, fetched again at their start, and
        // so on. Only their last minutes then, as before.
        long marginMs = mStreamsLifetimeMs > RESUME_REFRESH_BEFORE_EXPIRY_MS
                ? RESUME_REFRESH_BEFORE_EXPIRY_MS : MediaItemFormatInfo.STREAMS_EXPIRE_MARGIN_MS;

        if (getPlayer() == null || video == null || video.isLive || !isFormatOfVideo() || mStreamsExpireTimeMs <= 0
                || System.currentTimeMillis() < mStreamsExpireTimeMs - marginMs) {
            // Not with a reload: its fetch would wait for the prefetch
            //prefetchNextIfNeeded();
            return;
        }

        long leftMs = mStreamsExpireTimeMs - System.currentTimeMillis();
        // Once for these formats: the ones fetched have their own time
        mStreamsExpireTimeMs = 0;

        if (isSabrProtocol() && leftMs >= MIN_REFRESH_WHILE_PLAYING_MS) {
            Log.d(TAG, "The streams expire in " + leftMs / 1_000 + " s: fetching them again while it plays on");
            //StreamRefreshes.onStart(video.videoId, mFormatClient, StreamRefreshes.TRIGGER_RESUME);
            refreshStreams(video, true);
            return;
        }

        Log.d(TAG, "The streams expire: fetching them again before playing on");
        YouTubeServiceManager.instance().reloadPlayerResponse(video.videoId, null);
        reloadVideo(0);
    }

    /**
     * Its formats were fetched again as the SABR server asked, or for its requests crawling (see SabrSessionRefresher): the streams in
     * use now expire when theirs do. Played again after a pause, it isn't reloaded for the ones before, and they're fetched again before
     * they expire.
     */
    @Override
    public void onStreamsRefreshed(MediaItemFormatInfo formatInfo) {
        if (isFormatOfVideo() && Helpers.equals(formatInfo.getVideoId(), mFormatVideoId)) {
            setStreamsExpireTime(formatInfo);
            scheduleStreamsRefresh();
        }
    }

    /**
     * Before the streams of the SABR video playing expire, they're fetched again and played on with: at their expiry the server
     * would stop it for a reload (6 h after they were fetched, FARAJV5R #100). Not while it's paused: played again, onPlay sees to them.
     */
    private void refreshStreamsWhilePlaying() {
        Video video = getVideo();
        PlaybackView player = getPlayer();

        if (player == null || video == null || !isStreamsToRefresh() || !player.isPlaying()) {
            return;
        }

        Log.d(TAG, "The streams expire soon: fetching them again while it plays");
        //StreamRefreshes.onStart(video.videoId, mFormatClient, StreamRefreshes.TRIGGER_EXPIRY);
        refreshStreams(video, false);
    }

    /**
     * Of the formats that reached the player: a SABR video's streams are fetched again before they expire (see
     * refreshStreamsWhilePlaying)
     */
    private void scheduleStreamsRefresh() {
        Utils.removeCallbacks(mRefreshStreams);

        if (!isStreamsToRefresh()) {
            return;
        }

        long delayMs = mStreamsExpireTimeMs - STREAMS_REFRESH_BEFORE_EXPIRY_MS - System.currentTimeMillis();

        // As close to expiring when they came (e.g. streams given for less than that): the ones fetched again would be too, fetched
        // again at once, and so on. Played again, onPlay sees to them.
        if (delayMs <= 0) {
            return;
        }

        Utils.postDelayed(mRefreshStreams, delayMs);
    }

    /**
     * A SABR video's whose streams expire at a known time: a live stream's are fetched again by the player
     */
    private boolean isStreamsToRefresh() {
        Video video = getVideo();

        return video != null && !video.isLive && isFormatOfVideo() && isSabrProtocol()
                && mStreamsExpireTimeMs > 0;
    }

    /**
     * The video's streams are fetched again, the cached ones being those in use, and the player plays on with them (see
     * PlayerEngine#refreshSabr)
     *
     * @param reloadOnFailure when they can't be played on with: reloaded (e.g. on a resume, where the video waits anyway), or left to
     *                        the server's ask for a reload when they expire (see ErrorFixerController#applySabrReloadPlayerAction)
     */
    private void refreshStreams(Video video, boolean reloadOnFailure) {
        Utils.removeCallbacks(mRefreshStreams);
        RxHelper.disposeActions(mRefreshStreamsAction);
        String videoId = video.videoId;
        String client = mFormatClient;
        YouTubeServiceManager.instance().reloadPlayerResponse(videoId, null);

        mRefreshStreamsAction = fetchStreams(videoId)
                .subscribe(formatInfo -> onStreamsRefreshed(videoId, client, formatInfo, reloadOnFailure),
                           error -> {
                               Log.e(TAG, "The streams weren't fetched again: " + error.getMessage());
                               onStreamsRefreshed(videoId, client, null, reloadOnFailure);
                           });
    }

    private void setStreamsExpireTime(MediaItemFormatInfo formatInfo) {
        mStreamsExpireTimeMs = formatInfo.getStreamsExpireTimeMs();
        mStreamsLifetimeMs = mStreamsExpireTimeMs > 0 && formatInfo.getCreatedTimeMs() > 0
                ? mStreamsExpireTimeMs - formatInfo.getCreatedTimeMs() : 0;
    }

    @VisibleForTesting
    private Observable<MediaItemFormatInfo> fetchStreams(String videoId) {
        return MediaServiceManager.getFormatInfoObserve(videoId);
    }

    /**
     * @param formatInfo null when they weren't fetched
     */
    private void onStreamsRefreshed(String videoId, @Nullable String client, @Nullable MediaItemFormatInfo formatInfo,
                                    boolean reloadOnFailure) {
        PlaybackView player = getPlayer();

        // Another video, or the formats again (e.g. a reload), came meanwhile
        if (player == null || !isFormatOfVideo() || !videoId.equals(mFormatVideoId) || !isSabrProtocol()
                || !Helpers.equals(client, mFormatClient)) {
            return;
        }

        String newClient = formatInfo != null ? getClientName(formatInfo) : null;
        boolean isSameClient = formatInfo != null && Helpers.equals(client, newClient);

        if (isSameClient && player.refreshSabr(formatInfo)) {
            Log.d(TAG, "Playing on with the streams fetched again");
            // Told in the failures after it (see StreamRefreshes#addDetails): 3YX0TGGG #3 couldn't tell whether it had run
            //StreamRefreshes.onEnd(videoId, StreamRefreshes.OUTCOME_PLAYED_ON);
            setStreamsExpireTime(formatInfo);
            scheduleStreamsRefresh();
            return;
        }

        //StreamRefreshes.onEnd(videoId, formatInfo == null ? StreamRefreshes.OUTCOME_NOT_FETCHED
        //        : isSameClient ? StreamRefreshes.OUTCOME_REFUSED : StreamRefreshes.OUTCOME_OTHER_CLIENT + ", " + newClient);

        if (formatInfo != null) {
            Log.w(TAG, "The streams fetched again don't fit the ones in use: " + client + " → " + newClient);
        }

        if (reloadOnFailure) {
            reloadVideo(0);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode) {
        deferRestartForKeys();

        return false;
    }

    /**
     * The user presses keys while an engine restart waits: one without a reason is cancelled, as upstream does for the user's navigation.
     * The error fixer's (it has one) is put off till the keys stop (RESTART_AFTER_KEYS_MS): cancelled, the fixes that end in
     * restart_engine never ran while the user pressed keys (TZGYENAR #2, D5ZZKPFW #1 and #3, EQ82C19S #1; GJ60PAC4 #2 played on the
     * dropping format 17 min after). Its start says how long it was put off (see VideoStarts#onReload(String, String, long)).
     */
    private void deferRestartForKeys() {
        if (mRestartDueMs < 0) {
            return;
        }

        long nowMs = SystemClock.elapsedRealtime();
        long delayMs = Math.max(mRestartDueMs - nowMs, RESTART_AFTER_KEYS_MS);

        if (mRestartFirstDueMs < 0) {
            mRestartFirstDueMs = mRestartDueMs;
        }

        mRestartDeferrals++;
        Utils.postDelayed(mRestartEngine, delayMs);
        mRestartDueMs = nowMs + delayMs;
    }

    @Override
    public void onFormatInfo(MediaItemFormatInfo formatInfo) {
        PlaybackView player = getPlayer();

        if (player == null || getVideo() == null) {
            return;
        }

        //VideoStarts.onFormats(getVideo().videoId, getClientName(formatInfo), formatInfo.getCreatedTimeMs());
        //// Before the video takes its formats' live state (see Video#sync): whether it was listed live
        //VideoStarts.onLiveState(getVideo().videoId, VideoStarts.describeLiveState(formatInfo, getVideo().isLive));
        //getVideo().sync(formatInfo);

        mFormatVideoId = getVideo().videoId;
        mFormatClient = getClientName(formatInfo);
        setStreamsExpireTime(formatInfo);

        // TODO: maybe useful
        // Where a live stream's segments begin, for its join (see VideoStateController#setLiveSegmentDurationUs): the manifest made of
        // the formats (SABR's, or DASH's) has one every segment duration from the start of its timeline. A DASH or HLS URL's isn't known.
        //if (mVideoStateController != null) {
        //    boolean isMadeOfFormats = isSabrProtocol()
        //            || isDashProtocol();
        //    mVideoStateController.setLiveSegmentDurationUs(getVideo().videoId,
        //            formatInfo.isLive() && isMadeOfFormats ? formatInfo.getSegmentDurationUs() : -1);
        //}

        //if (!isRefetched) {
        //    VideoStarts.onProtocol(mFormatProtocol); // none: the video isn't played
        //}

        scheduleStreamsRefresh();
    }

    /**
     * Of the video playing (or failing to): null when it has none yet
     */
    public String getFormatClient() {
        return isFormatOfVideo() ? mFormatClient : null;
    }

    /**
     * The formats the player has are of the video: they reached the player (see processFormatInfo). The video before's until then.
     */
    public boolean isFormatOfVideo() {
        return getVideo() != null && mFormatVideoId != null && mFormatVideoId.equals(getVideo().videoId);
    }

    /**
     * The YouTube client's name, e.g. TV
     */
    private static String getClientName(MediaItemFormatInfo formatInfo) {
        MediaItemFormatInfo.ClientInfo client = formatInfo.getClientInfo();

        if (client == null) {
            return null;
        }

        return client instanceof Enum ? ((Enum<?>) client).name() : client.getClientName();
    }

    /**
     * Of a live stream the client says plays, whose formats can't be played for want of its head: why, when the probe of the head got
     * no answer from its server in time, with that server, e.g. "timed out (rr5---sn-4g5e6nzl.googlevideo.com)" (see
     * MediaItemFormatInfo#getLiveHeadFailure). Null for another answer with nothing to play.
     */
    //@VisibleForTesting
    //@Nullable
    //static String getLiveHeadFailure(MediaItemFormatInfo formatInfo) {
    //    return formatInfo.isLive() && "OK".equals(formatInfo.getPlayabilityStatus()) ? formatInfo.getLiveHeadFailure() : null;
    //}

    /**
     * What the formats had, of the ones the player plays from: a live stream's answer may have none of them
     */
    //private static void addMediaDetails(PlayerFailure failure, MediaItemFormatInfo formatInfo) {
    //    failure.detail("live", formatInfo.isLive())
    //            .detail("liveContent", formatInfo.isLiveContent())
    //            .detail("startTimeMs", formatInfo.getStartTimeMs())
    //            .detail("sabrFormats", formatInfo.containsSabrFormats())
    //            .detail("dashFormats", formatInfo.containsDashFormats())
    //            .detail("hlsManifest", formatInfo.containsHlsUrl())
    //            .detail("dashManifest", formatInfo.containsDashUrl())
    //            .detail("urlFormats", formatInfo.containsUrlFormats())
    //            .detail("serverAbrUrl", formatInfo.getServerAbrStreamingUrl() != null);
    //
    //    String headProbe = describeHeadProbe(formatInfo.getLiveHeadFailure(), formatInfo.isLiveHeadProbed());
    //
    //    if (headProbe != null) {
    //        failure.detail("headProbe", headProbe);
    //    }
    //}

    /**
     * Of a failure's formats with no live head (see addMediaDetails): why its probe got none, with its server, e.g. "timed out
     * (rr5---sn-4g5e6nzl.googlevideo.com)"; "not asked: timed out (rr5---sn-4g5e6nzl.googlevideo.com)" for a probe left out because
     * that server had just timed out before. Null when the probe didn't time out: the formats' kinds alone read as a client with
     * nothing to play (VCKH1W13 #1, Z16EV9TS #1).
     */
    @VisibleForTesting
    @Nullable
    static String describeHeadProbe(@Nullable String headFailure, boolean isProbed) {
        if (headFailure == null) {
            return null;
        }

        return isProbed ? headFailure : "not asked: " + headFailure;
    }

    /**
     * Of a client: it's passed over (see ServiceManager#isClientAtBotCheck, isRefusedForVideo)
     */
    @VisibleForTesting
    interface BotCheck {
        boolean isAt(String client);
    }

    /**
     * How #leaveCrawlingServer left the server: its network is skipped, so the reload's stream starts on its next host; or the formats
     * kept were dropped as well, so the reload asks for them again and the server assigns its hosts anew
     */
    static final String LEFT_BY_NEXT_HOST = "next_host";
    static final String LEFT_BY_REFETCH = "refetch_formats";
    /**
     * The video last reloaded off a server (see #leaveCrawlingServer), and that server's host: null for none
     */
    @Nullable
    private String mLeftServerVideoId;
    @Nullable
    private String mLeftServerHost;

    /**
     * Before a reload for a stall whose loads crawled, or hung on a server that answers its other track (see ErrorFixerController's
     * stall fixes): the reload doesn't go to the server the video's last segments were asked of. A reload opens from the formats kept
     * (see FormatInfoWrapper), whose stream starts on its first host again: F5D7BVNY's 20 stall reloads all did, the 14 on TV on the
     * same first server, at 83-640 kbps (#2, #45, #54-#57), where another client's server gave 8-39 Mbps the same minute.<br/>
     * The server's media network is skipped for a while, as one that didn't answer (see GoogleVideoHosts#markNetworkFailed): the
     * reload's stream starts on its next host (see SabrCdnSelector, GoogleVideoFallback#resolve). When that can't move it (the video
     * was asked of another server already, so this one is its next host, a redirect's, or a reload's; or this one was skipped
     * already and is asked again, every host having failed; or the video was reloaded off this very server before and came back to
     * it, its URL naming no other), the formats kept are dropped instead, and the reload's are fetched again: the server assigns its
     * hosts anew, with a new session.
     *
     * @return how it was left (see LEFT_BY_NEXT_HOST), null when it wasn't: no segment asked yet, or not of a media server
     */
    //@Nullable
    //String leaveCrawlingServer() {
    //    String host = FormatAttempts.getLastHost();
    //    Video video = getVideo();
    //
    //    if (host == null || GoogleVideoHosts.getNetwork(host) == null) {
    //        return null;
    //    }
    //
    //    String url = "https://" + host + "/";
    //    String videoId = video != null ? video.videoId : null;
    //    boolean isLeftBefore = videoId != null && videoId.equals(mLeftServerVideoId) && host.equalsIgnoreCase(mLeftServerHost);
    //    boolean isLastResort = FormatAttempts.getHostCount() > 1 || GoogleVideoHosts.isNetworkFailed(url) || isLeftBefore;
    //    mLeftServerVideoId = videoId;
    //    mLeftServerHost = host;
    //
    //    if (!isLastResort) {
    //        GoogleVideoHosts.markNetworkFailed(url);
    //        Log.d(TAG, "The video's loads crawled on %s: its reload starts on its next host", host);
    //        return LEFT_BY_NEXT_HOST;
    //    }
    //
    //    // Not marked: with its other host marked too (e.g. by a crawl cut's move), every host of the URL would be, and the next stream
    //    // would forget them all and start on the first (see SabrCdnSelector#forgetFailuresIfAllFailed). Avoided instead, for a few
    //    // minutes: the new formats' stream isn't started on it for a redirect remembered, nor moved onto it by SABR's redirect when
    //    // the redirect's URL names another network (see GoogleVideoHosts#markNetworkAvoided). PEXQ65WF #18, #19: both reloads went
    //    // straight back to the server that crawled. Told on the start's rows (see MediaNetworks#describe: "left for a crawl").
    //    Log.d(TAG, "The video's loads crawled on %s, not its first server: its reload fetches the formats again", host);
    //    GoogleVideoHosts.markNetworkAvoided(url);
    //    MediaNetworks.onLeft(host);
    //    YouTubeServiceManager.instance().invalidateFormatCache();
    //
    //    return LEFT_BY_REFETCH;
    //}

    /**
     * With the reason told for it (see #reloadVideo(int, String)), none otherwise
     */
    public void reloadVideo(int delayMs) {
        if (getPlayer() == null) {
            return;
        }

        if (getPlayer().isEngineInitialized()) {
            Log.d(TAG, "Reloading the video...");
            Utils.postDelayed(mReloadVideo, delayMs);
        }
    }

    private void disposeActions() {
        MediaServiceManager.instance().disposeActions();
        RxHelper.disposeActions(mRefreshStreamsAction);
        Utils.removeCallbacks(mReloadVideo, mRestartEngine, mRefreshStreams, mStopEndedLive);
        mRestartDueMs = -1;
        mRestartFirstDueMs = -1;
        mRestartDeferrals = 0;
    }

    private boolean isEnded() {
        return getPlayer() != null && getPlayer().getPositionMs() >= getPlayer().getDurationMs();
    }

    /**
     * The live stream that ended is left at its end with nothing loading (see stopPlayback). Not once it plays again.
     */
    private void stopEndedLive() {
        Video video = getVideo();

        if (getPlayer() == null || video == null || !video.isLive || !video.isLiveEnd || getPlayer().getPlayWhenReady()) {
            return;
        }

        Log.d(TAG, "The live stream ended: its player is stopped, nothing more to load: %s", video.videoId);
        mStoppedLiveVideoId = video.videoId;
        getPlayer().resetPlayerState();
    }

    /**
     * Of a live stream that ended, stopped at its end (see stopEndedLive): its player has no media to play, a play loads it again, as
     * what the server has of it now
     */
    @Override
    public void onPlayClicked() {
        Video video = getVideo();

        if (getPlayer() == null || video == null || mStoppedLiveVideoId == null || !mStoppedLiveVideoId.equals(video.videoId)
                || getPlayer().containsMedia()) {
            return;
        }

        mStoppedLiveVideoId = null;
        reloadVideo(0);
    }

    /**
     * Fix stretched video for a couple milliseconds (before the onVideoSizeChanged gets called)
     */
    private void applyAspectRatio(MediaItemFormatInfo formatInfo) {
        if (getPlayer() == null) {
            return;
        }

        // Fix stretched video for a couple milliseconds (before the onVideoSizeChanged gets called)
        if (formatInfo.containsDashFormats()) {
            MediaFormat format = formatInfo.getAdaptiveFormats().get(0);
            int width = format.getWidth();
            int height = format.getHeight();
            boolean isShorts = width < height;
            if (width > 0 && height > 0 && (getPlayerData().getAspectRatio() == PlayerData.ASPECT_RATIO_DEFAULT || isShorts)) {
                getPlayer().setAspectRatio((float) width / height);
            } else {
                getPlayer().setAspectRatio(getPlayerData().getAspectRatio());
            }
        }
    }

    private boolean isSabrProtocol() {
        return getPlayer() != null && getPlayer().getProtocol() == PlayerEngine.PROTOCOL_SABR;
    }
}
