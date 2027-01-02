package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PcmCacheKeyPolicyTest {

    @Test
    public void normalizesFullWidthAndRepeatedWhitespaceAndTrims() {
        assertEquals("", PcmCacheKeyPolicy.normalizeTextForKey(null));
        assertEquals("", PcmCacheKeyPolicy.normalizeTextForKey(" \u3000\r\n\t "));
        assertEquals("你好 世界 a b", PcmCacheKeyPolicy.normalizeTextForKey("  你好\u3000\u3000世界\r\n a\tb  "));
    }

    @Test
    public void rejectsEmptyOrOverlongText() {
        assertNull(PcmCacheKeyPolicy.buildKey("s", 1f, 1f, 24000, null, null, "  "));
        assertNull(PcmCacheKeyPolicy.buildKey("s", 1f, 1f, 24000, null, null, "字".repeat(2501)));
        assertTrue(PcmCacheKeyPolicy.buildKey("s", 1f, 1f, 24000, null, null, "字".repeat(2500)).length() == 64);
    }

    @Test
    public void whitespaceNormalizationMakesEquivalentTextShareKey() {
        String a = PcmCacheKeyPolicy.buildKey("role|1", 1.0f, 1.0f, 24000, "开心", "轻快", "你好  世界\n");
        String b = PcmCacheKeyPolicy.buildKey("role|1", 1.0f, 1.0f, 24000, "开心", "轻快", " 你好\u3000世界 ");
        assertTrue(a.matches("[0-9a-f]{64}"));
        assertEquals(a, b);
    }

    @Test
    public void keyVariesByVolumeSpeedPitchSpeakerStyleAndInstruction() {
        String base = PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.0f, 24000, "a", "b", "文本", 1000);
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.0f, 24000, "a", "b", "文本", 900));
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.01f, 1.0f, 24000, "a", "b", "文本"));
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.01f, 24000, "a", "b", "文本"));
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("t", 1.0f, 1.0f, 24000, "a", "b", "文本"));
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.0f, 24000, "x", "b", "文本"));
        assertNotEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.0f, 24000, "a", "y", "文本"));
        assertEquals(base, PcmCacheKeyPolicy.buildKey("s", 1.0f, 1.0f, 24000, "a", "b", "文本"));
    }
}
