package com.google.android.exoplayer2.source.sabr.manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import java.util.Collections;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * Which of the signed URL's hosts each track's stream is on: they leave one and return to it together (see SabrManifest#maybeUseNextCdn,
 * #returnToCdn), but for a track that went to the one that has its segments alone (see SabrManifest#moveToHost)
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrManifestHostTest {
    private static final String PRIMARY_URL =
            "https://rr1---sn-primary.googlevideo.com/videoplayback?"
                    + "mn=sn-primary%2Csn-secondary&fvip=4&sig=signed";
    private static final String FALLBACK_HOST = "r4---sn-secondary.googlevideo.com";
    private static final String FALLBACK_URL =
            "https://" + FALLBACK_HOST + "/videoplayback?"
                    + "mn=sn-primary%2Csn-secondary&fvip=4&sig=signed&fallback_count=1";
    private SabrManifest manifest;
    private SabrStream video;
    private SabrStream audio;

    @Before
    public void setUp() {
        GoogleVideoHosts.clearFailedNetworks();
        manifest = new SabrManifestParser().parse(formatInfo());
        video = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        audio = manifest.getSabrStream(C.TRACK_TYPE_AUDIO);
    }

    @Test
    public void theTracksLeaveAHostAndReturnToItTogether() {
        assertTrue(manifest.maybeUseNextCdn(PRIMARY_URL + "&rn=1", HostFailure.UNANSWERED));
        assertUrls(FALLBACK_URL, FALLBACK_URL);

        manifest.returnToCdn(C.TRACK_TYPE_VIDEO, PRIMARY_URL + "&rn=1");
        assertUrls(PRIMARY_URL, PRIMARY_URL);
    }

    /**
     * The other track was never on the host that answered after all
     */
    @Test
    public void aTrackThatWentToAHostAloneLeavesItAndReturnsAlone() {
        assertTrue(manifest.moveToHost(C.TRACK_TYPE_VIDEO, FALLBACK_HOST));
        assertUrls(FALLBACK_URL, PRIMARY_URL);

        assertTrue(manifest.maybeUseNextCdn(FALLBACK_URL + "&rn=2", HostFailure.UNANSWERED));
        assertUrls(PRIMARY_URL, PRIMARY_URL);
        assertTrue(GoogleVideoHosts.isNetworkFailed(FALLBACK_URL));

        manifest.returnToCdn(C.TRACK_TYPE_VIDEO, FALLBACK_URL + "&rn=2");
        assertUrls(FALLBACK_URL, PRIMARY_URL);
        assertFalse(GoogleVideoHosts.isNetworkFailed(FALLBACK_URL));
    }

    /**
     * Taken back to the host that redirects, it would go round with no wait between (see SabrCdnSelector#maybeAdvance)
     */
    @Test
    public void aTrackARedirectSentToTheOtherHostIsntTakenBack() {
        String redirected = "https://" + FALLBACK_HOST + "/videoplayback?sig=redirected";
        video.setServerAbrStreamingUrl(redirected);

        assertFalse(manifest.maybeUseNextCdn(redirected + "&rn=3", HostFailure.CONNECTION));
        assertUrls(redirected, PRIMARY_URL);
    }

    private void assertUrls(String videoUrl, String audioUrl) {
        assertEquals(videoUrl, video.getUrl());
        assertEquals(audioUrl, audio.getUrl());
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
        when(formatInfo.getServerAbrStreamingUrl()).thenReturn(PRIMARY_URL);
        when(formatInfo.getVideoPlaybackUstreamerConfig()).thenReturn("Cg==");
        when(formatInfo.getAdaptiveFormats()).thenReturn(Collections.emptyList());
        when(formatInfo.getSubtitles()).thenReturn(Collections.emptyList());

        return formatInfo;
    }
}
