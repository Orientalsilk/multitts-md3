package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AudioGainPolicyTest {

    @Test
    public void clampsGainIntoConfiguredRange() {
        assertEquals(1.0f, AudioGainPolicy.clamp(Float.NaN), 0.0001f);
        assertEquals(0.4f, AudioGainPolicy.clamp(0.1f), 0.0001f);
        assertEquals(1.8f, AudioGainPolicy.clamp(2.5f), 0.0001f);
        assertEquals(1.2f, AudioGainPolicy.clamp(1.2f), 0.0001f);
    }

    @Test
    public void normalizesEngineKeyAliasesAndSuffixes() {
        assertEquals("huoshan", AudioGainPolicy.normalizeKey("huoshan_tts"));
        assertEquals("edgetts", AudioGainPolicy.normalizeKey("  EdgeTTS_v2  "));
        assertEquals("volc", AudioGainPolicy.normalizeKey("my_volc_engine"));
        assertEquals("", AudioGainPolicy.normalizeKey(null));
        assertEquals("custom", AudioGainPolicy.normalizeKey(" Custom "));
    }

    @Test
    public void exposesDefaultsAndKnownKeys() {
        assertEquals(1.10f, AudioGainPolicy.defaultGain("edge"), 0.0001f);
        assertEquals(0.92f, AudioGainPolicy.defaultGain("huoshan_tts"), 0.0001f);
        assertEquals(0.96f, AudioGainPolicy.defaultGain("baidu"), 0.0001f);
        assertEquals(1.04f, AudioGainPolicy.defaultGain("polly"), 0.0001f);
        assertEquals(1.0f, AudioGainPolicy.defaultGain("unknown"), 0.0001f);
        assertEquals(1.0f, AudioGainPolicy.defaultGain(null), 0.0001f);
        assertTrue(AudioGainPolicy.knownEngineKeys().contains("mimo"));
        assertTrue(AudioGainPolicy.knownEngineKeys().contains("glm"));
        assertFalse(AudioGainPolicy.knownEngineKeys().contains("unknown"));
    }

    @Test
    public void formatsGainDescriptionInDb() {
        assertEquals("+0.0 dB", AudioGainPolicy.describe(1.0f));
        assertEquals("+0.8 dB", AudioGainPolicy.describe(1.10f));
        assertEquals("-0.7 dB", AudioGainPolicy.describe(0.92f));
        assertTrue(AudioGainPolicy.describe(0.0f).startsWith("-40.0"));
    }
}
