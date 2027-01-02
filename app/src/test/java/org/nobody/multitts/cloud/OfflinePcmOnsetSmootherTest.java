package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.OfflinePcmOnsetSmoother;
import org.junit.Test;


import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** fix107：小米离线首包防咔哒平滑器（10ms 零静音 + 24ms 升余弦淡入）。 */
public class OfflinePcmOnsetSmootherTest {

    private static short sampleAt(byte[] pcm, int index) {
        int lo = pcm[index * 2] & 0xFF;
        int hi = pcm[index * 2 + 1];
        return (short) (lo | (hi << 8));
    }

    @Test
    public void leadIsTenMsOfSilenceEmittedOnlyOnce() {
        OfflinePcmOnsetSmoother s = new OfflinePcmOnsetSmoother(16000);
        byte[] lead = s.takeLeadInBytes();
        assertNotNull(lead);
        assertEquals(320, lead.length); // 10ms * 16000Hz * 2 bytes
        assertArrayEquals(new byte[320], lead);
        assertNull(s.takeLeadInBytes());

        OfflinePcmOnsetSmoother fallback = new OfflinePcmOnsetSmoother(0);
        assertEquals(320, fallback.takeLeadInBytes().length);
    }

    @Test
    public void fadeInStartsAtZeroAndNeverAmplifiesBeyondOriginal() {
        OfflinePcmOnsetSmoother s = new OfflinePcmOnsetSmoother(16000);
        s.takeLeadInBytes();
        int n = 420; // 超过 24ms（384 samples），覆盖淡入结束后的原样透传
        byte[] pcm = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            pcm[i * 2] = 0x00;
            pcm[i * 2 + 1] = 0x40; // 16384
        }
        byte[] out = s.applyFadeIn(pcm, 0, pcm.length);
        assertNotNull(out);
        assertEquals(0, sampleAt(out, 0));
        assertTrue("淡入中段应已抬起", sampleAt(out, 32) > 0);
        short prev = 0;
        for (int i = 0; i < 384; i++) {
            short v = sampleAt(out, i);
            assertTrue("constant input should not overshoot", v >= prev && v <= 16384);
            prev = v;
        }
        // 淡入结束后一个采样都不改
        for (int i = 384; i < n; i++) {
            assertEquals(sampleAt(pcm, i), sampleAt(out, i));
        }
        // 后续 chunk 直接零拷贝透传
        assertNull(s.applyFadeIn(pcm, 0, pcm.length));
    }

    @Test
    public void fadeRespectsOffsetAndPreservesOddTailByte() {
        OfflinePcmOnsetSmoother s = new OfflinePcmOnsetSmoother(16000);
        s.takeLeadInBytes();
        byte[] chunk = new byte[]{0x11, 0x00, 0x7F, (byte) 0xFF, 0x7F, 0x7F, 0x7F};
        byte[] out = s.applyFadeIn(chunk, 1, 5); // 2 samples（正数）+ 1 odd tail byte
        assertNotNull(out);
        assertEquals(5, out.length);
        assertEquals(0, sampleAt(out, 0)); // first sample zeroed
        assertTrue(sampleAt(out, 1) > 0);
        assertEquals(chunk[5], out[4]); // odd tail byte carried verbatim
    }
}
