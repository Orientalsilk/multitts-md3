package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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
}
