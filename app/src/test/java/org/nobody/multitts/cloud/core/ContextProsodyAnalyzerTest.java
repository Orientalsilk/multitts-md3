package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public class ContextProsodyAnalyzerTest {

    @Test
    public void narrationAndNullReturnTheSharedNeutralProfile() {
        assertSame(ContextProsodyAnalyzer.NEUTRAL,
                ContextProsodyAnalyzer.analyze("啊！", "前文", true));
        assertSame(ContextProsodyAnalyzer.NEUTRAL,
                ContextProsodyAnalyzer.analyze(null, "前文", false));
        assertSame(ContextProsodyAnalyzer.NEUTRAL,
                ContextProsodyAnalyzer.analyze("   ", "", false));
    }

    @Test
    public void prioritizesWhisperAndExcludesSneerFromHappy() {
        ContextProsodyAnalyzer.EmotionProfile whisper =
                ContextProsodyAnalyzer.analyze("（轻声）千万别出声。", "她道：", false);
        assertEquals("轻声", whisper.label);
        assertEquals(-3.5f, whisper.speedDelta, 0.0001f);
        assertEquals("whisper", whisper.styleHint);

        ContextProsodyAnalyzer.EmotionProfile sneer =
                ContextProsodyAnalyzer.analyze("他冷笑一声。", "", false);
        assertNotEquals("欢快", sneer.label);

        ContextProsodyAnalyzer.EmotionProfile happy =
                ContextProsodyAnalyzer.analyze("哈哈，太好了！", "", false);
        assertEquals("欢快", happy.label);
        assertEquals("cheerful", happy.styleHint);
    }

    @Test
    public void detectsEmotionAndFallsBackToExclaimAndQuestion() {
        assertEquals("悲伤", ContextProsodyAnalyzer.analyze("真是令人悲伤。", "", false).label);
        assertEquals("惊恐", ContextProsodyAnalyzer.analyze("他惊恐地后退。", "", false).label);
        assertEquals("紧张", ContextProsodyAnalyzer.analyze("快跑，来不及了！", "", false).label);
        assertEquals("惊讶", ContextProsodyAnalyzer.analyze("这怎么可能！", "", false).label);
        assertEquals("激昂", ContextProsodyAnalyzer.analyze("天哪！", "", false).label);
        assertEquals("疑问", ContextProsodyAnalyzer.analyze("你确定吗？", "", false).label);
        assertSame(ContextProsodyAnalyzer.NEUTRAL,
                ContextProsodyAnalyzer.analyze("他走出了门外。", "甘风怒喝道：", false));
    }
}
