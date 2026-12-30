package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.android.exoplayer2.decoder.DecoderInputBuffer;
import org.junit.Test;

import java.nio.ByteBuffer;

public class NonReferenceAvcFrameTest {
    private static DecoderInputBuffer sample(int... bytes) {
        DecoderInputBuffer buffer = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED);
        buffer.data = ByteBuffer.allocateDirect(bytes.length + 8); // extra capacity must be ignored
        for (int b : bytes) {
            buffer.data.put((byte) b);
        }
        return buffer;
    }

    @Test
    public void nonRefSliceAfterSei() {
        // SEI (0x06), then non-IDR slice with nal_ref_idc = 0 (0x01)
        assertTrue(DebugInfoMediaCodecVideoRenderer.isNonReferenceAvcFrame(sample(0, 0, 0, 1, 0x06, 5, 0, 0, 1, 0x01, 0x9A)));
    }

    @Test
    public void refSlice() {
        // non-IDR slice with nal_ref_idc = 2 (0x41)
        assertFalse(DebugInfoMediaCodecVideoRenderer.isNonReferenceAvcFrame(sample(0, 0, 0, 1, 0x41, 0x9A)));
    }

    @Test
    public void idrSlice() {
        assertFalse(DebugInfoMediaCodecVideoRenderer.isNonReferenceAvcFrame(sample(0, 0, 1, 0x65, 0x88)));
    }

    @Test
    public void noStartCode() {
        // Length-prefixed data must not be treated as droppable
        assertFalse(DebugInfoMediaCodecVideoRenderer.isNonReferenceAvcFrame(sample(0, 0, 0, 5, 0x01, 0x9A)));
    }
}
