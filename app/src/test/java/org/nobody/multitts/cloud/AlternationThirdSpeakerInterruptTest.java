package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * fix152：群戏里第三位被强线索确认的角色打断双人交替对后，配对先弃权，等 A/B 成员重新被明确命中再恢复。
 */
public class AlternationThirdSpeakerInterruptTest {

    private static void resetAll() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void strongThirdSpeakerInterruptsPairAndMemberResumes() {
        resetAll();
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_tang", "许姓村民");
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qin", "秦寿");
        assertEquals("v_qin|v_tang|v_qin", DialogueContextTracker.alternationStateForTest());
        assertFalse(DialogueContextTracker.isPairInterruptedByThirdForTest());

        // 钱羽馨由旁白主语/宿主显式等强线索确认：配对不被替换，但进入打断状态
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qian", "钱羽馨");
        assertEquals("v_qin|v_tang|v_qin", DialogueContextTracker.alternationStateForTest());
        assertTrue(DialogueContextTracker.isPairInterruptedByThirdForTest());
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(3, true, true, true));

        // A/B 成员重新被强线索命中，打断状态解除
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_tang", "许姓村民");
        assertFalse(DialogueContextTracker.isPairInterruptedByThirdForTest());
        assertEquals("v_tang|v_qin|v_tang", DialogueContextTracker.alternationStateForTest());
        resetAll();
    }

    @Test
    public void weakStrangerStillDoesNotInterruptPair() {
        resetAll();
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_tang", "许姓村民");
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qin", "秦寿");

        // 普通路人（非强线索）不能打断配对，保持 fix101 的相位稳定语义
        DialogueContextTracker.recordActiveSpeakerForTest("v_guo", "国公爷");
        assertFalse(DialogueContextTracker.isPairInterruptedByThirdForTest());
        assertEquals("v_qin|v_tang|v_qin", DialogueContextTracker.alternationStateForTest());
        resetAll();
    }

    @Test
    public void fourArgPolicyKeepsLegacyBehaviorWhenNotInterrupted() {
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(2, false, true, false));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(6, true, true, false));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(3, true, false, false));
        assertFalse(DialogueContextTracker.shouldAbstainAlternation(3, true, true, false));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(2, true, true, true));
    }
}