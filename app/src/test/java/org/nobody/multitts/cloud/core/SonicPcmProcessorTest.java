package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

public class SonicPcmProcessorTest {

    private static byte[] sinePcm(int sampleRate, int samples) {
        ByteBuffer buf = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples; i++) {
            double v = Math.sin(2 * Math.PI * 440 * i / sampleRate);
            buf.putShort((short) Math.round(v * 8000));
        }
        return buf.array();
    }

    @Test
    public void identityZoneDetectionUsesThreePercentDeadband() {
        assertTrue(SonicPcmProcessor.isSpeedIdentity(1.0f));
        assertTrue(SonicPcmProcessor.isSpeedIdentity(1.029f));
        assertFalse(SonicPcmProcessor.isSpeedIdentity(1.031f));
        assertTrue(SonicPcmProcessor.isPitchIdentity(0.971f));
        assertFalse(SonicPcmProcessor.isPitchIdentity(0.969f));
        assertTrue(SonicPcmProcessor.isIdentity(1.02f, 0.98f));
        assertFalse(SonicPcmProcessor.isIdentity(1.0f, 1.2f));
    }

    @Test
    public void identityFlushPassesFullPcmThrough() {
        SonicPcmProcessor p = new SonicPcmProcessor(24000, 1.0f, 1.0f);
        byte[] pcm = sinePcm(24000, 240);
        byte[] out = p.processBytes(pcm, 0, pcm.length, true);
        assertArrayEquals(pcm, out);
    }

    @Test
    public void oddTailByteIsCarriedAcrossChunksAndFlushDrains() {
        byte[] pcm = sinePcm(24000, 120);
        SonicPcmProcessor streamed = new SonicPcmProcessor(24000, 1.0f, 1.0f);
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        int[] cuts = {0, 3, 7, 18, 51, 100, 199, pcm.length};
        for (int i = 0; i + 1 < cuts.length; i++) {
            int off = cuts[i];
            int len = cuts[i + 1] - off;
            byte[] chunk = streamed.processBytes(pcm, off, len, i + 1 == cuts.length - 1);
            joined.write(chunk, 0, chunk.length);
        }
        assertArrayEquals(pcm, joined.toByteArray());

        SonicPcmProcessor empty = new SonicPcmProcessor(24000, 1.0f, 1.0f);
        assertEquals(0, empty.processBytes(null, 0, 10, false).length);
        assertEquals(0, empty.processBytes(pcm, -1, 4, false).length);
        assertEquals(0, empty.processBytes(pcm, 0, pcm.length + 4, false).length);
    }

    @Test
    public void speedAndPitchProduceDecodableEvenLengthPcmWithoutExceedingOutputBudget() {
        int rate = 24000;
        byte[] pcm = sinePcm(rate, 12000);
        SonicPcmProcessor fastHigh = new SonicPcmProcessor(rate, 1.25f, 1.15f);
        byte[] out = fastHigh.processBytes(pcm, 0, pcm.length, true);
        assertTrue(out.length > 0);
        assertEquals(0, out.length & 1);
        assertTrue("speed 1.25 should shorten output: " + out.length, out.length < pcm.length);

        SonicPcmProcessor slowLow = new SonicPcmProcessor(rate, 0.8f, 0.9f);
        byte[] stretched = slowLow.processBytes(pcm, 0, pcm.length, true);
        assertTrue("speed 0.8 should lengthen output: " + stretched.length, stretched.length > pcm.length);
        assertEquals(0, stretched.length & 1);
    }
}
