package com.google.android.exoplayer2.source.sabr.manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.VideoPlaybackAbrRequest;
import com.google.protobuf.ByteString;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A refused request says how its session came (see SabrManifest#describeRequest): a refusal 38-95 ms into a new session (0CW972QK,
 * H8ZP1GPV) didn't come again with sessions the app asked for, and the server's asks, with their reload token, were the difference left
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrManifestSessionTest {
    @Test
    public void audioAndVideoReuseTheConfigUntilTheSessionChanges() {
        SabrManifest manifest = new SabrManifestParser().parse(formatInfo());
        manifest.getSabrStream(C.TRACK_TYPE_AUDIO);
        manifest.getSabrStream(C.TRACK_TYPE_VIDEO);

        VideoPlaybackAbrRequest audio = manifest.createVideoPlaybackAbrRequest(C.TRACK_TYPE_AUDIO, true);
        VideoPlaybackAbrRequest video = manifest.createVideoPlaybackAbrRequest(C.TRACK_TYPE_VIDEO, false);
        assertEquals(ByteString.copyFrom(new byte[]{10}), audio.getVideoPlaybackUstreamerConfig());
        assertSame(audio.getVideoPlaybackUstreamerConfig(), video.getVideoPlaybackUstreamerConfig());

        manifest.refreshSession("https://media.example/videoplayback?n=2", "-_8=", null);
        VideoPlaybackAbrRequest refreshed = manifest.createVideoPlaybackAbrRequest(C.TRACK_TYPE_AUDIO, false);
        assertEquals(ByteString.copyFrom(new byte[]{-5, -1}), refreshed.getVideoPlaybackUstreamerConfig());
        assertEquals(ByteString.copyFrom(new byte[]{10}), audio.getVideoPlaybackUstreamerConfig());
    }

    @Test
    public void eachSessionSaysHowItCame() {
        SabrManifest manifest = new SabrManifestParser().parse(formatInfo());
        manifest.setSessionRefresher((token, callback) -> callback.onSession(new SabrSession("https://media.example/videoplayback?n=2",
                "Cg==", null, manifest.getClientInfo(), Collections.emptySet())));

        assertEquals(SabrManifest.SESSION_FIRST, manifest.getSessionOrigin());

        manifest.requestSessionRefresh(manifest.getSessionId(), "reload-token");

        assertEquals(1, manifest.getSessionId());
        assertEquals(SabrManifest.SESSION_ASKED_WITH_TOKEN, manifest.getSessionOrigin());

        // Fetched again before they expire (see SabrManifestParser#refresh)
        manifest.refreshSession("https://media.example/videoplayback?n=3", "Cg==", null);

        assertEquals(SabrManifest.SESSION_REFETCHED, manifest.getSessionOrigin());
    }

    /**
     * KQTV8EAX #2: the requests crawled on host after host (see the app's CrawlCutDataSource). A new session is asked for and swapped in,
     * the requests not held for it as for a server's ask; not again soon after, a line that slowed for good crawling with every session.
     */
    @Test
    public void aRenewalForCrawlingRequestsSwapsInANewSession() {
        SabrManifest manifest = new SabrManifestParser().parse(formatInfo());
        manifest.setSessionRefresher((token, callback) -> callback.onSession(new SabrSession("https://media.example/videoplayback?n=2",
                "Cg==", null, manifest.getClientInfo(), Collections.emptySet())));

        assertTrue(manifest.requestSessionRenewal(0));
        assertEquals(1, manifest.getSessionId());
        assertEquals(SabrManifest.SESSION_RENEWED, manifest.getSessionOrigin());
        assertFalse(manifest.isSessionRefreshPending());

        // A request of the session before: the next one has the new one
        assertFalse(manifest.requestSessionRenewal(0));
        // Crawling again soon after
        assertFalse(manifest.requestSessionRenewal(1));

        SystemClock.sleep(SabrManifest.MIN_RENEWAL_INTERVAL_MS);
        assertTrue(manifest.requestSessionRenewal(1));
        assertEquals(2, manifest.getSessionId());
    }

    /**
     * The renewal's session was fetched without the server's reload token: its ask soon after isn't taken for a session that didn't help,
     * which fails the stream
     */
    @Test
    public void aServersAskSoonAfterARenewalGetsANewSession() {
        SabrManifest manifest = new SabrManifestParser().parse(formatInfo());
        manifest.setSessionRefresher((token, callback) -> callback.onSession(new SabrSession("https://media.example/videoplayback?n=2",
                "Cg==", null, manifest.getClientInfo(), Collections.emptySet())));
        manifest.requestSessionRenewal(0);

        assertTrue(manifest.requestSessionRefresh(1, "reload-token"));
        assertEquals(2, manifest.getSessionId());
        assertEquals(SabrManifest.SESSION_ASKED_WITH_TOKEN, manifest.getSessionOrigin());
    }

    /**
     * No session came (e.g. the fetch failed): the one in use goes on, and the stream isn't failed for it
     */
    @Test
    public void aRenewalWithNoSessionKeepsTheOneInUse() {
        SabrManifest manifest = new SabrManifestParser().parse(formatInfo());
        manifest.setSessionRefresher((token, callback) -> callback.onSession(token != null
                ? new SabrSession("https://media.example/videoplayback?n=2", "Cg==", null, manifest.getClientInfo(), Collections.emptySet())
                : null));

        assertTrue(manifest.requestSessionRenewal(0));
        assertEquals(0, manifest.getSessionId());
        assertEquals(SabrManifest.SESSION_FIRST, manifest.getSessionOrigin());

        assertTrue(manifest.requestSessionRefresh(0, "reload-token"));
        assertEquals(1, manifest.getSessionId());
    }

    /**
     * YB67TAES #2: a crawl's record said a session was asked for, and nothing said why none came. The reason is told (see
     * SabrManifest.SessionRenewalListener), not for one that's swapped in.
     */
    @Test
    public void aRenewalThatIsntSwappedInTellsWhy() {
        java.util.List<String> told = new java.util.ArrayList<>();
        SabrManifest.setSessionRenewalListener(told::add);

        try {
            SabrManifest noSession = new SabrManifestParser().parse(formatInfo());
            noSession.setSessionRefresher((token, callback) -> callback.onSession(null));
            assertTrue(noSession.requestSessionRenewal(0));
            assertEquals(Collections.singletonList(SabrManifest.RENEWAL_NONE_CAME), told);

            // The fetch couldn't be started: none came either, and none was asked for
            told.clear();
            SabrManifest noStart = new SabrManifestParser().parse(formatInfo());
            noStart.setSessionRefresher((token, callback) -> {
                throw new IllegalStateException("test");
            });
            assertFalse(noStart.requestSessionRenewal(0));
            assertEquals(Collections.singletonList(SabrManifest.RENEWAL_NONE_CAME), told);

            // Another session was swapped in before the one asked for came
            told.clear();
            SabrManifest late = new SabrManifestParser().parse(formatInfo());
            SabrManifest.SessionCallback[] pending = new SabrManifest.SessionCallback[1];
            late.setSessionRefresher((token, callback) -> pending[0] = callback);
            assertTrue(late.requestSessionRenewal(0));
            late.refreshSession("https://media.example/videoplayback?n=3", "Cg==", null);
            assertFalse(pending[0].onSession(new SabrSession("https://media.example/videoplayback?n=2", "Cg==", null,
                    late.getClientInfo(), Collections.emptySet())));
            assertEquals(Collections.singletonList(SabrManifest.RENEWAL_CAME_LATE), told);

            told.clear();
            SabrManifest renewed = new SabrManifestParser().parse(formatInfo());
            renewed.setSessionRefresher((token, callback) -> callback.onSession(new SabrSession(
                    "https://media.example/videoplayback?n=2", "Cg==", null, renewed.getClientInfo(), Collections.emptySet())));
            assertTrue(renewed.requestSessionRenewal(0));
            assertEquals(Collections.emptyList(), told);
        } finally {
            SabrManifest.setSessionRenewalListener(null);
        }
    }

    @Test
    public void theRequestSaysHowItsSessionCame() {
        assertEquals("init, video none, audio none, selected none, session 2 (server-asked)",
                SabrManifest.describeRequest(VideoPlaybackAbrRequest.newBuilder().build(), true, 2, SabrManifest.SESSION_ASKED));
    }

    private static MediaItemFormatInfo formatInfo() {
        MediaItemFormatInfo formatInfo = mock(MediaItemFormatInfo.class);
        MediaItemFormatInfo.ClientInfo clientInfo = mock(MediaItemFormatInfo.ClientInfo.class);
        when(clientInfo.getClientName()).thenReturn("TVHTML5");
        when(clientInfo.getClientVersion()).thenReturn("test");
        when(clientInfo.getOsName()).thenReturn("");
        when(clientInfo.getOsVersion()).thenReturn("");
        when(formatInfo.getClientInfo()).thenReturn(clientInfo);
        when(formatInfo.getLengthSeconds()).thenReturn("60");
        when(formatInfo.getVideoId()).thenReturn("Hf-CqpBeDs0");
        when(formatInfo.getServerAbrStreamingUrl()).thenReturn("https://media.example/videoplayback?n=1");
        when(formatInfo.getVideoPlaybackUstreamerConfig()).thenReturn("Cg==");
        when(formatInfo.getAdaptiveFormats()).thenReturn(Collections.emptyList());
        when(formatInfo.getSubtitles()).thenReturn(Collections.emptyList());

        return formatInfo;
    }
}
