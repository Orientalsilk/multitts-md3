package org.nobody.multitts.cloud;

import android.content.Context;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

/**
 * 直通合成管线：对于云端 AI、OpenAI 兼容及普通 HTTP 引擎，
 * 绕过原版宿主 R6/p 状态机与 c2/a 反射，直接向 Android SynthesisCallback 输出 PCM。
 * 老闭源离线 .so 引擎与复杂 <js>/POST 规则仍自动回退原版路径，保证 100% 兼容。
 */
public final class DirectTtsPipeline {

    public static final String UNHANDLED = "__UNHANDLED__";
    private static final AtomicLong PIPELINE_EPOCH = new AtomicLong(0L);
    private static final Set<CloudAiTtsEngine> ACTIVE_ENGINES = ConcurrentHashMap.newKeySet();

    private DirectTtsPipeline() {
    }

    public static void cancelAll() {
        PIPELINE_EPOCH.incrementAndGet();
        for (CloudAiTtsEngine eng : ACTIVE_ENGINES) {
            try {
                eng.cancel();
            } catch (Throwable ignored) {}
        }
        ACTIVE_ENGINES.clear();
    }

    private static Engine resolveEngine(Speaker speaker) {
        if (speaker == null || TextUtils.isEmpty(speaker.group)) return null;
        try {
            Class<?> kd = Class.forName("K6.d");
            Method m = kd.getMethod("e", String.class);
            Object res = m.invoke(null, speaker.group);
            if (res instanceof Engine) return (Engine) res;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 供 R6/i.g() 调用的直通分流入口：
     * - 返回 UNHANDLED：交还原版 R6/p 处理（闭源离线 .so / <js> / POST 规则）
     * - 返回 null：直通合成成功（start/audioAvailable/done 已完整回调）
     * - 返回非空错误文本：直通合成失败（callback.error 已正确触发）
     */
    public static String tryHandle(Object riObj, Speaker speaker, final SynthesisCallback callback) {
        if (riObj == null || speaker == null || callback == null) {
            return UNHANDLED;
        }
        Engine engine = resolveEngine(speaker);
        if (!CloudAiTtsEngine.shouldUseCloudEngine(engine)) {
            return UNHANDLED;
        }

        Context ctx = null;
        String text = "";
        float speed = 50.0f;
        float pitch = 25.0f;
        int hostSampleRate = 24000;
        try {
            Class<?> cls = riObj.getClass();
            Field fh = cls.getField("h");
            Object hVal = fh.get(riObj);
            if (hVal instanceof Context) ctx = (Context) hVal;
            Field fg = cls.getField("g");
            Object gVal = fg.get(riObj);
            if (gVal instanceof String) text = (String) gVal;
            Field fd = cls.getField("d");
            speed = fd.getFloat(riObj);
            Field fe = cls.getField("e");
            pitch = fe.getFloat(riObj);
            Field ff = cls.getField("f");
            int r = ff.getInt(riObj);
            if (r >= 8000 && r <= 96000) hostSampleRate = r;
        } catch (Throwable t) {
            return UNHANDLED;
        }

        final long myEpoch = PIPELINE_EPOCH.get();
        final int fallbackRate = hostSampleRate;
        final AtomicBoolean started = new AtomicBoolean(false);
        final AtomicBoolean errored = new AtomicBoolean(false);
        final AtomicBoolean clientStopped = new AtomicBoolean(false);
        final AtomicReference<String> errorMsg = new AtomicReference<>(null);
        final CloudAiTtsEngine ttsEngine = new CloudAiTtsEngine(ctx, engine, speaker);
        ACTIVE_ENGINES.add(ttsEngine);

        try {
            ttsEngine.synthesizeToSink(speed, pitch, text, new CloudAiTtsEngine.DirectSink() {
                @Override
                public int getTargetSampleRate(int detectedRate) {
                    if (detectedRate >= 8000 && detectedRate <= 96000) return detectedRate;
                    return fallbackRate;
                }

                @Override
                public void onStart(int sampleRate) {
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) return;
                    if (started.compareAndSet(false, true)) {
                        int ret = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                        if (ret != TextToSpeech.SUCCESS) {
                            clientStopped.set(true);
                            ttsEngine.cancel();
                        }
                    }
                }

                @Override
                public void onPcmAvailable(byte[] pcm, int offset, int length) {
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) return;
                    if (!started.get()) {
                        onStart(fallbackRate);
                        if (clientStopped.get()) return;
                    }
                    int maxBuf = Math.max(2048, Math.min(8192, callback.getMaxBufferSize()));
                    int pos = offset;
                    int end = offset + length;
                    while (pos < end && PIPELINE_EPOCH.get() == myEpoch && !errored.get() && !clientStopped.get()) {
                        int n = Math.min(maxBuf, end - pos);
                        int ret = callback.audioAvailable(pcm, pos, n);
                        if (ret != TextToSpeech.SUCCESS) {
                            clientStopped.set(true);
                            ttsEngine.cancel();
                            break;
                        }
                        pos += n;
                    }
                }

                @Override
                public void onDone() {
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) return;
                    if (started.get()) {
                        callback.done();
                    } else {
                        errored.set(true);
                        errorMsg.compareAndSet(null, "Cloud TTS returned empty audio");
                        callback.error(TextToSpeech.ERROR_OUTPUT);
                    }
                }

                @Override
                public void onError(String message) {
                    if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) return;
                    if (errored.compareAndSet(false, true)) {
                        errorMsg.set(message != null ? message : "Cloud TTS Error");
                        callback.error(TextToSpeech.ERROR_NETWORK);
                    }
                }
            });
        } finally {
            ACTIVE_ENGINES.remove(ttsEngine);
        }

        if (errored.get()) {
            return errorMsg.get() != null ? errorMsg.get() : "Cloud TTS Error";
        }
        return null;
    }
}
