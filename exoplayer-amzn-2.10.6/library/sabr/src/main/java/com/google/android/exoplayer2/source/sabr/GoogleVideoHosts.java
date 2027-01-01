package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The other hosts a signed googlevideo URL can be asked on, as the YouTube app builds them (21.44), and the media networks that
 * failed lately. Both the SABR and the DASH requests use them. No Android dependency: plain JUnit tests.
 */
public final class GoogleVideoHosts {
    private static final String GOOGLEVIDEO_SUFFIX = ".googlevideo.com";
    private static final String A1_SUFFIX = ".a1" + GOOGLEVIDEO_SUFFIX;
    @VisibleForTesting
    static final String REDIRECTOR_HOST = "redirector" + GOOGLEVIDEO_SUFFIX;
    private static final String VIDEOPLAYBACK_PATH = "/videoplayback";
    /**
     * How long a media network that failed to answer stays skipped. Restarting the engine or reloading the video builds new
     * requests from the same player response, which would otherwise go to the broken network again (e.g. an ISP-hosted cache node
     * that hangs on cache misses).
     */
    @VisibleForTesting
    static final long FAILED_NETWORK_TTL_MS = 30 * 60 * 1_000;
    /**
     * A network that fails again within this long of its last failure, after its skip ran out, is skipped twice as long as it was then
     * (see #getNextSkipMs). C07Y4AGE: a network that hung init requests failed again 2 min after its 30 min ran out (start 06:17:52);
     * W19QGGWQ met a network "failed 2 d ago" and "46 h ago" with the same TLS timeouts on both its slow starts.
     */
    @VisibleForTesting
    static final long REFAIL_MEMORY_MS = 3 * 24 * 60 * 60 * 1_000L;
    /**
     * The longest a network is skipped for: the requests go to the URL's other host meanwhile (see #toFallbackUrl), the YouTube app's
     * own fallback, and a URL whose every host failed asks its first again (see SabrCdnSelector#forgetFailuresIfAllFailed)
     */
    @VisibleForTesting
    static final long MAX_FAILED_NETWORK_TTL_MS = 24 * 60 * 60 * 1_000L;
    private static final Map<String, Long> sFailedNetworks = new HashMap<>();
    /**
     * By network, when it was last marked failed and how long it was skipped for then: what its next failure is skipped for (see
     * #getNextSkipMs). Under sFailedNetworks' lock.
     */
    private static final Map<String, Long> sFailedAtMs = new HashMap<>();
    private static final Map<String, Long> sSkipMs = new HashMap<>();
    /**
     * Keeps the networks marked failed across runs (see #setStore), null for none. Under sFailedNetworks' lock.
     */
    @Nullable
    private static Store sStore;
    /**
     * The store's networks were given back to sFailedNetworks. Under its lock.
     */
    private static boolean sIsRestored;
    /**
     * How long a network that sent a SABR stream elsewhere (see #markNetworkRedirected) is taken to send the next streams there too
     */
    @VisibleForTesting
    static final long REDIRECT_TTL_MS = 10 * 60 * 1_000;
    /**
     * The networks a redirect is followed through to where the streams ended up (see #getRedirectEnd): WE0VWJ64's went through up to
     * three in a row
     */
    private static final int MAX_REDIRECT_HOPS = 4;
    private static final int MAX_REDIRECTS = 32;
    /**
     * By network, where it last sent a SABR stream, the longest ago first. Guarded by itself.
     */
    private static final LinkedHashMap<String, Redirect> sRedirects = new LinkedHashMap<>();
    /**
     * By host, the stream that was started on it for a redirect (see #onRedirectFollowed), till it's told. Guarded by sRedirects.
     */
    private static final Map<String, Followed> sFollowed = new HashMap<>();
    /**
     * A stream's first request comes within moments of its start: one started longer ago was never asked for (e.g. a session swapped
     * in mid-video, see SabrManifest#refreshSession), and isn't told with another's
     */
    @VisibleForTesting
    static final long FOLLOWED_TTL_MS = 30_000;
    /**
     * How long a network a stall's reload left for its crawl (see #markNetworkAvoided) isn't moved onto for a redirect
     */
    @VisibleForTesting
    static final long AVOIDED_TTL_MS = 5 * 60 * 1_000;
    /**
     * By network, when it stops being avoided (see #markNetworkAvoided). Guarded by sRedirects.
     */
    private static final Map<String, Long> sAvoidedNetworks = new HashMap<>();
    /**
     * How long a network that was avoided (see #markNetworkAvoided) isn't asked first when the URL names another one, as long as a
     * network that fails again and again is skipped at most. CYF8RXR1: the server left for a crawl an hour before was asked first again,
     * and hung for 2.5 s.
     */
    @VisibleForTesting
    static final long LEFT_TTL_MS = 24 * 60 * 60 * 1_000L;
    /**
     * By network, when it was last avoided (see #isNetworkLeft), the runs before too (see Store#getLeftAgoMs). Guarded by sRedirects.
     */
    private static final Map<String, Long> sLeftAtMs = new HashMap<>();
    private static boolean sIsLeftRestored;
    /**
     * A server that answered a load of the media this lately still answers (see #isHostAnswering)
     */
    @VisibleForTesting
    static final long ANSWERING_TTL_MS = 60_000;
    private static final int MAX_ANSWERING = 32;
    /**
     * By server (see #toServer), when it last answered a load of the media, the longest ago first: none since it failed one. Guarded by
     * itself.
     */
    private static final LinkedHashMap<String, Long> sAnsweredAtMs = new LinkedHashMap<>();

