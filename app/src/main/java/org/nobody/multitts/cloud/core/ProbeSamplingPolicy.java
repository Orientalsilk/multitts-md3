package org.nobody.multitts.cloud.core;

/**
 * 音色试听采样纯策略：voiceId 前缀剥离、试听文本/时长归一、PCM 截断与响应头可打印化。
 */
public final class ProbeSamplingPolicy {

    public static final String PROBE_TEXT = "你好，我是这个音色。";
    public static final int MAX_PROBE_MS = 1500;
    public static final int MAX_TEXT_LENGTH = 60;
    public static final int MAX_ALLOWED_PROBE_MS = 4000;
    public static final int HEAD_BYTES = 16;

    private ProbeSamplingPolicy() {}

    /** `cloud:<引擎 code>` 是引擎级声音池条目，采样/取 speaker 前必须剥掉前缀。 */
    public static String stripCloudPrefix(String voiceId) {
        if (voiceId == null) {
            return null;
        }
        if (voiceId.startsWith("cloud:")) {
            return voiceId.substring("cloud:".length());
        }
        return voiceId;
    }

    public static String normalizeProbeText(String text) {
        String say = (text == null || text.isEmpty()) ? PROBE_TEXT : text.trim();
        if (say.length() > MAX_TEXT_LENGTH) say = say.substring(0, MAX_TEXT_LENGTH);
        return say;
    }

    public static int clampProbeMs(int maxProbeMs) {
        return maxProbeMs <= 0 ? MAX_PROBE_MS : Math.min(MAX_ALLOWED_PROBE_MS, maxProbeMs);
    }

    /** 按采样率与目标毫秒数截取 PCM16 单声道前段；无需截断时返回原数组。 */
    public static byte[] trimProbePcm(byte[] pcm, int sampleRate, int probeMs) {
        if (pcm == null || pcm.length == 0) return pcm;
        int maxB = Math.min(pcm.length, (sampleRate * 2 * probeMs) / 1000);
        if (maxB > 0 && maxB < pcm.length) {
            byte[] cut = new byte[maxB];
            System.arraycopy(pcm, 0, cut, 0, maxB);
            return cut;
        }
        return pcm;
    }

    /** 原始响应头，去掉不可打印字符，最多 16 个。 */
    public static String headOf(byte[] raw) {
        if (raw == null || raw.length == 0) return "-";
        StringBuilder sb = new StringBuilder(HEAD_BYTES);
        int n = Math.min(HEAD_BYTES, raw.length);
        for (int i = 0; i < n; i++) {
            int c = raw[i] & 0xFF;
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return sb.toString();
    }
}
