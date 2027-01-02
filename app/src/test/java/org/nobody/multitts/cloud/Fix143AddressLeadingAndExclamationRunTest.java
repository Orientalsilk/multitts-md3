package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.nobody.multitts.cloud.core.DialogueTurnPolicy;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** fix143：前导语气词后的称呼门控 + 连续感叹保持说话人 + 假设旁白不换人。 */
public class Fix143AddressLeadingAndExclamationRunTest {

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
    public void leadingInterjectionThenAddressIsNotNarrationSubject() {
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "李世民待掌孙皇后与李丽质离去，沉默片刻问出内心的疑问，李世民一直认为烟花可利…",
                "“这，皇上，微臣没试过，既然皇上有意，明儿可试一试威力！”"));
    }

    @Test
    public void consecutiveExclamationRunStaysWithSameSpeaker() {
        assertTrue(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(
                "“120丈高度！”", "“200多丈爆炸范围！”"));
        assertTrue(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(
                "“200多丈爆炸范围！”", "“比炼铁炉还高的温度？”"));
        // 短应答 / 不同句式的对白不能误当成同一人
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(
                "“臣回家自尽！”", "“啊！父皇你…”"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(
                "“朕要是不给呢？”", "“臣回家自尽！”"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(
                "“启禀皇上，有，但是…”", "“爱卿有话直言！”"));
    }

    @Test
    public void hypotheticalNarrationDoesNotTurnFlip() {
        assertTrue(DialogueTurnPolicy.isHypotheticalNarration(
                "要是李世民他索要烟花玩的不当，炸了皇宫自己担待不起责任，那起爆上百米高的烟火…"));
        assertFalse(DialogueTurnPolicy.isHypotheticalNarration(
                "秦寿吞吞吐吐的话，李世民心中很是不爽。"));
    }

    @Test
    public void findsAddressedRoleInText() {
        assertEquals("秦寿", DialogueContextTracker.findAddressedRoleInContext(
                "“嗯哼~秦爱卿，烟花朕看了，马马虎虎还行，还有乎？”"));
    }
}