    private static final class Followed {
        final Redirected redirected;
        final long atMs;

        Followed(Redirected redirected, long atMs) {
            this.redirected = redirected;
            this.atMs = atMs;
        }
    }

    private static final class Redirect {
        final String toNetwork;
        final long atMs;

        Redirect(String toNetwork, long atMs) {
            this.toNetwork = toNetwork;
            this.atMs = atMs;
        }
    }

    /**
     * Where a network's SABR streams ended up lately (see #getRedirectEnd)
     */
    public static final class Redirected {
        /**
         * The network that redirected, e.g. sn-4gxb5u-qo3l
         */
        public final String fromNetwork;
        /**
         * The network the streams ended up on: the last of the redirects in a row
         */
        public final String network;
        /**
         * How long ago the first network redirected
         */
        public final long agoMs;

        Redirected(String fromNetwork, String network, long agoMs) {
            this.fromNetwork = fromNetwork;
            this.network = network;
            this.agoMs = agoMs;
        }
    }

    /**
     * Keeps the networks marked failed across runs. A new process skipped none of them: its first requests went to the network that had
     * just hung (7FK3424J, 3MQRCX39: three of five 4 s hangs of an init chunk on a video's first server were a new process's first
     * video).
     */
    public interface Store {
        /**
         * The network was marked failed now
         */
        void onNetworkFailed(String network);

        /**
         * The network was marked failed now, skipped for skipMs (see #getSkipMs): as #onNetworkFailed(String) unless kept
         */
        default void onNetworkFailed(String network, long skipMs) {
            onNetworkFailed(network);
        }

        /**
         * The networks marked failed by the runs before (and this one), with how long ago each was. Asked once, at the first mark or
         * check, on its thread.
         */
        Map<String, Long> getFailedAgoMs();

        /**
         * How long each network of #getFailedAgoMs was skipped for at that failure, when it's kept: FAILED_NETWORK_TTL_MS for one
         * that isn't. Asked with it.
         */
        default Map<String, Long> getSkipMs() {
            return Collections.emptyMap();
        }

        /**
         * The networks left for a crawl by the runs before, with how long ago each was (see #isNetworkLeft). Asked once.
         */
        default Map<String, Long> getLeftAgoMs() {
            return Collections.emptyMap();
        }
    }

    private GoogleVideoHosts() {
    }

