package com.liskovsoft.smartyoutubetv2.common.gentv;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Builds a bounded GHCP 1 recent-video grid with a media-row fallback. */
public final class GentvHomeContentSnapshot {
    public static final String ACTION_ID_EXTRA = "com.gentv.tv.home.ACTION_ID";
    public static final String ACTION_VIDEO_PREFIX = "v:";
    public static final int MAX_ITEMS = 9;

    private static final String TEMPLATE_MEDIA_GRID = "media_grid";
    private static final String TEMPLATE_MEDIA_ROW = "media_row";
    private static final int MEDIA_ROW_MAX_ITEMS = 6;
    private static final int TTL_SECONDS = 30;
    private static final int MAX_ID_LENGTH = 80;
    private static final int MAX_VIDEO_ID_LENGTH = 48;
    private static final int MAX_TITLE_LENGTH = 80;
    private static final int MAX_SUBTITLE_LENGTH = 160;
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private GentvHomeContentSnapshot() {
    }

    public static String build(
            List<State> states,
            String packageName,
            String title,
            String emptyTitle,
            String emptySubtitle,
            String actionSecret) throws JSONException {
        return build(states, packageName, title, emptyTitle, emptySubtitle,
                actionSecret, false, "More videos", "Earlier watched");
    }

    public static String build(
            List<State> states,
            String packageName,
            String title,
            String emptyTitle,
            String emptySubtitle,
            String actionSecret,
            boolean mediaGrid,
            String moreGroupTitle,
            String earlierGroupTitle) throws JSONException {
        JSONArray items = new JSONArray();
        Set<String> seenVideoIds = new HashSet<>();
        StringBuilder identity = new StringBuilder();
        int maxItems = mediaGrid ? MAX_ITEMS : MEDIA_ROW_MAX_ITEMS;

        if (states != null) {
            for (int index = states.size() - 1; index >= 0 && items.length() < maxItems; index--) {
                State state = states.get(index);
                Video video = state != null ? state.video : null;
                String videoId = safeText(video != null ? video.videoId : null, MAX_VIDEO_ID_LENGTH);
                String itemTitle = safeText(video != null ? video.getTitleFull() : null, MAX_TITLE_LENGTH);

                if (!isValidVideoId(videoId) || itemTitle == null || !seenVideoIds.add(videoId)) {
                    continue;
                }

                double progress = progress(state);

                String actionId = actionId(videoId, actionSecret);
                if (actionId == null) {
                    continue;
                }

                JSONObject item = new JSONObject()
                        .put("id", videoId)
                        .put("title", itemTitle)
                        .put("activity", packageName + "/com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity")
                        .put("actionId", actionId);

                if (video.getCardImageUrl() != null && !video.getCardImageUrl().isEmpty()) {
                    item.put("image", "content://" + packageName
                            + ".gentv.images/cover/" + videoId);
                }

                String subtitle = safeText(video.getSecondTitleFull(), MAX_SUBTITLE_LENGTH);
                if (subtitle == null) {
                    subtitle = safeText(video.getAuthor(), MAX_SUBTITLE_LENGTH);
                }
                if (subtitle != null) {
                    item.put("subtitle", subtitle);
                }
                if (progress > 0d) {
                    item.put("progress", progress);
                }
                if (mediaGrid && items.length() >= 3) {
                    item.put("group", items.length() < 6
                            ? requiredText(moreGroupTitle, 24, "More videos")
                            : requiredText(earlierGroupTitle, 24, "Earlier watched"));
                }

                items.put(item);
                identity.append(videoId).append(':').append(state.positionMs).append(';');
            }
        }

        if (items.length() == 0) {
            JSONObject emptyItem = new JSONObject()
                    .put("id", "empty")
                    .put("title", requiredText(emptyTitle, MAX_TITLE_LENGTH, "Nothing to continue yet"));
            String subtitle = safeText(emptySubtitle, MAX_SUBTITLE_LENGTH);
            if (subtitle != null) {
                emptyItem.put("subtitle", subtitle);
            }
            items.put(emptyItem);
        }

        JSONObject snapshot = new JSONObject()
                .put("protocolMajor", 1)
                .put("snapshotId", "recent-" + (mediaGrid ? "grid-" : "row-")
                        + Integer.toHexString(identity.toString().hashCode()))
                .put("template", mediaGrid ? TEMPLATE_MEDIA_GRID : TEMPLATE_MEDIA_ROW)
                .put("title", requiredText(title, MAX_TITLE_LENGTH, "Recently watched"))
                .put("privacy", "personal")
                .put("ttlSeconds", TTL_SECONDS)
                .put("items", items);

        return snapshot.toString();
    }

