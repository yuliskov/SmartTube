package com.google.android.exoplayer2.mediacodec;

import java.util.ArrayList;
import java.util.List;

/**
 * MOD: the video decoders the players of the app's process made and haven't released, for drops and refused decoders to be told apart:
 * a device decodes only so much at once, and another player's decoder (e.g. a card preview's) takes its share till it's released.
 * E4BHS0RP: seven videos dropped 40-50 of their 60 frames a second with two players alive, and nothing told whether the other one still
 * had its decoder. Counted where they're made and released, on the players' threads: a player's release that timed out tells nothing
 * of its decoder's.
 */
public final class VideoDecoderCounts {

  /** The decoders' names. Guarded by itself. */
  private static final List<String> open = new ArrayList<>();

  private static int made;

  private VideoDecoderCounts() {}

  /** One was made. */
  /* package */ static void onMade(String name) {
    synchronized (open) {
      made++;
      open.add(name);
    }
  }

  /** One's release returned. */
  /* package */ static void onReleased(String name) {
    synchronized (open) {
      open.remove(name);
    }
  }

  /** Made since the process started. */
  public static int getMade() {
    synchronized (open) {
      return made;
    }
  }

  /** The names of the ones made and not released yet, a copy, the oldest first. */
  public static List<String> getOpen() {
    synchronized (open) {
      return new ArrayList<>(open);
    }
  }
}
