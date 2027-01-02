package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class CloudTextChunkPolicyTest {

    @Test
    public void sanitizesSpeakableText() {
        assertEquals("", CloudTextChunkPolicy.sanitizeSpeakable(null));
        assertEquals("", CloudTextChunkPolicy.sanitizeSpeakable("  \u200B\uFEFF  "));
        assertEquals("你好", CloudTextChunkPolicy.sanitizeSpeakable(" \u200B你好\u00AD "));
    }

    @Test
    public void splitsAndPacksSentences() {
        String fourSentences = "第一句话足够长一些。第二句话也足够长一些。第三句话还是很长很长。第四句话同样不短不短。";
        List<String> packed = CloudTextChunkPolicy.splitBySentence(fourSentences, 350, false, 350);
        assertEquals(1, packed.size());
        assertEquals(fourSentences, packed.get(0));

        List<String> each = CloudTextChunkPolicy.splitBySentence(fourSentences, 12, true, 12);
        assertTrue(each.size() >= 2);
        for (String s : each) assertTrue(s.length() > 0);
    }

    @Test
    public void splitsLongTextForConcurrency() {
        assertTrue(CloudTextChunkPolicy.splitLongTextForConcurrency(null, 40).isEmpty());
        assertEquals(1, CloudTextChunkPolicy.splitLongTextForConcurrency("短句", 40).size());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) sb.append("这是一段用于测试并发切分的长句子，").append(i).append("。");
        List<String> chunks = CloudTextChunkPolicy.splitLongTextForConcurrency(sb.toString(), 40);
        assertTrue(chunks.size() > 1);
        for (String s : chunks) assertTrue(s.length() > 0);
    }
}
