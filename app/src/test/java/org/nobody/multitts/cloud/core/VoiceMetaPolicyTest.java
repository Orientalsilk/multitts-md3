package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceMetaPolicyTest {

    @Test
    public void enforcesTagSourcePriority() {
        assertEquals(4, VoiceMetaPolicy.tagSourceRank("manual"));
        assertEquals(3, VoiceMetaPolicy.tagSourceRank("dict"));
        assertEquals(2, VoiceMetaPolicy.tagSourceRank("gemini"));
        assertEquals(1, VoiceMetaPolicy.tagSourceRank("acoustic"));
        assertEquals(0, VoiceMetaPolicy.tagSourceRank("keyword"));
        assertTrue(VoiceMetaPolicy.canOverwriteTag(null, "keyword"));
        assertTrue(VoiceMetaPolicy.canOverwriteTag("", "keyword"));
        assertTrue(VoiceMetaPolicy.canOverwriteTag("acoustic", "gemini"));
        assertTrue(VoiceMetaPolicy.canOverwriteTag("manual", "manual"));
        assertFalse(VoiceMetaPolicy.canOverwriteTag("manual", "dict"));
        assertFalse(VoiceMetaPolicy.canOverwriteTag("dict", "gemini"));
    }

    @Test
    public void buildsTaggedAliasWithoutStackingOldSuffixOrDuplicateTags() {
        assertEquals("", VoiceMetaPolicy.buildTaggedAlias(null, "沉稳"));
        assertEquals("原名", VoiceMetaPolicy.buildTaggedAlias("原名", ""));
        assertEquals("老年女声 · 沉稳·温柔", VoiceMetaPolicy.buildTaggedAlias("老年女声", "沉稳,温柔,磁性"));
        assertEquals("女老年-沉稳 · 温柔", VoiceMetaPolicy.buildTaggedAlias("女老年-沉稳 · 沉稳", "沉稳,温柔"));
        assertEquals("女老年-沉稳 · 温柔", VoiceMetaPolicy.buildTaggedAlias("女老年-沉稳 · 旧标签", "沉稳,温柔"));
        assertEquals("同名", VoiceMetaPolicy.buildTaggedAlias("同名", "同名"));
    }

    @Test
    public void mapsAgeKeysAndLabelsBothWays() {
        assertEquals("男童", VoiceMetaPolicy.ageGroupKeyToLabel("child", "male"));
        assertEquals("女童", VoiceMetaPolicy.ageGroupKeyToLabel("child", "female"));
        assertEquals("儿童", VoiceMetaPolicy.ageGroupKeyToLabel("child", ""));
        assertEquals("男性少年", VoiceMetaPolicy.ageGroupKeyToLabel("teen", "male"));
        assertEquals("女性青年", VoiceMetaPolicy.ageGroupKeyToLabel("young", "female"));
        assertEquals("男性中年", VoiceMetaPolicy.ageGroupKeyToLabel("middle", "male"));
        assertEquals("女性老年", VoiceMetaPolicy.ageGroupKeyToLabel("elder", "female"));
        assertEquals("", VoiceMetaPolicy.ageGroupKeyToLabel(null, "male"));
        assertEquals("", VoiceMetaPolicy.ageGroupKeyToLabel("unknown", "male"));

        assertEquals("child", VoiceMetaPolicy.ageLabelToKey("男童"));
        assertEquals("teen", VoiceMetaPolicy.ageLabelToKey("女性少年"));
        assertEquals("elder", VoiceMetaPolicy.ageLabelToKey("女性老年"));
        assertEquals("middle", VoiceMetaPolicy.ageLabelToKey("男性中年"));
        assertEquals("young", VoiceMetaPolicy.ageLabelToKey("男性青年"));
        assertEquals("", VoiceMetaPolicy.ageLabelToKey("其他"));
        assertEquals("", VoiceMetaPolicy.ageLabelToKey(null));
    }

    @Test
    public void packsTombstonesAndDetectsOrphanCandidates() {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        ids.add(" a ");
        ids.add("");
        ids.add("   ");
        ids.add("b");
        assertEquals("a\nb", VoiceMetaPolicy.packDeletedIds(ids));
        assertEquals("", VoiceMetaPolicy.packDeletedIds(null));
        assertEquals("", VoiceMetaPolicy.packDeletedIds(java.util.Collections.emptySet()));

        java.util.Set<String> live = new java.util.HashSet<>(java.util.Collections.singletonList("voice_a"));
        assertFalse(VoiceMetaPolicy.isOrphanCandidate("voice_a", "guess", "keyword", live));
        assertFalse(VoiceMetaPolicy.isOrphanCandidate("", "guess", "keyword", live));
        assertFalse(VoiceMetaPolicy.isOrphanCandidate(null, "guess", "keyword", live));
        assertFalse(VoiceMetaPolicy.isOrphanCandidate("ghost", "manual", "keyword", live));
        assertFalse(VoiceMetaPolicy.isOrphanCandidate("ghost", "guess", "manual", live));
        assertTrue(VoiceMetaPolicy.isOrphanCandidate("ghost", "guess", "keyword", live));
        assertTrue(VoiceMetaPolicy.isOrphanCandidate("ghost", null, null, live));
    }

    @Test
    public void resolvesOnlyUniqueConsistentStandardAgeBucket() {
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket(null, "male", "", ""));
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket("  ", "male", "", ""));
        assertEquals("男性青年", VoiceMetaPolicy.uniqueStandardAgeBucket("男青年", "male", "", ""));
        assertEquals("男性青年", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年", "", "male", "young"));
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年", "female", "", ""));
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket("男童", "female", "", "child"));
        assertEquals("男童", VoiceMetaPolicy.uniqueStandardAgeBucket("儿童", "male", "", ""));
        assertEquals("女童", VoiceMetaPolicy.uniqueStandardAgeBucket("儿童", "", "female", ""));
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年,男性中年", "male", "", ""));
        assertEquals("男性青年", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年，男青年", "male", "", ""));
        assertEquals("男性青年", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年,男主角", "male", "", ""));
        assertEquals("", VoiceMetaPolicy.uniqueStandardAgeBucket("男性青年", "male", "", "elder"));
    }

    @Test
    public void mapsTagSourceGenderAgeAndSourceLabels() {
        assertEquals("人工", VoiceMetaPolicy.tagSourceLabel("manual"));
        assertEquals("词典", VoiceMetaPolicy.tagSourceLabel("dict"));
        assertEquals("Gemini", VoiceMetaPolicy.tagSourceLabel("gemini"));
        assertEquals("声学", VoiceMetaPolicy.tagSourceLabel("acoustic"));
        assertEquals("关键词", VoiceMetaPolicy.tagSourceLabel("keyword"));
        assertEquals("待打标", VoiceMetaPolicy.tagSourceLabel(null));
        assertEquals("女", VoiceMetaPolicy.genderLabel("female"));
        assertEquals("男", VoiceMetaPolicy.genderLabel("male"));
        assertEquals("未知", VoiceMetaPolicy.genderLabel(""));
        assertEquals("儿童", VoiceMetaPolicy.ageLabel("child"));
        assertEquals("少年", VoiceMetaPolicy.ageLabel("teen"));
        assertEquals("青年", VoiceMetaPolicy.ageLabel("young"));
        assertEquals("中年", VoiceMetaPolicy.ageLabel("middle"));
        assertEquals("老年", VoiceMetaPolicy.ageLabel("elder"));
        assertEquals("未标", VoiceMetaPolicy.ageLabel(null));
        assertEquals("人工已校", VoiceMetaPolicy.sourceLabel("manual"));
        assertEquals("原生字段", VoiceMetaPolicy.sourceLabel("native"));
        assertEquals("词典确认", VoiceMetaPolicy.sourceLabel("dict"));
        assertEquals("待确认", VoiceMetaPolicy.sourceLabel("guess"));
    }
}
