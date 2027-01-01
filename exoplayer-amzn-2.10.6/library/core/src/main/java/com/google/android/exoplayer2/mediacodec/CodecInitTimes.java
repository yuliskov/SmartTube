package com.google.android.exoplayer2.mediacodec;

import androidx.annotation.Nullable;
import com.google.android.exoplayer2.C;

/**
 * MOD: the last decoder init of each track type, split into its three calls (see MediaCodecRenderer#initCodec). The init took 97-320
 * ms or 560-910 ms in runs on the same box (Q9Z128AF: 40 of 77 starts over 560 ms, up to 1915 ms), and its one figure didn't say
 * which call waited: the codec's creation, its configuration (e.g. buffers allocated on a 1.4 GB box) or its start. Written on the
 * playback thread at each init, read rarely.
 */
public final class CodecInitTimes {

  /** By track type, {@link C#TRACK_TYPE_DEFAULT} to {@link C#TRACK_TYPE_NONE}: {createMs, configureMs, startMs}, null for none. */
  private static final long[][] lastTimes = new long[C.TRACK_TYPE_NONE + 1][];

  private CodecInitTimes() {}

  /**
   * Of the last codec init of the track type that succeeded.
   *
   * @param trackType e.g. {@link C#TRACK_TYPE_VIDEO}.
   * @return {createMs, configureMs, startMs}, a copy; null when none was made, or for a track type with no codec.
   */
  @Nullable
  public static long[] last(int trackType) {
    if (!isKept(trackType)) {
      return null;
    }

    synchronized (lastTimes) {
      long[] times = lastTimes[trackType];
      return times != null ? times.clone() : null;
    }
  }

  /** A codec of the track type was created, configured and started, in this many ms each. */
  /* package */ static void onInit(int trackType, long createMs, long configureMs, long startMs) {
    if (!isKept(trackType)) {
      return;
    }

    synchronized (lastTimes) {
      lastTimes[trackType] = new long[] {createMs, configureMs, startMs};
    }
  }

  private static boolean isKept(int trackType) {
    return trackType >= 0 && trackType < lastTimes.length;
  }
}