    /**
     * The URL on the fallback host the YouTube app switches to: {@code r{fvip}---{mn[1]}.googlevideo.com}, with
     * {@code fallback_count=1}. Null when the URL doesn't name one (no fvip or a single network) or is already on it. An HLS segment's
     * URL has them in its path, and isn't read: it's signed for its own host (hls_chunk_host, one of its lsparams), and the other one
     * and the redirector answer it with HTTP 403 (asked 2026-12-30). A live stream's names one network and no fvip (four of four).
     */
    public static @Nullable String toFallbackUrl(@Nullable String url) {
        URI uri = parse(url);
        String host = uri != null ? uri.getHost() : null;

        if (host == null || !host.endsWith(GOOGLEVIDEO_SUFFIX)) {
            return null;
        }

        String fvip = getQueryParameter(uri.getRawQuery(), "fvip");
        String networks = getQueryParameter(uri.getRawQuery(), "mn");

        if (!isHostLabel(fvip) || networks == null) {
            return null;
        }

        String[] network = networks.split(",");

        if (network.length < 2 || !isHostLabel(network[1])) {
            return null;
        }

        String fallbackHost = "r" + fvip + "---" + network[1] + GOOGLEVIDEO_SUFFIX;

        if (fallbackHost.equalsIgnoreCase(host)) {
            return null;
        }

        String result = replaceHost(url, uri, fallbackHost);

        return result != null ? appendQueryParameter(result, "fallback_count", "1") : null;
    }

    /**
     * The URL on the redirector, which answers with a redirect to a host that works: the YouTube app's last resort. Only for a GET:
     * OkHttp follows a 302 to a POST with a GET, without its body. Null when the URL isn't a media one with its parameters in the
     * query (e.g. a manifest, or a live segment's path-style URL), or is on the redirector already.
     */
    public static @Nullable String toRedirectorUrl(@Nullable String url) {
        URI uri = parse(url);
        String host = uri != null ? uri.getHost() : null;

        if (extractNetwork(host) == null || !VIDEOPLAYBACK_PATH.equals(uri.getRawPath())) {
            return null;
        }

        String result = replaceHost(url, uri, REDIRECTOR_HOST);

        if (result == null) {
            return null;
        }

        result = appendQueryParameter(result, "cmo", "pf=1");

        return host.endsWith(A1_SUFFIX) ? appendQueryParameter(result, "cmo", "td=a1.googlevideo.com") : result;
    }

    /**
     * Whether two URLs ask for the same media on the same host: host, path and signatures as the YouTube app compares them. Other
     * parameters (e.g. the request number or the segment) don't count.
     */
    public static boolean isSameMedia(@Nullable String url, @Nullable String other) {
        URI uri = parse(url);
        URI otherUri = parse(other);

        if (uri == null || otherUri == null) {
            return false;
        }

        return equalsIgnoreCase(uri.getHost(), otherUri.getHost())
                && equals(uri.getRawPath(), otherUri.getRawPath())
                && equals(getQueryParameter(uri.getRawQuery(), "signature"), getQueryParameter(otherUri.getRawQuery(), "signature"))
                && equals(getQueryParameter(uri.getRawQuery(), "sig"), getQueryParameter(otherUri.getRawQuery(), "sig"))
                && equals(getQueryParameter(uri.getRawQuery(), "lsig"), getQueryParameter(otherUri.getRawQuery(), "lsig"));
    }

    public static boolean isRedirector(@Nullable String url) {
        return REDIRECTOR_HOST.equalsIgnoreCase(getHost(url));
    }

    public static @Nullable String getHost(@Nullable String url) {
        URI uri = parse(url);

        return uri != null ? uri.getHost() : null;
    }

    /**
     * The URL on another's server: a URL names its servers in parameters signed apart from the rest (lsparams, by lsig), so they can be
     * another's, of the same video. Of two answers for a video, the first server was the same and the second often wasn't (5 of 9 runs,
     * 2026-12-23), and one's URL is refused on the other's (HTTP 400). With its parameters it was given.
     *
     * @return null when the other names none
     */
    public static @Nullable String withServersOf(@Nullable String url, @Nullable String other) {
        URI uri = parse(url);
        URI otherUri = parse(other);
        String host = otherUri != null ? otherUri.getHost() : null;
        String otherParams = otherUri != null ? getQueryParameter(otherUri.getRawQuery(), "lsparams") : null;

        if (uri == null || uri.getRawQuery() == null || host == null || otherParams == null) {
            return null;
        }

        String params = getQueryParameter(uri.getRawQuery(), "lsparams");
        List<String> query = new ArrayList<>();
        addParameters(query, uri.getRawQuery(), params != null ? params : "", false);
        addParameters(query, otherUri.getRawQuery(), otherParams, true);
        String result = replaceHost(url, uri, host);

        return result != null ? result.substring(0, result.indexOf('?') + 1) + join(query) : null;
    }

