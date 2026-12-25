package com.google.android.exoplayer2.source.sabr.manifest;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;

import java.util.ArrayList;
import java.util.List;

/**
 * Selects the host of a signed SABR URL: the one given, then the fallback host the YouTube app switches to
 * (see GoogleVideoHosts#toFallbackUrl). The fallback host first when the given one's network just sent the last streams to the
 * fallback's (see preferRedirectEnd). Never the redirector: SABR requests are POSTs, which a redirect turns into GETs.
 */
final class SabrCdnSelector {
    private final List<String> candidateUrls = new ArrayList<>();
    private int selectedIndex;

    public SabrCdnSelector(@Nullable String initialUrl) {
        if (initialUrl == null) {
            return;
        }

        candidateUrls.add(initialUrl);

        String fallbackUrl = GoogleVideoHosts.toFallbackUrl(initialUrl);

        if (fallbackUrl != null) {
            candidateUrls.add(fallbackUrl);
        }

        preferRedirectEnd();
        skipFailedNetworks();
    }

    /**
     * The first host's network sent the last streams elsewhere (a SABR redirect, see GoogleVideoHosts#markNetworkRedirected), and where
     * they ended up is this URL's other host's network: that host is asked first, and the first one is what it falls back to.
     * WE0VWJ64: 35 of 72 starts had each init request answered with a redirect, one to three in a row, a median 0.77 s more a start,
     * and the next video asked the network that had just redirected again ("network redirected 2 s ago"). Only a host the signed URL
     * names can be asked ahead of a redirect: where the streams ended up on another network, nothing changes.
     */
    private void preferRedirectEnd() {
        if (candidateUrls.size() != 2) {
            return;
        }

        String firstUrl = candidateUrls.get(0);
        String otherUrl = candidateUrls.get(1);
        GoogleVideoHosts.Redirected redirected = GoogleVideoHosts.getRedirectEnd(firstUrl);

        // Nor onto a network a stall's reload just left for its crawl (see GoogleVideoHosts#markNetworkAvoided): PEXQ65WF #18, #19
        if (redirected == null || !redirected.network.equals(GoogleVideoHosts.getNetwork(GoogleVideoHosts.getHost(otherUrl)))
                || GoogleVideoHosts.isNetworkFailed(otherUrl) || GoogleVideoHosts.isNetworkAvoided(otherUrl)) {
            return;
        }

        candidateUrls.set(0, otherUrl);
        candidateUrls.set(1, firstUrl);
        // Told with the stream's first request (e.g. the app's record of a video start)
        GoogleVideoHosts.onRedirectFollowed(otherUrl, redirected);
    }

    public synchronized @Nullable String getCurrentUrl() {
        return candidateUrls.isEmpty() ? null : candidateUrls.get(selectedIndex);
    }

    /**
     * Advances after a failure on the current network. If another track already
     * advanced, a stale failure from an earlier network remains retryable.
     */
    public synchronized boolean maybeAdvance(@Nullable String failedUrl) {
        int failedIndex = findCandidateIndex(failedUrl);

        if (failedIndex < 0 || failedIndex > selectedIndex) {
            return false;
        }

        if (failedIndex < selectedIndex) {
            return true;
        }

        GoogleVideoHosts.markNetworkFailed(failedUrl);

        if (selectedIndex + 1 >= candidateUrls.size()) {
            // The last one failed too: with every host failed, the next selection starts again from the first (see
            // skipFailedNetworks). Before, the first stayed skipped for half an hour, and the next playbacks went to the one that
            // failed last (AWHPECZK).
            forgetFailuresIfAllFailed();
            return false;
        }

        selectedIndex++;
        return true;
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
