package org.nobody.multitts.cloud.core;

import java.util.Arrays;

/**
 * MPC1 原生 PCM 缓存条目编解码（纯 Java）。
 * 格式：4 字节魔数 "MPC1" + 4 字节大端采样率 + PCM 负载；采样率限定 8k–96k，整条上限 8 MiB。
 * 由 CloudPcmCache 与 PcmCaptureBuffer 共用，避免头格式与校验规则双份维护。
 */
public final class Mpc1PcmCodec {

    public static final int HEADER_BYTES = 8;
    public static final int MAX_NATIVE_ENTRY_BYTES = 8 * 1024 * 1024;
    public static final int MIN_SAMPLE_RATE = 8000;
    public static final int MAX_SAMPLE_RATE = 96000;
    private static final byte[] MAGIC = new byte[] {'M', 'P', 'C', '1'};

    public static final class Decoded {
        public final int sampleRate;
        public final byte[] pcm;

        Decoded(int sampleRate, byte[] pcm) {
            this.sampleRate = sampleRate;
            this.pcm = pcm;
        }
    }

    private Mpc1PcmCodec() {
    }

    public static boolean isValidSampleRate(int sampleRate) {
        return sampleRate >= MIN_SAMPLE_RATE && sampleRate <= MAX_SAMPLE_RATE;
    }

    public static void writeHeader(byte[] dest, int offset, int sampleRate) {
        System.arraycopy(MAGIC, 0, dest, offset, 4);
        dest[offset + 4] = (byte) ((sampleRate >>> 24) & 0xFF);
        dest[offset + 5] = (byte) ((sampleRate >>> 16) & 0xFF);
        dest[offset + 6] = (byte) ((sampleRate >>> 8) & 0xFF);
        dest[offset + 7] = (byte) (sampleRate & 0xFF);
    }

    /** 包装 PCM；参数或大小非法时返回 null。负载保持原样（不强制偶数）。 */
    public static byte[] wrap(int sampleRate, byte[] pcm) {
        if (pcm == null || pcm.length == 0
                || !isValidSampleRate(sampleRate)
                || pcm.length + HEADER_BYTES > MAX_NATIVE_ENTRY_BYTES) {
            return null;
        }
        byte[] wrapped = new byte[HEADER_BYTES + pcm.length];
        writeHeader(wrapped, 0, sampleRate);
        System.arraycopy(pcm, 0, wrapped, HEADER_BYTES, pcm.length);
        return wrapped;
    }

    public static boolean isWrapped(byte[] wrapped) {
        if (wrapped == null || wrapped.length <= HEADER_BYTES || wrapped.length > MAX_NATIVE_ENTRY_BYTES) {
            return false;
        }
        return wrapped[0] == MAGIC[0] && wrapped[1] == MAGIC[1]
                && wrapped[2] == MAGIC[2] && wrapped[3] == MAGIC[3];
    }

    /** 解析缓存条目并复制出 PCM；格式/长度/采样率非法或负载为空返回 null。 */
    public static Decoded decode(byte[] raw) {
        if (raw == null || raw.length <= HEADER_BYTES) return null;
        if (raw[0] != MAGIC[0] || raw[1] != MAGIC[1]
                || raw[2] != MAGIC[2] || raw[3] != MAGIC[3]) {
            return null;
        }
        int sr = ((raw[4] & 0xFF) << 24)
                | ((raw[5] & 0xFF) << 16)
                | ((raw[6] & 0xFF) << 8)
                | (raw[7] & 0xFF);
        if (!isValidSampleRate(sr)) return null;
        byte[] pcm = Arrays.copyOfRange(raw, HEADER_BYTES, raw.length);
        return pcm.length > 0 ? new Decoded(sr, pcm) : null;
    }
}
