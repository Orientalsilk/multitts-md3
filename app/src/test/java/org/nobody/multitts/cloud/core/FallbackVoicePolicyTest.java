package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public class FallbackVoicePolicyTest {

    private static final List<String> CANDIDATES = Arrays.asList("male-a", "male-b", "male-c");

    @Test
    public void sameRoleAlwaysGetsSameFallbackVoice() {
        String first = FallbackVoicePolicy.pick(CANDIDATES, "李世民");
        for (int i = 0; i < 20; i++) {
            assertEquals(first, FallbackVoicePolicy.pick(CANDIDATES, "李世民"));
        }
    }

    @Test
    public void differentRolesSpreadAcrossAvailableVoices() {
        Set<String> picked = new HashSet<>();
        for (String role : Arrays.asList("李世民", "秦寿", "李丽质", "掌孙皇后", "秦叔宝")) {
            picked.add(FallbackVoicePolicy.pick(CANDIDATES, role));
        }
        assertTrue(picked.size() >= 2);
    }

    @Test
    public void blankRoleKeepsOldFirstCandidateBehavior() {
        assertEquals("male-a", FallbackVoicePolicy.pick(CANDIDATES, null));
        assertEquals("male-a", FallbackVoicePolicy.pick(CANDIDATES, "  "));
        assertNull(FallbackVoicePolicy.pick(Collections.<String>emptyList(), "李世民"));
        assertNull(FallbackVoicePolicy.pick(null, "李世民"));
    }

    @Test
    public void stableHashDoesNotDependOnJdkStringHash() {
        assertEquals(0, FallbackVoicePolicy.stableHash(""));
        assertEquals('a', FallbackVoicePolicy.stableHash("a"));
        assertEquals(31 * 'a' + 'b', FallbackVoicePolicy.stableHash("ab"));
    }
}
