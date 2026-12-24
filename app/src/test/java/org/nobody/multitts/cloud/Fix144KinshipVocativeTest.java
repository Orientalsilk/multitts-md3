package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** fix144：亲属称谓回指（“父皇”→此前确认的皇子/公主），不把称呼对象当说话人。 */
public class Fix144KinshipVocativeTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "李世民", "秦寿", "李丽质", "掌孙皇后"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void learnsKinshipSpeakerFromSelfReportAndResolvesExclamation() {
        DialogueContextTracker.noteKinshipSpeakerHint(
                "“启禀父皇母后，丽质见过寿…秦将军烟花，比石末还要大…”",
                "李丽质", "女青年-晓晓");
        assertEquals("李丽质", DialogueContextTracker.resolveKinshipVocativeRole("“啊！父皇你…”"));
    }

    @Test
    public void ignoresOrdinaryMentionNotUsedAsVocative() {
        DialogueContextTracker.noteKinshipSpeakerHint(
                "“启禀父皇母后，丽质见过…”", "李丽质", "女青年-晓晓");
        assertNull(DialogueContextTracker.resolveKinshipVocativeRole("“父皇驾崩之后…”"));
    }

    @Test
    public void doesNotOverrideElderSelfReference() {
        DialogueContextTracker.noteKinshipSpeakerHint(
                "“启禀父皇母后，丽质见过…”", "李丽质", "女青年-晓晓");
        assertNull(DialogueContextTracker.resolveKinshipVocativeRole("“父皇，朕自有主张！”"));
    }

    @Test
    public void resetClearsLearnedKinshipSpeaker() {
        DialogueContextTracker.noteKinshipSpeakerHint(
                "“启禀父皇母后，丽质见过…”", "李丽质", "女青年-晓晓");
        DialogueContextTracker.reset();
        assertNull(DialogueContextTracker.resolveKinshipVocativeRole("“啊！父皇你…”"));
    }
}