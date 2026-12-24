package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix133：对话识别收口——
 * 1) ASCII/全角直引号也拆段；
 * 2) 后置旁白主语不能把受事/提及对象当说话人；
 * 3) 混合批次（已有引号台词）里的「张三：无引号台词」也要拆；
 * 4) 首段合成失败回滚要完整恢复场景窗口、音色角色缓存、瞬态角色池和最近句列表。
 */
public class Fix133DialoguePolishTest {

    @Test
    public void asciiAndFullWidthQuotesSplitIntoSpeech() {
        String ascii = "张三说道:\"走。\"";
        List<DialogueContextTracker.SpeechSpan> s1 = DialogueContextTracker.splitQuotedNarration(ascii);
        assertEquals(2, s1.size());
        assertFalse(s1.get(0).dialogue);
        assertEquals("张三说道:", s1.get(0).text);
        assertTrue(s1.get(1).dialogue);
        assertEquals("\"走。\"", s1.get(1).text);

        String full = "李四笑道：＂好。＂";
        List<DialogueContextTracker.SpeechSpan> s2 = DialogueContextTracker.splitQuotedNarration(full);
        assertEquals(2, s2.size());
        assertTrue(s2.get(1).dialogue);
        assertEquals("＂好。＂", s2.get(1).text);

        assertTrue(DialogueContextTracker.startsWithOpenQuote("＂嗯＂"));
        assertTrue(DialogueContextTracker.endsWithCloseQuote("＂嗯＂"));
        assertEquals(1, DialogueContextTracker.countOpenQuotes("＂嗯"));
        assertEquals(1, DialogueContextTracker.countCloseQuotes("＂嗯＂"));
        assertEquals(0, DialogueContextTracker.computeQuoteStackBalance("＂嗯＂"));
    }

    @Test
    public void leadingNarrationSubjectRejectsObjectAndMentionedRole() {
        List<String> roles = new ArrayList<>();
        roles.add("张三");
        assertNull(DialogueContextTracker.extractLeadingNarrationSubject("他拍了拍张三的肩膀。", roles));
        assertNull(DialogueContextTracker.extractLeadingNarrationSubject("他想起张三说过的话。", roles));
        assertEquals("张三", DialogueContextTracker.extractLeadingNarrationSubject("张三冷哼一声。", roles));
    }

    @Test
    public void nonSpeechColonCueIsRejected() {
        assertTrue(DialogueContextTracker.isNonSpeechColonCue("他的处世之道"));
        assertTrue(DialogueContextTracker.isNonSpeechColonCue("他知道"));
        assertFalse(DialogueContextTracker.isNonSpeechColonCue("张三说道"));
        assertFalse(DialogueContextTracker.isNonSpeechColonCue("张三道"));
        assertFalse(DialogueContextTracker.isNonSpeechColonCue("他解释道"));
    }

    @Test
    public void mixedQuotedAndUnquotedColonDialoguesBothSplit() {
        DialogueContextTracker.reset();
        String a = "张三说道：“走。”";
        String b = "李四说道：等等我。";
        List<QuotedDialogueSplitTest.QSeg> segs = new ArrayList<>();
        segs.add(new QuotedDialogueSplitTest.QSeg(a, false, true));
        segs.add(new QuotedDialogueSplitTest.QSeg(b, false, true));
        DialogueContextTracker.enhanceSegments(null, segs);
        assertEquals(4, segs.size());
        assertFalse(segs.get(0).b);
        assertTrue(segs.get(1).b);
        assertFalse(segs.get(2).b);
        assertTrue(segs.get(3).b);
        StringBuilder all = new StringBuilder();
        for (QuotedDialogueSplitTest.QSeg s : segs) all.append(s.d);
        assertEquals(a + b, all.toString());
        DialogueContextTracker.reset();
    }

    @Test
    public void rollbackRestoresRecentSegmentsAndSceneRoleCache() {
        DialogueContextTracker.reset();
        int beforeCount = DialogueContextTracker.getRecentSegments().size();
        DialogueContextTracker.StateSnapshot before = DialogueContextTracker.captureStateSnapshot();
        DialogueContextTracker.notePlayedSegment("临时失败句", "张三", "voice-temp", "测试书");
        DialogueContextTracker.rememberSceneRoleForVoice("李四", "voice-temp");
        assertNotNull(DialogueContextTracker.getSceneRoleForVoiceForTest("voice-temp"));
        assertTrue(DialogueContextTracker.rollbackIfUnchanged(before, before));
        assertEquals(beforeCount, DialogueContextTracker.getRecentSegments().size());
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("voice-temp"));
        boolean found = false;
        for (DialogueContextTracker.RecentSegment seg : DialogueContextTracker.getRecentSegments()) {
            if ("临时失败句".equals(seg.text)) found = true;
        }
        assertFalse(found);
        DialogueContextTracker.reset();
    }
}