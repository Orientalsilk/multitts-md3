package org.nobody.multitts.cloud;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.TextUtils;

import java.io.File;
import java.io.FileInputStream;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * fix109：离线/内置宿主音色的应用内试听兜底。
 *
 * <p>小米、微软离线、字节离线、百度离线等音色走宿主的原生引擎/PCM 链路，
 * {@link VoiceProbeSampler} 没有现成的直连客户端。这里改为通过系统
 * {@link android.speech.tts.TextToSpeech} 显式绑定本应用的 TTS 引擎服务，
 * 选中同一个 speaker id 合成一小段 WAV，再解析成 PCM16 交给试听播放器。
 * 这样不需要猜宿主私有类构造，也不会改动正在阅读时的朗读链路。</p>
 */
final class HostTtsPreview {

    private static final long INIT_TIMEOUT_MS = 4500L;
    private static final long SYNTH_TIMEOUT_MS = 9000L;

    static volatile String lastError = "";

    private HostTtsPreview() {}

    static synchronized VoiceProbeSampler.Sample synthesize(Context ctx, String voiceId, String text, int maxProbeMs) {
        lastError = "";
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            lastError = "empty_id";
            return null;
        }
        Context appCtx = ctx.getApplicationContext();
        String say = TextUtils.isEmpty(text) ? VoiceProbeSampler.PROBE_TEXT : text.trim();
        if (say.length() > 80) say = say.substring(0, 80);
        int probeMs = maxProbeMs <= 0 ? VoiceProbeSampler.MAX_PROBE_MS : Math.min(5000, maxProbeMs);

        HandlerThread looperThread = new HandlerThread("mt-host-tts-preview");
        looperThread.start();
        Handler looper = new Handler(looperThread.getLooper());
        final TextToSpeech[] holder = new TextToSpeech[1];
        final CountDownLatch initLatch = new CountDownLatch(1);
        final int[] initStatus = new int[]{TextToSpeech.ERROR};
        final String enginePkg = appCtx.getPackageName();
        try {
            looper.post(() -> {
                try {
                    holder[0] = new TextToSpeech(appCtx, status -> {
                        initStatus[0] = status;
                        initLatch.countDown();
                    }, enginePkg);
                } catch (Throwable t) {
                    lastError = "host_init:" + t.getClass().getSimpleName();
                    initLatch.countDown();
                }
            });
            if (!initLatch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                lastError = "host_init_timeout";
                return null;
            }
            TextToSpeech tts = holder[0];
            if (tts == null || initStatus[0] != TextToSpeech.SUCCESS) {
                if (lastError.isEmpty()) lastError = "host_init_failed(" + initStatus[0] + ")";
                return null;
            }

            Set<Voice> voices = null;
            try { voices = tts.getVoices(); } catch (Throwable ignored) {}
            Voice target = null;
            if (voices != null) {
                for (Voice v : voices) {
                    if (v == null) continue;
                    String name = v.getName();
                    if (voiceId.equals(name)) { target = v; break; }
                }
                if (target == null) {
                    // 少数系统会给音色名加语言前缀或做规范化，再按尾部 id 兜底匹配一次
                    for (Voice v : voices) {
                        if (v == null || v.getName() == null) continue;
                        String name = v.getName();
                        if (name.endsWith(":" + voiceId) || name.endsWith("/" + voiceId)) {
                            target = v; break;
                        }
                    }
                }
            }
            if (target == null) {
                lastError = "host_voice_missing";
                return null;
            }
            try { tts.setSpeechRate(1.0f); tts.setPitch(1.0f); } catch (Throwable ignored) {}
            int setRes = tts.setVoice(target);
            if (setRes != TextToSpeech.SUCCESS) {
                lastError = "host_set_voice_failed";
                return null;
            }

            final CountDownLatch synthLatch = new CountDownLatch(1);
            final String[] synthError = new String[]{null};
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {}
                @Override public void onDone(String utteranceId) { synthLatch.countDown(); }
                @Override public void onError(String utteranceId) { synthError[0] = "host_on_error"; synthLatch.countDown(); }
                @Override public void onError(String utteranceId, int errorCode) {
                    synthError[0] = "host_on_error(" + errorCode + ")";
                    synthLatch.countDown();
                }
            });

            File wav = new File(appCtx.getCacheDir(), "mt_host_preview_" + System.nanoTime() + ".wav");
            String uttId = "mt_preview_" + System.nanoTime();
            int synthRes = tts.synthesizeToFile(say, new Bundle(), wav, uttId);
            if (synthRes != TextToSpeech.SUCCESS) {
                lastError = "host_synth_reject(" + synthRes + ")";
                wav.delete();
                return null;
            }
            if (!synthLatch.await(SYNTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                try { tts.stop(); } catch (Throwable ignored) {}
                lastError = "host_synth_timeout";
                wav.delete();
                return null;
            }
            if (synthError[0] != null) {
                lastError = synthError[0];
                wav.delete();
                return null;
            }
            byte[] raw = readAll(wav);
            wav.delete();
            if (raw == null || raw.length < 44) {
                lastError = "host_empty(" + (raw == null ? 0 : raw.length) + "B)";
                return null;
            }

            int[] rateRef = new int[]{0};
            byte[] pcm = null;
            try {
                CloudAiTtsEngine.WavData wavData = CloudAiTtsEngine.tryParseWavToPcm16Mono(raw);
                if (wavData != null && wavData.pcm != null && wavData.pcm.length > 0) {
                    pcm = wavData.pcm;
                    rateRef[0] = wavData.sampleRate;
                }
            } catch (Throwable ignored) {}
            if (pcm == null || pcm.length < 64) {
                try {
                    pcm = CloudAiTtsEngine.decodeCompressedAudioToPcm(appCtx, raw, rateRef);
                } catch (Throwable ignored) {}
            }
            if (pcm == null || pcm.length < 64) {
                lastError = "host_bad_audio(" + raw.length + "B)";
                return null;
            }
            int sr = rateRef[0] >= 8000 ? rateRef[0] : 24000;
            int maxBytes = Math.min(pcm.length, (int) ((long) sr * 2L * probeMs / 1000L));
            maxBytes &= ~1;
            if (maxBytes > 0 && maxBytes < pcm.length) {
                byte[] cut = new byte[maxBytes];
                System.arraycopy(pcm, 0, cut, 0, maxBytes);
                pcm = cut;
            }
            if (pcm.length < 64) {
                lastError = "host_short:" + pcm.length;
                return null;
            }
            return new VoiceProbeSampler.Sample(pcm, sr);
        } catch (Throwable t) {
            lastError = "host_ex:" + t.getClass().getSimpleName();
            return null;
        } finally {
            TextToSpeech tts = holder[0];
            if (tts != null) {
                try { tts.stop(); } catch (Throwable ignored) {}
                try { tts.shutdown(); } catch (Throwable ignored) {}
            }
            try { looperThread.quitSafely(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] readAll(File f) {
        if (f == null || !f.exists() || f.length() <= 0) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            long len = f.length();
            if (len > 4L * 1024L * 1024L) return null;
            byte[] data = new byte[(int) len];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n <= 0) break;
                off += n;
            }
            if (off == data.length) return data;
            byte[] cut = new byte[off];
            System.arraycopy(data, 0, cut, 0, off);
            return cut;
        } catch (Throwable t) {
            return null;
        }
    }
}