package org.nobody.multitts.cloud.core;

/**
 * fix107：小米语音（星河）离线 JNI 输出的首包在起播瞬间常带一个直流台阶/爆点（听起来像“咔哒/小破音”）。
 * 仅在离线直通的小米音色路径上，先补 10ms 零静音，再对随后 24ms 做升余弦淡入（首采样增益为 0 → 1），
 * 让波形从 0 连续起振；只影响开头不到 35ms，不改后面任何采样。
 */
public final class OfflinePcmOnsetSmoother {
    private final int leadFrames;
    private final int fadeFrames;
    private int fadeRemaining;
    private boolean leadDone;

    public OfflinePcmOnsetSmoother(int sampleRate) {
        int rate = (sampleRate >= 8000 && sampleRate <= 96000) ? sampleRate : 16000;
        leadFrames = Math.max(1, rate * 10 / 1000);
        fadeFrames = Math.max(1, rate * 24 / 1000);
        fadeRemaining = fadeFrames;
    }

    /** 首次调用返回 10ms 的 PCM16 零静音（由调用方与缓存一起写入），之后返回 null。 */
    public byte[] takeLeadInBytes() {
        if (leadDone) return null;
        leadDone = true;
        return new byte[leadFrames * 2];
    }

    /**
     * 返回处理后的 PCM16 副本；淡入结束后返回 null，调用方直接透传原 buffer 零拷贝。
     * 奇数长度时尾字节原样保留。
     */
    public byte[] applyFadeIn(byte[] pcm, int offset, int length) {
        if (pcm == null || length <= 0 || fadeRemaining <= 0) return null;
        if (offset < 0 || offset + length > pcm.length) return null;
        byte[] out = new byte[length];
        int samples = length / 2;
        for (int i = 0; i < samples; i++) {
            int src = (pcm[offset + i * 2] & 0xFF) | (pcm[offset + i * 2 + 1] << 8);
            int sample = (short) src;
            if (fadeRemaining > 0) {
                float pos = (float) (fadeFrames - fadeRemaining) / (float) fadeFrames;
                float gain = (float) (0.5 - 0.5 * Math.cos(Math.PI * pos));
                int scaled = Math.round(sample * gain);
                if (scaled > Short.MAX_VALUE) scaled = Short.MAX_VALUE;
                if (scaled < Short.MIN_VALUE) scaled = Short.MIN_VALUE;
                sample = scaled;
                fadeRemaining--;
            }
            out[i * 2] = (byte) (sample & 0xFF);
            out[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        if ((length & 1) == 1) {
            out[length - 1] = pcm[offset + length - 1];
        }
        return out;
    }
}
