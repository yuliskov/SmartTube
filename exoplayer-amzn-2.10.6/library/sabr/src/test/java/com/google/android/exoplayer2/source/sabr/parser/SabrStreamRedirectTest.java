package com.google.android.exoplayer2.source.sabr.parser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.SabrRedirect;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.testutil.FakeExtractorInput;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A SABR redirect moves its stream, and is kept for the next streams (see GoogleVideoHosts#markNetworkRedirected). WE0VWJ64: 35 of 72
 * starts were redirected, the same network video after video, and where to was kept nowhere.
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrStreamRedirectTest {
    private static final String FIRST_URL = "https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b";
    private static final String REDIRECT_URL = "https://rr4---sn-c.googlevideo.com/videoplayback?rm=sn-a";

    @Before
    public void setUp() {
        GoogleVideoHosts.clearFailedNetworks();
    }

    @After
    public void tearDown() {
        SabrStream.setRedirectListener(null);
        GoogleVideoHosts.clearFailedNetworks();
    }

    @Test
    public void aRedirectMovesTheStreamAndIsKeptForTheNextOnes() throws Exception {
        List<String> told = new ArrayList<>();
        SabrStream.setRedirectListener((fromUrl, toUrl) -> told.addAll(Arrays.asList(fromUrl, toUrl)));
        SabrStream sabrStream = newStream();

        read(sabrStream, redirect(REDIRECT_URL));

        assertEquals(REDIRECT_URL, sabrStream.getUrl());
        assertEquals(Arrays.asList(FIRST_URL, REDIRECT_URL), told);
        GoogleVideoHosts.Redirected end = GoogleVideoHosts.getRedirectEnd(FIRST_URL);
        assertEquals("sn-a", end.fromNetwork);
        assertEquals("sn-c", end.network);
    }

    /**
     * The listener is the app's: one that fails doesn't stop the stream, nor what's kept of the redirect
     */
    @Test
    public void aListenerThatFailsLeavesTheRedirectKept() throws Exception {
        SabrStream.setRedirectListener((fromUrl, toUrl) -> {
            throw new IllegalStateException("test");
        });
        SabrStream sabrStream = newStream();

        read(sabrStream, redirect(REDIRECT_URL));

        assertEquals(REDIRECT_URL, sabrStream.getUrl());
        assertEquals("sn-c", GoogleVideoHosts.getRedirectEnd(FIRST_URL).network);
    }

    /**
     * To another server of the same network: the stream moves, and nothing is kept of networks
     */
    @Test
    public void aRedirectWithinItsNetworkMovesTheStreamOnly() throws Exception {
        SabrStream sabrStream = newStream();
        String sameNetworkUrl = "https://rr6---sn-a.googlevideo.com/videoplayback?rm=sn-a";

        read(sabrStream, redirect(sameNetworkUrl));

        assertEquals(sameNetworkUrl, sabrStream.getUrl());
        assertNull(GoogleVideoHosts.getRedirectEnd(FIRST_URL));
    }

    /**
     * The video's stream is redirected: the audio's, at the same URL, goes there too, with no request of its own to be told so
     * (WE0VWJ64 12:55:02: the audio hung on a host the video had already been sent away from)
     */
    @Test
    public void theOtherTracksStreamFollowsARedirect() throws Exception {
        SabrManifest manifest = manifest();
        SabrStream video = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        SabrStream audio = manifest.getSabrStream(C.TRACK_TYPE_AUDIO);

        read(video, redirect(REDIRECT_URL));

        assertEquals(REDIRECT_URL, video.getUrl());
        assertEquals(REDIRECT_URL, audio.getUrl());
    }

    /**
     * The audio's stream is elsewhere by now (it moved to its next host): it stays there
     */
    @Test
    public void aStreamElsewhereDoesntFollowTheRedirect() throws Exception {
        SabrManifest manifest = manifest();
        SabrStream video = manifest.getSabrStream(C.TRACK_TYPE_VIDEO);
        SabrStream audio = manifest.getSabrStream(C.TRACK_TYPE_AUDIO);
        String elsewhere = "https://rr2---sn-b.googlevideo.com/videoplayback?mn=sn-a%2Csn-b";
        audio.setServerAbrStreamingUrl(elsewhere);

        read(video, redirect(REDIRECT_URL));

        assertEquals(REDIRECT_URL, video.getUrl());
        assertEquals(elsewhere, audio.getUrl());
    }

    private static SabrManifest manifest() {
        return new SabrManifest(
                C.TIME_UNSET, 60_000, 1_500, false,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                Collections.emptyList(), FIRST_URL, "", null, "test",
                ClientInfo.getDefaultInstance(), (String) null);
    }

    private static SabrStream newStream() {
        return new SabrStream(FIRST_URL, "", ClientInfo.getDefaultInstance(), -1, -1, -1, null, false, "test", C.TIME_UNSET);
    }

    private static byte[] redirect(String url) throws Exception {
        return part(UMPPartId.SABR_REDIRECT, SabrRedirect.newBuilder().setRedirectUrl(url).build().toByteArray());
    }

    /**
     * Ids and sizes below 128: a one-byte varint each
     */
    private static byte[] part(int partId, byte[] payload) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(partId);
        out.write(payload.length);
        out.write(payload);

        return out.toByteArray();
    }

    private static void read(SabrStream sabrStream, byte[] response) throws Exception {
        SabrExtractorInput input = new SabrExtractorInput(sabrStream);
        input.init(new FakeExtractorInput.Builder().setData(response).build());
        byte[] buffer = new byte[16];

        while (input.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
            // no media in it
        }
    }
}
