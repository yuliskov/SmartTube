package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.content.Context;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;

import java.util.ArrayList;
import java.util.List;

/**
 * User interface settings: classic or modern layout, and the navigation style of the modern one
 */
final class LayoutStyleSettings {
    private final Context mContext;
    private final MainUIData mMainUIData;
    private final Runnable mOnRestartNeeded;

    private LayoutStyleSettings(Context context, MainUIData mainUIData, Runnable onRestartNeeded) {
        mContext = context;
        mMainUIData = mainUIData;
        mOnRestartNeeded = onRestartNeeded;
    }

    /**
     * @param onRestartNeeded called when the style is changed (applied after the app restart)
     */
    static void append(Context context, AppDialogPresenter settingsPresenter, MainUIData mainUIData, Runnable onRestartNeeded) {
        new LayoutStyleSettings(context, mainUIData, onRestartNeeded).appendLayoutStyle(settingsPresenter);
    }

    private void appendLayoutStyle(AppDialogPresenter settingsPresenter) {
        List<OptionItem> options = new ArrayList<>();

        boolean isModern = mMainUIData.getLayoutStyle() != MainUIData.LAYOUT_STYLE_CLASSIC;

        for (boolean modern : new boolean[] {false, true}) {
            options.add(UiOptionItem.from(mContext.getString(modern ? R.string.layout_style_modern : R.string.layout_style_classic),
                    optionItem -> {
                        if (isModern != modern) {
                            setLayoutStyle(modern ? MainUIData.LAYOUT_STYLE_MODERN : MainUIData.LAYOUT_STYLE_CLASSIC);
                        }
                    }, isModern == modern));
        }

        settingsPresenter.appendRadioCategory(mContext.getString(R.string.layout_style), options);

        if (isModern) {
            appendModernNavigation(settingsPresenter);
        }
    }

    /**
     * Modern layout: the navigation panel floats over the content or moves it aside
     */
    private void appendModernNavigation(AppDialogPresenter settingsPresenter) {
        List<OptionItem> options = new ArrayList<>();

        for (int[] pair : new int[][] {
                {R.string.modern_navigation_floating, MainUIData.LAYOUT_STYLE_MODERN},
                {R.string.modern_navigation_static, MainUIData.LAYOUT_STYLE_MODERN_STATIC_NAV}}) {
            options.add(UiOptionItem.from(mContext.getString(pair[0]),
                    optionItem -> setLayoutStyle(pair[1]), mMainUIData.getLayoutStyle() == pair[1]));
        }

        settingsPresenter.appendRadioCategory(mContext.getString(R.string.modern_navigation), options);
    }

    private void setLayoutStyle(int layoutStyle) {
        if (mMainUIData.getLayoutStyle() != layoutStyle) {
            mMainUIData.setLayoutStyle(layoutStyle);
            mOnRestartNeeded.run();
        }
    }
}
