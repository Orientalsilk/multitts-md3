package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class VoiceDictTextPolicyTest {

    @Test
    public void stripsOnlyPureNumericTrailingSuffixes() {
        assertEquals("xiaoyan", VoiceDictTextPolicy.stripIndexSuffix("xiaoyan_1"));
        assertEquals("xiaoyan", VoiceDictTextPolicy.stripIndexSuffix("xiaoyan_12"));
        assertEquals("xiaoyan_1a", VoiceDictTextPolicy.stripIndexSuffix("xiaoyan_1a"));
        assertEquals("_1", VoiceDictTextPolicy.stripIndexSuffix("_1"));
        assertEquals("abc_", VoiceDictTextPolicy.stripIndexSuffix("abc_"));
        assertNull(VoiceDictTextPolicy.stripIndexSuffix(null));
    }

    @Test
    public void extractsTwoToSixHanCharacterRunsAndTailAndNormalizedNames() {
        assertEquals(Arrays.asList("小希", "普通话"), VoiceDictTextPolicy.chineseRuns("小希-普通话_v2"));
        assertEquals(Arrays.asList("一二三四五六"), VoiceDictTextPolicy.chineseRuns("一二三四五六"));
        assertTrue(VoiceDictTextPolicy.chineseRuns("一-二").isEmpty());
        assertTrue(VoiceDictTextPolicy.chineseRuns(null).isEmpty());

        assertEquals("色名", VoiceDictTextPolicy.tailName("音色名", 2));
        assertEquals("ab", VoiceDictTextPolicy.tailName("ab", 5));
        assertEquals("", VoiceDictTextPolicy.tailName("ab", 0));
        assertEquals("", VoiceDictTextPolicy.tailName(null, 2));

        assertEquals("小希普通话", VoiceDictTextPolicy.normalizeName(" 小希（女声）· 普通话 "));
        assertEquals("", VoiceDictTextPolicy.normalizeName(null));
    }

    @Test
    public void fuzzyMatchesUniqueSuffixOrPrefixOnly() {
        assertEquals("lingguanshan", VoiceDictTextPolicy.fuzzyUniqueKey(
                Collections.singletonList("lingguanshan"), "guanshan"));
        assertEquals("guanshan", VoiceDictTextPolicy.fuzzyUniqueKey(
                Collections.singletonList("guanshan"), "lingguanshan"));
        assertNull(VoiceDictTextPolicy.fuzzyUniqueKey(
                Arrays.asList("lingguanshan", "yunguanshan"), "guanshan"));
        assertNull(VoiceDictTextPolicy.fuzzyUniqueKey(
                Collections.singletonList("alice"), "ce"));
        assertNull(VoiceDictTextPolicy.fuzzyUniqueKey(
                Collections.singletonList("guanshan"), "guanshan"));
        assertNull(VoiceDictTextPolicy.fuzzyUniqueKey(null, "guanshan"));
    }
}
