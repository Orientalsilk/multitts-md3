package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.*;

public class Fix123ConflictGroupGuardTest {

    private static CustomVoiceDictStore.Entry entry(String gender, String age, String groups, String id) {
        return new CustomVoiceDictStore.Entry(
                id, "bdetts", "", "x", "测试音色",
                gender, age, "", "", groups, 0.5f, false, "");
    }

    @Test
    public void conflictingGroupNeverOverridesExplicitAgeOrGender() {
        CustomVoiceDictStore.Entry e = entry("male", "middle", "男性老年", "bdetts_conflict_1");
        assertFalse(e.hasGroup("男性老年"));
        assertFalse("冲突分组不得作为自动分组依据",
                VoiceMetaStore.uniqueStandardAgeBucket(e, "").length() > 0);
        // 调用方明确给了男性/中年时，冲突组也必须被拒绝
        assertFalse(CustomVoiceDictStore.groupAllowedByMeta("女性青年", "male", ""));
        assertFalse(CustomVoiceDictStore.groupAllowedByMeta("男性老年", "male", "middle"));
        assertTrue(CustomVoiceDictStore.groupAllowedByMeta("男性中年", "male", "middle"));
    }

    @Test
    public void genderlessEntryCanStillUseGroupGenderWhenUnambiguous() {
        CustomVoiceDictStore.Entry e = entry("", "", "女性青年", "bdetts_ok_1");
        assertEquals("女性青年", VoiceMetaStore.uniqueStandardAgeBucket(e, ""));
        assertEquals("女性青年", VoiceMetaStore.uniqueStandardAgeBucket(e, "female"));
        assertEquals("调用方性别与分组冲突时不猜", "", VoiceMetaStore.uniqueStandardAgeBucket(e, "male"));
    }

    @Test
    public void multipleStandardBucketsAreNotGuessed() {
        CustomVoiceDictStore.Entry e = entry("male", "", "男性青年,男性老年", "bdetts_amb_1");
        assertEquals("", VoiceMetaStore.uniqueStandardAgeBucket(e, ""));
    }

    @Test
    public void childAliasRespectsStoredGroupGender() {
        CustomVoiceDictStore.Entry e = entry("female", "child", "男童", "bdetts_child_1");
        assertFalse(e.hasGroup("儿童"));
        assertFalse(e.hasGroup("男童"));
        CustomVoiceDictStore.Entry ok = entry("male", "child", "男童", "bdetts_child_2");
        assertTrue(ok.hasGroup("男童"));
        assertEquals("男童", VoiceMetaStore.uniqueStandardAgeBucket(ok, ""));
    }
}