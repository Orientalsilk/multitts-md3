package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PcmCaptureBufferTest {

    @Test
    public void appendsSlicesDiscardsAndWrapsEvenPcm() {
        PcmCaptureBuffer buffer = new PcmCaptureBuffer(16);
        assertTrue(buffer.append(new byte[] {9, 9, 1, 2, 3}, 2, 3));
        assertTrue(buffer.append(new byte[] {4, 5}, 0, 2));
        assertEquals(5L, buffer.size());
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5}, buffer.toByteArray());

        byte[] wrapped = buffer.toNativeWrapped(16000);
        assertNotNull(wrapped);
        assertEquals(8 + 4, wrapped.length);
        assertArrayEquals(new byte[] {'M', 'P', 'C', '1', 0, 0, 0x3E, (byte) 0x80},
                new byte[] {wrapped[0], wrapped[1], wrapped[2], wrapped[3],
                        wrapped[4], wrapped[5], wrapped[6], wrapped[7]});
        assertArrayEquals(new byte[] {1, 2, 3, 4},
                new byte[] {wrapped[8], wrapped[9], wrapped[10], wrapped[11]});
    }

    @Test
    public void rejectsInvalidRangesAndMarksOverflowPermanentlyUntilDiscard() {
        PcmCaptureBuffer buffer = new PcmCaptureBuffer(4);
        assertFalse(buffer.append(null, 0, 1));
        assertFalse(buffer.append(new byte[] {1, 2}, 0, 0));
        assertFalse(buffer.append(new byte[] {1, 2}, -1, 1));
        assertFalse(buffer.append(new byte[] {1, 2}, 1, 2));
        assertTrue(buffer.append(new byte[] {1, 2, 3, 4}, 0, 4));
        assertFalse(buffer.append(new byte[] {5}, 0, 1));
        assertTrue(buffer.isOverflowed());
        assertNull(buffer.toNativeWrapped(24000));
        assertFalse(buffer.append(new byte[] {6}, 0, 1));

        buffer.discard();
        assertEquals(0L, buffer.size());
        assertFalse(buffer.isOverflowed());
        assertArrayEquals(new byte[0], buffer.toByteArray());
        assertTrue(buffer.append(new byte[] {7, 8}, 0, 2));
    }

    @Test
    public void wrappedRejectsBadRateEmptyOrOversizePayload() {
        assertNull(new PcmCaptureBuffer(16).toNativeWrapped(16000));

        PcmCaptureBuffer oneByte = new PcmCaptureBuffer(16);
        assertTrue(oneByte.append(new byte[] {1}, 0, 1));
        assertNull(oneByte.toNativeWrapped(16000));

        PcmCaptureBuffer buffer = new PcmCaptureBuffer(16);
        assertTrue(buffer.append(new byte[] {1, 2}, 0, 2));
        assertNull(buffer.toNativeWrapped(7999));
        assertNull(buffer.toNativeWrapped(96001));
        assertNotNull(buffer.toNativeWrapped(8000));
        assertNotNull(buffer.toNativeWrapped(96000));
    }
}
