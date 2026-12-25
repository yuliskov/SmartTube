package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.bumptech.glide.Glide;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.YTSignInPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.AccountSelectionPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

import java.util.Collections;
import java.util.List;

/**
 * Modern layout: account picker that opens inline, right of the nav's account row.<br/>
 * One row of avatars (+ add account last); the focused item turns into a pill and fades in the account name.
 */
final class AccountMenu {
    private final Fragment mFragment;
    private LinearLayout mMenu;
    private View mAnchor;

    AccountMenu(Fragment fragment) {
        mFragment = fragment;
    }

    boolean isShown() {
        return mMenu != null && mMenu.getVisibility() == View.VISIBLE;
    }

    /**
     * @param anchor the account row of the nav
     * @param panel the nav panel (the menu opens right of it)
     */
    void open(View anchor, View panel) {
        View rootView = mFragment.getView();

        if (!(rootView instanceof FrameLayout) || anchor == null || panel == null) {
            return;
        }

        mAnchor = anchor;

        // Accounts are kept by the sign-in service: the callback runs right away
        MediaServiceManager.instance().loadAccounts(accounts -> show((FrameLayout) rootView, accounts, anchor, panel));
    }

    private void show(FrameLayout root, List<Account> accounts, View anchor, View panel) {
        Context context = root.getContext();
        Resources res = context.getResources();

        if (mMenu == null) {
            mMenu = createMenu(context);
            root.addView(mMenu, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        }

        mMenu.removeAllViews();

        // The current account is already shown by the nav row: only the ones to switch to
        for (Account account : accounts != null ? accounts : Collections.<Account>emptyList()) {
            if (!account.isSelected()) {
                mMenu.addView(createAccountItem(context, account));
            }
        }

        mMenu.addView(createAddItem(context));

        // Vertically centered on the account row, right of the panel
        int[] rootLocation = new int[2];
        int[] anchorLocation = new int[2];
        int[] panelLocation = new int[2];
        root.getLocationInWindow(rootLocation);
        anchor.getLocationInWindow(anchorLocation);
        panel.getLocationInWindow(panelLocation);

        int menuHeight = res.getDimensionPixelSize(R.dimen.modern_account_item_height) + 2 * mMenu.getPaddingTop();
        int anchorCenter = anchorLocation[1] - rootLocation[1] + anchor.getHeight() / 2;
        int gap = res.getDimensionPixelSize(R.dimen.modern_account_menu_gap);

        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) mMenu.getLayoutParams();
        params.leftMargin = panelLocation[0] - rootLocation[0] + panel.getWidth() + gap;
        params.topMargin = Math.max(gap, Math.min(anchorCenter - menuHeight / 2, root.getHeight() - menuHeight - gap));
        mMenu.setLayoutParams(params);

        mMenu.setVisibility(View.VISIBLE);
        mMenu.bringToFront();
        mMenu.setAlpha(0f);
        mMenu.setTranslationX(-gap);
        mMenu.animate().alpha(1f).translationX(0).setStartDelay(0)
                .setDuration(res.getInteger(R.integer.modern_account_menu_anim_duration))
                .setInterpolator(new DecelerateInterpolator()).start();

        mMenu.getChildAt(0).requestFocus();
    }

    /**
     * @param focusAnchor back to the nav's account row
     */
    void close(boolean focusAnchor) {
        if (!isShown()) {
            return;
        }

        mMenu.animate().cancel();
        mMenu.setVisibility(View.GONE);

        if (focusAnchor && mAnchor != null) {
            mAnchor.requestFocus();
        }
    }

