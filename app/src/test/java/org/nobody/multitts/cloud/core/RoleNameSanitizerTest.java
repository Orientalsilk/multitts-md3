package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class RoleNameSanitizerTest {

    @Test
    public void stripsBracketNotesPunctuationAndRegexMetacharacters() {
        assertEquals("秦寿", RoleNameSanitizer.sanitize(" 秦[寿]（男主） "));
        assertEquals("李素", RoleNameSanitizer.sanitize("李*素?"));
        assertEquals("", RoleNameSanitizer.sanitize("***"));
        assertEquals("", RoleNameSanitizer.sanitize("我们"));
        assertEquals("", RoleNameSanitizer.sanitize("1234"));
        assertEquals("", RoleNameSanitizer.sanitize("双目精光乍"));
    }

    @Test
    public void sanitizesAliasesAndBuildsSafeRegex() {
        assertEquals("娘", RoleNameSanitizer.sanitizeAlias("娘"));
        assertEquals("", RoleNameSanitizer.sanitizeAlias("我"));
        assertEquals("", RoleNameSanitizer.sanitizeAlias("123"));
        List<String> aliases = RoleNameSanitizer.sanitizeAliases("秦寿", Arrays.asList("秦寿", "寿哥", "寿哥", "（别）"));
        assertEquals(Arrays.asList("寿哥"), aliases);

        String regex = RoleNameSanitizer.buildSafeRegex("秦寿", Arrays.asList("寿哥"));
        assertTrue(RoleNameSanitizer.isCompilableRegex(regex));
        assertTrue(regex.contains("\\Q秦寿\\E"));
        assertEquals("", RoleNameSanitizer.buildSafeRegex("我", null));
    }

    @Test
    public void repairsBrokenRegexAndExplainsReasons() {
        assertEquals("\\Q秦寿\\E", RoleNameSanitizer.repairRegex("[", "秦寿"));
        assertEquals("ok", RoleNameSanitizer.repairRegex("ok", "秦寿"));
        assertEquals("", RoleNameSanitizer.repairRegex("[", "我"));

        assertEquals("名字为空", RoleNameSanitizer.explain(" "));
        assertTrue(RoleNameSanitizer.explain("李").contains("太短"));
        assertTrue(RoleNameSanitizer.explain("123").contains("纯数字"));
        assertTrue(RoleNameSanitizer.explain("我们").contains("通用词"));
        assertEquals("", RoleNameSanitizer.explain("秦寿"));
        assertTrue(RoleNameSanitizer.isUsable("秦寿"));
        assertFalse(RoleNameSanitizer.isUsable("秦*寿"));
    }
}
