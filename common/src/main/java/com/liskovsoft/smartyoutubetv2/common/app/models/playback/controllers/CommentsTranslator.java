package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Translates comment text through the unofficial Google Translate endpoint
 * (the same one used by other open source clients). Every failure is
 * fail-open: the original text is returned so comments always load.
 */
class CommentsTranslator {
    private static final String TAG = CommentsTranslator.class.getSimpleName();
    private static final String ENDPOINT = "https://translate.googleapis.com/translate_a/single";
    private static final String USER_AGENT =
            "Mozilla/5.0 (X11; Ubuntu; Linux i686; rv:56.0) Gecko/20100101 Firefox/56.0";
    private static final int MAX_CHUNK_LENGTH = 1_500;
    private static final int MAX_CACHE_SIZE = 500;
    private static final long RATE_LIMIT_BACKOFF_MS = 60_000;
    private static volatile long sRateLimitedUntilMs;
    private static final Map<String, String> CACHE =
            new LinkedHashMap<String, String>(MAX_CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_CACHE_SIZE;
                }
            };

    private final OkHttpClient mClient;

    CommentsTranslator() {
        mClient = OkHttpManager.instance().getClient().newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    // Visible for tests
    CommentsTranslator(OkHttpClient client) {
        mClient = client;
    }

    String translate(String text, String targetLanguage) {
        if (!shouldTranslate(text) || targetLanguage == null || targetLanguage.isEmpty()) {
            return text;
        }

        String cacheKey = targetLanguage + '\0' + text;
        synchronized (CACHE) {
            String cached = CACHE.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }

        if (System.currentTimeMillis() < sRateLimitedUntilMs) {
            return text;
        }

        String translated = translateUncached(text, targetLanguage);
        if (translated == null) {
            return text;
        }

        synchronized (CACHE) {
            CACHE.put(cacheKey, translated);
        }
        return translated;
    }

    private String translateUncached(String text, String targetLanguage) {
        try {
            StringBuilder result = new StringBuilder();
            int start = 0;
            while (start < text.length()) {
                int end = Math.min(start + MAX_CHUNK_LENGTH, text.length());
                if (end < text.length()) {
                    int split = text.lastIndexOf(' ', end);
                    if (split > start) {
                        end = split + 1;
                    } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                        end--;
                    }
                }
                String chunk = text.substring(start, end);
                if (!shouldTranslate(chunk)) {
                    result.append(chunk);
                } else {
                    String translatedChunk = requestTranslation(chunk, targetLanguage);
                    if (translatedChunk == null) {
                        return null;
                    }
                    result.append(translatedChunk);
                }
                start = end;
            }
            return result.toString();
        } catch (Exception e) {
            Log.e(TAG, "Comment translation failed: " + e.getMessage());
            return null;
        }
    }

    private String requestTranslation(String text, String targetLanguage) throws IOException {
        Request request = new Request.Builder()
                .url(buildUrl(text, targetLanguage))
                .header("User-Agent", USER_AGENT)
                .build();

        try (Response response = mClient.newCall(request).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                Log.e(TAG, "Comment translation HTTP " + response.code());
                if (response.code() == 429) {
                    // Stop hammering a rate-limited endpoint for a while.
                    sRateLimitedUntilMs = System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS;
                }
                return null;
            }
            String responseBody = body.string();
            if (responseBody.contains("google.com/sorry")) {
                sRateLimitedUntilMs = System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS;
                return null;
            }
            return parseResponse(responseBody, text, targetLanguage);
        }
    }

    static String buildUrl(String text, String targetLanguage) throws UnsupportedEncodingException {
        return ENDPOINT + "?client=gtx&sl=auto&tl=" + URLEncoder.encode(targetLanguage, "UTF-8")
                + "&dj=1&dt=t&q=" + URLEncoder.encode(text, "UTF-8");
    }

    /**
     * Returns the translated text, the original text when it is already in
     * the target language, or null when the response cannot be used.
     */
    static String parseResponse(String response, String originalText, String targetLanguage) {
        try {
            JSONObject json = new JSONObject(response);
            String sourceLanguage = json.optString("src", null);
            if (sourceLanguage != null && normalizeLanguage(sourceLanguage)
                    .equals(normalizeLanguage(targetLanguage))) {
                return originalText;
            }

            JSONArray sentences = json.optJSONArray("sentences");
            if (sentences == null) {
                return null;
            }

            StringBuilder translated = new StringBuilder();
            for (int i = 0; i < sentences.length(); i++) {
                JSONObject sentence = sentences.optJSONObject(i);
                if (sentence != null) {
                    translated.append(sentence.optString("trans", ""));
                }
            }
            return translated.length() > 0 ? translated.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean shouldTranslate(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            if (Character.isLetter(codePoint)) {
                return true;
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }

    static String normalizeLanguage(String language) {
        if (language == null) {
            return "";
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if ("zh".equals(normalized) || "zh-cn".equals(normalized) || "zh-hans".equals(normalized)) {
            return "zh-CN";
        }
        if ("zh-tw".equals(normalized) || "zh-hk".equals(normalized) || "zh-hant".equals(normalized)) {
            return "zh-TW";
        }
        int dash = normalized.indexOf('-');
        return dash > 0 ? normalized.substring(0, dash) : normalized;
    }
}
