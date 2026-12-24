package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class GoogleVideoHostsTest {
    /**
     * As in the player response fixtures: the host's prefix (rr1, the mvi) differs from the fvip
     */
    private static final String URL = "https://rr1---sn-4gxb5u-qo3l.googlevideo.com/videoplayback?expire=1762756396&itag=18"
            + "&mh=iw&mm=31%2C29&mn=sn-4gxb5u-qo3l%2Csn-3c27sn7y&ms=au%2Crdu&mv=m&mvi=1&pl=25&fvip=8&c=WEB&sig=AOq0QJ8";

    @Before
    public void setUp() {
        GoogleVideoHosts.clearFailedNetworks();
    }

    /**
     * A new process: the networks marked failed by the run before are skipped for what's left of their 30 min, and a new mark is told
     * to the store
     */
    @Test
    public void failedNetworksOfARunBeforeAreSkippedForWhatsLeft() {
        Map<String, Long> failedAgo = new HashMap<>();
        failedAgo.put("sn-4gxb5u-qo3l", 6 * 60 * 1_000L);
        failedAgo.put("sn-3c27sn7y", 31 * 60 * 1_000L);
        List<String> told = new ArrayList<>();
        GoogleVideoHosts.setStore(new GoogleVideoHosts.Store() {
            @Override
            public void onNetworkFailed(String network) {
                told.add(network);
            }

            @Override
            public Map<String, Long> getFailedAgoMs() {
                return failedAgo;
            }
        });

        assertTrue(GoogleVideoHosts.isNetworkFailed(URL));
        assertFalse(GoogleVideoHosts.isNetworkFailed("https://r8---sn-3c27sn7y.googlevideo.com/videoplayback?itag=18"));

        GoogleVideoHosts.markNetworkFailed("https://r8---sn-3c27sn7y.googlevideo.com/videoplayback?itag=18");

        assertEquals(Collections.singletonList("sn-3c27sn7y"), told);
        assertTrue(GoogleVideoHosts.isNetworkFailed("https://r8---sn-3c27sn7y.googlevideo.com/videoplayback?itag=18"));
    }

    @Test
    public void networkOfAHost() {
        assertEquals("sn-4gxb5u-qo3l", GoogleVideoHosts.getNetwork("rr1---sn-4gxb5u-qo3l.googlevideo.com"));
        assertNull(GoogleVideoHosts.getNetwork("www.youtube.com"));
        assertNull(GoogleVideoHosts.getNetwork(null));
    }

    @Test
    public void fallbackUrlIsOnTheFvipHostOfTheSecondNetwork() {
        assertEquals(URL.replace("rr1---sn-4gxb5u-qo3l", "r8---sn-3c27sn7y") + "&fallback_count=1",
                GoogleVideoHosts.toFallbackUrl(URL));
    }

    @Test
    public void fallbackUrlKeepsThePortAndTheFragment() {
        String url = "https://rr1---sn-a.googlevideo.com:8443/videoplayback?mn=sn-a,sn-b&fvip=3#frag";

        assertEquals("https://r3---sn-b.googlevideo.com:8443/videoplayback?mn=sn-a,sn-b&fvip=3&fallback_count=1#frag",
                GoogleVideoHosts.toFallbackUrl(url));
    }

    @Test
    public void noFallbackUrlWithoutFvipOrASecondNetwork() {
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a&fvip=3"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2C&fvip=3"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?fvip=3"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip="));
    }

    @Test
    public void noFallbackUrlForAnotherDomainOrABadHostLabel() {
        assertNull(GoogleVideoHosts.toFallbackUrl("https://example.com/videoplayback?mn=sn-a%2Csn-b&fvip=3"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b.evil.com%2F&fvip=3"));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=3.x"));
        assertNull(GoogleVideoHosts.toFallbackUrl(null));
        assertNull(GoogleVideoHosts.toFallbackUrl("https://rr1---sn-a.googlevideo.com/%"));
    }

    @Test
    public void noFallbackUrlWhenAlreadyOnIt() {
        assertNull(GoogleVideoHosts.toFallbackUrl("https://R3---sn-b.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=3"));
    }

    @Test
    public void redirectorUrlAsksForAWorkingHost() {
        assertEquals(URL.replace("rr1---sn-4gxb5u-qo3l", "redirector") + "&cmo=pf%3D1", GoogleVideoHosts.toRedirectorUrl(URL));
    }

    @Test
    public void redirectorUrlOfAnA1HostNamesItsDomain() {
        assertEquals("https://redirector.googlevideo.com/videoplayback?id=1&cmo=pf%3D1&cmo=td%3Da1.googlevideo.com",
                GoogleVideoHosts.toRedirectorUrl("https://r1---sn-a.c.a1.googlevideo.com/videoplayback?id=1"));
    }

    @Test
    public void noRedirectorUrlForAnotherDomainOrTheRedirectorItself() {
        assertNull(GoogleVideoHosts.toRedirectorUrl("https://rr1---sn-a.example.com/videoplayback?id=1"));
        assertNull(GoogleVideoHosts.toRedirectorUrl("https://redirector.googlevideo.com/videoplayback?id=1&cmo=pf%3D1"));
        assertNull(GoogleVideoHosts.toRedirectorUrl(null));
    }

    @Test
    public void noRedirectorUrlForAManifestOrAPathStyleUrl() {
        assertNull(GoogleVideoHosts.toRedirectorUrl("https://manifest.googlevideo.com/api/manifest/hls_playlist/expire/1/id/x"));
        assertNull(GoogleVideoHosts.toRedirectorUrl("https://rr1---sn-a.googlevideo.com/videoplayback/expire/1/itag/134/sq/5"));
    }

    @Test
    public void sameMediaIgnoresTheRequestsOwnParameters() {
        assertTrue(GoogleVideoHosts.isSameMedia(URL + "&range=0-1000", URL + "&rn=4&sq=7"));
    }

    @Test
    public void sameMediaComparesHostPathAndSignatures() {
        assertFalse(GoogleVideoHosts.isSameMedia(URL, URL.replace("rr1---", "rr2---")));
        assertFalse(GoogleVideoHosts.isSameMedia(URL, URL.replace("/videoplayback", "/videoplayback2")));
        assertFalse(GoogleVideoHosts.isSameMedia(URL, URL.replace("sig=AOq0QJ8", "sig=other")));
        assertFalse(GoogleVideoHosts.isSameMedia(URL, URL + "&lsig=x"));
        assertFalse(GoogleVideoHosts.isSameMedia(URL + "&signature=a", URL + "&signature=b"));
        assertFalse(GoogleVideoHosts.isSameMedia(URL, null));
        assertTrue(GoogleVideoHosts.isSameMedia(URL, URL.replace("rr1---sn-4gxb5u-qo3l", "RR1---sn-4gxb5u-qo3l")));
    }

    @Test
    public void failedNetworkCoversEveryHostOfIt() {
        GoogleVideoHosts.markNetworkFailed(URL);

        assertTrue(GoogleVideoHosts.isNetworkFailed("https://rr7---sn-4gxb5u-qo3l.googlevideo.com/videoplayback?itag=1"));
        assertFalse(GoogleVideoHosts.isNetworkFailed(GoogleVideoHosts.toFallbackUrl(URL)));
        assertFalse(GoogleVideoHosts.isNetworkFailed("https://redirector.googlevideo.com/videoplayback"));
    }

    @Test
    public void hostsWithoutANetworkAreNeverMarked() {
        GoogleVideoHosts.markNetworkFailed("https://redirector.googlevideo.com/videoplayback");
        GoogleVideoHosts.markNetworkFailed("https://example.com/videoplayback");

        assertFalse(GoogleVideoHosts.isNetworkFailed("https://redirector.googlevideo.com/videoplayback"));
        assertFalse(GoogleVideoHosts.isNetworkFailed("https://example.com/videoplayback"));
    }

    /**
     * WE0VWJ64: the same network redirected video after video ("network redirected 2 s ago"), and nothing kept where to
     */
    @Test
    public void aNetworkThatRedirectedSaysWhereItsStreamsEndedUp() {
        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 1_000));

        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr4", "sn-b"), 1_000);

        // Any host of the network, whatever its request's parameters
        GoogleVideoHosts.Redirected end = GoogleVideoHosts.getRedirectEnd(url("rr7", "sn-a") + "&rn=3", 13_000);
        assertEquals("sn-a", end.fromNetwork);
        assertEquals("sn-b", end.network);
        assertEquals(12_000, end.agoMs);
        // Where it ended up didn't redirect
        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr4", "sn-b"), 13_000));
    }

    /**
     * Its starts' init requests were redirected one to three times in a row: the last network is where they ended up
     */
    @Test
    public void redirectsInARowEndAtTheLastNetwork() {
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr1", "sn-b"), 1_000);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-b"), url("rr1", "sn-c"), 1_500);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-c"), url("rr1", "sn-d"), 2_000);

        GoogleVideoHosts.Redirected end = GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 3_000);

        assertEquals("sn-d", end.network);
        assertEquals(2_000, end.agoMs); // the first network's
        assertEquals("sn-d", GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-b"), 3_000).network);
    }

    @Test
    public void redirectsThatComeBackRoundOrGoOnHaveNoEnd() {
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr1", "sn-b"), 1_000);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-b"), url("rr1", "sn-a"), 1_500);

        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 2_000));

        GoogleVideoHosts.clearFailedNetworks();
        String[] networks = {"sn-a", "sn-b", "sn-c", "sn-d", "sn-e", "sn-f"};

        for (int i = 0; i + 1 < networks.length; i++) {
            GoogleVideoHosts.markNetworkRedirected(url("rr1", networks[i]), url("rr1", networks[i + 1]), 1_000);
        }

        // Five in a row: further than it's followed
        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 2_000));
        assertEquals("sn-f", GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-b"), 2_000).network);
    }

    @Test
    public void aRedirectIsForgottenAfterAWhile() {
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr1", "sn-b"), 1_000);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-b"), url("rr1", "sn-c"), 1_000 + GoogleVideoHosts.REDIRECT_TTL_MS);

        // Both still hold: through the second
        assertEquals("sn-c", GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 1_000 + GoogleVideoHosts.REDIRECT_TTL_MS).network);
        // The first one's time is up: nothing known of its network. The second's still holds.
        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 1_001 + GoogleVideoHosts.REDIRECT_TTL_MS));
        assertEquals("sn-c", GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-b"), 1_001 + GoogleVideoHosts.REDIRECT_TTL_MS).network);
    }

    /**
     * To another server of the same network, or to or from a host that names none: nothing of networks
     */
    @Test
    public void aRedirectWithinANetworkOrWithoutOneIsntKept() {
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr5", "sn-a"), 1_000);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), "https://redirector.googlevideo.com/videoplayback", 1_000);
        GoogleVideoHosts.markNetworkRedirected(null, url("rr1", "sn-b"), 1_000);
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), null, 1_000);

        assertNull(GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"), 2_000));
        assertNull(GoogleVideoHosts.getRedirectEnd("https://www.youtube.com/watch", 2_000));
        assertNull(GoogleVideoHosts.getRedirectEnd(null, 2_000));
    }

    /**
     * A stream started on its other host for a redirect is told once, with its first request to that host
     */
    @Test
    public void aRedirectFollowedIsToldOnceToItsHostsFirstRequest() {
        GoogleVideoHosts.markNetworkRedirected(url("rr1", "sn-a"), url("rr4", "sn-b"));
        GoogleVideoHosts.Redirected end = GoogleVideoHosts.getRedirectEnd(url("rr1", "sn-a"));

        GoogleVideoHosts.onRedirectFollowed(url("r8", "sn-b"), end);

        assertNull(GoogleVideoHosts.pollRedirectFollowed(url("rr1", "sn-a")));
        assertEquals("sn-a", GoogleVideoHosts.pollRedirectFollowed(url("R8", "sn-b") + "&rn=1").fromNetwork);
        assertNull(GoogleVideoHosts.pollRedirectFollowed(url("r8", "sn-b")));
    }

    private static String url(String server, String network) {
        return "https://" + server + "---" + network + ".googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=8";
    }
}
