package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DialogueTextPolicyTest {

    @Test
    public void stripsQuotesAndKeepsOutsideText() {
        assertEquals("", DialogueTextPolicy.stripQuotes(null));
        assertEquals("他说道：", DialogueTextPolicy.stripQuotes("他说道：“你好。”"));
        assertEquals("甲问", DialogueTextPolicy.stripQuotes("甲问「乙」"));
        assertEquals("前缀", DialogueTextPolicy.stripQuotes("前缀“未闭合"));
        assertEquals("前A后", DialogueTextPolicy.stripQuotes("前“隐藏”A『隐』后"));
        assertEquals("A", DialogueTextPolicy.stripQuotes("A"));
    }

    @Test
    public void takesHeadAndTailSafely() {
        assertEquals("", DialogueTextPolicy.head(null, 3));
        assertEquals("", DialogueTextPolicy.tail(null, 3));
        assertEquals("abc", DialogueTextPolicy.head("abc", 5));
        assertEquals("abc", DialogueTextPolicy.tail("abc", 5));
        assertEquals("ab", DialogueTextPolicy.head("abcd", 2));
        assertEquals("cd", DialogueTextPolicy.tail("abcd", 2));
    }

    @Test
    public void keepsNarrationBeforeColonOrQuote() {
        assertEquals("", DialogueTextPolicy.narrationOnly(null));
        assertEquals("苏晴冷笑", DialogueTextPolicy.narrationOnly("苏晴冷笑：你好"));
        assertEquals("贾蓉", DialogueTextPolicy.narrationOnly("贾蓉“怎么”"));
        assertEquals("他说", DialogueTextPolicy.narrationOnly("他说: 嗯"));
        assertEquals("纯叙述", DialogueTextPolicy.narrationOnly("纯叙述"));
    }

    @Test
    public void classifiesChapterBreaksAndSystemNotices() {
        assertEquals(false, DialogueTextPolicy.isChapterBreak(null));
        assertEquals(false, DialogueTextPolicy.isChapterBreak("   "));
        assertEquals(true, DialogueTextPolicy.isChapterBreak("第一百二十章 决战"));
        assertEquals(true, DialogueTextPolicy.isChapterBreak("***"));
        assertEquals(true, DialogueTextPolicy.isChapterBreak("Chapter 12 Awakening"));
        assertEquals(false, DialogueTextPolicy.isChapterBreak("赵明远冷笑一声，挥手向前。"));
        assertEquals(false, DialogueTextPolicy.isChapterBreak("第一百二十章 " + "很长".repeat(30)));

        assertEquals(false, DialogueTextPolicy.isSystemNoticeText(null));
        assertEquals(false, DialogueTextPolicy.isSystemNoticeText("  "));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("【系统提示】获得经验值"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("【未闭合属性面板"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("〖面板〗"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("〔提示〕"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("（本章完）"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("(本章完)"));
        assertEquals(true, DialogueTextPolicy.isSystemNoticeText("作者的话：感谢订阅"));
        assertEquals(false, DialogueTextPolicy.isSystemNoticeText("普通旁白。"));
    }

    @Test
    public void stripsQuotesAndWhitespaceAndDetectsNarrationLeadIn() {
        assertEquals("", DialogueTextPolicy.stripQuotesAndWhitespace(null));
        assertEquals("甲乙丙", DialogueTextPolicy.stripQuotesAndWhitespace(" “甲”乙「丙」 "));
        assertEquals("张三说道", DialogueTextPolicy.stripQuotesAndWhitespace("张三\t说道"));

        assertEquals(false, DialogueTextPolicy.introducesNextNarration(null));
        assertEquals(false, DialogueTextPolicy.introducesNextNarration("  "));
        assertEquals(false, DialogueTextPolicy.introducesNextNarration("张三说道"));
        assertEquals(false, DialogueTextPolicy.introducesNextNarration("张三说道？："));
        assertEquals(true, DialogueTextPolicy.introducesNextNarration("张三说道："));
        assertEquals(true, DialogueTextPolicy.introducesNextNarration("张三说道: "));
        assertEquals(false, DialogueTextPolicy.introducesNextNarration("张三说道。："));
        assertEquals(false, DialogueTextPolicy.introducesNextNarration("张三说道： “你好”"));
    }

    @Test
    public void detectsEdgeQuotesAndCountsOpenClosePairs() {
        assertEquals(false, DialogueTextPolicy.startsWithOpenQuote(null));
        assertEquals(false, DialogueTextPolicy.startsWithOpenQuote("  "));
        assertEquals(true, DialogueTextPolicy.startsWithOpenQuote(" “甲"));
        assertEquals(true, DialogueTextPolicy.startsWithOpenQuote("「甲"));
        assertEquals(true, DialogueTextPolicy.startsWithOpenQuote("『甲"));
        assertEquals(true, DialogueTextPolicy.startsWithOpenQuote("\"甲"));
        assertEquals(false, DialogueTextPolicy.endsWithCloseQuote(null));
        assertEquals(false, DialogueTextPolicy.endsWithCloseQuote("  "));
        assertEquals(true, DialogueTextPolicy.endsWithCloseQuote("甲” "));
        assertEquals(true, DialogueTextPolicy.endsWithCloseQuote("甲」"));
        assertEquals(true, DialogueTextPolicy.endsWithCloseQuote("甲』"));
        assertEquals(true, DialogueTextPolicy.endsWithCloseQuote("甲\""));
        assertEquals(false, DialogueTextPolicy.startsWithOpenQuote("甲“"));

        assertEquals(0, DialogueTextPolicy.countOpenQuotes(null));
        assertEquals(0, DialogueTextPolicy.countCloseQuotes(null));
        assertEquals(2, DialogueTextPolicy.countOpenQuotes("“甲「乙"));
        assertEquals(0, DialogueTextPolicy.countCloseQuotes("“甲「乙"));
        assertEquals(1, DialogueTextPolicy.countOpenQuotes("“甲”"));
        assertEquals(1, DialogueTextPolicy.countCloseQuotes("“甲”"));
        // ASCII 双引号按开/关交替统计，不把同一字符无脑计成开或闭
        assertEquals(2, DialogueTextPolicy.countOpenQuotes("\"a\"b\""));
        assertEquals(1, DialogueTextPolicy.countCloseQuotes("\"a\"b\""));
        assertEquals(2, DialogueTextPolicy.countOpenQuotes("\uff02a\uff02b\uff02"));
        assertEquals(1, DialogueTextPolicy.countCloseQuotes("\uff02a\uff02b\uff02"));
    }

    @Test
    public void computesNestedAndLeadingCloseQuoteBalance() {
        assertEquals(0, DialogueTextPolicy.computeQuoteStackBalance(null));
        assertEquals(0, DialogueTextPolicy.computeQuoteStackBalance(""));
        assertEquals(0, DialogueTextPolicy.computeQuoteStackBalance("旁白“甲”"));
        assertEquals(1, DialogueTextPolicy.computeQuoteStackBalance("“甲"));
        assertEquals(2, DialogueTextPolicy.computeQuoteStackBalance("“甲「乙"));
        assertEquals(1, DialogueTextPolicy.computeQuoteStackBalance("“甲「乙」"));
        assertEquals(0, DialogueTextPolicy.computeQuoteStackBalance("“甲「乙」丙”"));
        assertEquals(-1, DialogueTextPolicy.computeQuoteStackBalance("”甲"));
        assertEquals(-2, DialogueTextPolicy.computeQuoteStackBalance("”甲」"));
        assertEquals(0, DialogueTextPolicy.computeQuoteStackBalance("\"甲\""));
        assertEquals(1, DialogueTextPolicy.computeQuoteStackBalance("\"甲"));
    }

    @Test
    public void stripsSpeechActionSuffixesButKeepsTwoCharBase() {
        assertEquals("", DialogueTextPolicy.stripNameSuffix(null));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴冷笑"));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴笑道"));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴"));
        assertEquals("小明", DialogueTextPolicy.stripNameSuffix("小明说"));
        // 名字本身只有两字时不能再削成单字
        assertEquals("李白", DialogueTextPolicy.stripNameSuffix("李白"));
    }

    @Test
    public void detectsSceneBreakByLengthOrTimeJump() {
        assertFalse(DialogueTextPolicy.isSceneBreakNarration(null));
        assertFalse(DialogueTextPolicy.isSceneBreakNarration("  "));
        assertFalse(DialogueTextPolicy.isSceneBreakNarration("次日，他走进大殿。"));
        StringBuilder plain = new StringBuilder();
        for (int i = 0; i < 79; i++) plain.append('字');
        assertFalse(DialogueTextPolicy.isSceneBreakNarration(plain.toString()));
        assertTrue(DialogueTextPolicy.isSceneBreakNarration("次日" + plain));
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 400; i++) longText.append('字');
        assertTrue(DialogueTextPolicy.isSceneBreakNarration(longText.toString()));
    }
}
