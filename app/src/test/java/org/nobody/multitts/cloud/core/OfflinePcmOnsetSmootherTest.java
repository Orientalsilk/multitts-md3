package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class OfflinePcmOnsetSmootherTest {

    @Test
    public void fallbackSampleRateStillUsesSixteenKilohertzDefaults() {
        OfflinePcmOnsetSmoother low = new OfflinePcmOnsetSmoother(1);
        OfflinePcmOnsetSmoother high = new OfflinePcmOnsetSmoother(192000);
        assertArrayEquals(new byte[320], low.takeLeadInBytes());
        assertArrayEquals(new byte[320], high.takeLeadInBytes());
        assertNull(low.takeLeadInBytes());
    }

    @Test
    public void customSampleRateScalesLeadAndFadeLength() {
        OfflinePcmOnsetSmoother s = new OfflinePcmOnsetSmoother(8000);
        byte[] lead = s.takeLeadInBytes();
        assertNotNull(lead);
        assertEquals(160, lead.length);

        byte[] pcm = new byte[400];
        for (int i = 0; i < pcm.length; i += 2) {
            pcm[i] = 0x00;
            pcm[i + 1] = 0x40;
        }
        byte[] out = s.applyFadeIn(pcm, 0, pcm.length);
        assertNotNull(out);
        assertEquals(0, out[1]);
    }

    @Test
    public void invalidRangesPassThrough() {
        OfflinePcmOnsetSmoother s = new OfflinePcmOnsetSmoother(16000);
        assertNull(s.applyFadeIn(null, 0, 10));
        assertNull(s.applyFadeIn(new byte[4], 0, 0));
        assertNull(s.applyFadeIn(new byte[4], -1, 2));
        assertNull(s.applyFadeIn(new byte[4], 3, 2));
    }
}
