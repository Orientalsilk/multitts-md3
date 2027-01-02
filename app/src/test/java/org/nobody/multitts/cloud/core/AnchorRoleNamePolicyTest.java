package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AnchorRoleNamePolicyTest {

    @Test
    public void normalizesBookPrefixPlusQuotesAndWhitespace() {
        assertEquals("", AnchorRoleNamePolicy.normalizeRoleName(null));
        assertEquals("", AnchorRoleNamePolicy.normalizeRoleName("   "));
        assertEquals("李德奖", AnchorRoleNamePolicy.normalizeRoleName("《初唐大地主》+李德奖"));
        assertEquals("李德奖", AnchorRoleNamePolicy.normalizeRoleName("初唐大地主＋ 李 德 奖 "));
        assertEquals("李德奖", AnchorRoleNamePolicy.normalizeRoleName("「李德奖」"));
        assertEquals("旁白", AnchorRoleNamePolicy.normalizeRoleName("李德奖+旁白"));
        assertEquals("李德奖", AnchorRoleNamePolicy.normalizeRoleName("甲+乙+李德奖"));
    }

    @Test
    public void truncatesRoleNameToSixteenChars() {
        String longName = "一二三四五六七八九十一二三四五六七八";
        assertEquals(16, AnchorRoleNamePolicy.normalizeRoleName(longName).length());
        assertEquals("一二三四五六七八九十一二三四五六", AnchorRoleNamePolicy.normalizeRoleName(longName));
    }

    @Test
    public void detectsPlaceholderNames() {
        assertTrue(AnchorRoleNamePolicy.isPlaceholder(null));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("  "));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("我"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("旁白"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("NARRATOR"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("对话角色"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("第一人称"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("身份未知"));
        assertTrue(AnchorRoleNamePolicy.isPlaceholder("不确定的人"));
        assertFalse(AnchorRoleNamePolicy.isPlaceholder("李德奖"));
        assertFalse(AnchorRoleNamePolicy.isPlaceholder("掌柜"));
    }
}
