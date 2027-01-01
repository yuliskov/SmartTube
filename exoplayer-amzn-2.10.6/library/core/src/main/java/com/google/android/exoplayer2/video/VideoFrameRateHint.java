package com.google.android.exoplayer2.video;

import androidx.annotation.Nullable;

/**
 * MOD: what a {@link MediaCodecVideoRenderer} tells the display its surface plays at, with {@link
 * android.view.Surface#setFrameRate} (Android 12+): the display may then switch its refresh rate,
 * as the user's "Match content frame rate" setting allows (Android 12+), e.g. seamlessly with HDMI
 * QMS. Sent with {@link com.google.android.exoplayer2.C#MSG_SET_VIDEO_FRAME_RATE_HINT}.
 */
public final class VideoFrameRateHint {

  /**
   * Switch only if the switch is seamless. The value of {@code
   * Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS}.
   */
  public static final int CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS = 0;

  /**
   * Switch even if the screen goes blank, if the user's setting is "Always". The value of {@code
   * Surface.CHANGE_FRAME_RATE_ALWAYS}.
   */
  public static final int CHANGE_FRAME_RATE_ALWAYS = 1;

  /** The frame rate to tell, in fps. */
  public final float frameRate;

  /** {@link #CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS} or {@link #CHANGE_FRAME_RATE_ALWAYS}. */
  public final int changeFrameRateStrategy;

  private VideoFrameRateHint(float frameRate, int changeFrameRateStrategy) {
    this.frameRate = frameRate;
    this.changeFrameRateStrategy = changeFrameRateStrategy;
  }

  /**
   * A fixed rate, e.g. the refresh rate the app switched the display to itself, so the display
   * isn't taken elsewhere.
   */
  public static VideoFrameRateHint ofRate(float frameRate, int changeFrameRateStrategy) {
    if (!(frameRate > 0) || Float.isInfinite(frameRate)) {
      throw new IllegalArgumentException("frameRate: " + frameRate);
    }

    return new VideoFrameRateHint(frameRate, checkStrategy(changeFrameRateStrategy));
  }

  private static int checkStrategy(int changeFrameRateStrategy) {
    if (changeFrameRateStrategy != CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
        && changeFrameRateStrategy != CHANGE_FRAME_RATE_ALWAYS) {
      throw new IllegalArgumentException("changeFrameRateStrategy: " + changeFrameRateStrategy);
    }

    return changeFrameRateStrategy;
  }

  @Override
  public boolean equals(@Nullable Object obj) {
    if (this == obj) {
      return true;
    }
    if (!(obj instanceof VideoFrameRateHint)) {
      return false;
    }
    VideoFrameRateHint other = (VideoFrameRateHint) obj;
    return Float.compare(frameRate, other.frameRate) == 0
        && changeFrameRateStrategy == other.changeFrameRateStrategy;
  }

  @Override
  public int hashCode() {
    return 31 * Float.floatToIntBits(frameRate) + changeFrameRateStrategy;
  }

  @Override
  public String toString() {
    return "VideoFrameRateHint{frameRate="
        + frameRate
        + ", strategy="
        + (changeFrameRateStrategy == CHANGE_FRAME_RATE_ALWAYS ? "always" : "only if seamless")
        + "}";
  }
}
