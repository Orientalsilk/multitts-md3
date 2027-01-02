package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PoolGroupPolicyTest {

    @Test
    public void normalizesEmojiPrefixesWhitespaceAndAliases() {
        assertEquals("通用", PoolGroupPolicy.normalizePoolGroupKey(null));
        assertEquals("通用", PoolGroupPolicy.normalizePoolGroupKey(""));
        assertEquals("通用", PoolGroupPolicy.normalizePoolGroupKey("  👨  "));
        assertEquals("男性青年", PoolGroupPolicy.normalizePoolGroupKey("\uFE0F👨 男性青年"));
        assertEquals("男性 青年", PoolGroupPolicy.normalizePoolGroupKey("  👨\u00A0 男性   青年  "));
        assertEquals("男性主角", PoolGroupPolicy.normalizePoolGroupKey("男主角"));
        assertEquals("女性主角", PoolGroupPolicy.normalizePoolGroupKey("女主角"));
        assertEquals("自定义组", PoolGroupPolicy.normalizePoolGroupKey("自定义组"));
    }

    @Test
    public void recognizesOnlyStandardAgeBuckets() {
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("男童"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("女童"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("男性少年"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("女性青年"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("男性中年"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("女性老年"));
        assertTrue(PoolGroupPolicy.isStandardAgeBucket("👨 男性青年"));
        assertFalse(PoolGroupPolicy.isStandardAgeBucket(null));
        assertFalse(PoolGroupPolicy.isStandardAgeBucket("男主角"));
        assertFalse(PoolGroupPolicy.isStandardAgeBucket("旁白"));
        assertFalse(PoolGroupPolicy.isStandardAgeBucket("通用"));
    }

    @Test
    public void mapsGenderAndAgeToStandardPoolGroup() {
        assertEquals("男性青年", PoolGroupPolicy.mapToStandardPoolGroup("male", "young"));
        assertEquals("女性老年", PoolGroupPolicy.mapToStandardPoolGroup("female", "elder"));
        assertEquals("男童", PoolGroupPolicy.mapToStandardPoolGroup("male", "child"));
        assertEquals("", PoolGroupPolicy.mapToStandardPoolGroup("", "young"));
        assertEquals("", PoolGroupPolicy.mapToStandardPoolGroup(null, "young"));
        assertEquals("", PoolGroupPolicy.mapToStandardPoolGroup("male", ""));
        assertEquals("", PoolGroupPolicy.mapToStandardPoolGroup("male", "unknown"));
    }

    @Test
    public void picksMismatchCurrentStandardGroup() {
        java.util.Set<String> cur = new java.util.HashSet<>(java.util.Arrays.asList("女性青年", "男主角"));
        assertEquals("", PoolGroupPolicy.pickMismatchCurrentGroup(null, "男性青年"));
        assertEquals("", PoolGroupPolicy.pickMismatchCurrentGroup(cur, ""));
        assertEquals("", PoolGroupPolicy.pickMismatchCurrentGroup(cur, null));
        assertEquals("", PoolGroupPolicy.pickMismatchCurrentGroup(cur, "女性青年"));
        assertEquals("女性青年", PoolGroupPolicy.pickMismatchCurrentGroup(cur, "男性青年"));
        java.util.Set<String> plain = new java.util.HashSet<>(java.util.Arrays.asList("男主角", "旁白"));
        assertEquals("", PoolGroupPolicy.pickMismatchCurrentGroup(plain, "男性青年"));
    }
}
