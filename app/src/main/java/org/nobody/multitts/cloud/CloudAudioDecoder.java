package org.nobody.multitts.cloud;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 音频编解码与 PCM/WAV 转换工具类：
 * 从 CloudAiTtsEngine 拆分，负责 WAV 解析、压缩音频（MP3/OGG/AAC 等）MediaCodec 解码、
 * 声道下混及线性重采样。
 */
public final class CloudAudioDecoder {

    private static final Semaphore DECODER_PERMITS = new Semaphore(2, true);

    private CloudAudioDecoder() {
    }

    public static byte[] pcm16MonoToWav(byte[] pcm, int sampleRate) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.pcm16MonoToWav(pcm, sampleRate);
    }

    public static final int ENCODING_PCM_24BIT_PACKED = 21;
    public static final int ENCODING_PCM_32BIT = 22;
    private static final String KEY_PCM_ENCODING_COMPAT = "pcm-encoding";

    public static boolean isSupportedPcmEncoding(int audioFormat) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.isSupportedPcmEncoding(audioFormat);
    }

    public static int bytesPerSampleForEncoding(int audioFormat) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.bytesPerSampleForEncoding(audioFormat);
    }

    public static String describePcmEncoding(int audioFormat) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.describePcmEncoding(audioFormat);
    }

    public static byte[] convertPcmToPcm16Mono(byte[] src, int offset, int length, int audioFormat, int channelCount) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy
                .convertPcmToPcm16Mono(src, offset, length, audioFormat, channelCount);
    }

    public static CloudAiTtsEngine.WavData tryParseWavToPcm16Mono(byte[] wavOrPcm) {
        org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.ParsedWav parsed =
                org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.parseWavToPcm16Mono(wavOrPcm);
        return parsed == null ? null : new CloudAiTtsEngine.WavData(parsed.pcm, parsed.sampleRate);
    }

    public static byte[] stereoToMonoPcm16(byte[] stereo) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.stereoToMonoPcm16(stereo);
    }

    public static byte[] resamplePcm16Mono(byte[] src, int srcRate, int dstRate) {
        return org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.resamplePcm16Mono(src, srcRate, dstRate);
    }

    public static byte[] ensureWavForPreview(Context ctx, byte[] wavOrCompressed) {
        if (wavOrCompressed == null || wavOrCompressed.length == 0) {
            return wavOrCompressed;
        }
        boolean isWav = org.nobody.multitts.cloud.core.AudioPcmFormatPolicy.isWavHeader(wavOrCompressed);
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

    public interface CancelCheck {
        boolean isCancelled();
    }

    public static byte[] decodeCompressedAudioToPcm(Context ctx, byte[] encoded, int[] outSampleRate) {
        return decodeCompressedAudioToPcm(ctx, encoded, outSampleRate, (CancelCheck) null);
    }

    public static byte[] decodeCompressedAudioToPcm(Context ctx, byte[] encoded, int[] outSampleRate, final AtomicBoolean cancelled) {
        return decodeCompressedAudioToPcm(ctx, encoded, outSampleRate,
                cancelled != null ? cancelled::get : null);
    }

    public static byte[] decodeCompressedAudioToPcm(Context ctx, byte[] encoded, int[] outSampleRate, CancelCheck cancelCheck) {
        if (ctx == null || encoded == null || encoded.length == 0) return null;
        if (cancelCheck != null && cancelCheck.isCancelled()) return null;
        boolean acquired = false;
        try {
            DECODER_PERMITS.acquire();
            acquired = true;
            if (cancelCheck != null && cancelCheck.isCancelled()) return null;
            return decodeCompressedAudioToPcmLocked(ctx, encoded, outSampleRate, cancelCheck);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (acquired) {
                DECODER_PERMITS.release();
            }
        }
    }

    private static byte[] decodeCompressedAudioToPcmLocked(Context ctx, byte[] encoded, int[] outSampleRate, CancelCheck cancelCheck) {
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
            int pcmEncoding = format.containsKey(KEY_PCM_ENCODING_COMPAT)
                    ? format.getInteger(KEY_PCM_ENCODING_COMPAT)
                    : AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] frameCarry = new byte[16];
            int frameCarryLen = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            long decodeStartMs = System.currentTimeMillis();
            int idlePolls = 0;
            while (!outputDone) {
                if ((cancelCheck != null && cancelCheck.isCancelled())
                        || System.currentTimeMillis() - decodeStartMs > 12000L || idlePolls > 1200) {
                    if (cancelCheck != null && cancelCheck.isCancelled()) return null;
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
                        if (!isSupportedPcmEncoding(pcmEncoding) || (channels != 1 && channels != 2)) {
                            codec.releaseOutputBuffer(outIdx, false);
                            return null;
                        }
                        int bytesPerSample = bytesPerSampleForEncoding(pcmEncoding);
                        int frameBytes = bytesPerSample * channels;
                        byte[] chunk = new byte[frameCarryLen + info.size];
                        if (frameCarryLen > 0) {
                            System.arraycopy(frameCarry, 0, chunk, 0, frameCarryLen);
                        }
                        outBuf.position(info.offset);
                        outBuf.get(chunk, frameCarryLen, info.size);
                        int usable = (chunk.length / frameBytes) * frameBytes;
                        frameCarryLen = chunk.length - usable;
                        if (frameCarryLen > 0) {
                            System.arraycopy(chunk, usable, frameCarry, 0, frameCarryLen);
                        }
                        if (usable > 0) {
                            byte[] mono16 = convertPcmToPcm16Mono(chunk, 0, usable, pcmEncoding, channels);
                            if (mono16.length > 0) {
                                pcmOut.write(mono16);
                            }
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
                    if (outFmt.containsKey(KEY_PCM_ENCODING_COMPAT)) {
                        pcmEncoding = outFmt.getInteger(KEY_PCM_ENCODING_COMPAT);
                    }
                } else {
                    idlePolls++;
                }
            }
            if (!outputDone) return null; // 解码超时/未拿到 EOS：绝不能用半截 PCM 冒充完整音频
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
