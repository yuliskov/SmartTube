package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.extractor.DefaultExtractorInput;
import com.google.android.exoplayer2.extractor.ExtractorInput;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.parser.SabrProcessor;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.models.FormatSelector;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.SabrPart;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.util.Util;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * YouTube holds some streams of its web clients (WEB, MWEB, WEB_EMBED, WEB_SAFARI) for a viewer who isn't signed in: the first init
 * request of each track is answered at once with no media, a context to send from then on and a wait, 4.8 s mostly (up to 12 s), and the
 * media comes only then (see DefaultSabrChunkSource#maybeWaitForInit). The wait counts down from that first request, whatever is asked
 * meanwhile: E0DJGVMV's f7GswkogsOY asked again 1.4 s later and was told 3.4 s. 34 of the 71 such starts in the submissions saved by
 * 2026-12-30 were held so, 5.4 s and more each.<br/>
 * A video whose formats came ahead of its start has that request sent ahead too (see #ask), and its start goes on with what the answer
 * gave (see #restore): it waits what's left of the hold, nothing when it's over. As the same stream's second request, for the server.
 */
public final class SabrHeldStart {
    private static final String TAG = SabrHeldStart.class.getSimpleName();
    /**
     * Player answers asked for ahead: a card's, the next video's and the queue's, one before them
     */
    private static final int MAX_KEPT = 4;
    /**
     * A redirect's answer has nothing else in it: its server is asked next
     */
    private static final int MAX_REQUESTS = 3;
    /**
     * By the player answer's URL (each names its own session), what each track's answer gave, by the track's type. Empty for one asked
     * and not answered yet, or not held.
     */
    private static final Map<String, Map<Integer, Held>> sKept = new LinkedHashMap<String, Map<Integer, Held>>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Map<Integer, Held>> eldest) {
            return size() > MAX_KEPT;
        }
    };
    @Nullable
    private static volatile Listener sListener;

    /**
     * Told each track's hold a start goes on with, e.g. for the app's timing of video starts. On the playback thread.
     */
    public interface Listener {
        /**
         * @param askedMs the wait the server asked for ahead of the start
         * @param agoMs   how long ago it did
         * @param leftMs  what's left of it, 0 for none
         */
        void onHeldAhead(int askedMs, long agoMs, long leftMs);
    }

    /**
     * Of a track, the answer that held it
     */
    private static final class Held {
        final SabrProcessor.SessionState state;
        final int waitMs;
        /**
         * In the time of SystemClock#elapsedRealtime
         */
        final long toldMs;
        /**
         * The manifest's requests so far: the start's go on from it
         */
        final int requestNumber;

        Held(SabrProcessor.SessionState state, int waitMs, long toldMs, int requestNumber) {
            this.state = state;
            this.waitMs = waitMs;
            this.toldMs = toldMs;
            this.requestNumber = requestNumber;
        }
    }

    private SabrHeldStart() {
    }

    public static void setListener(@Nullable Listener listener) {
        sListener = listener;
    }

    /**
     * Sends the first init request of each track, once for a player answer. Blocks till the audio's is answered (its read timeout is the
     * factory's), the video's goes on a thread of its own. An answer that isn't held has media: it's left at its first part.
     *
     * @param manifest of the video, not the one it will be played with
     * @param video the format it will be played in, or any: the hold isn't a format's. Null for none.
     * @param audio as the video's
     */
    public static void ask(SabrManifest manifest, DataSource.Factory dataSourceFactory, @Nullable Format video, @Nullable Format audio) {
        String url = manifest.getSignedUrl();

        if (url == null || manifest.isLive() || (video == null && audio == null)) {
            return;
        }

        synchronized (sKept) {
            if (sKept.containsKey(url)) {
                return;
            }

            sKept.put(url, new HashMap<>());
        }

        // Both tracks first: each one's request names the other's format too, as the player's
        if (video != null) {
            prepare(manifest, C.TRACK_TYPE_VIDEO, new FormatSelector("selected_video", false, video));
        }

        if (audio != null) {
            prepare(manifest, C.TRACK_TYPE_AUDIO, new FormatSelector("selected_audio", false, audio));
        }

        if (video != null && audio != null) {
            Thread thread = new Thread(() -> askTrack(manifest, dataSourceFactory, C.TRACK_TYPE_VIDEO, url), TAG);
            thread.setDaemon(true);
            thread.start();
        }

        askTrack(manifest, dataSourceFactory, audio != null ? C.TRACK_TYPE_AUDIO : C.TRACK_TYPE_VIDEO, url);
    }

    /**
     * The track's stream of a start goes on with the answer it got ahead, if one was held: it sends the contexts and the cookie of it from
     * its first request on, which waits what's left (see SabrStream#getHeldUntilMs)
     *
     * @param signedUrl the player answer's
     * @return the requests sent ahead for it, -1 for none
     */
    public static int restore(@Nullable String signedUrl, int trackType, SabrStream stream) {
        Held held;

        synchronized (sKept) {
            Map<Integer, Held> tracks = signedUrl != null ? sKept.get(signedUrl) : null;
            held = tracks != null ? tracks.get(trackType) : null;
        }

        if (held == null) {
            return -1;
        }

        long nowMs = SystemClock.elapsedRealtime();
        long leftMs = Math.max(0, held.toldMs + held.waitMs - nowMs);
        stream.setSessionState(held.state);
        stream.setHeldUntilMs(held.toldMs + held.waitMs);
        Log.d(TAG, "The server held it %s ms, asked %s ms ago: %s ms left, track=%s", held.waitMs, nowMs - held.toldMs, leftMs, trackType);
        Listener listener = sListener;

        if (listener != null) {
            listener.onHeldAhead(held.waitMs, nowMs - held.toldMs, leftMs);
        }

        return held.requestNumber;
    }

    private static void prepare(SabrManifest manifest, int trackType, FormatSelector formatSelector) {
        SabrStream stream = manifest.getSabrStream(trackType);
        stream.setAhead();
        stream.setFormatSelector(formatSelector);
    }

    private static void askTrack(SabrManifest manifest, DataSource.Factory dataSourceFactory, int trackType, String signedUrl) {
        try {
            SabrStream stream = manifest.getSabrStream(trackType);

            for (int i = 0; i < MAX_REQUESTS; i++) {
                String url = stream.getUrl();

                if (!isMediaLess(manifest, dataSourceFactory, trackType, stream)) {
                    return; // it isn't held
                }

                int waitMs = stream.getBackoffTimeMs();

                if (stream.hasResponsePolicy() && waitMs > 0) {
                    keep(signedUrl, trackType, new Held(stream.getSessionState(), waitMs, SystemClock.elapsedRealtime(),
                            manifest.getSabrRequestNumber()));
                    return;
                }

                if (url == null || url.equals(stream.getUrl())) {
                    return;
                }
            }
        } catch (IOException | InterruptedException | RuntimeException e) { // only a head start: the start asks for itself
            Log.e(TAG, "Can't ask ahead: %s", e.getMessage());
        }
    }

    /**
     * Its answer ended without media of any format
     */
    private static boolean isMediaLess(SabrManifest manifest, DataSource.Factory dataSourceFactory, int trackType, SabrStream stream)
            throws IOException, InterruptedException {
        DataSource dataSource = dataSourceFactory.createDataSource();

        try {
            long length = dataSource.open(new DataSpec(Uri.parse(manifest.getRequestUrl(trackType)), DataSpec.HTTP_METHOD_POST,
                    manifest.createVideoPlaybackAbrRequest(trackType, true).toByteArray(), 0, 0, C.LENGTH_UNSET, null, 0,
                    DefaultSabrChunkSource.createSabrHeaders()));
            ExtractorInput input = new DefaultExtractorInput(dataSource, 0, length);
            stream.onResponseStart();

            for (SabrPart part = stream.parse(input); part != null; part = stream.parse(input)) {
                if (!(part instanceof PoTokenStatusSabrPart)) {
                    return false;
                }
            }

            return true;
        } finally {
            Util.closeQuietly(dataSource);
        }
    }

    private static void keep(String signedUrl, int trackType, Held held) {
        Log.d(TAG, "The server holds it %s ms, asked ahead of its start, track=%s", held.waitMs, trackType);

        synchronized (sKept) {
            Map<Integer, Held> tracks = sKept.get(signedUrl);

            if (tracks != null) {
                tracks.put(trackType, held);
            }
        }
    }
}
