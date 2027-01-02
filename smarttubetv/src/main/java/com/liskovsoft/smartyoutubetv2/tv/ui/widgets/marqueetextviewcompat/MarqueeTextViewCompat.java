package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.marqueetextviewcompat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextUtils.TruncateAt;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.Choreographer.FrameCallback;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

@SuppressLint("AppCompatCustomView")
public class MarqueeTextViewCompat extends TextView {
    /**
     * Unit: PX
     */
    private static final int DEFAULT_SPACE = 100;

    /**
     * Unit: DP
     */
    private static final float ORIGINAL_SPEED = 0.5f; // Don't change. The original marquee speed.
    private static final float DEFAULT_SPEED = ORIGINAL_SPEED * 2;
    private static final float BASE_FPS = 60f;

    private int mFps = 60;

    private boolean mIsTextFullyVisible = true;

    /*
     * Create an internal TextView to ensure the actual text occupies the same space
     * as displayed in TextView. Calculating text length using paint may not match
     * the actual width when rendered in TextView, which can cause the text to be
     * truncated by a few pixels and stop scrolling.
     */
    private TextView mTextView;

    private final FrameCallback mFrameCallback = new FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) {
                mLeftX += BASE_FPS / mFps * mSpeed;
            } else {
                mLeftX -= BASE_FPS / mFps * mSpeed;
            }

            //invalidate();
            postInvalidateOnAnimation();
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private float mLeftX = 0f;

    /**
     * Minimum spacing distance between head and tail when scrolling text
     */
    private int mSpace = DEFAULT_SPACE;

    /**
     * Text scrolling speed
     */
    private float mSpeed = ORIGINAL_SPEED * 2;

    // Focus handling vars
    private boolean mAttached;
    private boolean mLaidOut;
    private boolean mIsMarqueeEnabled;
    private boolean mMultilineMarqueeEnabled;
    private Layout mSpacingRows;
    private Layout mSpacingText;
    private boolean mSpacingRtl;
    private int mSpacingWidth;
    private int mSpacingCount;
    private float[] mSegmentStarts;
    private float[] mSegmentEnds;
    private float[] mSegmentPositions;
    private float mSpacedPeriod;
    private Layout mWrappedLayout;
    private float[] mWrappedInitialPositions;
    private float[] mWrappedCompactPositions;
    private float[] mWrappedLengths;
    private float mWrappedInitialPeriod;
    private float mWrappedCompactPeriod;

    public MarqueeTextViewCompat(Context context) {
        super(context);
        init(null);
    }

    public MarqueeTextViewCompat(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(attrs);
    }

    public MarqueeTextViewCompat(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(attrs);
    }

    private void init(@Nullable AttributeSet attrs) {
        if (Build.VERSION.SDK_INT <= 19) {
            //super.setHorizontallyScrolling(true); // Android 4: Broken grid layout fix
            super.setEllipsize(TruncateAt.END);
            return;
        }

        if (attrs != null) {
            TypedArray typedArray = getContext().obtainStyledAttributes(attrs, R.styleable.MarqueeTextViewCompat);
            mSpace = typedArray.getDimensionPixelSize(
                    R.styleable.MarqueeTextViewCompat_space,
                    DEFAULT_SPACE
            );
            float speedDp = typedArray.getFloat(
                    R.styleable.MarqueeTextViewCompat_speed, DEFAULT_SPEED
            );
            mSpeed = dpToPx(speedDp, getContext());
            typedArray.recycle();
        } else {
            mSpeed = dpToPx(DEFAULT_SPEED, getContext());
        }

        mTextView = new TextView(getContext(), attrs);
        mTextView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        mTextView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mTextView.setMaxLines(1);
        mTextView.setMaxWidth(Integer.MAX_VALUE);
        mTextView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        mTextView.setEllipsize(TruncateAt.END);

        super.setEllipsize(TruncateAt.END); // Important: disable marquee on the container view

        ViewUtil.fixApi28BrokenGridNavigation(this);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        super.setText(text, type);
        // When executing the parent constructor, if AttributeSet contains text,
        // setText will be called first, and mTextView is not initialized yet
        if (mTextView != null) {
            clearMultilineCache();
            mTextView.setText(text);
            applyMultilineTextDirection();
            if (!isLayoutRequested()) {
                requestLayout();
            }
        }
    }

    @Override
    public void setTextSize(int unit, float size) {
        super.setTextSize(unit, size);
        // When executing the parent constructor, if AttributeSet contains textSize,
        // setTextSize will be called first, and mTextView is not initialized yet
        if (mTextView != null) {
            mTextView.setTextSize(unit, size);
            if (!isLayoutRequested()) {
                requestLayout();
            }
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (mTextView != null) {
            mTextView.measure(MeasureSpec.UNSPECIFIED, heightMeasureSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (mTextView != null) {
            mTextView.layout(left, top, left + mTextView.getMeasuredWidth(), bottom);

            clearMultilineCache();
            mLaidOut = true;

            updateFps();
            updateTextFullyVisible();
            updateMarquee();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (isStaticMode()) {
            // When text width is smaller than view width, do not scroll
            super.onDraw(canvas);
        } else if (drawMultilineMarquee(canvas)) {
            // The title retains its visible rows while scrolling.
        } else if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) {
            onDrawRTL(canvas);
        } else {
            onDrawLTR(canvas);
        }
    }

    public void setMultilineMarqueeEnabled(boolean enabled) {
        if (mMultilineMarqueeEnabled != enabled) {
            clearMultilineCache();
        }
        mMultilineMarqueeEnabled = enabled;
        applyMultilineTextDirection();
    }

    private void clearMultilineCache() {
        mSpacingRows = null;
        mSpacingText = null;
        mSpacingRtl = false;
        mSpacingWidth = 0;
        mSpacingCount = 0;
        mSegmentStarts = null;
        mSegmentEnds = null;
        mSegmentPositions = null;
        mSpacedPeriod = 0;
        mWrappedLayout = null;
        mWrappedInitialPositions = null;
        mWrappedCompactPositions = null;
        mWrappedLengths = null;
        mWrappedInitialPeriod = 0;
        mWrappedCompactPeriod = 0;
    }

    /** Keep the same paragraph direction and alignment before and during scrolling. */
    public boolean applyMultilineTextDirection() {
        if (!mMultilineMarqueeEnabled || getMaxLines() <= 1 || mTextView == null) return false;
        CharSequence title = getText();
        boolean rtl = title != null && title.length() > 0 && Helpers.isTextRTL(title);
        int direction = rtl ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR;
        int textDirection = rtl ? TEXT_DIRECTION_RTL : TEXT_DIRECTION_LTR;
        if (getLayoutDirection() != direction) setLayoutDirection(direction);
        if (getTextDirection() != textDirection) setTextDirection(textDirection);
        if (getTextAlignment() != TEXT_ALIGNMENT_VIEW_START) setTextAlignment(TEXT_ALIGNMENT_VIEW_START);
        return true;
    }

    /** Draw consecutive viewport-sized slices of the same shaped text on each visible row. */
    private boolean drawMultilineMarquee(Canvas canvas) {
        if (!mMultilineMarqueeEnabled || getMaxLines() <= 1) return false;

        Layout rows = getLayout();
        Layout text = mTextView.getLayout();
        if (rows == null || text == null || text.getLineCount() != 1) return false;

        int count = Math.min(rows.getLineCount(), getMaxLines());
        int left = getCompoundPaddingLeft();
        int right = getWidth() - getCompoundPaddingRight();
        int width = right - left;
        float textLeft = text.getLineLeft(0);
        float textRight = text.getLineRight(0);
        float period = textRight - textLeft + mSpace;
        if (count < 2 || width <= 0 || period <= width) return false;

        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        if (prepareWrapSpacing(rows, text, count, width, rtl)) {
            drawAdaptiveMarquee(canvas, rows, text, count, left, right, rtl, period);
            return true;
        }
        if (mWrappedLayout != null) {
            drawWrappedMarquee(canvas, rows, count, left, right, rtl);
            return true;
        }
        float offset = Math.abs(mLeftX) % period;
        mLeftX = rtl ? offset : -offset;
        int top = getBaseline() - rows.getLineBaseline(0);
        text.getPaint().setColor(getCurrentTextColor());
        text.getPaint().drawableState = getDrawableState();

        for (int row = 0; row < count; row++) {
            float phase = (offset + row * (float) width) % period;
            float x = rtl ? right + phase - textRight : left - phase - textLeft;
            int y = top + rows.getLineBaseline(row) - text.getLineBaseline(0);
            int save = canvas.save();
            canvas.clipRect(left, Math.max(0, top + rows.getLineTop(row)),
                    right, Math.min(getHeight(), top + rows.getLineBottom(row)));
            drawMarqueeLayout(canvas, text, x, y);
            drawMarqueeLayout(canvas, text, x + (rtl ? -period : period), y);
            canvas.restoreToCount(save);
        }
        return true;
    }

    /** Map the original soft-wrap boundaries onto a continuous, shaped text strip. */
    private boolean prepareWrapSpacing(Layout rows, Layout text, int count, int width, boolean rtl) {
        if (mSpacingRows == rows && mSpacingText == text && mSpacingWidth == width
                && mSpacingCount == count && mSpacingRtl == rtl) {
            return mSegmentStarts != null;
        }
        clearMultilineCache();
        mSpacingRows = rows;
        mSpacingText = text;
        mSpacingWidth = width;
        mSpacingCount = count;
        mSpacingRtl = rtl;
        // Bidi reordering can move logical wrap boundaries to a different visual run
        // in the single-line layout. Keep the visual order of wrapped lines instead.
        for (int i = 0; i < Math.min(text.getLineEnd(0), text.getText().length()); i++) {
            if (text.isRtlCharAt(i) != rtl) {
                prepareWrappedMarquee(rows, text, count, width, rtl);
                if (mWrappedLayout != null) return false;
                break;
            }
        }
        float[] starts = new float[count];
        float[] ends = new float[count];
        float[] positions = new float[count];
        float left = text.getLineLeft(0);
        float right = text.getLineRight(0);
        float length = right - left;
        for (int i = 0; i < count; i++) {
            float end = length;
            if (i + 1 < count) {
                int boundary = rows.getLineVisibleEnd(i);
                int nextStart = rows.getLineStart(i + 1);
                for (int j = boundary; j < nextStart; j++) {
                    if (!Character.isWhitespace(text.getText().charAt(j))) return false;
                }
                float horizontal = text.getPrimaryHorizontal(boundary);
                end = rtl ? right - horizontal : horizontal - left;
            }
            // A mixed-direction run can make logical wrap boundaries non-monotonic.
            // Fall back to the continuous text strip when boundaries cannot be mapped.
            if (end <= starts[i] || end > length + 0.01f) return false;
            ends[i] = Math.min(end, length);
            positions[i] = i * (float) width;
            if (i + 1 < count) {
                if (ends[i] - starts[i] > width + 0.01f) return false;
                float next = text.getPrimaryHorizontal(rows.getLineStart(i + 1));
                starts[i + 1] = rtl ? right - next : next - left;
                if (starts[i + 1] < ends[i] || starts[i + 1] >= length) return false;
            }
        }
        mSpacedPeriod = positions[count - 1] + ends[count - 1] - starts[count - 1] + mSpace;
        if (mSpacedPeriod <= width) return false;
        mSegmentStarts = starts;
        mSegmentEnds = ends;
        mSegmentPositions = positions;
        return true;
    }

    /** Lay out mixed-direction text by visual lines, without ellipsizing the title. */
    private void prepareWrappedMarquee(Layout rows, Layout text, int count, int width, boolean rtl) {
        CharSequence title = mTextView.getText();
        Layout wrapped;
        if (Build.VERSION.SDK_INT >= 23) {
            wrapped = StaticLayout.Builder.obtain(title, 0, title.length(), text.getPaint(), width)
                    .setAlignment(rows.getAlignment())
                    .setTextDirection(rows.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
                            ? TextDirectionHeuristics.RTL : TextDirectionHeuristics.LTR)
                    .setIncludePad(getIncludeFontPadding())
                    .setLineSpacing(getLineSpacingExtra(), getLineSpacingMultiplier())
                    .setBreakStrategy(getBreakStrategy())
                    .setHyphenationFrequency(getHyphenationFrequency())
                    .build();
        } else {
            wrapped = new StaticLayout(title, text.getPaint(), width, rows.getAlignment(),
                    getLineSpacingMultiplier(), getLineSpacingExtra(), getIncludeFontPadding());
        }
        int lines = wrapped.getLineCount();
        if (lines < count) return;

        float[] initialPositions = new float[lines];
        float[] compactPositions = new float[lines];
        float[] lengths = new float[lines];
        float initialEnd = 0;
        float compactEnd = 0;
        for (int i = 0; i < lines; i++) {
            float lineLeft = wrapped.getLineLeft(i);
            float lineRight = wrapped.getLineRight(i);
            lengths[i] = Math.max(0, lineRight - lineLeft);
            // Preserve the initial visible row positions, including their alignment.
            // Later lines and all repeated copies contain only natural word spacing.
            float inset = rtl ? width - lineRight : lineLeft;
            initialPositions[i] = i < count ? i * (float) width + Math.max(0, inset) : initialEnd;
            compactPositions[i] = compactEnd;
            float space = 0;
            if (i + 1 < lines) {
                int end = wrapped.getLineVisibleEnd(i);
                int next = wrapped.getLineStart(i + 1);
                if (end < next) {
                    space = text.getPaint().measureText(title.subSequence(end, next).toString());
                }
            }
            initialEnd = initialPositions[i] + lengths[i] + space;
            compactEnd = compactPositions[i] + lengths[i] + space;
        }
        if (initialEnd + mSpace <= width || compactEnd + mSpace <= width) return;
        mWrappedInitialPositions = initialPositions;
        mWrappedCompactPositions = compactPositions;
        mWrappedLengths = lengths;
        mWrappedInitialPeriod = initialEnd + mSpace;
        mWrappedCompactPeriod = compactEnd + mSpace;
        mWrappedLayout = wrapped;
    }

    private void drawWrappedMarquee(Canvas canvas, Layout rows, int count,
                                    int left, int right, boolean rtl) {
        float offset = Math.abs(mLeftX);
        if (offset >= mWrappedInitialPeriod + mWrappedCompactPeriod) {
            offset = mWrappedInitialPeriod + (offset - mWrappedInitialPeriod) % mWrappedCompactPeriod;
        }
        mLeftX = rtl ? offset : -offset;
        int width = right - left;
        int top = getBaseline() - rows.getLineBaseline(0);
        mWrappedLayout.getPaint().setColor(getCurrentTextColor());
        mWrappedLayout.getPaint().drawableState = getDrawableState();
        for (int row = 0; row < count; row++) {
            float phase = offset + row * (float) width;
            int baseline = top + rows.getLineBaseline(row);
            int save = canvas.save();
            canvas.clipRect(left, Math.max(0, top + rows.getLineTop(row)),
                    right, Math.min(getHeight(), top + rows.getLineBottom(row)));
            if (phase < mWrappedInitialPeriod) {
                drawWrappedStrip(canvas, mWrappedInitialPositions, -phase, left, right, baseline, rtl);
            }
            float p = phase < mWrappedInitialPeriod ? mWrappedInitialPeriod - phase
                    : -(phase - mWrappedInitialPeriod) % mWrappedCompactPeriod;
            for (int copy = 0; copy < 2; copy++, p += mWrappedCompactPeriod) {
                if (p >= width) break;
                drawWrappedStrip(canvas, mWrappedCompactPositions, p, left, right, baseline, rtl);
            }
            canvas.restoreToCount(save);
        }
    }

    private void drawWrappedStrip(Canvas canvas, float[] positions, float offset,
                                  int left, int right, int baseline, boolean rtl) {
        int width = right - left;
        for (int i = 0; i < positions.length; i++) {
            float p = positions[i] + offset;
            float length = mWrappedLengths[i];
            if (p >= width || p + length <= 0 || length <= 0) continue;
            float x = rtl ? right - p - length : left + p;
            int y = baseline - mWrappedLayout.getLineBaseline(i);
            int save = canvas.save();
            canvas.clipRect(x, y + mWrappedLayout.getLineTop(i),
                    x + length, y + mWrappedLayout.getLineBottom(i));
            drawMarqueeLayout(canvas, mWrappedLayout, x - mWrappedLayout.getLineLeft(i), y);
            canvas.restoreToCount(save);
        }
    }

    /** Preserve initial wrap spacing, then repeat the compact text strip. */
    private void drawAdaptiveMarquee(Canvas canvas, Layout rows, Layout text, int count,
                                     int left, int right, boolean rtl, float period) {
        float offset = Math.abs(mLeftX);
        // Only wrap the offset in the compact part. Resetting to zero would replay the soft wraps.
        if (offset >= mSpacedPeriod + period) {
            offset = mSpacedPeriod + (offset - mSpacedPeriod) % period;
        }
        mLeftX = rtl ? offset : -offset;
        int width = right - left;
        int top = getBaseline() - rows.getLineBaseline(0);
        text.getPaint().setColor(getCurrentTextColor());
        text.getPaint().drawableState = getDrawableState();
        for (int row = 0; row < count; row++) {
            float phase = offset + row * (float) width;
            int y = top + rows.getLineBaseline(row) - text.getLineBaseline(0);
            int save = canvas.save();
            canvas.clipRect(left, Math.max(0, top + rows.getLineTop(row)),
                    right, Math.min(getHeight(), top + rows.getLineBottom(row)));

            // The initially visible, wrapped text exists only once on the strip.
            if (phase < mSpacedPeriod) {
                for (int i = 0; i < count; i++) {
                    float p = mSegmentPositions[i] - phase;
                    float length = mSegmentEnds[i] - mSegmentStarts[i];
                    if (p >= width || p + length <= 0) continue;
                    drawSpacedSegment(canvas, text, i, p, left, right, y, rtl);
                }
            }

            // Append compact copies after the original tail and its configured loop gap.
            // A lower row may reach the compact part before the upper row does.
            float p = phase < mSpacedPeriod
                    ? mSpacedPeriod - phase : -(phase - mSpacedPeriod) % period;
            for (int copy = 0; copy < 2; copy++, p += period) {
                if (p >= width) break;
                float x = rtl ? right - p - text.getLineRight(0)
                        : left + p - text.getLineLeft(0);
                drawMarqueeLayout(canvas, text, x, y);
            }
            canvas.restoreToCount(save);
        }
    }

    private void drawSpacedSegment(Canvas canvas, Layout text, int i, float p,
                                   int left, int right, int y, boolean rtl) {
        float length = mSegmentEnds[i] - mSegmentStarts[i];
        float x = rtl ? right - p : left + p;
        int segment = canvas.save();
        if (rtl) {
            canvas.clipRect(x - length, 0, x, getHeight());
            drawMarqueeLayout(canvas, text,
                    x - text.getLineRight(0) + mSegmentStarts[i], y);
        } else {
            canvas.clipRect(x, 0, x + length, getHeight());
            drawMarqueeLayout(canvas, text,
                    x - text.getLineLeft(0) - mSegmentStarts[i], y);
        }
        canvas.restoreToCount(segment);
    }

    private void drawMarqueeLayout(Canvas canvas, Layout text, float x, int y) {
        int save = canvas.save();
        canvas.translate(x, y);
        text.draw(canvas);
        canvas.restoreToCount(save);
    }

    private void onDrawLTR(Canvas canvas) {
        // When left shift exceeds actual text length + space, reset mLeftX to create loop scrolling
        if (mLeftX < -mTextView.getMeasuredWidth() - mSpace) {
            mLeftX += (mTextView.getMeasuredWidth() + mSpace);
        }

        int save = canvas.save();
        canvas.translate(mLeftX, 0f);
        mTextView.draw(canvas);
        canvas.restoreToCount(save);

        // When text is fully displayed, draw second copy on the right side of visible area
        // to create continuous scrolling effect
        if (mLeftX + (mTextView.getMeasuredWidth() - getWidth()) < 0) {
            int save2 = canvas.save();
            canvas.translate(mTextView.getMeasuredWidth() + mLeftX + mSpace, 0f);
            mTextView.draw(canvas);
            canvas.restoreToCount(save2);
        }
    }

    private void onDrawRTL(Canvas canvas) {
        // When right shift exceeds actual text length + space, reset mLeftX to create loop scrolling
        if (mLeftX > mTextView.getMeasuredWidth() + mSpace) {
            mLeftX -= (mTextView.getMeasuredWidth() + mSpace);
        }

        int save = canvas.save();
        canvas.translate(-(mTextView.getMeasuredWidth() - getWidth()) + mLeftX, 0f);
        mTextView.draw(canvas);
        canvas.restoreToCount(save);

        // When text is fully displayed, draw second copy on the left side of visible area
        // to create continuous scrolling effect
        if (mLeftX - (mTextView.getMeasuredWidth() - getWidth()) > 0) {
            int save2 = canvas.save();
            canvas.translate(
                    -mTextView.getMeasuredWidth() - mSpace + mLeftX - (mTextView.getMeasuredWidth() - getWidth()),
                    0f
            );
            mTextView.draw(canvas);
            canvas.restoreToCount(save2);
        }
    }

    private void updateFps() {
        if (Build.VERSION.SDK_INT >= 30) {
            mFps = (int) getContext().getDisplay().getRefreshRate();
        } else {
            WindowManager windowManager =
                    (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
            mFps = (int) windowManager.getDefaultDisplay().getRefreshRate();
        }
    }

    private void updateTextFullyVisible() {
        mIsTextFullyVisible = true;

        // Android 4: Broken grid layout fix
        if (Build.VERSION.SDK_INT <= 19) return;

        Layout layout = getLayout();
        if (layout == null) return;

        int lines = layout.getLineCount();
        for (int i = 0; i < lines; i++) {
            if (layout.getEllipsisCount(i) > 0) {
                mIsTextFullyVisible = false;
                break;
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        mAttached = false;
        stopScroll();
        clearMultilineCache();
    }
    
    @Override
    public void setBackgroundColor(int color) {
        super.setBackgroundColor(color);
        if (mTextView != null) {
            mTextView.setBackgroundColor(color);
        }
    }

    @Override
    public void setTextColor(int color) {
        super.setTextColor(color);
        if (mTextView != null) {
            mTextView.setTextColor(color);
        }
    }

    @Override
    public void setLayoutDirection(int layoutDirection) {
        super.setLayoutDirection(layoutDirection);
        if (mTextView != null) {
            mTextView.setLayoutDirection(layoutDirection);
        }
    }

    @Override
    public void setTextDirection(int textDirection) {
        super.setTextDirection(textDirection);
        if (mTextView != null) {
            mTextView.setTextDirection(textDirection);
        }
    }

    @Override
    public void setTextAlignment(int textAlignment) {
        super.setTextAlignment(textAlignment);
        if (mTextView != null) {
            mTextView.setTextAlignment(textAlignment);
        }
    }

    @Override
    public void setGravity(int gravity) {
        super.setGravity(gravity);
        if (mTextView != null) {
            mTextView.setGravity(gravity);
        }
    }

    @RequiresApi(28)
    @Override
    public void setFallbackLineSpacing(boolean enabled) {
        super.setFallbackLineSpacing(enabled);
        if (mTextView != null) {
            mTextView.setFallbackLineSpacing(enabled);
        }
    }

    @Override
    public void setIncludeFontPadding(boolean includepad) {
        super.setIncludeFontPadding(includepad);
        if (mTextView != null) {
            mTextView.setIncludeFontPadding(includepad);
        }
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        super.setPadding(left, top, right, bottom);
        if (mTextView != null) {
            mTextView.setPadding(left, top, right, bottom);
        }
    }

    @Override
    public void setEllipsize(TruncateAt where) {
        if (Build.VERSION.SDK_INT <= 19)
            return;

        mIsMarqueeEnabled = where == TruncateAt.MARQUEE;

        updateMarquee();
    }

    @Override
    public void setMarqueeRepeatLimit(int marqueeLimit) {
        // NOP
    }
    
    @Override
    public void setHorizontallyScrolling(boolean whether) {
        // Android 4: Broken grid layout fix
        if (Build.VERSION.SDK_INT <= 19)
            super.setHorizontallyScrolling(whether);
        // NOP
    }

    public void setMarqueeSpeedFactor(float factor) {
        mSpeed = dpToPx(ORIGINAL_SPEED * factor, getContext());
    }

    private void stopScroll() {
        if (mFrameCallback != null) {
            Choreographer.getInstance().removeFrameCallback(mFrameCallback);
        }
    }

    private void startScroll() {
        if (mFrameCallback != null) {
            Choreographer.getInstance().postFrameCallback(mFrameCallback);
        }
    }

    private void restartScroll() {
        stopScroll();
        startScroll();
    }

    // Convert px value to sp value
    private float dpToPx(float dp, Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        return dp * density;
    }

    private boolean isStaticMode() {
        return !mIsMarqueeEnabled
                || isTextFullyVisible()
                || !(isFocused() || isSelected())
                || (!mAttached || !mLaidOut || !isShown());
    }

    private boolean isTextFullyVisible() {
        return mIsTextFullyVisible;
    }

    protected void updateMarquee() {
        if (isStaticMode()) {
            mLeftX = 0f;
            stopScroll();
        } else {
            restartScroll();
        }
    }
    
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAttached = true;
    }

    @Override
    public void setSelected(boolean selected) {
        boolean old = isSelected();
        super.setSelected(selected);
        if (old != selected) {
            updateMarquee();
        }
    }
}