    public static String videoIdFromAction(String actionId, String actionSecret) {
        if (actionId == null || !actionId.startsWith(ACTION_VIDEO_PREFIX)) {
            return null;
        }

        int signatureSeparator = actionId.lastIndexOf(':');
        if (signatureSeparator <= ACTION_VIDEO_PREFIX.length()) {
            return null;
        }

        String videoId = actionId.substring(ACTION_VIDEO_PREFIX.length(), signatureSeparator);
        if (!isValidVideoId(videoId)) {
            return null;
        }

        String expected = actionId(videoId, actionSecret);
        if (expected == null) {
            return null;
        }

        return MessageDigest.isEqual(
                expected.getBytes(ASCII),
                actionId.getBytes(ASCII)) ? videoId : null;
    }

    private static String actionId(String videoId, String actionSecret) {
        if (videoId == null || actionSecret == null) {
            return null;
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    actionSecret.getBytes(UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(videoId.getBytes(UTF_8));
            StringBuilder signature = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                signature.append(String.format(java.util.Locale.US, "%02x", digest[index] & 0xff));
            }
            return ACTION_VIDEO_PREFIX + videoId + ':' + signature;
        } catch (java.security.GeneralSecurityException error) {
            return null;
        }
    }

    private static boolean isValidVideoId(String videoId) {
        if (videoId == null || videoId.length() < 6 || videoId.length() > MAX_VIDEO_ID_LENGTH) {
            return false;
        }

        for (int index = 0; index < videoId.length(); index++) {
            char value = videoId.charAt(index);
            if (!(value >= 'a' && value <= 'z')
                    && !(value >= 'A' && value <= 'Z')
                    && !(value >= '0' && value <= '9')
                    && value != '-' && value != '_') {
                return false;
            }
        }
        return true;
    }

    private static double progress(State state) {
        if (state == null || state.durationMs <= 0 || state.positionMs <= 0) {
            return 0d;
        }
        return Math.max(0d, Math.min(1d, state.positionMs / (double) state.durationMs));
    }

    private static String requiredText(String value, int maxLength, String fallback) {
        String result = safeText(value, maxLength);
        return result != null ? result : fallback;
    }

    private static String safeText(CharSequence value, int maxLength) {
        if (value == null) {
            return null;
        }

        String source = value.toString().trim();
        StringBuilder result = new StringBuilder(Math.min(source.length(), maxLength));
        for (int index = 0; index < source.length() && result.length() < maxLength; index++) {
            char character = source.charAt(index);
            if (Character.isISOControl(character)
                    || (character >= '\u202a' && character <= '\u202e')
                    || (character >= '\u2066' && character <= '\u2069')) {
                continue;
            }
            if (Character.isHighSurrogate(character)
                    && index + 1 < source.length()
                    && Character.isLowSurrogate(source.charAt(index + 1))) {
                if (result.length() + 2 > maxLength) {
                    break;
                }
                result.append(character).append(source.charAt(++index));
            } else if (!Character.isLowSurrogate(character)) {
                result.append(character);
            }
        }

        String cleaned = result.toString().trim();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
