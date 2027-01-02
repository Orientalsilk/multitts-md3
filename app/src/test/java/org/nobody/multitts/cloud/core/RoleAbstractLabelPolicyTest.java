package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class RoleAbstractLabelPolicyTest {

    @Test
    public void formatsProtagonistAndAgeBuckets() {
        assertEquals("女性主角", RoleAbstractLabelPolicy.formatAbstractRoleLabel("female", "young", true));
        assertEquals("男性主角", RoleAbstractLabelPolicy.formatAbstractRoleLabel("男", "teen", true));
        assertEquals("通用角色", RoleAbstractLabelPolicy.formatAbstractRoleLabel(null, null, true));

        assertEquals("女性老年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("female", "elder", false));
        assertEquals("男性老年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("male", "老", false));
        assertEquals("老年角色", RoleAbstractLabelPolicy.formatAbstractRoleLabel("", "elder", false));
        assertEquals("女性中年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("女", "middle", false));
        assertEquals("男性中年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("male", "中", false));
        assertEquals("中年角色", RoleAbstractLabelPolicy.formatAbstractRoleLabel(null, "middle", false));
        assertEquals("女性少年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("female", "child", false));
        assertEquals("男性少年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("male", "teen", false));
        assertEquals("少年角色", RoleAbstractLabelPolicy.formatAbstractRoleLabel("", "teen", false));
        assertEquals("女性青年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("female", "", false));
        assertEquals("男性青年", RoleAbstractLabelPolicy.formatAbstractRoleLabel("male", null, false));
        assertEquals("通用角色", RoleAbstractLabelPolicy.formatAbstractRoleLabel("", "", false));
    }

    @Test
    public void stripsHistoricalEmojiPrefixes() {
        assertEquals("", RoleAbstractLabelPolicy.stripEmojiPrefix(null));
        assertEquals("", RoleAbstractLabelPolicy.stripEmojiPrefix("   "));
        assertEquals("男性青年", RoleAbstractLabelPolicy.stripEmojiPrefix("👨男性青年"));
        assertEquals("女性主角", RoleAbstractLabelPolicy.stripEmojiPrefix("👩\uFE0F 女性主角"));
        assertEquals("通用角色", RoleAbstractLabelPolicy.stripEmojiPrefix("☀\u200D通用角色"));
        assertEquals("纯文本", RoleAbstractLabelPolicy.stripEmojiPrefix(" 纯文本 "));
    }
}
