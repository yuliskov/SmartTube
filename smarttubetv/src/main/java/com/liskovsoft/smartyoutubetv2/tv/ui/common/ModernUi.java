package com.liskovsoft.smartyoutubetv2.tv.ui.common;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * Switch for the modern layout (floating side navigation, hero header, overlay cards, minimal player).<br/>
 * Backed by the user setting (Settings - User interface - Layout style).<br/>
 * The value is read once per app session (see {@link #refresh(Context)}) so the screens never mix both layouts
 * after the setting is changed. The new value is applied after the app restart.
 */
public final class ModernUi {
    private static boolean sEnabled;
    private static boolean sStaticNavigation;

    private ModernUi() {
    }

    /**
     * Re-reads the setting. Called on app start and when the home screen is created.
     */
    public static void refresh(Context context) {
        if (context != null) {
            int layoutStyle = MainUIData.instance(context.getApplicationContext()).getLayoutStyle();
            sEnabled = layoutStyle != MainUIData.LAYOUT_STYLE_CLASSIC;
            sStaticNavigation = layoutStyle == MainUIData.LAYOUT_STYLE_MODERN_STATIC_NAV;
        }
    }

    public static boolean isEnabled() {
        return sEnabled;
    }

    /**
     * Modern layout: the navigation panel moves the content to the right instead of floating over it
     */
    public static boolean isStaticNavigation() {
        return sEnabled && sStaticNavigation;
    }

    /**
     * Accent of the active color scheme (Settings - User interface - Color scheme).
     */
    public static int getAccentColor(Context context) {
        TypedValue value = new TypedValue();

        if (context.getTheme().resolveAttribute(R.attr.modernAccentColor, value, true) ||
                context.getTheme().resolveAttribute(android.R.attr.colorAccent, value, true)) {
            if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return value.data;
            }

            if (value.resourceId != 0) {
                return context.getResources().getColor(value.resourceId);
            }
        }

        return Color.WHITE;
    }

    /**
     * Side navigation item: pill highlight of the focused item in the accent of the active color scheme
     */
    public static StateListDrawable createNavItemBackground(Context context) {
        float radius = context.getResources().getDimension(R.dimen.modern_nav_item_corner_radius);

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {getAccentColor(context), getAccentDarkColor(context)});
        focused.setCornerRadius(radius);

        StateListDrawable background = new StateListDrawable();
        background.setEnterFadeDuration(120);
        background.setExitFadeDuration(120);
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        background.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));

        return background;
    }

    /**
     * Side navigation item: alpha of the items that aren't selected
     */
    public static float getNavItemUnselectedAlpha(Resources res) {
        TypedValue value = new TypedValue();
        res.getValue(R.dimen.modern_nav_item_unselected_alpha, value, true);
        return value.getFloat();
    }

    /**
     * Same hue as the accent, a bit darker. End color of the accent gradients.
     */
    public static int getAccentDarkColor(Context context) {
        int color = getAccentColor(context);
        float factor = 0.8f;

        return Color.argb(Color.alpha(color),
                (int) (Color.red(color) * factor), (int) (Color.green(color) * factor), (int) (Color.blue(color) * factor));
    }
}
