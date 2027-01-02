package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Mpc1PcmCodecTest {

    @Test
    public void headerRoundTripsSampleRateAndPcmPayload() {
        byte[] pcm = new byte[]{1, 2, 3, 4};
        byte[] wrapped = Mpc1PcmCodec.wrap(24000, pcm);
        assertNotNull(wrapped);
        assertEquals(12, wrapped.length);
        assertEquals('M', wrapped[0]);
        assertEquals('P', wrapped[1]);
        assertEquals('C', wrapped[2]);
        assertEquals('1', wrapped[3]);
        assertEquals(0x00, wrapped[4]);
        assertEquals(0x00, wrapped[5]);
        assertEquals(0x5D, wrapped[6]); // 24000 = 0x5DC0
        assertEquals((byte) 0xC0, wrapped[7]);
        assertTrue(Mpc1PcmCodec.isWrapped(wrapped));

        Mpc1PcmCodec.Decoded d = Mpc1PcmCodec.decode(wrapped);
        assertNotNull(d);
        assertEquals(24000, d.sampleRate);
        assertArrayEquals(pcm, d.pcm);
    }

    @Test
    public void rejectsInvalidRatesEmptyPayloadAndOversize() {
        assertNull(Mpc1PcmCodec.wrap(7999, new byte[]{1}));
        assertNull(Mpc1PcmCodec.wrap(96001, new byte[]{1}));
        assertNull(Mpc1PcmCodec.wrap(24000, null));
        assertNull(Mpc1PcmCodec.wrap(24000, new byte[0]));
        assertNull(Mpc1PcmCodec.wrap(24000, new byte[Mpc1PcmCodec.MAX_NATIVE_ENTRY_BYTES - 7]));
        assertNotNull(Mpc1PcmCodec.wrap(24000, new byte[Mpc1PcmCodec.MAX_NATIVE_ENTRY_BYTES - 8]));
    }

    @Test
    public void decodeRejectsBadMagicShortInputBadRateAndOddHeaderOnly() {
        assertNull(Mpc1PcmCodec.decode(null));
        assertNull(Mpc1PcmCodec.decode(new byte[0]));
        assertNull(Mpc1PcmCodec.decode(new byte[]{'M', 'P', 'C', '1', 0, 0, 0, 1})); // header only
        byte[] badMagic = new byte[]{'X', 'P', 'C', '1', 0, 0, 0x5D, (byte) 0xC0, 1, 2};
        assertNull(Mpc1PcmCodec.decode(badMagic));
        assertFalse(Mpc1PcmCodec.isWrapped(badMagic));
        byte[] badRate = new byte[]{'M', 'P', 'C', '1', 0, 0, 0, 1, 1, 2};
        assertNull(Mpc1PcmCodec.decode(badRate));
        byte[] tooLong = new byte[Mpc1PcmCodec.MAX_NATIVE_ENTRY_BYTES + 1];
        assertFalse(Mpc1PcmCodec.isWrapped(tooLong));
    }
}
