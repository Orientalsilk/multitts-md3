package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** fix149：自称身份/别名解析的纯 JVM 回归。 */
public class SelfIdentityResolverTest {

    @Test
    public void testExtractSelfIdentityForms() {
        assertEquals(Arrays.asList("长乐乡村掌"),
                SelfIdentityResolver.extractIdentityCandidates("“大家好，我是长乐乡村掌！”"));
        assertEquals(Arrays.asList("村掌"),
                SelfIdentityResolver.extractIdentityCandidates("本人是村掌。"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityResolver.extractIdentityCandidates("我乃秦寿是也！"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityResolver.extractIdentityCandidates("在下秦寿，见过诸位。"));
        assertEquals(Arrays.asList("秦寿"),
                SelfIdentityResolver.extractIdentityCandidates("我便是秦寿，也是长乐乡村长。"));
    }

    @Test
    public void testRejectNonIdentityPhrases() {
        assertTrue(SelfIdentityResolver.extractIdentityCandidates("我是说真的。").isEmpty());
        assertTrue(SelfIdentityResolver.extractIdentityCandidates("我是来投资的。").isEmpty());
        assertTrue(SelfIdentityResolver.extractIdentityCandidates("我是不是听错了？").isEmpty());
        assertTrue(SelfIdentityResolver.extractIdentityCandidates("我是你爹。").isEmpty());
        assertTrue(SelfIdentityResolver.extractIdentityCandidates("本人觉得此事不妥。").isEmpty());
    }

    @Test
    public void testCandidateKeysExpandTitleVariants() {
        List<String> keys = SelfIdentityResolver.candidateKeys("长乐乡村掌");
        assertTrue(keys.contains("长乐乡村掌"));
        assertTrue(keys.contains("长乐乡村长"));
        assertTrue(keys.contains("村掌"));
        assertTrue(keys.contains("村长"));
    }

    @Test
    public void testTitleSuffixVariants() {
        List<String> variants = SelfIdentityResolver.titleSuffixVariants("神奇村长");
        assertTrue(variants.contains("村长"));
        assertTrue(variants.contains("村掌"));
        assertTrue(SelfIdentityResolver.titleSuffixVariants("唐潇").isEmpty());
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