package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class SelfIdentityPolicyTest {

    @Test
    public void extractsSelfIdentityForms() {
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
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates(null).isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("   ").isEmpty());
    }

    @Test
    public void rejectsNonIdentityPhrases() {
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是说真的。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是来投资的。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是不是听错了？").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("我是你爹。").isEmpty());
        assertTrue(SelfIdentityPolicy.extractIdentityCandidates("本人觉得此事不妥。").isEmpty());
    }

    @Test
    public void expandsCandidateKeysAndTitleVariants() {
        List<String> keys = SelfIdentityPolicy.candidateKeys("长乐乡村掌");
        assertTrue(keys.contains("长乐乡村掌"));
        assertTrue(keys.contains("长乐乡村长"));
        assertTrue(keys.contains("村掌"));
        assertTrue(keys.contains("村长"));
        assertTrue(SelfIdentityPolicy.candidateKeys(null).isEmpty());
        assertTrue(SelfIdentityPolicy.candidateKeys("").isEmpty());

        List<String> variants = SelfIdentityPolicy.titleSuffixVariants("神奇村长");
        assertTrue(variants.contains("村长"));
        assertTrue(variants.contains("村掌"));
        assertTrue(SelfIdentityPolicy.titleSuffixVariants("唐潇").isEmpty());
    }

    @Test
    public void normalizesVariantsAndStripsLocality() {
        assertEquals("村长", SelfIdentityPolicy.normalizeVariants("村掌"));
        assertEquals("乡长", SelfIdentityPolicy.normalizeVariants("乡掌"));
        assertEquals("师父", SelfIdentityPolicy.normalizeVariants("师傅"));
        assertEquals("师父", SelfIdentityPolicy.normalizeVariants("师付"));
        assertEquals("村长", SelfIdentityPolicy.stripLocality("长乐乡村长"));
        assertEquals("", SelfIdentityPolicy.stripLocality("唐潇"));
        assertEquals("", SelfIdentityPolicy.normalizeVariants(null));
        assertEquals("", SelfIdentityPolicy.stripLocality(null));
    }

    @Test
    public void extractsOnlyBoundaryProtectedSurnameSelfReferences() {
        assertTrue(SelfIdentityPolicy.extractSurnameSelfReferences("“某某人来了，秦某地。”").isEmpty());
        assertEquals(Arrays.asList("秦", "张"), SelfIdentityPolicy.extractSurnameSelfReferences(
                "“秦某感谢诸位，张某先行告辞。”"));
        assertEquals(Arrays.asList("秦"), SelfIdentityPolicy.extractSurnameSelfReferences(
                "“我秦某今日在此。”"));
        assertTrue(SelfIdentityPolicy.extractSurnameSelfReferences(null).isEmpty());
    }
}
