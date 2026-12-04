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

        Engine postEng = new Engine("http_3", "Post");
        postEng.type = "http";
        postEng.url = "http://127.0.0.1:8080/api/tts,{\"method\":\"POST\",\"body\":\"{}\"}";
        assertFalse(CloudAiTtsEngine.isPlainHttpEngine(postEng));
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
}
