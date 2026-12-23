package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix90：验证后置旁白主语回看与跨段未闭合引号判定。
 */
public class SplitQuoteAndPostNarrationTest {

    @Test
    public void extractsLeadingNarrationSubjectFromQuoteFirstLayout() {
        List<String> roles = Arrays.asList("秦寿", "钱羽馨", "李漱", "黑牛");
        assertEquals("秦寿", DialogueContextTracker.extractLeadingNarrationSubject(
                "秦寿悲戚戚吟出一首蝶恋花，直接震撼泪眼迷蒙的钱羽馨。", roles));
        assertEquals("李漱", DialogueContextTracker.extractLeadingNarrationSubject(
                "不明所以的李漱暂时忘却与秦寿的小小恩怨。", roles));
    }

    @Test
    public void ignoresIntroducesNextNarrationAndFarObject() {
        List<String> roles = Arrays.asList("秦寿", "黑牛");
        assertNull(DialogueContextTracker.extractLeadingNarrationSubject(
                "秦寿干咳一声，扯起喉咙大声说道：", roles));
        assertNull(DialogueContextTracker.extractLeadingNarrationSubject(
                "眼看热闹看完要聚散的百姓，周围议论纷纷的秦寿。", roles));
    }

    @Test
    public void detectsSplitQuoteClosingBoundary() {
        assertTrue(DialogueContextTracker.endsWithCloseQuote("夫，小弟斗胆隆重介绍大唐第一菜，豆芽菜！”"));
        assertTrue(DialogueContextTracker.endsWithCloseQuote("好吧」"));
        assertFalse(DialogueContextTracker.endsWithCloseQuote("“人有悲欢离合，月有阴晴圆缺"));
        assertFalse(DialogueContextTracker.startsWithOpenQuote("夫，小弟斗胆隆重介绍大唐第一菜，豆芽菜！”"));
    }
}
