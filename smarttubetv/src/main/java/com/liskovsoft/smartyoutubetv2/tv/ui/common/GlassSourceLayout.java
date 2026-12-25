package com.liskovsoft.smartyoutubetv2.tv.ui.common;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

/**
 * Content shown behind the glass panel (modern layout).<br/>
 * Android 12+: the children are drawn through a {@link RenderNode} that {@link GlassDrawable} draws once more, blurred.
 * The node only references the children's own display lists, so the glass follows the content live at no extra cost.<br/>
 * Older versions: a plain FrameLayout (the glass uses a one-time snapshot instead).
 */
public class GlassSourceLayout extends FrameLayout {
    private RenderNode mContentNode;

    public GlassSourceLayout(Context context) {
        super(context);
    }

    /**
     * Puts the view inside a new GlassSourceLayout, at the same place of its parent
     */
    public static GlassSourceLayout wrap(View view) {
        ViewGroup parent = (ViewGroup) view.getParent();
        int index = parent.indexOfChild(view);
        ViewGroup.LayoutParams lp = view.getLayoutParams();

        GlassSourceLayout source = new GlassSourceLayout(view.getContext());
        source.setId(View.generateViewId());
        parent.removeViewAt(index);
        source.addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        parent.addView(source, index, lp);

        return source;
    }

    public static boolean isLiveSupported() {
        return Build.VERSION.SDK_INT >= 31;
    }

    /**
     * Last recorded content (in this view's coordinates) or null if not available
     */
    @Nullable
    RenderNode getContentNode() {
        return Build.VERSION.SDK_INT >= 31 && mContentNode != null && mContentNode.hasDisplayList() ? mContentNode : null;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated()) {
            super.dispatchDraw(canvas);
            return;
        }

        if (mContentNode == null) {
            mContentNode = new RenderNode("GlassSource");
        }

        mContentNode.setPosition(0, 0, getWidth(), getHeight());
        RecordingCanvas recordingCanvas = mContentNode.beginRecording();
        try {
            super.dispatchDraw(recordingCanvas);
        } finally {
            mContentNode.endRecording();
        }
        canvas.drawRenderNode(mContentNode);
    }
}
