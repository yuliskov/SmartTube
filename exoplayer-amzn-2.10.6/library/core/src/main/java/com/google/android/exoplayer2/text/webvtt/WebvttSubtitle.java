/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.android.exoplayer2.text.webvtt;

import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import androidx.annotation.Nullable;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.text.Cue;
import com.google.android.exoplayer2.text.Subtitle;
import com.google.android.exoplayer2.text.SubtitleCues;
import com.google.android.exoplayer2.text.WordTimeSpan;
import com.google.android.exoplayer2.util.Assertions;
import com.google.android.exoplayer2.util.Util;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A representation of a WebVTT subtitle.
 */
/* package */ final class WebvttSubtitle implements Subtitle, SubtitleCues {

  private static final long MAX_CUE_LENGTH_US = 10_000_000; // NOTE: lower values may broke some videos
  private final List<WebvttCue> cues;
  private final int numCues;
  private final long[] cueTimesUs;
  private final long[] sortedCueTimesUs;

  /**
   * @param cues A list of the cues in this subtitle.
   */
  public WebvttSubtitle(List<WebvttCue> cues) {
    this.cues = cues;
    numCues = cues.size();
    cueTimesUs = new long[2 * numCues];
    for (int cueIndex = 0; cueIndex < numCues; cueIndex++) {
      WebvttCue cue = cues.get(cueIndex);
      int arrayIndex = cueIndex * 2;
      long startTime = cue.startTime;
      long endTime = cue.endTime;
      long length = endTime - startTime;
      cueTimesUs[arrayIndex] = startTime;
      // MOD: fix long lasting subs
      //cueTimesUs[arrayIndex + 1] = cue.endTime;
      cueTimesUs[arrayIndex + 1] = length <= MAX_CUE_LENGTH_US ? endTime : startTime + MAX_CUE_LENGTH_US;
    }
    sortedCueTimesUs = Arrays.copyOf(cueTimesUs, cueTimesUs.length);
    Arrays.sort(sortedCueTimesUs);
  }

  @Override
  public List<WebvttCue> getAllCues() {
    return Collections.unmodifiableList(cues);
  }

  @Override
  public int getNextEventTimeIndex(long timeUs) {
    int index = Util.binarySearchCeil(sortedCueTimesUs, timeUs, false, false);
    return index < sortedCueTimesUs.length ? index : C.INDEX_UNSET;
  }

  @Override
  public int getEventTimeCount() {
    return sortedCueTimesUs.length;
  }

  @Override
  public long getEventTime(int index) {
    Assertions.checkArgument(index >= 0);
    Assertions.checkArgument(index < sortedCueTimesUs.length);
    return sortedCueTimesUs[index];
  }

  @Override
  public List<Cue> getCues(long timeUs) {
    ArrayList<Cue> list = null;
    WebvttCue firstNormalCue = null;
    SpannableStringBuilder normalCueTextBuilder = null;
    // MOD: the cues of this time already taken
    ArrayList<WebvttCue> shownCues = null;

    for (int i = 0; i < numCues; i++) {
      if ((cueTimesUs[i * 2] <= timeUs) && (timeUs < cueTimesUs[i * 2 + 1])) {
        if (list == null) {
          list = new ArrayList<>();
          shownCues = new ArrayList<>();
        }
        WebvttCue cue = cues.get(i);
        // MOD: a cue drawn the same as one already taken is shown once. YouTube's styled captions (srv3, e.g. karaoke lyrics in
        // UyZ2OXwtpI0) have two copies of every cue in one window, one per edge effect, which its player draws over each other.
        // Their WebVTT has no edge effects: the copies are the same cue twice, which were joined below as two lines, and put one
        // above the other at the top (see StyledCaptions#place).
        if (isDrawnAsAny(cue, shownCues)) {
          continue;
        }
        shownCues.add(cue);
        if (cue.isNormalCue()) {
          // we want to merge all of the normal cues into a single cue to ensure they are drawn
          // correctly (i.e. don't overlap) and to emulate roll-up, but only if there are multiple
          // normal cues, otherwise we can just append the single normal cue
          if (firstNormalCue == null) {
            firstNormalCue = cue;
          } else if (normalCueTextBuilder == null) {
            normalCueTextBuilder = new SpannableStringBuilder();
            normalCueTextBuilder.append(firstNormalCue.text).append("\n").append(cue.text);
          } else {
            normalCueTextBuilder.append("\n").append(cue.text);
          }
        } else {
          list.add(cue);
        }
      }
    }
    if (normalCueTextBuilder != null) {
      // there were multiple normal cues, so create a new cue with all of the text
      list.add(new WebvttCue(normalCueTextBuilder));
    } else if (firstNormalCue != null) {
      // there was only a single normal cue, so just add it to the list
      list.add(firstNormalCue);
    }

    if (list != null) {
      return list;
    } else {
      return Collections.emptyList();
    }
  }

  // MOD: see getCues
  private static boolean isDrawnAsAny(WebvttCue cue, List<WebvttCue> others) {
    for (int i = 0; i < others.size(); i++) {
      if (isDrawnAs(cue, others.get(i))) {
        return true;
      }
    }
    return false;
  }

  /**
   * MOD: in the same place, with the same text in the same styles. The times of its words aren't drawn (see WordTimeSpan).
   */
  private static boolean isDrawnAs(Cue cue, Cue other) {
    if (cue.textAlignment != other.textAlignment
        || cue.line != other.line
        || cue.lineType != other.lineType
        || cue.lineAnchor != other.lineAnchor
        || cue.position != other.position
        || cue.positionAnchor != other.positionAnchor
        || cue.size != other.size
        || cue.textSizeType != other.textSizeType
        || cue.textSize != other.textSize
        || cue.windowColorSet != other.windowColorSet
        || cue.windowColor != other.windowColor
        || cue.bitmap != other.bitmap
        || cue.bitmapHeight != other.bitmapHeight
        || !TextUtils.equals(cue.text, other.text)) {
      return false;
    }
    List<String> styles = getDrawnStyles(cue.text);
    return styles != null && styles.equals(getDrawnStyles(other.text));
  }

  /**
   * MOD: each style over the text as it's drawn (with its whole color, its alpha too), in order. Null for a span not told apart
   * from another of its kind.
   */
  @Nullable
  private static List<String> getDrawnStyles(@Nullable CharSequence text) {
    if (!(text instanceof Spanned)) {
      return Collections.emptyList();
    }
    Spanned spanned = (Spanned) text;
    Object[] spans = spanned.getSpans(0, spanned.length(), Object.class);
    List<String> styles = new ArrayList<>(spans.length);
    for (Object span : spans) {
      Class<?> type = span.getClass();
      String value;
      if (type == WordTimeSpan.class) {
        continue;
      } else if (type == ForegroundColorSpan.class) {
        value = Integer.toHexString(((ForegroundColorSpan) span).getForegroundColor());
      } else if (type == BackgroundColorSpan.class) {
        value = Integer.toHexString(((BackgroundColorSpan) span).getBackgroundColor());
      } else if (type == StyleSpan.class) {
        value = String.valueOf(((StyleSpan) span).getStyle());
      } else if (type == TypefaceSpan.class) {
        value = ((TypefaceSpan) span).getFamily();
      } else if (type == AbsoluteSizeSpan.class) {
        value = ((AbsoluteSizeSpan) span).getSize() + (((AbsoluteSizeSpan) span).getDip() ? "dip" : "px");
      } else if (type == RelativeSizeSpan.class) {
        value = String.valueOf(((RelativeSizeSpan) span).getSizeChange());
      } else if (type == UnderlineSpan.class || type == StrikethroughSpan.class) {
        value = "";
      } else {
        return null;
      }
      styles.add(type.getSimpleName() + " " + value + " " + spanned.getSpanStart(span) + "-" + spanned.getSpanEnd(span));
    }
    Collections.sort(styles);
    return styles;
  }

}
