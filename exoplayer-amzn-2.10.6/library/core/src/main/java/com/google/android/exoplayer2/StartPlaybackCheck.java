package com.google.android.exoplayer2;

import android.os.SystemClock;
import androidx.annotation.Nullable;
import java.util.Locale;

/**
 * MOD: the player's last check of whether to start playing while it buffered (see
 * ExoPlayerImplInternal#shouldTransitionToReadyState): what held a start whose first frame was up.
 * Two starts with their first frame up, no renderer said not ready, went READY 2.7-2.8 s later,
 * only once loading stopped at its cap (AX3FKJJ1 12-06 07:27:05 and 08:12:01; RFH1606Q
 * mJMDps9ubhE): the load control's shouldStartPlayback kept saying no, and nothing told what it was
 * given. Written on the playback thread at each check (about a hundred a second while it buffers),
 * read rarely: a few fields, the text made only when asked for.
 */
public final class StartPlaybackCheck {

  // Of the check under way (see #onCheckStarted), on the playback thread
  private static long pendingPlayoutBufferedUs = C.TIME_UNSET;
  private static long pendingNeededUs = C.TIME_UNSET;
  private static boolean pendingRebuffering;

  // The player was ready, and isn't anymore (see #onNotReadyAnymore), on the playback thread
  private static long stoppedAtMs;
  private static int stoppedTrackTypes;

  // Since when it plays, 0 while it doesn't: written on the playback thread, read by the main one
  private static volatile long playingSinceMs;

  // The last check, published whole under the class's lock (see #onChecked)
  private static long checkedAtMs;
  private static long bufferedUs;
  private static long playoutBufferedUs;
  private static long neededUs;
  private static boolean isLoading;
  private static int notReadyTrackTypes;
  private static boolean canStart;
  // Of a check after the player was ready: how long before it, and the track types of the renderers that weren't ready then
  private static long readyBeforeMs = C.TIME_UNSET;
  private static int readyBeforeTrackTypes;

  private StartPlaybackCheck() {}

  /**
   * The last check while the player buffered: e.g. "no start: buffered 1.20 s of 2.50 s needed,
   * loading, not ready: video, 0.3 s ago". Null when none was made since the player was last
   * prepared.
   *
   * <p>After a rebuffer, whose needed duration is another one: "no start: buffered 4.00 s of 5.00 s
   * needed, loading, was ready till 0.41 s before (not ready then: video), 0.3 s ago". Eight starts
   * of SMG0N4J2 and AX75NC4R needed the rebuffer's 5 s, and nothing told that they had been ready,
   * nor what stopped being.
   */
  @Nullable
  public static synchronized String describe() {
    if (checkedAtMs == 0) {
      return null;
    }

    StringBuilder text = new StringBuilder(canStart ? "start" : "no start");
    text.append(": buffered ").append(formatSeconds(bufferedUs));

    if (neededUs != C.TIME_UNSET) {
      // As the load control saw it: at a speed other than 1, the playout time
      if (playoutBufferedUs != C.TIME_UNSET && playoutBufferedUs != bufferedUs) {
        text.append(" (").append(formatSeconds(playoutBufferedUs)).append(" at its speed)");
      }

      text.append(" of ").append(formatSeconds(neededUs)).append(" needed");
    } else {
      text.append(", load control not asked");
    }

    text.append(isLoading ? ", loading" : ", not loading");

    if (notReadyTrackTypes != 0) {
      text.append(", not ready: ").append(describeTrackTypes(notReadyTrackTypes));
    }

    if (readyBeforeMs != C.TIME_UNSET) {
      text.append(", was ready till ").append(formatSeconds(readyBeforeMs * 1000)).append(" before");

      if (readyBeforeTrackTypes != 0) {
        text.append(" (not ready then: ").append(describeTrackTypes(readyBeforeTrackTypes)).append(')');
      }
    }

    text.append(", ")
        .append(formatSeconds((SystemClock.elapsedRealtime() - checkedAtMs) * 1000))
        .append(" ago");

    return text.toString();
  }

  /** A new source: its checks are told from now on. */
  /* package */ static synchronized void clear() {
    checkedAtMs = 0;
    stoppedAtMs = 0;
    pendingPlayoutBufferedUs = C.TIME_UNSET;
    pendingNeededUs = C.TIME_UNSET;
  }

