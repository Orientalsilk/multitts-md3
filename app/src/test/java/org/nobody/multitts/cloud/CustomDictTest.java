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

    /** fix56：schema v2 声学字段解析、宽松单位解析、序列化回读。 */
    @Test
    public void acousticFieldsRoundTripAndUnits() {
        Map<String, String> m = new HashMap<>();
        m.put("id", "vcge_test_voice");
        m.put("engine", "vcge_test");
        m.put("code", "voice");
        m.put("name", "测试音色");
        m.put("gender", "female");
        m.put("age", "young");
        m.put("quality", "78.6");
        m.put("scenes", "[动画, 儿童内容, 短视频]");
        m.put("rate_cps", "8.4字/秒");
        m.put("f0_med", "256.7 Hz");
        m.put("f0_p10", "184.5");
        m.put("f0_p90", "338.8");
        m.put("f0_range_st", "10.2 st");
        m.put("hnr", "16.8dB");
        m.put("jitter", "1.47");
        m.put("shimmer", "5.48");
        m.put("f0_sd", "66.9");
        m.put("sample_rate", "24000");
        m.put("locale", "zh-CN");
        m.put("source", "vcge");
        CustomVoiceDictStore.Entry e = CustomVoiceDictStore.buildEntry(m);
        assertNotNull(e);
        assertEquals("动画,儿童内容,短视频", e.scenes);
        assertTrue(e.hasScene("儿童内容"));
        assertTrue(!e.hasScene("儿"));
        assertEquals(78.6f, e.quality, 0.01f);
        assertEquals(8.4f, e.rateCps, 0.01f);
        assertEquals(256.7f, e.f0Med, 0.01f);
        assertEquals(184.5f, e.f0P10, 0.01f);
        assertEquals(338.8f, e.f0P90, 0.01f);
        assertEquals(10.2f, e.f0RangeSt, 0.01f);
        assertEquals(16.8f, e.hnr, 0.01f);
        assertEquals(1.47f, e.jitter, 0.01f);
        assertEquals(5.48f, e.shimmer, 0.01f);
        assertEquals(66.9f, e.f0Sd, 0.01f);
        assertEquals(24000, e.sampleRate);
        assertEquals("zh-CN", e.locale);
        assertEquals("vcge", e.dataSource);
        assertTrue(e.hasAcoustic());

        String yaml = CustomVoiceDictStore.serialize(java.util.Collections.singletonList(e));
        List<Map<String, String>> back = CustomVoiceDictStore.parseYamlBlocks(yaml);
        assertEquals(1, back.size());
        CustomVoiceDictStore.Entry r = CustomVoiceDictStore.buildEntry(back.get(0));
        assertNotNull(r);
        assertEquals(e.scenes, r.scenes);
        assertEquals(e.quality, r.quality, 0.01f);
        assertEquals(e.hnr, r.hnr, 0.01f);
        assertEquals(e.sampleRate, r.sampleRate);
        assertEquals("zh-CN", r.locale);
        assertEquals("vcge", r.dataSource);
    }

    /** fix56：旧格式（无声学字段）仍按原样解析，缺失字段为 -1/空。 */
    @Test
    public void legacyYamlStillParsesWithoutAcousticFields() {
        Map<String, String> m = new HashMap<>();
        m.put("id", "old_voice");
        m.put("gender", "male");
        m.put("age", "middle");
        CustomVoiceDictStore.Entry e = CustomVoiceDictStore.buildEntry(m);
        assertNotNull(e);
        assertEquals(-1f, e.quality, 0.0001f);
        assertEquals(-1f, e.hnr, 0.0001f);
        assertEquals("", e.scenes);
        assertEquals(0, e.sampleRate);
        assertTrue(!e.hasAcoustic());
    }

    /** fix56：旧用户层条目（无声学字段）覆盖 seed 时必须继承 seed 的 vcge 声学字段。 */
    @Test
    public void legacyUserEntryInheritsSeedAcousticFields() {
        Map<String, String> bm = new HashMap<>();
        bm.put("id", "bdetts_test");
        bm.put("engine", "bdetts");
        bm.put("code", "test");
        bm.put("name", "测试");
        bm.put("gender", "female");
        bm.put("age", "young");
        bm.put("quality", "80");
        bm.put("scenes", "[动画, 儿童内容]");
        bm.put("rate_cps", "8.1");
        bm.put("hnr", "16.5");
        bm.put("confidence", "0.80");
        CustomVoiceDictStore.Entry base = CustomVoiceDictStore.buildEntry(bm);
        Map<String, String> um = new HashMap<>();
        um.put("id", "bdetts_test");
        um.put("engine", "bdetts");
        um.put("code", "test");
        um.put("name", "测试");
        um.put("gender", "female");
        um.put("age", "teen");       // 用户在旧层改了年龄/标签
        um.put("tags", "活泼");
        CustomVoiceDictStore.Entry user = CustomVoiceDictStore.buildEntry(um);
        assertNotNull(base);
        assertNotNull(user);
        CustomVoiceDictStore.Entry merged = CustomVoiceDictStore.mergeMissingAcoustic(user, base);
        assertEquals("teen", merged.ageGroup);
        assertEquals("活泼", merged.tags);
        assertEquals(80f, merged.quality, 0.01f);
        assertEquals("动画,儿童内容", merged.scenes);
        assertEquals(8.1f, merged.rateCps, 0.01f);
        assertEquals(16.5f, merged.hnr, 0.01f);
        assertEquals(0.80f, merged.confidence, 0.01f);
    }

    /** fix69：跨引擎重名 code（xiaoxi=水哥/小希）裸 code 兜底不串引擎，唯一 code 的兜底契约不退化。 */
    @Test
    public void ambiguousCodeDoesNotCrossEngine() {
        Map<String, String> a = new HashMap<>();
        a.put("id", "msctts_xiaoxi");
        a.put("engine", "msctts");
        a.put("code", "xiaoxi");
        a.put("name", "水哥");
        a.put("gender", "male");
        a.put("age", "middle");
        Map<String, String> b = new HashMap<>();
        b.put("id", "bdetts_xiaoxi");
        b.put("engine", "bdetts");
        b.put("code", "xiaoxi");
        b.put("name", "小希");
        b.put("gender", "female");
        b.put("age", "young");
        Map<String, String> c = new HashMap<>();
        c.put("id", "msctts_unique");
        c.put("engine", "msctts");
        c.put("code", "unique");
        c.put("name", "唯一音");
        c.put("gender", "male");
        c.put("age", "young");
        List<CustomVoiceDictStore.Entry> list = new java.util.ArrayList<>();
        list.add(CustomVoiceDictStore.buildEntry(a));
        list.add(CustomVoiceDictStore.buildEntry(b));
        list.add(CustomVoiceDictStore.buildEntry(c));
        CustomVoiceDictStore.applyParsed(list);

        // 精确 id 仍按引擎命中，不互相串
        assertEquals("msctts", CustomVoiceDictStore.lookupCached("msctts_xiaoxi", null).engine);
        assertEquals("bdetts", CustomVoiceDictStore.lookupCached("bdetts_xiaoxi", null).engine);
        // 未知引擎前缀 + 重名 code：不允许裸 code 兜底误配
        assertEquals(null, CustomVoiceDictStore.lookupCached("other_xiaoxi", null));
        // 唯一 code 的裸 code 兜底（fix45 契约）仍然可用
        assertEquals("msctts", CustomVoiceDictStore.lookupCached("whatever_unique", null).engine);
    }
}
