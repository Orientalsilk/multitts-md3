package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceDictYamlScalarPolicyTest {

    @Test
    public void normalizesScenesAndUnquotes() {
        assertEquals("新闻,睡前", VoiceDictYamlScalarPolicy.normalizeScenes(" [\"新闻\",'睡前',新闻] "));
        assertEquals("", VoiceDictYamlScalarPolicy.normalizeScenes("[]"));
        assertEquals("abc", VoiceDictYamlScalarPolicy.unquote("\"abc\""));
        assertEquals("", VoiceDictYamlScalarPolicy.unquote(null));
    }

    @Test
    public void parsesLooseNumbersAndConfidence() {
        assertEquals(10.2f, VoiceDictYamlScalarPolicy.parseFloatLoose("10.2 st", -1f), 0.001f);
        assertEquals(256.7f, VoiceDictYamlScalarPolicy.parseFloatLoose("256.7 Hz", -1f), 0.001f);
        assertEquals(-1f, VoiceDictYamlScalarPolicy.parseFloatLoose("none", -1f), 0.001f);
        assertEquals(257, VoiceDictYamlScalarPolicy.parseIntLoose("256.7Hz", -1));
        assertEquals(7, VoiceDictYamlScalarPolicy.parseIntLoose("bad", 7));
        assertEquals(0.85f, VoiceDictYamlScalarPolicy.parseConfidence("85"), 0.001f);
        assertEquals(0.4f, VoiceDictYamlScalarPolicy.parseConfidence("0.4"), 0.001f);
        assertEquals(-1f, VoiceDictYamlScalarPolicy.parseConfidence("120"), 0.001f);
    }

    @Test
    public void quotesAndComparesFloats() {
        assertEquals("''", VoiceDictYamlScalarPolicy.quote(null));
        assertEquals("张三", VoiceDictYamlScalarPolicy.quote("张三"));
        assertEquals("'a: b#c'", VoiceDictYamlScalarPolicy.quote("a: b#c"));
        assertEquals("'a: it''s'", VoiceDictYamlScalarPolicy.quote("a: it's"));
        assertTrue(VoiceDictYamlScalarPolicy.sameFloat(0.3f, 0.30005f));
        assertFalse(VoiceDictYamlScalarPolicy.sameFloat(0.3f, 0.31f));
        assertTrue(VoiceDictYamlScalarPolicy.sameConfidenceCompat(-1f, 0.8f));
        assertFalse(VoiceDictYamlScalarPolicy.sameConfidenceCompat(0.5f, 0.9f));
    }

    @Test
    public void parsesFlatYamlBlocksWithBlockListsAndComments() {
        String yaml = "\uFEFF# header\r\nvoices:\n- id: v1 # note\n  name: '张三'\n  tags:\n    - 男声\n    - 青年\n---\n- id: v2\n  name: 李四\n  tags: [女声, 温柔]\n";
        java.util.List<java.util.Map<String, String>> blocks = VoiceDictYamlScalarPolicy.parseYamlBlocks(yaml);
        assertEquals(2, blocks.size());
        assertEquals("v1", blocks.get(0).get("id"));
        assertEquals("张三", blocks.get(0).get("name"));
        assertEquals("男声,青年", blocks.get(0).get("tags"));
        assertEquals("v2", blocks.get(1).get("id"));
        assertEquals("[女声, 温柔]", blocks.get(1).get("tags"));
        assertEquals(0, VoiceDictYamlScalarPolicy.parseYamlBlocks(null).size());
        assertEquals(0, VoiceDictYamlScalarPolicy.parseYamlBlocks("  \n# only\n").size());
    }

    @Test
    public void normalizesGenderAgeBooleanAndComment() {
        assertEquals("male", VoiceDictYamlScalarPolicy.normalizeGender("M"));
        assertEquals("female", VoiceDictYamlScalarPolicy.normalizeGender("女性"));
        assertEquals("", VoiceDictYamlScalarPolicy.normalizeGender("unknown"));
        assertEquals("child", VoiceDictYamlScalarPolicy.normalizeAge("孩童"));
        assertEquals("teen", VoiceDictYamlScalarPolicy.normalizeAge("少年"));
        assertEquals("young", VoiceDictYamlScalarPolicy.normalizeAge("成年"));
        assertEquals("middle", VoiceDictYamlScalarPolicy.normalizeAge("壮年"));
        assertEquals("elder", VoiceDictYamlScalarPolicy.normalizeAge("老爷子"));
        assertTrue(VoiceDictYamlScalarPolicy.parseBool("已复核"));
        assertFalse(VoiceDictYamlScalarPolicy.parseBool("false"));
        assertEquals("key: 1 ", VoiceDictYamlScalarPolicy.stripComment("key: 1 # note"));
        assertEquals("x: \"a#b\"", VoiceDictYamlScalarPolicy.stripComment("x: \"a#b\""));
    }
}
