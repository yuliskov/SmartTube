package com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Application;
import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import androidx.leanback.widget.PlaybackSeekDataProvider;
import androidx.leanback.widget.PlaybackSeekUi;

import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class SeekOrderTest {
    private final PlaybackSeekDataProvider.ResultCallback[] pending = new PlaybackSeekDataProvider.ResultCallback[2];

    private PlaybackTransportRowPresenter.ViewHolder seek() {
        Application app = RuntimeEnvironment.getApplication();
        app.setTheme(R.style.App_Theme_Leanback_Player);
        GlobalPreferences.instance(app);
        PlaybackTransportRowPresenter presenter = new PlaybackTransportRowPresenter();
        View root = LayoutInflater.from(app).inflate(R.layout.lb_playback_transport_controls_row, new FrameLayout(app), false);
        PlaybackTransportRowPresenter.ViewHolder holder = presenter.new ViewHolder(root, null);
        holder.mThumbsBar.setNumberOfThumbs(1);
        holder.mInSeek = true;
        holder.mSeekClient = new PlaybackSeekUi.Client() {};
        holder.mPositionsLength = pending.length;
        holder.mSeekDataProvider = new PlaybackSeekDataProvider() {
            @Override
            public void getThumbnail(int index, ResultCallback callback) {
                pending[index] = callback;
            }
        };

        holder.updateThumbsInSeek(0, false);
        holder.updateThumbsInSeek(1, true);
        return holder;
    }

    @Test
    public void aCancelledSeekIgnoresPendingPreviews() {
        PlaybackTransportRowPresenter.ViewHolder holder = seek();
        holder.stopSeek(true);
        pending[1].onThumbnailLoaded(Bitmap.createBitmap(5, 5, Bitmap.Config.ARGB_8888), 1);
        assertNull(holder.mThumbsBar.getThumbBitmap(0));
    }

    @Test
    public void anOlderPreviewCannotReplaceTheLastOneAfterKeyUp() {
        PlaybackTransportRowPresenter.ViewHolder holder = seek();
        holder.stopSeek(false);

        Bitmap current = Bitmap.createBitmap(5, 5, Bitmap.Config.ARGB_8888);
        Bitmap older = Bitmap.createBitmap(5, 5, Bitmap.Config.ARGB_8888);
        pending[1].onThumbnailLoaded(current, 1);
        assertSame(current, holder.mThumbsBar.getThumbBitmap(0));
        pending[0].onThumbnailLoaded(older, 0);
        assertSame(current, holder.mThumbsBar.getThumbBitmap(0));
    }
}
