package com.liskovsoft.smartyoutubetv2.common.misc;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.liskovsoft.smartyoutubetv2.common.R;

/**
 * Small pill shown on top of the player without opening the player UI
 * (e.g. "2x ▶▶" while OK is held, "+10s ▶▶" on a no-UI seek), like the YouTube website.
 */
public class GestureIndicator {
    public static final int POSITION_TOP = 0;
    public static final int POSITION_LEFT = 1;
    public static final int POSITION_RIGHT = 2;
    private static final long FADE_MS = 150;

    /**
     * @param hideAfterMs auto hide delay, 0 = keep visible until {@link #hide(Activity)}
     */
    public static void show(Activity activity, CharSequence text, int position, long hideAfterMs) {
        TextView view = getOrCreate(activity);

        if (view == null) {
            return;
        }

        view.removeCallbacks((Runnable) view.getTag());
        view.setText(text);

        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        int margin = dp(activity, position == POSITION_TOP ? 48 : 120);
        params.setMargins(0, 0, 0, 0);
        if (position == POSITION_TOP) {
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.topMargin = margin;
        } else if (position == POSITION_LEFT) {
            params.gravity = Gravity.CENTER_VERTICAL | Gravity.LEFT;
            params.leftMargin = margin;
        } else {
            params.gravity = Gravity.CENTER_VERTICAL | Gravity.RIGHT;
            params.rightMargin = margin;
        }
        view.setLayoutParams(params);
        view.bringToFront();

        if (view.getVisibility() != View.VISIBLE) {
            view.setAlpha(0f);
            view.setVisibility(View.VISIBLE);
        }
        view.animate().cancel();
        view.animate().alpha(1f).setDuration(FADE_MS).start();

        if (hideAfterMs > 0) {
            view.postDelayed((Runnable) view.getTag(), hideAfterMs);
        }
    }

    public static void hide(Activity activity) {
        if (activity == null) {
            return;
        }

        View view = activity.getWindow().getDecorView().findViewById(R.id.gesture_indicator);

        if (view != null) {
            view.removeCallbacks((Runnable) view.getTag());
            ((Runnable) view.getTag()).run();
        }
    }

    private static TextView getOrCreate(Activity activity) {
        if (activity == null || activity.isFinishing() || !(activity.getWindow().getDecorView() instanceof FrameLayout)) {
            return null;
        }

        ViewGroup root = (ViewGroup) activity.getWindow().getDecorView();
        TextView view = root.findViewById(R.id.gesture_indicator);

        if (view != null) {
            return view;
        }

        TextView newView = new TextView(activity);
        newView.setId(R.id.gesture_indicator);
        newView.setTextColor(0xFFFFFFFF);
        newView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        newView.setTypeface(Typeface.DEFAULT_BOLD);
        newView.setPadding(dp(activity, 22), dp(activity, 10), dp(activity, 22), dp(activity, 10));

        GradientDrawable background = new GradientDrawable();
        background.setColor(0xB3000000);
        background.setCornerRadius(dp(activity, 28));
        newView.setBackground(background);

        newView.setVisibility(View.GONE);
        newView.setTag((Runnable) () -> newView.animate().alpha(0f).setDuration(FADE_MS)
                .withEndAction(() -> newView.setVisibility(View.GONE)).start());

        root.addView(newView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return newView;
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }
}
