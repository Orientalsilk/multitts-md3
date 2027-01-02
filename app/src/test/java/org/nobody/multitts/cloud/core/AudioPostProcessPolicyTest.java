package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AudioPostProcessPolicyTest {

    @Test
    public void smoothsGainByDurationAndDirection() {
        assertEquals(1.0f, AudioPostProcessPolicy.smoothRmsGain(1.0f, 2.0f, 0, 24000, 1, true), 0.0001f);
        assertEquals(1.0f, AudioPostProcessPolicy.smoothRmsGain(1.0f, 2.0f, 480, 0, 1, true), 0.0001f);
        assertEquals(1.45f, AudioPostProcessPolicy.smoothRmsGain(1.0f, 2.0f, 480, 24000, 1, false), 0.0001f);
        assertEquals(1.84f, AudioPostProcessPolicy.smoothRmsGain(2.0f, 1.0f, 480, 24000, 1, true), 0.0001f);
        float near = AudioPostProcessPolicy.smoothRmsGain(1.0f, 2.0f, 24000, 24000, 1, true);
        assertTrue(near > 1.99f && near <= 2.0f);
    }

    @Test
    public void normalizesSpeakerKeys() {
        assertEquals("default", AudioPostProcessPolicy.normalizeSpeakerKey(null));
        assertEquals("default", AudioPostProcessPolicy.normalizeSpeakerKey("   "));
        assertEquals("Alice", AudioPostProcessPolicy.normalizeSpeakerKey(" Alice "));
        assertFalse(AudioPostProcessPolicy.hasSpeakerKeyChanged("Alice", " Alice "));
        assertFalse(AudioPostProcessPolicy.hasSpeakerKeyChanged(null, "default"));
        assertTrue(AudioPostProcessPolicy.hasSpeakerKeyChanged("Alice", "Bob"));
        assertTrue(AudioPostProcessPolicy.hasSpeakerKeyChanged("default", "Alice"));
    }

    @Test
    public void clampsVolumeScaleAndClientVolume() {
        assertEquals(1.0f, AudioPostProcessPolicy.effectiveVolumeScale(true, 2.5f), 0.0001f);
        assertEquals(2.5f, AudioPostProcessPolicy.effectiveVolumeScale(false, 2.5f), 0.0001f);
        assertEquals(3.0f, AudioPostProcessPolicy.effectiveVolumeScale(false, 9.0f), 0.0001f);
        assertEquals(0.0f, AudioPostProcessPolicy.effectiveVolumeScale(false, -1.0f), 0.0001f);
        assertEquals(75.0f, AudioPostProcessPolicy.clientVolume(1.5f, 1.0f), 0.0001f);
        assertEquals(150.0f, AudioPostProcessPolicy.clientVolume(2.0f, 3.0f), 0.0001f);
        assertEquals(0.0f, AudioPostProcessPolicy.clientVolume(-1.0f, 1.0f), 0.0001f);
    }

    @Test
    public void buildsFadeOutSilenceAndAlignsChunks() {
        byte[] silence = AudioPostProcessPolicy.buildFadeOutSilence(24000, 2, 100, 1000, 2000);
        assertEquals(100, silence.length);
        int left = (short) ((silence[0] & 0xFF) | (silence[1] << 8));
        int right = (short) ((silence[2] & 0xFF) | (silence[3] << 8));
        assertEquals(960, left);
        assertEquals(1920, right);
        assertEquals(0, silence[silence.length - 1]);
        assertEquals(0, AudioPostProcessPolicy.buildFadeOutSilence(24000, 1, 1, 1, 1).length);

        assertEquals(0, AudioPostProcessPolicy.alignedSilenceChunkSize(4096, 1));
        assertEquals(4096, AudioPostProcessPolicy.alignedSilenceChunkSize(4096, 9000));
        assertEquals(8192, AudioPostProcessPolicy.alignedSilenceChunkSize(9999, 9000));
        assertEquals(2, AudioPostProcessPolicy.alignedSilenceChunkSize(1, 100));
    }
}
