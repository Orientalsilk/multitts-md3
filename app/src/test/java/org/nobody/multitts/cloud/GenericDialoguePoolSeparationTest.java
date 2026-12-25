package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix155/fix156：通用对话兜底池与角色绑定池分层——诊断只标通用对话，不反查成角色名。
 */
public class GenericDialoguePoolSeparationTest {

    @Test
    public void genericDialogueDiagLabelDistinguishesSingleAndRotatingPool() {
        assertEquals("通用对话轮换", DirectTtsPipeline.genericDialogueDiagLabel(2));
        assertEquals("通用对话轮换", DirectTtsPipeline.genericDialogueDiagLabel(3));
        assertEquals("通用对话", DirectTtsPipeline.genericDialogueDiagLabel(1));
        assertEquals("通用对话", DirectTtsPipeline.genericDialogueDiagLabel(0));
    }

    @Test
    public void genericDialogueLabelStillCountsAsFallbackMetric() {
        TtsDiagnostics.clear();
        TtsDiagnostics.record("多角色分段(原生)", "“今天天气不错。”", "通用对话轮换 → 奎因", "小米语音", 0L, true, "");
        TtsDiagnostics.record("多角色分段", "“今天天气不错。”", "对话(李世民) → 阿龙", "讯飞配音", 0L, true, "");
        String report = TtsDiagnostics.buildReport();
        assertTrue(report.contains("通用对话回退: 50% (1/2)"));
        TtsDiagnostics.clear();
    }

    @Test
    public void voiceOnlyPairDoesNotReverseMapRoleForDiagnostics() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        // 先把两个通用音色组成“只有音色、没有角色名”的交替对
        DialogueContextTracker.recordActiveSpeakerForTest("v_male", "对话");
        DialogueContextTracker.recordActiveSpeakerForTest("v_female", "对话");
        // 再让这两个音色在缓存里能反查到角色（模拟通用音色与书内角色同 ID）
        DialogueContextTracker.rememberSceneRoleForVoice("李世民", "v_male");
        DialogueContextTracker.rememberSceneRoleForVoice("间人皇女", "v_female");

        ArrayList<QuotedDialogueSplitTest.QSeg> segs = new ArrayList<>();
        QuotedDialogueSplitTest.QSeg q = new QuotedDialogueSplitTest.QSeg("“今天天气不错。”", true, true);
        segs.add(q);
        DialogueContextTracker.enhanceSegments(null, segs);

        assertEquals("v_male", q.e);
        assertNull("音色-only 配对不得反查成李世民/间人皇女等伪角色",
                DialogueContextTracker.getSegmentRoleHint(q));
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }
}