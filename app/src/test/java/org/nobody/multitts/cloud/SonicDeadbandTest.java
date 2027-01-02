package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.SonicPcmProcessor;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix55：Sonic 语速与音高各自应用 3% 死区，互不牵连。 */
public class SonicDeadbandTest {

    @Test
    public void deadbandIsThreePercentAndIndependent() {
        assertTrue(SonicPcmProcessor.isIdentity(1.0f, 1.0f));
        assertTrue(SonicPcmProcessor.isIdentity(1.02f, 0.98f));
        assertFalse(SonicPcmProcessor.isIdentity(1.02f, 1.10f));
        assertFalse(SonicPcmProcessor.isIdentity(1.10f, 1.02f));
        assertTrue(SonicPcmProcessor.isSpeedIdentity(1.02f));
        assertFalse(SonicPcmProcessor.isSpeedIdentity(1.05f));
        assertTrue(SonicPcmProcessor.isPitchIdentity(1.02f));
        assertFalse(SonicPcmProcessor.isPitchIdentity(1.05f));
    }

    @Test
    public void smallDimensionIsNormalizedInsteadOfDraggedIntoOtherDimension() {
        int rate = 24000;
        byte[] pcm = new byte[4800];
        for (int i = 0; i < 2400; i++) {
            short value = (short) (Math.sin(2.0 * Math.PI * 220.0 * i / rate) * 9000.0);
            pcm[i * 2] = (byte) (value & 0xFF);
            pcm[i * 2 + 1] = (byte) ((value >>> 8) & 0xFF);
        }
        byte[] pitchOnly = new SonicPcmProcessor(rate, 1.0f, 1.10f).processBytes(pcm, 0, pcm.length, true);
        byte[] smallSpeedPlusPitch = new SonicPcmProcessor(rate, 1.02f, 1.10f).processBytes(pcm, 0, pcm.length, true);
        assertArrayEquals("2% 语速不能随音高一起进入 Sonic", pitchOnly, smallSpeedPlusPitch);

        byte[] speedOnly = new SonicPcmProcessor(rate, 1.10f, 1.0f).processBytes(pcm, 0, pcm.length, true);
        byte[] speedPlusSmallPitch = new SonicPcmProcessor(rate, 1.10f, 1.02f).processBytes(pcm, 0, pcm.length, true);
        assertArrayEquals("2% 音高不能随语速一起进入 Sonic", speedOnly, speedPlusSmallPitch);
    }
}