package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PunctuationProsodyPolicyTest {

    @Test
    public void punctuationSignalsProduceExpectedDeltas() {
        PunctuationProsodyPolicy.Profile neutral = PunctuationProsodyPolicy.analyze("今天天气不错。");
        assertTrue(neutral.isNeutral());
        assertEquals("平稳", neutral.label);

        PunctuationProsodyPolicy.Profile ex = PunctuationProsodyPolicy.analyze("“太好了！”");
        assertEquals("感叹", ex.label);
        assertTrue(ex.speedDelta > 0 && ex.pitchDelta > 0);

        PunctuationProsodyPolicy.Profile q = PunctuationProsodyPolicy.analyze("你到底在哪？");
        assertEquals("疑问", q.label);
        assertEquals(0f, q.speedDelta, 0.001f);
        assertTrue(q.pitchDelta > 0);

        PunctuationProsodyPolicy.Profile ell = PunctuationProsodyPolicy.analyze("他慢慢走远了……");
        assertEquals("拖音", ell.label);
        assertTrue(ell.speedDelta < 0 && ell.pitchDelta < 0 && ell.pauseMs > 0);

        PunctuationProsodyPolicy.Profile dash = PunctuationProsodyPolicy.analyze("等等——别走！");
        assertEquals("感叹+停顿", dash.label);
        assertTrue(dash.pauseMs > 0);
    }

    @Test
    public void narrationScaleAndBoundsAreApplied() {
        PunctuationProsodyPolicy.Profile dlg = PunctuationProsodyPolicy.analyze("太好了！", false);
        PunctuationProsodyPolicy.Profile nar = PunctuationProsodyPolicy.analyze("太好了！", true);
        assertTrue(nar.speedDelta < dlg.speedDelta);
        assertTrue(nar.pitchDelta < dlg.pitchDelta);

        PunctuationProsodyPolicy.Profile wild =
                PunctuationProsodyPolicy.analyze("“不——不可能……怎么会这样？？？！！！”");
        assertTrue(wild.speedDelta >= -4.5f && wild.speedDelta <= 4.5f);
        assertTrue(wild.pitchDelta >= -2.0f && wild.pitchDelta <= 2.0f);
        assertTrue(wild.pauseMs >= 0 && wild.pauseMs <= 320);
    }

    @Test
    public void asciiPunctuationAndNullInputAreHandled() {
        assertTrue(PunctuationProsodyPolicy.analyze("Really?!").speedDelta > 0);
        assertTrue(PunctuationProsodyPolicy.analyze("wait...").pauseMs > 0);
        assertTrue(PunctuationProsodyPolicy.analyze("what?").pitchDelta > 0);
        assertTrue(PunctuationProsodyPolicy.analyze(null).isNeutral());
        assertTrue(PunctuationProsodyPolicy.analyze(" ").isNeutral());
        assertTrue(PunctuationProsodyPolicy.analyze("a").isNeutral());
    }

    @Test
    public void combinedDeltasStayInsideSafeEnvelope() {
        assertEquals(4.5f, PunctuationProsodyPolicy.combineSpeedDelta(4.5f, 2.5f), 0.001f);
        assertEquals(-3.5f, PunctuationProsodyPolicy.combineSpeedDelta(-3.5f, -2.2f), 0.001f);
        assertEquals(1.5f, PunctuationProsodyPolicy.combinePitchDelta(1.5f, 1.4f), 0.001f);
        assertEquals(-1.0f, PunctuationProsodyPolicy.combinePitchDelta(-1.0f, -0.5f), 0.001f);
        assertEquals(2.5f, PunctuationProsodyPolicy.combineSpeedDelta(0.0f, 2.5f), 0.001f);
    }
}
