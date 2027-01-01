package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.content.Context;
import android.os.Build.VERSION;

import com.liskovsoft.smartyoutubetv2.common.prefs.common.DataSaverBase;

public class NetworkData extends DataSaverBase {
    private static NetworkData sInstance;

    /** Consent visible to network threads without reading the mutable settings list. Defaults to false. */
    private volatile boolean vpnProxyFallbackEnabled;

    /**
     * Load consent once before publishing the network settings to shared clients.
     *
     * @param context application or activity context
     */
    private NetworkData(Context context) {
        super(context, true);
        vpnProxyFallbackEnabled = getBoolean(1, false);
    }

    public static NetworkData instance(Context context) {
        if (sInstance == null) {
            sInstance = new NetworkData(context);
        }

        return sInstance;
    }

    /**
     * @return whether HTTPS may fall back to system routing if the local VPN proxy fails; defaults to false
     */
    public boolean isVpnProxyFallbackEnabled() {
        return vpnProxyFallbackEnabled;
    }

    /**
     * Publish consent before persisting so existing clients see revocation immediately.
     *
     * @param enabled whether to allow fallback without an explicit HTTP proxy
     */
    public void setVpnProxyFallbackEnabled(boolean enabled) {
        vpnProxyFallbackEnabled = enabled;
        setBoolean(1, enabled);
    }

    public boolean isConscryptEnabled() {
        // Android 4.x: no TLS 1.2 by default, no GCM/SHA-2 suites -> GitHub rejects the handshake
        // (breaks "Check for updates"). Other hosts work fine. Not needed on Android 5.0+.
        return getBoolean(0, VERSION.SDK_INT < 21);
    }

    public void setConscryptEnabled(boolean enable) {
        setBoolean(0, enable);
    }
}
