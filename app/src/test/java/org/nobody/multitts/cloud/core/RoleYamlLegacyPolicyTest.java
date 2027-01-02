package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class RoleYamlLegacyPolicyTest {

    @Test
    public void normalizesCategoryKeysAndDetectsLeadCategories() {
        assertEquals("男性主角", RoleYamlLegacyPolicy.normalizeCategoryKey("男主角"));
        assertEquals("女性主角", RoleYamlLegacyPolicy.normalizeCategoryKey("女主角"));
        assertEquals("女性少年", RoleYamlLegacyPolicy.normalizeCategoryKey(" 女性-少年 "));
        assertEquals("", RoleYamlLegacyPolicy.normalizeCategoryKey(null));
        assertTrue(RoleYamlLegacyPolicy.isLeadCategoryName("男 主 角"));
        assertFalse(RoleYamlLegacyPolicy.isLeadCategoryName("男童"));
    }

    @Test
    public void normalizesLegacyLeadAbstractBlocksInPlaceAndKeepsSpeaker() {
        List<String> lines = new ArrayList<>(Arrays.asList(
                "roles:",
                "  - activate: true",
                "    isAbstract: true",
                "    name: 男主角",
                "    regex: \"宽泛正则\"",
                "    speakerId: voice_a",
                "  - activate: true",
                "    isAbstract: true",
                "    name: 男童",
                "    regex: \"保留\"",
                "  - activate: true",
                "    isAbstract: 1",
                "    name: '女主角'",
                "    regex: x"));
        assertTrue(RoleYamlLegacyPolicy.isLegacyLeadAbstractRoleBlock(lines.subList(1, 6)));
        assertFalse(RoleYamlLegacyPolicy.isLegacyLeadAbstractRoleBlock(lines.subList(6, 10)));

        assertEquals(2, RoleYamlLegacyPolicy.normalizeLegacyLeadAbstractRoleBlocks(lines));
        assertEquals("    isAbstract: false", lines.get(2));
        assertEquals("    regex: \"\"", lines.get(4));
        assertEquals("    speakerId: voice_a", lines.get(5));
        assertEquals("    regex: \"保留\"", lines.get(9));
        assertEquals("    isAbstract: false", lines.get(11));
        assertEquals("    regex: \"\"", lines.get(13));
        assertEquals(0, RoleYamlLegacyPolicy.normalizeLegacyLeadAbstractRoleBlocks(null));
    }

    @Test
    public void quotesAndUnquotesYamlScalars() {
        assertEquals("abc", RoleYamlLegacyPolicy.unquoteYaml("'abc'"));
        assertEquals("abc", RoleYamlLegacyPolicy.unquoteYaml("\"abc\""));
        assertEquals("", RoleYamlLegacyPolicy.unquoteYaml(null));
        assertEquals("'a: b'", RoleYamlLegacyPolicy.quoteYamlIfNeeded("a: b"));
        assertEquals("'it''s #1'", RoleYamlLegacyPolicy.quoteYamlIfNeeded("it's #1"));
        assertEquals("plain", RoleYamlLegacyPolicy.quoteYamlIfNeeded("plain"));
        assertEquals("''", RoleYamlLegacyPolicy.quoteYamlIfNeeded(null));
    }
}
