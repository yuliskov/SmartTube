package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.upnext;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.List;

/**
 * Videoke fork: player corner label with the next song in the playback queue, e.g. "Next: Song (+2 more)".
 */
@SuppressLint("AppCompatCustomView")
public class UpNextView extends TextView {
    private static final long REFRESH_MS = 2_000; // queue changes aren't broadcast, so poll while the player is open
    private final Runnable mRefresh = this::refresh;

    public UpNextView(Context context) {
        super(context);
    }

    public UpNextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public UpNextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mRefresh);
    }

    private void refresh() {
        String text = getUpNextText();
        setText(text);
        setVisibility(text != null ? View.VISIBLE : View.GONE);

        removeCallbacks(mRefresh);
        postDelayed(mRefresh, REFRESH_MS);
    }

    private static String getUpNextText() {
        Playlist playlist = Playlist.instance();
        Video next = playlist.getNext();

        if (next == null || next.getTitle() == null) {
            return null;
        }

        List<Video> all = playlist.getAll();
        int more = all.size() - all.indexOf(next) - 1;

        return more > 0 ? String.format("Next: %s  (+%s more)", next.getTitle(), more) : String.format("Next: %s", next.getTitle());
    }
}
