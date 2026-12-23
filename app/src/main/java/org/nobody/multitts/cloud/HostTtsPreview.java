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
import java.util.Locale;
import java.io.FileInputStream;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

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
    /** fix115：串行执行宿主 TTS，但用非阻塞轮询 + 请求序号取消，避免旧试听占锁 13.5 秒把新试听全部堵住。 */
    private static final ReentrantLock HOST_LOCK = new ReentrantLock(true);
    private static final AtomicLong REQUEST_SEQ = new AtomicLong();
    private static volatile TextToSpeech sActiveTts;

    static volatile String lastError = "";

    private HostTtsPreview() {}

    static VoiceProbeSampler.Sample synthesize(Context ctx, String voiceId, String text, int maxProbeMs) {
        final long req = REQUEST_SEQ.incrementAndGet();
        lastError = "";
        // 新请求进来先叫停上一条仍在等待的宿主 TTS；旧线程的 await 也会发现 req 变化并尽快释放锁。
        TextToSpeech prev = sActiveTts;
        if (prev != null) {
            try { prev.stop(); } catch (Throwable ignored) {}
        }
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            setError(req, "empty_id");
            return null;
        }
        Context appCtx = ctx.getApplicationContext();
        String say = TextUtils.isEmpty(text) ? VoiceProbeSampler.PROBE_TEXT : text.trim();
        if (say.length() > 80) say = say.substring(0, 80);
        int probeMs = maxProbeMs <= 0 ? VoiceProbeSampler.MAX_PROBE_MS : Math.min(5000, maxProbeMs);

        boolean locked = false;
        HandlerThread looperThread = null;
        final TextToSpeech[] holder = new TextToSpeech[1];
        TextToSpeech activeTts = null;
        File wav = null;
        try {
            if (!HOST_LOCK.tryLock(2000L, TimeUnit.MILLISECONDS)) {
                setError(req, "host_busy");
                return null;
            }
            locked = true;
            if (req != REQUEST_SEQ.get()) {
                setError(req, "superseded");
                return null;
            }

            looperThread = new HandlerThread("mt-host-tts-preview");
            looperThread.start();
            Handler looper = new Handler(looperThread.getLooper());
            final CountDownLatch initLatch = new CountDownLatch(1);
            final int[] initStatus = new int[]{TextToSpeech.ERROR};
            final String enginePkg = appCtx.getPackageName();
            looper.post(() -> {
                try {
                    holder[0] = new TextToSpeech(appCtx, status -> {
                        initStatus[0] = status;
                        initLatch.countDown();
                    }, enginePkg);
                } catch (Throwable t) {
                    setError(req, "host_init:" + t.getClass().getSimpleName());
                    initLatch.countDown();
                }
            });
            if (!awaitLatch(initLatch, INIT_TIMEOUT_MS, req)) {
                setError(req, req != REQUEST_SEQ.get() ? "superseded" : "host_init_timeout");
                return null;
            }
            if (req != REQUEST_SEQ.get()) {
                setError(req, "superseded");
                return null;
            }
            TextToSpeech tts = holder[0];
            if (tts == null || initStatus[0] != TextToSpeech.SUCCESS) {
                setError(req, "host_init_failed(" + initStatus[0] + ")");
                return null;
            }
            activeTts = tts;
            sActiveTts = tts;

            Set<Voice> voices = null;
            try { voices = tts.getVoices(); } catch (Throwable ignored) {}
            Voice target = pickTargetVoice(voices, voiceId);
            if (target == null) {
                setError(req, "host_voice_missing");
                return null;
            }
            String hostVoiceName = target.getName();
            if (TextUtils.isEmpty(hostVoiceName)) hostVoiceName = voiceId;
            // 不依赖 setVoice() 的单例状态：宿主顶栏原版试听（B0.Z.b）是把 voiceName/forceUse 放进
            // speak 的 Bundle 里。synthesizeToFile 的 Bundle 会原样送到 TTSService.onSynthesizeText，
            // 宿主据此才会用 getBoolean("forceUse") 强制使用指定 speaker，而不是回落到当前朗读音色。
            try { tts.setVoice(target); } catch (Throwable ignored) {}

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

            wav = new File(appCtx.getCacheDir(), "mt_host_preview_" + System.nanoTime() + ".wav");
            long stamp = System.currentTimeMillis();
            String uttId = "sample#" + stamp;
            PreviewParams pp = buildPreviewParams(hostVoiceName, target.getLocale(), stamp);
            Bundle params = pp.toBundle();
            int synthRes = tts.synthesizeToFile(say, params, wav, uttId);
            if (synthRes != TextToSpeech.SUCCESS) {
                setError(req, "host_synth_reject(" + synthRes + ")");
                return null;
            }
            if (!awaitLatch(synthLatch, SYNTH_TIMEOUT_MS, req)) {
                if (req != REQUEST_SEQ.get()) {
                    setError(req, "superseded");
                    return null;
                }
                try { tts.stop(); } catch (Throwable ignored) {}
                setError(req, "host_synth_timeout");
                return null;
            }
            if (req != REQUEST_SEQ.get()) {
                setError(req, "superseded");
                return null;
            }
            if (synthError[0] != null) {
                setError(req, synthError[0]);
                return null;
            }
            byte[] raw = readAll(wav);
            if (raw == null || raw.length < 44) {
                setError(req, "host_empty(" + (raw == null ? 0 : raw.length) + "B)");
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
                setError(req, "host_bad_audio(" + raw.length + "B)");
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
                setError(req, "host_short:" + pcm.length);
                return null;
            }
            return new VoiceProbeSampler.Sample(pcm, sr);
        } catch (Throwable t) {
            setError(req, "host_ex:" + t.getClass().getSimpleName());
            return null;
        } finally {
            if (sActiveTts == activeTts) sActiveTts = null;
            TextToSpeech tts = holder[0];
            if (tts != null) {
                try { tts.stop(); } catch (Throwable ignored) {}
                try { tts.shutdown(); } catch (Throwable ignored) {}
            }
            if (looperThread != null) {
                try { looperThread.quitSafely(); } catch (Throwable ignored) {}
            }
            if (wav != null) {
                // fix115：无论合成/解析在哪个分支抛异常，临时 WAV 都在 finally 里清掉，避免缓存目录残留。
                try { wav.delete(); } catch (Throwable ignored) {}
            }
            if (locked) HOST_LOCK.unlock();
        }
    }

    private static void setError(long req, String msg) {
        if (req == REQUEST_SEQ.get()) lastError = msg == null ? "" : msg;
    }

    /** 分片等待，既保证总超时，又能让被新试听取代的旧请求在 150ms 内退出释放锁。 */
    private static boolean awaitLatch(CountDownLatch latch, long timeoutMs, long req) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            if (req != REQUEST_SEQ.get()) return false;
            long remain = deadline - System.nanoTime();
            if (remain <= 0) return latch.getCount() == 0;
            long slice = Math.min(remain, TimeUnit.MILLISECONDS.toNanos(150));
            if (latch.await(slice, TimeUnit.NANOSECONDS)) return true;
        }
    }

    /** fix113：完全照抄宿主顶栏原版试听 B0.Z.b 的 Bundle 协议（纯数据部分可单测）。 */
    static final class PreviewParams {
        boolean forceUse = true;
        String voiceName = "";
        String voice = "";
        int rate = 300;
        int pitch = 100;
        float volume = 50.0f;
        String language = "";
        String country = "";
        String utteranceId = "";

        Bundle toBundle() {
            Bundle b = new Bundle();
            b.putBoolean("forceUse", forceUse);
            b.putString("voiceName", voiceName);
            b.putString("voice", voice);
            b.putInt("rate", rate);
            b.putInt("pitch", pitch);
            b.putFloat("volume", volume);
            if (!TextUtils.isEmpty(language)) b.putString("language", language);
            if (!TextUtils.isEmpty(country)) b.putString("country", country);
            b.putString("utteranceId", utteranceId);
            return b;
        }
    }

    static PreviewParams buildPreviewParams(String hostVoiceName, Locale locale, long stamp) {
        PreviewParams p = new PreviewParams();
        p.forceUse = true;
        String vn = hostVoiceName == null ? "" : hostVoiceName;
        // 宿主 TTSService 走 SynthesisRequest.getVoiceName()，不同 Android 版本对键名处理有差异，
        // 两个键都写：voiceName 是宿主原版写法的键，voice 是 Android TTS 的 KEY_PARAM_VOICE_NAME。
        p.voiceName = vn;
        p.voice = vn;
        // 宿主全局默认口径（z6.a）：rate 300 -> 速度 50；pitch 100 -> 音调 1.0；volume 50 -> 音量 1.0。
        // forceUse=true 时宿主会用自己当前 z6.a 值覆盖，这里同时保持旧版宿主可用的正确默认。
        p.rate = 300;
        p.pitch = 100;
        p.volume = 50.0f;
        Locale loc = locale != null ? locale : Locale.SIMPLIFIED_CHINESE;
        p.language = loc.getISO3Language();
        p.country = loc.getISO3Country();
        p.utteranceId = "sample#" + stamp;
        return p;
    }

    static boolean matchesVoiceId(String hostName, String requested) {
        if (TextUtils.isEmpty(hostName) || TextUtils.isEmpty(requested)) return false;
        String h = hostName.trim();
        String r = requested.trim();
        if (h.equals(r)) return true;
        String hTail = afterColonOrSlash(h);
        String rTail = afterColonOrSlash(r);
        if (!hTail.equals(h) && (hTail.equals(r) || hTail.equals(rTail))) return true;
        if (!rTail.equals(r) && (rTail.equals(h) || rTail.equals(hTail))) return true;
        String hs = stripOneIndex(hTail);
        String rs = stripOneIndex(rTail);
        if (hs.equals(rTail) || rs.equals(hTail)) return true;
        // 两个都带 _1/_2 这种池子序号后缀时，只有末尾确实是 1~99 的小序号且主体完全一致才算同一条
        if (!hs.equals(hTail) && !rs.equals(rTail) && hs.equals(rs)) {
            int hi = trailingIndex(hTail);
            int ri = trailingIndex(rTail);
            if (hi >= 0 && ri >= 0 && hi <= 99 && ri <= 99) return true;
        }
        return false;
    }

    private static String afterColonOrSlash(String s) {
        int a = s.lastIndexOf(':');
        int b = s.lastIndexOf('/');
        int i = Math.max(a, b);
        return (i >= 0 && i < s.length() - 1) ? s.substring(i + 1) : s;
    }

    private static String stripOneIndex(String s) {
        int i = s.lastIndexOf('_');
        if (i <= 0 || i == s.length() - 1) return s;
        for (int k = i + 1; k < s.length(); k++) {
            if (!Character.isDigit(s.charAt(k))) return s;
        }
        return s.substring(0, i);
    }

    private static int trailingIndex(String s) {
        int i = s.lastIndexOf('_');
        if (i <= 0 || i == s.length() - 1) return -1;
        try {
            return Integer.parseInt(s.substring(i + 1));
        } catch (Throwable t) {
            return -1;
        }
    }

    static Voice pickTargetVoice(Set<Voice> voices, String voiceId) {
        if (voices == null || TextUtils.isEmpty(voiceId)) return null;
        String raw = voiceId.trim();
        for (Voice v : voices) {
            if (v != null && raw.equals(v.getName())) return v;
        }
        for (Voice v : voices) {
            if (v != null && matchesVoiceId(v.getName(), raw)) return v;
        }
        return null;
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