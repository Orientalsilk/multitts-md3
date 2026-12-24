package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** fix145：回退离线音色按角色稳定分散，避免降级后多个同性别角色撞同一个音色。 */
public class FallbackVoiceSelectorTest {

    private static final List<String> CANDIDATES = Arrays.asList("male-a", "male-b", "male-c");

    @Test
    public void sameRoleAlwaysGetsSameFallbackVoice() {
        String first = FallbackVoiceSelector.pick(CANDIDATES, "李世民");
        for (int i = 0; i < 20; i++) {
            assertEquals(first, FallbackVoiceSelector.pick(CANDIDATES, "李世民"));
        }
    }

    @Test
    public void differentRolesSpreadAcrossAvailableVoices() {
        java.util.Set<String> picked = new java.util.HashSet<>();
        for (String role : Arrays.asList("李世民", "秦寿", "李丽质", "掌孙皇后", "秦叔宝")) {
            picked.add(FallbackVoiceSelector.pick(CANDIDATES, role));
        }
        assertTrue("至少应分散到 2 个离线音色，不能全落第一个", picked.size() >= 2);
    }

    @Test
    public void blankRoleKeepsOldFirstCandidateBehavior() {
        assertEquals("male-a", FallbackVoiceSelector.pick(CANDIDATES, null));
        assertEquals("male-a", FallbackVoiceSelector.pick(CANDIDATES, "  "));
        assertEquals(null, FallbackVoiceSelector.pick(java.util.Collections.<String>emptyList(), "李世民"));
    }
}