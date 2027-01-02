package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class ClipboardRoleParsePolicyTest {

    @Test
    public void parsesMarkdownAiRoleListWithSectionsAndTraits() {
        String sample = "- 陆阳：主角，少年，性格坚韧。\n"
                + "主要配角\n"
                + "- 孟景舟：陆阳的至交好友，孟家嫡系少爷，性格沉稳。\n"
                + "其他次要人物\n"
                + "周露露、姜明子、苏伊人、小荷\n"
                + "- 问道宗\n";
        List<ClipboardRoleParsePolicy.Entry> entries = ClipboardRoleParsePolicy.parse(sample);
        ClipboardRoleParsePolicy.Entry meng = find(entries, "孟景舟");
        assertEquals("male", meng.gender);
        assertEquals("配角", meng.traits);
        ClipboardRoleParsePolicy.Entry lu = find(entries, "陆阳");
        assertEquals("male", lu.gender);
        assertEquals("young", lu.ageGroup);
        assertEquals("主角", lu.traits);
        assertTrue(has(entries, "周露露"));
        assertFalse(has(entries, "问道宗"));
    }

    @Test
    public void parsesInlineMarkersAndBracketGender() {
        List<ClipboardRoleParsePolicy.Entry> entries =
                ClipboardRoleParsePolicy.parse("李丽质 女，秦寿 男主、月莺（女）、贺明");
        ClipboardRoleParsePolicy.Entry li = find(entries, "李丽质");
        assertEquals("female", li.gender);
        ClipboardRoleParsePolicy.Entry qin = find(entries, "秦寿");
        assertEquals("male", qin.gender);
        assertEquals("主角", qin.traits);
        ClipboardRoleParsePolicy.Entry yue = find(entries, "月莺");
        assertEquals("female", yue.gender);
        ClipboardRoleParsePolicy.Entry he = find(entries, "贺明");
        assertEquals("", he.gender);
    }

    @Test
    public void infersGenderFromDescriptionAndKinshipHints() {
        assertEquals("male", ClipboardRoleParsePolicy.inferGenderFromText("孟家嫡系少爷，陆阳的至交好友"));
        assertEquals("female", ClipboardRoleParsePolicy.inferGenderFromText("陆阳的青梅竹马，温婉姑娘"));
        assertEquals("", ClipboardRoleParsePolicy.inferGenderFromText("行踪神秘的山中散修"));
        List<ClipboardRoleParsePolicy.Entry> entries = ClipboardRoleParsePolicy.parse(
                "陆阳：主角，妻子为苏伊人。\n苏伊人：陆阳的至交。\n李母：李浩然父母。\n");
        assertEquals("female", find(entries, "李母").gender);
        assertEquals("female", find(entries, "苏伊人").gender);
    }

    @Test
    public void rejectsPronounsAndRecognizesHeadersAndMarkers() {
        List<ClipboardRoleParsePolicy.Entry> entries = ClipboardRoleParsePolicy.parse("我们、他们、贺明");
        assertEquals(1, entries.size());
        assertEquals("贺明", entries.get(0).name);
        assertTrue(ClipboardRoleParsePolicy.isSectionHeader("其他次要人物"));
        assertTrue(ClipboardRoleParsePolicy.isSectionHeader("青云门"));
        assertFalse(ClipboardRoleParsePolicy.isSectionHeader("贺明：主角"));
        assertTrue(ClipboardRoleParsePolicy.isMarker("男主"));
        assertTrue(ClipboardRoleParsePolicy.isMarker("（老年）"));
        assertFalse(ClipboardRoleParsePolicy.isMarker("陆阳"));
    }

    private static boolean has(List<ClipboardRoleParsePolicy.Entry> list, String name) {
        for (ClipboardRoleParsePolicy.Entry e : list) {
            if (name.equals(e.name)) return true;
        }
        return false;
    }

    private static ClipboardRoleParsePolicy.Entry find(List<ClipboardRoleParsePolicy.Entry> list, String name) {
        for (ClipboardRoleParsePolicy.Entry e : list) {
            if (name.equals(e.name)) return e;
        }
        return new ClipboardRoleParsePolicy.Entry();
    }
}