    private LinearLayout createMenu(Context context) {
        Resources res = context.getResources();
        int padding = res.getDimensionPixelSize(R.dimen.modern_account_menu_padding);
        int height = res.getDimensionPixelSize(R.dimen.modern_account_item_height) + 2 * padding;

        LinearLayout menu = new LinearLayout(context);
        menu.setOrientation(LinearLayout.HORIZONTAL);
        menu.setPadding(padding, padding, padding, padding);
        menu.setVisibility(View.GONE);

        // Same look as the other modern menus: opaque dark pill with a faint border
        GradientDrawable background = new GradientDrawable();
        background.setColor(ContextCompat.getColor(context, R.color.modern_channel_rail_bg));
        background.setCornerRadius(height / 2f);
        background.setStroke(res.getDimensionPixelSize(R.dimen.modern_nav_glass_stroke_width),
                ContextCompat.getColor(context, R.color.modern_nav_panel_stroke));
        menu.setBackground(background);

        if (Build.VERSION.SDK_INT >= 21) {
            menu.setElevation(res.getDimension(R.dimen.modern_nav_panel_elevation));
        }

        return menu;
    }

    private View createAccountItem(Context context, Account account) {
        View item = inflateItem(context);
        ImageView avatar = item.findViewById(R.id.account_avatar);
        TextView name = item.findViewById(R.id.account_name);

        name.setText(account.getName() != null ? account.getName() : account.getEmail());

        Glide.with(mFragment)
                .load(account.getAvatarImageUrl())
                .apply(ViewUtil.glideOptions().circleCrop().error(R.drawable.browse_title_account))
                .into(avatar);

        item.setOnClickListener(v -> {
            close(true);
            AccountSelectionPresenter.instance(context).selectAccount(account);
        });

        return item;
    }

    private View createAddItem(Context context) {
        View item = inflateItem(context);
        ImageView icon = item.findViewById(R.id.account_avatar);
        TextView name = item.findViewById(R.id.account_name);
        int inset = context.getResources().getDimensionPixelSize(R.dimen.modern_account_item_padding) - 2;

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ContextCompat.getColor(context, R.color.modern_account_add_bg));
        icon.setBackground(circle);
        icon.setPadding(inset, inset, inset, inset);
        icon.setImageResource(R.drawable.modern_account_ic_add);
        name.setText(R.string.dialog_add_account);

        item.setOnClickListener(v -> {
            close(false);
            YTSignInPresenter.instance(context).start();
        });

        return item;
    }

    private View inflateItem(Context context) {
        View item = LayoutInflater.from(context).inflate(R.layout.modern_account_menu_item, mMenu, false);
        item.setBackground(ModernUi.createNavItemBackground(context));

        if (mMenu.getChildCount() > 0) {
            ((LinearLayout.LayoutParams) item.getLayoutParams()).setMarginStart(
                    context.getResources().getDimensionPixelSize(R.dimen.modern_account_menu_spacing));
        }

        item.setOnFocusChangeListener(this::onItemFocusChanged);
        item.setOnKeyListener(this::onItemKey);

        return item;
    }

    private void onItemFocusChanged(View item, boolean hasFocus) {
        TextView name = item.findViewById(R.id.account_name);
        name.animate().cancel();

        if (hasFocus) {
            // Name of the focused account fades in
            name.setVisibility(View.VISIBLE);
            name.setAlpha(0f);
            name.animate().alpha(1f).setStartDelay(0)
                    .setDuration(item.getResources().getInteger(R.integer.modern_account_menu_anim_duration)).start();
        } else {
            name.setVisibility(View.GONE);
            // Focus was taken away (not by the menu keys): nothing to come back to
            mMenu.post(() -> {
                if (isShown() && !mMenu.hasFocus()) {
                    close(false);
                }
            });
        }
    }

    /**
     * Focus stays inside: Left/Right walk the items, Left on the first one and Back close the menu
     */
    private boolean onItemKey(View item, int keyCode, KeyEvent event) {
        int index = mMenu.indexOfChild(item);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;

        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    close(true);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) {
                    if (index <= 0) {
                        close(true);
                    } else {
                        mMenu.getChildAt(index - 1).requestFocus();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && index < mMenu.getChildCount() - 1) {
                    mMenu.getChildAt(index + 1).requestFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
        }

        return false;
    }
}
