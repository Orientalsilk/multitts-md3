package org.nobody.multitts.cloud;

import android.content.Context;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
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
 * 支持单音色 (R6/i.g) 与多音色对话分段 (R6/i.b)；
 * 闭源离线 .so 引擎与复杂 <js>/POST 规则自动回退原版路径，保证 100% 兼容。
 */
public final class DirectTtsPipeline {

    public static final String UNHANDLED = "__UNHANDLED__";
    private static final AtomicLong PIPELINE_EPOCH = new AtomicLong(0L);
    private static final Set<CloudAiTtsEngine> ACTIVE_ENGINES = ConcurrentHashMap.newKeySet();
    private static final Set<EdgeFreeTtsClient> ACTIVE_EDGE_CLIENTS = ConcurrentHashMap.newKeySet();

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
        for (EdgeFreeTtsClient ec : ACTIVE_EDGE_CLIENTS) {
            try { ec.cancel(); } catch (Throwable ignored) {}
        }
        ACTIVE_EDGE_CLIENTS.clear();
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

    private static Speaker resolveSpeakerByName(String name) {
        if (TextUtils.isEmpty(name)) return null;
        try {
            Class<?> qb = Class.forName("Q6.b");
            Method m = qb.getMethod("b", String.class);
            Object res = m.invoke(null, name);
            if (res instanceof Speaker) return (Speaker) res;
        } catch (Throwable ignored) {}
        return null;
    }

    private static final class HostParams {
        Context ctx;
        String text = "";
        float speed = 50.0f;
        float pitch = 25.0f;
        int sampleRate = 24000;
        String[] narrators;
        String[] dialogues;
        int k;
        int l;
    }

