package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.nobody.multitts.cloud.core.SelfIdentityPolicy;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix153：「秦郎」这类姓+单字亲称呼语，以及「秦某」这类古白话自称的通用解析。 */
public class AddressAndSurnameIdentityTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "秦寿", "秦叔宝", "许姓村民", "钱羽馨", "仙儿"));
        DialogueContextTracker.bindRoleVoiceForTest("秦寿", "v_qin");
        DialogueContextTracker.bindRoleVoiceForTest("秦叔宝", "v_qinshubao");
        DialogueContextTracker.bindRoleVoiceForTest("许姓村民", "v_xu");
        DialogueContextTracker.bindRoleVoiceForTest("钱羽馨", "v_qian");
        DialogueContextTracker.bindRoleVoiceForTest("仙儿", "v_xian");
        DialogueContextTracker.putAliasForTest("秦寿", "秦寿");
        DialogueContextTracker.putAliasForTest("神奇村长", "秦寿");
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void surnamePlusHonorificIsRecognizedAsVocative() {
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“秦郎，这些恶鬼不会吃完就跑了吧？”", "秦寿"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“秦郎，这些恶鬼不会吃完就跑了吧？”", "钱羽馨"));
        // 句中普通“秦郎”不是呼语
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“我听说秦郎昨天去了长安。”", "秦寿"));
    }

    @Test
    public void addressingPairMemberFlipsFallbackToOtherMember() {
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_xu", "许姓村民");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        assertEquals("v_qin|v_xu|v_qin", DialogueContextTracker.alternationStateForTest());
        // 秦郎 = 秦寿，被叫的人不能是自己；回退应切给配对另一方，而不是继续塞给秦寿。
        assertEquals("v_xu", DialogueContextTracker.suggestDialogueFallbackVoice(
                null, "“秦郎，这些恶鬼不会吃完就跑了吧？”"));
    }

    @Test
    public void surnameSelfReferenceResolvesUniquePairMember() {
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_xu", "许姓村民");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        assertEquals("秦寿", DialogueContextTracker.resolveSelfIdentityRole(
                null, "", "“嗯哼，秦某感谢大伙们对长乐乡的支持！”"));
    }

    @Test
    public void surnameSelfReferenceAbstainsWhenSurnameAmbiguous() {
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qinshubao", "秦叔宝");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        // 配对、场景和角色库里都有两个姓秦的，不能猜。
        assertEquals("", DialogueContextTracker.resolveSelfIdentityRole(
                null, "", "“秦某感谢诸位！”"));
    }

    @Test
    public void surnameReferenceExtractorRejectsGenericWords() {
        assertTrue(SelfIdentityPolicy.extractSurnameSelfReferences("“某某人来了，秦某地。”").isEmpty());
        assertEquals(Arrays.asList("秦", "张"), SelfIdentityPolicy.extractSurnameSelfReferences(
                "“秦某感谢诸位，张某先行告辞。”"));
    }
}
