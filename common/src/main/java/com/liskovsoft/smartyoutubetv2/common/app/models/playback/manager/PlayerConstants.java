package com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager;

import com.google.android.exoplayer2.ui.AspectRatioFrameLayout;

public interface PlayerConstants {
    int PROTOCOL_NONE = 0;
    int PROTOCOL_DASH = 1;
    int PROTOCOL_SABR = 2;
    int PROTOCOL_HLS = 3;
    int PLAYBACK_MODE_PAUSE = 0;
    int PLAYBACK_MODE_CLOSE = 1;
    int PLAYBACK_MODE_ALL = 2;
    int PLAYBACK_MODE_ONE = 3;
    int PLAYBACK_MODE_SHUFFLE = 4;
    int PLAYBACK_MODE_LIST = 5;
    int PLAYBACK_MODE_REVERSE_LIST = 6;
    int BACKGROUND_MODE_DEFAULT = 0;
    int BACKGROUND_MODE_SOUND = 1;
    int BACKGROUND_MODE_PIP = 2;
    int BACKGROUND_MODE_PLAY_BEHIND = 3;
    int BUFFER_LOW = 3;
    int BUFFER_MEDIUM = 0;
    int BUFFER_HIGH = 1;
    int BUFFER_HIGHEST = 2;
    int BUFFER_AHEAD = 4;
    int RESIZE_MODE_DEFAULT = AspectRatioFrameLayout.RESIZE_MODE_FIT;
    int RESIZE_MODE_FIT_WIDTH = AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH;
    int RESIZE_MODE_FIT_HEIGHT = AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT;
    int RESIZE_MODE_FIT_BOTH = AspectRatioFrameLayout.RESIZE_MODE_ZOOM;
    int RESIZE_MODE_STRETCH = AspectRatioFrameLayout.RESIZE_MODE_FILL;
    float ASPECT_RATIO_DEFAULT = 0;
    float ASPECT_RATIO_1_1 = 1f;
    float ASPECT_RATIO_4_3 = 1.33f;
    float ASPECT_RATIO_5_4 = 1.25f;
    float ASPECT_RATIO_16_9 = 1.77f;
    float ASPECT_RATIO_16_10 = 1.6f;
    float ASPECT_RATIO_21_9 = 2.33f;
    float ASPECT_RATIO_64_27 = 2.37f;
    float ASPECT_RATIO_221_1 = 2.21f;
    float ASPECT_RATIO_235_1 = 2.35f;
    float ASPECT_RATIO_239_1 = 2.39f;
}
