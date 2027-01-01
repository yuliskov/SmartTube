package com.liskovsoft.smartyoutubetv2.tv.ui.search.tags.vineyard;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.leanback.widget.ObjectAdapter;
import androidx.leanback.widget.Presenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.presenter.vineyard.TagPresenter;

final class SearchHistoryFlow extends ViewGroup {
    private static final int MAX_VISIBLE_LINES = 4;
    private final int mGap;
    private int mFirstLine;
    private int mPitch;
    private HistoryLines mLines;
    private ObjectAdapter mAdapter;
    private Runnable mRestoreAlignment;
    private final ObjectAdapter.DataObserver mObserver = new ObjectAdapter.DataObserver() {
        @Override
        public void onItemRangeRemoved(int start, int count) {
            if (start + count > getChildCount()) {
                return;
            }
            int focused = indexOfChild(getFocusedChild());
            boolean restore = focused >= start && focused < start + count;
            removeViews(start, count);
            mLines = null;
            if (restore && getChildCount() > 0) {
                View target = getChildAt(Math.min(start, getChildCount() - 1));
                target.setVisibility(VISIBLE);
                target.requestFocus();
            }
        }
    };

    SearchHistoryFlow(Context context) {
        super(context);
        float density = getResources().getDisplayMetrics().density;
        mGap = Math.round(8 * density);
        // Match the horizontal insets of Leanback's rowHorizontalGridStyle.
        TypedArray theme = context.obtainStyledAttributes(androidx.leanback.R.styleable.LeanbackTheme);
        try {
            int start = theme.getDimensionPixelSize(androidx.leanback.R.styleable.LeanbackTheme_browsePaddingStart,
                    getResources().getDimensionPixelSize(androidx.leanback.R.dimen.lb_browse_padding_start));
            int end = theme.getDimensionPixelSize(androidx.leanback.R.styleable.LeanbackTheme_browsePaddingEnd,
                    getResources().getDimensionPixelSize(androidx.leanback.R.dimen.lb_browse_padding_end));
            ViewCompat.setPaddingRelative(this, start, mGap, end, mGap);
        } finally {
            theme.recycle();
        }
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
    }

    void bind(ObjectAdapter adapter, TagPresenter presenter, SearchTagsFragmentBase fragment) {
        clear();
        mRestoreAlignment = fragment::restoreTagAlignment;
        mAdapter = adapter;
        mAdapter.registerObserver(mObserver);
        for (int i = 0; i < adapter.size(); i++) {
            Object tag = adapter.get(i);
            Presenter.ViewHolder holder = presenter.onCreateViewHolder(this);
            presenter.onBindViewHolder(holder, tag);
            View card = holder.view;
            TextView label = card.findViewById(R.id.text_tag_name);
            label.setSingleLine(true);
            label.setHorizontallyScrolling(false);
            label.setEllipsize(TextUtils.TruncateAt.END);
            card.setOnFocusChangeListener((view, focused) -> view.setSelected(focused));
            card.setOnClickListener(view -> fragment.onItemViewClicked(tag));
            addView(card, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
    }

    void clear() {
        if (mAdapter != null) {
            mAdapter.unregisterObserver(mObserver);
            mAdapter = null;
        }
        mRestoreAlignment = null;
        removeAllViews();
        mFirstLine = 0;
        mLines = null;
    }

    @Override
    public void requestChildFocus(View child, View focused) {
        // Restore the original alignment before Leanback handles the focus request.
        if (mRestoreAlignment != null) {
            mRestoreAlignment.run();
        }
        super.requestChildFocus(child, focused);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
            width = getResources().getDisplayMetrics().widthPixels;
        }
        int available = Math.max(1, width - getPaddingLeft() - getPaddingRight());
        int[] widths = new int[getChildCount()];
        int height = 0;
        for (int i = 0; i < widths.length; i++) {
            View card = getChildAt(i);
            TextView label = card.findViewById(R.id.text_tag_name);
            // BaseCardView measures its main content with UNSPECIFIED specs.
            int max = Math.max(1, available - card.getPaddingLeft() - card.getPaddingRight());
            if (label.getMaxWidth() != max) {
                label.setMaxWidth(max);
            }
            card.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            widths[i] = card.getMeasuredWidth();
            height = Math.max(height, card.getMeasuredHeight());
        }
        mPitch = height + mGap;
        mLines = new HistoryLines(widths, available, mGap, MAX_VISIBLE_LINES);
        mFirstLine = mLines.firstVisible(mFirstLine, indexOfChild(getFocusedChild()));
        int total = mLines.visible == 0 ? 0 : mLines.visible * mPitch + mGap;
        setMeasuredDimension(width, resolveSize(total, heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (mLines == null || mLines.line.length != getChildCount()) {
            return;
        }
        boolean rtl = ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL;
        int available = right - left - getPaddingLeft() - getPaddingRight();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int x = getPaddingLeft() + mLines.left(i, available, rtl);
            int row = mLines.line[i] - mFirstLine;
            int y = getPaddingTop() + row * mPitch;
            child.layout(x, y, x + mLines.width[i], y + child.getMeasuredHeight());
            child.setVisibility(row >= 0 && row < mLines.visible ? VISIBLE : INVISIBLE);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int from = indexOfChild(getFocusedChild());
        if (event.getAction() != KeyEvent.ACTION_DOWN || from < 0 || mLines == null ||
                mLines.line.length != getChildCount()) {
            return super.dispatchKeyEvent(event);
        }
        int to;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                boolean rtl = ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL;
                to = mLines.horizontal(from, event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT, rtl);
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                to = mLines.vertical(from, -1);
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                to = mLines.vertical(from, 1);
                break;
            default:
                return super.dispatchKeyEvent(event);
        }
        if (to < 0) {
            // Let Leanback reach the search field or results outside the history.
            return super.dispatchKeyEvent(event);
        }
        if (to != from) {
            int first = mLines.firstVisible(mFirstLine, to);
            View target = getChildAt(to);
            target.setVisibility(VISIBLE);
            if (target.requestFocus() && first != mFirstLine) {
                mFirstLine = first;
                requestLayout();
            }
        }
        return true;
    }
}
