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

    @Test
    public void stripsAdverbTailAndProtectsRepeatedChars() {
        assertEquals("", DialogueNamePolicy.stripAdverbTail(null));
        assertEquals("李四", DialogueNamePolicy.stripAdverbTail("李四轻声"));
        assertEquals("王五", DialogueNamePolicy.stripAdverbTail("王五淡淡"));
        assertEquals("王五淡淡道", DialogueNamePolicy.stripAdverbTail("王五淡淡道"));
        assertEquals("赵六", DialogueNamePolicy.stripAdverbTail("赵六冷冷"));
        assertEquals("小明", DialogueNamePolicy.stripAdverbTail("小明点点头"));
        assertEquals("李四", DialogueNamePolicy.stripAdverbTail("李四又"));
        assertEquals("李又又", DialogueNamePolicy.stripAdverbTail("李又又"));
    }

    @Test
    public void classifiesPronounCollectiveAndConcreteRoles() {
        assertTrue(DialogueNamePolicy.isBarePronoun("我"));
        assertTrue(DialogueNamePolicy.isBarePronoun("他们"));
        assertFalse(DialogueNamePolicy.isBarePronoun("秦寿"));
        assertFalse(DialogueNamePolicy.isBarePronoun(""));
        assertTrue(DialogueNamePolicy.isCollectiveRoleName("蚕农们"));
        assertTrue(DialogueNamePolicy.isCollectiveRoleName("商贾们"));
        assertTrue(DialogueNamePolicy.isCollectiveRoleName("群臣"));
        assertFalse(DialogueNamePolicy.isCollectiveRoleName("李漱"));
        assertFalse(DialogueNamePolicy.isConcreteCharacterRole("群臣"));
        assertFalse(DialogueNamePolicy.isConcreteCharacterRole("我"));
        assertFalse(DialogueNamePolicy.isConcreteCharacterRole("旁白"));
        assertFalse(DialogueNamePolicy.isConcreteCharacterRole("对话(甲)"));
        assertFalse(DialogueNamePolicy.isConcreteCharacterRole(null));
        assertTrue(DialogueNamePolicy.isConcreteCharacterRole("李漱"));
        assertTrue(DialogueNamePolicy.isConcreteCharacterRole("潘安"));
    }
}
