package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.TextUtils;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.sharedutils.misc.WeakHashSet;
import com.liskovsoft.sharedutils.prefs.SharedPreferencesBase;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.service.SidebarService;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager.AccountChangeListener;

public class AppPrefs extends SharedPreferencesBase implements AccountChangeListener {
    private static final String TAG = AppPrefs.class.getSimpleName();
    private static final String PREFS_DIR = "app_prefs";
    @SuppressLint("StaticFieldLeak")
    private static AppPrefs sInstance;
    private static final String ANONYMOUS_PROFILE_NAME = "anonymous";
    private static final String MULTI_PROFILES = "multi_profiles";
    private static final String STATE_UPDATER_DATA = "state_updater_data";
    private static final String CHANNEL_GROUP_DATA = "channel_group_data";
    private static final String SIDEBAR_DATA = "sidebar_data";
    private static final String VIEW_MANAGER_DATA = "view_manager_data";
    private static final String WEB_PROXY_URI = "web_proxy_uri";
    private static final String WEB_PROXY_ENABLED = "web_proxy_enabled";
    private static final String LAST_PROFILE_NAME = "last_profile_name";
    /**
     * Data keys that are stored per profile. Used by the settings migrations.
     */
    private static final String[] PROFILE_DATA_KEYS = {
            "general_data",
            "video_player_data",
            "video_player_tweaks_data",
            "main_ui_data2",
            "blocked_channel_data",
            "state_updater_data",
            "channel_group_data",
            "sidebar_data",
            "content_block_data",
            "search_data",
            "DeArrowData"
    };
    /**
     * Keys that were global in old builds (now per profile).
     */
    private static final String[] MOVED_GLOBAL_KEYS = {
            "content_block_data",
            "search_data",
            "DeArrowData"
    };
    private static final String MOVED_GLOBAL_KEYS_MIGRATED = "moved_global_keys_migrated";
    private String mBootResolution;
    private final WeakHashSet<ProfileChangeListener> mListeners = new WeakHashSet<>();

    public interface ProfileChangeListener {
        void onProfileChanged();
        /**
         * Called before the active profile changes, so pending data can be saved under the old profile key.
         */
        default void onProfileChanging() {}
    }

    private AppPrefs(Context context) {
        //super(context, R.xml.app_prefs); // IndexOutOfBoundsException on Google Streamer
        super(context);

        initProfiles();
    }

    private void initProfiles() {
        MediaServiceManager.instance().addAccountListener(this);
        migrateMovedGlobalKeys();
    }

    @Override
    public void onAccountChanged(Account account) {
        selectProfile(account);
        onProfileChanged();
    }

    public static AppPrefs instance(Context context) {
        if (sInstance == null) {
            sInstance = new AppPrefs(context);
        }

        return sInstance;
    }

    public boolean isMultiProfilesEnabled() {
        return getBoolean(MULTI_PROFILES, false);
    }

    public void enableMultiProfiles(boolean enabled) {
        if (isMultiProfilesEnabled() == enabled) {
            return;
        }

        if (enabled) {
            // Current global settings become the settings of the selected profile
            migrateGlobalToProfile();
        }

        putBoolean(MULTI_PROFILES, enabled);
        onProfileChanged();
        //selectAccount(enabled ? MediaServiceManager.instance().getSelectedAccount() : null);
    }

    public String getBootResolution() {
        return mBootResolution;
    }

    public void setBootResolution(String resolution) {
        mBootResolution = resolution;
    }

    public String getStateUpdaterData() {
        // Always use multiple profiles for the history
        return getData(getProfileKey(STATE_UPDATER_DATA, true));
    }

    public void setStateUpdaterData(String data) {
        // Always use multiple profiles for the history
        setData(getProfileKey(STATE_UPDATER_DATA, true), data);
    }

    public String getChannelGroupData() {
        // Always use multiple profiles
        return getData(getProfileKey(CHANNEL_GROUP_DATA,  true));
    }

    public void setChannelGroupData(String data) {
        // Always use multiple profiles
        setData(getProfileKey(CHANNEL_GROUP_DATA,  true), data);
    }

    public String getSidebarData() {
        // Always use multiple profiles
        return getData(getProfileKey(SIDEBAR_DATA,  true));
    }

    public void setSidebarData(String data) {
        // Always use multiple profiles
        setData(getProfileKey(SIDEBAR_DATA,  true), data);
    }

    public String getProfileData(String key) {
        //String data = getData(getProfileKey(key, isMultiProfilesEnabled()));

        // Fallback to non-profile settings
        //return data != null ? data : getData(key);

        return getData(getProfileKey(key, isMultiProfilesEnabled()));
    }

    public void setProfileData(String key, String data) {
        setData(getProfileKey(key, isMultiProfilesEnabled()), data);
    }

    //public String getData(String key) {
    //    // Don't sync hash here. Hashes won't match.
    //    return getString(key, null);
    //}
    //
    //public void setData(String key, String data) {
    //    if (checkData(key, data)) {
    //        putString(key, data);
    //    }
    //}

    public String getWebProxyUri() {
        return getString(WEB_PROXY_URI, "");
    }

    public void setWebProxyUri(String uri) {
        putString(WEB_PROXY_URI, uri);
    }

