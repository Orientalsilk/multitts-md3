package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.*;

/**
 * fix128：日志里“本王被配成晓晓”“恪哥儿……丽质被读成李恪”“双人交替只写音色不写角色”回归。
 */
public class Fix128DialogueRegressionTest {

    @After
    public void tearDown() {
        DialogueContextTracker.reset();
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void selfGenderCuesCoverPrinceAndRoyalFemale() {
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("“避开长公主，速速去长乐乡，通告本王结拜兄长，有麻烦，自求多福！”"));
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("本官今日定要查个明白"));
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("朕意已决"));
        assertEquals("female", DialogueContextTracker.inferSelfGenderCue("本宫今日累了"));
        assertEquals("female", DialogueContextTracker.inferSelfGenderCue("本妃不答应"));
    }

    @Test
    public void givenNamePlusGeErIsRecognizedAsVocative() {
        assertTrue(DialogueContextTracker.isGivenNameVocative(
                "“恪哥儿既然不想说，丽质搓搓逼人也无趣，打搅了！”", "李恪"));
        assertFalse(DialogueContextTracker.isGivenNameVocative(
                "“恪哥儿既然不想说，丽质搓搓逼人也无趣，打搅了！”", "李丽质"));
    }

    @Test
    public void addressingPairMemberSwitchesSpeakerToTheOtherOne() {
        DialogueContextTracker.recordActiveSpeakerForTest("v_ke", "李恪");
        DialogueContextTracker.recordActiveSpeakerForTest("v_fu", "李丽质");
        // 当前配对 A=李丽质 / B=李恪；句子称呼李恪并自称丽质 → 应给李丽质的音色。
        String text = "“恪哥儿既然不想说，丽质搓搓逼人也无趣，打搅了！”";
        assertEquals("v_fu", DialogueContextTracker.suggestDialogueFallbackVoice(null, text));
    }

    @Test
    public void alternationBranchWritesRoleHintForDiagnostics() {
        DialogueContextTracker.reset();
        DialogueContextTracker.recordActiveSpeakerForTest("v_ke", "李恪");
        DialogueContextTracker.recordActiveSpeakerForTest("v_fu", "李丽质");
        ArrayList<QuotedDialogueSplitTest.QSeg> segs = new ArrayList<>();
        QuotedDialogueSplitTest.QSeg q = new QuotedDialogueSplitTest.QSeg(
                "“恪哥儿既然不想说，丽质搓搓逼人也无趣，打搅了！”", true, true);
        segs.add(q);
        DialogueContextTracker.enhanceSegments(null, segs);
        assertEquals("v_fu", q.e);
        assertEquals("李丽质", DialogueContextTracker.getSegmentRoleHint(q));
    }
}
