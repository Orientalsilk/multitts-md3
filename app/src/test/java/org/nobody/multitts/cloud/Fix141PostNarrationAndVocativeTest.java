package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix141：后置旁白句首主语优先 + 句中呼唤不算说话人。 */
public class Fix141PostNarrationAndVocativeTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "李世民", "薛高", "长孙皇后", "秦寿"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void postNarrationLeadingSubjectBeatsLaterMention() {
        assertEquals("薛高", DialogueContextTracker.resolveSingleSpeakerFromContextForTest(
                "“太子呢？”",
                "太监薛高胆颤的话，差点气得李世民吐血，长孙皇后看过来的时候马上收敛起脾气。"));
    }

    @Test
    public void midSentenceVocativeRejectsCandidateAsSpeaker() {
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“没神么，薛高，人全撤了，换秦家小子今儿顶着！”", "薛高"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“薛高，快过来！”", "薛高"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“我薛高今天认栽。”", "薛高"));
    }
}