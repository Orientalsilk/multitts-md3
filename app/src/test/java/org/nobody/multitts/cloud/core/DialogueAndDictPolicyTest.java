package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DialogueAndDictPolicyTest {

    @Test
    public void alternationAbstentionRules() {
        assertTrue(DialogueAlternationPolicy.shouldAbstainAlternation(2, false));
        assertFalse(DialogueAlternationPolicy.shouldAbstainAlternation(2, true));
        assertTrue(DialogueAlternationPolicy.shouldAbstainAlternation(3, true));
        assertFalse(DialogueAlternationPolicy.shouldAbstainAlternation(3, true, true));
        assertTrue(DialogueAlternationPolicy.shouldAbstainAlternation(6, true, true));
        assertTrue(DialogueAlternationPolicy.shouldAbstainAlternation(2, true, true, true));
    }

    @Test
    public void singleCharTitleRolesRejected() {
        assertTrue(DialogueAlternationPolicy.isDisallowedSingleCharSuffixRole(null));
        assertTrue(DialogueAlternationPolicy.isDisallowedSingleCharSuffixRole("姐"));
        assertFalse(DialogueAlternationPolicy.isDisallowedSingleCharSuffixRole("张三"));
        assertFalse(DialogueAlternationPolicy.isDisallowedSingleCharSuffixRole("A"));
    }

    @Test
    public void givenNameVocativeRules() {
        assertTrue(DialogueAlternationPolicy.isGivenNameVocative("“恪哥儿既然不想说，丽质……”", "李恪"));
        assertTrue(DialogueAlternationPolicy.isGivenNameVocative("世民，你先退下", "李世民"));
        assertFalse(DialogueAlternationPolicy.isGivenNameVocative("丽质怎么没来", "李恪"));
        assertFalse(DialogueAlternationPolicy.isGivenNameVocative("哥儿", "李"));
        assertFalse(DialogueAlternationPolicy.isGivenNameVocative("", "李恪"));
    }

    @Test
    public void placeNameDetection() {
        assertTrue(DialogueNamePolicy.isLikelyPlaceName("长乐乡"));
        assertTrue(DialogueNamePolicy.isLikelyPlaceName("长安城"));
        assertFalse(DialogueNamePolicy.isLikelyPlaceName("长安"));
        assertFalse(DialogueNamePolicy.isLikelyPlaceName(null));
    }

    @Test
    public void dictionaryGroupRespectsGenderAndAge() {
        assertTrue(VoiceDictMatchPolicy.matchesGroup("女性青年,少女", "少女", "female", "young"));
        assertFalse(VoiceDictMatchPolicy.matchesGroup("女性老年", "女性老年", "male", "middle"));
        assertTrue(VoiceDictMatchPolicy.matchesGroup("儿童", "男童", "male", "child"));
        assertFalse(VoiceDictMatchPolicy.matchesGroup("儿童", "男童", "female", "child"));
        assertFalse(VoiceDictMatchPolicy.matchesGroup("", "女性青年", "female", "young"));
    }

    @Test
    public void dictionarySceneAndAcoustic() {
        assertTrue(VoiceDictMatchPolicy.matchesScene("睡前, 新闻", " 新闻 "));
        assertFalse(VoiceDictMatchPolicy.matchesScene("睡前,新闻", "新"));
        assertTrue(VoiceDictMatchPolicy.hasAcoustic(60f, -1f, -1f, ""));
        assertTrue(VoiceDictMatchPolicy.hasAcoustic(-1f, -1f, -1f, "新闻"));
        assertFalse(VoiceDictMatchPolicy.hasAcoustic(-1f, -1f, -1f, ""));
    }
}
