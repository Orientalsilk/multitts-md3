package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

public class NamePhoneticIndexTest {

    private static PinyinTable table() {
        return PinyinTable.fromLines(Arrays.asList(
                "长=chang2,zhang3", "掌=zhang3", "孙=sun1,xun4", "冲=chong1,chong4",
                "秦=qin2", "寿=shou4", "禽=qin2", "兽=shou4", "神=shen2", "奇=qi2",
                "村=cun1", "李=li3", "乐=le4,yue4,yao4,lao4", "月=yue4", "悦=yue4",
                "许=xu3", "騃=si4", "痴=chi1"));
    }

    @Test
    public void parsesPolyphonicReadingsAndStripsTones() {
        PinyinTable t = PinyinTable.fromLines(Arrays.asList(
                "# comment", "长=chang2,zhang3", "女=nu:3", "绿=lv4", "无效行", "a=1"));
        assertFalse(t.isEmpty());
        assertTrue(t.isPolyphonic('长'));
        assertFalse(t.isPolyphonic('掌'));
        assertEquals(Arrays.asList("nv"), t.readingsOf('女'));
        assertEquals(Arrays.asList("lv"), t.readingsOf('绿'));
        assertTrue(t.readingsOf('无').isEmpty());
        assertTrue(PinyinTable.parse(null).isEmpty());
        assertTrue(PinyinTable.EMPTY.isEmpty());
    }

    @Test
    public void variantRequiresAtLeastOnePolyphoneAndIntersectingReading() {
        PinyinTable t = table();
        assertTrue(t.variantEquivalent("长孙冲", "掌孙冲"));
        assertTrue(t.variantEquivalent("神奇村长", "神奇村掌"));
        assertFalse(t.variantEquivalent("秦寿", "禽兽"));
        assertFalse(t.variantEquivalent("长孙冲", "掌孙"));
        assertFalse(t.variantEquivalent("秦寿", "秦寿"));
        assertFalse(t.variantEquivalent(null, "秦寿"));
    }

    @Test
    public void indexResolvesExactAliasAndPolyphoneWithAbstention() {
        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("fix149_test|神奇村长", "秦寿");
        NamePhoneticIndex index = NamePhoneticIndex.build(
                Arrays.asList("长孙冲", "秦寿", "许騃痴"), aliases, table());

        assertEquals("长孙冲", index.resolveUnique("掌孙冲"));
        assertEquals("秦寿", index.resolveUnique("神奇村掌"));
        assertEquals("秦寿", index.resolveUnique("秦寿"));
        assertEquals("", index.resolveUnique("禽兽"));
        assertTrue(index.containsSurface("神奇村长"));

        PinyinTable t = PinyinTable.fromLines(Arrays.asList(
                "李=li3", "甲=zhang3,chang2", "乙=zhang3,yue4", "掌=zhang3"));
        NamePhoneticIndex ambiguous = NamePhoneticIndex.build(
                Arrays.asList("李甲", "李乙"), null, t);
        assertEquals("", ambiguous.resolveUnique("李掌"));
    }

    @Test
    public void exactMatchBeatsPolyphoneVariantAndEmptyTableOnlyExact() {
        PinyinTable t = PinyinTable.fromLines(Arrays.asList(
                "李=li3", "乐=le4,yue4", "月=yue4", "悦=yue4"));
        NamePhoneticIndex index = NamePhoneticIndex.build(
                Arrays.asList("《书》+李乐", "李月"), null, t);
        assertEquals("李月", index.resolveUnique("李月"));
        assertEquals("李乐", index.resolveUnique("李悦"));
        assertEquals(2, index.size());
        assertFalse(index.containsSurface("不存在"));

        NamePhoneticIndex exactOnly = NamePhoneticIndex.build(
                Arrays.asList("李乐"), null, PinyinTable.EMPTY);
        assertEquals("李乐", exactOnly.resolveUnique("李乐"));
        assertEquals("", exactOnly.resolveUnique("李悦"));
        assertEquals("", exactOnly.resolveUnique("李"));
    }
}
