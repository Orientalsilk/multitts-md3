package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.TextToSpeech;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.nobody.multitts.cloud.core.DialogueTurnPolicy;

/** perf177：高频路径优化（看门狗不再逐块重建、EQ 换采样率重算、正则预编译、缓存键复用摘要）回归。 */
public class PerformanceHotPathFix177Test {

    private static SynthesisCallback newDelegate() {
        return (SynthesisCallback) java.lang.reflect.Proxy.newProxyInstance(
                SynthesisCallback.class.getClassLoader(),
                new Class<?>[] { SynthesisCallback.class },
                (proxy, method, args) -> {
                    if (method.getReturnType() == int.class) return TextToSpeech.SUCCESS;
                    if (method.getReturnType() == boolean.class) return false;
                    return null;
                });
    }

    private static AudioPostProcessCallback newCallback() throws Exception {
        Constructor<AudioPostProcessCallback> ctor = AudioPostProcessCallback.class.getDeclaredConstructor(
                android.content.Context.class,
                android.speech.tts.SynthesisRequest.class,
                SynthesisCallback.class);
        ctor.setAccessible(true);
        return ctor.newInstance(null, null, newDelegate());
    }

    @Test
    public void audioChunksKeepSingleIdleWatchdogFutureInsteadOfReschedulingPerChunk() throws Exception {
        AudioPostProcessCallback cb = newCallback();
        assertEquals(TextToSpeech.SUCCESS, cb.start(24000, AudioFormat.ENCODING_PCM_16BIT, 1));

        Field futureField = AudioPostProcessCallback.class.getDeclaredField("idleWatchdogFuture");
        futureField.setAccessible(true);
        Object first = futureField.get(cb);
        assertNotNull("start 应只挂一个空闲看门狗任务", first);

        byte[] pcm = new byte[256];
        for (int i = 0; i < 8; i++) {
            assertEquals(TextToSpeech.SUCCESS, cb.audioAvailable(pcm, 0, pcm.length));
            assertSame("每个 PCM 块只能刷新时间戳，不能重建看门狗任务", first, futureField.get(cb));
        }

        cb.done();
        assertTrue("done 后看门狗任务必须被取消",
                ((ScheduledFuture<?>) first).isCancelled());
    }

    @Test
    public void eqCoefficientsAreRecomputedWhenSampleRateChanges() throws Exception {
        AudioPostProcessCallback cb = newCallback();
        Method initEq = AudioPostProcessCallback.class.getDeclaredMethod("initEqCoeffs", int.class);
        initEq.setAccessible(true);
        Field prB0 = AudioPostProcessCallback.class.getDeclaredField("prB0");
        prB0.setAccessible(true);

        initEq.invoke(cb, 16000);
        float at16k = prB0.getFloat(cb);
        initEq.invoke(cb, 48000);
        float at48k = prB0.getFloat(cb);
        assertNotEquals("采样率变化后 EQ 系数必须重算", at16k, at48k, 1e-7f);

        // 显式 start 也应使用新采样率重新计算，而不是沿用第一次的系数。
        cb.start(48000, AudioFormat.ENCODING_PCM_16BIT, 1);
        assertEquals(at48k, prB0.getFloat(cb), 1e-7f);
        cb.done();
    }

    @Test
    public void pcmCacheKeyIsStableAcrossThreadsReusingDigest() throws Exception {
        final String expected = CloudPcmCache.buildKey("spk_hash", 1.25f, 0.9f, 24000,
                "calm", "instr", "跨线程缓存键稳定性");
        assertNotNull(expected);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit((Callable<Boolean>) () -> {
                    for (int i = 0; i < 200; i++) {
                        String key = CloudPcmCache.buildKey("spk_hash", 1.25f, 0.9f, 24000,
                                "calm", "instr", "跨线程缓存键稳定性");
                        if (!expected.equals(key)) return false;
                    }
                    return true;
                }));
            }
            for (Future<Boolean> f : futures) {
                assertTrue("线程私有 MessageDigest 复用后结果必须一致", f.get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void precompiledHotPathRegexesPreserveBehavior() {
        assertEquals("李德奖", DialogueContextTracker.stripBookPrefix("《初唐大地主》+李德奖"));
        assertEquals("你是谁", DialogueContextTracker.stripQuotesAndWhitespace(" “你 是 谁” "));
        assertEquals(SlidingWindowSpeakerCache.paragraphHash("第一句 测试"),
                SlidingWindowSpeakerCache.paragraphHash("第一句测试"));
        assertEquals("female", BackgroundRoleAnalyzer.inferVoiceGender("晓晓", "女声", 0));
        assertEquals("male", BackgroundRoleAnalyzer.inferVoiceGender("云希", "男声", 0));
        assertEquals("child", BackgroundRoleAnalyzer.inferRoleAgeFromContext(null, "小娃娃"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("太好啦！", "真好呀！"));
        assertTrue(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("这高度真吓人！", "比山还高得多！"));
    }
}
