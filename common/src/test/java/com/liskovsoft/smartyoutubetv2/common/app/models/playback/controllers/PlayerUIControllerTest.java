package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import android.view.KeyEvent;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlayerUIControllerTest {
    @Test
    public void numberKeySeekConsumesEvent() {
        Context context = RuntimeEnvironment.getApplication();
        PlayerData playerData = PlayerData.instance(context);
        boolean wasNumberKeySeekEnabled = playerData.isNumberKeySeekEnabled();
        playerData.setNumberKeySeekEnabled(true);

        long[] seekPosition = {-1};
        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getDurationMs")) {
                        return 100_000L;
                    }
                    if (method.getName().equals("setPositionMs")) {
                        seekPosition[0] = (long) args[0];
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    return null;
                });

        try {
            TestController controller = new TestController(context, playerData, player);

            assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_3));
            assertEquals(30_000L, seekPosition[0]);
        } finally {
            playerData.setNumberKeySeekEnabled(wasNumberKeySeekEnabled);
        }
    }

    private static class TestController extends PlayerUIController {
        private final Context mContext;
        private final PlayerData mPlayerData;
        private final PlaybackView mPlayer;

        private TestController(Context context, PlayerData playerData, PlaybackView player) {
            mContext = context;
            mPlayerData = playerData;
            mPlayer = player;
        }

        @Override
        public Context getContext() {
            return mContext;
        }

        @Override
        public PlaybackView getPlayer() {
            return mPlayer;
        }

        @Override
        protected PlayerData getPlayerData() {
            return mPlayerData;
        }

        @Override
        protected <T extends PlayerEventListener> T getController(Class<T> clazz) {
            return clazz.cast(new VideoStateController() {
                @Override
                public void onSeekPositionChanged(long positionMs) {
                }
            });
        }
    }
}
