package com.google.android.exoplayer2.text.srv3;

import android.graphics.Color;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;

/**
 * Hides text completely (including any drop shadow or background) while preserving layout metrics
 * for word-by-word / karaoke SRV3 reveals and {@code fo="0"} invisible spacer spans.
 */
public final class Srv3InvisibleSpan extends CharacterStyle implements UpdateAppearance {

  @Override
  public void updateDrawState(TextPaint ds) {
    ds.setColor(Color.TRANSPARENT);
    ds.bgColor = Color.TRANSPARENT;
    ds.clearShadowLayer();
  }
}