    public boolean isWebProxyEnabled() {
        return getBoolean(WEB_PROXY_ENABLED, false);
    }

    public void setWebProxyEnabled(boolean enabled) {
        putBoolean(WEB_PROXY_ENABLED, enabled);
    }

    private String getProfileName() {
        return getString(LAST_PROFILE_NAME, null);
    }

    private void setProfileName(String profileName) {
        putString(LAST_PROFILE_NAME, profileName);
    }

    private void selectProfile(Account account) {
        String profileName = getProfileName(account);
        String oldProfileName = getProfileName();

        if (TextUtils.equals(profileName, oldProfileName)) {
            return;
        }

        // Save pending changes with the old profile key
        onProfileChanging();

        // Old builds used the display name as a profile key
        migrateLegacyProfile(getLegacyProfileName(account), profileName);

        setProfileName(profileName);
    }

    /**
     * Stable profile name, also used as a file name prefix.<br/>
     * The display name alone isn't unique: two accounts can share a name and
     * one Google account can expose several channels with the same email.
     */
    private static String getProfileName(Account account) {
        if (account == null) {
            return ANONYMOUS_PROFILE_NAME;
        }

        String email = account.getEmail();
        String name = account.getName();

        if (TextUtils.isEmpty(email)) {
            return TextUtils.isEmpty(name) ? ANONYMOUS_PROFILE_NAME : sanitizeProfileName(name);
        }

        return TextUtils.isEmpty(name) ? sanitizeProfileName(email) : sanitizeProfileName(email + "_" + name);
    }

    private static String sanitizeProfileName(String name) {
        return name.replaceAll("[^A-Za-z0-9@._-]", "_");
    }

    /**
     * Profile name used by old builds (display name with spaces replaced).
     */
    private static String getLegacyProfileName(Account account) {
        if (account == null || account.getName() == null) {
            return ANONYMOUS_PROFILE_NAME;
        }

        return account.getName().replace(" ", "_");
    }

    /**
     * Copy the data of the old (display name based) profile to the new (account based) profile.
     */
    private void migrateLegacyProfile(String oldProfileName, String newProfileName) {
        if (TextUtils.isEmpty(oldProfileName) || TextUtils.isEmpty(newProfileName) || TextUtils.equals(oldProfileName, newProfileName)) {
            return;
        }

        for (String key : PROFILE_DATA_KEYS) {
            String newKey = newProfileName + "_" + key;

            if (getData(newKey) == null) {
                String data = getData(oldProfileName + "_" + key);
                if (data != null) {
                    setData(newKey, data);
                }
            }
        }
    }

    /**
     * Copy the global settings to the selected profile (used when separate settings are enabled).
     */
    private void migrateGlobalToProfile() {
        String profileName = getProfileName();

        if (TextUtils.isEmpty(profileName)) {
            return;
        }

        for (String key : PROFILE_DATA_KEYS) {
            String profileKey = profileName + "_" + key;

            if (getData(profileKey) == null) {
                String globalData = getData(key);
                if (globalData != null) {
                    setData(profileKey, globalData);
                }
            }
        }
    }

    /**
     * Settings that were global in old builds now belong to the selected profile.
     * Done once: the old global files stay untouched.
     */
    private void migrateMovedGlobalKeys() {
        if (getBoolean(MOVED_GLOBAL_KEYS_MIGRATED, false)) {
            return;
        }

        String profileName = getProfileName();

        if (TextUtils.isEmpty(profileName) || !isMultiProfilesEnabled()) {
            return;
        }

        for (String key : MOVED_GLOBAL_KEYS) {
            String profileKey = profileName + "_" + key;

            if (getData(profileKey) == null) {
                String globalData = getData(key);
                if (globalData != null) {
                    setData(profileKey, globalData);
                }
            }
        }

        putBoolean(MOVED_GLOBAL_KEYS_MIGRATED, true);
    }

    private void onProfileChanging() {
        mListeners.forEach(ProfileChangeListener::onProfileChanging);
    }

    private void onProfileChanged() {
        mListeners.forEach(ProfileChangeListener::onProfileChanged);
    }

    public void addListener(ProfileChangeListener listener) {
        if (!mListeners.contains(listener)) {
            if (listener instanceof GeneralData) {
                mListeners.add(0, listener); // data classes should be called before regular listeners
            } else if (listener instanceof SidebarService) {
                mListeners.add(mListeners.isEmpty() ? 0 : 1, listener); // data classes should be called before regular listeners
            } else {
                mListeners.add(listener);
            }
        }
    }

    public void removeListener(ProfileChangeListener listener) {
        mListeners.remove(listener);
    }

    //private String getProfileKey(String key) {
    //    String profileName = getProfileName();
    //    if (!TextUtils.isEmpty(profileName)) {
    //        key = profileName + "_" + key;
    //    }
    //
    //    return key;
    //}

    private String getProfileKey(String key, boolean isMultiProfilesEnabled) {
        String profileName = getProfileName();
        if (!TextUtils.isEmpty(profileName) && isMultiProfilesEnabled) {
            key = profileName + "_" + key;
        }

        return key;
    }
    
    @Override
    protected String getPrefsDir() {
        return PREFS_DIR;
    }
}
