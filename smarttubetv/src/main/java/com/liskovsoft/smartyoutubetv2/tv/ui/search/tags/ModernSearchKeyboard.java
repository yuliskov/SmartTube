package com.liskovsoft.smartyoutubetv2.tv.ui.search.tags;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * On-screen keyboard of the modern search page (like the YouTube TV app).<br/>
 * Seven characters per row, a side column (delete, switch to the other pages) and a row of wide keys
 * (space, clear, search, voice, search filters). Pages: letters, digits and symbols, accented letters.<br/>
 * Keys of a hardware keyboard (or the remote's digits) are typed too.
 */
public class ModernSearchKeyboard extends LinearLayout {
    public interface Listener {
        void onText(String text);
        void onDelete();
        void onClear();
        void onSearch();
        void onVoice();
        void onSettings();
    }

    private static final int COLUMNS = 7;
    private static final int PAGE_LETTERS = 0;
    private static final int PAGE_SYMBOLS = 1;
    private static final int PAGE_ACCENTS = 2;
    private static final String[][] PAGES = {
            {"abcdefg", "hijklmn", "opqrstu", "vwxyz-'"},
            {"1234567", "890.,?!", "@#&_/:;", "()+*=\"%"},
            {"áàâäãçč", "ćđéèêëí", "îïñóòôö", "šúùûüžß"}
    };
    private static final String[] PAGE_LABELS = {"ABC", "&123", "ÀÇ"};
    private final TextView[][] mCharKeys = new TextView[PAGES[0].length][COLUMNS];
    // Side column: the two other pages
    private final TextView[] mPageKeys = new TextView[2];
    private final int[] mPageKeyTargets = new int[2];
    private View mSearchKey;
    private View mVoiceKey;
    private int mPage = PAGE_LETTERS;
    private Listener mListener;

    public ModernSearchKeyboard(Context context) {
        super(context);
        init();
    }

    public ModernSearchKeyboard(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public void setListener(Listener listener) {
        mListener = listener;
    }

    public void setVoiceEnabled(boolean enabled) {
        mVoiceKey.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    public void focusFirstKey() {
        mCharKeys[0][0].requestFocus();
    }

    public View getSearchKey() {
        return mSearchKey;
    }

    private void init() {
        setOrientation(VERTICAL);
        Resources res = getResources();
        int keyWidth = res.getDimensionPixelSize(R.dimen.modern_search_key_width);
        int gap = res.getDimensionPixelSize(R.dimen.modern_search_key_gap);

        for (int row = 0; row < mCharKeys.length; row++) {
            LinearLayout rowView = addRow(row > 0);

            for (int column = 0; column < COLUMNS; column++) {
                TextView key = createTextKey(false);
                final int r = row;
                final int c = column;
                key.setOnClickListener(v -> onText(String.valueOf(PAGES[mPage][r].charAt(c))));
                mCharKeys[row][column] = key;
                addKey(rowView, key, keyWidth, column > 0);
            }

            // Side column
            if (row == 0) {
                addKey(rowView, createIconKey(R.drawable.modern_search_ic_backspace, false, v -> onDelete()), keyWidth, true);
            } else if (row <= mPageKeys.length) {
                final int index = row - 1;
                TextView pageKey = createTextKey(false);
                pageKey.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.modern_search_wide_key_text_size));
                pageKey.setOnClickListener(v -> setPage(mPageKeyTargets[index]));
                mPageKeys[index] = pageKey;
                addKey(rowView, pageKey, keyWidth, true);
            }
        }

        // Wide keys: two columns each, the icons one column
        int wideWidth = keyWidth * 2 + gap;
        LinearLayout bottomRow = addRow(true);
        addKey(bottomRow, createWideKey(R.string.modern_search_space, v -> onText(" ")), wideWidth, false);
        addKey(bottomRow, createWideKey(R.string.modern_search_clear, v -> onClear()), wideWidth, true);
        mSearchKey = createWideKey(R.string.action_search, v -> {
            if (mListener != null) {
                mListener.onSearch();
            }
        });
        addKey(bottomRow, mSearchKey, wideWidth, true);
        mVoiceKey = createIconKey(R.drawable.modern_search_ic_mic, true, v -> {
            if (mListener != null) {
                mListener.onVoice();
            }
        });
        addKey(bottomRow, mVoiceKey, keyWidth, true);
        addKey(bottomRow, createIconKey(R.drawable.search_bar_settings_orb, true, v -> {
            if (mListener != null) {
                mListener.onSettings();
            }
        }), keyWidth, true);

        setPage(PAGE_LETTERS);
    }

    private void setPage(int page) {
        mPage = page;

        for (int row = 0; row < mCharKeys.length; row++) {
            for (int column = 0; column < COLUMNS; column++) {
                char ch = PAGES[page][row].charAt(column);
                // Like the YouTube TV app: capital letters on the keys, small ones typed
                mCharKeys[row][column].setText(String.valueOf(page == PAGE_LETTERS ? Character.toUpperCase(ch) : ch));
            }
        }

        int index = 0;

        for (int other = 0; other < PAGES.length; other++) {
            if (other != page) {
                mPageKeyTargets[index] = other;
                mPageKeys[index].setText(PAGE_LABELS[other]);
                index++;
            }
        }
    }

    private void onText(String text) {
        if (mListener != null) {
            mListener.onText(text);
        }
    }

    private void onDelete() {
        if (mListener != null) {
            mListener.onDelete();
        }
    }

    private void onClear() {
        if (mListener != null) {
            mListener.onClear();
        }
    }

    /**
     * Hardware keyboard and the remote's digits
     */
    private boolean onHardwareKey(int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }

        if (keyCode == KeyEvent.KEYCODE_DEL) {
            onDelete();
            return true;
        }

        int ch = event.getUnicodeChar();

        if (ch != 0 && !Character.isISOControl(ch)) {
            onText(String.valueOf((char) ch));
            return true;
        }

        return false;
    }

    private LinearLayout addRow(boolean withGap) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setClipChildren(false);
        LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = withGap ? getResources().getDimensionPixelSize(R.dimen.modern_search_key_gap) : 0;
        addView(row, params);
        return row;
    }

    private void addKey(LinearLayout row, View key, int width, boolean withGap) {
        LayoutParams params = new LayoutParams(width, getResources().getDimensionPixelSize(R.dimen.modern_search_key_height));
        params.setMarginStart(withGap ? getResources().getDimensionPixelSize(R.dimen.modern_search_key_gap) : 0);
        row.addView(key, params);
    }

    private TextView createTextKey(boolean wide) {
        Context context = getContext();
        TextView key = new TextView(context);
        key.setGravity(Gravity.CENTER);
        key.setSingleLine(true);
        key.setIncludeFontPadding(false);
        key.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(
                wide ? R.dimen.modern_search_wide_key_text_size : R.dimen.modern_search_key_text_size));
        key.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        key.setTextColor(createTextColors(context));
        setupKey(key, wide);
        return key;
    }

    private TextView createWideKey(int titleResId, OnClickListener listener) {
        TextView key = createTextKey(true);
        key.setText(titleResId);
        key.setOnClickListener(listener);
        return key;
    }

    private View createIconKey(int iconResId, boolean wide, OnClickListener listener) {
        Context context = getContext();
        FrameLayout key = new FrameLayout(context);
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconResId);
        icon.setDuplicateParentStateEnabled(true);
        ImageViewCompat.setImageTintList(icon, createTextColors(context));
        int size = getResources().getDimensionPixelSize(R.dimen.modern_search_key_icon_size);
        key.addView(icon, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        key.setOnClickListener(listener);
        setupKey(key, wide);
        return key;
    }

    private void setupKey(View key, boolean wide) {
        key.setFocusable(true);
        key.setFocusableInTouchMode(true);
        key.setClickable(true);
        key.setBackground(createBackground(getContext(), wide));
        key.setOnKeyListener((v, keyCode, event) -> onHardwareKey(keyCode, event));
    }

    /**
     * Focused: accent pill (like the tabs and the navigation). Wide keys: faint pill otherwise.
     */
    private static StateListDrawable createBackground(Context context, boolean wide) {
        float radius = context.getResources().getDimension(R.dimen.modern_search_key_height) / 2;

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {ModernUi.getAccentColor(context), ModernUi.getAccentDarkColor(context)});
        focused.setCornerRadius(radius);

        Drawable normal;

        if (wide) {
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(ContextCompat.getColor(context, R.color.modern_search_wide_key_bg));
            pill.setCornerRadius(radius);
            normal = pill;
        } else {
            normal = new ColorDrawable(Color.TRANSPARENT);
        }

        StateListDrawable background = new StateListDrawable();
        background.setEnterFadeDuration(100);
        background.setExitFadeDuration(100);
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        background.addState(new int[] {}, normal);

        return background;
    }

    private static ColorStateList createTextColors(Context context) {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {ContextCompat.getColor(context, R.color.modern_hero_text_title), ContextCompat.getColor(context, R.color.modern_search_key_text)});
    }
}
