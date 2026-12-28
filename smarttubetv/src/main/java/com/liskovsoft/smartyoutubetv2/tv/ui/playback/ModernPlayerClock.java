package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.DateTimeView;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.EndingTimeView;

/**
 * Modern player: clock + "Ends at" in the top right corner while the controls are shown.<br/>
 * Reuses the global clock views (also shown permanently when enabled in the settings).
 */
final class ModernPlayerClock {
    private static final int FADE_DURATION_MS = 250;

    private ModernPlayerClock() {
    }

    static void initialize(@Nullable View root) {
        if (!ModernUi.isEnabled() || root == null) {
            return;
        }

        View wrapper = root.findViewById(R.id.player_overlay_wrapper);
        int margin = root.getResources().getDimensionPixelSize(R.dimen.modern_player_clock_margin);
        wrapper.setPadding(margin, margin, margin, margin);

        DateTimeView clock = root.findViewById(R.id.global_time);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, root.getResources().getDimension(R.dimen.modern_player_clock_text_size));

        EndingTimeView endingTime = root.findViewById(R.id.global_ending_time);
        endingTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, root.getResources().getDimension(R.dimen.modern_player_ending_text_size));
        endingTime.setTypeface(Typeface.DEFAULT);
        endingTime.setTextFormat(true);
    }

    static void update(@Nullable View root, boolean controlsShown, PlayerData playerData, boolean animate) {
        if (!ModernUi.isEnabled() || root == null) {
            return;
        }

        DateTimeView clock = root.findViewById(R.id.global_time);
        fade(clock, controlsShown || playerData.isGlobalClockEnabled(), animate);

        EndingTimeView endingTime = root.findViewById(R.id.global_ending_time);
        fade(endingTime, controlsShown || playerData.isGlobalEndingTimeEnabled(), animate);
        endingTime.update();
    }

    /**
     * Clock fades together with the controls
     */
    private static void fade(View view, boolean show, boolean animate) {
        view.animate().cancel();

        if (!animate) {
            view.setAlpha(1f);
            view.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }

        if (show) {
            if (view.getVisibility() != View.VISIBLE) {
                view.setAlpha(0f);
                view.setVisibility(View.VISIBLE);
            }
            view.animate().alpha(1f).setStartDelay(0).setDuration(FADE_DURATION_MS).withEndAction(null).start();
        } else if (view.getVisibility() == View.VISIBLE) {
            view.animate().alpha(0f).setStartDelay(0).setDuration(FADE_DURATION_MS).withEndAction(() -> {
                view.setVisibility(View.GONE);
                view.setAlpha(1f);
            }).start();
        }
    }
}
