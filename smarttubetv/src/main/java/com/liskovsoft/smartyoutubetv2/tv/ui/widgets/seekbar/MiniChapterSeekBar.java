package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.seekbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.SeekBarSegment;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MiniChapterSeekBar extends View {
    private static final float MIN_DIVIDER_DELTA = 0.001f;
    private final Paint mBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mProgressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSegmentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Float> mDividers = new ArrayList<>();
    private final List<SeekBarSegment> mColorSegments = new ArrayList<>();
    private final float mGapPx;
    private long mDurationMs;
    private long mPositionMs;

    public MiniChapterSeekBar(Context context) {
        this(context, null);
    }

    public MiniChapterSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        mBgPaint.setColor(0x66FFFFFF);
        TypedValue tv = new TypedValue();
        int primaryColor = 0xFFFF0000;
        if (context.getTheme().resolveAttribute(R.attr.playbackProgressPrimaryColor, tv, true)) {
            if (tv.resourceId != 0) {
                primaryColor = ContextCompat.getColor(context, tv.resourceId);
            } else if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                primaryColor = tv.data;
            }
        }
        mProgressPaint.setColor(primaryColor);
        mGapPx = 2f * context.getResources().getDisplayMetrics().density;
    }

    public void setDuration(long durationMs) {
        long clamped = Math.max(0, durationMs);
        if (mDurationMs != clamped) {
            mDurationMs = clamped;
            invalidate();
        }
    }

    public void setPosition(long positionMs) {
        long clamped = Math.max(0, positionMs);
        if (mPositionMs != clamped) {
            mPositionMs = clamped;
            invalidate();
        }
    }

    public void setProgress(long positionMs, long durationMs) {
        long clampedDur = (durationMs > 0) ? durationMs : mDurationMs;
        long clampedPos = (positionMs >= 0) ? positionMs : mPositionMs;
        if (mDurationMs != clampedDur || mPositionMs != clampedPos) {
            mDurationMs = clampedDur;
            mPositionMs = clampedPos;
            invalidate();
        }
    }

    public void setSegments(List<SeekBarSegment> segments) {
        if (segments == null) {
            mDividers.clear();
            mColorSegments.clear();
            invalidate();
            return;
        }

        List<Float> raw = new ArrayList<>(mDividers);
        for (SeekBarSegment seg : segments) {
            if (seg == null) {
                continue;
            }
            if (seg.color == Color.BLACK) {
                if (seg.startProgress > MIN_DIVIDER_DELTA && seg.startProgress < (1f - MIN_DIVIDER_DELTA)) {
                    raw.add(seg.startProgress);
                }
            } else {
                if (seg.endProgress < 0f || seg.startProgress < 0f || seg.startProgress >= 1f) {
                    continue;
                }
                SeekBarSegment copy = new SeekBarSegment();
                copy.startProgress = seg.startProgress;
                copy.endProgress = Math.min(1f, seg.endProgress);
                copy.color = seg.color;
                mColorSegments.add(copy);
            }
        }

        mDividers.clear();
        Collections.sort(raw);
        float last = -1f;
        for (float p : raw) {
            if (last < 0f || (p - last) >= MIN_DIVIDER_DELTA) {
                mDividers.add(p);
                last = p;
            }
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        float progressX = (mDurationMs > 0) ? w * Math.min(1f, Math.max(0f, (float) mPositionMs / mDurationMs)) : 0f;
        if (mDividers.isEmpty()) {
            canvas.drawRect(0, 0, w, h, mBgPaint);
            if (progressX > 0) {
                canvas.drawRect(0, 0, progressX, h, mProgressPaint);
            }
        } else {
            float halfGap = mGapPx / 2f;
            float startX = 0f;
            for (int i = 0; i <= mDividers.size(); i++) {
                float endX = (i < mDividers.size()) ? (w * mDividers.get(i) - halfGap) : w;
                if (endX > startX) {
                    canvas.drawRect(startX, 0, endX, h, mBgPaint);
                    if (progressX > startX) {
                        canvas.drawRect(startX, 0, Math.min(progressX, endX), h, mProgressPaint);
                    }
                }
                if (i < mDividers.size()) {
                    startX = w * mDividers.get(i) + halfGap;
                }
            }
        }

        if (!mColorSegments.isEmpty()) {
            for (SeekBarSegment seg : mColorSegments) {
                float left = seg.startProgress * w;
                float right = seg.endProgress * w;
                if (right - left < mGapPx) {
                    right = Math.min(w, left + mGapPx);
                }
                if (right > left) {
                    mSegmentPaint.setColor(seg.color);
                    canvas.drawRect(left, 0, right, h, mSegmentPaint);
                }
            }
        }
    }
}
