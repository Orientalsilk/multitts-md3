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
    public void trimsPcm16ForCacheAndAlignsChunkBoundaries() {
        assertNull(AudioPcmFormatPolicy.preparePcm16ForCache(null));
        assertEquals(0, AudioPcmFormatPolicy.preparePcm16ForCache(new byte[1]).length);
        byte[] odd = { 1, 2, 3 };
        byte[] trimmed = AudioPcmFormatPolicy.preparePcm16ForCache(odd);
        assertEquals(2, trimmed.length);
        assertEquals(1, trimmed[0]);
        assertEquals(2, trimmed[1]);
        byte[] even = { 4, 5 };
        assertEquals(even, AudioPcmFormatPolicy.preparePcm16ForCache(even));

        assertEquals(0, AudioPcmFormatPolicy.alignedPcmChunkSize(4096, 1, 2));
        assertEquals(2, AudioPcmFormatPolicy.alignedPcmChunkSize(1, 5, 1));
        assertEquals(1024, AudioPcmFormatPolicy.alignedPcmChunkSize(1024, 8192, 2));
        assertEquals(8192, AudioPcmFormatPolicy.alignedPcmChunkSize(16384, 9001, 2));
        assertEquals(4, AudioPcmFormatPolicy.alignedPcmChunkSize(4096, 5, 2));
    }

    @Test
    public void resolvesUpwardTargetRateWithinSupportedRange() {
        assertEquals(24000, AudioPcmFormatPolicy.resolveUpwardTargetRate(24000, 48000, false));
        assertEquals(48000, AudioPcmFormatPolicy.resolveUpwardTargetRate(48000, 24000, false));
        assertEquals(48000, AudioPcmFormatPolicy.resolveUpwardTargetRate(24000, 48000, true));
        assertEquals(48000, AudioPcmFormatPolicy.resolveUpwardTargetRate(48000, 24000, true));
        assertEquals(24000, AudioPcmFormatPolicy.resolveUpwardTargetRate(24000, 24000, true));
        assertEquals(48000, AudioPcmFormatPolicy.resolveUpwardTargetRate(0, 48000, true));
        assertEquals(24000, AudioPcmFormatPolicy.resolveUpwardTargetRate(1000, 7000, true));
        assertEquals(44100, AudioPcmFormatPolicy.resolveUpwardTargetRate(44100, 999999, true));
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

    @Test
    public void parsesSampleRateFromMimeAndLocatesWavData() {
        assertEquals(24000, AudioPcmFormatPolicy.parseSampleRateFromMime(null, 24000));
        assertEquals(24000, AudioPcmFormatPolicy.parseSampleRateFromMime("", 24000));
        assertEquals(24000, AudioPcmFormatPolicy.parseSampleRateFromMime("audio/L16", 24000));
        assertEquals(48000, AudioPcmFormatPolicy.parseSampleRateFromMime("audio/L16;rate=48000;channels=1", 24000));
        assertEquals(16000, AudioPcmFormatPolicy.parseSampleRateFromMime("audio/L16;codec=pcm;rate=16000", 24000));
        assertEquals(24000, AudioPcmFormatPolicy.parseSampleRateFromMime("audio/L16;rate=100", 24000));
        assertEquals(24000, AudioPcmFormatPolicy.parseSampleRateFromMime("audio/L16;rate=abc", 24000));

        assertEquals(0, AudioPcmFormatPolicy.findWavDataOffset(null));
        assertEquals(0, AudioPcmFormatPolicy.findWavDataOffset(new byte[10]));
        assertEquals(0, AudioPcmFormatPolicy.findWavDataOffset(new byte[64]));
        byte[] wav = AudioPcmFormatPolicy.pcm16MonoToWav(new byte[]{1, 2, 3, 4}, 24000);
        assertEquals(44, AudioPcmFormatPolicy.findWavDataOffset(wav));
        byte[] noData = new byte[60];
        noData[0] = 'R'; noData[1] = 'I'; noData[2] = 'F'; noData[3] = 'F';
        assertEquals(44, AudioPcmFormatPolicy.findWavDataOffset(noData));
    }
}
