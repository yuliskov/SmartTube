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
    /**
     * Two answers for a video, 2026-12-23: the same first server, another second one
     */
    @Test
    public void aUrlIsGivenAnothersServers() {
        String url = "https://rr5---sn-first.googlevideo.com/videoplayback?expire=9&mn=sn-first%2Csn-second&fvip=3&mh=ab&itag=315&sparams=expire%2Citag"
                + "&sig=S&lsparams=mh%2Cmn&lsig=L";
        String other = "https://rr5---sn-first.googlevideo.com/videoplayback?expire=8&mn=sn-first%2Csn-third&fvip=2&mh=ab&sabr=1&sparams=expire%2Csabr"
                + "&sig=T&lsparams=mh%2Cmn&lsig=M";

        assertEquals("https://rr5---sn-first.googlevideo.com/videoplayback?expire=9&itag=315&sparams=expire%2Citag&sig=S"
                + "&mn=sn-first%2Csn-third&fvip=2&mh=ab&lsparams=mh%2Cmn&lsig=M", GoogleVideoHosts.withServersOf(url, other));
        assertEquals("https://r2---sn-third.googlevideo.com/videoplayback?expire=9&itag=315&sparams=expire%2Citag&sig=S"
                + "&mn=sn-first%2Csn-third&fvip=2&mh=ab&lsparams=mh%2Cmn&lsig=M&fallback_count=1",
                GoogleVideoHosts.withServersOf(url, GoogleVideoHosts.toFallbackUrl(other)));
        assertNull(GoogleVideoHosts.withServersOf(url, "https://rr5---sn-first.googlevideo.com/videoplayback?expire=8"));
        assertNull(GoogleVideoHosts.withServersOf(null, other));
        assertNull(GoogleVideoHosts.withServersOf(url, null));
    }

    @Test
    public void aRedirectsHostIsTheFallbacksServer() {
        assertTrue(GoogleVideoHosts.isSameServer("rr5---sn-x.googlevideo.com", "r5---sn-x.googlevideo.com"));
        assertTrue(GoogleVideoHosts.isSameServer("r5---sn-x.googlevideo.com", "r5---sn-x.googlevideo.com"));
        assertFalse(GoogleVideoHosts.isSameServer("rr5---sn-x.googlevideo.com", "rr4---sn-x.googlevideo.com"));
        assertFalse(GoogleVideoHosts.isSameServer("rr5---sn-x.googlevideo.com", null));
    }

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

    /**
     * C07Y4AGE: a network that hung failed again 2 min after its 30 min ran out. Each failure again within REFAIL_MEMORY_MS of the one
     * before, its skip over, is skipped twice as long, up to MAX_FAILED_NETWORK_TTL_MS; one long after starts again at 30 min.
     */
    @Test
    public void aNetworkThatFailsAgainAfterItsSkipIsSkippedLonger() {
        long ttl = GoogleVideoHosts.FAILED_NETWORK_TTL_MS;
        GoogleVideoHosts.markNetworkFailed(URL, 0);
        assertEquals(ttl, GoogleVideoHosts.getSkipMs(URL));

        // Asked anyway while still skipped (e.g. its other host failed too): the same length
        GoogleVideoHosts.markNetworkFailed(URL, ttl / 2);
        assertEquals(ttl, GoogleVideoHosts.getSkipMs(URL));

        long againMs = ttl / 2 + ttl + 2 * 60 * 1_000;
        GoogleVideoHosts.markNetworkFailed(URL, againMs);
        assertEquals(2 * ttl, GoogleVideoHosts.getSkipMs(URL));

        long at = againMs;

        for (int i = 0; i < 10; i++) {
            at += GoogleVideoHosts.getSkipMs(URL) + 1;
            GoogleVideoHosts.markNetworkFailed(URL, at);
        }

        assertEquals(GoogleVideoHosts.MAX_FAILED_NETWORK_TTL_MS, GoogleVideoHosts.getSkipMs(URL));

        GoogleVideoHosts.markNetworkFailed(URL, at + GoogleVideoHosts.REFAIL_MEMORY_MS + GoogleVideoHosts.MAX_FAILED_NETWORK_TTL_MS + 1);
        assertEquals(ttl, GoogleVideoHosts.getSkipMs(URL));
    }

    /**
     * Every host of a URL failed and its first is asked again (see SabrCdnSelector#forgetFailuresIfAllFailed): that says nothing of a
     * network that fails again and again
     */
    @Test
    public void aClearedNetworkStartsAgainAtItsFirstSkip() {
        GoogleVideoHosts.markNetworkFailed(URL, 0);
        GoogleVideoHosts.clearNetworkFailed(URL);
        GoogleVideoHosts.markNetworkFailed(URL, 1_000);

        assertEquals(GoogleVideoHosts.FAILED_NETWORK_TTL_MS, GoogleVideoHosts.getSkipMs(URL));
    }

    /**
     * W19QGGWQ: the same network failed two days running. Its skip is kept across runs (see Store#getSkipMs): a new process skips it
     * for what's left of it, and its next failure for twice as long.
     */
    @Test
    public void aLongerSkipOfARunBeforeIsKept() {
        long skipMs = 4 * GoogleVideoHosts.FAILED_NETWORK_TTL_MS;
        Map<String, Long> failedAgo = Collections.singletonMap("sn-4gxb5u-qo3l", 90 * 60 * 1_000L);
        Map<String, Long> skips = Collections.singletonMap("sn-4gxb5u-qo3l", skipMs);
        GoogleVideoHosts.setStore(new GoogleVideoHosts.Store() {
            @Override
            public void onNetworkFailed(String network) {
            }

            @Override
            public Map<String, Long> getFailedAgoMs() {
                return failedAgo;
            }

            @Override
            public Map<String, Long> getSkipMs() {
                return skips;
            }
        });

        // 90 min into a 2 h skip
        assertTrue(GoogleVideoHosts.isNetworkFailed(URL));
        assertEquals(skipMs, GoogleVideoHosts.getSkipMs(URL));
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

    /**
     * PEXQ65WF #18, #19: a crawl reload's new formats went straight back to the server left. Its network is avoided for a few minutes.
     */
    @Test
    public void aNetworkLeftForItsCrawlIsAvoidedForAFewMinutes() {
        String left = url("rr1", "sn-a");
        GoogleVideoHosts.markNetworkAvoided(left, 1_000);

        assertTrue(GoogleVideoHosts.isNetworkAvoided(left, 1_000 + GoogleVideoHosts.AVOIDED_TTL_MS - 1));
        assertFalse(GoogleVideoHosts.isNetworkAvoided(url("rr1", "sn-b"), 1_000));
        assertFalse(GoogleVideoHosts.isNetworkAvoided(left, 1_000 + GoogleVideoHosts.AVOIDED_TTL_MS));
        // Not a failed one: its requests aren't skipped for it
        assertFalse(GoogleVideoHosts.isNetworkFailed(left));
    }

    /**
     * SABR's redirect onto the avoided network goes to the redirect URL's other host, when that's another network than the one that
     * redirected
     */
    @Test
    public void aRedirectOntoAnAvoidedNetworkGoesToItsOtherHost() {
        String to = url("rr1", "sn-a");

        assertEquals(to, GoogleVideoHosts.avoidRedirect(url("rr2", "sn-c"), to));

        GoogleVideoHosts.markNetworkAvoided(to);

        assertEquals("r8---sn-b.googlevideo.com", GoogleVideoHosts.getHost(GoogleVideoHosts.avoidRedirect(url("rr2", "sn-c"), to)));
        // Its other host is the network that redirected: its server would send the stream on again
        assertEquals(to, GoogleVideoHosts.avoidRedirect(url("rr2", "sn-b"), to));

        // Or one that failed lately
        GoogleVideoHosts.markNetworkFailed(url("rr3", "sn-b"));
        assertEquals(to, GoogleVideoHosts.avoidRedirect(url("rr2", "sn-c"), to));
    }

    private static String url(String server, String network) {
        return "https://" + server + "---" + network + ".googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=8";
    }
}