    private static HostParams readHostParams(Object riObj) {
        try {
            HostParams p = new HostParams();
            Class<?> cls = riObj.getClass();
            Object hVal = cls.getField("h").get(riObj);
            if (hVal instanceof Context) p.ctx = (Context) hVal;
            Object gVal = cls.getField("g").get(riObj);
            if (gVal instanceof String) p.text = (String) gVal;
            p.speed = cls.getField("e").getFloat(riObj);
            p.pitch = cls.getField("d").getFloat(riObj);
            int r = cls.getField("f").getInt(riObj);
            if (r >= 8000 && r <= 96000) p.sampleRate = r;
            Object aVal = cls.getField("a").get(riObj);
            if (aVal instanceof String[]) p.narrators = (String[]) aVal;
            Object bVal = cls.getField("b").get(riObj);
            if (bVal instanceof String[]) p.dialogues = (String[]) bVal;
            p.k = cls.getField("k").getInt(riObj);
            p.l = cls.getField("l").getInt(riObj);
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class SegmentPlan {
        final String text;
        final Speaker speaker;
        final Engine engine;
        SegmentPlan(String text, Speaker speaker, Engine engine) {
            this.text = text;
            this.speaker = speaker;
            this.engine = engine;
        }
    }

    public static String tryHandle(Object riObj, Speaker speaker, final SynthesisCallback callback) {
        if (riObj == null || speaker == null || callback == null) {
            return UNHANDLED;
        }
        Engine engine = resolveEngine(speaker);
        if (!CloudAiTtsEngine.shouldUseCloudEngine(engine) && !EdgeFreeTtsClient.isBuiltInEdgeEngine(engine, speaker)) {
            return UNHANDLED;
        }
        HostParams host = readHostParams(riObj);
        if (host == null) return UNHANDLED;
        DialogueContextTracker.enhanceSegments(host.ctx, segments);

        List<SegmentPlan> single = new ArrayList<>(1);
        single.add(new SegmentPlan(host.text, speaker, engine));
        return executePlans(host, single, callback);
    }

    public static String tryHandleSegments(Object riObj, List<?> segments, final SynthesisCallback callback) {
        if (riObj == null || segments == null || segments.isEmpty() || callback == null) {
            return UNHANDLED;
        }
        HostParams host = readHostParams(riObj);
        if (host == null) return UNHANDLED;

        int curK = host.k;
        int curL = host.l;
        List<SegmentPlan> plans = new ArrayList<>(segments.size());

        try {
            for (Object seg : segments) {
                if (seg == null) return UNHANDLED;
                Class<?> sc = seg.getClass();
                boolean flagA = sc.getField("a").getBoolean(seg);
                boolean flagB = sc.getField("b").getBoolean(seg);
                boolean flagC = sc.getField("c").getBoolean(seg);
                String segText = (String) sc.getField("d").get(seg);
                String explicitSpk = (String) sc.getField("e").get(seg);

                String spkName = null;
                if (!flagC && !TextUtils.isEmpty(explicitSpk)) {
                    spkName = explicitSpk;
                } else if (flagB) {
                    if (!TextUtils.isEmpty(explicitSpk)) {
                        spkName = explicitSpk;
                    } else if (host.narrators != null && host.narrators.length > 0) {
                        if (!flagA && curK >= 0 && curK < host.narrators.length) {
                            spkName = host.narrators[curK];
                        } else {
                            curK = (curK + 1) % host.narrators.length;
                            spkName = host.narrators[curK];
                        }
                    }
                } else if (host.dialogues != null && host.dialogues.length > 0) {
                    if (flagA || curL < 0 || curL >= host.dialogues.length) {
                        curL = (curL + 1) % host.dialogues.length;
                    }
                    spkName = host.dialogues[curL];
                }

                Speaker spk = resolveSpeakerByName(spkName);
                Engine eng = resolveEngine(spk);
                if (!CloudAiTtsEngine.shouldUseCloudEngine(eng) && !EdgeFreeTtsClient.isBuiltInEdgeEngine(eng, spk)) {
                    return UNHANDLED;
                }
                plans.add(new SegmentPlan(segText != null ? segText : "", spk, eng));
            }
            Class<?> riCls = riObj.getClass();
            riCls.getField("k").setInt(riObj, curK);
            riCls.getField("l").setInt(riObj, curL);
        } catch (Throwable t) {
            return UNHANDLED;
        }

        return executePlans(host, plans, callback);
    }

    private static String executePlans(HostParams host, List<SegmentPlan> plans, final SynthesisCallback callback) {
        final long myEpoch = PIPELINE_EPOCH.get();
        final int targetRate = host.sampleRate;
        final AtomicBoolean started = new AtomicBoolean(false);
        final AtomicBoolean errored = new AtomicBoolean(false);
        final AtomicBoolean clientStopped = new AtomicBoolean(false);
        final AtomicReference<String> errorMsg = new AtomicReference<>(null);
        final int total = plans.size();

        for (int idx = 0; idx < total; idx++) {
            if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                break;
            }
            final boolean isLast = (idx == total - 1);
            final SegmentPlan plan = plans.get(idx);
            final boolean useEdgeV2 = !CloudAiTtsEngine.shouldUseCloudEngine(plan.engine)
                    && EdgeFreeTtsClient.isBuiltInEdgeEngine(plan.engine, plan.speaker);
            final CloudAiTtsEngine ttsEngine = useEdgeV2 ? null : new CloudAiTtsEngine(host.ctx, plan.engine, plan.speaker);
            final EdgeFreeTtsClient edgeClient = useEdgeV2 ? new EdgeFreeTtsClient() : null;
            if (ttsEngine != null) ACTIVE_ENGINES.add(ttsEngine);
            if (edgeClient != null) ACTIVE_EDGE_CLIENTS.add(edgeClient);
            try {
                if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    break;
                }
                CloudAiTtsEngine.DirectSink sink = new CloudAiTtsEngine.DirectSink() {
                    @Override
                    public int getTargetSampleRate(int detectedRate) {
                        return targetRate;
                    }

                    @Override
                    public void onStart(int sampleRate) {
                        if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) return;
                        if (started.compareAndSet(false, true)) {
                            int ret = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                            if (ret != TextToSpeech.SUCCESS) {
                                clientStopped.set(true);
                                if (ttsEngine != null) ttsEngine.cancel(); if (edgeClient != null) edgeClient.cancel();
                            }
                        }
                    }

                    @Override
                    public void onPcmAvailable(byte[] pcm, int offset, int length) {
                        if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) return;
                        if (!started.get()) {
                            onStart(targetRate);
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
                                if (ttsEngine != null) ttsEngine.cancel(); if (edgeClient != null) edgeClient.cancel();
                                break;
                            }
                            pos += n;
                        }
                    }

                    @Override
                    public void onDone() {
                        if (!isLast) return;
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
                };
                if (edgeClient != null) {
                    edgeClient.synthesizeToSink(host.ctx, plan.speaker, host.speed, host.pitch, plan.text, sink);
                } else {
                    ttsEngine.synthesizeToSink(host.speed, host.pitch, plan.text, sink);
                }
            } finally {
                if (ttsEngine != null) ACTIVE_ENGINES.remove(ttsEngine);
                if (edgeClient != null) ACTIVE_EDGE_CLIENTS.remove(edgeClient);
            }
        }

        if (errored.get()) {
            return errorMsg.get() != null ? errorMsg.get() : "Cloud TTS Error";
        }
        return null;
    }
}
