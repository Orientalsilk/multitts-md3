package org.nobody.multitts.cloud;

import org.junit.Test;
import org.nobody.multitts.cloud.core.SelfIdentityPolicy;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** fix149：自称身份/别名解析的纯 JVM 回归。 */
public class SelfIdentityPolicyTest {

    @Test
    public void testExtractSelfIdentityForms() {
        assertEquals(Arrays.asList("长乐乡村掌"),
                SelfIdentityPolicy.extractIdentityCandidates("“大家好，我是长乐乡村掌！”"));
        assertEquals(Arrays.asList("村掌"),
                SelfIdentityPolicy.extractIdentityCandidates("本人是村掌。"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityPolicy.extractIdentityCandidates("我乃秦寿是也！"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityPolicy.extractIdentityCandidates("在下秦寿，见过诸位。"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityPolicy.extractIdentityCandidates("我便是秦寿，也是长乐乡村长。"));
    }

    @Test
    public void testRejectNonIdentityPhrases() {
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是说真的。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是来投资的。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是不是听错了？").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是你爹。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("本人觉得此事不妥。").isEmpty());
    }

    @Test
    public void testCandidateKeysExpandTitleVariants() {
        List<String> keys = SelfIdentityPolicy.candidateKeys("长乐乡村掌");
        assertTrue(keys.contains("长乐乡村掌"));
        assertTrue(keys.contains("长乐乡村长"));
        assertTrue(keys.contains("村掌"));
        assertTrue(keys.contains("村长"));
    }

    @Test
    public void testTitleSuffixVariants() {
        List<String> variants = SelfIdentityPolicy.titleSuffixVariants("神奇村长");
        assertTrue(variants.contains("村长"));
        assertTrue(variants.contains("村掌"));
        assertTrue(SelfIdentityPolicy.titleSuffixVariants("唐潇").isEmpty());
    }

    @Test
    public void testVocativeTitleAliasRecognizesAddressedRole() {
        DialogueContextTracker.putAliasForTest("fix149_test|神奇村长", "秦寿");
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“村掌，请问如何合作法？”", "秦寿"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“村掌，请问如何合作法？”", "许騃痴"));
    }
}