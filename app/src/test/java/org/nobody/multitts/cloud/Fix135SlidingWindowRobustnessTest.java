package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix135：AI 滑窗宽松解析、纯文本兜底缓存、采纳计数。 */
public class Fix135SlidingWindowRobustnessTest {

    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("秦寿", "朱游郜", "贺明"));

    @Test
    public void malformedMultiObjectJsonFromRealLogStillSalvagesAllEntries() {
        // 真机 2026-12-24 13:05:03 日志原文：第一条与第二条之间丢了一行键/大括号错位
        String raw = "{\"0\":{\"speaker\":\"秦寿\",\"addressee\":\"不确定\",\"confidence\":\"high\"},"
                + "{\"1\":{\"speaker\":\"秦寿\",\"addressee\":\"朱游郜\",\"confidence\":\"high\"}}";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(raw, KNOWN, false);
        assertEquals(2, parsed.size());
        assertEquals("秦寿", parsed.get(0).speaker);
        assertEquals("high", parsed.get(0).confidence);
        assertEquals("不确定", parsed.get(0).addressee);
        assertEquals("秦寿", parsed.get(1).speaker);
        assertEquals("朱游郜", parsed.get(1).addressee);
    }

    @Test
    public void topLevelArrayResponseMapsBySequentialIndex() {
        String raw = "[{\"speaker\":\"秦寿\",\"addressee\":\"朱游郜\",\"confidence\":\"high\"},"
                + "{\"speaker\":\"朱游郜\",\"addressee\":\"秦寿\",\"confidence\":\"medium\"}]";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(raw, KNOWN, false);
        assertEquals(2, parsed.size());
        assertEquals("秦寿", parsed.get(0).speaker);
        assertEquals("朱游郜", parsed.get(1).speaker);
        assertEquals("秦寿", parsed.get(1).addressee);
    }

    @Test
    public void looseParsingStillAppliesWhitelist() {
        String raw = "{\"0\":{\"speaker\":\"秦寿\",\"addressee\":\"朱游郜\",\"confidence\":\"high\"},"
                + "{\"1\":{\"speaker\":\"心惊胆颤\",\"addressee\":\"不确定\",\"confidence\":\"high\"}}";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(raw, KNOWN, false);
        assertEquals(1, parsed.size());
        assertEquals("秦寿", parsed.get(0).speaker);
        assertFalse(parsed.containsKey(1));
    }

    @Test
    public void plainFallbackCacheWorksWhenContextKeyChanges() {
        String text = "“贫道听着，秦某今日便放你一条生路！”";
        assertFalse(SlidingWindowSpeakerCache.plainFallbackHash(text).isEmpty());
        assertEquals("", SlidingWindowSpeakerCache.plainFallbackHash("“嗯。”"));
        SlidingWindowSpeakerCache.putPlainFallback(null, "书F135",
                text, new SlidingWindowSpeakerCache.Attribution("秦寿", "朱游郜", "high"));
        // 前文完全不同（上下文键必然 miss），仍可凭纯文本兜底命中
        SlidingWindowSpeakerCache.Attribution hit =
                SlidingWindowSpeakerCache.getCachedAttribution(null, "书F135", "完全不同的上一段", text);
        assertEquals("秦寿", hit.speaker);
        assertEquals("朱游郜", hit.addressee);
    }

    @Test
    public void statsSummaryReportsAppliedCount() {
        String before = SlidingWindowSpeakerCache.getStatsSummary();
        assertTrue(before.contains("采纳="));
        SlidingWindowSpeakerCache.noteApplied();
        String after = SlidingWindowSpeakerCache.getStatsSummary();
        assertFalse(before.equals(after));
    }
}