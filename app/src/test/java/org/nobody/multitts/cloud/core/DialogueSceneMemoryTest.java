package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Test;

public class DialogueSceneMemoryTest {

    @After
    public void tearDown() {
        DialogueSceneMemory.clearAll();
    }

    @Test
    public void recordsRecentTurnsPerBookAndFormatsPrompt() {
        DialogueSceneMemory.record("书A", "第一句话", "《书A》+张三", "李四", "v1");
        DialogueSceneMemory.record("书A", "第二句话", "李四", "张三", "v2");
        assertEquals(2, DialogueSceneMemory.recent("书A", 0).size());
        DialogueSceneMemory.Turn last = DialogueSceneMemory.lastTurn("书A");
        assertEquals("第二句话", last.text);
        assertEquals("李四", last.speaker);
        assertEquals("张三", last.addressee);

        String prompt = DialogueSceneMemory.formatForPrompt("书A", 10, 1000);
        assertEquals("张三→李四：第一句话\n李四→张三：第二句话", prompt);
        assertEquals(0, DialogueSceneMemory.recent("书B", 0).size());
    }

    @Test
    public void deduplicatesWithinWindowAndCapsTurnCount() {
        DialogueSceneMemory.record("书A", "重复句", "张三", "", "v1");
        DialogueSceneMemory.record("书A", "重复句", "张三", "", "v1");
        assertEquals(1, DialogueSceneMemory.recent("书A", 0).size());

        for (int i = 0; i < 40; i++) {
            DialogueSceneMemory.record("书A", "第" + i + "句", "张三", "", "v1");
        }
        assertEquals(24, DialogueSceneMemory.recent("书A", 0).size());
        assertEquals(5, DialogueSceneMemory.recent("书A", 5).size());
    }

    @Test
    public void resolvesDirectAndPrepositionAddressees() {
        List<String> roles = Arrays.asList("张三", "李四娘", "李四");
        assertEquals("李四娘", DialogueSceneMemory.resolveAddressee("李四娘，你来了", "张三", roles));
        assertEquals("李四", DialogueSceneMemory.resolveAddressee("他对着李四笑了", "张三", roles));
        assertEquals("张三", DialogueSceneMemory.resolveAddressee("嗯。", "李四", roles, "张三", ""));
        assertEquals("王五", DialogueSceneMemory.resolveAddressee("嗯。", "李四", roles, "", "王五"));
    }

    @Test
    public void pinsAndConsumesAddresseeOnce() {
        DialogueSceneMemory.pinAddressee("书A", "你来了", "李四");
        assertEquals("李四", DialogueSceneMemory.consumePinnedAddressee("书A", " 你 来 了 "));
        assertEquals("", DialogueSceneMemory.consumePinnedAddressee("书A", "你来了"));
        assertTrue(DialogueSceneMemory.recent("书A", 0).isEmpty());
        assertFalse(DialogueSceneMemory.lastAddresseeFor("书A", "张三").length() > 0);
    }
}
