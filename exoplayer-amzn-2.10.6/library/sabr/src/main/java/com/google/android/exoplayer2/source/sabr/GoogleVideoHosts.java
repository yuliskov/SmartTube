package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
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
    private static final long FAILED_NETWORK_TTL_MS = 30 * 60 * 1_000;
    private static final Map<String, Long> sFailedNetworks = new HashMap<>();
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
         * The networks marked failed by the runs before (and this one), with how long ago each was. Asked once, at the first mark or
         * check, on its thread.
         */
        Map<String, Long> getFailedAgoMs();
    }

    private GoogleVideoHosts() {
    }

    /**
     * The URL on the fallback host the YouTube app switches to: {@code r{fvip}---{mn[1]}.googlevideo.com}, with
     * {@code fallback_count=1}. Null when the URL doesn't name one (no fvip or a single network) or is already on it.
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

    public static @Nullable String getHost(@Nullable String url) {
        URI uri = parse(url);

        return uri != null ? uri.getHost() : null;
    }

    /**
     * Skips the media network of this URL's host for a while (see FAILED_NETWORK_TTL_MS)
     */
    public static void markNetworkFailed(@Nullable String url) {
        String network = extractNetwork(getHost(url));

        if (network == null) {
            return;
        }

        Store store;

        synchronized (sFailedNetworks) {
            restoreIfNeeded();
            sFailedNetworks.put(network, nowMs() + FAILED_NETWORK_TTL_MS);
            store = sStore;
        }

        if (store != null) {
            store.onNetworkFailed(network);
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

        for (Map.Entry<String, Long> failed : store.getFailedAgoMs().entrySet()) {
            Long agoMs = failed.getValue();
            long leftMs = agoMs != null ? FAILED_NETWORK_TTL_MS - agoMs : -1;

            if (leftMs > 0 && !sFailedNetworks.containsKey(failed.getKey())) {
                sFailedNetworks.put(failed.getKey(), now + leftMs);
            }
        }
    }

    /**
     * The media network of the host, e.g. sn-4gxb5u-qo3l of rr1---sn-4gxb5u-qo3l.googlevideo.com; null for another host
     */
    public static @Nullable String getNetwork(@Nullable String host) {
        return extractNetwork(host);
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

    @VisibleForTesting
    public static void clearFailedNetworks() {
        synchronized (sFailedNetworks) {
            sFailedNetworks.clear();
            sStore = null;
            sIsRestored = false;
        }

        synchronized (sRedirects) {
            sRedirects.clear();
            sFollowed.clear();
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
