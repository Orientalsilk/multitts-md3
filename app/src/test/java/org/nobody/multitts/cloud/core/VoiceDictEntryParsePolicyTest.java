package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class VoiceDictEntryParsePolicyTest {

    private static Map<String, String> base() {
        Map<String, String> m = new HashMap<>();
        m.put("engine", "edge");
        m.put("code", "zh-CN-YunzheNeural");
        m.put("name", "云哲");
        return m;
    }

    @Test
    public void derivesIdAndNormalizesAliases() {
        Map<String, String> m = base();
        m.put("sex", "男");
        m.put("age_group", "青年");
        m.put("traits", "[温柔, 磁性]");
        m.put("role", "男性青年");
        m.put("quality", "10.2 st");
        m.put("recommend_scenes", "[新闻, 睡前]");
        m.put("sample_rate", "24000 Hz");
        m.put("reviewed", "已复核");
        VoiceDictEntryParsePolicy.ParsedFields f = VoiceDictEntryParsePolicy.parse(m);
        assertNotNull(f);
        assertEquals("edge_zh-CN-YunzheNeural", f.id);
        assertEquals("云哲", f.name);
        assertEquals("male", f.gender);
        assertEquals("young", f.ageGroup);
        assertEquals("男性青年", f.groups);
        assertTrue(f.reviewed);
        assertEquals(10.2f, f.quality, 0.001f);
        assertEquals("新闻,睡前", f.scenes);
        assertEquals(24000, f.sampleRate);
        assertEquals("", f.hint);
    }

    @Test
    public void serializesCanonicalYamlAndRoundTripsFields() {
        Map<String, String> m = base();
        m.put("gender", "male");
        m.put("age", "young");
        m.put("tags", "温柔,磁性");
        m.put("groups", "男性青年");
        m.put("confidence", "0.9");
        m.put("hint", "a: b");
        m.put("quality", "10.2 st");
        m.put("scenes", "新闻,睡前");
        m.put("sample_rate", "24000");
        m.put("locale", "zh-CN");
        VoiceDictEntryParsePolicy.ParsedFields f = VoiceDictEntryParsePolicy.parse(m);
        String yaml = VoiceDictEntryParsePolicy.Serializer.serialize(
                java.util.Arrays.asList(f, null));
        assertTrue(yaml.startsWith("# 自定义音色词典"));
        assertTrue(yaml.contains("- id: edge_zh-CN-YunzheNeural\n"));
        assertTrue(yaml.contains("  name: 云哲\n"));
        assertTrue(yaml.contains("  tags: [温柔, 磁性]\n"));
        assertTrue(yaml.contains("  groups: [男性青年]\n"));
        assertTrue(yaml.contains("  reviewed: false\n"));
        assertTrue(yaml.contains("  hint: 'a: b'\n"));
        assertTrue(yaml.contains("  quality: 10.2\n"));
        assertTrue(yaml.contains("  scenes: [新闻, 睡前]\n"));
        assertTrue(yaml.contains("  sample_rate: 24000\n"));
        assertTrue(yaml.contains("  locale: zh-CN\n"));
    }

    @Test
    public void rejectsMissingIdentityAndUsesExplicitId() {
        assertNull(VoiceDictEntryParsePolicy.parse(null));
        assertNull(VoiceDictEntryParsePolicy.parse(new HashMap<>()));
        Map<String, String> m = new HashMap<>();
        m.put("platform", "edge");
        m.put("name", "无代号");
        assertNull(VoiceDictEntryParsePolicy.parse(m));
        m.put("voice", "v1");
        VoiceDictEntryParsePolicy.ParsedFields f = VoiceDictEntryParsePolicy.parse(m);
        assertNotNull(f);
        assertEquals("", f.id);
        assertFalse(f.reviewed);
        Map<String, String> explicit = new HashMap<>();
        explicit.put("voice_id", "vid");
        explicit.put("code", "c1");
        VoiceDictEntryParsePolicy.ParsedFields f2 = VoiceDictEntryParsePolicy.parse(explicit);
        assertNotNull(f2);
        assertEquals("vid", f2.id);
    }
}
