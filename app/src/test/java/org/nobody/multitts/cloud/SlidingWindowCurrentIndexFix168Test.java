package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SlidingWindowCurrentIndexFix168Test {
    private static SlidingWindowSpeakerCache.Attribution attr(String s) {
        return new SlidingWindowSpeakerCache.Attribution(s, "", "high");
    }

    @Test
    public void localZeroBasedMapsToCurrentTail() {
        Map<Integer, SlidingWindowSpeakerCache.Attribution> in = new HashMap<>();
        in.put(0, attr("甲"));
        in.put(1, attr("乙"));
        Map<Integer, SlidingWindowSpeakerCache.Attribution> out =
                SlidingWindowSpeakerCache.mapCurrentWindowAttributions(in, 28, 30);
        assertEquals(2, out.size());
        assertEquals("甲", out.get(28).speaker);
        assertEquals("乙", out.get(29).speaker);
    }

    @Test
    public void globalAndOneBasedAlsoAccepted() {
        Map<Integer, SlidingWindowSpeakerCache.Attribution> in = new HashMap<>();
        in.put(28, attr("甲")); // 模型沿用了全局窗口下标
        in.put(2, attr("乙"));  // 当前只有 2 行时，模型返回 1-based 的 2
        Map<Integer, SlidingWindowSpeakerCache.Attribution> out =
                SlidingWindowSpeakerCache.mapCurrentWindowAttributions(in, 28, 30);
        assertEquals("甲", out.get(28).speaker);
        assertEquals("乙", out.get(29).speaker);
    }

    @Test
    public void oneBasedReturnIsMappedAsWholeAndDoesNotCollide() {
        Map<Integer, SlidingWindowSpeakerCache.Attribution> in = new HashMap<>();
        in.put(1, attr("甲"));
        in.put(2, attr("乙"));
        Map<Integer, SlidingWindowSpeakerCache.Attribution> out =
                SlidingWindowSpeakerCache.mapCurrentWindowAttributions(in, 28, 30);
        assertEquals(2, out.size());
        assertEquals("甲", out.get(28).speaker);
        assertEquals("乙", out.get(29).speaker);
    }

    @Test
    public void shortLineWithoutContextIsNotCached() {
        assertEquals("", SlidingWindowSpeakerCache.contextParagraphHash("", "“将军！”"));
        assertTrue(SlidingWindowSpeakerCache.contextParagraphHash("秦寿到来大理寺。", "“将军！”").length() > 0);
    }

    @Test
    public void historyOnlyKeysAreDropped() {
        Map<Integer, SlidingWindowSpeakerCache.Attribution> in = new HashMap<>();
        in.put(0, attr("历史甲")); // 局部 0 仍代表当前第一行，不能丢
        in.put(5, attr("历史乙")); // 既不在当前局部范围，也不在全局窗口内
        Map<Integer, SlidingWindowSpeakerCache.Attribution> out =
                SlidingWindowSpeakerCache.mapCurrentWindowAttributions(in, 28, 30);
        assertTrue(out.containsKey(28));
        assertFalse(out.containsKey(5));
    }
}
