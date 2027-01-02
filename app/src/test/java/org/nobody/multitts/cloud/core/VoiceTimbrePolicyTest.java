package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class VoiceTimbrePolicyTest {

    @Test
    public void normalizesOnlyStandardTagsInOrderWithoutDuplicates() {
        assertEquals("", VoiceTimbrePolicy.normalizeTagList(null));
        assertEquals("", VoiceTimbrePolicy.normalizeTagList("  "));
        assertEquals("低沉,温柔", VoiceTimbrePolicy.normalizeTagList("低沉，未知/温柔、低沉"));
        assertTrue(VoiceTimbrePolicy.isStandardTag("活泼"));
        assertFalse(VoiceTimbrePolicy.isStandardTag("未知"));
        assertFalse(VoiceTimbrePolicy.isStandardTag(""));
    }

    @Test
    public void computesTagMatchScoreOnCommaSeparatedTokens() {
        assertEquals(0, VoiceTimbrePolicy.computeTagMatchScore("", "低沉"));
        assertEquals(0, VoiceTimbrePolicy.computeTagMatchScore("低沉", ""));
        assertEquals(2, VoiceTimbrePolicy.computeTagMatchScore("低沉,温柔", "温柔, 低沉 ,未知"));
        assertEquals(0, VoiceTimbrePolicy.computeTagMatchScore("低沉", "低"));
    }

    @Test
    public void extractsKeywordTagsAndCapsRoleTraitsInStableOrder() {
        List<String> tags = VoiceTimbrePolicy.keywordTags("低沉磁性男声", "", "");
        assertTrue(tags.contains("低沉"));
        assertTrue(tags.contains("磁性"));
        assertTrue(tags.size() >= 2 && tags.size() <= 10);

        assertEquals("威严,沉稳", VoiceTimbrePolicy.extractRoleTraits("皇帝威严喝道"));
        assertEquals("轻快,活泼", VoiceTimbrePolicy.extractRoleTraits("少女嬉笑蹦跳"));
        assertEquals("", VoiceTimbrePolicy.extractRoleTraits(null));
        assertEquals("", VoiceTimbrePolicy.extractRoleTraits(" "));
    }

    @Test
    public void extractsEngineKeyFromVoiceId() {
        assertEquals("", VoiceTimbrePolicy.extractEngineKeyFromVoiceId(null));
        assertEquals("", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("  "));
        assertEquals("bdetts", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("bdetts_xinlu1"));
        assertEquals("cloud_openai", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("cloud_openai_tts"));
        assertEquals("cloud", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("cloud_openai"));
        assertEquals("http_ms", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("http_ms_zh-CN"));
        assertEquals("single", VoiceTimbrePolicy.extractEngineKeyFromVoiceId("single"));
    }

    @Test
    public void wrapsPcm16LeIntoStandardWavHeader() {
        assertNull(VoiceTimbrePolicy.pcm16ToWav(null, 16000));
        assertNull(VoiceTimbrePolicy.pcm16ToWav(new byte[]{1, 2}, 0));
        byte[] pcm = new byte[]{0, 0, 1, 0, (byte) 0xFF, 0x7F};
        byte[] wav = VoiceTimbrePolicy.pcm16ToWav(pcm, 16000);
        assertNotNull(wav);
        assertEquals(44 + pcm.length, wav.length);
        assertArrayEquals(new byte[]{'R', 'I', 'F', 'F'}, Arrays.copyOfRange(wav, 0, 4));
        assertArrayEquals(new byte[]{'W', 'A', 'V', 'E'}, Arrays.copyOfRange(wav, 8, 12));
        assertArrayEquals(new byte[]{'d', 'a', 't', 'a'}, Arrays.copyOfRange(wav, 36, 40));
        assertEquals(36 + pcm.length, ByteBuffer.wrap(wav, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        assertEquals(16000, ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        assertEquals(32000, ByteBuffer.wrap(wav, 28, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        assertEquals(pcm.length, ByteBuffer.wrap(wav, 40, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        assertArrayEquals(pcm, Arrays.copyOfRange(wav, 44, wav.length));
    }

    @Test
    public void acousticAnalysisRejectsShortOrSilentPcmAndFindsLowToneFromSine() {
        assertEquals("", VoiceTimbrePolicy.analyzePcmTags(null, 16000));
        assertEquals("", VoiceTimbrePolicy.analyzePcmTags(new byte[100], 16000));
        assertEquals("", VoiceTimbrePolicy.analyzePcmTags(new byte[8192], 16000));

        int rate = 8000;
        int n = rate;
        ByteBuffer buf = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            short v = (short) Math.round(Math.sin(2 * Math.PI * 100 * i / rate) * 8000);
            buf.putShort(v);
        }
        String tags = VoiceTimbrePolicy.analyzePcmTags(buf.array(), rate);
        assertTrue("expected 低沉 in " + tags, tags.contains("低沉"));
    }
}
