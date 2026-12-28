package com.liskovsoft.smartyoutubetv2.tv.ui.widgets;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;

import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.leanback.widget.VerticalGridView;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * Channel list of the modern Channels section: a rounded panel with the avatars only, level with the first video row.<br/>
 * While it has focus the panel widens and the names become visible. The videos are pushed right by the same
 * distance ({@link OnExpandListener}).<br/>
 * The view itself is always expanded-wide: the panel, the focus/selection pill and the clip of the items follow
 * the animated panel width. Its dock slot is only as wide as the collapsed panel (see ChannelsGridFragment).
 */
public class ChannelRailView extends VerticalGridView {
    private final Paint mPanelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();
    private int mMargin;
    private int mPadding;
    private int mCollapsedWidth;
    private int mExpandedWidth;
    private float mCornerRadius;
    private int mAccentColor;
    private int mSelectedColor;
    private float mPanelWidth;
    private boolean mExpanded;
    private ValueAnimator mAnimator;
    private OnExpandListener mExpandListener;
    private final ViewTreeObserver.OnGlobalFocusChangeListener mFocusListener = (oldFocus, newFocus) -> setExpanded(hasFocus());

    /**
     * Called on each frame of the expand/collapse animation
     */
    public interface OnExpandListener {
        /**
         * @param extraWidthPx how much the panel is wider than the collapsed one
         */
        void onExpandChanged(float extraWidthPx);
    }

    public ChannelRailView(Context context) {
        this(context, null);
    }

    public ChannelRailView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ChannelRailView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init(context);
    }

    private void init(Context context) {
        mMargin = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_margin);
        mPadding = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_padding);
        mCollapsedWidth = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_collapsed_width);
        mExpandedWidth = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_expanded_width);
        mCornerRadius = getResources().getDimension(R.dimen.modern_channel_rail_corner_radius);
        mAccentColor = ModernUi.getAccentColor(context);
        mSelectedColor = ContextCompat.getColor(context, R.color.modern_channel_selected_bg);
        mPanelWidth = mCollapsedWidth;

        mPanelPaint.setColor(ContextCompat.getColor(context, R.color.modern_channel_rail_bg));
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(getResources().getDimension(R.dimen.modern_nav_glass_stroke_width));
        mStrokePaint.setColor(ContextCompat.getColor(context, R.color.modern_nav_glass_stroke));

        // The view starts at the first video row (layout margin), the panel fills it
        int paddingVertical = getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_padding_vertical);
        setPadding(mMargin + mPadding, paddingVertical, 0, paddingVertical);
        setVerticalSpacing(getResources().getDimensionPixelSize(R.dimen.modern_channel_rail_item_spacing));
        setWillNotDraw(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        // The expanded panel is wider than the dock slot (the videos are pushed by the same distance, see OnExpandListener)
        ViewParent parent = getParent();
        for (int i = 0; i < 2 && parent instanceof ViewGroup; i++) {
            ((ViewGroup) parent).setClipChildren(false);
            parent = parent.getParent();
        }

        getViewTreeObserver().addOnGlobalFocusChangeListener(mFocusListener);
        setExpanded(hasFocus());
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalFocusChangeListener(mFocusListener);
        super.onDetachedFromWindow();
    }

    private void setExpanded(boolean expanded) {
        if (mExpanded == expanded) {
            invalidate(); // focus/selection pill moved
            return;
        }

        mExpanded = expanded;

        if (mAnimator != null) {
            mAnimator.cancel();
        }

        float target = expanded ? mExpandedWidth : mCollapsedWidth;

        if (!ViewCompat.isAttachedToWindow(this) || getWindowVisibility() != View.VISIBLE) {
            setPanelWidth(target);
            return;
        }

        mAnimator = ValueAnimator.ofFloat(mPanelWidth, target);
        mAnimator.setDuration(getResources().getInteger(R.integer.modern_channel_rail_anim_duration));
        mAnimator.setInterpolator(new DecelerateInterpolator());
        mAnimator.addUpdateListener(animation -> setPanelWidth((float) animation.getAnimatedValue()));
        mAnimator.start();
    }

    private void setPanelWidth(float width) {
        mPanelWidth = width;
        invalidate();

        if (mExpandListener != null) {
            mExpandListener.onExpandChanged(mPanelWidth - mCollapsedWidth);
        }
    }

    public void setOnExpandListener(OnExpandListener listener) {
        mExpandListener = listener;

        if (listener != null) {
            listener.onExpandChanged(mPanelWidth - mCollapsedWidth);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        float panelLeft = mMargin;
        float panelTop = 0;
        float panelRight = panelLeft + mPanelWidth;
        float panelBottom = getHeight();
        float half = mStrokePaint.getStrokeWidth() / 2;

        mRect.set(panelLeft, panelTop, panelRight, panelBottom);
        canvas.drawRoundRect(mRect, mCornerRadius, mCornerRadius, mPanelPaint);
        mRect.inset(half, half);
        canvas.drawRoundRect(mRect, mCornerRadius, mCornerRadius, mStrokePaint);

        int save = canvas.save();
        // Items scroll under the rounded ends of the panel, the names are revealed with the panel
        canvas.clipRect(panelLeft + mPadding / 2f, panelTop + mPadding / 2f, panelRight - mPadding, panelBottom - mPadding / 2f);
        drawPill(canvas, panelRight - mPadding);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    /**
     * Focused item: accent pill. Not focused rail: the current channel keeps a light pill.<br/>
     * Collapsed: the pill is as wide as it is tall, a circle around the avatar.
     */
    private void drawPill(Canvas canvas, float maxRight) {
        View child = mExpanded ? getFocusedChild() : null;

        if (child == null) {
            RecyclerView.ViewHolder holder = findViewHolderForAdapterPosition(getSelectedPosition());
            child = holder != null ? holder.itemView : null;
        }

        if (child == null) {
            return;
        }

        float left = child.getLeft() + child.getTranslationX();
        float top = child.getTop() + child.getTranslationY();
        float bottom = top + child.getHeight();
        float right = Math.min(left + child.getWidth(), maxRight);
        float radius = child.getHeight() / 2f;

        mPillPaint.setColor(mExpanded && child.hasFocus() ? mAccentColor : mSelectedColor);
        mRect.set(left, top, Math.max(right, left + child.getHeight()), bottom);
        canvas.drawRoundRect(mRect, radius, radius, mPillPaint);
    }
}
