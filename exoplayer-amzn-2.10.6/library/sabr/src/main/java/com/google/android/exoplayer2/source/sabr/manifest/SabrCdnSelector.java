package com.google.android.exoplayer2.source.sabr.manifest;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Selects the host of a signed SABR URL: the one given, then the fallback host the YouTube app switches to
 * (see GoogleVideoHosts#toFallbackUrl). The fallback host first when the given one's network just sent the last streams to the
 * fallback's (see preferRedirectEnd). Never the redirector: SABR requests are POSTs, which a redirect turns into GETs.
 */
final class SabrCdnSelector {
    /**
     * From the last host back to the first (see #canStartOver): this long after the time before at the soonest, and this many times in
     * START_OVER_WINDOW_MS. With every host dead, the load's error goes to the player's policy as before, not round the hosts for good.
     */
    @VisibleForTesting
    static final long MIN_START_OVER_GAP_MS = 5_000;
    @VisibleForTesting
    static final int MAX_START_OVERS = 3;
    private static final long START_OVER_WINDOW_MS = 60_000;
    /**
     * A host that couldn't be connected to at all (see HostFailure#UNREACHABLE) isn't gone back to for this long, while the other one
     * may still answer. PCX8CN3J #4: behind a VPN, one server timed out after 8 s and the other was unreachable within 9-16 ms; the
     * stream went to the second after each timeout of the first, 8 times in 40 s, till the buffer ran out.
     */
    @VisibleForTesting
    static final long UNREACHABLE_KEEP_MS = 5 * 60_000;
    private final List<String> candidateUrls = new ArrayList<>();
    /**
     * The hosts that couldn't be connected to at all, and when that was last (see UNREACHABLE_KEEP_MS)
     */
    private final Map<Integer, Long> unreachableTimes = new HashMap<>();
    private int selectedIndex;
    /**
     * When the last ones were, the oldest first
     */
    private final ArrayDeque<Long> startOverTimes = new ArrayDeque<>();
    /**
     * The one the stream was moved back from last (from the last host to the first, or by #returnTo), -1 for none or its stale failure seen
     */
    private int leftIndex = -1;

    public SabrCdnSelector(@Nullable String initialUrl) {
        if (initialUrl == null) {
            return;
        }

        candidateUrls.add(initialUrl);

        String fallbackUrl = GoogleVideoHosts.toFallbackUrl(initialUrl);

        if (fallbackUrl != null) {
            candidateUrls.add(fallbackUrl);
        }

        // Sent there anyway by its first host's redirect: left or not
        if (!preferRedirectEnd()) {
            avoidLeftNetwork();
        }

        skipFailedNetworks();
    }

    /**
     * The first host's network was left lately, for a crawl, for having none of the stream's formats or for HTTP 404 (see
     * GoogleVideoHosts#isNetworkLeft): the other host is asked first, and this one is what it falls back to. Not when the other was left
     * too, or failed. HY7WB9M2 #2: a session asked anew went back to the server that had just said it had no formats, and the client was
     * given up; CYF8RXR1 WBFYzrLWjs8, hnqb3PiTX0g: two starts asked a server left for a crawl first, and it hung.
     */
    private void avoidLeftNetwork() {
        if (candidateUrls.size() != 2) {
            return;
        }

        String firstUrl = candidateUrls.get(0);
        String otherUrl = candidateUrls.get(1);

        if (GoogleVideoHosts.isNetworkLeft(firstUrl) && !GoogleVideoHosts.isNetworkLeft(otherUrl)
                && !GoogleVideoHosts.isNetworkFailed(otherUrl)) {
            candidateUrls.set(0, otherUrl);
            candidateUrls.set(1, firstUrl);
        }
    }

    /**
     * The first host's network sent the last streams elsewhere (a SABR redirect, see GoogleVideoHosts#markNetworkRedirected), and where
     * they ended up is this URL's other host's network: that host is asked first, and the first one is what it falls back to.
     * WE0VWJ64: 35 of 72 starts had each init request answered with a redirect, one to three in a row, a median 0.77 s more a start,
     * and the next video asked the network that had just redirected again ("network redirected 2 s ago"). Only a host the signed URL
     * names can be asked ahead of a redirect: where the streams ended up on another network, nothing changes.
     *
     * @return whether the other host is asked first
     */
    private boolean preferRedirectEnd() {
        if (candidateUrls.size() != 2) {
            return false;
        }

        String firstUrl = candidateUrls.get(0);
        String otherUrl = candidateUrls.get(1);
        GoogleVideoHosts.Redirected redirected = GoogleVideoHosts.getRedirectEnd(firstUrl);

        // Nor onto a network a stall's reload just left for its crawl (see GoogleVideoHosts#markNetworkAvoided): PEXQ65WF #18, #19
        if (redirected == null || !redirected.network.equals(GoogleVideoHosts.getNetwork(GoogleVideoHosts.getHost(otherUrl)))
                || GoogleVideoHosts.isNetworkFailed(otherUrl) || GoogleVideoHosts.isNetworkAvoided(otherUrl)) {
            return false;
        }

        candidateUrls.set(0, otherUrl);
        candidateUrls.set(1, firstUrl);
        // Told with the stream's first request (e.g. the app's record of a video start)
        GoogleVideoHosts.onRedirectFollowed(otherUrl, redirected);

        return true;
    }

    public synchronized @Nullable String getCurrentUrl() {
        return candidateUrls.isEmpty() ? null : candidateUrls.get(selectedIndex);
    }

    @VisibleForTesting
    synchronized boolean maybeAdvance(@Nullable String failedUrl) {
        return maybeAdvance(failedUrl, HostFailure.CONNECTION);
    }

    /**
     * Advances after a failure on the current network. If another track already
     * moved the stream, a stale failure from the network it left remains retryable.
     * <p>
     * From the last host to the first again when it can't be connected to or doesn't answer (see #canStartOver): the first was left for
     * less, often for being slow once. RZ64QH3B #4, #5: the first host's response crawled, the second was unreachable within 30 ms, and
     * the stream asked it 8 times in 25 s till the buffer ran out; 7BXY6FG3 #2, #4: 7 loads in 19 s on a host that dropped each TLS
     * handshake, with spare connections to the first one ready; 3VXG8AVE #1.
     */
    public synchronized boolean maybeAdvance(@Nullable String failedUrl, HostFailure failure) {
        int failedIndex = findCandidateIndex(failedUrl);

        if (failedIndex < 0) {
            return false;
        }

        if (failedIndex < selectedIndex) {
            return true;
        }

        if (failedIndex > selectedIndex) {
            // The other track's request, made before the stream was moved back from there. Any other is of a stream a redirect sent there,
            // left to the player's policy as before: taken back to the host that redirects, it would go round with no wait between.
            boolean isStale = failedIndex == leftIndex;
            leftIndex = -1;

            return isStale;
        }

        boolean isUnreachable = failure == HostFailure.UNREACHABLE;

        if (isUnreachable) {
            unreachableTimes.put(failedIndex, nowMs());
        }

        boolean isLast = selectedIndex + 1 >= candidateUrls.size();
        // Back from a host that can't be connected to with no wait nor count: the one before it may answer, and this one won't
        int nextIndex = !isLast ? selectedIndex + 1
                : canStartOver(failure) || isUnreachable && candidateUrls.size() > 1 && !isKnownUnreachable(0) ? 0 : -1;

        // Not onto one that can't be connected to from one that may still answer: this one is asked again (see UNREACHABLE_KEEP_MS)
        if (!isUnreachable && nextIndex >= 0 && isKnownUnreachable(nextIndex)) {
            return false;
        }

        // Only waited for longer than usual: not onto a network left for its crawl or its failures minutes ago, where this one may still
        // answer. 3VXG8AVE #2: 0.42 s into a late handshake, the stream moved to the host a stall's reload had just left, which dropped
        // 8 handshakes in 10 s; the first host answered at 1.06 s.
        if (failure == HostFailure.UNANSWERED && nextIndex >= 0 && GoogleVideoHosts.isNetworkAvoided(candidateUrls.get(nextIndex))) {
            return false;
        }

        GoogleVideoHosts.markNetworkFailed(failedUrl);

        if (isLast) {
            // The last one failed too: with every host failed, the next selection starts again from the first (see
            // skipFailedNetworks). Before, the first stayed skipped for half an hour, and the next playbacks went to the one that
            // failed last (AWHPECZK).
            forgetFailuresIfAllFailed();
        }

        if (nextIndex < 0) {
            return false;
        }

        if (isLast) {
            startOverTimes.addLast(nowMs());
            leftIndex = selectedIndex;
        }

        selectedIndex = nextIndex;
        return true;
    }

    private boolean isKnownUnreachable(int index) {
        Long atMs = unreachableTimes.get(index);

        return atMs != null && nowMs() - atMs < UNREACHABLE_KEEP_MS;
    }

    private boolean canStartOver(HostFailure failure) {
        if (failure == HostFailure.SLOW || candidateUrls.size() < 2) {
            return false;
        }

        long nowMs = nowMs();

        while (!startOverTimes.isEmpty() && nowMs - startOverTimes.peekFirst() > START_OVER_WINDOW_MS) {
            startOverTimes.removeFirst();
        }

        return startOverTimes.isEmpty()
                || startOverTimes.size() < MAX_START_OVERS && nowMs - startOverTimes.peekLast() >= MIN_START_OVER_GAP_MS;
    }

    /**
     * Back to a host the stream was moved off while a request there was still waited for, and which answered after all: it's connected, and
     * the one moved to may not be.
     *
     * @return whether the stream was elsewhere
     */
    public synchronized boolean returnTo(@Nullable String answeredUrl) {
        int answeredIndex = findCandidateIndex(answeredUrl);

        if (answeredIndex < 0 || answeredIndex == selectedIndex) {
            return false;
        }

        GoogleVideoHosts.clearNetworkFailed(answeredUrl);
        unreachableTimes.remove(answeredIndex);
        leftIndex = selectedIndex;
        selectedIndex = answeredIndex;

        return true;
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000; // monotonic, no Android dependency
    }

    /**
     * @return the signed URL on one of its hosts, null when it isn't one of them
     */
    public synchronized @Nullable String getUrl(String host) {
        int index = findCandidateIndex("https://" + host + "/");

        return index >= 0 ? candidateUrls.get(index) : null;
    }

    /**
     * Another URL of the same video on each of the signed URL's hosts (see GoogleVideoHosts#withServersOf), the current one first
     */
    public synchronized List<String> toHosts(String url) {
        List<String> result = new ArrayList<>();

        for (int i = 0; i < candidateUrls.size(); i++) {
            String candidateUrl = candidateUrls.get((selectedIndex + i) % candidateUrls.size());
            String hostUrl = GoogleVideoHosts.withServersOf(url, candidateUrl);

            if (hostUrl != null) {
                result.add(hostUrl);
            } else if (GoogleVideoHosts.isSameServer(GoogleVideoHosts.getHost(url), GoogleVideoHosts.getHost(candidateUrl))) {
                result.add(url);
            }
        }

        return result;
    }

    /**
     * Whether the URL's host is one of the signed URL's (see #maybeAdvance), not one a redirect sent a stream to
     */
    public synchronized boolean isCandidate(@Nullable String url) {
        return findCandidateIndex(url) >= 0;
    }

    /**
     * Where a stream goes on from a host a SABR redirect sent it to (none of the signed URL's, see SabrStream#processSabrRedirect) that
     * failed on its connection. Its network is marked failed and avoided, so that no stream starts there and a redirect back to it goes
     * to its other host (see GoogleVideoHosts#avoidRedirect). Then the redirect URL's own other host (see GoogleVideoHosts#toFallbackUrl),
     * when its network is another that isn't failed or avoided; else the signed URL's current host, the next one when the current one is
     * on the failed network. Before, the stream stayed: #maybeAdvance knows only the signed URL's hosts, and the load was asked again of
     * the same host. M90SRQ58 #2: five timeouts in 40 s on r6---sn-xguxaxjvh-bvwe, then sabr.no_available_formats; KPPJA1QV #4: six in
     * 52 s on r3---sn-xguxaxjvh-8v1e, till the stall's reload.
     *
     * @return the URL to go on at, null when the failed host is the signed URL's or isn't a media network's
     */
    public synchronized @Nullable String leaveRedirectTarget(@Nullable String failedUrl) {
        String failedNetwork = GoogleVideoHosts.getNetwork(GoogleVideoHosts.getHost(failedUrl));

        if (candidateUrls.isEmpty() || failedNetwork == null || findCandidateIndex(failedUrl) >= 0) {
            return null;
        }

        GoogleVideoHosts.markNetworkFailed(failedUrl);
        GoogleVideoHosts.markNetworkAvoided(failedUrl);

        String fallbackUrl = GoogleVideoHosts.toFallbackUrl(failedUrl);

        if (isOtherUsableNetwork(fallbackUrl, failedNetwork)) {
            return fallbackUrl;
        }

        String selectedNetwork = GoogleVideoHosts.getNetwork(GoogleVideoHosts.getHost(candidateUrls.get(selectedIndex)));

        if (failedNetwork.equals(selectedNetwork) && selectedIndex + 1 < candidateUrls.size()) {
            selectedIndex++;
        }

        return candidateUrls.get(selectedIndex);
    }

    private static boolean isOtherUsableNetwork(@Nullable String url, String failedNetwork) {
        String network = GoogleVideoHosts.getNetwork(GoogleVideoHosts.getHost(url));

        return network != null && !network.equals(failedNetwork) && !GoogleVideoHosts.isNetworkFailed(url)
                && !GoogleVideoHosts.isNetworkAvoided(url);
    }

    private void skipFailedNetworks() {
        // Every host failed lately (e.g. the DASH requests' marks): the first one again
        if (forgetFailuresIfAllFailed()) {
            return;
        }

        // Keep the last candidate as a fallback even if it failed too.
        while (selectedIndex + 1 < candidateUrls.size()
                && GoogleVideoHosts.isNetworkFailed(candidateUrls.get(selectedIndex))) {
            selectedIndex++;
        }
    }

    /**
     * @return whether every host had failed: none is skipped then
     */
    private boolean forgetFailuresIfAllFailed() {
        for (String url : candidateUrls) {
            if (!GoogleVideoHosts.isNetworkFailed(url)) {
                return false;
            }
        }

        for (String url : candidateUrls) {
            GoogleVideoHosts.clearNetworkFailed(url);
        }

        return true;
    }

    private int findCandidateIndex(@Nullable String url) {
        String failedHost = GoogleVideoHosts.getHost(url);

        if (failedHost == null) {
            return -1;
        }

        for (int i = 0; i < candidateUrls.size(); i++) {
            String candidateHost = GoogleVideoHosts.getHost(candidateUrls.get(i));

            if (candidateHost != null && candidateHost.equalsIgnoreCase(failedHost)) {
                return i;
            }
        }

        return -1;
    }
}
