package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * fix103：标点韵律（全局通用）。只看标点：感叹提速提调、问号微扬、省略号/破折号放慢留白、长句逗号密略提速。
 */
public class PunctuationProsodyTest {

    @Test
    public void plainStatementStaysNeutral() {
        PunctuationProsody.Profile p = PunctuationProsody.analyze("今天天气不错。");
        assertTrue(p.isNeutral());
        assertEquals("平稳", p.label);
        PunctuationProsody.Profile p2 = PunctuationProsody.analyze("他走出了门外。");
        assertTrue(p2.isNeutral());
    }

    @Test
    public void exclamationSpeedsUpAndRaisesPitch() {
        PunctuationProsody.Profile p = PunctuationProsody.analyze("太好了！");
        assertEquals("感叹", p.label);
        assertTrue(p.speedDelta > 0);
        assertTrue(p.pitchDelta > 0);
        // 引号包裹也必须识别到收尾感叹号
        PunctuationProsody.Profile quoted = PunctuationProsody.analyze("“太好了！”");
        assertEquals("感叹", quoted.label);
        assertEquals(p.speedDelta, quoted.speedDelta, 0.001f);
    }

    @Test
    public void multipleExclamationsStepUpButStayClamped() {
        PunctuationProsody.Profile one = PunctuationProsody.analyze("好！");
        PunctuationProsody.Profile three = PunctuationProsody.analyze("好！好！好！");
        assertTrue(three.speedDelta > one.speedDelta);
        assertTrue(three.speedDelta <= 4.5f);
        assertTrue(three.pitchDelta <= 2.0f);
    }

    @Test
    public void questionRaisesPitchWithoutSpeedingUp() {
        PunctuationProsody.Profile p = PunctuationProsody.analyze("你到底在哪？");
        assertEquals("疑问", p.label);
        assertEquals(0.0f, p.speedDelta, 0.001f);
        assertTrue(p.pitchDelta > 0);
        // 问号+感叹号连用：略微急促
        PunctuationProsody.Profile both = PunctuationProsody.analyze("这怎么可能？！");
        assertTrue(both.speedDelta > 0);
        assertTrue(both.pitchDelta > 0);
    }

    @Test
    public void ellipsisSlowsDownAndLeavesPause() {
        PunctuationProsody.Profile p = PunctuationProsody.analyze("他慢慢走远了……");
        assertEquals("拖音", p.label);
        assertTrue(p.speedDelta < 0);
        assertTrue(p.pauseMs > 0);
        assertTrue(p.pitchDelta < 0);
    }

    @Test
    public void dashAddsPause() {
        PunctuationProsody.Profile p = PunctuationProsody.analyze("等等——别走！");
        assertTrue(p.pauseMs > 0);
        assertTrue(p.speedDelta > 0);   // 感叹提速被破折号略压，仍为正向
        assertEquals("感叹+停顿", p.label);
    }

    @Test
    public void commaDenseLongSentenceSpeedsUp() {
        PunctuationProsody.Profile dense = PunctuationProsody.analyze("秦寿头也不回，急匆匆穿过农忙过后无所事事的人群，见识了眼前悠闲村民，心中暗叹，转身离去。");
        assertTrue(dense.speedDelta > 0);
        assertEquals("长句", dense.label);
        // 逗号少的短句不动
        assertTrue(PunctuationProsody.analyze("好，走吧。").isNeutral());
    }

    @Test
    public void narrationGetsSofterStrength() {
        PunctuationProsody.Profile dlg = PunctuationProsody.analyze("太好了！", false);
        PunctuationProsody.Profile nar = PunctuationProsody.analyze("太好了！", true);
        assertTrue(nar.speedDelta > 0);
        assertTrue(nar.speedDelta < dlg.speedDelta);
        assertTrue(nar.pitchDelta < dlg.pitchDelta);
    }

    @Test
    public void boundsAreRespected() {
        PunctuationProsody.Profile wild = PunctuationProsody.analyze("“不——不可能……怎么会这样？？？！！！”");
        assertTrue(wild.speedDelta >= -4.5f && wild.speedDelta <= 4.5f);
        assertTrue(wild.pitchDelta >= -2.0f && wild.pitchDelta <= 2.0f);
        assertTrue(wild.pauseMs >= 0 && wild.pauseMs <= 320);
    }

    @Test
    public void asciiPunctuationAlsoWorks() {
        assertTrue(PunctuationProsody.analyze("Really?!").speedDelta > 0);
        assertTrue(PunctuationProsody.analyze("wait...").pauseMs > 0);
        assertTrue(PunctuationProsody.analyze("what?").pitchDelta > 0);
    }

    @Test
    public void combinedDeltaStaysInsidePreFix103Envelope() {
        // fix104：标点叠加情绪后不得超过 fix103 之前的既有上限（防 Sonic/云端新失真）
        assertEquals(4.5f, PunctuationProsody.combineSpeedDelta(4.5f, 2.5f), 0.001f);
        assertEquals(-3.5f, PunctuationProsody.combineSpeedDelta(-3.5f, -2.2f), 0.001f);
        assertEquals(1.5f, PunctuationProsody.combinePitchDelta(1.5f, 1.4f), 0.001f);
        assertEquals(-1.0f, PunctuationProsody.combinePitchDelta(-1.0f, -0.5f), 0.001f);
        // 包络内正常线性相加
        assertEquals(2.5f, PunctuationProsody.combineSpeedDelta(0.0f, 2.5f), 0.001f);
    }

    @Test
    public void neutralSentenceLeavesExistingPipelineNumbersUntouched() {
        // 无标点特征的句子：增量 0，合并结果与旧行为完全一致（不倒退）
        PunctuationProsody.Profile p = PunctuationProsody.analyze("他走出了门外。");
        assertEquals(0.0f, PunctuationProsody.combineSpeedDelta(0.0f, p.speedDelta), 0.001f);
        assertEquals(0.0f, PunctuationProsody.combinePitchDelta(0.0f, p.pitchDelta), 0.001f);
        // 情绪已取最大值时，结果仍等于原情绪值（不放大）
        assertEquals(3.0f, PunctuationProsody.combineSpeedDelta(3.0f, 0.0f), 0.001f);
    }

    @Test
    public void worstCasePunctuationNeverExceedsOldEmotionMax() {
        String[] worst = {"！！！", "“不——不可能……怎么会这样？？？！！！”", "好！好！好！", "Really?!?!..."};
        for (String s : worst) {
            PunctuationProsody.Profile p = PunctuationProsody.analyze(s);
            assertTrue(PunctuationProsody.combineSpeedDelta(0.0f, p.speedDelta) <= 4.5f);
            assertTrue(PunctuationProsody.combineSpeedDelta(0.0f, p.speedDelta) >= -3.5f);
            assertTrue(PunctuationProsody.combinePitchDelta(0.0f, p.pitchDelta) <= 1.5f);
            assertTrue(PunctuationProsody.combinePitchDelta(0.0f, p.pitchDelta) >= -1.0f);
        }
    }
}
