package org.nobody.multitts.cloud;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 音频编解码与 PCM/WAV 转换工具类：
 * 从 CloudAiTtsEngine 拆分，负责 WAV 解析、压缩音频（MP3/OGG/AAC 等）MediaCodec 解码、
 * 声道下混及线性重采样。
 */
public final class CloudAudioDecoder {

    private static final Object DECODER_LOCK = new Object();

    private CloudAudioDecoder() {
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

    public static CloudAiTtsEngine.WavData tryParseWavToPcm16Mono(byte[] wavOrPcm) {
        if (wavOrPcm == null || wavOrPcm.length < 44) return null;
        boolean isWav = wavOrPcm[0] == 'R' && wavOrPcm[1] == 'I'
                && wavOrPcm[2] == 'F' && wavOrPcm[3] == 'F'
                && wavOrPcm[8] == 'W' && wavOrPcm[9] == 'A'
                && wavOrPcm[10] == 'V' && wavOrPcm[11] == 'E';
        if (!isWav) return null;
        ByteBuffer bb = ByteBuffer.wrap(wavOrPcm).order(ByteOrder.LITTLE_ENDIAN);
        int audioFormat = 1;
        int bitsPerSample = 16;
        int wavChannels = 1;
        int parsedCh = bb.getShort(22) & 0xFFFF;
        if (parsedCh == 1 || parsedCh == 2) wavChannels = parsedCh;
        int sampleRate = bb.getInt(24);
        if (sampleRate < 8000 || sampleRate > 96000) sampleRate = 24000;
        byte[] pcm = null;
        int pos = 12;
        while (pos + 8 <= wavOrPcm.length) {
            int chunkSize = bb.getInt(pos + 4);
            if (wavOrPcm[pos] == 'd' && wavOrPcm[pos + 1] == 'a'
                    && wavOrPcm[pos + 2] == 't' && wavOrPcm[pos + 3] == 'a') {
                int dataStart = pos + 8;
                int dataEnd = (chunkSize > 0 && dataStart + chunkSize <= wavOrPcm.length)
                        ? dataStart + chunkSize
                        : wavOrPcm.length;
                pcm = Arrays.copyOfRange(wavOrPcm, dataStart, dataEnd);
                break;
            }
            if (chunkSize < 0) break;
            if (wavOrPcm[pos] == 'f' && wavOrPcm[pos + 1] == 'm'
                    && wavOrPcm[pos + 2] == 't' && wavOrPcm[pos + 3] == ' '
                    && pos + 24 <= wavOrPcm.length) {
                audioFormat = bb.getShort(pos + 8) & 0xFFFF;
                int ch = bb.getShort(pos + 10) & 0xFFFF;
                if (ch == 1 || ch == 2) wavChannels = ch;
                int r = bb.getInt(pos + 12);
                if (r >= 8000 && r <= 96000) sampleRate = r;
                bitsPerSample = bb.getShort(pos + 22) & 0xFFFF;
            }
            pos += 8 + chunkSize + (chunkSize & 1);
        }
        if (pcm == null) return new CloudAiTtsEngine.WavData(new byte[0], sampleRate);
        if (audioFormat == 3 && bitsPerSample == 32 && pcm.length >= 4) {
            int count = pcm.length / 4;
            byte[] pcm16 = new byte[count * 2];
            ByteBuffer inF = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer out16 = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < count; i++) {
                float f = Math.max(-1.0f, Math.min(1.0f, inF.getFloat(i * 4)));
                out16.putShort((short) Math.round(f * 32767.0f));
            }
            pcm = pcm16;
        } else if (audioFormat != 1 && audioFormat != 3) {
            return new CloudAiTtsEngine.WavData(new byte[0], sampleRate);
        }
        if (wavChannels == 2 && pcm.length >= 4) {
            pcm = stereoToMonoPcm16(pcm);
        }
        return new CloudAiTtsEngine.WavData(pcm, sampleRate);
    }

    public static byte[] stereoToMonoPcm16(byte[] stereo) {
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

    public static byte[] resamplePcm16Mono(byte[] src, int srcRate, int dstRate) {
        if (src == null || src.length < 4 || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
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

    public static byte[] ensureWavForPreview(Context ctx, byte[] wavOrCompressed) {
        if (wavOrCompressed == null || wavOrCompressed.length == 0) {
            return wavOrCompressed;
        }
        boolean isWav = wavOrCompressed.length >= 44
                && wavOrCompressed[0] == 'R' && wavOrCompressed[1] == 'I'
                && wavOrCompressed[2] == 'F' && wavOrCompressed[3] == 'F'
                && wavOrCompressed[8] == 'W' && wavOrCompressed[9] == 'A'
                && wavOrCompressed[10] == 'V' && wavOrCompressed[11] == 'E';
        if (isWav || ctx == null) {
            return wavOrCompressed;
        }
        int[] rate = new int[] { 24000 };
        byte[] pcm = decodeCompressedAudioToPcm(ctx, wavOrCompressed, rate);
        if (pcm != null && pcm.length > 0) {
            return pcm16MonoToWav(pcm, rate[0]);
        }
        return wavOrCompressed;
    }

    public static byte[] decodeCompressedAudioToPcm(Context ctx, byte[] encoded, int[] outSampleRate) {
        if (ctx == null || encoded == null || encoded.length == 0) return null;
        synchronized (DECODER_LOCK) {
            return decodeCompressedAudioToPcmLocked(ctx, encoded, outSampleRate);
        }
    }

    private static byte[] decodeCompressedAudioToPcmLocked(Context ctx, byte[] encoded, int[] outSampleRate) {
        File tmp = null;
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            tmp = File.createTempFile("cloud_tts_", ".audio", ctx.getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(encoded);
            }
            extractor.setDataSource(tmp.getAbsolutePath());
            int trackIndex = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i;
                    format = f;
                    break;
                }
            }
            if (trackIndex < 0 || format == null) {
                return null;
            }
            extractor.selectTrack(trackIndex);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                outSampleRate[0] = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            }
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    : 1;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long decodeStartMs = System.currentTimeMillis();
            int idlePolls = 0;
            while (!outputDone) {
                if (System.currentTimeMillis() - decodeStartMs > 12000L || idlePolls > 1200) {
                    break;
                }
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        int sampleSize = inBuf != null ? extractor.readSampleData(inBuf, 0) : -1;
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                    if (outBuf != null && info.size > 0) {
                        byte[] chunk = new byte[info.size];
                        outBuf.position(info.offset);
                        outBuf.get(chunk);
                        if (channels == 2) {
                            for (int i = 0; i + 3 < chunk.length; i += 4) {
                                pcmOut.write(chunk[i]);
                                pcmOut.write(chunk[i + 1]);
                            }
                        } else {
                            pcmOut.write(chunk);
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    idlePolls = 0;
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    idlePolls = 0;
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        outSampleRate[0] = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                } else {
                    idlePolls++;
                }
            }
            return pcmOut.toByteArray();
        } catch (Exception | LinkageError ignored) {
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Exception ignored) {
            }
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }
}
