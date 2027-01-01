package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager.AccountChangeListener;

import java.util.HashMap;
import java.util.Map;

public class AccountsData implements AccountChangeListener {
    private static final String ACCOUNTS_DATA = "accounts_data";
    @SuppressLint("StaticFieldLeak")
    private static AccountsData sInstance;
    private final Context mContext;
    private final AppPrefs mAppPrefs;
    private boolean mIsSelectAccountOnBootEnabled;
    private boolean mIsPasswordAccepted;
    private final Map<String, PasswordItem> mPasswords = new HashMap<>();

    private static class PasswordItem {
        public String accountKey;
        public String password;

        public PasswordItem(String accountKey, String password) {
            this.accountKey = accountKey;
            this.password = password;
        }

        public static PasswordItem fromString(String specs) {
            String[] split = Helpers.splitObj(specs);

            if (split == null || split.length != 2) {
                return new PasswordItem(null, null);
            }

            return new PasswordItem(Helpers.parseStr(split[0]), Helpers.parseStr(split[1]));
        }

        @NonNull
        @Override
        public String toString() {
            return Helpers.mergeObj(accountKey, password);
        }
    }

    private AccountsData(Context context) {
        mContext = context;
        mAppPrefs = AppPrefs.instance(mContext);
        MediaServiceManager.instance().addAccountListener(this);
        restoreState();
    }

    public static AccountsData instance(Context context) {
        if (sInstance == null) {
            sInstance = new AccountsData(context.getApplicationContext());
        }

        return sInstance;
    }

    public void selectAccountOnBoot(boolean select) {
        mIsSelectAccountOnBootEnabled = select;
        persistState();
    }

    public boolean isSelectAccountOnBootEnabled() {
        return mIsSelectAccountOnBootEnabled;
    }

    public void setAccountPassword(String password) {
        Account account = getSelectedAccount();
        String key = getAccountKey(account);

        if (key == null) {
            return;
        }

        if (password == null) {
            mPasswords.remove(key);
        } else {
            mPasswords.put(key, new PasswordItem(key, password));
        }

        // Legacy entry was stored under the display name only
        String legacyKey = account.getName();
        if (legacyKey != null && !legacyKey.equals(key)) {
            mPasswords.remove(legacyKey);
        }

        persistState();
    }

    public String getAccountPassword() {
        Account account = getSelectedAccount();
        String key = getAccountKey(account);

        if (key == null) {
            return null;
        }

        PasswordItem passwordItem = mPasswords.get(key);

        if (passwordItem == null && account.getName() != null && !account.getName().equals(key)) {
            // Legacy entry stored under the display name only
            passwordItem = mPasswords.get(account.getName());
        }

        return passwordItem != null ? passwordItem.password : null;
    }

    public boolean isPasswordAccepted() {
        return mIsPasswordAccepted || getAccountPassword() == null;
    }

    public void setPasswordAccepted(boolean accepted) {
        mIsPasswordAccepted = accepted;
    }

    private void restoreState() {
        String data = mAppPrefs.getData(ACCOUNTS_DATA);

        String[] split = Helpers.splitData(data);

        mIsSelectAccountOnBootEnabled = Helpers.parseBoolean(split, 0, false);
        // mIsAccountProtectedWithPassword
        // mAccountPassword
        String[] passwords = Helpers.parseArray(split, 3);

        if (passwords != null) {
            for (String passwordSpec : passwords) {
                PasswordItem item = PasswordItem.fromString(passwordSpec);
                if (item.accountKey != null) {
                    mPasswords.put(item.accountKey, item);
                }
            }
        }
    }

    private void persistState() {
        mAppPrefs.setData(ACCOUNTS_DATA, Helpers.mergeData(
                mIsSelectAccountOnBootEnabled, null, null, Helpers.mergeArray(mPasswords.values().toArray())
        ));
    }

    private Account getSelectedAccount() {
        return MediaServiceManager.instance().getSelectedAccount();
    }

    /**
     * Stable key per account.<br/>
     * The display name alone isn't unique: one Google account may expose several channels with the same email.
     */
    private static String getAccountKey(Account account) {
        if (account == null) {
            return null;
        }

        String email = account.getEmail();
        String name = account.getName();

        if (TextUtils.isEmpty(email)) {
            return TextUtils.isEmpty(name) ? null : name;
        }

        return TextUtils.isEmpty(name) ? email : email + "|" + name;
    }

    @Override
    public void onAccountChanged(Account account) {
        mIsPasswordAccepted = false;
    }
}
