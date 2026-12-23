package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * fix101：真机日志「4 句切给 3 个人」与「通用对话回退 90%」两条现象的口径锁。
 */
public class AlternationPhaseAndFallbackMetricTest {

    private static void resetAll() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void passingStrangerDoesNotFlipThePair() {
        resetAll();
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_tang", "唐友翁");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        // 配对是 秦寿/唐友翁，上一句秦寿 → 下一句应是唐友翁
        assertEquals("v_tang", DialogueContextTracker.inferNextSpeaker());

        // 一句路人（国公爷）插进来：不能顶掉配对，也不能翻转相位
        DialogueContextTracker.recordActiveSpeakerForTest("v_guo", "国公爷");
        assertEquals("v_tang", DialogueContextTracker.inferNextSpeaker());
        assertEquals("v_qin|v_tang|v_qin", DialogueContextTracker.alternationStateForTest());
        resetAll();
    }

    @Test
    public void repeatedThirdSpeakerReplacesWeakerPairMember() {
        resetAll();
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_tang", "唐友翁");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "秦寿");
        // 秦寿 3 句、唐友翁 1 句：说满 2 句的第三人可以顶掉较弱的一方
        DialogueContextTracker.recordActiveSpeakerForTest("v_guo", "国公爷");
        assertEquals("v_qin|v_tang|v_qin", DialogueContextTracker.alternationStateForTest());
        DialogueContextTracker.recordActiveSpeakerForTest("v_guo", "国公爷");
        assertEquals("v_guo|v_qin|v_guo", DialogueContextTracker.alternationStateForTest());
        resetAll();
    }

    @Test
    public void emptyPairYieldsNull() {
        resetAll();
        assertNull(DialogueContextTracker.inferNextSpeaker());
        DialogueContextTracker.recordActiveSpeakerForTest("v_a", "甲");
        assertNull(DialogueContextTracker.inferNextSpeaker());
        resetAll();
    }

    @Test
    public void namedDialogueIsNotCountedAsGenericFallback() {
        TtsDiagnostics.clear();
        TtsDiagnostics.record("多角色分段", "“傻孩儿，娘怎么会怪你？”", "对话(魏玉) → 男中年-莫远", "火山翻译", 1L, true, "");
        TtsDiagnostics.record("多角色分段", "“有控先！”", "对话 → 青年男反卷青年", "字节跳动", 1L, true, "");
        TtsDiagnostics.record("多角色分段", "秦寿头也不回", "旁白 → 旁白云希", "MS", 1L, true, "");
        assertEquals(2L, TtsDiagnostics.dialogueTotalForTest());
        assertEquals(1L, TtsDiagnostics.dialogueFallbackForTest());
        TtsDiagnostics.clear();
    }
}
