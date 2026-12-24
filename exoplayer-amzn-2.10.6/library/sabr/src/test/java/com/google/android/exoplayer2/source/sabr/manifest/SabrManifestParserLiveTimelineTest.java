package com.google.android.exoplayer2.source.sabr.manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.source.sabr.manifest.SegmentBase.MultiSegmentBase;
import com.google.android.exoplayer2.source.sabr.manifest.SegmentBase.SegmentTimelineElement;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.RandomAccess;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/**
 * A live stream's segments over its 48 h window: one element built per segment was ~86k per format at 2 s segments, built in the open
 * stage on the main thread ("media source" 76-461 ms on live joins: 4A6ZHHRE iWrLeJy02tk, X1VT1GQG/MN33MSW2). Made when asked for now,
 * they're the same elements, in the same order, as the list built before (see SabrManifestParser#parseSegmentTimeline).
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrManifestParserLiveTimelineTest {
    private static final long LIVE_WINDOW_MS = 48 * 60 * 60 * 1_000L;
    /**
     * Of a 23-day stream (ROboUHfPUrU, 2026-11-15): its start segment's media time, and the average segment duration of its head
     */
    private static final long START_SEGMENT_TIME_US = 1_957_547_035_080L;
    private static final int SEGMENT_DURATION_US = 4_999_839;

    @Test
    public void aLiveTimelineIsMadeWhenAskedWithTheSameElements() throws Exception {
        List<SegmentTimelineElement> timeline = timeline(new SabrManifestParser().parse(liveFormatInfo("0")));
        List<SegmentTimelineElement> built = builtTimeline(START_SEGMENT_TIME_US, SEGMENT_DURATION_US, segmentCount());

        // Not one element per segment held in a list: made when asked for, by index
        assertFalse(timeline instanceof ArrayList);
        assertTrue(timeline instanceof RandomAccess);

        assertEquals(built.size(), timeline.size());
        assertEquals(1 + segmentCount(), timeline.size());

        for (int i = 0; i < built.size(); i++) {
            assertEquals("start time of " + i, built.get(i).startTime, timeline.get(i).startTime);
            assertEquals("duration of " + i, built.get(i).duration, timeline.get(i).duration);
        }

        int last = timeline.size() - 1;
        assertEquals(START_SEGMENT_TIME_US, timeline.get(0).startTime);
        assertEquals(SEGMENT_DURATION_US, timeline.get(0).duration);
        assertEquals(START_SEGMENT_TIME_US + (long) last * SEGMENT_DURATION_US, timeline.get(last).startTime);
        assertEquals(SEGMENT_DURATION_US, timeline.get(last).duration);
        assertOutOfBounds(timeline, timeline.size());
        assertOutOfBounds(timeline, -1);
    }

    /**
     * A live answer without a length (none given): as a live stream's 0, not a NumberFormatException that failed the open
     */
    @Test
    public void aLiveStreamWithoutALengthSpansTheWindow() throws Exception {
        SabrManifest manifest = new SabrManifestParser().parse(liveFormatInfo(null));

        assertEquals(LIVE_WINDOW_MS, manifest.durationMs);
        assertEquals(1 + segmentCount(), timeline(manifest).size());
    }

    @Test
    public void aLiveStreamWithALengthThatIsntANumberSpansTheWindow() throws Exception {
        SabrManifest manifest = new SabrManifestParser().parse(liveFormatInfo(""));

        assertEquals(LIVE_WINDOW_MS, manifest.durationMs);
        assertEquals(1 + segmentCount(), timeline(manifest).size());
    }

    /**
     * Of the 48 h window, as SabrManifestParser#parseSegmentTemplate counts them
     */
    private static int segmentCount() {
        return (int) Math.ceil(LIVE_WINDOW_MS / 1_000 * 1_000_000d / SEGMENT_DURATION_US);
    }

    /**
     * As the parser built them before: one after another, each starting at the last one's end (writeLiveMediaSegmentList)
     */
    private static List<SegmentTimelineElement> builtTimeline(long elapsedTime, long duration, int segmentCount) {
        List<SegmentTimelineElement> timeline = new ArrayList<>();
        int count = 1 + segmentCount;

        for (int i = 0; i < count; i++) {
            timeline.add(new SegmentTimelineElement(elapsedTime, duration));
            elapsedTime += duration;
        }

        return timeline;
    }

    private static void assertOutOfBounds(List<SegmentTimelineElement> timeline, int index) {
        try {
            timeline.get(index);
            fail("Element " + index + " of " + timeline.size());
        } catch (IndexOutOfBoundsException expected) {
            // as a list's
        }
    }

    /**
     * Of the live audio's representation: its segment template's
     */
    private static List<SegmentTimelineElement> timeline(SabrManifest manifest) throws Exception {
        Representation representation = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0);
        Field segmentBase = Representation.MultiSegmentRepresentation.class.getDeclaredField("segmentBase");
        segmentBase.setAccessible(true);

        return ((MultiSegmentBase) segmentBase.get(representation)).segmentTimeline;
    }

    /**
     * A live stream whose head the dash info told, its audio format as TV answers it (no URL, no index range): see
     * SabrManifestParserTest#aLiveStreamsTimelineStartsAtItsStartSegment
     */
    private static MediaItemFormatInfo liveFormatInfo(String lengthSeconds) {
        MediaFormat format = mock(MediaFormat.class);
        when(format.getITag()).thenReturn("140");
        when(format.getMimeType()).thenReturn("audio/mp4; codecs=\"mp4a.40.2\"");
        when(format.getTargetDurationSec()).thenReturn(5);
        when(format.getGlobalSegmentList()).thenReturn(null); // a mock's empty list is an OTF format's
        when(format.getSegmentUrlList()).thenReturn(null);

        MediaItemFormatInfo formatInfo = mock(MediaItemFormatInfo.class);
        MediaItemFormatInfo.ClientInfo clientInfo = mock(MediaItemFormatInfo.ClientInfo.class);
        when(clientInfo.getClientName()).thenReturn("WEB");
        when(clientInfo.getClientVersion()).thenReturn("test");
        when(clientInfo.getOsName()).thenReturn("");
        when(clientInfo.getOsVersion()).thenReturn("");
        when(formatInfo.getClientInfo()).thenReturn(clientInfo);
        when(formatInfo.getLengthSeconds()).thenReturn(lengthSeconds);
        when(formatInfo.isLive()).thenReturn(true);
        when(formatInfo.getVideoId()).thenReturn("test");
        when(formatInfo.getServerAbrStreamingUrl()).thenReturn("https://media.example/videoplayback");
        when(formatInfo.getAdaptiveFormats()).thenReturn(Collections.singletonList(format));
        when(formatInfo.getStartSegmentTimeUs()).thenReturn(START_SEGMENT_TIME_US);
        when(formatInfo.getStartSegmentNum()).thenReturn(391_522);
        when(formatInfo.getSegmentDurationUs()).thenReturn(SEGMENT_DURATION_US);

        return formatInfo;
    }
}
