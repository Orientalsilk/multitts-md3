package org.nobody.multitts.cloud;

import org.junit.Test;
import org.nobody.multitts.tts.engine.Engine;

import static org.junit.Assert.*;

public class CloudTtsCoreTest {

    @Test
    public void testNormalizeHttpSpeedAndPitch() {
        assertEquals(1.0f, CloudAiTtsEngine.normalizeHttpSpeed(50.0f), 0.001f);
        assertEquals(1.5f, CloudAiTtsEngine.normalizeHttpSpeed(75.0f), 0.001f);
        assertEquals(1.0f, CloudAiTtsEngine.normalizeHttpSpeed(1.0f), 0.001f);
        assertEquals(0.25f, CloudAiTtsEngine.normalizeHttpSpeed(0.1f), 0.001f);

        assertEquals(1.0f, CloudAiTtsEngine.normalizePitchRatio(25.0f), 0.001f);
        assertEquals(1.2f, CloudAiTtsEngine.normalizePitchRatio(30.0f), 0.001f);
        assertEquals(1.0f, CloudAiTtsEngine.normalizePitchRatio(1.0f), 0.001f);
    }

    @Test
    public void testPlainHttpRouting() {
        Engine getEng = new Engine("http_1", "CloneTTS");
        getEng.type = "http";
        getEng.url = "http://127.0.0.1:8080/api/tts?text={{speakText}}&voice={{voiceCode}}";
        assertTrue(CloudAiTtsEngine.isPlainHttpEngine(getEng));
        assertTrue(CloudAiTtsEngine.shouldUseCloudEngine(getEng));
        assertTrue(CloudAiTtsEngine.isLocalLoopbackUrl(getEng.url));

        Engine jsEng = new Engine("http_2", "JS");
        jsEng.type = "http";
        jsEng.url = "http://127.0.0.1:8080/api/tts<js>eval()</js>";
        assertFalse(CloudAiTtsEngine.isPlainHttpEngine(jsEng));
    }

    @Test
    public void testEdgeFadeOnlyTouchesEdges() {
        byte[] pcm = new byte[4800];
        for (int i = 0; i < pcm.length; i += 2) {
            pcm[i] = 0x10;
            pcm[i + 1] = 0x27;
        }
        CloudAiTtsEngine.applyEdgeFadePcm16Mono(pcm, 24000, true, false);
        assertEquals(0, pcm[0]);
        assertEquals(0, pcm[1]);
        assertEquals(0x10, pcm[pcm.length - 2]);
        assertEquals(0x27, pcm[pcm.length - 1]);
    }

    @Test
    public void testMultiApiKeyListAndQuotaDetection() {
        CloudTtsConfig cfg = new CloudTtsConfig();
        cfg.apiKey = "  sk-key-1 \n\n sk-key-2 \r\n sk-key-3 ";
        java.util.List<String> keys = cfg.getApiKeyList();
        assertEquals(3, keys.size());
        assertEquals("sk-key-1", keys.get(0));
        assertEquals("sk-key-3", keys.get(2));

        assertTrue(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 429: Rate limit exceeded")));
        assertTrue(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 401: invalid_api_key")));
        assertFalse(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 500: Internal server error")));
    }

    @Test
    public void testAllZeroSilenceDetection() {
        assertTrue(CloudAiTtsEngine.isAllZeroPcm16(new byte[1024]));
        byte[] dither = new byte[1024];
        dither[100] = 10;
        assertTrue(CloudAiTtsEngine.isAllZeroPcm16(dither));
        byte[] speech = new byte[1024];
        speech[500] = 0x10;
        speech[501] = 0x05; // 1296
        assertFalse(CloudAiTtsEngine.isAllZeroPcm16(speech));
    }
}
