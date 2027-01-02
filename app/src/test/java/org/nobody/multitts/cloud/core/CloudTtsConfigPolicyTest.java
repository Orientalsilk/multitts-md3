package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class CloudTtsConfigPolicyTest {

    @Test
    public void splitsApiKeysAndDropsBlankLines() {
        assertEquals(Arrays.asList("k1", "k2"),
                CloudTtsConfigPolicy.apiKeyList(" k1 \r\n\n k2 \n "));
        assertEquals(Collections.emptyList(), CloudTtsConfigPolicy.apiKeyList(null));
        assertEquals(Collections.emptyList(), CloudTtsConfigPolicy.apiKeyList("   "));
    }

    @Test
    public void cleansEffectiveEndpointAndFallsBackToDefault() {
        assertEquals("https://api.fish.audio/v1",
                CloudTtsConfigPolicy.effectiveBaseUrl("https://api.fish.audio/v1///", "fallback"));
        assertEquals("https://api.fish.audio/v1",
                CloudTtsConfigPolicy.effectiveBaseUrl("https://api.fish.audio/v1,={extra}", "fallback"));
        assertEquals("fallback",
                CloudTtsConfigPolicy.effectiveBaseUrl(null, "fallback"));
        assertEquals("fallback",
                CloudTtsConfigPolicy.effectiveBaseUrl("", "fallback"));
        assertEquals("https://host/v1",
                CloudTtsConfigPolicy.trimEndpoint("  https://host/v1,={x}  "));
    }

    @Test
    public void infersProvidersByUrlOrNameInPriorityOrder() {
        assertEquals("cloud_fishaudio",
                CloudTtsConfigPolicy.inferEngineType("https://api.fish.audio", ""));
        assertEquals("cloud_mimo",
                CloudTtsConfigPolicy.inferEngineType("https://api.xiaomimimo.com", ""));
        assertEquals("cloud_gemini",
                CloudTtsConfigPolicy.inferEngineType("https://generativelanguage.googleapis.com", ""));
        assertEquals("cloud_azure",
                CloudTtsConfigPolicy.inferEngineType("", "Azure Speech"));
        assertEquals("cloud_dashscope",
                CloudTtsConfigPolicy.inferEngineType("https://dashscope.aliyuncs.com", ""));
        assertEquals("cloud_polly",
                CloudTtsConfigPolicy.inferEngineType("https://polly.us-east-1.amazonaws.com", ""));
        assertEquals("cloud_volcengine",
                CloudTtsConfigPolicy.inferEngineType("https://openspeech.bytedance.com", ""));
        assertEquals("cloud_zhipu",
                CloudTtsConfigPolicy.inferEngineType("", "智谱 GLM-TTS"));
        assertNull(CloudTtsConfigPolicy.inferEngineType("https://example.com", "custom"));
    }

    @Test
    public void migratesRetiredGeminiModels() {
        assertEquals("gemini-3.8-flash-tts", CloudTtsConfigPolicy.migrateRetiredGeminiModel(null));
        assertEquals("gemini-3.8-flash-tts", CloudTtsConfigPolicy.migrateRetiredGeminiModel("models/"));
        assertEquals("gemini-3.8-flash-tts",
                CloudTtsConfigPolicy.migrateRetiredGeminiModel("gemini-2.5-flash-preview-tts"));
        assertEquals("gemini-3.8-flash-tts",
                CloudTtsConfigPolicy.migrateRetiredGeminiModel("models/gemini-3.1-flash-tts-preview"));
        assertEquals("gemini-3.8-flash-lite-tts",
                CloudTtsConfigPolicy.migrateRetiredGeminiModel("gemini-3.8-flash-lite-tts"));
        assertEquals("models/gemini-3.8-flash-tts",
                CloudTtsConfigPolicy.migrateRetiredGeminiModel(" models/gemini-3.8-flash-tts "));
    }

    @Test
    public void normalizesEndpointSpeedPitchAndLoopback() {
        assertEquals("", CloudTtsConfigPolicy.normalizeEndpointForCache(null));
        assertEquals("https://x/v1", CloudTtsConfigPolicy.normalizeEndpointForCache(" https://x/v1/// "));
        assertTrue(CloudTtsConfigPolicy.isLocalLoopbackUrl("http://127.0.0.1:8080"));
        assertTrue(CloudTtsConfigPolicy.isLocalLoopbackUrl("http://localhost:8080"));
        assertTrue(CloudTtsConfigPolicy.isLocalLoopbackUrl("http://[::1]:8080"));
        assertFalse(CloudTtsConfigPolicy.isLocalLoopbackUrl("https://example.com"));
        assertFalse(CloudTtsConfigPolicy.isLocalLoopbackUrl(null));
        assertEquals(1.0f, CloudTtsConfigPolicy.normalizeHttpSpeed(0f), 0.001f);
        assertEquals(1.0f, CloudTtsConfigPolicy.normalizeHttpSpeed(50f), 0.001f);
        assertEquals(1.5f, CloudTtsConfigPolicy.normalizeHttpSpeed(75f), 0.001f);
        assertEquals(0.25f, CloudTtsConfigPolicy.normalizeHttpSpeed(0.1f), 0.001f);
        assertEquals(1.0f, CloudTtsConfigPolicy.normalizePitchRatio(0f), 0.001f);
        assertEquals(1.5f, CloudTtsConfigPolicy.normalizePitchRatio(75f), 0.001f);
        assertEquals(2.0f, CloudTtsConfigPolicy.normalizePitchRatio(500f), 0.001f);
    }

    @Test
    public void resolvesEnrollModelAndPrefix() {
        assertEquals("qwen-audio-3.1-tts-flash", CloudTtsConfigPolicy.resolveEnrollTargetModel(null));
        assertEquals("qwen-audio-3.1-tts-flash", CloudTtsConfigPolicy.resolveEnrollTargetModel(" "));
        assertEquals("qwen-audio-3.1-tts-flash", CloudTtsConfigPolicy.resolveEnrollTargetModel(" qwen3-tts-plus "));
        assertEquals("custom-model", CloudTtsConfigPolicy.resolveEnrollTargetModel("custom-model"));
        assertEquals("", CloudTtsConfigPolicy.normalizeEnrollPrefix(null));
        assertEquals("", CloudTtsConfigPolicy.normalizeEnrollPrefix("中文--"));
        assertEquals("abc123", CloudTtsConfigPolicy.normalizeEnrollPrefix("AbC-123"));
        assertEquals("abcdefghij", CloudTtsConfigPolicy.normalizeEnrollPrefix("ABCDEFGHIJKLMN"));
    }

    @Test
    public void resolvesMimoCloneAndDesignModels() {
        assertTrue(CloudTtsConfigPolicy.isMimoCloneParam("cloud_file:x"));
        assertTrue(CloudTtsConfigPolicy.isMimoCloneParam("data:audio/wav;base64,abc"));
        assertTrue(CloudTtsConfigPolicy.isMimoCloneParam(new String(new char[129]).replace('\0', 'a')));
        assertFalse(CloudTtsConfigPolicy.isMimoCloneParam("白桦"));
        assertEquals("mimo-v2.5-tts-voiceclone",
                CloudTtsConfigPolicy.resolveMimoEffectiveModel("mimo-v2.5-tts", "cloud_file:clone", "", "mimo-v2.5-tts"));
        assertEquals("mimo-v2.5-tts-voicedesign",
                CloudTtsConfigPolicy.resolveMimoEffectiveModel("mimo-v2.5-tts", "design:温柔", "", "mimo-v2.5-tts"));
        assertEquals("mimo-v2.5-tts",
                CloudTtsConfigPolicy.resolveMimoEffectiveModel("", "白桦", "", "mimo-v2.5-tts"));
        assertEquals("mimo-v2.5-tts-voiceclone",
                CloudTtsConfigPolicy.resolveMimoEffectiveModel("", "", "data:audio/x", "mimo-v2.5-tts"));
        assertEquals("custom", CloudTtsConfigPolicy.resolveMimoEffectiveModel(" custom ", "", "", "mimo-v2.5-tts"));
    }
}
