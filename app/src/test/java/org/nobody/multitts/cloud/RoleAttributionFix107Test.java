package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix107：角色归属五类真机问题的回归（角色名抽错、女声读“爹爹”、引号台词掉旁白）。
 */
public class RoleAttributionFix107Test {

    @Test
    public void knownRoleInNextNarrationBeatsTruncatedAttribute() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("钱羽馨", "钱老爷子"));
        String prev = "秦寿笑眯眯地岔开话题。";
        String next = "双目精光乍现的钱老爷子，吕须反问起钱羽馨意见。";
        assertEquals("钱老爷子",
                DialogueContextTracker.resolveSingleSpeakerFromContextForTest(prev, next));
        assertEquals("钱老爷子",
                DialogueContextTracker.guessTransientSpeakerNameForTest(prev, next));
        DialogueContextTracker.reset();
    }

    @Test
    public void elderSelfCueAndDaughterVocativeAreDistinguished() {
        assertTrue(DialogueContextTracker.looksLikeElderToDaughter(
                "“闺女，相信爹爹的安排，爹爹经商一辈子…”"));
        assertFalse("开头先喊爹爹的是女儿在说话",
                DialogueContextTracker.looksLikeElderToDaughter("“爹爹，女儿想不明白…”"));
        assertFalse("只是询问女儿、没有自称爹爹，不能当成长辈自称线索",
                DialogueContextTracker.looksLikeElderToDaughter("“闺女，那你觉得你如意郎君如何？”"));
    }

    @Test
    public void elderSelfCueResolvesFatherFromFollowingNarration() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("钱羽馨", "钱老爷子"));
        String prev = "钱羽馨低头摩挲着衣角，默不作声。";
        String next = "钱老爷子收起厚厚的账本，轻笑着开解低头沉默不语的爱女。";
        assertEquals("钱老爷子",
                DialogueContextTracker.resolveElderRoleFromContextForTest(prev, next));
        DialogueContextTracker.reset();
    }

    @Test
    public void queriedDaughterInNarrationIsNotTakenAsSpeaker() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("钱羽馨", "钱老爷子"));
        // 「问起钱羽馨意见」里钱羽馨是宾语，不能抢成说话人；更不能用截断的修饰语“双目精光乍”
        assertNull(DialogueContextTracker.resolveSingleSpeakerFromContextForTest(
                "秦寿笑眯眯地岔开话题。",
                "吕须反问起钱羽馨意见。"));
        DialogueContextTracker.reset();
    }

    @Test
    public void unknownShortQuotedSpeechStaysDialogueInsteadOfNarration() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("钱羽馨", "钱老爷子"));
        ArrayList<QuotedDialogueSplitTest.QSeg> segs = new ArrayList<>();
        segs.add(new QuotedDialogueSplitTest.QSeg("“油腔滑调！”", false, true));
        DialogueContextTracker.enhanceSegments(null, segs);
        assertEquals(1, segs.size());
        assertTrue("引号台词即使没归属到角色，也必须保持对话（走通用对话音）而不是旁白", segs.get(0).b);
        assertNull("未归属时交给通用对话音，不能硬塞旁白音色", segs.get(0).e);
        DialogueContextTracker.reset();
    }

    @Test
    public void strongKnownRoleRebuildsStalePairFromPreviousScene() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("钱羽馨", "钱老爷子"));
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "钱羽馨");
        DialogueContextTracker.recordActiveSpeakerForTest("v_kenny", "肯尼"); // 前章残留角色占住配对
        DialogueContextTracker.recordActiveSpeakerForTest("v_qin", "钱羽馨");
        assertEquals("v_qin|v_kenny|v_qin", DialogueContextTracker.alternationStateForTest());

        // 旁白/自称线索明确钉死 钱老爷子，说满 2 句后应重建配对，而不是被旧配对挡着
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qian", "钱老爷子");
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qian", "钱老爷子");
        assertEquals("v_qian|-|v_qian", DialogueContextTracker.alternationStateForTest());

        // 下一句明确的 钱羽馨 自动补成另一位，交替下一句回到 钱老爷子
        DialogueContextTracker.recordActiveSpeakerStrongForTest("v_qin", "钱羽馨");
        assertEquals("v_qin|v_qian|v_qin", DialogueContextTracker.alternationStateForTest());
        assertEquals("v_qian", DialogueContextTracker.inferNextSpeaker());
        DialogueContextTracker.reset();
    }

    @Test
    public void genericDialogueFallbackFollowsHostRotateSemantics() {
        // fix155：恢复宿主 R6/p 语义——同段续句沿用当前槽位，flagA 新段才前进一格取模。
        assertEquals(0, DirectTtsPipeline.resolveGenericDialoguePoolIndex(-1, true, 3));
        assertEquals(1, DirectTtsPipeline.resolveGenericDialoguePoolIndex(0, true, 3));
        assertEquals(2, DirectTtsPipeline.resolveGenericDialoguePoolIndex(2, false, 3));
        assertEquals(0, DirectTtsPipeline.resolveGenericDialoguePoolIndex(2, true, 3));
        assertEquals(0, DirectTtsPipeline.resolveGenericDialoguePoolIndex(5, false, 3));
        assertEquals(0, DirectTtsPipeline.resolveGenericDialoguePoolIndex(5, true, 3));
        assertEquals(-1, DirectTtsPipeline.resolveGenericDialoguePoolIndex(0, true, 0));
    }
}
