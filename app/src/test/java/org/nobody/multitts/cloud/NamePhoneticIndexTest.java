package org.nobody.multitts.cloud;



import org.nobody.multitts.cloud.core.PinyinTable;
import org.nobody.multitts.cloud.core.NamePhoneticIndex;
import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix150：通用多音字变体索引（跨书通用，不绑定具体书）。 */
public class NamePhoneticIndexTest {

    private static PinyinTable table() {
        return PinyinTable.fromLines(Arrays.asList(
                "长=chang2,zhang3",
                "掌=zhang3",
                "孙=sun1,xun4",
                "冲=chong1,chong4",
                "秦=qin2",
                "寿=shou4",
                "禽=qin2",
                "兽=shou4",
                "神=shen2",
                "奇=qi2",
                "村=cun1",
                "李=li3",
                "乐=le4,yue4,yao4,lao4",
                "月=yue4",
                "悦=yue4",
                "许=xu3",
                "騃=si4",
                "痴=chi1"
        ));
    }

    @After
    public void tearDown() {
        HostPinyinBridge.resetForTest();
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void polyphoneVariantAllowsChiefAndSurnameCases() {
        PinyinTable t = table();
        assertTrue(t.variantEquivalent("长孙冲", "掌孙冲"));
        assertTrue(t.variantEquivalent("神奇村长", "神奇村掌"));
        // 两个都不是多音字的普通同音字不能互通，避免“禽兽”误认“秦寿”。
        assertFalse(t.variantEquivalent("秦寿", "禽兽"));
        assertFalse(t.variantEquivalent("长孙冲", "掌孙"));
        assertFalse(t.variantEquivalent("秦寿", "秦寿"));
    }

    @Test
    public void indexUsesCurrentBookRolesAndAliasesOnly() {
        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("fix149_test|神奇村长", "秦寿");
        NamePhoneticIndex index = NamePhoneticIndex.build(
                Arrays.asList("长孙冲", "秦寿", "许騃痴"), aliases, table());

        assertEquals("长孙冲", index.resolveUnique("掌孙冲"));
        assertEquals("秦寿", index.resolveUnique("神奇村掌"));
        assertEquals("秦寿", index.resolveUnique("秦寿"));
        assertEquals("", index.resolveUnique("禽兽"));
    }

    @Test
    public void ambiguousPolyphoneCandidatesAbstain() {
        PinyinTable t = PinyinTable.fromLines(Arrays.asList(
                "李=li3", "甲=zhang3,chang2", "乙=zhang3,yue4", "掌=zhang3"));
        NamePhoneticIndex index = NamePhoneticIndex.build(
                Arrays.asList("李甲", "李乙"), null, t);
        assertEquals("", index.resolveUnique("李掌"));
    }

    @Test
    public void exactMatchBeatsPolyphoneVariant() {
        PinyinTable t = PinyinTable.fromLines(Arrays.asList(
                "李=li3", "乐=le4,yue4", "月=yue4", "悦=yue4"));
        NamePhoneticIndex index = NamePhoneticIndex.build(
                Arrays.asList("李乐", "李月"), null, t);
        assertEquals("李月", index.resolveUnique("李月"));
        assertEquals("李乐", index.resolveUnique("李悦"));
    }

    @Test
    public void vocativeRecognizesPolyphoneNameAndAlias() {
        HostPinyinBridge.setTableForTest(table());
        DialogueContextTracker.putAliasForTest("fix151_test|神奇村长", "秦寿");
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“掌孙冲，你怎么来了？”", "长孙冲"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“掌孙冲，你怎么来了？”", "秦寿"));
        // 非呼语位置不能误判成在叫自己
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“我掌孙冲今天认栽。”", "长孙冲"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“神奇村掌，你怎么看？”", "秦寿"));
    }

    @Test
    public void selfIdentityUsesPhoneticFallbackWithCurrentBookRoles() {
        HostPinyinBridge.setTableForTest(table());
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("长孙冲", "秦寿"));
        assertEquals("长孙冲",
                DialogueContextTracker.resolveSelfIdentityRole(null, "fix150_test", "“我是掌孙冲！”"));
        assertEquals("",
                DialogueContextTracker.resolveSelfIdentityRole(null, "fix150_test", "“我是禽兽！”"));
    }
}