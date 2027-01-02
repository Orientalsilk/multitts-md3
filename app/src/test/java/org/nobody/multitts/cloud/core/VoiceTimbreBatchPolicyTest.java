package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

public class VoiceTimbreBatchPolicyTest {

    @Test
    public void parsesGeminiAudioResponseAndLimitsToThreeStandardTags() {
        String resp = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":"
                + "\"```json\\n[\\\"低沉\\\",\\\"沉稳\\\",\\\"清亮\\\",\\\"沙哑\\\",\\\"未知\\\"]\\n```\"}]}}]}";
        assertEquals("低沉,沉稳,清亮",
                VoiceTimbreBatchPolicy.extractTagsFromGeminiAudioResponse(resp));
        assertEquals("", VoiceTimbreBatchPolicy.extractTagsFromGeminiAudioResponse("{}"));
        assertEquals("", VoiceTimbreBatchPolicy.extractTagsFromGeminiAudioResponse(null));
    }

    @Test
    public void parsesRawTextArrayWithNoiseAndSkipsNonStandardTags() {
        assertEquals("温柔,轻快",
                VoiceTimbreBatchPolicy.parseGeminiAudioTagsFromText("说明 [\"未知\", \"温柔\", \"轻快\"] 尾巴"));
        assertEquals("", VoiceTimbreBatchPolicy.parseGeminiAudioTagsFromText("no array"));
        assertEquals("", VoiceTimbreBatchPolicy.parseGeminiAudioTagsFromText("[\"未知\"]"));
    }

    @Test
    public void classifiesDeterministicProbeFailures() {
        assertTrue(VoiceTimbreBatchPolicy.isDeterministicProbeFailure("engine_null"));
        assertTrue(VoiceTimbreBatchPolicy.isDeterministicProbeFailure("speaker_null"));
        assertTrue(VoiceTimbreBatchPolicy.isDeterministicProbeFailure("synth_empty"));
        assertFalse(VoiceTimbreBatchPolicy.isDeterministicProbeFailure("timeout"));
        assertFalse(VoiceTimbreBatchPolicy.isDeterministicProbeFailure(null));
    }

    @Test
    public void buildsSummaryNoteWithKindsAndGeminiError() {
        Map<String, Integer> kinds = new LinkedHashMap<>();
        kinds.put("engine_null", 2);
        kinds.put("timeout", 1);
        assertEquals("采样失败 3（engine_null×2, timeout×1），Gemini:HTTP 404",
                VoiceTimbreBatchPolicy.buildSummaryNote(3, kinds, 1, "HTTP 404"));
        assertEquals("采样失败 1", VoiceTimbreBatchPolicy.buildSummaryNote(1, null, 0, ""));
        assertEquals("", VoiceTimbreBatchPolicy.buildSummaryNote(0, kinds, 0, "HTTP 404"));
        assertEquals("Gemini:HTTP 500", VoiceTimbreBatchPolicy.buildSummaryNote(0, null, 1, "HTTP 500"));
    }
}
