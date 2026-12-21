package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 「最近 20 句」回显回归：
 * 1) 宿主 VoicePair 键「《书名》+角色」不能直接当角色名显示；
 * 2) 每行必须带时间戳，用户才能看出这是刚才的还是半小时前的；
 * 3) 全离线段落也要进缓冲（notePlayedSegment），并且 5 秒内重复不叠加。
 */
public class RecentSegmentLabelTest {

    @Test
    public void stripsBookPrefixVariants() {
        assertEquals("李德奖", DialogueContextTracker.stripBookPrefix("《初唐大地主 精校版》+李德奖"));
        assertEquals("李德奖", DialogueContextTracker.stripBookPrefix("《初唐大地主》 + 李德奖"));
        assertEquals("李德奖", DialogueContextTracker.stripBookPrefix("初唐大地主精校版+李德奖"));
        assertEquals("李德奖", DialogueContextTracker.stripBookPrefix("【初唐大地主】＋李德奖"));
        // 纯人名不动
        assertEquals("长孙无忌", DialogueContextTracker.stripBookPrefix("长孙无忌"));
        assertEquals("", DialogueContextTracker.stripBookPrefix(null));
    }

    @Test
    public void labelHasTimestampAndCleanRole() {
        DialogueContextTracker.noteSegment("“可以，要么跟老流氓搞个痛快，不…”", "",
                "《初唐大地主 精校版》+程处默", "bdotts_4106_111_1", "初唐大地主 精校版");
        DialogueContextTracker.RecentSegment seg = DialogueContextTracker.getRecentSegments().get(0);
        String label = seg.label();
        assertTrue(label, label.matches("^\\[\\d{2}:\\d{2}\\] .*"));
        assertTrue(label, label.endsWith("程处默"));
        assertFalse(label, label.contains("《"));
        assertFalse(label, label.contains("+"));
    }

    @Test
    public void emptyRoleShowsUnassigned() {
        DialogueContextTracker.noteSegment("“嗯。”", "", "", "", "另一本书");
        DialogueContextTracker.RecentSegment seg = DialogueContextTracker.getRecentSegments().get(0);
        assertTrue(seg.label(), seg.label().endsWith("未归属"));
    }

    @Test
    public void offlinePlayedSegmentsAreRecordedOnce() {
        DialogueContextTracker.notePlayedSegment("“臣附议。”", "房玄龄", "cloud_Algieba", "离线书");
        DialogueContextTracker.notePlayedSegment("“臣附议。”", "房玄龄", "cloud_Algieba", "离线书");
        int hits = 0;
        for (DialogueContextTracker.RecentSegment s : DialogueContextTracker.getRecentSegments()) {
            if ("“臣附议。”".equals(s.text)) hits++;
        }
        assertEquals(1, hits);
    }

    @Test
    public void bookSwitchClearsStaleList() {
        DialogueContextTracker.notePlayedSegment("“旧书那句。”", "秦寿", "xiaomi_xinghe", "书甲");
        DialogueContextTracker.notePlayedSegment("“新书第一句。”", "李世民", "bytedance_BV119_24k", "书乙");
        for (DialogueContextTracker.RecentSegment s : DialogueContextTracker.getRecentSegments()) {
            assertFalse(s.text, s.text.contains("旧书"));
        }
    }
}
