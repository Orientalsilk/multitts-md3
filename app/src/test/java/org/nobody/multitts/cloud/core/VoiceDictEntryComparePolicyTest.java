package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class VoiceDictEntryComparePolicyTest {

    private static VoiceDictEntryParsePolicy.ParsedFields parsed(Map<String, String> overrides) {
        Map<String, String> m = new HashMap<>();
        m.put("engine", "edge");
        m.put("code", "v1");
        m.put("name", "云哲");
        m.put("gender", "male");
        m.put("age", "young");
        m.put("quality", "10 st");
        m.put("scenes", "新闻");
        m.put("sample_rate", "24000");
        m.putAll(overrides);
        return VoiceDictEntryParsePolicy.parse(m);
    }

    @Test
    public void comparesMetadataAndAcousticCompat() {
        VoiceDictEntryParsePolicy.ParsedFields a = parsed(new HashMap<>());
        VoiceDictEntryParsePolicy.ParsedFields b = parsed(new HashMap<>());
        assertTrue(VoiceDictEntryComparePolicy.sameMeta(a, b));
        assertFalse(VoiceDictEntryComparePolicy.sameMeta(a, null));
        b = parsed(new HashMap<String, String>() {{ put("name", "别的"); }});
        assertFalse(VoiceDictEntryComparePolicy.sameMeta(a, b));
        VoiceDictEntryParsePolicy.ParsedFields old = parsed(new HashMap<String, String>() {{
            put("quality", "x"); put("scenes", ""); put("sample_rate", "0");
        }});
        // 旧格式缺省(-1/空/0)不与新格式冲突
        assertTrue(VoiceDictEntryComparePolicy.sameAcousticCompat(a, old));
        VoiceDictEntryParsePolicy.ParsedFields diff = parsed(new HashMap<String, String>() {{ put("quality", "20 st"); }});
        assertFalse(VoiceDictEntryComparePolicy.sameAcousticCompat(a, diff));
        assertFalse(VoiceDictEntryComparePolicy.sameAcoustic(a, diff));
    }

    @Test
    public void keysSeedDuplicateAndMirror() {
        VoiceDictEntryParsePolicy.ParsedFields a = parsed(new HashMap<>());
        assertEquals("id:edge_v1", VoiceDictEntryComparePolicy.keyOf(a));
        Map<String, String> noId = new HashMap<>();
        noId.put("engine", "edge");
        noId.put("code", "v1");
        assertEquals("id:edge_v1", VoiceDictEntryComparePolicy.keyOf(VoiceDictEntryParsePolicy.parse(noId)));
        assertTrue(VoiceDictEntryComparePolicy.sameSeedDuplicate(a, parsed(new HashMap<>())));
        assertFalse(VoiceDictEntryComparePolicy.sameSeedDuplicate(a,
                parsed(new HashMap<String, String>() {{ put("gender", "female"); }})));
        java.util.List<VoiceDictEntryParsePolicy.ParsedFields> base = java.util.Arrays.asList(
                a, parsed(new HashMap<String, String>() {{ put("code", "v2"); }}),
                parsed(new HashMap<String, String>() {{ put("code", "v3"); }}));
        assertTrue(VoiceDictEntryComparePolicy.isBuiltinMirror(base, base));
        assertFalse(VoiceDictEntryComparePolicy.isBuiltinMirror(java.util.Collections.singletonList(a), base));
    }

    @Test
    public void mergesMissingFieldsFromBase() {
        VoiceDictEntryParsePolicy.ParsedFields user = parsed(new HashMap<String, String>() {{
            put("quality", "x"); put("scenes", ""); put("sample_rate", "0"); put("tags", "");
        }});
        VoiceDictEntryParsePolicy.ParsedFields base = parsed(new HashMap<String, String>() {{
            put("quality", "12.5 st"); put("scenes", "睡前"); put("sample_rate", "48000"); put("tags", "温柔");
        }});
        VoiceDictEntryParsePolicy.ParsedFields merged = VoiceDictEntryComparePolicy.mergeMissingAcoustic(user, base);
        assertEquals(12.5f, merged.quality, 0.001f);
        assertEquals("睡前", merged.scenes);
        assertEquals(48000, merged.sampleRate);
        assertEquals("温柔", merged.tags);
        assertEquals("云哲", merged.name);
        assertEquals(user, VoiceDictEntryComparePolicy.mergeMissingAcoustic(user, null));
        assertEquals(base, VoiceDictEntryComparePolicy.mergeMissingAcoustic(null, base));
    }
}
