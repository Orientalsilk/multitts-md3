package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

public class LlmTextPolicyTest {

    @Test
    public void stripsThinkBlocksAndTrailingOpenBlock() {
        assertEquals("", LlmTextPolicy.stripThinkTags(null));
        assertEquals("{\"a\":1}", LlmTextPolicy.stripThinkTags(" <think>推理</think> {\"a\":1} "));
        assertEquals("{\"a\":1}", LlmTextPolicy.stripThinkTags("<think>x</think><think>y</think>{\"a\":1}"));
        assertEquals("answer", LlmTextPolicy.stripThinkTags("answer<think>unfinished"));
        assertEquals("plain", LlmTextPolicy.stripThinkTags("plain"));
    }

    @Test
    public void splitsKeysByLineSkippingBlanks() {
        assertTrue(LlmTextPolicy.splitKeys(null).isEmpty());
        assertTrue(LlmTextPolicy.splitKeys("  \n\n ").isEmpty());
        assertEquals(Arrays.asList("k1", "k2", "k3"),
                LlmTextPolicy.splitKeys(" k1 \r\n\nk2\n k3 "));
    }
}