    /**
     * @param serverParams the ones that name the servers, with commas
     * @param isServers whether these are added, or the others
     */
    private static void addParameters(List<String> query, String rawQuery, String serverParams, boolean isServers) {
        Set<String> names = new HashSet<>(Arrays.asList(serverParams.split(",")));
        names.addAll(Arrays.asList("lsparams", "lsig", "fvip", "fallback_count"));

        for (String parameter : rawQuery.split("&")) {
            if (names.contains(parameter.split("=", 2)[0]) == isServers) {
                query.add(parameter);
            }
        }
    }

    private static String join(List<String> parameters) {
        StringBuilder result = new StringBuilder();

        for (String parameter : parameters) {
            result.append(result.length() > 0 ? "&" : "").append(parameter);
        }

        return result.toString();
    }

    /**
     * Whether two hosts are of the same media server: "rr5---sn-x" is "r5---sn-x", the one a redirect names and the one a URL's fallback
     * does (see #toFallbackUrl)
     */
    public static boolean isSameServer(@Nullable String host, @Nullable String other) {
        return host != null && other != null && toServer(host).equalsIgnoreCase(toServer(other));
    }

    private static String toServer(String host) {
        return host.regionMatches(true, 0, "rr", 0, 2) ? host.substring(1) : host;
    }

    /**
     * Skips the media network of this URL's host for a while (see FAILED_NETWORK_TTL_MS, #getNextSkipMs)
     */
    public static void markNetworkFailed(@Nullable String url) {
        markNetworkFailed(url, nowMs());
    }

