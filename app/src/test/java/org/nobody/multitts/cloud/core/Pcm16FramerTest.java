package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Pcm16FramerTest {

    private static byte[] tone(int samples, int value) {
        byte[] out = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            out[i * 2] = (byte) (value & 0xFF);
            out[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return out;
    }

    @Test
    public void carriesOddByteAndDropsLeadingSilence() {
        Pcm16Framer framer = new Pcm16Framer(16000, 16000);
        final int[] chunks = {0};
        final int[] firstCalls = {0};
        Pcm16Framer.Output out = new Pcm16Framer.Output() {
            @Override public void onFirstChunk(int targetRate) { firstCalls[0]++; }
            @Override public void onPcm(byte[] pcm, int offset, int length) { chunks[0]++; }
        };
        byte[] silence = tone(500, 0);
        framer.push(silence, 0, silence.length, out);
        assertFalse(framer.hasSentAny());
        assertEquals(0, firstCalls[0]);

        byte[] loud = tone(500, 3000);
        framer.push(loud, 0, loud.length - 1, out);
        framer.push(new byte[] {loud[loud.length - 1]}, 0, 1, out);
        assertTrue(framer.hasSentAny());
        assertEquals(1, firstCalls[0]);
        assertTrue(chunks[0] > 0);
        assertTrue(framer.finish(out));
    }

    @Test
    public void resamplesContinuouslyAndPreservesDuration() {
        Pcm16Framer framer = new Pcm16Framer(44100, 24000);
        final int[] totalBytes = {0};
        final int[] callbacks = {0};
        Pcm16Framer.Output out = new Pcm16Framer.Output() {
            @Override public void onFirstChunk(int targetRate) { assertEquals(24000, targetRate); }
            @Override public void onPcm(byte[] pcm, int offset, int length) {
                callbacks[0]++;
                totalBytes[0] += length;
            }
        };
        byte[] src = tone(4410, 2000);
        for (int i = 0; i < src.length; i += 101) {
            framer.push(src, i, Math.min(101, src.length - i), out);
        }
        framer.finish(out);
        assertTrue(callbacks[0] > 1);
        int expected = 2400 * 2;
        assertTrue(Math.abs(totalBytes[0] - expected) < 64);
    }

    @Test
    public void trimsLeadingAndTrailingSilenceAndCompressesInternalGaps() {
        byte[] tenMsSilence = new byte[320];
        byte[] tenMsLoud = tone(160, 1000);
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < 20; i++) all.write(tenMsSilence, 0, tenMsSilence.length);
        all.write(tenMsLoud, 0, tenMsLoud.length);
        for (int i = 0; i < 20; i++) all.write(tenMsSilence, 0, tenMsSilence.length);
        all.write(tenMsLoud, 0, tenMsLoud.length);
        for (int i = 0; i < 20; i++) all.write(tenMsSilence, 0, tenMsSilence.length);

        byte[] original = all.toByteArray();
        byte[] trimmed = Pcm16Framer.trimAndCompressSilencePcm16Mono(original, 16000);
        assertTrue(trimmed.length < original.length);
        assertEquals(0, trimmed.length & 1);
    }

    @Test
    public void detectsSilenceAndFadesEdgesInPlace() {
        assertTrue(Pcm16Framer.isAllZeroPcm16(null));
        assertTrue(Pcm16Framer.isAllZeroPcm16(new byte[] {1}));
        assertTrue(Pcm16Framer.isAllZeroPcm16(tone(100, 10)));
        assertFalse(Pcm16Framer.isAllZeroPcm16(tone(100, 1000)));

        byte[] pcm = tone(200, 10000);
        Pcm16Framer.applyEdgeFadePcm16Mono(pcm, 16000, true, true);
        assertEquals(0, (short) ((pcm[0] & 0xFF) | (pcm[1] << 8)));
    }
}
