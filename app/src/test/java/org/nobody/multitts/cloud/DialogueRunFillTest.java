package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * 对白块补位：宿主切出来的连续对话块，块内只要有 1~2 个已定说话人，
 * 就把中间没定的按交替补齐；真群戏（3 种以上）一个字都不改。
 */
public class DialogueRunFillTest {

    @Test
    public void allEmptyWithOnlyAnchorGivesSameVoice() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{null, null, null}, "V_A", null);
        assertArrayEquals(new String[]{"V_A", "V_A", "V_A"}, out);
    }

    @Test
    public void allEmptyWithAnchorAndAltAlternates() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{null, null, null, null}, "V_A", "V_B");
        assertArrayEquals(new String[]{"V_A", "V_B", "V_A", "V_B"}, out);
    }

    @Test
    public void twoKnownAlternateIntoGaps() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{"V_A", null, null, "V_B"}, "V_A", "V_B");
        assertArrayEquals(new String[]{"V_A", "V_B", "V_A", "V_B"}, out);
    }

    @Test
    public void backfillsBeforeFirstKnown() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{null, null, "V_A"}, "V_A", "V_B");
        assertArrayEquals(new String[]{"V_A", "V_B", "V_A"}, out);
    }

    @Test
    public void singleKnownWithoutAltFillsEverything() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{"V_A", null, null}, null, null);
        assertArrayEquals(new String[]{"V_A", "V_A", "V_A"}, out);
    }

    @Test
    public void singleKnownWithAltAlternates() {
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{"V_A", null, null}, null, "V_B");
        assertArrayEquals(new String[]{"V_A", "V_B", "V_A"}, out);
    }

    @Test
    public void groupSceneOfThreeIsNeverTouched() {
        String[] in = new String[]{"V_A", null, "V_B", null, "V_C"};
        String[] out = DialogueContextTracker.planDialogueRunFill(in, "V_X", "V_Y");
        assertArrayEquals(new String[]{"V_A", null, "V_B", null, "V_C"}, out);
        assertNull(out[1]);
        assertNull(out[3]);
    }

    @Test
    public void emptyOrSingleInputIsSafe() {
        assertEquals(0, DialogueContextTracker.planDialogueRunFill(new String[0], "V_A", null).length);
        assertNull(DialogueContextTracker.planDialogueRunFill(null, "V_A", null));
        assertArrayEquals(new String[]{"V_A"},
                DialogueContextTracker.planDialogueRunFill(new String[]{"V_A"}, "V_X", null));
    }

    @Test
    public void alternateOfDegradesToSingleVoice() {
        assertEquals("V_A", DialogueContextTracker.alternateOf("V_A", "V_A", null));
        assertEquals("V_B", DialogueContextTracker.alternateOf("V_A", "V_A", "V_B"));
        assertEquals("V_A", DialogueContextTracker.alternateOf("V_B", "V_A", "V_B"));
    }

    @Test
    public void tailAnchorFillsBackwardsFromCue() {
        // 「……。侯军道」这种提示词在块尾：最后一句应落在 anchor 上
        String[] out = DialogueContextTracker.planDialogueRunFill(
                new String[]{null, null, null, null}, "V_侯军", "V_秦寿", true);
        assertArrayEquals(new String[]{"V_秦寿", "V_侯军", "V_秦寿", "V_侯军"}, out);
        // 同样四句、没有块尾依据时从块首起算
        String[] out2 = DialogueContextTracker.planDialogueRunFill(
                new String[]{null, null, null, null}, "V_侯军", "V_秦寿", false);
        assertArrayEquals(new String[]{"V_侯军", "V_秦寿", "V_侯军", "V_秦寿"}, out2);
    }
}
