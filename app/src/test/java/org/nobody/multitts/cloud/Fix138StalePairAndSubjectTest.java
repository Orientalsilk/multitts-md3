package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/** fix138：换场清旧交替对 + 前置旁白句首主语优先。 */
public class Fix138StalePairAndSubjectTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "贾蓉", "秦叔宝", "秦寿", "袁神棍", "秦管家", "清风"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void leadingSubjectBeatsLaterObjectName() {
        String cue = "袁神棍丝毫不知道秦寿想要海扁自己，抖动着激动过度的嘴唇拉出其中一个道士说道：";
        assertEquals("袁神棍", DialogueContextTracker.resolveSingleSpeakerFromContextForTest(cue, ""));
    }

    @Test
    public void shortSubordinateClauseDoesNotBecomeSubject() {
        String role = DialogueContextTracker.resolveSingleSpeakerFromContextForTest("秦寿听了，袁神棍说道：", "");
        assertNotEquals("秦寿", role);
    }

    @Test
    public void newSceneNarrationResetsStalePair() {
        DialogueContextTracker.recordActiveSpeakerForTest("v-jr", "贾蓉");
        DialogueContextTracker.recordActiveSpeakerForTest("v-qsb", "秦叔宝");
        assertEquals("秦叔宝|贾蓉", DialogueContextTracker.pairRolesForTest());

        List<QuotedDialogueSplitTest.QSeg> segs = new ArrayList<>();
        segs.add(new QuotedDialogueSplitTest.QSeg(
                "后院炼丹房里，秦寿上看下看，袁神棍带回不少矿石，两人准备开炉炼丹。", false, true));
        DialogueContextTracker.enhanceSegments(null, segs);

        assertEquals("-|-", DialogueContextTracker.pairRolesForTest());
    }
}