  /**
   * The renderers were started, the player ready and to play, or stopped.
   *
   * @param isPlaying whether they were started.
   */
  /* package */ static void onPlaying(boolean isPlaying) {
    playingSinceMs = isPlaying ? Math.max(1, SystemClock.elapsedRealtime()) : 0;
  }

  /**
   * Since when the player plays (elapsed realtime), as the playback thread has it: its listeners are
   * told on the main thread, which may be busy for a second and more (6AMXMC39 3kgbzavVRiY). -1 while
   * it doesn't play.
   */
  public static long getPlayingSinceMs() {
    long sinceMs = playingSinceMs;
    return sinceMs > 0 ? sinceMs : -1;
  }

  /**
   * The player was ready, and one of its renderers isn't anymore: it buffers again.
   *
   * @param notReadyTrackTypes the track types of the renderers not ready, as bits (see
   *     #trackTypeBit).
   */
  /* package */ static void onNotReadyAnymore(int notReadyTrackTypes) {
    stoppedAtMs = Math.max(1, SystemClock.elapsedRealtime());
    stoppedTrackTypes = notReadyTrackTypes;
  }

  /**
   * Before the player checks whether to start: the load control may not be asked.
   *
   * @param isRebuffering whether it buffers since it was ready (see #onNotReadyAnymore), not since a
   *     start or a seek.
   */
  /* package */ static void onCheckStarted(boolean isRebuffering) {
    pendingPlayoutBufferedUs = C.TIME_UNSET;
    pendingNeededUs = C.TIME_UNSET;
    pendingRebuffering = isRebuffering;
  }

  /**
   * The load control was asked (see DefaultLoadControl#shouldStartPlayback). Told again by a load
   * control that wraps it and needs another duration (the app's, for a live stream's start): the
   * last one told is the check's.
   *
   * @param playoutBufferedUs the buffered duration at the playback speed.
   * @param neededUs the duration it needs to start.
   */
  public static void onLoadControl(long playoutBufferedUs, long neededUs) {
    pendingPlayoutBufferedUs = playoutBufferedUs;
    pendingNeededUs = neededUs;
  }

  /**
   * The player checked.
   *
   * @param bufferedUs the buffered duration.
   * @param isLoading whether the source was loading.
   * @param notReadyTrackTypes the track types of the renderers not ready, as bits (see
   *     #trackTypeBit).
   * @param canStart whether it starts.
   */
  /* package */ static synchronized void onChecked(
      long bufferedUs, boolean isLoading, int notReadyTrackTypes, boolean canStart) {
    StartPlaybackCheck.checkedAtMs = Math.max(1, SystemClock.elapsedRealtime());
    StartPlaybackCheck.bufferedUs = bufferedUs;
    StartPlaybackCheck.playoutBufferedUs = pendingPlayoutBufferedUs;
    StartPlaybackCheck.neededUs = pendingNeededUs;
    StartPlaybackCheck.isLoading = isLoading;
    StartPlaybackCheck.notReadyTrackTypes = notReadyTrackTypes;
    StartPlaybackCheck.canStart = canStart;
    boolean wasReady = pendingRebuffering && stoppedAtMs > 0;
    readyBeforeMs = wasReady ? checkedAtMs - stoppedAtMs : C.TIME_UNSET;
    readyBeforeTrackTypes = wasReady ? stoppedTrackTypes : 0;
  }

  /** The bit of a renderer's track type in #onChecked's notReadyTrackTypes: 0 for a custom one. */
  /* package */ static int trackTypeBit(int trackType) {
    return trackType >= 0 && trackType < 31 ? 1 << trackType : 0;
  }

  private static String describeTrackTypes(int trackTypes) {
    StringBuilder text = new StringBuilder();

    for (int trackType = 0; trackType < 31; trackType++) {
      if ((trackTypes & (1 << trackType)) == 0) {
        continue;
      }

      if (text.length() > 0) {
        text.append(' ');
      }

      text.append(describeTrackType(trackType));
    }

    return text.toString();
  }

  private static String describeTrackType(int trackType) {
    switch (trackType) {
      case C.TRACK_TYPE_AUDIO:
        return "audio";
      case C.TRACK_TYPE_VIDEO:
        return "video";
      case C.TRACK_TYPE_TEXT:
        return "text";
      case C.TRACK_TYPE_METADATA:
        return "metadata";
      default:
        return String.valueOf(trackType);
    }
  }

  private static String formatSeconds(long us) {
    return String.format(Locale.US, "%.2f s", us / 1_000_000f);
  }
}
