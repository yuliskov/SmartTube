package com.liskovsoft.smartyoutubetv2.common.utils;

import android.net.Uri;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;
import com.liskovsoft.sharedutils.rx.RxHelper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

import io.reactivex.Observable;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Channel live links, e.g. https://www.youtube.com/@LofiGirl/live<br/>
 * YouTube itself is asked what such a link points to: the live video, or the channel page when nothing is on air.
 */
public class LiveUrlResolver {
    private static final String RESOLVE_URL = "https://www.youtube.com/youtubei/v1/navigation/resolve_url?prettyPrint=false";
    private static final String CLIENT_NAME = "WEB";
    private static final String CLIENT_VERSION = "2.20261201.00.00";
    private static final Pattern HOST_PATTERN = Pattern.compile("(www\\.|m\\.)?youtube\\.com", Pattern.CASE_INSENSITIVE);

    public static class Result {
        /**
         * Null when the channel isn't live
         */
        public final String videoId;
        /**
         * Null when the channel is live
         */
        public final String channelId;

        private Result(String videoId, String channelId) {
            this.videoId = videoId;
            this.channelId = channelId;
        }
    }

    /**
     * Matches /@handle/live, /channel/ID/live, /c/name/live and /user/name/live
     */
    public static boolean isLiveUrl(Uri uri) {
        if (uri == null || uri.isOpaque() || uri.getHost() == null || !HOST_PATTERN.matcher(uri.getHost()).matches()) {
            return false;
        }

        List<String> segments = uri.getPathSegments();
        int size = segments.size();

        if (size < 2 || !"live".equals(segments.get(size - 1))) {
            return false;
        }

        return (size == 2 && Helpers.startsWith(segments.get(0), "@"))
                || (size == 3 && Helpers.equalsAny(segments.get(0), "channel", "c", "user"));
    }

    public static Observable<Result> resolveObserve(Uri uri) {
        return RxHelper.fromCallable(() -> resolve(uri));
    }

    private static Result resolve(Uri uri) throws IOException, JSONException {
        JSONObject client = new JSONObject()
                .put("clientName", CLIENT_NAME)
                .put("clientVersion", CLIENT_VERSION);
        // The resolver knows https links only
        JSONObject body = new JSONObject()
                .put("context", new JSONObject().put("client", client))
                .put("url", "https://www.youtube.com" + uri.getEncodedPath());

        Request request = new Request.Builder()
                .url(RESOLVE_URL)
                .post(RequestBody.create(MediaType.parse("application/json"), body.toString()))
                .build();

        try (Response response = OkHttpManager.instance().getClient().newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("Can't resolve the url. Response code: " + response.code());
            }

            JSONObject endpoint = new JSONObject(response.body().string()).getJSONObject("endpoint");
            JSONObject watch = endpoint.optJSONObject("watchEndpoint");

            if (watch != null) {
                return new Result(watch.getString("videoId"), null);
            }

            return new Result(null, endpoint.getJSONObject("browseEndpoint").getString("browseId"));
        }
    }
}
