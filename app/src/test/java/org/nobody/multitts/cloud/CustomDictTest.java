package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 自定义词典：块式列表、导入合并、序列化回读、性别年龄生效。 */
public class CustomDictTest {

    @Test
    public void blockListTagsAreParsed() {
        List<Map<String, String>> blocks = CustomVoiceDictStore.parseYamlBlocks(
                "voices:\n- id: bdetts_xinlu1\n  name: 晓萱欢快\n  tags:\n    - 轻快\n    - 清亮\n");
        assertEquals(1, blocks.size());
        assertEquals("轻快,清亮", blocks.get(0).get("tags"));
    }

    @Test
    public void inlineListTagsStillWork() {
        List<Map<String, String>> blocks = CustomVoiceDictStore.parseYamlBlocks(
                "- id: bdetts_xinlu1\n  tags: [轻快, 清亮]\n");
        assertEquals(1, blocks.size());
        assertEquals("轻快,清亮", CustomVoiceDictStore.buildEntry(blocks.get(0)).tags);
    }

    @Test
    public void nestedEntryUnderVoicesKey() {
        List<Map<String, String>> blocks = CustomVoiceDictStore.parseYamlBlocks(
                "voices:\n  - id: a1\n    name: 甲\n  - id: a2\n    name: 乙\n");
        assertEquals(2, blocks.size());
        assertEquals("a2", blocks.get(1).get("id"));
    }

    @Test
    public void serializeRoundTripKeepsFields() {
        Map<String, String> m = new HashMap<>();
        m.put("id", "bdetts_xinlu1");
        m.put("name", "晓萱欢快");
        m.put("gender", "female");
        m.put("age", "young");
        m.put("tags", "轻快, 清亮");
        m.put("base_group", "Xiaoxuan");
        m.put("reviewed", "true");
        m.put("hint", "确认是否偏少女");
        CustomVoiceDictStore.Entry e = CustomVoiceDictStore.buildEntry(m);
        assertNotNull(e);

        String yaml = CustomVoiceDictStore.serialize(java.util.Collections.singletonList(e));
        List<Map<String, String>> back = CustomVoiceDictStore.parseYamlBlocks(yaml);
        assertEquals(1, back.size());
        CustomVoiceDictStore.Entry r = CustomVoiceDictStore.buildEntry(back.get(0));
        assertNotNull(r);
        assertEquals("bdetts_xinlu1", r.id);
        assertEquals("female", r.gender);
        assertEquals("young", r.ageGroup);
        assertEquals("轻快,清亮", r.tags);
        assertEquals("Xiaoxuan", r.baseGroup);
        assertTrue(r.reviewed);
        assertEquals("确认是否偏少女", r.hint);
    }

    @Test
    public void customDictDrivesGenderAndAge() {
        Map<String, String> m = new HashMap<>();
        m.put("id", "unit_test_voice_1");
        m.put("name", "中性名");
        m.put("gender", "female");
        m.put("age", "child");
        CustomVoiceDictStore.Entry e = CustomVoiceDictStore.buildEntry(m);
        java.util.List<CustomVoiceDictStore.Entry> one = new java.util.ArrayList<>();
        one.add(e);
        CustomVoiceDictStore.applyParsed(one);

        VoiceAgeGender.Info info = VoiceAgeGender.resolve("中性名", "unit_test_voice_1", "", "");
        assertEquals("female", info.gender);
        assertEquals(VoiceAgeGender.AGE_CHILD, info.age);
        assertEquals("custom", info.source);
    }

    @Test
    public void tagListSplitsWhitespace() {
        assertEquals("轻快,清亮", VoiceTimbreAnalyzer.normalizeTagList("轻快  清亮"));
        assertEquals("低沉", VoiceTimbreAnalyzer.normalizeTagList(" 低沉 "));
    }
}
