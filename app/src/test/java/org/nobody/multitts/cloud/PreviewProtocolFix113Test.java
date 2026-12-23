package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.*;

/** fix113：离线试听照抄宿主顶栏 Bundle 协议 + 直连试听采样率不再错位。 */
public class PreviewProtocolFix113Test {

    @Test
    public void hostPreviewBundleMirrorsTopBarForceUseProtocol() {
        HostTtsPreview.PreviewParams p = HostTtsPreview.buildPreviewParams(
                "bdetts_4114_112", Locale.SIMPLIFIED_CHINESE, 1700000000000L);
        assertTrue("必须带 forceUse=true，否则宿主 TTSService 会忽略指定 speaker", p.forceUse);
        assertEquals("bdetts_4114_112", p.voiceName);
        assertEquals("bdetts_4114_112", p.voice);
        assertEquals("宿主默认语速口径 300 对应 0~100 的 50", 300, p.rate);
        assertEquals("宿主默认音调口径 100 对应 1.0", 100, p.pitch);
        assertEquals(50.0f, p.volume, 0.01f);
        assertEquals("zho", p.language);
        assertEquals("CHN", p.country);
        assertEquals("sample#1700000000000", p.utteranceId);
    }

    @Test
    public void hostVoiceIdMatchingToleratesPoolIndexSuffix() {
        assertTrue(HostTtsPreview.matchesVoiceId("bdetts_4114_112", "bdetts_4114_112_1"));
        assertTrue(HostTtsPreview.matchesVoiceId("bdetts_4114_112_1", "bdetts_4114_112"));
        assertTrue(HostTtsPreview.matchesVoiceId("bdetts_4114_112", "bdetts_4114_112"));
        assertTrue(HostTtsPreview.matchesVoiceId("zh-CN:xiaomi_voice_1", "xiaomi_voice_1"));
        assertFalse(HostTtsPreview.matchesVoiceId("bdetts_4114_112", "bdetts_4114_113_1"));
        assertFalse(HostTtsPreview.matchesVoiceId(null, "x"));
    }

    @Test
    public void directProbePinsOutputTo24k() {
        assertEquals(24000, DirectTtsPipeline.PROBE_SAMPLE_RATE);
    }

    @Test
    public void directShortAndMissingSpeakerAlsoFallBackToHostPreview() {
        assertTrue(VoicePreviewPlayer.shouldFallbackToHost("non_cloud"));
        assertTrue(VoicePreviewPlayer.shouldFallbackToHost("speaker_null"));
        assertTrue(VoicePreviewPlayer.shouldFallbackToHost("direct:timeout"));
        assertTrue(VoicePreviewPlayer.shouldFallbackToHost("direct_short:1024"));
        assertFalse(VoicePreviewPlayer.shouldFallbackToHost("bad_audio(12B)"));
        assertFalse(VoicePreviewPlayer.shouldFallbackToHost("engine_null"));
    }
}
