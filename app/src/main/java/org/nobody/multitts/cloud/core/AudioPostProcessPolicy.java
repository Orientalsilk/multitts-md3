package org.nobody.multitts.cloud.core;

/**
 * 后处理回调中的纯音频/音色键规则：RMS 增益平滑、音色键归一与变更判定、
 * 段尾淡出静音生成、静音写入块对齐。
 */
public final class AudioPostProcessPolicy {

    private static final float GAIN_SMOOTH_REFERENCE_MS = 20.0f;

    private AudioPostProcessPolicy() {
    }

    public static float smoothRmsGain(float previousGain, float desiredGain, int sampleValues,
                                      int sampleRate, int channelCount, boolean hasPrevious) {
        if (sampleValues <= 0 || sampleRate <= 0) return previousGain;
        int channels = Math.max(1, channelCount);
        double frames = (double) sampleValues / channels;
        double referenceFrames = sampleRate * (GAIN_SMOOTH_REFERENCE_MS / 1000.0);
        double durationRatio = frames / Math.max(1.0, referenceFrames);
        float baseAlpha = hasPrevious
                ? (desiredGain < previousGain ? 0.16f : 0.15f)
                : 0.45f;
        float alpha = (float) (1.0 - Math.pow(1.0 - baseAlpha, durationRatio));
        if (alpha < 0.0f) alpha = 0.0f;
        if (alpha > 1.0f) alpha = 1.0f;
        return previousGain * (1.0f - alpha) + desiredGain * alpha;
    }

    public static String normalizeSpeakerKey(String key) {
        return (key != null && !key.trim().isEmpty()) ? key.trim() : "default";
    }

    public static boolean hasSpeakerKeyChanged(String current, String next) {
        return !normalizeSpeakerKey(current).equals(normalizeSpeakerKey(next));
    }

    public static byte[] buildFadeOutSilence(int sampleRate, int channelCount, int totalBytes,
                                             int lastLeft, int lastRight) {
        int channels = Math.max(1, channelCount);
        int evenBytes = Math.max(0, totalBytes & ~1);
        byte[] silence = new byte[evenBytes];
        int frames = evenBytes / (channels * 2);
        if (frames <= 0) return silence;
        int fadeFrames = Math.min(frames, Math.max(1, (Math.max(1, sampleRate) * 6) / 1000));
        for (int frame = 0; frame < fadeFrames; frame++) {
            float gain = 1.0f - ((float) (frame + 1) / (float) fadeFrames);
            for (int channel = 0; channel < channels; channel++) {
                int sample = Math.round((channel == 1 ? lastRight : lastLeft) * gain);
                int index = (frame * channels + channel) * 2;
                silence[index] = (byte) (sample & 0xFF);
                silence[index + 1] = (byte) ((sample >> 8) & 0xFF);
            }
        }
        return silence;
    }

    /** 从属模式由阅读器统一控响度；非从属把倍率限制在 0..3 之间。 */
    public static float effectiveVolumeScale(boolean slave, float fallbackScale) {
        return slave ? 1.0f : Math.max(0.0f, Math.min(3.0f, fallbackScale));
    }

    /** 客户端音量百分比：50 * 引擎增益 * 旁白系数，限制在 0..150。 */
    public static float clientVolume(float engineGain, float narrationFactor) {
        return Math.max(0.0f, Math.min(150.0f, 50.0f * engineGain * narrationFactor));
    }

    public static int alignedSilenceChunkSize(int preferredMax, int remaining) {
        if (remaining < 2) return 0;
        int max = Math.max(2, Math.min(8192, preferredMax));
        max &= ~1;
        if (max < 2) max = 2;
        return Math.min(max, remaining & ~1);
    }
}
