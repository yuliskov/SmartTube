package com.liskovsoft.smartyoutubetv2.common.utils;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build.VERSION;

import androidx.annotation.Nullable;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Bundled app font (Vazirmatn, SIL OFL 1.1): Latin and Arabic glyphs in one file.<br/>
 * Fixes Arabic text drawn as empty boxes on boxes whose firmware ships no Arabic system font
 * (e.g. some Chinese Android 6 firmwares). Opt-in, see {@link MainUIData#UI_TWEAK_BUNDLED_FONT}.<br/>
 * The font replaces the process-wide default and sans-serif typefaces, so every TextView
 * (leanback included) and the subtitle renderer pick it up without touching each layout.
 * Scripts the font lacks still fall back to the system fonts
 * ({@link Typeface#createFromAsset} keeps the system fallback chain).
 */
public final class AppFont {
    private static final String TAG = AppFont.class.getSimpleName();
    private static final String REGULAR = "fonts/Vazirmatn-Regular.ttf";
    private static final String BOLD = "fonts/Vazirmatn-Bold.ttf";
    private static Typeface sRegular;
    private static Typeface sBold;
    private static boolean sApplied;

    private AppFont() {
    }

    public static boolean isEnabled(Context context) {
        return MainUIData.instance(context).isUiTweakEnabled(MainUIData.UI_TWEAK_BUNDLED_FONT);
    }

    /**
     * Call once, early (Application.onCreate), before any view is inflated.
     */
    public static void applyIfEnabled(Context context) {
        if (isEnabled(context)) {
            apply(context);
        }
    }

    /**
     * Bundled bold typeface when the bundled font is on, else null.
     */
    @Nullable
    public static Typeface getBold(Context context) {
        return isEnabled(context) && load(context) ? sBold : null;
    }

    /**
     * Bundled regular typeface when the bundled font is on, else null.
     */
    @Nullable
    public static Typeface getRegular(Context context) {
        return isEnabled(context) && load(context) ? sRegular : null;
    }

    public static synchronized void apply(Context context) {
        if (sApplied || !load(context)) {
            return;
        }

        sApplied = true;

        Typeface italic = Typeface.create(sRegular, Typeface.ITALIC);
        Typeface boldItalic = Typeface.create(sBold, Typeface.BOLD_ITALIC);

        // Typeface.defaultFromStyle() and TextViews with no family
        setStaticField("sDefaults", new Typeface[] {sRegular, sBold, italic, boldItalic});
        setStaticField("DEFAULT", sRegular);
        setStaticField("DEFAULT_BOLD", sBold);
        setStaticField("SANS_SERIF", sRegular);

        // Paints with a null typeface (native default)
        try {
            Method setDefault = Typeface.class.getDeclaredMethod("setDefault", Typeface.class);
            setDefault.setAccessible(true);
            setDefault.invoke(null, sRegular);
        } catch (Throwable e) {
            Log.e(TAG, "Can't set the default typeface: %s", e.getMessage());
        }

        // android:fontFamily="sans-serif-*" (leanback styles use it)
        if (VERSION.SDK_INT >= 21) {
            replaceSystemFontMap();
        }
    }

    @SuppressWarnings("unchecked")
    private static void replaceSystemFontMap() {
        try {
            Field field = Typeface.class.getDeclaredField("sSystemFontMap");
            field.setAccessible(true);
            Map<String, Typeface> fontMap = (Map<String, Typeface>) field.get(null);

            if (fontMap == null) {
                return;
            }

            Map<String, Typeface> newMap = new HashMap<>(fontMap);

            for (String family : fontMap.keySet()) {
                if (isReplaceable(family)) {
                    newMap.put(family, isBoldFamily(family) ? sBold : sRegular);
                }
            }

            field.set(null, newMap);
        } catch (Throwable e) {
            Log.e(TAG, "Can't replace the system font map: %s", e.getMessage());
        }
    }

    private static boolean isReplaceable(String family) {
        if (family == null) {
            return false;
        }

        String name = family.toLowerCase();

        // Keep the monospace, serif and decorative families as they are
        return !(name.contains("mono") || name.contains("courier")
                || (name.contains("serif") && !name.contains("sans"))
                || name.contains("georgia") || name.contains("times") || name.contains("palatino")
                || name.contains("cursive") || name.contains("casual") || name.contains("smallcaps")
                || name.contains("emoji"));
    }

    private static boolean isBoldFamily(String family) {
        String name = family.toLowerCase();
        return name.contains("medium") || name.contains("bold") || name.contains("black");
    }

    private static synchronized boolean load(Context context) {
        if (sRegular != null && sBold != null) {
            return true;
        }

        try {
            sRegular = Typeface.createFromAsset(context.getAssets(), REGULAR);
            sBold = Typeface.createFromAsset(context.getAssets(), BOLD);
        } catch (Throwable e) {
            Log.e(TAG, "Can't load the bundled font: %s", e.getMessage());
            sRegular = null;
            sBold = null;
        }

        return sRegular != null && sBold != null;
    }

    private static void setStaticField(String name, Object value) {
        try {
            Field field = Typeface.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(null, value);
        } catch (Throwable e) {
            Log.e(TAG, "Can't set Typeface.%s: %s", name, e.getMessage());
        }
    }
}
