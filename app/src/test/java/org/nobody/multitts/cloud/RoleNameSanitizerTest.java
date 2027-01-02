package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.RoleNameSanitizer;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 角色名清洗回归：v76 里名字带 {@code *} 会让宿主 O6.d.c 抛 PatternSyntaxException，
 * 一条坏规则拖垮整批规则。这里把常见脏名字全钉住。
 */
public class RoleNameSanitizerTest {

    @Test
    public void wildcardInNameIsStripped() {
        assertEquals("巫山", RoleNameSanitizer.sanitize("巫山**"));
        assertEquals("苏晴", RoleNameSanitizer.sanitize("苏晴?"));
        assertEquals("秦寿", RoleNameSanitizer.sanitize("秦[寿]"));
        assertEquals("贾蓉", RoleNameSanitizer.sanitize("贾蓉.+"));
    }

    @Test
    public void bracketsNotesAndSpacesRemoved() {
        assertEquals("张三", RoleNameSanitizer.sanitize("张三（女）"));
        assertEquals("李四", RoleNameSanitizer.sanitize("李四 (少年)"));
        assertEquals("王五", RoleNameSanitizer.sanitize("  王 五  "));
        assertEquals("赵六", RoleNameSanitizer.sanitize("【主角】赵六"));
    }

    @Test
    public void unusableNamesReturnEmpty() {
        assertEquals("", RoleNameSanitizer.sanitize(""));
        assertEquals("", RoleNameSanitizer.sanitize("   "));
        assertEquals("", RoleNameSanitizer.sanitize("**??"));
        assertEquals("", RoleNameSanitizer.sanitize("张"));      // 单字太短
        assertEquals("", RoleNameSanitizer.sanitize("1234"));    // 纯数字
        assertEquals("", RoleNameSanitizer.sanitize("我们"));    // 通用词
    }

    @Test
    public void regexBuiltFromDirtyNameCompiles() {
        String regex = RoleNameSanitizer.buildSafeRegex("巫山**", Arrays.asList("山哥*", "**"));
        assertTrue(RoleNameSanitizer.isCompilableRegex(regex));
        Pattern p = Pattern.compile(regex);
        assertTrue(p.matcher("巫山推门进来").find());
        assertTrue(p.matcher("山哥笑了").find());
    }

    @Test
    public void aliasesAreSanitizedAndDeduped() {
        List<String> out = RoleNameSanitizer.sanitizeAliases("贾蓉",
                Arrays.asList("蓉儿", "蓉儿*", "贾蓉", "（蓉）", "**", "娘"));
        assertEquals(Arrays.asList("蓉儿", "娘"), out);
        // 代词不能当别名
        assertEquals("", RoleNameSanitizer.sanitizeAlias("他"));
    }

    @Test
    public void brokenRegexRepairedToQuotedName() {
        assertEquals("\\Q巫山\\E", RoleNameSanitizer.repairRegex("巫山**", "巫山**"));
        assertEquals("\\Q秦寿\\E", RoleNameSanitizer.repairRegex("", "秦寿"));
        // 正常正则不动
        assertEquals("\\Q苏晴\\E", RoleNameSanitizer.repairRegex("\\Q苏晴\\E", "苏晴"));
    }

    @Test
    public void compileCheckRejectsUnbalancedBracket() {
        assertFalse(RoleNameSanitizer.isCompilableRegex("[unclosed"));
        assertFalse(RoleNameSanitizer.isCompilableRegex(""));
        assertTrue(RoleNameSanitizer.isCompilableRegex("\\Q任意名字\\E"));
    }

    @Test
    public void explainGivesChineseReason() {
        assertTrue(RoleNameSanitizer.explain("**").contains("符号"));
        assertTrue(RoleNameSanitizer.explain("张").contains("太短"));
        assertTrue(RoleNameSanitizer.explain("1234").contains("数字"));
        assertEquals("", RoleNameSanitizer.explain("秦寿"));
    }
}
