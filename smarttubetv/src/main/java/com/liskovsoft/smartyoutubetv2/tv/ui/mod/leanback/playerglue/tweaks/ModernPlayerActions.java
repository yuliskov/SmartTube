package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks;

import androidx.leanback.widget.Action;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.PlaybackControlsRow;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Modern layout (see {@link ModernUi}) of the player buttons.<br/>
 * Main page: play/pause, previous, next, quality, subtitles. Every other button goes to the extended page (behind the chevron).<br/>
 * Channel, like and dislike are shown above the seek bar instead (see {@link ModernTransportRow}).
 */
final class ModernPlayerActions {
    private ModernPlayerActions() {
    }

    /**
     * Moves the buttons created by the classic code into the modern pages (order of the extended page is kept).
     * @return channel, like, dislike (for the row above the seek bar)
     */
    static Action[] arrange(ArrayObjectAdapter primary, ArrayObjectAdapter secondary, Map<Integer, Action> actions) {
        Action channel = actions.get(R.id.action_channel);
        Action like = actions.get(R.id.action_thumbs_up);
        Action dislike = actions.get(R.id.action_thumbs_down);

        List<Action> all = new ArrayList<>();
        addAll(all, primary);
        addAll(all, secondary);

        List<Action> main = new ArrayList<>();
        addOfType(main, all, PlaybackControlsRow.PlayPauseAction.class);
        addOfType(main, all, PlaybackControlsRow.SkipPreviousAction.class);
        addOfType(main, all, PlaybackControlsRow.SkipNextAction.class);
        addNotNull(main, actions.get(R.id.lb_control_high_quality));
        addNotNull(main, actions.get(R.id.lb_control_closed_captioning));

        List<Action> extended = new ArrayList<>();
        for (Action action : all) {
            if (!main.contains(action) && action != channel && action != like && action != dislike) {
                extended.add(action);
            }
        }

        primary.clear();
        primary.addAll(0, main);
        secondary.clear();
        secondary.addAll(0, extended);

        return new Action[] {channel, like, dislike};
    }

    private static void addAll(List<Action> result, ArrayObjectAdapter adapter) {
        for (int i = 0; i < adapter.size(); i++) {
            if (adapter.get(i) instanceof Action) {
                result.add((Action) adapter.get(i));
            }
        }
    }

    private static void addOfType(List<Action> result, List<Action> all, Class<?> type) {
        for (Action action : all) {
            if (type.isInstance(action)) {
                result.add(action);
                return;
            }
        }
    }

    private static void addNotNull(List<Action> result, Action action) {
        if (action != null && !result.contains(action)) {
            result.add(action);
        }
    }
}
