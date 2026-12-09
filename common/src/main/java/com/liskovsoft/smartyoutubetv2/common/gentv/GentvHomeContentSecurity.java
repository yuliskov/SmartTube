package com.liskovsoft.smartyoutubetv2.common.gentv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Protocol caller validation and opaque action protection for GHCP 1.
 *
 * GenTV owns the user-facing display permission. SmartTube does not add a
 * second product-level consent gate.
 */
public final class GentvHomeContentSecurity {
    public static final String HOST_PACKAGE = "com.gentv.tv";

    private static final String PREFS_NAME = "gentv_home_content";
    private static final String KEY_ACTION_SECRET = "action_secret";

    private GentvHomeContentSecurity() {
    }

    /**
     * Verifies the Android-assigned sending UID. Caller-provided package names
     * and protocol bundle fields are never used as identity.
     */
    public static boolean isAuthorizedHost(Context context, int sendingUid) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return false;
        }

        try {
            String[] packages = context.getPackageManager().getPackagesForUid(sendingUid);
            return packages != null && Arrays.asList(packages).contains(HOST_PACKAGE);
        } catch (SecurityException error) {
            return false;
        }
    }

    public static synchronized String getActionSecret(Context context) {
        SharedPreferences preferences = preferences(context);
        String secret = preferences.getString(KEY_ACTION_SECRET, null);
        if (secret == null) {
            secret = newActionSecret();
            preferences.edit().putString(KEY_ACTION_SECRET, secret).apply();
        }
        return secret;
    }

    /** Invalidates all previously issued private actions after a profile change. */
    public static synchronized void rotateActionSecret(Context context) {
        preferences(context).edit().putString(KEY_ACTION_SECRET, newActionSecret()).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String newActionSecret() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        StringBuilder result = new StringBuilder(secret.length * 2);
        for (byte value : secret) {
            result.append(String.format(java.util.Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }
}
