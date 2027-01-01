package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;

/**
 * The direct URLs of a SABR video's formats, which its own client's answer has none of: asked of another client by the app. A SABR
 * server and a direct URL's share a cache, so what's asked for by the URL is there for the SABR request (see SabrCacheWarmer). Called on
 * a thread that may wait.
 */
public interface SabrDirectUrls {
    /**
     * Of the same file as the SABR stream's format: its itag, its time and its variant
     *
     * @return null for none, or when they couldn't be got
     */
    @Nullable
    String getUrl(int itag, long lastModified, @Nullable String xtags);

    /**
     * Of the format's file, known with its URL: the init segment and the index after it, which a SABR answer to an init request has
     *
     * @return how many bytes from the file's beginning they are, -1 for not known
     */
    long getInitBytes(int itag, long lastModified, @Nullable String xtags);

    /**
     * The server refused the URL: the next one is of another answer
     */
    void onRefused(String url);
}
