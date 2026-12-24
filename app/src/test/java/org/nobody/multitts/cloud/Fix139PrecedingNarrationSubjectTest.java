package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** fix139：前句旁白句首主语推断说话人。 */
public class Fix139PrecedingNarrationSubjectTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "秦寿", "唐友翁", "贺明", "李漱", "旺财"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void leadingSubjectOfPreviousNarrationIsSpeaker() {
        String prev = "秦寿大气一挥，败家十足的话直让唐友翁一阵无语，两个泥匠工看向唐友翁的时候。";
        assertEquals("秦寿", DialogueContextTracker.inferPrecedingNarrationSubject(
                prev, "“烧足两个时辰，等冷却明天拿成品过来！”"));
        assertEquals("李漱", DialogueContextTracker.inferPrecedingNarrationSubject(
                "李漱一手指着自己成乞丐装的宫衣，全拜旺财所赐。", "“这笔账怎么算？”"));
    }

    @Test
    public void vocativeReplyIsNotGivenToLeadingNarrationSubject() {
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "秦寿无语了，看着两个泥匠工加入的木柴。", "“嗯？村掌，那用神么烧？”"));
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "唐友翁一脸惊讶看向秦寿。", "“是，村掌！”"));
    }
}