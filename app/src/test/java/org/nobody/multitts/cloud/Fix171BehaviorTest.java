package org.nobody.multitts.cloud;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Fix171BehaviorTest {
    @Test
    public void rulerSelfTitleIsStrongMaleCue() {
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“酒可以喝，但是寡人想知道…”"));
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“本太子自有主张！”"));
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("“寡人想知道…”"));
    }

    @Test
    public void strongTitleOverridesNarrationOnlyWhenNarrationPickedLastPairVoice() {
        assertEquals("李承乾", DialogueContextTracker.chooseNarratedOrStrongPair(
                "秦寿", "星河", "李承乾", "星河"));
        assertEquals("秦寿", DialogueContextTracker.chooseNarratedOrStrongPair(
                "秦寿", "另一音色", "李承乾", "星河"));
    }

    @Test
    public void groupSelfRoleIsExtractedButGenericGroupsAreRejected() {
        assertEquals("倭国人", DialogueContextTracker.inferGroupSelfRole(
                "“八嘎~你滴找死是不是？…是不是瞧不起我们倭国人！”"));
        assertEquals("漕帮", DialogueContextTracker.inferGroupSelfRole("“我们漕帮做事自有规矩！”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们可是魏王上宾！”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们都是自己人。”"));
    }

    @Test
    public void onlyNoAudioOfflineFailureIsRetried() {
        assertTrue(DirectTtsPipeline.isOfflineNoAudioFailure("Offline fallback completed without audio"));
        assertFalse(DirectTtsPipeline.isOfflineNoAudioFailure("Unsupported offline PCM format"));
        assertFalse(DirectTtsPipeline.isOfflineNoAudioFailure(null));
    }
}
