package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.prefs.common.DataSaverBase;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class VideoLengthData extends DataSaverBase {
    public static final int NO_LIMIT = 0;
    /**
     * Available limits in ascending order
     */
    public static final List<Integer> LIMITS_MINUTES =
            Collections.unmodifiableList(Arrays.asList(1, 2, 3, 5, 10, 15, 20, 30, 45, 60, 90, 120));
    private static VideoLengthData sInstance;

    private VideoLengthData(Context context) {
        super(context, true);
    }

    public static VideoLengthData instance(Context context) {
        if (sInstance == null) {
            sInstance = new VideoLengthData(context.getApplicationContext());
        }

        return sInstance;
    }

    public boolean isFilterEnabled() {
        return getBoolean(0) && hasLimits();
    }

    /**
     * The limits are kept when the filter is disabled
     */
    public void setFilterEnabled(boolean enable) {
        setBoolean(0, enable);
    }

    public boolean hasLimits() {
        return getMinMinutes() != NO_LIMIT || getMaxMinutes() != NO_LIMIT;
    }

    public int getMinMinutes() {
        return Math.max(getInt(1, NO_LIMIT), NO_LIMIT); // -1 if a limit that was never set is restored
    }

    /**
     * Also enables the filter and raises the maximum if needed
     */
    public void setMinMinutes(int minutes) {
        setInt(1, minutes);

        if (minutes != NO_LIMIT) {
            if (getMaxMinutes() != NO_LIMIT && minutes >= getMaxMinutes()) {
                setInt(2, getHigherLimit(minutes));
            }
            setFilterEnabled(true);
        }
    }

    public int getMaxMinutes() {
        return Math.max(getInt(2, NO_LIMIT), NO_LIMIT); // see getMinMinutes
    }

    /**
     * Also enables the filter and lowers the minimum if needed
     */
    public void setMaxMinutes(int minutes) {
        setInt(2, minutes);

        if (minutes != NO_LIMIT) {
            if (minutes <= getMinMinutes()) {
                setInt(1, getLowerLimit(minutes));
            }
            setFilterEnabled(true);
        }
    }

    public boolean isHideUnknownLengthEnabled() {
        return getBoolean(3, true);
    }

    public void setHideUnknownLengthEnabled(boolean enable) {
        setBoolean(3, enable);
    }

    /**
     * @param durationMs zero or negative if the length is unknown (streams, mixes, playlists etc)
     */
    public boolean isHidden(long durationMs) {
        if (!isFilterEnabled()) {
            return false;
        }

        if (durationMs <= 0) {
            return isHideUnknownLengthEnabled();
        }

        return durationMs < TimeUnit.MINUTES.toMillis(getMinMinutes()) ||
                (getMaxMinutes() != NO_LIMIT && durationMs > TimeUnit.MINUTES.toMillis(getMaxMinutes()));
    }

    private static int getHigherLimit(int minutes) {
        for (int limit : LIMITS_MINUTES) {
            if (limit > minutes) {
                return limit;
            }
        }

        return NO_LIMIT;
    }

    private static int getLowerLimit(int minutes) {
        int result = NO_LIMIT;

        for (int limit : LIMITS_MINUTES) {
            if (limit < minutes) {
                result = limit;
            }
        }

        return result;
    }
}
