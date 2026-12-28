package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.fragment.app.Fragment;
import androidx.leanback.app.BrowseSupportFragment;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.PageRow;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.SearchPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.AccountSettingsPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager.AccountChangeListener;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * Modern layout: Search (first) and Account (last) are buttons inside the side navigation.<br/>
 * They are rows of the sections adapter, but not sections of the presenter: indexes of the presenter don't count them.
 * With the classic layout there are no action rows (all counts are zero).
 */
final class NavActionRows implements AccountChangeListener {
    private static final int ACTION_ID_SEARCH = -1000;
    private static final int ACTION_ID_ACCOUNT = -1001;
    private static final long ACCOUNT_UPDATE_DELAY_MS = 1_000;
    private final Fragment mFragment;
    private final ArrayObjectAdapter mAdapter;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mUpdateAccountRow = this::updateAccountRow;
    private PageRow mSearchRow;
    private PageRow mAccountRow;
    private AccountMenu mAccountMenu;

    NavActionRows(Fragment fragment, ArrayObjectAdapter adapter) {
        mFragment = fragment;
        mAdapter = adapter;

        if (ModernUi.isEnabled()) {
            MediaServiceManager.instance().addAccountListener(this);
        }
    }

    boolean isActionRow(Object row) {
        return row != null && (row == mSearchRow || row == mAccountRow);
    }

    /**
     * Action rows before the sections
     */
    int getLeadingCount() {
        return mSearchRow != null ? 1 : 0;
    }

    /**
     * Number of the presenter's sections (without action rows)
     */
    int getSectionCount() {
        return mAdapter.size() - getLeadingCount() - (mAccountRow != null ? 1 : 0);
    }

    /**
     * Called before a section is added
     */
    void addIfNeeded() {
        if (!ModernUi.isEnabled() || mSearchRow != null || getContext() == null) {
            return;
        }

        mSearchRow = new PageRow(new SectionHeaderItem(new BrowseSection(
                ACTION_ID_SEARCH, getContext().getString(R.string.settings_search), BrowseSection.TYPE_GRID, R.drawable.lb_ic_in_app_search)));
        mAdapter.add(0, mSearchRow);

        mAccountRow = createAccountRow();
        mAdapter.add(mAccountRow);

        // Engine may need some time to fetch an updated avatar url
        mHandler.postDelayed(mUpdateAccountRow, ACCOUNT_UPDATE_DELAY_MS);
    }

    /**
     * All rows were removed. Action rows are re-added with the next section.
     */
    void reset() {
        mSearchRow = null;
        mAccountRow = null;
    }

    /**
     * @return true if the row is an action row (handled)
     */
    boolean onClicked(Object row, View view) {
        if (!isActionRow(row)) {
            return false;
        }

        Context context = getContext();

        if (context == null) {
            return true;
        }

        if (row == mSearchRow) {
            SearchPresenter.instance(context).startSearch(null);
        } else if (MediaServiceManager.instance().getSelectedAccount() != null) {
            // Inline menu right of the account row (avatars + add account)
            if (mAccountMenu == null) {
                mAccountMenu = new AccountMenu(mFragment);
            }
            mAccountMenu.open(view, mFragment instanceof BrowseSupportFragment ?
                    ((BrowseSupportFragment) mFragment).getHeadersSupportFragment().getView() : null);
        } else {
            AccountSettingsPresenter.instance(context).show(); // sign in
        }

        return true;
    }

    /**
     * @return true if the row is an action row (handled)
     */
    boolean onLongPressed(Object row) {
        if (!isActionRow(row)) {
            return false;
        }

        if (row == mAccountRow && getContext() != null) {
            AccountSettingsPresenter.instance(getContext()).show();
        }

        return true;
    }

    /**
     * The nav panel is closing
     */
    void closeMenu() {
        if (mAccountMenu != null) {
            mAccountMenu.close(false);
        }
    }

    void release() {
        closeMenu();
        MediaServiceManager.instance().removeAccountListener(this);
        mHandler.removeCallbacks(mUpdateAccountRow);
    }

    @Override
    public void onAccountChanged(Account account) {
        mHandler.post(mUpdateAccountRow);
    }

    private PageRow createAccountRow() {
        Account account = MediaServiceManager.instance().getSelectedAccount();
        String name = account != null ? (account.getName() != null ? account.getName() : account.getEmail()) : null;

        return new PageRow(new SectionHeaderItem(new BrowseSection(
                ACTION_ID_ACCOUNT, name != null ? name : getContext().getString(R.string.dialog_add_account), BrowseSection.TYPE_GRID,
                R.drawable.browse_title_account, account != null ? account.getAvatarImageUrl() : null, false, null)));
    }

    private void updateAccountRow() {
        if (mAccountRow == null || getContext() == null) {
            return;
        }

        int index = mAdapter.indexOf(mAccountRow);

        if (index != -1) {
            mAccountRow = createAccountRow();
            mAdapter.replace(index, mAccountRow);
        }
    }

    private Context getContext() {
        return mFragment.getContext();
    }
}
