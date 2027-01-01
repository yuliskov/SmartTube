package com.google.android.exoplayer2.source.sabr.manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;

import org.junit.Before;
import org.junit.Test;

public class SabrCdnSelectorTest {
    private static final String PRIMARY_URL =
            "https://rr1---sn-primary.googlevideo.com/videoplayback?"
                    + "mn=sn-primary%2Csn-secondary&fvip=4&sig=signed";
    private static final String FALLBACK_URL =
            "https://r4---sn-secondary.googlevideo.com/videoplayback?"
                    + "mn=sn-primary%2Csn-secondary&fvip=4&sig=signed&fallback_count=1";

    @Before
    public void setUp() {
        GoogleVideoHosts.clearFailedNetworks();
    }

    @Test
    public void startsWithOriginalUrlAndGoesRoundTheHostsOnce() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
        assertTrue(selector.maybeAdvance(PRIMARY_URL));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
        // From the last back to the first
        assertTrue(selector.maybeAdvance(FALLBACK_URL));
        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
        assertTrue(selector.maybeAdvance(PRIMARY_URL));
        // Not again right after: the player's error handling goes on
        assertFalse(selector.maybeAdvance(FALLBACK_URL));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
    }

    @Test
    public void failureOfARequestWithItsOwnParametersIsMatchedByHost() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertTrue(selector.maybeAdvance(PRIMARY_URL + "&rn=7"));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
    }

    @Test
    public void staleFailureRemainsRetryableAfterAnotherTrackAdvances() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertTrue(selector.maybeAdvance(PRIMARY_URL));
        assertTrue(selector.maybeAdvance(PRIMARY_URL));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
    }

    @Test
    public void givesItsUrlOnEachOfItsHosts() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(PRIMARY_URL, selector.getUrl("rr1---sn-primary.googlevideo.com"));
        assertEquals(FALLBACK_URL, selector.getUrl("r4---sn-secondary.googlevideo.com"));
        assertNull(selector.getUrl("rr1---sn-other.googlevideo.com"));
        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
    }

    @Test
    public void onlyTheSecondNetworkIsUsedWhateverTheirCount() {
        String primary = "https://rr1---sn-primary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-secondary%2Csn-tertiary&fvip=2&sig=signed";
        String fallback = "https://r2---sn-secondary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-secondary%2Csn-tertiary&fvip=2&sig=signed&fallback_count=1";
        SabrCdnSelector selector = new SabrCdnSelector(primary);

        assertTrue(selector.maybeAdvance(primary));
        assertEquals(fallback, selector.getCurrentUrl());
        assertTrue(selector.maybeAdvance(fallback));
        assertEquals(primary, selector.getCurrentUrl());
    }

    @Test
    public void urlWithoutFvipHasNoFallback() {
        String url = "https://rr1---sn-primary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-secondary&sig=signed";
        SabrCdnSelector selector = new SabrCdnSelector(url);

        assertFalse(selector.maybeAdvance(url));
        assertEquals(url, selector.getCurrentUrl());
    }

    @Test
    public void urlWithASingleNetworkHasNoFallback() {
        String url = "https://rr1---sn-primary.googlevideo.com/videoplayback?mn=sn-primary&fvip=4";
        SabrCdnSelector selector = new SabrCdnSelector(url);

        assertFalse(selector.maybeAdvance(url));
        assertEquals(url, selector.getCurrentUrl());
    }

    @Test
    public void urlAlreadyOnTheFallbackHostHasNoFallback() {
        String url = "https://r4---sn-secondary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-secondary&fvip=4";
        SabrCdnSelector selector = new SabrCdnSelector(url);

        assertFalse(selector.maybeAdvance(url));
        assertEquals(url, selector.getCurrentUrl());
    }

    @Test
    public void unrelatedHostDoesNotChangeSelection() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertFalse(selector.maybeAdvance("https://redirect.googlevideo.com/videoplayback"));
        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
    }

    @Test
    public void malformedCandidateIsIgnoredDuringFailureHandling() {
        String malformedUrl = "https://rr1---sn-primary.googlevideo.com/%";
        SabrCdnSelector selector = new SabrCdnSelector(malformedUrl);

        assertFalse(selector.maybeAdvance(PRIMARY_URL));
        assertEquals(malformedUrl, selector.getCurrentUrl());
    }

    /**
     * WE0VWJ64: 35 of 72 starts had their init requests answered with a redirect, and the next video asked the network that had just
     * redirected first again. Where the last stream ended up is this URL's other host's network: that one is asked first.
     */
    @Test
    public void theOtherHostIsAskedFirstWhenTheFirstNetworkJustRedirectedThere() {
        GoogleVideoHosts.markNetworkRedirected("https://rr3---sn-primary.googlevideo.com/videoplayback?rn=1",
                "https://rr2---sn-secondary.googlevideo.com/videoplayback?redirect_counter=1");

        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
        // Told with the stream's first request to it
        GoogleVideoHosts.Redirected followed = GoogleVideoHosts.pollRedirectFollowed(FALLBACK_URL);
        assertEquals("sn-primary", followed.fromNetwork);
        assertEquals("sn-secondary", followed.network);
        // Its first host is what it falls back to
        assertTrue(selector.maybeAdvance(FALLBACK_URL));
        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
    }

    @Test
    public void redirectsInARowAreFollowedToTheOtherHostsNetwork() {
        GoogleVideoHosts.markNetworkRedirected("https://rr3---sn-primary.googlevideo.com/videoplayback",
                "https://rr2---sn-elsewhere.googlevideo.com/videoplayback");
        GoogleVideoHosts.markNetworkRedirected("https://rr2---sn-elsewhere.googlevideo.com/videoplayback",
                "https://rr2---sn-secondary.googlevideo.com/videoplayback");

        assertEquals(FALLBACK_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    /**
     * Only a host the signed URL names can be asked ahead of a redirect
     */
    @Test
    public void aRedirectToAnotherNetworkThanTheUrlsChangesNothing() {
        GoogleVideoHosts.markNetworkRedirected("https://rr3---sn-primary.googlevideo.com/videoplayback",
                "https://rr2---sn-elsewhere.googlevideo.com/videoplayback");

        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(PRIMARY_URL, selector.getCurrentUrl());
        assertNull(GoogleVideoHosts.pollRedirectFollowed(FALLBACK_URL));
        assertTrue(selector.maybeAdvance(PRIMARY_URL));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
    }

    /**
     * Where the redirects led redirected itself, back or on: no end to start at
     */
    @Test
    public void theOtherHostIsntAskedFirstWhenItsNetworkRedirectedToo() {
        GoogleVideoHosts.markNetworkRedirected("https://rr3---sn-primary.googlevideo.com/videoplayback",
                "https://rr2---sn-secondary.googlevideo.com/videoplayback");
        GoogleVideoHosts.markNetworkRedirected("https://rr2---sn-secondary.googlevideo.com/videoplayback",
                "https://rr3---sn-primary.googlevideo.com/videoplayback");

        assertEquals(PRIMARY_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    @Test
    public void theOtherHostIsntAskedFirstWhenItsNetworkFailed() {
        GoogleVideoHosts.markNetworkRedirected("https://rr3---sn-primary.googlevideo.com/videoplayback",
                "https://rr2---sn-secondary.googlevideo.com/videoplayback");
        GoogleVideoHosts.markNetworkFailed(FALLBACK_URL);

        assertEquals(PRIMARY_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    @Test
    public void newSelectorSkipsRecentlyFailedNetwork() {
        SabrCdnSelector first = new SabrCdnSelector(PRIMARY_URL);
        assertTrue(first.maybeAdvance(PRIMARY_URL));

        // e.g. the engine was restarted: a new manifest is built from the same player response
        SabrCdnSelector second = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(FALLBACK_URL, second.getCurrentUrl());
    }

    @Test
    public void newSelectorSkipsANetworkTheDashRequestsMarkedFailed() {
        GoogleVideoHosts.markNetworkFailed("https://rr5---sn-primary.googlevideo.com/videoplayback?itag=137");

        assertEquals(FALLBACK_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    /**
     * AWHPECZK: the fallback host failed too, while the first stayed skipped for half an hour. Every host failed: the first again.
     */
    @Test
    public void everyNetworkFailedStartsAgainFromTheFirst() {
        SabrCdnSelector first = new SabrCdnSelector(PRIMARY_URL);
        assertTrue(first.maybeAdvance(PRIMARY_URL));
        GoogleVideoHosts.markNetworkFailed(FALLBACK_URL); // e.g. by the DASH requests

        SabrCdnSelector second = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(PRIMARY_URL, second.getCurrentUrl());
        assertFalse(GoogleVideoHosts.isNetworkFailed(PRIMARY_URL));
    }

    @Test
    public void theLastNetworkFailingTooMakesTheNextSelectionStartFromTheFirst() {
        SabrCdnSelector first = new SabrCdnSelector(PRIMARY_URL);
        assertTrue(first.maybeAdvance(PRIMARY_URL));

        assertTrue(first.maybeAdvance(FALLBACK_URL));

        assertFalse(GoogleVideoHosts.isNetworkFailed(PRIMARY_URL));
        assertFalse(GoogleVideoHosts.isNetworkFailed(FALLBACK_URL));
        assertEquals(PRIMARY_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    /**
     * The first one's skip ran out while the fallback host played: the fallback failing now leaves only itself skipped
     */
    @Test
    public void theLastNetworkFailingIsSkippedWhileTheFirstWorks() {
        SabrCdnSelector first = new SabrCdnSelector(PRIMARY_URL);
        assertTrue(first.maybeAdvance(PRIMARY_URL));
        GoogleVideoHosts.clearNetworkFailed(PRIMARY_URL);

        assertTrue(first.maybeAdvance(FALLBACK_URL));

        assertTrue(GoogleVideoHosts.isNetworkFailed(FALLBACK_URL));
        assertEquals(PRIMARY_URL, new SabrCdnSelector(PRIMARY_URL).getCurrentUrl());
    }

    @Test
    public void failedNetworkDoesNotAffectUnrelatedUrls() {
        SabrCdnSelector first = new SabrCdnSelector(PRIMARY_URL);
        assertTrue(first.maybeAdvance(PRIMARY_URL));

        String other = "https://rr3---sn-other.googlevideo.com/videoplayback?"
                + "mn=sn-other%2Csn-secondary&fvip=4&sig=signed";

        assertEquals(other, new SabrCdnSelector(other).getCurrentUrl());
    }

    /**
     * M90SRQ58 #2: a redirect sent the stream to another host of the first network, which timed out for 40 s. The stream goes on at the
     * redirect URL's own other host, and the failed network is skipped and avoided.
     */
    @Test
    public void aFailedRedirectTargetGoesOnAtItsOwnOtherHost() {
        String redirected = "https://r6---sn-primary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-third&fvip=2&sig=redirected";
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertFalse(selector.isCandidate(redirected));
        assertFalse(selector.maybeAdvance(redirected));

        String next = selector.leaveRedirectTarget(redirected);

        assertEquals("r2---sn-third.googlevideo.com", GoogleVideoHosts.getHost(next));
        assertTrue(GoogleVideoHosts.isNetworkFailed(redirected));
        assertTrue(GoogleVideoHosts.isNetworkAvoided(redirected));
    }

    /**
     * The redirect URL's other host is on a failed network: the signed URL's next host, past the one on the failed network
     */
    @Test
    public void aFailedRedirectTargetOnTheFirstNetworkGoesOnAtTheFallbackHost() {
        String redirected = "https://r6---sn-primary.googlevideo.com/videoplayback?"
                + "mn=sn-primary%2Csn-third&fvip=2&sig=redirected";
        GoogleVideoHosts.markNetworkFailed("https://r2---sn-third.googlevideo.com/videoplayback");
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(FALLBACK_URL, selector.leaveRedirectTarget(redirected));
        assertEquals(FALLBACK_URL, selector.getCurrentUrl());
    }

    /**
     * KPPJA1QV #4: a redirect to another network that failed, with no other host of its own: back to the signed URL's current host
     */
    @Test
    public void aFailedRedirectTargetOnAnotherNetworkGoesBackToTheCurrentHost() {
        String redirected = "https://r3---sn-elsewhere.googlevideo.com/videoplayback?sig=redirected";
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertEquals(PRIMARY_URL, selector.leaveRedirectTarget(redirected));
        assertTrue(GoogleVideoHosts.isNetworkFailed(redirected));
        assertFalse(GoogleVideoHosts.isNetworkFailed(PRIMARY_URL));
    }

    @Test
    public void aSignedUrlHostIsNoRedirectTarget() {
        SabrCdnSelector selector = new SabrCdnSelector(PRIMARY_URL);

        assertTrue(selector.isCandidate(FALLBACK_URL));
        assertNull(selector.leaveRedirectTarget(PRIMARY_URL));
        assertNull(selector.leaveRedirectTarget("https://www.youtube.com/videoplayback"));
        assertFalse(GoogleVideoHosts.isNetworkFailed(PRIMARY_URL));
    }
}
