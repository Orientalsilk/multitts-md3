package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceRoutingPolicyTest {

    @Test
    public void matchesEngineCodeHandlesPrefixesAndCloudWrapper() {
        assertTrue(VoiceRoutingPolicy.matchesEngineCode("microsoft_zh-CN-Xiaoxiao", "microsoft"));
        assertTrue(VoiceRoutingPolicy.matchesEngineCode("bdetts:guoxue", "bdetts"));
        assertTrue(VoiceRoutingPolicy.matchesEngineCode("cloud:cloud_gemini_Algieba", "cloud_gemini"));
        assertFalse(VoiceRoutingPolicy.matchesEngineCode("bdetts_guoxue", "bdotts"));
        assertFalse(VoiceRoutingPolicy.matchesEngineCode(null, "bdotts"));
        assertFalse(VoiceRoutingPolicy.matchesEngineCode("bdotts_x", " "));
    }

    @Test
    public void findsFirstMatchingHostEngineCode() {
        org.junit.Assert.assertEquals("microsoft", VoiceRoutingPolicy.matchEngineCodeInList(
                "microsoft_zh-CN-Xiaoxiao",
                java.util.Arrays.asList("bdetts", "microsoft", "cloud_mimo")));
        org.junit.Assert.assertEquals("", VoiceRoutingPolicy.matchEngineCodeInList(
                "unknown_voice",
                java.util.Arrays.asList("bdetts", "microsoft")));
        org.junit.Assert.assertEquals("", VoiceRoutingPolicy.matchEngineCodeInList(
                "microsoft_x", null));
        org.junit.Assert.assertEquals("", VoiceRoutingPolicy.matchEngineCodeInList(
                null, java.util.Arrays.asList("microsoft")));
    }

    @Test
    public void extractsCloudCodeAndKeepsBareFallback() {
        assertEquals("cloud_gemini", VoiceRoutingPolicy.extractCloudEngineCode("cloud:cloud_gemini_Algieba"));
        assertEquals("cloud_gemini", VoiceRoutingPolicy.extractCloudEngineCode("cloud_gemini_Algieba"));
        assertEquals("cloud_only", VoiceRoutingPolicy.extractCloudEngineCode("cloud_only"));
        assertEquals("", VoiceRoutingPolicy.extractCloudEngineCode("microsoft_x"));
        assertEquals("", VoiceRoutingPolicy.extractCloudEngineCode(null));
    }

    @Test
    public void guessesCommonEnginePrefixesDeterministically() {
        assertEquals("xfpeiyin", VoiceRoutingPolicy.guessEngineCode("XfPeiyin_001"));
        assertEquals("volc_translate", VoiceRoutingPolicy.guessEngineCode("huoshan_voice"));
        assertEquals("bdotts", VoiceRoutingPolicy.guessEngineCode("bdotts_1"));
        assertEquals("bdetts", VoiceRoutingPolicy.guessEngineCode("bdetts_1"));
        assertEquals("microsoft", VoiceRoutingPolicy.guessEngineCode("msctts_1"));
        assertEquals("xiaomi", VoiceRoutingPolicy.guessEngineCode("xinghe_1"));
        assertEquals("edgetts", VoiceRoutingPolicy.guessEngineCode("EdgeTTS_1"));
        assertEquals("bytedance", VoiceRoutingPolicy.guessEngineCode("bytedance_1"));
        assertEquals("baidu", VoiceRoutingPolicy.guessEngineCode("baidu_1"));
        assertEquals("", VoiceRoutingPolicy.guessEngineCode("custom_1"));
    }

    @Test
    public void bookGroupingRejectsReservedAndExistingBookKeys() {
        assertTrue(VoiceRoutingPolicy.isGroupableRolePersonPair("男性主角", "程咬金"));
        assertFalse(VoiceRoutingPolicy.isGroupableRolePersonPair("男性主角", "旁白"));
        assertFalse(VoiceRoutingPolicy.isGroupableRolePersonPair("《贞观大闲人》男性主角", "程咬金"));
        assertFalse(VoiceRoutingPolicy.isGroupableRolePersonPair(" ", "程咬金"));
        assertFalse(VoiceRoutingPolicy.isGroupableRolePersonPair("男性主角", " "));
        assertFalse(VoiceRoutingPolicy.isGroupableRolePersonPair(null, "程咬金"));
    }
}
