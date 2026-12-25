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

    @Test
    public void dialogueRunFillDoesNotReverseMapGenericPoolRoles() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        DialogueContextTracker.recordActiveSpeakerForTest("v_male", "对话");
        DialogueContextTracker.recordActiveSpeakerForTest("v_female", "对话");
        DialogueContextTracker.rememberSceneRoleForVoice("李世民", "v_male");
        DialogueContextTracker.rememberSceneRoleForVoice("间人皇女", "v_female");

        ArrayList<Object> segs = new ArrayList<>();
        segs.add(new DialogueRunFillIntegrationTest.Seg(true, "“120丈高度！”", null));
        segs.add(new DialogueRunFillIntegrationTest.Seg(true, "“200多丈爆炸范围！”", null));
        int filled = DialogueContextTracker.fillDialogueRunsCore(
                segs, DialogueRunFillIntegrationTest.Seg.class, null, "测试书", "v_male", "v_female", false);
        assertEquals(2, filled);
        assertNull("块级补位不得把通用池音色反查成李世民",
                DialogueContextTracker.getSegmentRoleHint(segs.get(0)));
        assertNull("块级补位不得把通用池音色反查成间人皇女",
                DialogueContextTracker.getSegmentRoleHint(segs.get(1)));
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void consecutiveExclamationRunDoesNotReverseMapGenericPoolRole() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        DialogueContextTracker.recordActiveSpeakerForTest("v_male", "对话");
        DialogueContextTracker.recordActiveSpeakerForTest("v_female", "对话");

        // 第一批：先让一条感叹句成为 sLastDialogueText
        ArrayList<QuotedDialogueSplitTest.QSeg> batch1 = new ArrayList<>();
        batch1.add(new QuotedDialogueSplitTest.QSeg("“120丈高度！”", true, true));
        DialogueContextTracker.enhanceSegments(null, batch1);

        // 上句说话人变成不在交替对里的通用/临时音色，且缓存里能反查到李世民
        DialogueContextTracker.recordActiveSpeakerForTest("v_listener", "对话");
        DialogueContextTracker.rememberSceneRoleForVoice("李世民", "v_listener");

        // 第二批：单独一句连续感叹，走“保持上句说话人”分支
        ArrayList<QuotedDialogueSplitTest.QSeg> batch2 = new ArrayList<>();
        QuotedDialogueSplitTest.QSeg second = new QuotedDialogueSplitTest.QSeg("“200多丈爆炸范围！”", true, true);
        batch2.add(second);
        DialogueContextTracker.enhanceSegments(null, batch2);

        assertEquals("v_listener", second.e);
        assertNull("连续感叹沿用通用/临时音色时不得反查成李世民",
                DialogueContextTracker.getSegmentRoleHint(second));
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

}