    @VisibleForTesting
    static void markNetworkFailed(@Nullable String url, long nowMs) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return;
        }

        Store store;
        long skipMs;

        synchronized (sFailedNetworks) {
            restoreIfNeeded();
            skipMs = getNextSkipMs(network, nowMs);
            sFailedNetworks.put(network, nowMs + skipMs);
            sFailedAtMs.put(network, nowMs);
            sSkipMs.put(network, skipMs);
            store = sStore;
        }

        if (store != null) {
            store.onNetworkFailed(network, skipMs);
        }
    }

    /**
     * How long the network is skipped for at a failure now: FAILED_NETWORK_TTL_MS; twice its last skip, up to MAX_FAILED_NETWORK_TTL_MS,
     * when that one ran out and came within REFAIL_MEMORY_MS of now (the network fails again and again, e.g. an ISP's cache node that
     * hangs); its last skip again while it's still skipped (asked anyway, e.g. its URL's other host failed too). Under sFailedNetworks'
     * lock.
     */
    private static long getNextSkipMs(String network, long nowMs) {
        Long lastAtMs = sFailedAtMs.get(network);
        Long lastSkipMs = sSkipMs.get(network);

        if (lastAtMs == null || lastSkipMs == null) {
            return FAILED_NETWORK_TTL_MS;
        }

        Long expiresAt = sFailedNetworks.get(network);

        if (expiresAt != null && expiresAt > nowMs) {
            return lastSkipMs;
        }

        if (nowMs - lastAtMs > REFAIL_MEMORY_MS) {
            return FAILED_NETWORK_TTL_MS;
        }

        return Math.min(lastSkipMs * 2, MAX_FAILED_NETWORK_TTL_MS);
    }

    /**
     * How long the network of this URL's host was skipped for at its last failure, -1 for none known
     */
    @VisibleForTesting
    static long getSkipMs(@Nullable String url) {
        String network = extractNetwork(getHost(url));

        synchronized (sFailedNetworks) {
            Long skipMs = network != null ? sSkipMs.get(network) : null;

            return skipMs != null ? skipMs : -1;
        }
    }

    /**
     * Keeps the networks marked failed across runs, and gives back the ones still within FAILED_NETWORK_TTL_MS at the first mark or
     * check. Null for none.
     */
    public static void setStore(@Nullable Store store) {
        synchronized (sFailedNetworks) {
            sStore = store;
            sIsRestored = false;
        }

        synchronized (sRedirects) {
            sIsLeftRestored = false;
        }
    }

    /**
     * Under sFailedNetworks' lock
     */
    private static void restoreIfNeeded() {
        Store store = sStore;

        if (sIsRestored || store == null) {
            return;
        }

        sIsRestored = true;
        long now = nowMs();
        Map<String, Long> skips = store.getSkipMs();

        for (Map.Entry<String, Long> failed : store.getFailedAgoMs().entrySet()) {
            String network = failed.getKey();
            Long agoMs = failed.getValue();
            Long keptSkipMs = skips.get(network);
            long skipMs = keptSkipMs != null && keptSkipMs > 0 ? keptSkipMs : FAILED_NETWORK_TTL_MS;
            long leftMs = agoMs != null ? skipMs - agoMs : -1;

            // What its next failure is skipped for, across runs (see #getNextSkipMs)
            if (agoMs != null && !sFailedAtMs.containsKey(network)) {
                sFailedAtMs.put(network, now - agoMs);
                sSkipMs.put(network, skipMs);
            }

            if (leftMs > 0 && !sFailedNetworks.containsKey(network)) {
                sFailedNetworks.put(network, now + leftMs);
            }
        }
    }

    /**
     * The media network of the host, e.g. sn-4gxb5u-qo3l of rr1---sn-4gxb5u-qo3l.googlevideo.com; null for another host
     */
    public static @Nullable String getNetwork(@Nullable String host) {
        return extractNetwork(host);
    }

    /**
     * The media networks a googlevideo URL names: its host's, and those of its mn parameter, which a live segment's and a playlist's URL
     * has in its path ("/mn/sn-a,sn-b/"). Empty for another URL.
     */
    public static Set<String> getNetworks(@Nullable String url) {
        Set<String> result = new HashSet<>();
        URI uri = parse(url);
        String host = getHost(url);
        String network = extractNetwork(host);

        if (network != null) {
            result.add(network);
        }

        String named = uri != null ? getQueryParameter(uri.getRawQuery(), "mn") : null;
        named = named == null && uri != null && host != null && host.endsWith(GOOGLEVIDEO_SUFFIX) ? getPathParameter(uri.getRawPath(), "mn")
                : named;

        if (named != null) {
            for (String name : named.split(",")) {
                if (!name.isEmpty()) {
                    result.add(name.toLowerCase());
                }
            }
        }

        return result;
    }

    public static boolean isNetworkFailed(@Nullable String url) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return false;
        }

        synchronized (sFailedNetworks) {
            restoreIfNeeded();
            Long expiresAt = sFailedNetworks.get(network);

            if (expiresAt == null) {
                return false;
            }

            if (expiresAt <= nowMs()) {
                sFailedNetworks.remove(network);
                return false;
            }

            return true;
        }
    }

    /**
     * Not skipped anymore: e.g. every host of a URL failed, and the first is tried again (see SabrCdnSelector)
     */
    public static void clearNetworkFailed(@Nullable String url) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return;
        }

        synchronized (sFailedNetworks) {
            restoreIfNeeded();
            sFailedNetworks.remove(network);
            // Every host failed: its next failure says nothing of a network that fails again and again
            sFailedAtMs.remove(network);
            sSkipMs.remove(network);
        }
    }

    /**
     * The server sent a SABR stream from one URL's host to another's (see SabrStream#processSabrRedirect): the next streams whose first
     * network is the one that redirected may be started where this one was sent (see #getRedirectEnd). A redirect within a network, or
     * to or from another server than a googlevideo one, says nothing of networks and isn't kept.
     */
    public static void markNetworkRedirected(@Nullable String fromUrl, @Nullable String toUrl) {
        markNetworkRedirected(fromUrl, toUrl, nowMs());
    }

    @VisibleForTesting
    static void markNetworkRedirected(@Nullable String fromUrl, @Nullable String toUrl, long nowMs) {
        String from = extractNetwork(getHost(fromUrl));
        String to = extractNetwork(getHost(toUrl));

        if (from == null || to == null || from.equals(to)) {
            return;
        }

        synchronized (sRedirects) {
            sRedirects.remove(from);
            sRedirects.put(from, new Redirect(to, nowMs));
            Iterator<String> oldest = sRedirects.keySet().iterator();

            while (sRedirects.size() > MAX_REDIRECTS && oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    /**
     * Where the SABR streams asked on this URL's network ended up within the last REDIRECT_TTL_MS: the network its redirect sent them
     * to, or the last one when that one redirected them on too (up to MAX_REDIRECT_HOPS in a row). Null when the network didn't
     * redirect lately, when its redirects come back round, or go on further than that: no end is known then.
     */
    @Nullable
    public static Redirected getRedirectEnd(@Nullable String url) {
        return getRedirectEnd(url, nowMs());
    }

    @VisibleForTesting
    @Nullable
    static Redirected getRedirectEnd(@Nullable String url, long nowMs) {
        String from = extractNetwork(getHost(url));

        if (from == null) {
            return null;
        }

        synchronized (sRedirects) {
            Set<String> seen = new HashSet<>();
            seen.add(from);
            String network = from;
            long agoMs = -1;

            for (int hop = 0; hop <= MAX_REDIRECT_HOPS; hop++) {
                Redirect redirect = sRedirects.get(network);

                if (redirect == null || nowMs - redirect.atMs > REDIRECT_TTL_MS) {
                    // Where they ended up: a network that kept them
                    return hop == 0 ? null : new Redirected(from, network, agoMs);
                }

                if (hop == MAX_REDIRECT_HOPS || !seen.add(redirect.toNetwork)) {
                    return null;
                }

                if (hop == 0) {
                    agoMs = Math.max(0, nowMs - redirect.atMs);
                }

                network = redirect.toNetwork;
            }

            return null;
        }
    }

    /**
     * A stream was started on this URL's host, not its first one, for the redirects its first network made lately (see
     * SabrCdnSelector): kept till the stream's first request tells it (see #pollRedirectFollowed)
     */
    public static void onRedirectFollowed(@Nullable String url, Redirected redirected) {
        String host = getHost(url);

        if (host == null) {
            return;
        }

        synchronized (sRedirects) {
            // A few streams' at most: ones never asked for (e.g. a video left before its first request)
            if (sFollowed.size() >= MAX_REDIRECTS) {
                sFollowed.clear();
            }

            sFollowed.put(host.toLowerCase(), new Followed(redirected, nowMs()));
        }
    }

    /**
     * Of a request to this URL's host: the redirects its stream was started there for, told once, e.g. for the app's record of a video
     * start. Null for none.
     */
    @Nullable
    public static Redirected pollRedirectFollowed(@Nullable String url) {
        String host = getHost(url);

        if (host == null) {
            return null;
        }

        synchronized (sRedirects) {
            Followed followed = sFollowed.remove(host.toLowerCase());

            return followed != null && nowMs() - followed.atMs <= FOLLOWED_TTL_MS ? followed.redirected : null;
        }
    }

    /**
     * A stall's reload left this URL's network for its loads crawling there, with the formats fetched again rather than the network
     * marked failed (see the app's VideoLoaderController#leaveCrawlingServer: its other host's may be marked already). For
     * AVOIDED_TTL_MS a stream isn't started on it for a redirect remembered (see SabrCdnSelector#preferRedirectEnd), nor moved onto it by
     * one whose URL names another network (see #avoidRedirect). PEXQ65WF #18, #19: two Shorts' crawl reloads fetched new formats, and
     * their streams went straight back to the server that had crawled ("network redirected 0 s ago"): 13.3 s to play, and a start the
     * user left after 7 s.
     */
    public static void markNetworkAvoided(@Nullable String url) {
        markNetworkAvoided(url, nowMs());
    }

    @VisibleForTesting
    static void markNetworkAvoided(@Nullable String url, long nowMs) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return;
        }

        synchronized (sRedirects) {
            sAvoidedNetworks.put(network, nowMs + AVOIDED_TTL_MS);
            sLeftAtMs.put(network, nowMs);
        }
    }

    /**
     * The network of this URL's host was avoided (see #markNetworkAvoided) within LEFT_TTL_MS: left for a crawl, had none of a stream's
     * formats, or answered HTTP 404. The URL's other host is asked first, when it's none of this (see SabrCdnSelector, the app's
     * GoogleVideoFallback).
     */
    public static boolean isNetworkLeft(@Nullable String url) {
        return isNetworkLeft(url, nowMs());
    }

    @VisibleForTesting
    static boolean isNetworkLeft(@Nullable String url, long nowMs) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return false;
        }

        restoreLeftIfNeeded();

        synchronized (sRedirects) {
            Long leftAtMs = sLeftAtMs.get(network);

            if (leftAtMs == null) {
                return false;
            }

            if (nowMs - leftAtMs > LEFT_TTL_MS) {
                sLeftAtMs.remove(network);
                return false;
            }

            return true;
        }
    }

    private static void restoreLeftIfNeeded() {
        Store store;

        synchronized (sFailedNetworks) {
            store = sStore;
        }

        synchronized (sRedirects) {
            if (sIsLeftRestored || store == null) {
                return;
            }

            sIsLeftRestored = true;
        }

        // Asked out of the locks: the store has its own
        Map<String, Long> left = store.getLeftAgoMs();
        long now = nowMs();

        synchronized (sRedirects) {
            for (Map.Entry<String, Long> entry : left.entrySet()) {
                if (entry.getValue() != null && !sLeftAtMs.containsKey(entry.getKey())) {
                    sLeftAtMs.put(entry.getKey(), now - entry.getValue());
                }
            }
        }
    }

    /**
     * The URL's server answered a load of the media: the other track's loads go there when their own server doesn't answer (see
     * SabrManifest#maybeUseNextCdn, the app's GoogleVideoFallback). AJ9T6RT0 #4: the audio's segment came in 0.2 s, and the video's was
     * asked of three dead servers for 20 s; 429JEW5D #2: the video came from a third server, the audio hung on the first two.
     *
     * @param url the one that answered, after any redirect
     */
    public static void markHostAnswered(@Nullable String url) {
        markHostAnswered(url, nowMs());
    }

    @VisibleForTesting
    static void markHostAnswered(@Nullable String url, long nowMs) {
        String host = getHost(url);

        if (extractNetwork(host) == null) {
            return;
        }

        String server = toServer(host).toLowerCase();

        synchronized (sAnsweredAtMs) {
            sAnsweredAtMs.remove(server);
            sAnsweredAtMs.put(server, nowMs);

            if (sAnsweredAtMs.size() > MAX_ANSWERING) {
                Iterator<String> oldest = sAnsweredAtMs.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
        }
    }

    /**
     * The URL's server didn't answer a load, or failed it: what it answered before says nothing any more (see #markHostAnswered)
     */
    public static void markHostUnanswered(@Nullable String url) {
        String host = getHost(url);

        if (extractNetwork(host) == null) {
            return;
        }

        synchronized (sAnsweredAtMs) {
            sAnsweredAtMs.remove(toServer(host).toLowerCase());
        }
    }

    /**
     * The URL's server answered a load of the media within ANSWERING_TTL_MS, and failed none since
     */
    public static boolean isHostAnswering(@Nullable String url) {
        return isHostAnswering(url, nowMs());
    }

    @VisibleForTesting
    static boolean isHostAnswering(@Nullable String url, long nowMs) {
        String host = getHost(url);

        if (extractNetwork(host) == null) {
            return false;
        }

        synchronized (sAnsweredAtMs) {
            Long atMs = sAnsweredAtMs.get(toServer(host).toLowerCase());

            return atMs != null && nowMs - atMs <= ANSWERING_TTL_MS;
        }
    }

    public static boolean isNetworkAvoided(@Nullable String url) {
        return isNetworkAvoided(url, nowMs());
    }

    @VisibleForTesting
    static boolean isNetworkAvoided(@Nullable String url, long nowMs) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return false;
        }

        synchronized (sRedirects) {
            Long endsAt = sAvoidedNetworks.get(network);

            if (endsAt == null) {
                return false;
            }

            if (endsAt <= nowMs) {
                sAvoidedNetworks.remove(network);
                return false;
            }

            return true;
        }
    }

    /**
     * Where a SABR stream the server redirects from one URL to another goes: the redirect URL's other host (see #toFallbackUrl) when the
     * redirect's network is avoided (see #markNetworkAvoided) and the other host's network is neither avoided, failed, nor the one that
     * redirected (whose server would redirect again); else the redirect URL as it is
     */
    public static String avoidRedirect(@Nullable String fromUrl, String toUrl) {
        if (!isNetworkAvoided(toUrl)) {
            return toUrl;
        }

        String otherUrl = toFallbackUrl(toUrl);
        String otherNetwork = otherUrl != null ? extractNetwork(getHost(otherUrl)) : null;

        if (otherNetwork == null || otherNetwork.equals(extractNetwork(getHost(fromUrl))) || isNetworkAvoided(otherUrl)
                || isNetworkFailed(otherUrl)) {
            return toUrl;
        }

        return otherUrl;
    }

    @VisibleForTesting
    public static void clearFailedNetworks() {
        synchronized (sFailedNetworks) {
            sFailedNetworks.clear();
            sFailedAtMs.clear();
            sSkipMs.clear();
            sStore = null;
            sIsRestored = false;
        }

        synchronized (sRedirects) {
            sRedirects.clear();
            sFollowed.clear();
            sAvoidedNetworks.clear();
            sLeftAtMs.clear();
            sIsLeftRestored = false;
        }

        synchronized (sAnsweredAtMs) {
            sAnsweredAtMs.clear();
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000; // monotonic, no Android dependency
    }

    /**
     * The media network of a host: sn-4gxb5u-qo3l of rr1---sn-4gxb5u-qo3l.googlevideo.com
     */
    private static @Nullable String extractNetwork(@Nullable String host) {
        if (host == null || !host.endsWith(GOOGLEVIDEO_SUFFIX)) {
            return null;
        }

        int networkStart = host.indexOf("---");
        int networkEnd = host.length() - GOOGLEVIDEO_SUFFIX.length();

        if (networkStart < 0 || networkStart + 3 >= networkEnd) {
            return null;
        }

        return host.substring(networkStart + 3, networkEnd).toLowerCase();
    }

    private static boolean isHostLabel(@Nullable String value) {
        return value != null && value.matches("[A-Za-z0-9-]+");
    }

    private static @Nullable URI parse(@Nullable String url) {
        if (url == null) {
            return null;
        }

        try {
            return URI.create(url);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static @Nullable String getQueryParameter(@Nullable String rawQuery, String key) {
        if (rawQuery == null) {
            return null;
        }

        for (String pair : rawQuery.split("&")) {
            int separator = pair.indexOf('=');
            String rawKey = separator >= 0 ? pair.substring(0, separator) : pair;

            if (key.equals(decode(rawKey))) {
                return decode(separator >= 0 ? pair.substring(separator + 1) : "");
            }
        }

        return null;
    }

    /**
     * Of a path made of names and values, e.g. "/videoplayback/id/1/mn/sn-a%2Csn-b/": null for none
     */
    private static @Nullable String getPathParameter(@Nullable String rawPath, String key) {
        String[] segments = rawPath != null ? rawPath.split("/") : new String[0];

        for (int i = 0; i < segments.length - 1; i++) {
            if (key.equals(segments[i])) {
                return decode(segments[i + 1]);
            }
        }

        return null;
    }

    private static String appendQueryParameter(String url, String key, String value) {
        int fragmentStart = url.indexOf('#');
        String base = fragmentStart >= 0 ? url.substring(0, fragmentStart) : url;
        String fragment = fragmentStart >= 0 ? url.substring(fragmentStart) : "";
        String separator = base.indexOf('?') < 0 ? "?" : base.endsWith("?") || base.endsWith("&") ? "" : "&";

        return base + separator + encode(key) + "=" + encode(value) + fragment;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return value;
        }
    }

    private static String encode(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static @Nullable String replaceHost(String url, URI uri, String host) {
        String oldAuthority = uri.getRawAuthority();

        if (oldAuthority == null || uri.getRawUserInfo() != null) {
            return null;
        }

        String newAuthority = uri.getPort() >= 0 ? host + ":" + uri.getPort() : host;
        int authorityStart = url.indexOf("//" + oldAuthority);

        if (authorityStart < 0) {
            return null;
        }

        authorityStart += 2;

        return url.substring(0, authorityStart) + newAuthority + url.substring(authorityStart + oldAuthority.length());
    }

    private static boolean equals(@Nullable String a, @Nullable String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean equalsIgnoreCase(@Nullable String a, @Nullable String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }
}
