package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** fix108：角色试听首尾淡入淡出，避免起播/收尾咔哒。 */
public class VoicePreviewFix108Test {

    @Test
    public void fadeEdgesSilencesBothEndsAndKeepsBody() {
        int samples = 2000;
        byte[] raw = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short v = 12000;
            raw[i * 2] = (byte) (v & 0xff);
            raw[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
        }
        byte[] out = VoicePreviewPlayer.fadeEdges(raw, 24000);
        assertEquals(raw.length, out.length);
        assertEquals(0, sampleAt(out, 0));
        assertEquals(0, sampleAt(out, samples - 1));
        assertEquals(12000, sampleAt(out, samples / 2));
        assertTrue(Math.abs(sampleAt(out, 100)) < 12000);
        assertTrue(Math.abs(sampleAt(out, samples - 100)) < 12000);
    }

    @Test
    public void fadeEdgesHandlesTinyAndOddBuffers() {
        byte[] tiny = new byte[]{0x10, 0x20};
        byte[] out = VoicePreviewPlayer.fadeEdges(tiny, 16000);
        assertEquals(2, out.length);
        assertEquals(0, sampleAt(out, 0));
        byte[] odd = new byte[]{0x10, 0x20, 0x7f};
        assertEquals(2, VoicePreviewPlayer.fadeEdges(odd, 16000).length);
        assertEquals(0, VoicePreviewPlayer.fadeEdges(new byte[0], 24000).length);
    }

    private static short sampleAt(byte[] pcm, int idx) {
        return (short) ((pcm[idx * 2] & 0xff) | (pcm[idx * 2 + 1] << 8));
    }
}
