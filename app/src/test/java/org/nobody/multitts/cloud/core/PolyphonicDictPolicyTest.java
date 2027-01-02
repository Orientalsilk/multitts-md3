package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

public class PolyphonicDictPolicyTest {

    @Test
    public void validatesOnlyShortChinesePairs() {
        assertTrue(PolyphonicDictPolicy.isSafePolyphonicPair("尉迟", "玉迟"));
        assertTrue(PolyphonicDictPolicy.isSafePolyphonicPair(" 龟兹 ", " 秋词 "));
        assertFalse(PolyphonicDictPolicy.isSafePolyphonicPair(null, "玉迟"));
        assertFalse(PolyphonicDictPolicy.isSafePolyphonicPair("尉迟", "尉迟"));
        assertFalse(PolyphonicDictPolicy.isSafePolyphonicPair("a", "b"));
        assertFalse(PolyphonicDictPolicy.isSafePolyphonicPair("尉迟\n", "玉迟"));
        assertFalse(PolyphonicDictPolicy.isSafePolyphonicPair("一二三四五六七八九", "一"));
    }

    @Test
    public void extractsJsonObjectFromAiNoise() {
        assertEquals("{\"尉迟\":\"玉迟\"}",
                PolyphonicDictPolicy.extractJsonObject("```json\n{\"尉迟\":\"玉迟\"}\n```"));
        assertEquals("", PolyphonicDictPolicy.extractJsonObject(null));
        assertEquals("plain", PolyphonicDictPolicy.extractJsonObject("plain"));
    }

    @Test
    public void rendersYamlAndPreviewSkippingInvalidEntries() {
        Map<String, String> pairs = new LinkedHashMap<>();
        pairs.put(" 尉迟 ", " 玉迟 ");
        pairs.put("单雄信", "善雄信");
        pairs.put("坏词", "坏词");
        pairs.put("bad", "值");
        PolyphonicDictPolicy.Rendered r = PolyphonicDictPolicy.render(pairs.entrySet());
        assertEquals(2, r.count);
        assertEquals("1. 尉迟  →  玉迟\n2. 单雄信  →  善雄信", r.previewText);
        assertTrue(r.yamlAppend.contains("- name: 'AI纠错-尉迟'"));
        assertTrue(r.yamlAppend.contains("  pattern: '尉迟'"));
        assertTrue(r.yamlAppend.contains("  replacement: '玉迟'"));
        assertTrue(r.yamlAppend.contains("  enable: true"));
    }

    @Test
    public void countsRulesAcrossLineEndings() {
        assertEquals(0, PolyphonicDictPolicy.countRules(null));
        assertEquals(2, PolyphonicDictPolicy.countRules(
                "- name: one\r\n  pattern: x\n  - name: two\n  replacement: y\n"));
    }
}
