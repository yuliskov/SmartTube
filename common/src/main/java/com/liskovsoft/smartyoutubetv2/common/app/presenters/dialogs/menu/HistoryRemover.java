package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.ArrayList;
import java.util.List;

/**
 * Removes several History cards at once
 */
public class HistoryRemover {
    private static final String TAG = HistoryRemover.class.getSimpleName();
    /**
     * Pause between the YouTube calls, so they aren't sent all at once
     */
    public static final long REMOVE_DELAY_MS = 500;

    /**
     * Videos that can be chosen together with the pressed card: the History page it was loaded with
     */
    public static List<Video> getCandidates(Video pressed) {
        List<Video> result = new ArrayList<>();

        if (pressed == null || pressed.getGroup() == null) {
            return result;
        }

        // Copy: the group changes while its cards are removed
        for (Video item : pressed.getGroup().getVideos()) {
            if (item != null && item.videoId != null && !containsSame(result, item)) {
                result.add(item);
            }
        }

        return result;
    }

    /**
     * Feedback tokens that remove the videos from the YouTube history
     */
    public static List<String> getTokens(List<Video> items) {
        List<String> result = new ArrayList<>();

        for (Video item : items) {
            String token = item.mediaItem != null ? item.mediaItem.getFeedbackToken() : null;

            if (token != null && !result.contains(token)) {
                result.add(token);
            }
        }

        return result;
    }

    /**
     * Sends the removals one by one (blocking, run off the main thread). A failed one doesn't stop the rest.
     *
     * @return the number of removals that went through
     */
    public static int removeAll(MediaItemService service, List<String> tokens, long delayMs) {
        int done = 0;

        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0 && delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            // Returns the error instead of passing it to the global error handler
            Throwable error = service.markAsNotInterestedObserve(tokens.get(i)).ignoreElements().blockingGet();

            if (error == null) {
                done++;
            } else {
                Log.e(TAG, "Remove from history error: %s", error.getMessage());
            }
        }

        return done;
    }

    private static boolean containsSame(List<Video> items, Video item) {
        for (Video video : items) {
            if (video == item) {
                return true;
            }
        }

        return false;
    }
}
