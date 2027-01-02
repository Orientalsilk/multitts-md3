package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DialogueNamePolicyTest {

    @Test
    public void cleansColonNoiseAndSpeechSuffixes() {
        assertEquals("", DialogueNamePolicy.stripColonNoise(null));
        assertEquals("苏晴", DialogueNamePolicy.stripColonNoise("苏晴冷笑"));
        assertEquals("苏晴", DialogueNamePolicy.stripColonNoise("听到苏晴冷笑"));
        assertEquals("苏晴", DialogueNamePolicy.stripColonNoise("苏晴"));
        assertEquals("明白", DialogueNamePolicy.stripColonNoise("明白"));
    }

    @Test
    public void recognizesLikelyChineseNames() {
        assertTrue(DialogueNamePolicy.isLikelyName("苏晴"));
        assertTrue(DialogueNamePolicy.isLikelyName("李世民"));
        assertTrue(DialogueNamePolicy.isLikelyName(" 掌柜 "));
        assertFalse(DialogueNamePolicy.isLikelyName(null));
        assertFalse(DialogueNamePolicy.isLikelyName("他"));
        assertFalse(DialogueNamePolicy.isLikelyName("李世民超长名字"));
        assertFalse(DialogueNamePolicy.isLikelyName("他们"));
        assertFalse(DialogueNamePolicy.isLikelyName("时间"));
        assertFalse(DialogueNamePolicy.isLikelyName("低声"));
        assertFalse(DialogueNamePolicy.isLikelyName("他知道"));
        assertFalse(DialogueNamePolicy.isLikelyName("不高兴"));
        assertFalse(DialogueNamePolicy.isLikelyName("一个人"));
        assertFalse(DialogueNamePolicy.isLikelyName("点点头"));
        assertFalse(DialogueNamePolicy.isLikelyName("abc"));
        assertTrue(DialogueNamePolicy.isHeaderBlacklisted("目录"));
        assertFalse(DialogueNamePolicy.isHeaderBlacklisted("苏晴"));
    }
}
