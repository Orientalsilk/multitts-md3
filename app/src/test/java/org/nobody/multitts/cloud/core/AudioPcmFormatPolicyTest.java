package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

public class AudioPcmFormatPolicyTest {

    @Test
    public void wrapsAndParsesPcm16WavRoundTrip() {
        byte[] pcm = new byte[160];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (byte) i;
        byte[] wav = AudioPcmFormatPolicy.pcm16MonoToWav(pcm, 16000);
        assertTrue(AudioPcmFormatPolicy.isWavHeader(wav));
        AudioPcmFormatPolicy.ParsedWav parsed = AudioPcmFormatPolicy.parseWavToPcm16Mono(wav);
        assertEquals(16000, parsed.sampleRate);
        assertArrayEquals(pcm, parsed.pcm);
        assertNull(AudioPcmFormatPolicy.parseWavToPcm16Mono(new byte[10]));
    }

    @Test
    public void convertsStereoAndDifferentBitDepthsToMonoPcm16() {
        byte[] stereo = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 1000).putShort((short) 3000).array();
        byte[] mono = AudioPcmFormatPolicy.convertPcmToPcm16Mono(
                stereo, 0, stereo.length, AudioPcmFormatPolicy.ENCODING_PCM_16BIT, 2);
        assertEquals(2, mono.length);
        assertEquals((short) 2000, ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN).getShort());
        byte[] stereoMono = AudioPcmFormatPolicy.stereoToMonoPcm16(stereo);
        assertArrayEquals(mono, stereoMono);

        byte[] pcm24 = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x00).put((byte) 0x80).put((byte) 0x7F).array();
        byte[] converted = AudioPcmFormatPolicy.convertPcmToPcm16Mono(
                pcm24, 0, pcm24.length, AudioPcmFormatPolicy.ENCODING_PCM_24BIT_PACKED, 1);
        assertEquals(2, converted.length);
    }

    @Test
    public void rejectsInvalidInputAndEncodings() {
        assertEquals(0, AudioPcmFormatPolicy.bytesPerSampleForEncoding(99));
        assertFalse(AudioPcmFormatPolicy.isSupportedPcmEncoding(99));
        assertEquals("UNKNOWN(99)", AudioPcmFormatPolicy.describePcmEncoding(99));
        assertEquals(1, AudioPcmFormatPolicy.bytesPerSampleForEncoding(AudioPcmFormatPolicy.ENCODING_PCM_8BIT));
        assertEquals(4, AudioPcmFormatPolicy.bytesPerSampleForEncoding(AudioPcmFormatPolicy.ENCODING_PCM_FLOAT));
        assertEquals(0, AudioPcmFormatPolicy.convertPcmToPcm16Mono(
                new byte[] { 1, 2 }, 0, 2, AudioPcmFormatPolicy.ENCODING_PCM_16BIT, 3).length);
        assertEquals(0, AudioPcmFormatPolicy.convertPcmToPcm16Mono(
                null, 0, 2, AudioPcmFormatPolicy.ENCODING_PCM_16BIT, 1).length);
    }

    @Test
    public void resamplesWithEndpointPreservingLinearInterpolation() {
        byte[] src = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 0).putShort((short) 1000).array();
        byte[] same = AudioPcmFormatPolicy.resamplePcm16Mono(src, 24000, 24000);
        assertArrayEquals(src, same);
        byte[] up = AudioPcmFormatPolicy.resamplePcm16Mono(src, 24000, 48000);
        assertEquals(8, up.length);
        ByteBuffer bb = ByteBuffer.wrap(up).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0, bb.getShort(0));
        assertEquals(1000, bb.getShort(6));
    }
}
