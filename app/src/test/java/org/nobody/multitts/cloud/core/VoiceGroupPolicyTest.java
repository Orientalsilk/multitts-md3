package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceGroupPolicyTest {

    @Test
    public void normalizesSingleGroupAliases() {
        assertEquals("", VoiceGroupPolicy.normalizeSingleGroup(null));
        assertEquals("", VoiceGroupPolicy.normalizeSingleGroup("  "));
        assertEquals("男性主角", VoiceGroupPolicy.normalizeSingleGroup("男主角"));
        assertEquals("女性主角", VoiceGroupPolicy.normalizeSingleGroup("female_lead"));
        assertEquals("女性少年", VoiceGroupPolicy.normalizeSingleGroup("少女"));
        assertEquals("男性少年", VoiceGroupPolicy.normalizeSingleGroup("male_teen"));
        assertEquals("女性青年", VoiceGroupPolicy.normalizeSingleGroup("女青年"));
        assertEquals("男性中年", VoiceGroupPolicy.normalizeSingleGroup("男中"));
        assertEquals("女性老年", VoiceGroupPolicy.normalizeSingleGroup("female_elder"));
        assertEquals("儿童", VoiceGroupPolicy.normalizeSingleGroup("小娃娃"));
        assertEquals("旁白", VoiceGroupPolicy.normalizeSingleGroup("解说"));
        assertEquals("自定义", VoiceGroupPolicy.normalizeSingleGroup(" 自定义 "));
    }

    @Test
    public void normalizesGroupListsDedupAndQuotes() {
        assertEquals("", VoiceGroupPolicy.normalizeGroups(null));
        assertEquals("男性青年,女性青年", VoiceGroupPolicy.normalizeGroups("男青年，女性青年 / \"男性青年\""));
        assertEquals("儿童,旁白", VoiceGroupPolicy.normalizeGroups("男童、'旁白'"));
    }

    @Test
    public void enforcesGenderAndAgeMetadataConstraints() {
        assertFalse(VoiceGroupPolicy.groupAllowedByMeta(null, "male", "young"));
        assertTrue(VoiceGroupPolicy.groupAllowedByMeta("男性青年", "male", "young"));
        assertFalse(VoiceGroupPolicy.groupAllowedByMeta("男性青年", "female", "young"));
        assertFalse(VoiceGroupPolicy.groupAllowedByMeta("女性青年", "male", "young"));
        assertTrue(VoiceGroupPolicy.groupAllowedByMeta("男性青年", "", ""));
        assertFalse(VoiceGroupPolicy.groupAllowedByMeta("男童", "female", "child"));
        assertTrue(VoiceGroupPolicy.groupAllowedByMeta("男童", "male", "child"));
        assertFalse(VoiceGroupPolicy.groupAllowedByMeta("男童", "male", "young"));
        assertTrue(VoiceGroupPolicy.groupAllowedByMeta("旁白", "female", "elder"));
    }
}
