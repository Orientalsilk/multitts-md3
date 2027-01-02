package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class BookRoleImportPolicyTest {

    @Test
    public void normalizesGenderAndAge() {
        assertEquals("male", BookRoleImportPolicy.normalizeGender(" M "));
        assertEquals("female", BookRoleImportPolicy.normalizeGender("女主"));
        assertEquals("", BookRoleImportPolicy.normalizeGender(null));
        assertEquals("", BookRoleImportPolicy.normalizeGender("unknown"));

        assertEquals("child", BookRoleImportPolicy.normalizeAge("男童"));
        assertEquals("teen", BookRoleImportPolicy.normalizeAge("萝莉"));
        assertEquals("young", BookRoleImportPolicy.normalizeAge("青年"));
        assertEquals("middle", BookRoleImportPolicy.normalizeAge("中年"));
        assertEquals("elder", BookRoleImportPolicy.normalizeAge("老人"));
        assertEquals("", BookRoleImportPolicy.normalizeAge(null));
    }

    @Test
    public void mapsRoleTierAndInfersAgeGroupFromCues() {
        assertEquals("major", BookRoleImportPolicy.mapRoleTier(null, "male"));
        assertEquals("female_lead", BookRoleImportPolicy.mapRoleTier("女主角", "female"));
        assertEquals("male_lead", BookRoleImportPolicy.mapRoleTier("主角", "male"));
        assertEquals("major", BookRoleImportPolicy.mapRoleTier("主角", ""));
        assertEquals("major", BookRoleImportPolicy.mapRoleTier("核心配角", "male"));
        assertEquals("minor", BookRoleImportPolicy.mapRoleTier("反派", "male"));
        assertEquals("minor", BookRoleImportPolicy.mapRoleTier("minor", "female"));

        assertEquals("elder", BookRoleImportPolicy.inferAgeGroup("老村长", ""));
        assertEquals("elder", BookRoleImportPolicy.inferAgeGroup("张三", "年事已高"));
        assertEquals("middle", BookRoleImportPolicy.inferAgeGroup("李夫人", ""));
        assertEquals("", BookRoleImportPolicy.inferAgeGroup("李三", "与王夫人为表亲"));
        assertEquals("child", BookRoleImportPolicy.inferAgeGroup("小石头", "是个孩童"));
        assertEquals("", BookRoleImportPolicy.inferAgeGroup("张三", "普通路人"));
    }

    @Test
    public void prioritiesAndGroups() {
        assertEquals(0, BookRoleImportPolicy.rolePriority("male_lead"));
        assertEquals(0, BookRoleImportPolicy.rolePriority("female_lead"));
        assertEquals(1, BookRoleImportPolicy.rolePriority("major"));
        assertEquals(2, BookRoleImportPolicy.rolePriority("minor"));
        assertEquals(2, BookRoleImportPolicy.rolePriority(null));

        assertEquals("young", BookRoleImportPolicy.inferAgeFromGroup("男主"));
        assertEquals("", BookRoleImportPolicy.inferAgeFromGroup("少妇"));
        assertEquals("", BookRoleImportPolicy.inferAgeFromGroup(""));
        assertTrue(BookRoleImportPolicy.matchesPoolGroup("女主", "女性主角"));
        assertFalse(BookRoleImportPolicy.matchesPoolGroup("男主", "女性主角"));
        assertFalse(BookRoleImportPolicy.matchesPoolGroup(null, "女性主角"));
    }

    @Test
    public void formatsDroppedSummaryAndExtractsYamlBookName() {
        assertEquals("", BookRoleImportPolicy.formatDroppedSummary(0, null, null));
        assertEquals(" 丢弃=2(缺失:不存在音色; 重名:晓晓)",
                BookRoleImportPolicy.formatDroppedSummary(2,
                        Collections.singletonList("不存在音色"), Collections.singletonList("晓晓")));
        assertEquals(" 丢弃=1(缺失:a,b)",
                BookRoleImportPolicy.formatDroppedSummary(1, Arrays.asList("a", "b"), null));

        assertEquals("A", BookRoleImportPolicy.unquote(" \"A\" "));
        assertEquals("A", BookRoleImportPolicy.unquote("'A'"));
        assertEquals("A", BookRoleImportPolicy.unquote("A"));

        assertEquals("某书", BookRoleImportPolicy.extractBookNameFromYaml("book: 《某书》\nroles:\n- a"));
        assertEquals("某书", BookRoleImportPolicy.extractBookNameFromYaml("书名: \"某书\"\n- a"));
        assertEquals("", BookRoleImportPolicy.extractBookNameFromYaml("- a\nbook: x"));
        assertEquals("", BookRoleImportPolicy.extractBookNameFromYaml(null));
    }
}
