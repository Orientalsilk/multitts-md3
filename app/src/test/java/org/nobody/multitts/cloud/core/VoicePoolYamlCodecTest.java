package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoicePoolYamlCodecTest {

    @Test
    public void removesOnlyMatchingBlockAndKeepsGroupTitle() {
        String yaml = "男性青年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 甲\n"
                + "  value: voice_a\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 乙\n"
                + "  value: \"voice_b\"\n"
                + "女性青年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 丙\n"
                + "  value: 'voice_c'\n";
        assertEquals("男性青年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 甲\n"
                + "  value: voice_a\n"
                + "女性青年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 丙\n"
                + "  value: 'voice_c'\n",
                VoicePoolYamlCodec.removeVoiceByValue(yaml, "voice_b"));
        assertEquals("男性青年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 甲\n"
                + "  value: voice_a\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  name: 乙\n"
                + "  value: \"voice_b\"\n"
                + "女性青年:\n",
                VoicePoolYamlCodec.removeVoiceByValue(yaml, "voice_c"));
    }

    @Test
    public void keepsTextWhenNoMatchOrInvalidInput() {
        String yaml = "男性青年:\n- !!VoiceItem\n  value: voice_a\n";
        assertEquals(yaml, VoicePoolYamlCodec.removeVoiceByValue(yaml, "missing"));
        assertEquals(null, VoicePoolYamlCodec.removeVoiceByValue(null, "voice_a"));
        assertEquals(yaml, VoicePoolYamlCodec.removeVoiceByValue(yaml, " "));
        assertEquals("", VoicePoolYamlCodec.removeVoiceByValue("", "voice_a"));
    }

    @Test
    public void matchesQuotedAndTrimmedValuesOnlyInValueLine() {
        assertTrue(VoicePoolYamlCodec.isMatchingVoiceBlock(
                "- !!VoiceItem\n  name: x\n  value: \"voice_b\"\n", "voice_b"));
        assertTrue(VoicePoolYamlCodec.isMatchingVoiceBlock(
                "- !!VoiceItem\n  value: 'voice_c'\n", "voice_c"));
        assertFalse(VoicePoolYamlCodec.isMatchingVoiceBlock(
                "- !!VoiceItem\n  name: value: voice_d\n  value: other\n", "voice_d"));
        assertFalse(VoicePoolYamlCodec.isMatchingVoiceBlock(null, "x"));
    }
}
