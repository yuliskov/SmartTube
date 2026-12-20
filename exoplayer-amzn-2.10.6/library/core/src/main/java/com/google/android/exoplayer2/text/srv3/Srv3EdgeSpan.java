package com.google.android.exoplayer2.text.srv3;

import com.google.android.exoplayer2.text.CaptionStyleCompat;

/**
 * Marker span carrying SRV3 pen edge style ({@code et} / {@code ec}) metadata for {@code SubtitlePainter}.
 */
public final class Srv3EdgeSpan {

  @CaptionStyleCompat.EdgeType
  public final int edgeType;
  public final int edgeColor;

  public Srv3EdgeSpan(@CaptionStyleCompat.EdgeType int edgeType, int edgeColor) {
    this.edgeType = edgeType;
    this.edgeColor = edgeColor;
  }
}
