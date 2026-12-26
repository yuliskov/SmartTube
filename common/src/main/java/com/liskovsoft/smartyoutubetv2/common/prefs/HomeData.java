package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.prefs.common.DataSaverBase;

public class HomeData extends DataSaverBase {
    private static HomeData sInstance;

    private HomeData(Context context) {
        super(context, true);
    }

    public static HomeData instance(Context context) {
        if (sInstance == null) {
            sInstance = new HomeData(context);
        }

        return sInstance;
    }

    /**
     * Show every video only once on Home
     */
    public boolean isHideDuplicatesEnabled() {
        return getBoolean(0);
    }

    public void setHideDuplicatesEnabled(boolean enable) {
        setBoolean(0, enable);
    }
}
