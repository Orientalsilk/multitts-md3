package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class Fix172RemediationTest {
    private static SlidingWindowSpeakerCache.Attribution attr(String s) {
        return new SlidingWindowSpeakerCache.Attribution(s, "", "high");
    }

    @Test
    public void mixedZeroAndCountKeyDoesNotSwitchToOneBased() {
        Map<Integer, SlidingWindowSpeakerCache.Attribution> in = new HashMap<>();
        in.put(0, attr("甲"));
        in.put(1, attr("乙"));
        in.put(2, attr("越界"));
        Map<Integer, SlidingWindowSpeakerCache.Attribution> out =
                SlidingWindowSpeakerCache.mapCurrentWindowAttributions(in, 28, 30);
        assertEquals(2, out.size());
        assertEquals("甲", out.get(28).speaker);
        assertEquals("乙", out.get(29).speaker);
    }

    @Test
    public void groupSelfRoleFiltersCommonFalsePositives() {
        assertEquals("倭国人", DialogueContextTracker.inferGroupSelfRole(
                "“八嘎~你滴找死是不是？…是不是瞧不起我们倭国人！”"));
        assertEquals("漕帮", DialogueContextTracker.inferGroupSelfRole("“我们漕帮做事自有规矩！”"));
        assertEquals("黑虎军", DialogueContextTracker.inferGroupSelfRole("“我们黑虎军从不退缩！”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们是来救人！”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们这群人先退下。”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们刚出门就遇上了。”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们等一会再出发。”"));
        assertEquals("", DialogueContextTracker.inferGroupSelfRole("“我们不是外乡人。”"));
    }

    @Test
    public void missDiagnosticsCountersAppearInStatsSummary() {
        SlidingWindowSpeakerCache.resetCountersForTest();
        SlidingWindowSpeakerCache.getCachedAttribution(null, "测试书", "", "“嗯。”");
        SlidingWindowSpeakerCache.getCachedAttribution(null, "测试书", "秦寿走进大堂。", "“这是何物？”");
        SlidingWindowSpeakerCache.noteLowConfidence();
        SlidingWindowSpeakerCache.noteOutOfContext();
        SlidingWindowSpeakerCache.noteApplied();
        String summary = SlidingWindowSpeakerCache.getStatsSummary();
        assertTrue(summary.contains("采纳=1"));
        assertTrue(summary.contains("未命中=4(空键:1/无缓存:1/低置信:1/脱上下文:1)"));
    }
}
