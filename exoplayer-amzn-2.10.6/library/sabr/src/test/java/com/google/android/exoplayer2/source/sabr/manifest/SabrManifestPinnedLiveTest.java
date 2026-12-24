package com.google.android.exoplayer2.source.sabr.manifest;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

import java.util.Collections;

/**
 * A live stream with its DVR turned off (YouTube's "Station" is one) is played at one position only, 10 s behind its head: a rewind
 * of 80 s held the picture for 3.8 s and played on from the live edge (upstream SmartTube #6597, 2026-12-09). The manifest says so
 * from its answer (see SabrManifest#isPinnedToLiveEdge), and the app makes no seek back on it.
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrManifestPinnedLiveTest {
    @Test
    public void aLiveStreamWithItsDvrOffIsPinned() {
        assertTrue(manifest(true, true).isPinnedToLiveEdge());
    }

    @Test
    public void aLiveStreamWithItsDvrOnIsntPinned() {
        assertFalse(manifest(true, false).isPinnedToLiveEdge());
    }

    /**
     * E.g. one that ended, played as a video: it's rewound as any video
     */
    @Test
    public void aVideoThatIsntLiveIsntPinned() {
        assertFalse(manifest(false, true).isPinnedToLiveEdge());
        assertFalse(manifest(false, false).isPinnedToLiveEdge());
    }

    /**
     * Its audio format as TV answers it (no URL, no index range)
     */
    private static SabrManifest manifest(boolean isLive, boolean isLiveDvrDisabled) {
        MediaFormat format = mock(MediaFormat.class);
        when(format.getITag()).thenReturn("140");
        when(format.getMimeType()).thenReturn("audio/mp4; codecs=\"mp4a.40.2\"");
        when(format.getTargetDurationSec()).thenReturn(isLive ? 5 : 0);
        when(format.getGlobalSegmentList()).thenReturn(null); // a mock's empty list is an OTF format's
        when(format.getSegmentUrlList()).thenReturn(null);

        MediaItemFormatInfo formatInfo = mock(MediaItemFormatInfo.class);
        MediaItemFormatInfo.ClientInfo clientInfo = mock(MediaItemFormatInfo.ClientInfo.class);
        when(clientInfo.getClientName()).thenReturn("TVHTML5");
        when(clientInfo.getClientVersion()).thenReturn("test");
        when(clientInfo.getOsName()).thenReturn("");
        when(clientInfo.getOsVersion()).thenReturn("");
        when(formatInfo.getClientInfo()).thenReturn(clientInfo);
        when(formatInfo.getLengthSeconds()).thenReturn(isLive ? "0" : "60");
        when(formatInfo.isLive()).thenReturn(isLive);
        when(formatInfo.isLiveDvrEnabled()).thenReturn(!isLiveDvrDisabled);
        when(formatInfo.getVideoId()).thenReturn("iioKLQTmkIk");
        when(formatInfo.getServerAbrStreamingUrl()).thenReturn("https://media.example/videoplayback");
        when(formatInfo.getVideoPlaybackUstreamerConfig()).thenReturn("Cg==");
        when(formatInfo.getAdaptiveFormats()).thenReturn(Collections.singletonList(format));
        when(formatInfo.getSubtitles()).thenReturn(Collections.emptyList());
        when(formatInfo.getStartSegmentTimeUs()).thenReturn(361_090_961_000L);
        when(formatInfo.getStartSegmentNum()).thenReturn(72_217);
        when(formatInfo.getSegmentDurationUs()).thenReturn(5_000_092);

        return new SabrManifestParser().parse(formatInfo);
    }
}
