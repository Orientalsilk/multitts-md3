package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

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
    public void stripsSpeechActionSuffixesButKeepsTwoCharBase() {
        assertEquals("", DialogueTextPolicy.stripNameSuffix(null));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴冷笑"));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴笑道"));
        assertEquals("苏晴", DialogueTextPolicy.stripNameSuffix("苏晴"));
        assertEquals("小明", DialogueTextPolicy.stripNameSuffix("小明说"));
        // 名字本身只有两字时不能再削成单字
        assertEquals("李白", DialogueTextPolicy.stripNameSuffix("李白"));
    }
}
