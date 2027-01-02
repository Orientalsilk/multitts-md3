package org.nobody.multitts.cloud.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * PCM/WAV 纯数据转换策略：WAV 封装与解析、多编码转 PCM16 单声道、立体声下混、线性重采样。
 * 编码常量与 Android AudioFormat 对应，便于宿主兼容层直接传递。
 */
public final class AudioPcmFormatPolicy {

    public static final int ENCODING_DEFAULT = 1;
    public static final int ENCODING_PCM_16BIT = 2;
    public static final int ENCODING_PCM_8BIT = 3;
    public static final int ENCODING_PCM_FLOAT = 4;
    public static final int ENCODING_PCM_24BIT_PACKED = 21;
    public static final int ENCODING_PCM_32BIT = 22;

    private AudioPcmFormatPolicy() {
    }

    public static final class ParsedWav {
        public final byte[] pcm;
        public final int sampleRate;

        public ParsedWav(byte[] pcm, int sampleRate) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
        }
    }

    public static boolean isWavHeader(byte[] data) {
        return data != null && data.length >= 44
                && data[0] == 'R' && data[1] == 'I'
                && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'A'
                && data[10] == 'V' && data[11] == 'E';
    }

    public static byte[] pcm16MonoToWav(byte[] pcm, int sampleRate) {
        int totalDataLen = pcm.length + 36;
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        header.putInt(totalDataLen);
        header.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        header.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        header.putInt(16);
        header.putShort((short) 1);
        header.putShort((short) 1);
        header.putInt(sampleRate);
        header.putInt(sampleRate * 2);
        header.putShort((short) 2);
        header.putShort((short) 16);
        header.put("data".getBytes(StandardCharsets.US_ASCII));
        header.putInt(pcm.length);

        byte[] wav = new byte[44 + pcm.length];
        System.arraycopy(header.array(), 0, wav, 0, 44);
        System.arraycopy(pcm, 0, wav, 44, pcm.length);
        return wav;
    }

    public static boolean isSupportedPcmEncoding(int audioFormat) {
        return audioFormat == ENCODING_PCM_16BIT
                || audioFormat == ENCODING_DEFAULT
                || audioFormat == ENCODING_PCM_8BIT
                || audioFormat == ENCODING_PCM_FLOAT
                || audioFormat == ENCODING_PCM_24BIT_PACKED
                || audioFormat == ENCODING_PCM_32BIT;
    }

    public static int bytesPerSampleForEncoding(int audioFormat) {
        switch (audioFormat) {
            case ENCODING_PCM_8BIT:
                return 1;
            case ENCODING_PCM_16BIT:
            case ENCODING_DEFAULT:
                return 2;
            case ENCODING_PCM_24BIT_PACKED:
                return 3;
            case ENCODING_PCM_FLOAT:
            case ENCODING_PCM_32BIT:
                return 4;
            default:
                return 0;
        }
    }

    public static String describePcmEncoding(int audioFormat) {
        switch (audioFormat) {
            case ENCODING_DEFAULT:
                return "PCM_DEFAULT";
            case ENCODING_PCM_16BIT:
                return "PCM_16BIT";
            case ENCODING_PCM_8BIT:
                return "PCM_8BIT";
            case ENCODING_PCM_FLOAT:
                return "PCM_FLOAT";
            case ENCODING_PCM_24BIT_PACKED:
                return "PCM_24BIT";
            case ENCODING_PCM_32BIT:
                return "PCM_32BIT";
            default:
                return "UNKNOWN(" + audioFormat + ")";
        }
    }

    private static int readSampleAsPcm16(byte[] src, int pos, int audioFormat) {
        switch (audioFormat) {
            case ENCODING_PCM_8BIT:
                return ((src[pos] & 0xFF) - 128) << 8;
            case ENCODING_PCM_16BIT:
            case ENCODING_DEFAULT:
                return (short) ((src[pos] & 0xFF) | ((src[pos + 1] & 0xFF) << 8));
            case ENCODING_PCM_24BIT_PACKED: {
                int v24 = (src[pos] & 0xFF)
                        | ((src[pos + 1] & 0xFF) << 8)
                        | (src[pos + 2] << 16);
                return v24 >> 8;
            }
            case ENCODING_PCM_32BIT: {
                int v32 = (src[pos] & 0xFF)
                        | ((src[pos + 1] & 0xFF) << 8)
                        | ((src[pos + 2] & 0xFF) << 16)
                        | (src[pos + 3] << 24);
                return v32 >> 16;
            }
            case ENCODING_PCM_FLOAT: {
                int bits = (src[pos] & 0xFF)
                        | ((src[pos + 1] & 0xFF) << 8)
                        | ((src[pos + 2] & 0xFF) << 16)
                        | ((src[pos + 3] & 0xFF) << 24);
                float f = Float.intBitsToFloat(bits);
                if (Float.isNaN(f)) return 0;
                if (f > 1.0f) f = 1.0f;
                if (f < -1.0f) f = -1.0f;
                return Math.round(f * 32767.0f);
            }
            default:
                return 0;
        }
    }

    public static byte[] convertPcmToPcm16Mono(byte[] src, int offset, int length, int audioFormat, int channelCount) {
        if (src == null || length <= 0 || offset < 0 || offset + length > src.length) {
            return new byte[0];
        }
        if (channelCount != 1 && channelCount != 2) {
            return new byte[0];
        }
        int bytesPerSample = bytesPerSampleForEncoding(audioFormat);
        if (bytesPerSample <= 0) {
            return new byte[0];
        }
        int frameBytes = bytesPerSample * channelCount;
        int frames = length / frameBytes;
        if (frames <= 0) {
            return new byte[0];
        }
        if ((audioFormat == ENCODING_PCM_16BIT || audioFormat == ENCODING_DEFAULT)
                && channelCount == 1) {
            int usable = frames * 2;
            return Arrays.copyOfRange(src, offset, offset + usable);
        }
        byte[] out = new byte[frames * 2];
        int inPos = offset;
        int outPos = 0;
        for (int i = 0; i < frames; i++) {
            int s;
            if (channelCount == 2) {
                int l = readSampleAsPcm16(src, inPos, audioFormat);
                int r = readSampleAsPcm16(src, inPos + bytesPerSample, audioFormat);
                s = (l + r) >> 1;
            } else {
                s = readSampleAsPcm16(src, inPos, audioFormat);
            }
            if (s > Short.MAX_VALUE) s = Short.MAX_VALUE;
            if (s < Short.MIN_VALUE) s = Short.MIN_VALUE;
            out[outPos] = (byte) (s & 0xFF);
            out[outPos + 1] = (byte) ((s >>> 8) & 0xFF);
            inPos += frameBytes;
            outPos += 2;
        }
        return out;
    }

    public static ParsedWav parseWavToPcm16Mono(byte[] wavOrPcm) {
        if (!isWavHeader(wavOrPcm)) return null;
        ByteBuffer bb = ByteBuffer.wrap(wavOrPcm).order(ByteOrder.LITTLE_ENDIAN);
        int audioFormat = bb.getShort(20) & 0xFFFF;
        int wavChannels = bb.getShort(22) & 0xFFFF;
        int sampleRate = bb.getInt(24);
        if (sampleRate < 8000 || sampleRate > 96000) sampleRate = 24000;
        int bitsPerSample = bb.getShort(34) & 0xFFFF;
        byte[] pcm = null;
        int pos = 12;
        while (pos + 8 <= wavOrPcm.length) {
            int chunkSize = bb.getInt(pos + 4);
            if (wavOrPcm[pos] == 'd' && wavOrPcm[pos + 1] == 'a'
                    && wavOrPcm[pos + 2] == 't' && wavOrPcm[pos + 3] == 'a') {
                int dataStart = pos + 8;
                long dataEndLong = (long) dataStart + (long) chunkSize;
                int dataEnd = (chunkSize > 0 && dataEndLong <= wavOrPcm.length)
                        ? (int) dataEndLong
                        : wavOrPcm.length;
                pcm = Arrays.copyOfRange(wavOrPcm, dataStart, dataEnd);
                break;
            }
            if (chunkSize < 0) break;
            if (wavOrPcm[pos] == 'f' && wavOrPcm[pos + 1] == 'm'
                    && wavOrPcm[pos + 2] == 't' && wavOrPcm[pos + 3] == ' '
                    && pos + 24 <= wavOrPcm.length) {
                audioFormat = bb.getShort(pos + 8) & 0xFFFF;
                wavChannels = bb.getShort(pos + 10) & 0xFFFF;
                int r = bb.getInt(pos + 12);
                if (r >= 8000 && r <= 96000) sampleRate = r;
                bitsPerSample = bb.getShort(pos + 22) & 0xFFFF;
                if (audioFormat == 0xFFFE && pos + 40 <= wavOrPcm.length) {
                    // WAVE_FORMAT_EXTENSIBLE：真实编码在 SubFormat GUID 的前 2 字节
                    audioFormat = bb.getShort(pos + 8 + 24) & 0xFFFF;
                }
            }
            long nextPos = (long) pos + 8L + (long) chunkSize + (chunkSize & 1L);
            if (nextPos < 0L || nextPos > wavOrPcm.length) break;
            pos = (int) nextPos;
        }
        if (pcm == null || (wavChannels != 1 && wavChannels != 2)) {
            return new ParsedWav(new byte[0], sampleRate);
        }
        int pcmEncoding;
        if (audioFormat == 1) {
            if (bitsPerSample == 8) {
                pcmEncoding = ENCODING_PCM_8BIT;
            } else if (bitsPerSample == 16) {
                pcmEncoding = ENCODING_PCM_16BIT;
            } else if (bitsPerSample == 24) {
                pcmEncoding = ENCODING_PCM_24BIT_PACKED;
            } else if (bitsPerSample == 32) {
                pcmEncoding = ENCODING_PCM_32BIT;
            } else {
                return new ParsedWav(new byte[0], sampleRate);
            }
        } else if (audioFormat == 3 && bitsPerSample == 32) {
            pcmEncoding = ENCODING_PCM_FLOAT;
        } else {
            return new ParsedWav(new byte[0], sampleRate);
        }
        byte[] converted = convertPcmToPcm16Mono(pcm, 0, pcm.length, pcmEncoding, wavChannels);
        return new ParsedWav(converted, sampleRate);
    }

    public static byte[] stereoToMonoPcm16(byte[] stereo) {
        if (stereo == null) return new byte[0];
        int frames = stereo.length / 4;
        byte[] mono = new byte[frames * 2];
        ByteBuffer in = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frames; i++) {
            int l = in.getShort(i * 4);
            int r = in.getShort(i * 4 + 2);
            out.putShort((short) ((l + r) >> 1));
        }
        return mono;
    }

    public static byte[] resamplePcm16Mono(byte[] src, int srcRate, int dstRate) {        if (src == null || src.length < 4 || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
            return src;
        }
        int srcSamples = src.length / 2;
        int dstSamples = (int) Math.max(1L, ((long) srcSamples * dstRate) / srcRate);
        byte[] dst = new byte[dstSamples * 2];
        ByteBuffer in = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.wrap(dst).order(ByteOrder.LITTLE_ENDIAN);
        double ratio = dstSamples > 1 ? (double) (srcSamples - 1) / (dstSamples - 1) : 0.0;
        for (int i = 0; i < dstSamples; i++) {
            double pos = i * ratio;
            int idx = (int) pos;
            double frac = pos - idx;
            int s0 = in.getShort(idx * 2);
            int s1 = (idx + 1 < srcSamples) ? in.getShort((idx + 1) * 2) : s0;
            int interp = (int) Math.round(s0 + (s1 - s0) * frac);
            if (interp > Short.MAX_VALUE) interp = Short.MAX_VALUE;
            if (interp < Short.MIN_VALUE) interp = Short.MIN_VALUE;
            out.putShort((short) interp);
        }
        return dst;
    }

    /** 缓存前裁掉奇数末尾字节，保证 PCM16 样本完整。 */
    public static byte[] preparePcm16ForCache(byte[] pcm) {
        if (pcm == null) return null;
        int evenLength = pcm.length & ~1;
        if (evenLength <= 0) return new byte[0];
        return evenLength == pcm.length ? pcm : Arrays.copyOf(pcm, evenLength);
    }

    /** 多段合成统一采样率：只在已知上限更高时向上取整，非法值回落到 24k。 */
    public static int resolveUpwardTargetRate(int detectedRate, int maxKnownPlanRate, boolean multiSegment) {
        int base = (detectedRate >= 8000 && detectedRate <= 96000) ? detectedRate : maxKnownPlanRate;
        if (base < 8000 || base > 96000) base = 24000;
        return (multiSegment && maxKnownPlanRate >= 8000 && maxKnownPlanRate <= 96000 && maxKnownPlanRate > base)
                ? maxKnownPlanRate : base;
    }

    /** 计算不超过回调缓冲上限、且不拆开 PCM16 样本的写入块大小。 */
    public static int alignedPcmChunkSize(int preferredMax, int remaining, int minimum) {
        if (remaining < 2) return 0;
        int max = Math.max(minimum, Math.min(8192, preferredMax));
        max &= ~1;
        if (max < 2) max = 2;
        return Math.min(max, remaining & ~1);
    }

    /** 从 MIME/参数串（如 audio/L16;codec=pcm;rate=24000）解析采样率，非法时用默认值。 */
    public static int parseSampleRateFromMime(String mimeType, int fallbackRate) {
        if (mimeType == null || mimeType.isEmpty()) return fallbackRate;
        int rateIdx = mimeType.toLowerCase(java.util.Locale.US).indexOf("rate=");
        if (rateIdx >= 0) {
            try {
                String tail = mimeType.substring(rateIdx + 5).split("[;\\s]")[0];
                int parsed = Integer.parseInt(tail);
                if (parsed >= 8000 && parsed <= 96000) return parsed;
            } catch (Throwable ignored) {}
        }
        return fallbackRate;
    }

    /** 定位 RIFF/WAVE 中 data 块之后的 PCM 起点；非 WAV 或缺少 data 块时按旧行为返回 0/44。 */
    public static int findWavDataOffset(byte[] buf) {
        if (buf == null || buf.length < 44) return 0;
        if (buf[0] != 'R' || buf[1] != 'I' || buf[2] != 'F' || buf[3] != 'F') return 0;
        int pos = 12;
        while (pos + 8 <= buf.length) {
            if (buf[pos] == 'd' && buf[pos + 1] == 'a' && buf[pos + 2] == 't' && buf[pos + 3] == 'a') {
                return Math.min(buf.length, pos + 8);
            }
            int chunkSize = (buf[pos + 4] & 0xFF)
                    | ((buf[pos + 5] & 0xFF) << 8)
                    | ((buf[pos + 6] & 0xFF) << 16)
                    | ((buf[pos + 7] & 0xFF) << 24);
            if (chunkSize < 0) break;
            pos += 8 + chunkSize + (chunkSize & 1);
        }
        return 44;
    }
}
