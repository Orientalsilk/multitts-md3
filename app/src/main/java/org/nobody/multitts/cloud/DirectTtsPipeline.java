package org.nobody.multitts.cloud;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.TextToSpeech;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

/**
 * 直通合成管线（v69 增强版）：
 * 1. 对云端 AI、OpenAI 兼容、普通 HTTP 及内置 EdgeV2 引擎直通输出 PCM。
 * 2. 支持分角色语速/音调/句尾停顿独立微调（RoleProsodyManager）。
 * 3. 支持弱网/限流/熔断自动无缝降级至本地离线 .so 兜底音色，保证听书不断流。
 * 4. 全量记录实时诊断信息（TtsDiagnostics），方便排查角色与引擎耗时问题。
 */
public final class DirectTtsPipeline {

    private static boolean isEmptyStr(String s) { return s == null || s.isEmpty(); }

    public static final String UNHANDLED = "__UNHANDLED__";
    private static final AtomicLong PIPELINE_EPOCH = new AtomicLong(0L);
    private static final Set<CloudAiTtsEngine> ACTIVE_ENGINES = ConcurrentHashMap.newKeySet();
    private static final Set<DirectBuiltInTtsClient> ACTIVE_DIRECT_CLIENTS = ConcurrentHashMap.newKeySet();
    private static final Set<Object> ACTIVE_HOST_RPS = ConcurrentHashMap.newKeySet();
    private static final Map<Object, ReentrantLock> HOST_RUNTIME_LOCKS = Collections.synchronizedMap(new WeakHashMap<Object, ReentrantLock>());
    private static final int MAX_ORPHAN_CLEANUP_KEYS = 256;
    private static final Map<String, Boolean> CLEANED_ORPHANS = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_ORPHAN_CLEANUP_KEYS;
                }
            });
    private static final int PREFETCH_AHEAD = 2;
    private static final int MAX_CACHEABLE_PCM_BYTES = 8 * 1024 * 1024;
    private static final long FIRST_PCM_FALLBACK_TIMEOUT_MS = 45_000L;
    private static final java.util.concurrent.ScheduledExecutorService FIRST_PCM_WATCHDOG =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "multitts-first-pcm-wd");
                t.setDaemon(true);
                return t;
            });
    private static final java.util.regex.Pattern NON_SPEAKABLE_CHARS = java.util.regex.Pattern.compile("[\\s\\p{P}\\p{S}]");
    private static final long HOST_JS_FIRST_AUDIO_TIMEOUT_MS = 10_000L;
    private static final long CUSTOM_REMOTE_JS_FIRST_AUDIO_TIMEOUT_MS = 20_000L;
    private static final long OFFLINE_HOST_FIRST_AUDIO_TIMEOUT_MS = 15_000L;
    private static final long OFFLINE_HOST_STALL_TIMEOUT_MS = 10_000L;
    private static final long OFFLINE_HOST_TOTAL_TIMEOUT_MS = 45_000L;
    private static final int PREFETCH_QUEUE_CAPACITY = 8;
    // fix106：在线 JS 最多 4 路并发预取 + 主段 1 + 离线直通段 1，留到 6 个线程，
    // SynchronousQueue 不排队，避免满载时 AbortPolicy 直接拒单把段落打进失败回退。
    private static final int HOST_JS_MAX_THREADS = 6;
    private static final ThreadPoolExecutor HOST_JS_EXEC = createHostJsExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "CloudMD3-HostJs");
            t.setDaemon(true);
            return t;
        }
    });
    private static final ThreadPoolExecutor PREFETCH_POOL = createPrefetchExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "multitts-prefetch");
            t.setDaemon(true);
            return t;
        }
    });
    // fix174：离线宿主对象本身必须串行，单独一条预取线程/短队列，避免在线 JS/云端预取占满
    // 4 条 PREFETCH_POOL 线程或长超时任务排队时，下一句离线提前合成被拖到当前句播完才开始。
    private static final ThreadPoolExecutor OFFLINE_PREFETCH_POOL =
            createOfflinePrefetchExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "multitts-offline-prefetch");
                    t.setDaemon(true);
                    return t;
                }
            });

    static ThreadPoolExecutor createHostJsExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(0, HOST_JS_MAX_THREADS, 30L, TimeUnit.SECONDS,
                new SynchronousQueue<Runnable>(), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    static ThreadPoolExecutor createPrefetchExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(PREFETCH_QUEUE_CAPACITY), factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    static ThreadPoolExecutor createOfflinePrefetchExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(4), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    static ThreadPoolExecutor getOfflinePrefetchPoolForTest() {
        return OFFLINE_PREFETCH_POOL;
    }

    static void cancelPrefetchFuture(ThreadPoolExecutor executor, Future<?> task) {
        if (task == null) return;
        try { task.cancel(true); } catch (Throwable ignored) {}
        if (executor != null && task instanceof Runnable) {
            try { executor.remove((Runnable) task); } catch (Throwable ignored) {}
        }
    }

    private static Future<PrefetchResult> submitPrefetchTask(Callable<PrefetchResult> task) {
        return submitPrefetchTask(PREFETCH_POOL, task);
    }

    private static Future<PrefetchResult> submitPrefetchTask(ThreadPoolExecutor pool, Callable<PrefetchResult> task) {
        final ThreadPoolExecutor target = pool != null ? pool : PREFETCH_POOL;
        try {
            return target.submit(task);
        } catch (RejectedExecutionException rejected) {
            FutureTask<PrefetchResult> failed = new FutureTask<>(new Callable<PrefetchResult>() {
                @Override public PrefetchResult call() {
                    PrefetchResult result = new PrefetchResult();
                    result.error = "prefetch capacity reached";
                    return result;
                }
            });
            failed.run();
            return failed;
        }
    }

    private DirectTtsPipeline() {
    }

    public static void cancelAll() {
        PIPELINE_EPOCH.incrementAndGet();
        for (CloudAiTtsEngine eng : ACTIVE_ENGINES) {
            try {
                eng.cancelWithoutReset();
            } catch (Throwable ignored) {}
        }
        ACTIVE_ENGINES.clear();
        for (DirectBuiltInTtsClient dc : ACTIVE_DIRECT_CLIENTS) {
            try { dc.cancel(); } catch (Throwable ignored) {}
        }
        ACTIVE_DIRECT_CLIENTS.clear();
        for (Object rp : ACTIVE_HOST_RPS) {
            abortHostRp(rp);
        }
        // Do not clear this set here: cancelled host calls may ignore interruption.
        // Their worker removes the entry only after the invocation really exits.
        // 翻页/打断停播不清空对话上下文（否则未闭合引号的跨页对话会换音色）；仅标记停播时间用于短 TTL 保护。
        DialogueContextTracker.onPlaybackStopped();
    }

    private static boolean isOfflineBuiltInEngine(Engine engine, Speaker speaker) {
        String code = (engine != null && engine.code != null) ? engine.code.toLowerCase(java.util.Locale.US) : "";
        String name = (engine != null && engine.name != null) ? engine.name.toLowerCase(java.util.Locale.US) : "";
        String grp = (speaker != null && speaker.group != null) ? speaker.group.toLowerCase(java.util.Locale.US) : "";
        String id = (speaker != null && speaker.id != null) ? speaker.id.toLowerCase(java.util.Locale.US) : "";
        String url = (engine != null && engine.url != null) ? engine.url.toLowerCase(java.util.Locale.US) : "";
        if (code.contains("bdetts") || name.contains("bdetts") || grp.contains("bdetts") || id.startsWith("bdetts_")) {
            return true;
        }
        if ((speaker != null && speaker.type == 0) && (code.contains("bytedance") || grp.contains("bytedance") || id.startsWith("bytedance_"))) {
            return true;
        }
        if (code.contains("xiaomi") || code.contains("xinghe")
                || name.contains("小米") || name.contains("星河")
                || grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                || id.startsWith("xiaomi_") || id.startsWith("xinghe_")) {
            return true;
        }
        if ((code.equals("ms") || code.contains("microsoft")
                || name.equals("ms") || name.contains("微软")
                || grp.equals("ms") || grp.contains("微软")
                || id.startsWith("microsoft_"))
                && !url.contains("http://") && !url.contains("https://")) {
            return true;
        }
        if (code.contains("local") || code.contains("sherpa") || code.contains("vits") || code.contains("espeak") || code.contains("ekho")) {
            return true;
        }
        return false;
    }

    /**
     * fix105：四家「宿主内置离线引擎」——微软离线嵌入式（microsoft/ms）、字节跳动（bytedance）、
     * 小米语音（xiaomi）、百度离线（bdetts）——不再整段交还宿主原生管线，而是由本管线接管：
     * 段落走宿主引擎桥（riObj.c + 自定义 SynthesisCallback，即同一套宿主 SDK 实现）直接收 PCM，
     * 从而吃上标点韵律、角色语速/音调、分句停顿、原生 PCM 缓存、响度后处理与诊断。
     * 只认这四家；local/sherpa/vits/espeak/ekho 等其它本地引擎与 weread 仍走原路，避免扩大改动面。
     * 宿主对应实现（已核对 smali）：
     *  - 微软离线：r4/b（EmbeddedSpeechConfig.fromPath + setSpeechSynthesisVoice(name, license)，Raw24Khz16BitMonoPcm）
     *  - 字节跳动：n4/a（com.bytedance.speech.speechengine.SpeechEngine，model=voice/bytedance/<voice>_streaming 或 midu/）
     *  - 小米语音：com.xiaomi.ai.local.a（JniTts.init/createEngine/synthesis，16k）
     *  - 百度离线：Z1/a（com.baidu.tts.jni.EmbeddedSynthesizerEngine，voice/bdetts/<id> 模型文件）
     */
    static boolean isHostBridgeOfflineEngine(Engine engine, Speaker speaker) {
        try {
            if (engine == null && speaker == null) return false;
            if (CloudAiTtsEngine.shouldUseCloudEngine(engine)) return false;
            if (isDirectBuiltInEngine(engine, speaker)) return false;
            String code = (engine != null && engine.code != null) ? engine.code.trim().toLowerCase(java.util.Locale.US) : "";
            String name = (engine != null && engine.name != null) ? engine.name.trim().toLowerCase(java.util.Locale.US) : "";
            String grp = (speaker != null && speaker.group != null) ? speaker.group.trim().toLowerCase(java.util.Locale.US) : "";
            String id = (speaker != null && speaker.id != null) ? speaker.id.trim().toLowerCase(java.util.Locale.US) : "";
            String url = (engine != null && engine.url != null) ? engine.url.toLowerCase(java.util.Locale.US) : "";
            // 带 HTTP/WS URL 的是在线 JS 引擎，不属于离线直通
            if (url.contains("http://") || url.contains("https://") || url.contains("ws://") || url.contains("wss://")) return false;
            // 百度离线
            if (code.contains("bdetts") || name.contains("bdetts") || grp.contains("bdetts") || id.startsWith("bdetts_")) {
                return true;
            }
            // 字节跳动（宿主 type==0 的内置离线音色）
            if ((speaker != null && speaker.type == 0)
                    && (code.contains("bytedance") || grp.contains("bytedance") || id.startsWith("bytedance_"))) {
                return true;
            }
            // 小米语音
            if (code.contains("xiaomi") || code.contains("xinghe")
                    || name.contains("小米") || name.contains("星河")
                    || grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                    || id.startsWith("xiaomi_") || id.startsWith("xinghe_")) {
                return true;
            }
            // 微软离线（MS）
            if (code.equals("ms") || code.contains("microsoft")
                    || name.equals("ms") || name.contains("微软")
                    || grp.equals("ms") || grp.contains("微软")
                    || id.startsWith("microsoft_")) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * fix155：恢复宿主 R6/p 的通用对话发音人轮换语义。
     * flagA=false 且游标有效时沿用当前槽位（同一段续句不换声）；flagA=true 或游标失效时前进一格取模。
     */
    static int resolveGenericDialoguePoolIndex(int curK, boolean advance, int poolLen) {
        if (poolLen <= 0) return -1;
        if (!advance && curK >= 0 && curK < poolLen) return curK;
        return (curK < 0 ? 0 : (curK + 1) % poolLen);
    }

    /** fix155：通用对话兜底诊断标签，避免把通用音色反查成角色名。 */
    static String genericDialogueDiagLabel(int poolLen) {
        return poolLen > 1 ? "通用对话轮换" : "通用对话";
    }

    /** fix107：小米语音（星河）离线直通音色的起播防咔哒判定（只对这家做首段淡入，其他引擎不动）。 */
    static boolean isXiaomiVoiceSpeaker(Speaker speaker) {
        if (speaker == null) return false;
        String grp = speaker.group != null ? speaker.group.trim().toLowerCase(java.util.Locale.US) : "";
        String id = speaker.id != null ? speaker.id.trim().toLowerCase(java.util.Locale.US) : "";
        String name = speaker.name != null ? speaker.name.trim().toLowerCase(java.util.Locale.US) : "";
        return grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                || id.startsWith("xiaomi_") || id.startsWith("xinghe_")
                || name.contains("小米") || name.contains("星河");
    }

    /**
     * fix43：把"内置直连引擎"的能力开放给试听采样。
     * 自动打标原来只敢采云端引擎（CloudAiTtsEngine），于是讯飞配音/火山翻译/Edge/MS/小米/字节/BD 这些
     * 宿主原生音色永远采不到样、永远打不上标签 —— 这就是"271 条待确认、打标一直无效"的结构原因。
     * 这些引擎我们本来就有 Java 直连客户端（直接吐 PCM16），完全可以本地出声做声学分析。
     */
    public static boolean canProbeDirect(Engine engine, Speaker speaker) {
        try {
            return isDirectBuiltInEngine(engine, speaker);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 试听采样专用：同步合成一小段 PCM16（阻塞，带超时），失败返回 null。 */
    public static byte[] probePcmBlocking(Context ctx, Engine engine, Speaker speaker,
                                          String text, int timeoutMs) {
        probeError = "";
        DirectBuiltInTtsClient client;
        try {
            client = createDirectBuiltInClient(engine, speaker);
        } catch (Throwable t) {
            probeError = "client:" + t.getClass().getSimpleName();
            return null;
        }
        if (client == null) {
            probeError = "no_client";
            return null;
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        lastProbeSampleRate = PROBE_SAMPLE_RATE;
        CloudAiTtsEngine.DirectSink sink = new CloudAiTtsEngine.DirectSink() {
            @Override
            public void onStart(int sampleRate) {
                if (sampleRate >= 8000 && sampleRate <= 96000) lastProbeSampleRate = sampleRate;
            }

            @Override
            public void onPcmAvailable(byte[] pcm, int offset, int length) {
                if (pcm == null || length <= 0) return;
                synchronized (out) {
                    out.write(pcm, offset, length);
                }
            }

            @Override
            public void onDone() {
                done.countDown();
            }

            @Override
            public void onError(String message) {
                probeError = message == null ? "sink_error" : message;
                done.countDown();
            }

            @Override
            public int getTargetSampleRate(int fallbackRate) {
                // fix113：试听 PCM 统一按 24k 输出。BDoTTS 等引擎解码可能是 16k，
                // 以前这里跟随 fallbackRate，而 VoiceProbeSampler 又硬写 24000，
                // 导致 16k 素材按 24k 播放——语速加快 1.5 倍、音调整体升调。
                return PROBE_SAMPLE_RATE;
            }
        };
        // fix111：直连客户端（讯飞/火山/Edge/BDo）的 speed/pitch/volume 都是宿主 0~100 口径（50=正常），
        // 不是 0.5~2 的倍数；以前这里误传 1.0f 会把语速/音调压到最低、音量几乎静音。
        // 试听按正常值 50 合成，再叠音色自带倍率与引擎响度归一，和正式朗读口径一致。
        float[] prosody = probeProsodyFor(ctx, engine, speaker);
        try {
            client.synthesizeToSink(ctx, speaker, prosody[0], prosody[1], prosody[2], text, sink);
            if (!done.await(Math.max(1500, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                probeError = "timeout";
                try { client.cancel(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            probeError = "ex:" + t.getClass().getSimpleName();
            try { client.cancel(); } catch (Throwable ignored) {}
        }
        byte[] pcm;
        synchronized (out) {
            pcm = out.toByteArray();
        }
        if (pcm.length == 0) {
            if (probeError.isEmpty()) probeError = "empty";
            return null;
        }
        return pcm;
    }

    /** fix111：直连试听的 speed/pitch/volume（0~100 口径，50=正常），叠音色倍率与引擎响度归一。 */
    static float[] probeProsodyFor(Context ctx, Engine engine, Speaker speaker) {
        float spkSpeedMul = (speaker != null && speaker.speed > 0.0f) ? speaker.speed : 1.0f;
        float spkPitchMul = (speaker != null && speaker.pitch > 0.0f) ? speaker.pitch : 1.0f;
        float spkVolMul = (speaker != null && speaker.volume > 0.0f) ? speaker.volume : 1.0f;
        String engCode = (engine != null && engine.code != null) ? engine.code : "";
        if (engCode.isEmpty() && speaker != null) {
            String sid = speaker.id != null ? speaker.id.toLowerCase(java.util.Locale.US) : "";
            if (sid.startsWith("xfpeiyin")) engCode = "xfpeiyin";
            else if (sid.startsWith("huoshan")) engCode = "huoshan";
            else if (sid.startsWith("edgetts")) engCode = "edgetts";
            else if (sid.startsWith("bdotts")) engCode = "bdotts";
        }
        float gain = AudioGainProfile.gainFor(ctx, engCode);
        float probeSpeed = Math.max(5.0f, Math.min(100.0f, 50.0f * spkSpeedMul));
        float probePitch = Math.max(0.0f, Math.min(100.0f, 50.0f * spkPitchMul));
        float probeVolume = Math.max(1.0f, Math.min(100.0f, 50.0f * spkVolMul * gain));
        return new float[]{probeSpeed, probePitch, probeVolume};
    }

    /** fix43：最近一次直连采样失败原因（供打标汇总显示）。 */
    public static volatile String probeError = "";
    /** fix113：试听直连固定输出采样率与最近一次实际采样率。 */
    static final int PROBE_SAMPLE_RATE = 24000;
    public static volatile int lastProbeSampleRate = PROBE_SAMPLE_RATE;

    private static boolean isDirectBuiltInEngine(Engine engine, Speaker speaker) {
        return EdgeFreeTtsClient.isBuiltInEdgeEngine(engine, speaker)
                || XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(engine, speaker)
                || VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(engine, speaker)
                || BdoTtsClient.isBuiltInBdoTtsEngine(engine, speaker);
    }

    private static DirectBuiltInTtsClient createDirectBuiltInClient(Engine engine, Speaker speaker) {
        if (EdgeFreeTtsClient.isBuiltInEdgeEngine(engine, speaker)) return new EdgeFreeTtsClient();
        if (XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(engine, speaker)) return new XfPeiyinTtsClient();
        if (VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(engine, speaker)) return new VolcTranslateTtsClient();
        if (BdoTtsClient.isBuiltInBdoTtsEngine(engine, speaker)) return new BdoTtsClient();
        return null;
    }

    private static String directBuiltInLabel(Engine engine, Speaker speaker) {
        if (EdgeFreeTtsClient.isBuiltInEdgeEngine(engine, speaker)) return "EdgeV2";
        if (XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(engine, speaker)) return "讯飞配音";
        if (VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(engine, speaker)) return "火山翻译";
        if (BdoTtsClient.isBuiltInBdoTtsEngine(engine, speaker)) return "BDoTTS";
        return engine != null ? engine.name : "BuiltInDirect";
    }

    private static String builtInHealthKey(Engine engine, Speaker speaker) {
        if (EdgeFreeTtsClient.isBuiltInEdgeEngine(engine, speaker)) return "EdgeTTS";
        if (XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(engine, speaker)) return XfPeiyinTtsClient.HEALTH_KEY;
        if (VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(engine, speaker)) return VolcTranslateTtsClient.HEALTH_KEY;
        if (BdoTtsClient.isBuiltInBdoTtsEngine(engine, speaker)) return BdoTtsClient.HEALTH_KEY;
        return engine != null ? engine.name : "";
    }

    /** fix116：离线兜底不能再选刚失败的同一引擎（如云希 MS 失败后降级到云逸 MS，再空音频一次）。 */
    static boolean sameEngineFamily(Engine a, Engine b) {
        if (a == null || b == null) return false;
        String ac = a.code != null ? a.code.trim().toLowerCase(java.util.Locale.US) : "";
        String bc = b.code != null ? b.code.trim().toLowerCase(java.util.Locale.US) : "";
        if (!ac.isEmpty() && ac.equals(bc)) return true;
        String an = a.name != null ? a.name.trim().toLowerCase(java.util.Locale.US) : "";
        String bn = b.name != null ? b.name.trim().toLowerCase(java.util.Locale.US) : "";
        return !an.isEmpty() && an.equals(bn);
    }

    static boolean isOnlineJsEngineForTest(Engine engine, Speaker speaker) {
        return isOnlineJsEngine(engine, speaker);
    }

    private static boolean isOnlineJsEngine(Engine engine, Speaker speaker) {
        if (engine == null && speaker == null) return false;
        if (CloudAiTtsEngine.shouldUseCloudEngine(engine)) return false;
        if (isDirectBuiltInEngine(engine, speaker)) return false;
        if (isOfflineBuiltInEngine(engine, speaker)) return false;
        String code = (engine != null && engine.code != null) ? engine.code.toLowerCase(java.util.Locale.US) : "";
        String name = (engine != null && engine.name != null) ? engine.name.toLowerCase(java.util.Locale.US) : "";
        String grp = (speaker != null && speaker.group != null) ? speaker.group.toLowerCase(java.util.Locale.US) : "";
        String id = (speaker != null && speaker.id != null) ? speaker.id.toLowerCase(java.util.Locale.US) : "";
        if (code.contains("bdotts") || name.contains("bdotts") || grp.contains("bdotts") || id.startsWith("bdotts_")) {
            return true;
        }
        if (engine != null && !isEmptyStr(engine.url)) {
            String low = engine.url.toLowerCase(java.util.Locale.US);
            return low.contains("http://") || low.contains("https://");
        }
        return false;
    }

    private static long resolveHostJsTimeoutMs(Engine engine, Speaker speaker) {
        String url = (engine != null && engine.url != null) ? engine.url.toLowerCase(java.util.Locale.US) : "";
        if (url.contains("127.0.0.1") || url.contains("localhost") || url.contains("[::1]")) {
            return 0L;
        }
        String code = (engine != null && engine.code != null) ? engine.code.toLowerCase(java.util.Locale.US) : "";
        String name = (engine != null && engine.name != null) ? engine.name.toLowerCase(java.util.Locale.US) : "";
        String grp = (speaker != null && speaker.group != null) ? speaker.group.toLowerCase(java.util.Locale.US) : "";
        String id = (speaker != null && speaker.id != null) ? speaker.id.toLowerCase(java.util.Locale.US) : "";
        if (code.contains("xfpeiyin") || name.contains("讯飞") || grp.contains("xfpeiyin") || id.startsWith("xfpeiyin_")
                || code.contains("bdotts") || name.contains("bdotts") || grp.contains("bdotts") || id.startsWith("bdotts_")) {
            return HOST_JS_FIRST_AUDIO_TIMEOUT_MS;
        }
        return CUSTOM_REMOTE_JS_FIRST_AUDIO_TIMEOUT_MS;
    }

    private static void ensureHostRoleListNonNull() {
        HostBridge.ensureHostRoleListNonNull();
    }

    private static String jsHealthKey(Engine engine, Speaker speaker) {
        String code = (engine != null && !isEmptyStr(engine.code)) ? engine.code.trim().toLowerCase(java.util.Locale.US) : "";
        if (!code.isEmpty()) return "host_js:" + code;
        String id = (speaker != null && !isEmptyStr(speaker.id)) ? speaker.id.trim().toLowerCase(java.util.Locale.US) : "";
        if (id.startsWith("xfpeiyin_")) return "host_js:xfpeiyin";
        if (id.startsWith("bdotts_")) return "host_js:bdotts";
        String name = (engine != null && !isEmptyStr(engine.name)) ? engine.name.trim() : "";
        if (!name.isEmpty()) return "host_js:" + name;
        String grp = (speaker != null && !isEmptyStr(speaker.group)) ? speaker.group.trim() : "unknown";
        return "host_js:" + grp;
    }

    private static volatile Class<?> cachedEngineResolverClass;
    private static volatile Method cachedEngineResolverMethod;

    static Method engineResolverMethodFor(Class<?> resolverClass) throws NoSuchMethodException {
        Method method = cachedEngineResolverMethod;
        if (method != null && cachedEngineResolverClass == resolverClass) return method;
        synchronized (DirectTtsPipeline.class) {
            method = cachedEngineResolverMethod;
            if (method == null || cachedEngineResolverClass != resolverClass) {
                method = resolverClass.getMethod("e", String.class);
                cachedEngineResolverClass = resolverClass;
                cachedEngineResolverMethod = method;
            }
            return method;
        }
    }

    private static Engine resolveEngine(Speaker speaker) {
        if (speaker == null || isEmptyStr(speaker.group)) return null;
        return HostBridge.resolveHostEngine(speaker.group);
    }

    private static boolean isOrphanSpeaker(Speaker spk, Engine eng, String spkKey) {
        if (spk == null) return !isEmptyStr(spkKey);
        if (eng != null) return false;
        if (isDirectBuiltInEngine(null, spk) || isOfflineBuiltInEngine(null, spk)) {
            return false;
        }
        return true;
    }

    private static Speaker pickHealthyPoolReplacement(HostParams host, boolean isDialogue, String badKey) {
        String[] primaryPool = isDialogue ? host.dialogues : host.narrators;
        if (primaryPool != null) {
            for (String candKey : primaryPool) {
                if (isEmptyStr(candKey) || candKey.equals(badKey)) continue;
                Speaker s = resolveSpeakerByName(candKey);
                if (s != null && resolveEngine(s) != null) return s;
            }
        }
        if (isDialogue && host.narrators != null) {
            for (String candKey : host.narrators) {
                if (isEmptyStr(candKey) || candKey.equals(badKey)) continue;
                Speaker s = resolveSpeakerByName(candKey);
                if (s != null && resolveEngine(s) != null) return s;
            }
        }
        return findFallbackSpeaker(host.ctx, null, null, host.narrators, null);
    }

    private static void replaceOrphanInHostPools(Object riObj, HostParams host, String badKey, String repKey) {
        if (isEmptyStr(badKey) || isEmptyStr(repKey)) return;
        if (host.narrators != null) {
            for (int i = 0; i < host.narrators.length; i++) {
                if (badKey.equals(host.narrators[i])) host.narrators[i] = repKey;
            }
        }
        if (host.dialogues != null) {
            for (int i = 0; i < host.dialogues.length; i++) {
                if (badKey.equals(host.dialogues[i])) host.dialogues[i] = repKey;
            }
        }
        try {
            Class<?> riCls = riObj.getClass();
            Object aArr = riCls.getField("a").get(riObj);
            if (aArr instanceof String[]) {
                String[] arr = (String[]) aArr;
                for (int i = 0; i < arr.length; i++) {
                    if (badKey.equals(arr[i])) arr[i] = repKey;
                }
            }
            Object bArr = riCls.getField("b").get(riObj);
            if (bArr instanceof String[]) {
                String[] arr = (String[]) bArr;
                for (int i = 0; i < arr.length; i++) {
                    if (badKey.equals(arr[i])) arr[i] = repKey;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean markOrphanCleanupKey(String badKey) {
        synchronized (CLEANED_ORPHANS) {
            if (CLEANED_ORPHANS.containsKey(badKey)) return false;
            CLEANED_ORPHANS.put(badKey, Boolean.TRUE);
            return true;
        }
    }

    private static void cleanupOrphanAsync(final Context ctx, final String badKey, final String repKey) {
        if (ctx == null || isEmptyStr(badKey) || !markOrphanCleanupKey(badKey)) return;
        try {
            PREFETCH_POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String[] dbNames = ctx.databaseList();
                    if (dbNames != null) {
                        for (String dbName : dbNames) {
                            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                            File dbFile = ctx.getDatabasePath(dbName);
                            if (dbFile == null || !dbFile.exists()) continue;
                            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                                String vpTbl = findTableWithColumns(db, "person", "voice");
                                if (vpTbl != null) {
                                    if (!isEmptyStr(repKey)) {
                                        db.execSQL("UPDATE `" + vpTbl + "` SET `voice` = ? WHERE `voice` = ?", new Object[]{repKey, badKey});
                                    } else {
                                        db.execSQL("DELETE FROM `" + vpTbl + "` WHERE `voice` = ?", new Object[]{badKey});
                                    }
                                }
                                String spTbl = findTableWithColumns(db, "id", "name", "type");
                                if (spTbl != null) {
                                    db.execSQL("DELETE FROM `" + spTbl + "` WHERE `id` = ?", new Object[]{badKey});
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                    HostBridge.deleteRoleBinding(badKey);
                    try {
                        Object roleListObj = Class.forName("O6.d").getField("k").get(null);
                        if (roleListObj instanceof List<?>) {
                            Speaker repSpk = !isEmptyStr(repKey) ? resolveSpeakerByName(repKey) : null;
                            String repName = repSpk != null ? repSpk.name : null;
                            for (Object rc : (List<?>) roleListObj) {
                                if (rc == null) continue;
                                try {
                                    Class<?> rcCls = rc.getClass();
                                    Field fSpkId = rcCls.getField("speakerId");
                                    Object sidObj = fSpkId.get(rc);
                                    String sid = sidObj != null ? String.valueOf(sidObj) : "";
                                    if (badKey.equals(sid) || (!isEmptyStr(sid) && resolveSpeakerByName(sid) == null)) {
                                        if (!isEmptyStr(repKey)) {
                                            fSpkId.set(rc, repKey);
                                            try {
                                                Field fSpkName = rcCls.getField("speakerName");
                                                if (!isEmptyStr(repName)) fSpkName.set(rc, repName);
                                            } catch (Throwable ignored) {}
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    } catch (Throwable ignored) {}
                    HostBridge.invalidateRoleMemoryCache();
                } catch (Throwable ignored) {}
            }
        });
        } catch (RejectedExecutionException rejected) {
            CLEANED_ORPHANS.remove(badKey);
        }
    }

    private static Speaker resolveSpeakerByName(String name) {
        if (isEmptyStr(name)) return null;
        return HostBridge.resolveHostSpeaker(name);
    }

    static final class HostParams {
        Context ctx;
        String text = "";
        float speed = 50.0f;
        float pitch = 50.0f;
        float volume = 50.0f;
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
            float rawC = cls.getField("c").getFloat(riObj);
            p.pitch = (rawC > 0.0f) ? (rawC <= 2.5f ? rawC * 50.0f : rawC) : 50.0f;
            p.speed = cls.getField("d").getFloat(riObj);
            p.volume = cls.getField("e").getFloat(riObj);
            int r = cls.getField("f").getInt(riObj);
            if (r >= 8000 && r <= 96000) p.sampleRate = r;
            Object aVal = cls.getField("a").get(riObj);
            if (aVal instanceof String[]) p.dialogues = (String[]) aVal;
            Object bVal = cls.getField("b").get(riObj);
            if (bVal instanceof String[]) p.narrators = (String[]) bVal;
            p.k = cls.getField("k").getInt(riObj);
            p.l = cls.getField("l").getInt(riObj);
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeHostCursors(Object riObj, int k, int l) {
        try {
            Class<?> cls = riObj.getClass();
            cls.getField("k").setInt(riObj, k);
            cls.getField("l").setInt(riObj, l);
        } catch (Throwable ignored) {}
    }

    private static float resolveVolumeScale(HostParams host, Speaker speaker) {
        float hv = (host != null && host.volume >= 0.0f) ? (host.volume / 50.0f) : 1.0f;
        float sv = (speaker != null && speaker.volume > 0.0f) ? speaker.volume : 1.0f;
        return Math.max(0.0f, Math.min(3.0f, hv * sv));
    }

    /**
     * fix130：传给直连客户端的音量只包含「引擎归一化增益 × 旁白/对白系数」；
     * 用户全局音量与角色音量由 AudioPostProcessCallback 在输出端统一乘一次，避免双重缩放。
     */
    static float resolveClientVolume(Context ctx, Engine engine, boolean isNarration) {
        String engKey = engine != null ? engine.code : "";
        float engGain = AudioGainProfile.gainFor(ctx, engKey);
        float narrVol = NarrationTuning.volumeFactor(ctx, isNarration);
        return Math.max(0.0f, Math.min(150.0f, 50.0f * engGain * narrVol));
    }

    static final class SegmentPlan {
        final String text;
        final Speaker speaker;
        final Engine engine;
        final String roleName;
        final String diagRoleLabel;
        final String modeLabel;
        final boolean isNarration;
        /** 非空表示本次请求来自阅读器从属协议，后续韵律/停顿必须信任调用方。 */
        final CallerProtocol.Request caller;

        SegmentPlan(String text, Speaker speaker, Engine engine, String roleName, String diagRoleLabel, String modeLabel, boolean isNarration) {
            this(text, speaker, engine, roleName, diagRoleLabel, modeLabel, isNarration, null);
        }

        SegmentPlan(String text, Speaker speaker, Engine engine, String roleName, String diagRoleLabel, String modeLabel, boolean isNarration, CallerProtocol.Request caller) {
            this.text = text;
            this.speaker = speaker;
            this.engine = engine;
            this.roleName = roleName;
            this.diagRoleLabel = diagRoleLabel;
            this.modeLabel = modeLabel;
            this.isNarration = isNarration;
            this.caller = caller;
        }
    }

    private static boolean strEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean strEmpty(String s) {
        return s == null || s.isEmpty();
    }

    private static boolean sameSpeakerIdentity(Speaker a, Speaker b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (!strEmpty(a.id) && !strEmpty(b.id)) {
            return a.id.equals(b.id);
        }
        return strEq(a.name, b.name) && strEq(a.group, b.group);
    }

    private static boolean sameEngineIdentity(Engine a, Engine b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (!strEmpty(a.code) && !strEmpty(b.code)) {
            return a.code.equals(b.code);
        }
        return strEq(a.name, b.name) && strEq(a.type, b.type);
    }

    private static String joinMergedSegmentText(String prevText, String curText) {
        String a = prevText != null ? prevText : "";
        String b = curText != null ? curText : "";
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        char last = a.charAt(a.length() - 1);
        char first = b.charAt(0);
        // Segment boundaries are implementation details, not punctuation boundaries.
        // Preserve source text exactly for CJK and never invent a comma between clauses.
        // Add a separator only for adjacent ASCII word characters, where concatenation
        // would otherwise change two independently supplied English tokens.
        if (!Character.isWhitespace(last) && !Character.isWhitespace(first)
                && last <= 0x7F && first <= 0x7F
                && (Character.isLetterOrDigit(last) || last == '_')
                && (Character.isLetterOrDigit(first) || first == '_')) {
            return a + " " + b;
        }
        return a + b;
    }

    static String buildSpeakerGainKey(Engine engine, Speaker speaker) {
        StringBuilder key = new StringBuilder(96);
        appendGainKeyPart(key, engine != null ? engine.type : "");
        appendGainKeyPart(key, engine != null ? engine.code : "");
        if (speaker != null) {
            String speakerId = !isEmptyStr(speaker.id) ? speaker.id
                    : (!isEmptyStr(speaker.code) ? speaker.code : speaker.name);
            appendGainKeyPart(key, speakerId);
            appendGainKeyPart(key, String.valueOf(speaker.type));
            appendGainKeyPart(key, speaker.group);
        } else {
            appendGainKeyPart(key, "default");
        }
        return key.toString();
    }

    private static void appendGainKeyPart(StringBuilder target, String value) {
        String safe = value != null ? value : "";
        target.append(safe.length()).append(':').append(safe).append('|');
    }

    private static boolean hasSameRoleProsody(Context ctx, Speaker spk, String roleA, String roleB) {
        if (strEq(roleA, roleB)) return true;
        if (ctx == null) return false;
        String spkName = spk != null ? spk.name : "";
        return RoleProsodyManager.hasSameEffectiveProsody(ctx, roleA, roleB, spkName, 50.0f, 50.0f);
    }

    private static int resolveMergeCharLimit(Engine eng, Speaker spk) {
        // Local synthesis has no network first-byte penalty. Prefer a coherent
        // paragraph-sized request; retain a conservative ceiling for providers
        // whose request limits/latency characteristics differ.
        if (CloudAiTtsEngine.shouldUseCloudEngine(eng) || isDirectBuiltInEngine(eng, spk)) {
            return 480;
        }
        return 1200;
    }

    private static boolean isGenericRoleLabel(String label) {
        return strEmpty(label) || "对话".equals(label) || "旁白".equals(label);
    }

    static boolean canMergeRoleIdentity(Context ctx, SegmentPlan prev, SegmentPlan cur) {
        if (prev == null || cur == null) return false;
        if (prev.isNarration != cur.isNarration) return false;
        if (!sameSpeakerIdentity(prev.speaker, cur.speaker)) return false;
        if (!sameEngineIdentity(prev.engine, cur.engine)) return false;
        if (!hasSameRoleProsody(ctx, prev.speaker, prev.roleName, cur.roleName)) return false;
        // 对话段：不同具名角色即使共用同一音色也不得合并成同一句连读，避免分不清换人说话
        if (!prev.isNarration
                && !isGenericRoleLabel(prev.roleName)
                && !isGenericRoleLabel(cur.roleName)
                && !strEq(prev.roleName, cur.roleName)) {
            return false;
        }
        // fix136：两段都是「对话」泛化标签时不合并，保留逐句粒度，供 AI 滑窗结果回来后延迟绑定真实角色
        if (!prev.isNarration && isGenericRoleLabel(prev.roleName) && isGenericRoleLabel(cur.roleName)
                && SlidingWindowSpeakerCache.isEnabled(ctx)) {
            return false;
        }
        return true;
    }

    /** fix136：泛化对话段且启用 AI 滑窗时，可能被后台归因结果延迟升级。 */
    private static boolean isLateBindCandidate(Context ctx, SegmentPlan plan) {
        return ctx != null && plan != null && !plan.isNarration && isGenericRoleLabel(plan.roleName)
                && SlidingWindowSpeakerCache.isEnabled(ctx);
    }

    /**
     * fix136：在真正合成某段前做一次纯本地查表（内存/SQLite，不等待网络）。
     * 若后台 AI 滑窗已经给出可信角色与音色，就替换当前泛化对话计划，让首次播放的后续段落也能用对音色。
     */
    private static SegmentPlan tryLateBindPlan(HostParams host, List<SegmentPlan> plans, int idx) {
        if (host == null || host.ctx == null || plans == null || idx < 0 || idx >= plans.size()) return null;
        SegmentPlan cur = plans.get(idx);
        if (!isLateBindCandidate(host.ctx, cur)) return null;
        String prevText = (idx > 0 && plans.get(idx - 1) != null) ? plans.get(idx - 1).text : "";
        String nextText = (idx + 1 < plans.size() && plans.get(idx + 1) != null) ? plans.get(idx + 1).text : "";
        DialogueContextTracker.LateBoundSpeaker lb =
                DialogueContextTracker.tryLateBindDialogue(host.ctx, cur.text, prevText, nextText);
        if (lb == null || isEmptyStr(lb.voiceName)) return null;
        Speaker ns = resolveSpeakerByName(lb.voiceName);
        if (ns == null) return null;
        Engine ne = resolveEngine(ns);
        if (ne == null) return null;
        DialogueContextTracker.applyLateBinding(host.ctx, cur.text, prevText, lb.roleName, lb.voiceName, lb.addressee);
        SlidingWindowSpeakerCache.noteApplied();
        TtsDiagnostics.recordRoleHitSource("AI窗口-延迟绑定");
        return new SegmentPlan(cur.text, ns, ne, lb.roleName, "对话(" + lb.roleName + ")", cur.modeLabel, false);
    }

    static int computeInterSegmentBreathPauseMs(Context ctx, SegmentPlan cur, SegmentPlan next) {
        if (cur == null || next == null) return 0;
        if (ctx != null && !AudioPostProcessCallback.isBreathPauseEnabled(ctx)) return 0;
        String t = cur.text != null ? cur.text.trim() : "";
        if (t.isEmpty()) return 0;
        boolean typeSwitched = cur.isNarration != next.isNarration;
        boolean voiceSwitched = !sameSpeakerIdentity(cur.speaker, next.speaker)
                || !strEq(cur.roleName, next.roleName);
        if (!typeSwitched && !voiceSwitched) return 0;
        // 先剥离尾随闭引号，再识别省略号；否则“…… ”这类带引号结尾会被误判成普通停顿。
        int idx = t.length() - 1;
        while (idx > 0 && (t.charAt(idx) == '”' || t.charAt(idx) == '’' || t.charAt(idx) == '"'
                || t.charAt(idx) == '\'' || t.charAt(idx) == '」' || t.charAt(idx) == '』' || t.charAt(idx) == '）' || t.charAt(idx) == ')')) {
            idx--;
        }
        if ((idx >= 1 && t.charAt(idx) == '…' && t.charAt(idx - 1) == '…')
                || (idx >= 2 && t.charAt(idx) == '.' && t.charAt(idx - 1) == '.' && t.charAt(idx - 2) == '.')) {
            return 180;
        }
        char endCh = t.charAt(idx);
        if (endCh == '。' || endCh == '！' || endCh == '？' || endCh == '.' || endCh == '!' || endCh == '?') {
            return typeSwitched ? 130 : 95;
        }
        if (endCh == '：' || endCh == ':' || endCh == '，' || endCh == ',' || endCh == '；' || endCh == ';') {
            return typeSwitched ? 105 : 80;
        }
        return 85;
    }

    static List<SegmentPlan> mergeAdjacentSameVoicePlans(HostParams host, List<SegmentPlan> rawPlans) {
        if (rawPlans == null || rawPlans.size() <= 1) return rawPlans;
        Context ctx = host != null ? host.ctx : null;
        List<SegmentPlan> merged = new ArrayList<>(rawPlans.size());
        for (SegmentPlan cur : rawPlans) {
            if (cur == null) continue;
            if (merged.isEmpty()) {
                merged.add(cur);
                continue;
            }
            SegmentPlan prev = merged.get(merged.size() - 1);
            int maxLen = resolveMergeCharLimit(prev.engine, prev.speaker);
            boolean canMerge = prev.speaker != null && cur.speaker != null
                    && canMergeRoleIdentity(ctx, prev, cur)
                    && (prev.text.length() + cur.text.length()) <= maxLen;
            if (canMerge) {
                String combinedText = joinMergedSegmentText(prev.text, cur.text);
                String keepRole = !isGenericRoleLabel(prev.roleName) ? prev.roleName : cur.roleName;
                String keepDiag = !isGenericRoleLabel(prev.roleName) ? prev.diagRoleLabel : cur.diagRoleLabel;
                merged.set(merged.size() - 1, new SegmentPlan(
                        combinedText, prev.speaker, prev.engine,
                        keepRole, keepDiag, prev.modeLabel, prev.isNarration));
            } else {
                merged.add(cur);
            }
        }
        return merged;
    }

    private static void mergeRawHostSegmentsIfSafe(HostParams host, List<?> segments, List<SegmentPlan> rawPlans) {
        if (segments == null || rawPlans == null || segments.size() != rawPlans.size() || segments.size() <= 1) {
            return;
        }
        try {
            List<Object> rawList = (List<Object>) segments;
            List<Object> originalSegments = new ArrayList<>(rawList);
            List<Object> outSegs = new ArrayList<>(rawList.size());
            List<SegmentPlan> outPlans = new ArrayList<>(rawPlans.size());
            List<Object> changedSegments = new ArrayList<>();
            List<String> oldTexts = new ArrayList<>();
            List<String> newTexts = new ArrayList<>();
            for (int i = 0; i < originalSegments.size(); i++) {
                Object seg = originalSegments.get(i);
                SegmentPlan plan = rawPlans.get(i);
                if (seg == null || plan == null) return;
                if (outSegs.isEmpty()) {
                    outSegs.add(seg);
                    outPlans.add(plan);
                    continue;
                }
                Object prevSeg = outSegs.get(outSegs.size() - 1);
                SegmentPlan prevPlan = outPlans.get(outPlans.size() - 1);
                Class<?> sc = seg.getClass();
                boolean curFlagA = sc.getField("a").getBoolean(seg);
                boolean curFlagC = sc.getField("c").getBoolean(seg);
                String curExplicit = (String) sc.getField("e").get(seg);
                int poolLen = plan.isNarration
                        ? (host.narrators != null ? host.narrators.length : 0)
                        : (host.dialogues != null ? host.dialogues.length : 0);
                boolean cursorInvariant = !curFlagA || (!curFlagC && !isEmptyStr(curExplicit)) || poolLen <= 1;
                boolean canMerge = cursorInvariant
                        && prevPlan.speaker != null && plan.speaker != null
                        && canMergeRoleIdentity(host != null ? host.ctx : null, prevPlan, plan)
                        && (prevPlan.text.length() + plan.text.length())
                                <= resolveMergeCharLimit(prevPlan.engine, prevPlan.speaker);
                if (canMerge) {
                    String combined = joinMergedSegmentText(prevPlan.text, plan.text);
                    java.lang.reflect.Field textField = prevSeg.getClass().getField("d");
                    String previousText = (String) textField.get(prevSeg);
                    changedSegments.add(prevSeg);
                    oldTexts.add(previousText);
                    newTexts.add(combined);
                    String keepRole = !isGenericRoleLabel(prevPlan.roleName) ? prevPlan.roleName : plan.roleName;
                    String keepDiag = !isGenericRoleLabel(prevPlan.roleName) ? prevPlan.diagRoleLabel : plan.diagRoleLabel;
                    outPlans.set(outPlans.size() - 1, new SegmentPlan(
                            combined, prevPlan.speaker, prevPlan.engine,
                            keepRole, keepDiag, prevPlan.modeLabel, prevPlan.isNarration));
                } else {
                    outSegs.add(seg);
                    outPlans.add(plan);
                }
            }
            if (outSegs.size() >= originalSegments.size()) return;

            // Preflight all reflective writes before changing either segment text or list structure.
            for (Object changed : changedSegments) {
                java.lang.reflect.Field textField = changed.getClass().getField("d");
                if (textField.getType() != String.class || java.lang.reflect.Modifier.isFinal(textField.getModifiers())) return;
            }

            int applied = 0;
            boolean listCommitted = false;
            try {
                for (int i = 0; i < changedSegments.size(); i++) {
                    changedSegments.get(i).getClass().getField("d").set(changedSegments.get(i), newTexts.get(i));
                    applied++;
                }
                rawList.clear();
                rawList.addAll(outSegs);
                listCommitted = true;
            } catch (Throwable commitFailure) {
                // Restore the original list first, then restore every text field already changed.
                try { rawList.clear(); rawList.addAll(originalSegments); } catch (Throwable ignored) {}
                for (int i = applied - 1; i >= 0; i--) {
                    try { changedSegments.get(i).getClass().getField("d").set(changedSegments.get(i), oldTexts.get(i)); }
                    catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
    }

    public static String tryHandle(Object riObj, Speaker speaker, final SynthesisCallback callback) {
        try {
            return tryHandleInternal(riObj, speaker, callback);
        } finally {
            CallerProtocol.clear();
        }
    }

    private static String tryHandleInternal(Object riObj, Speaker speaker, final SynthesisCallback callback) {
        if (riObj == null || speaker == null || callback == null) {
            return UNHANDLED;
        }
        // fix30：宿主 h7.e.k() 的 5 线程池装上拒单兜底（幂等，失败无所谓）
        PoolGuard.ensure();
        ensureHostRoleListNonNull();
        Engine engine = resolveEngine(speaker);
        if (!CloudAiTtsEngine.shouldUseCloudEngine(engine)
                && !isDirectBuiltInEngine(engine, speaker)
                && !isOnlineJsEngine(engine, speaker)
                && !isHostBridgeOfflineEngine(engine, speaker)) {
            TtsDiagnostics.record("原生/离线", "", speaker.name,
                    engine != null ? engine.name : speaker.group, 0L, true, "交由宿主原生离线管线合成");
            return UNHANDLED;
        }
        HostParams host = readHostParams(riObj);
        if (host == null) return UNHANDLED;
        CallerProtocol.Request caller = CallerProtocol.current();
        boolean slave = caller != null && caller.slave;
        if (!slave) ReaderBookDetector.maybeSyncActiveBookFromReader(host.ctx);

        List<SegmentPlan> single = new ArrayList<>(1);
        single.add(buildSinglePlan(host, speaker, engine, caller));
        return executePlans(riObj, host, single, callback);
    }

    static SegmentPlan buildSinglePlan(HostParams host, Speaker speaker, Engine engine,
                                       CallerProtocol.Request caller) {
        if (caller != null && caller.slave) {
            String role = !strEmpty(caller.roleName) ? caller.roleName : speaker.name;
            return new SegmentPlan(host.text, speaker, engine, role, role,
                    "从属单音色", caller.isNarration(), caller);
        }
        return new SegmentPlan(host.text, speaker, engine, speaker.name, speaker.name, "单音色", true);
    }

    private static String tryHandleSlaveSegmentRequest(
            Object riObj,
            HostParams host,
            List<?> segments,
            final SynthesisCallback callback,
            CallerProtocol.Request caller
    ) {
        String text = host.text != null ? host.text : "";
        if (text.isEmpty()) return UNHANDLED;
        Speaker speaker = resolveSpeakerByName(caller.voiceName);
        if (speaker == null) {
            // 有的引擎 voiceName 与音色池显示名不同，退回宿主分段里显式指定的发音人。
            for (Object seg : segments) {
                if (seg == null) continue;
                try {
                    HostSegmentFields fields = hostSegmentFieldsFor(seg.getClass());
                    String f = fields.f != null && fields.f.get(seg) instanceof String
                            ? (String) fields.f.get(seg) : "";
                    String e = fields.e.get(seg) instanceof String ? (String) fields.e.get(seg) : "";
                    speaker = resolveSpeakerByName(!isEmptyStr(f) ? f : e);
                    if (speaker != null) break;
                } catch (Throwable ignored) {}
            }
        }
        if (speaker == null) {
            TtsDiagnostics.record("从属模式", text, "", "", 0L, true,
                    "无法从 voiceName 解析音色，回退宿主分段链");
            return UNHANDLED;
        }
        Engine engine = resolveEngine(speaker);
        if (!CloudAiTtsEngine.shouldUseCloudEngine(engine)
                && !isDirectBuiltInEngine(engine, speaker)
                && !isOnlineJsEngine(engine, speaker)
                && !isHostBridgeOfflineEngine(engine, speaker)) {
            TtsDiagnostics.record("原生/离线", "", speaker.name,
                    engine != null ? engine.name : speaker.group, 0L, true, "交由宿主原生离线管线合成");
            return UNHANDLED;
        }
        List<SegmentPlan> single = new ArrayList<>(1);
        single.add(buildSinglePlan(host, speaker, engine, caller));
        return executePlans(riObj, host, single, callback);
    }

    private static volatile HostSegmentFields cachedHostSegmentFields;

    static final class HostSegmentFields {
        final Class<?> type;
        final Field a, b, c, d, e, f;

        HostSegmentFields(Class<?> type) throws NoSuchFieldException {
            this.type = type;
            this.a = type.getField("a");
            this.b = type.getField("b");
            this.c = type.getField("c");
            this.d = type.getField("d");
            this.e = type.getField("e");
            Field optionalF;
            try { optionalF = type.getField("f"); }
            catch (NoSuchFieldException ignored) { optionalF = null; }
            this.f = optionalF;
        }
    }

    static HostSegmentFields hostSegmentFieldsFor(Class<?> type) throws NoSuchFieldException {
        HostSegmentFields fields = cachedHostSegmentFields;
        if (fields != null && fields.type == type) return fields;
        synchronized (DirectTtsPipeline.class) {
            fields = cachedHostSegmentFields;
            if (fields == null || fields.type != type) {
                fields = new HostSegmentFields(type);
                cachedHostSegmentFields = fields;
            }
            return fields;
        }
    }

    public static String tryHandleSegments(Object riObj, List<?> segments, final SynthesisCallback callback) {
        try {
            return tryHandleSegmentsInternal(riObj, segments, callback);
        } finally {
            CallerProtocol.clear();
        }
    }

    private static String tryHandleSegmentsInternal(Object riObj, List<?> segments, final SynthesisCallback callback) {
        if (riObj == null || segments == null || segments.isEmpty() || callback == null) {
            return UNHANDLED;
        }
        ensureHostRoleListNonNull();
        HostParams host = readHostParams(riObj);
        if (host == null) return UNHANDLED;
        CallerProtocol.Request caller = CallerProtocol.current();
        if (caller != null && caller.slave) {
            // 从属模式：阅读器已经选定音色/角色，绝不再走宿主分段角色分析。
            return tryHandleSlaveSegmentRequest(riObj, host, segments, callback, caller);
        }
        ReaderBookDetector.maybeSyncActiveBookFromReader(host.ctx);
        final DialogueContextTracker.StateSnapshot dctBefore = DialogueContextTracker.captureStateSnapshot();
        DialogueContextTracker.enhanceSegments(host.ctx, segments);
        final DialogueContextTracker.StateSnapshot dctPlanned = DialogueContextTracker.captureStateSnapshot();

        int curK = host.k;
        int curL = host.l;
        List<SegmentPlan> plans = new ArrayList<>(segments.size());

        try {
            for (Object seg : segments) {
                if (seg == null) return UNHANDLED;
                Class<?> sc = seg.getClass();
                HostSegmentFields segmentFields = hostSegmentFieldsFor(sc);
                boolean flagA = segmentFields.a.getBoolean(seg);
                boolean isDialogue = segmentFields.b.getBoolean(seg); // S6/c.b: true=对话, false=旁白
                boolean flagC = segmentFields.c.getBoolean(seg);
                String segText = (String) segmentFields.d.get(seg);
                String explicitSpk = (String) segmentFields.e.get(seg);

                String roleNameField = null;
                if (segmentFields.f != null) {
                    Object fVal = segmentFields.f.get(seg);
                    if (fVal instanceof String) roleNameField = (String) fVal;
                }

                String spkName = null;
                boolean genericDialogueFallback = false;
                String roleLabel = !isDialogue
                        ? ((!flagC && !isEmptyStr(explicitSpk) && !isEmptyStr(roleNameField)) ? roleNameField : "旁白")
                        : (!isEmptyStr(roleNameField) ? roleNameField : "对话");
                String diagRoleLabel = roleLabel;
                String hintedRole = DialogueContextTracker.getSegmentRoleHint(seg);
                if (isDialogue && !isEmptyStr(hintedRole)) {
                    roleLabel = hintedRole;
                    diagRoleLabel = "对话(" + hintedRole + ")";
                }
                if (!flagC && !isEmptyStr(explicitSpk)) {
                    // 逐分支对齐宿主 R6/p.d()：只要 !c && e 非空，无论 b (isDialogue) 均优先使用 explicitSpk
                    spkName = explicitSpk;
                } else if (!isDialogue) {
                    // 旁白音色池 (R6/i.l)
                    if (host.narrators != null && host.narrators.length > 0) {
                        if (!flagA && curL >= 0 && curL < host.narrators.length) {
                            spkName = host.narrators[curL];
                        } else {
                            curL = (curL + 1) % host.narrators.length;
                            spkName = host.narrators[curL];
                        }
                    }
                } else {
                    // fix155：通用兜底池与角色绑定池分层。enhanceSegments 已把强角色线索写成 explicitSpk；
                    // 走到这里说明没有可靠角色归属，优先按宿主 R6/p 语义轮换长按设置的通用对话发音人，
                    // 不再先用 sSpeakerA/B 猜角色，避免通用兜底被标成伪角色。
                    if (host.dialogues != null && host.dialogues.length > 0) {
                        boolean advance = flagA || curK < 0 || curK >= host.dialogues.length;
                        int idx = resolveGenericDialoguePoolIndex(curK, advance, host.dialogues.length);
                        if (idx >= 0) {
                            spkName = host.dialogues[idx];
                            curK = idx;
                            genericDialogueFallback = true;
                        }
                    }
                    if (!genericDialogueFallback) {
                        // 宿主没有配置通用对话池时才退回上下文兜底，保证极端配置下仍有声音。
                        String ownFallback = DialogueContextTracker.suggestDialogueFallbackVoice(host.ctx, segText);
                        if (!isEmptyStr(ownFallback)) spkName = ownFallback;
                    }
                }
                if (genericDialogueFallback) {
                    roleLabel = "对话";
                    diagRoleLabel = genericDialogueDiagLabel(host.dialogues != null ? host.dialogues.length : 0);
                }

                Speaker spk = resolveSpeakerByName(spkName);
                Engine eng = resolveEngine(spk);
                if (!isEmptyStr(spkName) && isOrphanSpeaker(spk, eng, spkName)) {
                    Speaker repSpk = pickHealthyPoolReplacement(host, isDialogue, spkName);
                    if (repSpk != null) {
                        Engine repEng = resolveEngine(repSpk);
                        if (repEng != null) {
                            String repKey = !isEmptyStr(repSpk.id) ? repSpk.id : repSpk.name;
                            if (!flagC && !isEmptyStr(explicitSpk)) {
                                try { segmentFields.e.set(seg, repKey); } catch (Throwable ignored) {}
                            }
                            spk = repSpk;
                            eng = repEng;
                        }
                    }
                }
                plans.add(new SegmentPlan(segText != null ? segText : "", spk, eng, roleLabel, diagRoleLabel, "多角色分段", !isDialogue));
            }
            // fix155：拦截宿主 R6/p 后回写 k/l 游标，保证跨批次的通用对话/旁白轮换也按宿主语义延续。
            writeHostCursors(riObj, curK, curL);
            List<SegmentPlan> rawPlans = plans;
            plans = mergeAdjacentSameVoicePlans(host, rawPlans);
            for (SegmentPlan p : plans) {
                if (p != null && p.speaker != null && p.speaker.sampleRate > host.sampleRate) {
                    host.sampleRate = p.speaker.sampleRate;
                }
            }
            boolean hasCloudOrEdge = false;
            boolean hasOnlineJs = false;
            for (SegmentPlan p : plans) {
                if (CloudAiTtsEngine.shouldUseCloudEngine(p.engine) || isDirectBuiltInEngine(p.engine, p.speaker)) {
                    hasCloudOrEdge = true;
                    break;
                }
                if (isOnlineJsEngine(p.engine, p.speaker) || isHostBridgeOfflineEngine(p.engine, p.speaker)) {
                    hasOnlineJs = true;
                }
            }
            boolean takeOverOnlineJs = hasOnlineJs;
            if (!hasCloudOrEdge && !takeOverOnlineJs) {
                mergeRawHostSegmentsIfSafe(host, segments, rawPlans);
                final String playedBook = host.ctx != null
                        ? AudioPostProcessCallback.getActiveBookName(host.ctx) : "";
                for (SegmentPlan p : plans) {
                    TtsDiagnostics.record("多角色分段(原生)", p.text,
                            p.diagRoleLabel + " → " + (p.speaker != null ? p.speaker.name : "-"),
                            p.engine != null ? p.engine.name : "-", 0L, true, "全离线/JS段落，交由宿主原生管线");
                    // 交给宿主播也一样要记：否则「最近 20 句」只记到上一次走增强管线的那批，
                    // 全离线听书时列表会一直停在一小时前。
                    DialogueContextTracker.notePlayedSegment(p.text,
                            p.roleName, p.speaker != null ? p.speaker.name : "", playedBook);
                }
                return UNHANDLED;
            }
            Class<?> riCls = riObj.getClass();
            riCls.getField("k").setInt(riObj, curK);
            riCls.getField("l").setInt(riObj, curL);
        } catch (Throwable t) {
            return UNHANDLED;
        }

        return executePlans(riObj, host, plans, callback, dctBefore, dctPlanned);
    }

    static boolean isBlankSpeakText(String text) {
        return text == null || NON_SPEAKABLE_CHARS.matcher(text).replaceAll("").isEmpty();
    }

    private static final class SegmentPrep {
        final SegmentPlan plan;
        final ContextProsodyAnalyzer.EmotionProfile emo;
        final PunctuationProsody.Profile punct;
        final String spkDisplayName;
        final float effSpeed;
        final float effPitch;
        final float cloudSpeed;
        final float cloudPitch;
        final float clientVolume;
        final int extraPauseMs;
        final boolean useCloud;
        final boolean useDirectBuiltIn;
        final boolean useOnlineJs;
        final boolean useOfflineBridge;
        final boolean isBlankSpeak;
        final boolean allowPrefetch;
        final String cacheKey;

        SegmentPrep(Context ctx, SegmentPlan plan, SegmentPlan prevPlan, SegmentPlan nextPlan, HostParams host, int targetRate, boolean enableCache) {
            this.plan = plan;
            String prevText = prevPlan != null ? prevPlan.text : "";
            this.useCloud = CloudAiTtsEngine.shouldUseCloudEngine(plan.engine);
            this.useDirectBuiltIn = !useCloud && isDirectBuiltInEngine(plan.engine, plan.speaker);
            this.useOnlineJs = !useCloud && !useDirectBuiltIn && isOnlineJsEngine(plan.engine, plan.speaker);
            // fix105：四家宿主内置离线引擎（MS/字节/小米/百度离线）由本管线经宿主引擎桥接管，不再整段交还宿主
            this.useOfflineBridge = !useCloud && !useDirectBuiltIn && !useOnlineJs
                    && isHostBridgeOfflineEngine(plan.engine, plan.speaker);
            boolean slave = plan.caller != null && plan.caller.slave;
            this.emo = slave
                    ? CallerProtocol.emotionProfile(plan.caller)
                    : ((useCloud && CloudAiTtsEngine.supportsEmotionProsody(plan.engine)
                    && AudioPostProcessCallback.isContextEmotionEnabled(ctx))
                    ? ContextProsodyAnalyzer.analyze(plan.text, prevText, plan.isNarration)
                    : ContextProsodyAnalyzer.NEUTRAL);
            this.spkDisplayName = plan.speaker != null ? plan.speaker.name : "";
            // fix103：标点韵律（全局通用，不看引擎/角色）：感叹提速提调、问号微扬、省略号/破折号放慢留白
            // 从属模式下节奏完全由阅读器主导，句末感叹/问号/省略号不再叠 MultiTTS 标点韵律。
            this.punct = resolvePunctuationProfile(slave, ctx, plan.text, plan.isNarration);
            // 云端情绪引擎已把「短感叹句/疑问句」算进 emo（激昂/疑问），这两档不再叠加标点增量，避免双计
            boolean emoCoversPunct = "激昂".equals(emo.label) || "疑问".equals(emo.label);
            float punctSpeed = emoCoversPunct ? 0.0f : punct.speedDelta;
            float punctPitch = emoCoversPunct ? 0.0f : punct.pitchDelta;
            // fix104：情绪 + 标点合并后钳在 fix103 之前的既有包络（语速 -3.5~+4.5、音调 -1.0~+1.5），
            // 不会把语速/音调推进 Sonic 变调或云端合成的新失真区（电流声/破音）。
            float combSpeedDelta = PunctuationProsody.combineSpeedDelta(emo.speedDelta, punctSpeed);
            float combPitchDelta = PunctuationProsody.combinePitchDelta(emo.pitchDelta, punctPitch);
            // 从属模式：语速/音高以阅读器传入值为准，不再叠 MultiTTS 自己的角色/旁白/音色倍率。
            float narrSpeed = slave ? 1.0f : NarrationTuning.speedFactor(ctx, plan.isNarration);
            float baseSpeed = slave
                    ? host.speed
                    : RoleProsodyManager.getEffectiveSpeed(ctx, plan.roleName, spkDisplayName, host.speed);
            float basePitch = slave
                    ? host.pitch
                    : RoleProsodyManager.getEffectivePitch(ctx, plan.roleName, spkDisplayName, host.pitch);
            this.effSpeed = Math.max(5.0f, Math.min(100.0f, (baseSpeed + combSpeedDelta) * narrSpeed));
            this.effPitch = Math.max(0.0f, Math.min(100.0f, basePitch + combPitchDelta));
            float spkSpdMul = (!slave && plan.speaker != null && plan.speaker.speed > 0.0f) ? plan.speaker.speed : 1.0f;
            float spkPitMul = (!slave && plan.speaker != null && plan.speaker.pitch > 0.0f) ? plan.speaker.pitch : 1.0f;
            this.cloudSpeed = Math.max(5.0f, Math.min(150.0f, this.effSpeed * spkSpdMul));
            this.cloudPitch = Math.max(10.0f, Math.min(150.0f, this.effPitch * spkPitMul));
            // fix130：客户端只收引擎增益/旁白系数；用户全局音量与角色音量由后处理统一乘一次。
            // 从属模式全部交回阅读器，MultiTTS 只给中性 50，避免引擎增益再叠一次。
            this.clientVolume = slave ? 50.0f : resolveClientVolume(ctx, plan.engine, plan.isNarration);
            int rolePause = slave ? 0 : RoleProsodyManager.getExtraPauseMs(ctx, plan.roleName, spkDisplayName);
            int breathPause = slave ? 0 : computeInterSegmentBreathPauseMs(ctx, plan, nextPlan);
            int punctPause = emoCoversPunct ? 0 : punct.pauseMs;
            if (slave && plan.caller.hasPause) {
                this.extraPauseMs = Math.max(0, Math.min(5000, plan.caller.pauseAfterMs));
            } else {
                this.extraPauseMs = Math.max(Math.max(rolePause, breathPause), punctPause);
            }
            this.isBlankSpeak = isBlankSpeakText(plan.text);
            boolean shortEnough = plan.text != null && plan.text.length() <= 600;
            this.allowPrefetch = enableCache && !isBlankSpeak && shortEnough;
            if (enableCache && shortEnough && (useCloud || useDirectBuiltIn || useOnlineJs || useOfflineBridge) && !isBlankSpeak) {
                String baseSpk = (plan.speaker != null && plan.speaker.id != null && !plan.speaker.id.isEmpty())
                        ? plan.speaker.id : spkDisplayName;
                CloudTtsConfig cfg = (useCloud && plan.engine != null) ? CloudTtsConfig.fromEngine(plan.engine) : null;
                String engIdentity = buildEngineFingerprint(plan.engine, plan.speaker, cfg);
                String spkKey = baseSpk + "@" + engIdentity;
                float baseKeySpeed = (useCloud || useDirectBuiltIn) ? cloudSpeed : effSpeed;
                float baseKeyPitch = (useCloud || useDirectBuiltIn) ? cloudPitch : effPitch;
                float keySpeed = (cfg != null) ? CloudAiTtsEngine.cacheKeySpeed(plan.engine, cfg, baseKeySpeed) : baseKeySpeed;
                float keyPitch = (cfg != null) ? CloudAiTtsEngine.cacheKeyPitch(plan.engine, cfg, baseKeyPitch) : baseKeyPitch;
                String edgeStyleKey = emo.styleHint;
                String instructionKey = emo.instructionHint;
                if (slave && plan.caller != null) {
                    // 从属模式：把阅读器传来的情绪/风格/表演指令纳入缓存键，短句也不能丢语义。
                    String callerKey = callerCacheKeySuffix(plan.caller);
                    edgeStyleKey = edgeStyleKey + "\u001f" + callerKey;
                    instructionKey = instructionKey + "\u001f" + callerKey;
                }
                int keySr = (plan.speaker != null && plan.speaker.sampleRate > 0) ? plan.speaker.sampleRate : 24000;
                boolean isShortFiller = shouldBlankShortCacheHints(slave, plan.text);
                this.cacheKey = CloudPcmCache.buildKey(spkKey, keySpeed, keyPitch, keySr,
                        isShortFiller ? "" : edgeStyleKey,
                        isShortFiller ? "" : instructionKey,
                        plan.text,
                        Math.round(this.clientVolume * 10f));
            } else {
                this.cacheKey = null;
            }
        }
    }

    /** 从属模式完全信任阅读器的节奏：禁用 MultiTTS 的句末标点语速/音高/停顿微调。 */
    static PunctuationProsody.Profile resolvePunctuationProfile(boolean slave, Context ctx, String text, boolean isNarration) {
        if (slave) return PunctuationProsody.NEUTRAL;
        return PunctuationProsody.enabled(ctx)
                ? PunctuationProsody.analyze(text, isNarration)
                : PunctuationProsody.NEUTRAL;
    }

    static String callerCacheKeySuffix(CallerProtocol.Request caller) {
        if (caller == null) return "";
        return "slave|e=" + caller.emotion
                + "|s=" + caller.style
                + "|t=" + caller.roleType
                + "|i=" + caller.instruction;
    }

    /** 旧版短句 filler 缓存优化只适用于非从属模式；从属模式必须保留情绪/表演差异。 */
    static boolean shouldBlankShortCacheHints(boolean slave, String text) {
        return !slave && text != null && text.trim().length() <= 6;
    }

    static String normalizeEndpointForCache(String url) {
        return CloudAiTtsEngine.normalizeEndpointForCache(url);
    }

    static String buildEngineFingerprint(Engine eng, Speaker spk, CloudTtsConfig cfg) {
        return CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg);
    }

    static boolean isPrefetchResultCurrent(boolean cancelled, long taskEpoch, long currentEpoch,
                                             boolean errored, boolean clientStopped) {
        return !cancelled && taskEpoch == currentEpoch && !errored && !clientStopped;
    }

    static boolean isPrefetchAudioComplete(boolean completed, boolean failed, boolean hasAudio) {
        return completed && !failed && hasAudio;
    }

    private static final class PrefetchResult {
        byte[] pcm;
        byte[] cacheWrapped;
        int sampleRate;
        String error;
    }

    static final class PrefetchHandle {
        volatile Future<PrefetchResult> future;
        volatile ThreadPoolExecutor executor = PREFETCH_POOL;
        private final AtomicReference<Runnable> cancelHook = new AtomicReference<>();
        private final AtomicBoolean cancelled = new AtomicBoolean(false);

        void setCancelHook(Runnable hook) {
            if (hook == null) return;
            cancelHook.set(hook);
            // Close the race where cancellation happens before the worker
            // creates its engine/client and registers the cancellation hook.
            if (cancelled.get() && cancelHook.compareAndSet(hook, null)) {
                runCancelHook(hook);
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        void cancelAll() {
            cancelled.set(true);
            Runnable hook = cancelHook.getAndSet(null);
            if (hook != null) runCancelHook(hook);
            Future<PrefetchResult> task = future;
            cancelPrefetchFuture(executor != null ? executor : PREFETCH_POOL, task);
        }

        private static void runCancelHook(Runnable hook) {
            try { hook.run(); } catch (Throwable ignored) {}
        }
    }

    private static PrefetchHandle submitPrefetch(final Context ctx, final SegmentPrep prep,
                                                 final int targetRate, final long myEpoch,
                                                 final AtomicBoolean errored, final AtomicBoolean clientStopped) {
        final PrefetchHandle handle = new PrefetchHandle();
        handle.future = submitPrefetchTask(new Callable<PrefetchResult>() {
            @Override
            public PrefetchResult call() {
                PrefetchResult res = new PrefetchResult();
                if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    res.error = "cancelled";
                    return res;
                }
                final CloudAiTtsEngine ttsEngine = prep.useDirectBuiltIn ? null : new CloudAiTtsEngine(ctx, prep.plan.engine, prep.plan.speaker);
                final DirectBuiltInTtsClient directClient = prep.useDirectBuiltIn ? createDirectBuiltInClient(prep.plan.engine, prep.plan.speaker) : null;
                if (ttsEngine != null) {
                    ttsEngine.applyContextEmotionHint(prep.emo.styleHint, prep.emo.instructionHint);
                    ACTIVE_ENGINES.add(ttsEngine);
                }
                if (directClient != null) ACTIVE_DIRECT_CLIENTS.add(directClient);
                handle.setCancelHook(new Runnable() {
                    @Override public void run() {
                        if (ttsEngine != null) ttsEngine.cancelWithoutReset();
                        if (directClient != null) directClient.cancel();
                    }
                });
                if (handle.isCancelled()) {
                    res.error = "cancelled";
                    if (ttsEngine != null) ACTIVE_ENGINES.remove(ttsEngine);
                    if (directClient != null) ACTIVE_DIRECT_CLIENTS.remove(directClient);
                    return res;
                }

                final ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
                final AtomicBoolean cacheOverflow = new AtomicBoolean(false);
                final AtomicBoolean failed = new AtomicBoolean(false);
                final AtomicBoolean completed = new AtomicBoolean(false);
                final AtomicInteger nativeRateRef = new AtomicInteger(targetRate);
                final AtomicReference<String> errRef = new AtomicReference<>(null);
                try {
                    CloudAiTtsEngine.DirectSink sink = new CloudAiTtsEngine.DirectSink() {
                        @Override public int getTargetSampleRate(int detectedRate) {
                            return detectedRate > 0 ? detectedRate : targetRate;
                        }
                        @Override public void onStart(int sampleRate) {
                            if (sampleRate >= 8000 && sampleRate <= 96000) {
                                nativeRateRef.set(sampleRate);
                            }
                        }
                        @Override public void onPcmAvailable(byte[] pcm, int offset, int length) {
                            if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                                if (ttsEngine != null) ttsEngine.cancelWithoutReset();
                                if (directClient != null) directClient.cancel();
                                return;
                            }
                            if (length > 0 && !cacheOverflow.get()) {
                                if (bos.size() + length <= MAX_CACHEABLE_PCM_BYTES) {
                                    bos.write(pcm, offset, length);
                                } else {
                                    // Prefetch overflow: discard partial buffer so main path streams full audio.
                                    cacheOverflow.set(true);
                                    bos.reset();
                                }
                            }
                        }
                        @Override public void onDone() { completed.set(true); }
                        @Override public void onError(String message) {
                            failed.set(true);
                            errRef.set(message);
                        }
                    };
                    if (directClient != null) {
                        directClient.synthesizeToSink(ctx, prep.plan.speaker, prep.cloudSpeed, prep.cloudPitch, prep.clientVolume, prep.plan.text, sink);
                    } else {
                        ttsEngine.synthesizeToSink(prep.cloudSpeed, prep.cloudPitch, prep.plan.text, sink);
                    }
                    // A cancelled prefetch may have received some PCM before its
                    // network request was interrupted. Never publish that partial audio
                    // as a successful result: the foreground path could otherwise play
                    // a truncated segment when it consumes the completed Future.
                    if (!isPrefetchResultCurrent(handle.isCancelled(), myEpoch, PIPELINE_EPOCH.get(),
                            errored.get(), clientStopped.get())) {
                        bos.reset();
                        res.pcm = null;
                        res.error = "cancelled";
                    } else if (cacheOverflow.get()) {
                        // Force main pipeline to synthesize fully (do not cache truncated PCM).
                        res.pcm = null;
                        res.error = null;
                    } else if (isPrefetchAudioComplete(completed.get(), failed.get(), bos.size() > 0)) {
                        res.pcm = bos.toByteArray();
                        res.sampleRate = nativeRateRef.get();
                    } else {
                        res.error = errRef.get() != null ? errRef.get()
                                : (!completed.get() ? "Prefetch did not complete successfully" : "Empty prefetched audio");
                    }
                } catch (Throwable t) {
                    res.error = t.getMessage();
                } finally {
                    if (ttsEngine != null) ACTIVE_ENGINES.remove(ttsEngine);
                    if (directClient != null) ACTIVE_DIRECT_CLIENTS.remove(directClient);
                }
                return res;
            }
        });
        return handle;
    }

    private static PrefetchHandle submitOnlineJsPrefetch(final Object riObj, final HostParams host, final SegmentPrep prep,
                                                         final int targetRate, final long myEpoch,
                                                         final AtomicBoolean errored, final AtomicBoolean clientStopped) {
        final PrefetchHandle handle = new PrefetchHandle();
        final AtomicBoolean localAborted = new AtomicBoolean(false);
        final String healthKey = jsHealthKey(prep != null ? prep.plan.engine : null,
                prep != null ? prep.plan.speaker : null);
        final Object probeOwner = new Object();
        final AtomicBoolean probeAcquired = new AtomicBoolean(false);
        handle.cancelHook.set(new Runnable() {
            @Override public void run() {
                localAborted.set(true);
                if (probeAcquired.get()) {
                    EngineHealthMonitor.releaseProbe(healthKey, probeOwner);
                }
            }
        });
        handle.future = submitPrefetchTask(new Callable<PrefetchResult>() {
            @Override
            public PrefetchResult call() {
                PrefetchResult res = new PrefetchResult();
                if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    res.error = "cancelled";
                    return res;
                }
                if (riObj == null || prep == null || prep.plan == null || prep.plan.speaker == null) {
                    res.error = "invalid";
                    return res;
                }
                final long timeoutMs = resolveHostJsTimeoutMs(prep.plan.engine, prep.plan.speaker);
                final long effFirstMs = timeoutMs > 0L ? timeoutMs : HOST_JS_FIRST_AUDIO_TIMEOUT_MS;
                final PcmCaptureBuffer bos = new PcmCaptureBuffer(MAX_CACHEABLE_PCM_BYTES);
                final AtomicBoolean overflow = new AtomicBoolean(false);
                final AtomicBoolean ok = new AtomicBoolean(false);
                final AtomicBoolean completed = new AtomicBoolean(false);
                final AtomicLong lastAudioMs = new AtomicLong(0L);
                final long prefetchStartMs = System.currentTimeMillis();
                final AtomicReference<String> errRef = new AtomicReference<>(null);
                final HostPcmNormalizer jsNormalizer = new HostPcmNormalizer(0);
                final Pcm16ChunkConsumer jsConsumer = new Pcm16ChunkConsumer() {
                    @Override public void onPcm(byte[] pcm, int offset, int length) {
                        if (length > 0 && !overflow.get()) {
                            if (!bos.append(pcm, offset, length)) {
                                overflow.set(true);
                                bos.discard();
                            }
                        }
                    }
                };
                final SynthesisCallback memCb = new SynthesisCallback() {
                    @Override public int getMaxBufferSize() { return 8192; }
                    @Override public int start(int sampleRateInHz, int audioFormat, int channelCount) {
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                            return TextToSpeech.ERROR;
                        }
                        if (!jsNormalizer.configure(sampleRateInHz, audioFormat, channelCount)) {
                            errRef.compareAndSet(null, "Unsupported JS PCM format: "
                                    + CloudAudioDecoder.describePcmEncoding(audioFormat) + " ch=" + channelCount);
                            return TextToSpeech.ERROR;
                        }
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public int audioAvailable(byte[] buffer, int offset, int length) {
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                            return TextToSpeech.ERROR;
                        }
                        if (length > 0) {
                            ok.set(true);
                            lastAudioMs.set(System.currentTimeMillis());
                            jsNormalizer.push(buffer, offset, length, jsConsumer);
                        }
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public int done() {
                        jsNormalizer.finish(jsConsumer);
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch
                                || errored.get() || clientStopped.get()) return TextToSpeech.ERROR;
                        completed.set(true);
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public void error() { errRef.compareAndSet(null, "JS prefetch error"); }
                    @Override public void error(int errorCode) { errRef.compareAndSet(null, "JS prefetch error " + errorCode); }
                    @Override public boolean hasStarted() { return ok.get(); }
                    @Override public boolean hasFinished() { return false; }
                };
                if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    res.error = "cancelled";
                    return res;
                }
                if (!EngineHealthMonitor.tryAcquireRequest(healthKey, probeOwner)) {
                    res.error = healthKey + " 熔断冷却中";
                    return res;
                }
                probeAcquired.set(true);
                if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch
                        || errored.get() || clientStopped.get()) {
                    EngineHealthMonitor.releaseProbe(healthKey, probeOwner);
                    res.error = "cancelled";
                    return res;
                }
                try {
                    invokeHostRpWithWatchdog(riObj, host, prep.plan.text, prep.plan.speaker,
                            prep.effSpeed, prep.effPitch, targetRate, prep.plan.isNarration,
                            memCb, myEpoch, clientStopped, localAborted, ok, lastAudioMs, errRef,
                            effFirstMs, 8_000L, effFirstMs + 20_000L, "在线JS预取");
                    String jsError = errRef.get();
                    boolean current = isPrefetchResultCurrent(localAborted.get(), myEpoch, PIPELINE_EPOCH.get(),
                            errored.get(), clientStopped.get());
                    if (!isEmptyStr(jsError) && !EngineHealthMonitor.isBenignFailure(jsError)) {
                        EngineHealthMonitor.recordFailure(healthKey, jsError, probeOwner);
                    } else if (!current) {
                        EngineHealthMonitor.releaseProbe(healthKey, probeOwner);
                    } else if (completed.get() && ok.get()) {
                        EngineHealthMonitor.recordSuccess(healthKey,
                                Math.max(1L, System.currentTimeMillis() - prefetchStartMs), probeOwner);
                    } else {
                        EngineHealthMonitor.recordFailure(healthKey,
                                !isEmptyStr(jsError) ? jsError
                                        : (!completed.get() ? "在线JS预取未正常完成" : "在线JS预取未返回音频"), probeOwner);
                    }
                    if (!current) {
                        bos.discard();
                        res.pcm = null;
                        res.error = "cancelled";
                    } else if (overflow.get()) {
                        res.pcm = null;
                        res.error = null;
                    } else if (ok.get() && isPrefetchAudioComplete(completed.get(), !isEmptyStr(jsError), bos.size() > 0)) {
                        byte[] pcm = bos.toByteArray();
                        byte[] cachePcm = prepareHostPcmForCache(pcm);
                        if (cachePcm != null && cachePcm.length > 0) {
                            // Keep host PCM identical to the live path. AudioPostProcessCallback
                            // applies its per-segment fade-in during playback; pre-fading here
                            // would make cache hits quieter at the beginning.
                            res.pcm = cachePcm;
                            res.sampleRate = jsNormalizer.getSrcRate();
                        }
                    } else if (res.error == null) {
                        res.error = !isEmptyStr(jsError) ? jsError
                                : (!completed.get() ? "在线JS预取未正常完成" : "在线JS预取未返回音频");
                    }
                } catch (Throwable t) {
                    res.error = t.getMessage();
                    if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch) {
                        EngineHealthMonitor.releaseProbe(healthKey, probeOwner);
                    } else {
                        EngineHealthMonitor.recordFailure(healthKey, res.error, probeOwner);
                    }
                } finally {
                    localAborted.set(true);
                    EngineHealthMonitor.releaseProbe(healthKey, probeOwner);
                }
                return res;
            }
        });
        return handle;
    }

    /**
     * fix166：离线严格提前 1 句预取。当前句若已经占用宿主对象，则不并发提交；
     * 只有当下一句仍是离线直通且未命中缓存、未处在泛化对话延迟绑定候选时才预取。
     */
    private static boolean canPrefetchOfflineNext(int nextIdx, int total, SegmentPrep fp, Context ctx,
                                                  long cacheGeneration, boolean alreadyPrefetched) {
        if (fp == null || fp.plan == null) return false;
        boolean cached = fp.cacheKey != null && CloudPcmCache.contains(ctx, fp.cacheKey, cacheGeneration);
        return OfflinePrefetchPolicy.shouldPrefetchNext(nextIdx - 1, total,
                fp.useOfflineBridge, fp.allowPrefetch, isLateBindCandidate(ctx, fp.plan),
                alreadyPrefetched, cached, true,
                fp.plan.speaker != null, fp.plan.text);
    }

    private static void maybeSubmitOfflineNext(int idx, int total, List<SegmentPrep> preps,
                                               PrefetchHandle[] prefetches, Object riObj, HostParams host,
                                               Context ctx, int fallbackRate, long myEpoch,
                                               AtomicBoolean errored, AtomicBoolean clientStopped,
                                               long cacheGeneration) {
        int next = idx + 1;
        if (next >= total || next >= prefetches.length || prefetches[next] != null) return;
        if (errored.get() || clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch) return;
        SegmentPrep fp = preps.get(next);
        if (!canPrefetchOfflineNext(next, total, fp, ctx, cacheGeneration, false)) return;
        prefetches[next] = submitOfflinePrefetch(riObj, host, fp, fallbackRate, myEpoch, errored, clientStopped);
    }

    /**
     * fix166：离线宿主桥预取捕获。与在线 JS 预取一样只做“合成→PCM 缓冲”，
     * 不在后台线程里触碰客户端播放回调；宿主对象锁仍由 runHostInvocationWithSampleRate 串行化。
     */
    private static PrefetchHandle submitOfflinePrefetch(final Object riObj, final HostParams host,
                                                        final SegmentPrep prep, final int fallbackRate,
                                                        final long myEpoch, final AtomicBoolean errored,
                                                        final AtomicBoolean clientStopped) {
        final PrefetchHandle handle = new PrefetchHandle();
        handle.executor = OFFLINE_PREFETCH_POOL;
        final AtomicBoolean localAborted = new AtomicBoolean(false);
        handle.cancelHook.set(new Runnable() {
            @Override public void run() { localAborted.set(true); }
        });
        handle.future = submitPrefetchTask(OFFLINE_PREFETCH_POOL, new Callable<PrefetchResult>() {
            @Override
            public PrefetchResult call() {
                PrefetchResult res = new PrefetchResult();
                if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    res.error = "cancelled";
                    return res;
                }
                if (riObj == null || prep == null || prep.plan == null || prep.plan.speaker == null) {
                    res.error = "invalid";
                    return res;
                }
                final PcmCaptureBuffer bos = new PcmCaptureBuffer(MAX_CACHEABLE_PCM_BYTES);
                final AtomicBoolean overflow = new AtomicBoolean(false);
                final AtomicBoolean ok = new AtomicBoolean(false);
                final AtomicBoolean completed = new AtomicBoolean(false);
                final AtomicLong lastAudioMs = new AtomicLong(0L);
                final AtomicReference<String> errRef = new AtomicReference<>(null);
                // fix167：离线预取也走与实时路径相同的小米起播防咔哒（10ms 零静音 + 24ms 升余弦淡入），
                // 并统一按 fallbackRate 归一化，保证预取缓冲的样本率与淡入长度一致。
                final HostPcmNormalizer normalizer = new HostPcmNormalizer(fallbackRate);
                final OfflinePcmOnsetSmoother onsetSmoother = isXiaomiVoiceSpeaker(prep.plan.speaker)
                        ? new OfflinePcmOnsetSmoother(fallbackRate) : null;
                final Pcm16ChunkConsumer consumer = new Pcm16ChunkConsumer() {
                    @Override public void onPcm(byte[] pcm, int offset, int length) {
                        if (length <= 0) return;
                        if (onsetSmoother != null) {
                            byte[] lead = onsetSmoother.takeLeadInBytes();
                            if (lead != null && lead.length > 0 && !overflow.get()) {
                                if (!bos.append(lead, 0, lead.length)) {
                                    overflow.set(true);
                                    bos.discard();
                                    return;
                                }
                            }
                            byte[] faded = onsetSmoother.applyFadeIn(pcm, offset, length);
                            if (faded != null) {
                                pcm = faded;
                                offset = 0;
                                length = faded.length;
                            }
                        }
                        if (length > 0 && !overflow.get()) {
                            if (!bos.append(pcm, offset, length)) {
                                overflow.set(true);
                                bos.discard();
                            }
                        }
                    }
                };
                final SynthesisCallback memCb = new SynthesisCallback() {
                    @Override public int getMaxBufferSize() { return 8192; }
                    @Override public int start(int sampleRateInHz, int audioFormat, int channelCount) {
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                            return TextToSpeech.ERROR;
                        }
                        if (!normalizer.configure(sampleRateInHz, audioFormat, channelCount)) {
                            errRef.compareAndSet(null, "Unsupported offline PCM format: "
                                    + CloudAudioDecoder.describePcmEncoding(audioFormat) + " ch=" + channelCount);
                            return TextToSpeech.ERROR;
                        }
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public int audioAvailable(byte[] buffer, int offset, int length) {
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                            return TextToSpeech.ERROR;
                        }
                        if (length > 0) {
                            ok.set(true);
                            lastAudioMs.set(System.currentTimeMillis());
                            normalizer.push(buffer, offset, length, consumer);
                        }
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public int done() {
                        normalizer.finish(consumer);
                        if (localAborted.get() || PIPELINE_EPOCH.get() != myEpoch
                                || errored.get() || clientStopped.get()) return TextToSpeech.ERROR;
                        completed.set(true);
                        return TextToSpeech.SUCCESS;
                    }
                    @Override public void error() { errRef.compareAndSet(null, "Offline prefetch error"); }
                    @Override public void error(int errorCode) { errRef.compareAndSet(null, "Offline prefetch error " + errorCode); }
                    @Override public boolean hasStarted() { return ok.get(); }
                    @Override public boolean hasFinished() { return false; }
                };
                try {
                    invokeHostRpWithWatchdog(riObj, host, prep.plan.text, prep.plan.speaker,
                            prep.effSpeed, prep.effPitch, fallbackRate, prep.plan.isNarration,
                            memCb, myEpoch, clientStopped, localAborted, ok, lastAudioMs, errRef,
                            OFFLINE_HOST_FIRST_AUDIO_TIMEOUT_MS, OFFLINE_HOST_STALL_TIMEOUT_MS,
                            OFFLINE_HOST_TOTAL_TIMEOUT_MS, "离线预取");
                    String offError = errRef.get();
                    boolean current = isPrefetchResultCurrent(localAborted.get(), myEpoch, PIPELINE_EPOCH.get(),
                            errored.get(), clientStopped.get());
                    if (!current) {
                        bos.discard();
                        res.pcm = null;
                        res.error = "cancelled";
                    } else if (overflow.get()) {
                        res.pcm = null;
                        res.error = null;
                    } else if (ok.get() && isPrefetchAudioComplete(completed.get(), !isEmptyStr(offError), bos.size() > 0)) {
                        byte[] pcm = bos.toByteArray();
                        byte[] cachePcm = prepareHostPcmForCache(pcm);
                        if (cachePcm != null && cachePcm.length > 0) {
                            res.pcm = cachePcm;
                            // fix172：预取结果同时产出 MPC1 封装，后续落盘不再二次拷贝原始 PCM。
                            res.cacheWrapped = bos.toNativeWrapped(fallbackRate);
                            // 预取缓冲已按 fallbackRate 归一化（带小米起播淡入），不能再用源采样率
                            res.sampleRate = fallbackRate;
                        }
                    } else if (res.error == null) {
                        res.error = !isEmptyStr(offError) ? offError
                                : (!completed.get() ? "离线预取未正常完成" : "离线预取未返回音频");
                    }
                } catch (Throwable t) {
                    res.error = t.getMessage();
                } finally {
                    localAborted.set(true);
                }
                return res;
            }
        });
        return handle;
    }

    private static String executePlans(Object riObj, HostParams host, List<SegmentPlan> plans, final SynthesisCallback callback) {
        return executePlans(riObj, host, plans, callback, null, null);
    }

    private static String executePlans(Object riObj, HostParams host, List<SegmentPlan> plans, final SynthesisCallback callback,
                                       final DialogueContextTracker.StateSnapshot dctBefore,
                                       final DialogueContextTracker.StateSnapshot dctPlanned) {
        final long myEpoch = PIPELINE_EPOCH.get();
        final long cacheGenerationAtStart = CloudPcmCache.cacheGeneration();
        final int fallbackRate = host.sampleRate;
        final AtomicInteger activeRate = new AtomicInteger(0);
        final AtomicBoolean started = new AtomicBoolean(false);
        final AtomicBoolean errored = new AtomicBoolean(false);
        final AtomicBoolean clientStopped = new AtomicBoolean(false);
        final AtomicReference<String> errorMsg = new AtomicReference<>(null);
        final int total = plans.size();
        final boolean enablePrefetchCache = AudioPostProcessCallback.isCloudPrefetchCacheEnabled(host.ctx);

        final List<SegmentPrep> preps = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            preps.add(new SegmentPrep(host.ctx, plans.get(i), i > 0 ? plans.get(i - 1) : null, (i + 1 < total) ? plans.get(i + 1) : null, host, fallbackRate, enablePrefetchCache));
        }

        final PrefetchHandle[] prefetches = new PrefetchHandle[total];
        for (SegmentPrep sp : preps) {
            if (sp.useCloud && sp.plan.engine != null) {
                CloudAiTtsEngine.warmupConnectionAsync(sp.plan.engine);
                break;
            }
        }

        try {
            for (int idx = 0; idx < total; idx++) {
                if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                    break;
                }

                // fix136：合成前最后查一次本地 AI 归因缓存；首段合成耗时给后台滑窗留出了返回窗口
                if (isLateBindCandidate(host.ctx, preps.get(idx).plan)) {
                    SegmentPlan upgraded = tryLateBindPlan(host, plans, idx);
                    if (upgraded != null) {
                        if (prefetches[idx] != null) {
                            try { prefetches[idx].cancelAll(); } catch (Throwable ignored) {}
                            prefetches[idx] = null;
                        }
                        plans.set(idx, upgraded);
                        SegmentPlan prevP = idx > 0 ? plans.get(idx - 1) : null;
                        SegmentPlan nextP = (idx + 1 < total) ? plans.get(idx + 1) : null;
                        preps.set(idx, new SegmentPrep(host.ctx, upgraded, prevP, nextP, host, fallbackRate, enablePrefetchCache));
                    }
                }

                SegmentPlan rolePlan = preps.get(idx).plan;
                if (rolePlan != null && !rolePlan.isNarration && !strEmpty(rolePlan.roleName)
                        && !isGenericRoleLabel(rolePlan.roleName)) {
                    SlidingWindowSpeakerCache.notePlayedRole();
                }

                if (enablePrefetchCache) {
                    SegmentPrep curPrepCheck = preps.get(idx);
                    boolean curUsesRiObj = !curPrepCheck.useCloud && !curPrepCheck.useDirectBuiltIn;
                    int prefetchAhead = PREFETCH_AHEAD;
                    int probeEnd = Math.min(total - 1, idx + PREFETCH_AHEAD + 1);
                    for (int pj = idx + 1; pj <= probeEnd; pj++) {
                        SegmentPrep pProbe = preps.get(pj);
                        if (pProbe.useCloud && pProbe.plan != null && pProbe.plan.engine != null) {
                            EngineHealthMonitor.Status st = EngineHealthMonitor.getStatus(pProbe.plan.engine.code);
                            if (st != null && st.lastLatencyMs >= 5000L) {
                                prefetchAhead = PREFETCH_AHEAD + 1;
                                break;
                            }
                        }
                    }
                    int limit = Math.min(total - 1, idx + prefetchAhead);
                    for (int j = idx + 1; j <= limit; j++) {
                        if (prefetches[j] != null) continue;
                        SegmentPrep fp = preps.get(j);
                        // fix136：可能被 AI 延迟升级的泛化对话不提前发请求，避免音色变更后白耗一次在线配额
                        if (isLateBindCandidate(host.ctx, fp.plan)) continue;
                        if ((fp.useCloud || fp.useDirectBuiltIn) && fp.allowPrefetch) {
                            if (fp.cacheKey == null || !CloudPcmCache.contains(host.ctx, fp.cacheKey, cacheGenerationAtStart)) {
                                prefetches[j] = submitPrefetch(host.ctx, fp, fallbackRate, myEpoch, errored, clientStopped);
                            }
                        } else if (!curUsesRiObj && fp.useOnlineJs && fp.allowPrefetch
                                && fp.plan.text != null && fp.plan.text.length() <= 180) {
                            String jsHkPre = jsHealthKey(fp.plan.engine, fp.plan.speaker);
                            if (!EngineHealthMonitor.isCircuitOpen(jsHkPre)
                                    && (fp.cacheKey == null || !CloudPcmCache.contains(host.ctx, fp.cacheKey, cacheGenerationAtStart))) {
                                prefetches[j] = submitOnlineJsPrefetch(riObj, host, fp, fallbackRate, myEpoch, errored, clientStopped);
                            }
                        } else if (!curUsesRiObj && j == idx + 1 && canPrefetchOfflineNext(j, total, fp, host.ctx,
                                cacheGenerationAtStart, false)) {
                            // fix166：当前段不走宿主对象时，可安全提前 1 句离线预取
                            prefetches[j] = submitOfflinePrefetch(riObj, host, fp, fallbackRate, myEpoch, errored, clientStopped);
                        }
                    }
                }

                final boolean isLast = (idx == total - 1);
                final SegmentPrep prep = preps.get(idx);
                final SegmentPlan plan = prep.plan;
                final long segStartMs = System.currentTimeMillis();
                final ContextProsodyAnalyzer.EmotionProfile emo = prep.emo;
                final String spkDisplayName = prep.spkDisplayName;
                final float effSpeed = prep.effSpeed;
                final float effPitch = prep.effPitch;
                final int extraPauseMs = prep.extraPauseMs;
                final boolean useCloud = prep.useCloud;
                final boolean useDirectBuiltIn = prep.useDirectBuiltIn;

                if (!useCloud && !useDirectBuiltIn) {
                    if (prep.isBlankSpeak) {
                        if (started.get() || isLast) {
                            int bRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                            if (started.compareAndSet(false, true)) {
                                activeRate.set(bRate);
                                if (callback.start(bRate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                                    clientStopped.set(true);
                                    break;
                                }
                            }
                            writeSilencePause(callback, bRate, 120, myEpoch, errored, clientStopped);
                            if (isLast && started.get() && !errored.get() && !clientStopped.get()) {
                                completeCallbackSafely(callback, clientStopped, errored, null);
                            }
                        }
                        continue;
                    }
                    if (plan.speaker == null) {
                        String msg = "分段缺少可用音色（" + (plan.roleName != null ? plan.roleName : "未知角色") + "）";
                        TtsDiagnostics.record(plan.modeLabel, plan.text, plan.diagRoleLabel, "-", 0L, false, msg);
                        if (errored.compareAndSet(false, true)) {
                            errorMsg.compareAndSet(null, msg);
                            callback.error(TextToSpeech.ERROR_SYNTHESIS);
                        }
                        break;
                    }
                    if (plan.speaker != null) {
                        String offLabel = plan.diagRoleLabel + " → " + plan.speaker.name;
                        String offEng = plan.engine != null ? plan.engine.name : "离线";
                        if (callback instanceof AudioPostProcessCallback) {
                            AudioPostProcessCallback apc = (AudioPostProcessCallback) callback;
                            apc.setVolumeScale(resolveVolumeScale(host, plan.speaker));
                            apc.setActiveSpeakerKey(buildSpeakerGainKey(plan.engine, plan.speaker));
                        }
                        CloudPcmCache.NativeEntry offEntry = (enablePrefetchCache && prep.cacheKey != null)
                                ? CloudPcmCache.getNative(host.ctx, prep.cacheKey, cacheGenerationAtStart) : null;
                        byte[] offCached = offEntry != null ? offEntry.pcm : null;
                        int offRate = offEntry != null ? offEntry.sampleRate : fallbackRate;
                        boolean offFromPrefetch = false;
                        if (enablePrefetchCache && prep.cacheKey != null && (offCached == null || offCached.length == 0)) {
                            TtsDiagnostics.incCacheMiss();
                        }
                        if ((offCached == null || offCached.length == 0) && prefetches[idx] != null) {
                            try {
                                long pfWaitMs = prep.useOfflineBridge ? 45_000L : 10_000L;
                                PrefetchResult pr = prefetches[idx].future.get(pfWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                                if (pr != null && pr.pcm != null && pr.pcm.length > 0) {
                                    offCached = pr.pcm;
                                    offRate = (pr.sampleRate >= 8000 && pr.sampleRate <= 96000) ? pr.sampleRate : fallbackRate;
                                    offFromPrefetch = true;
                                    if (prep.cacheKey != null) {
                                        if (pr.cacheWrapped != null) {
                                            CloudPcmCache.putWrappedNativeAsync(host.ctx, prep.cacheKey,
                                                    pr.cacheWrapped, cacheGenerationAtStart);
                                        } else {
                                            CloudPcmCache.putNativeAsync(host.ctx, prep.cacheKey, offRate, offCached, cacheGenerationAtStart);
                                        }
                                    }
                                }
                            } catch (java.util.concurrent.TimeoutException te) {
                                prefetches[idx].cancelAll();
                            } catch (Throwable ignored) {}
                        }
                        if (offCached != null && offCached.length > 0) {
                            if (!offFromPrefetch) TtsDiagnostics.incCacheHit();
                            if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) break;
                            if (started.compareAndSet(false, true)) {
                                int targetStartRate = resolveUpwardTargetRate(offRate, fallbackRate, total > 1);
                                if (targetStartRate != offRate) {
                                    offCached = CloudAudioDecoder.resamplePcm16Mono(offCached, offRate, targetStartRate);
                                    offRate = targetStartRate;
                                }
                                activeRate.set(targetStartRate);
                                int ret = callback.start(targetStartRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                                if (ret != TextToSpeech.SUCCESS) {
                                    clientStopped.set(true);
                                    break;
                                }
                            } else if (activeRate.get() > 0 && offRate != activeRate.get()) {
                                offCached = CloudAudioDecoder.resamplePcm16Mono(offCached, offRate, activeRate.get());
                            }
                            int playRate = activeRate.get() > 0 ? activeRate.get() : offRate;
                            // fix166：当前句直接从缓存/预取播放时，立刻为下一句排严格 1 句离线预取
                            maybeSubmitOfflineNext(idx, total, preps, prefetches, riObj, host, host.ctx,
                                    fallbackRate, myEpoch, errored, clientStopped, cacheGenerationAtStart);
                            writePcmChunked(callback, offCached, 0, offCached.length, myEpoch, errored, clientStopped, null, null);
                            if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) break;
                            if (extraPauseMs > 0) {
                                writeSilencePause(callback, playRate, extraPauseMs, myEpoch, errored, clientStopped);
                            }
                            if (isLast && started.get() && !errored.get() && !clientStopped.get()) {
                                completeCallbackSafely(callback, clientStopped, errored, null);
                            }
                            long playMs = System.currentTimeMillis() - segStartMs;
                            TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, offLabel, offEng, 0L, true,
                                    (offFromPrefetch ? "并发预取命中(在线JS) · 播 "
                                            : (prep.useOfflineBridge ? "命中本地缓存(离线直通) · 播 " : "命中本地缓存(在线JS) · 播 "))
                                            + String.format(java.util.Locale.US, "%.1fs", playMs / 1000.0),
                                    0L, offCached.length, false, 0L, "NONE", "OK", "缓存命中");
                            continue;
                        }
                        String jsHk = prep.useOnlineJs ? jsHealthKey(plan.engine, plan.speaker) : null;
                        String offErr;
                        long[] offTiming = null;
                        boolean jsRequestAllowed = !prep.useOnlineJs
                                || (jsHk != null && EngineHealthMonitor.tryAcquireRequest(jsHk));
                        if (prep.useOnlineJs && !jsRequestAllowed) {
                            offErr = jsHk + " 熔断冷却中";
                        } else {
                            long timeoutMs = prep.useOnlineJs ? resolveHostJsTimeoutMs(plan.engine, plan.speaker) : 0L;
                            offTiming = new long[] {-1L, -1L};
                            offErr = runFallbackSegment(riObj, host, plan.text, plan.speaker, effSpeed, effPitch,
                                    fallbackRate, activeRate, callback, started, clientStopped, myEpoch, isLast, extraPauseMs, plan.isNarration,
                                    enablePrefetchCache ? prep.cacheKey : null, timeoutMs, cacheGenerationAtStart, offTiming);
                            // fix171：真机连续多次在章节标题首句出现“completed without audio”，此时尚未输出 PCM，
                            // 间隔 200ms 重试同一音色一次即可恢复，避免直接报错或降级。
                            if (offErr != null && prep.useOfflineBridge && !started.get() && !clientStopped.get()
                                    && isOfflineNoAudioFailure(offErr)) {
                                try { Thread.sleep(200L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                                if (PIPELINE_EPOCH.get() == myEpoch && !clientStopped.get()) {
                                    long[] retryTiming = new long[] {-1L, -1L};
                                    offErr = runFallbackSegment(riObj, host, plan.text, plan.speaker, effSpeed, effPitch,
                                            fallbackRate, activeRate, callback, started, clientStopped, myEpoch, isLast, extraPauseMs, plan.isNarration,
                                            enablePrefetchCache ? prep.cacheKey : null, timeoutMs, cacheGenerationAtStart, retryTiming);
                                    if (offErr == null) offTiming = retryTiming;
                                }
                            }
                        }
                        long offMs = System.currentTimeMillis() - segStartMs;
                        if (offErr == null) {
                            if (prep.useOnlineJs && jsHk != null) {
                                EngineHealthMonitor.recordSuccess(jsHk, offMs);
                            }
                            String offTag = prep.useOnlineJs
                                    ? (prep.cacheKey != null ? "在线JS直通(已写入缓存)" : "在线JS直通")
                                    : (prep.useOfflineBridge
                                        ? (prep.cacheKey != null ? "离线直通(已写入缓存)" : "离线直通")
                                        : "离线混排直通");
                            long offFirstMs = offTiming != null ? offTiming[0] : -1L;
                            String offTransport = prep.useOnlineJs ? "在线JS"
                                    : (prep.useOfflineBridge ? "离线直通" : "离线混排");
                            TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, offLabel, offEng, offMs, true,
                                    offTag, offFirstMs, -1L, false, -1L, "NONE", "OK", offTransport);
                            // fix166：当前句合成完成、宿主锁已释放，趁客户端还在播当前句立刻预取下一句
                            maybeSubmitOfflineNext(idx, total, preps, prefetches, riObj, host, host.ctx,
                                    fallbackRate, myEpoch, errored, clientStopped, cacheGenerationAtStart);
                            continue;
                        }
                        if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) {
                            if (prep.useOnlineJs && jsHk != null && jsRequestAllowed) {
                                EngineHealthMonitor.releaseProbe(jsHk);
                            }
                            break;
                        }
                        if (prep.useOnlineJs && jsHk != null && jsRequestAllowed) {
                            EngineHealthMonitor.recordFailure(jsHk, offErr);
                        }
                        if (PIPELINE_EPOCH.get() == myEpoch && !clientStopped.get()
                                && AudioPostProcessCallback.isAutoFallbackEnabled(host.ctx)
                                && !AudioPostProcessCallback.isVoiceLockOnFailure(host.ctx)) {
                            List<Speaker> fbList = findFallbackCandidates(host.ctx, plan.speaker, plan.engine, host.narrators, plan.roleName);
                            StringBuilder fbErrAll = new StringBuilder();
                            boolean fbOk = false;
                            for (Speaker fbSpeaker : fbList) {
                                if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) break;
                                Engine fbCandEng = resolveEngine(fbSpeaker);
                                long fbTimeoutMs = isOnlineJsEngine(fbCandEng, fbSpeaker) ? resolveHostJsTimeoutMs(fbCandEng, fbSpeaker) : 0L;
                                String fbErr = runFallbackSegment(riObj, host, plan.text, fbSpeaker, effSpeed, effPitch,
                                        fallbackRate, activeRate, callback, started, clientStopped, myEpoch, isLast, extraPauseMs, plan.isNarration,
                                        null, fbTimeoutMs, cacheGenerationAtStart, null);
                                if (fbErr == null && !clientStopped.get()) {
                                    TtsDiagnostics.incFallbackOffline();
                                    TtsDiagnostics.record(plan.modeLabel, plan.text, offLabel,
                                            offEng + " ↳ " + fbSpeaker.name,
                                            System.currentTimeMillis() - segStartMs, true,
                                            "混排直通失败(" + safeMsg(offErr) + ")，已无缝降级至【" + fbSpeaker.name + "】");
                                    fbOk = true;
                                    break;
                                }
                                if (fbErrAll.length() > 0) fbErrAll.append("; ");
                                fbErrAll.append("降级【").append(fbSpeaker.name).append("】失败: ").append(safeMsg(fbErr));
                            }
                            if (fbOk) {
                                maybeSubmitOfflineNext(idx, total, preps, prefetches, riObj, host, host.ctx,
                                        fallbackRate, myEpoch, errored, clientStopped, cacheGenerationAtStart);
                                continue;
                            }
                            if (fbErrAll.length() > 0) {
                                offErr = safeMsg(offErr) + " / " + fbErrAll.toString();
                            }
                        }
                        long offFirstMs = offTiming != null ? offTiming[0] : -1L;
                        String failTransport = prep.useOnlineJs ? "在线JS"
                                : (prep.useOfflineBridge ? "离线直通" : "离线混排");
                        TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, offLabel, offEng, offMs, false,
                                offErr, offFirstMs, -1L, false, -1L,
                                offFirstMs >= 0L ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM", "ERROR", failTransport);
                        if (errored.compareAndSet(false, true)) {
                            errorMsg.set(offErr);
                            callback.error(TextToSpeech.ERROR_SYNTHESIS);
                        }
                        break;
                    }
                    continue;
                }

                String engineLabel = useDirectBuiltIn ? directBuiltInLabel(plan.engine, plan.speaker) : (plan.engine != null ? plan.engine.name : "CloudAI");
                String roleSpkLabel = plan.diagRoleLabel + " → " + (!isEmptyStr(spkDisplayName) ? spkDisplayName : "-");

                // 1. 检查本地 LRU PCM 缓存或后台并发预取结果
                byte[] readyPcm = null;
                int readyRate = fallbackRate;
                String hitTag = null;
                String prefetchErr = null;
                long prefetchWaitMs = -1L;
                boolean skipForegroundRetry = false;
                if (enablePrefetchCache && !prep.isBlankSpeak) {
                    if (prep.cacheKey != null) {
                        CloudPcmCache.NativeEntry cachedEntry = CloudPcmCache.getNative(host.ctx, prep.cacheKey, cacheGenerationAtStart);
                        if (cachedEntry != null && cachedEntry.pcm != null && cachedEntry.pcm.length > 0) {
                            readyPcm = cachedEntry.pcm;
                            readyRate = cachedEntry.sampleRate;
                            hitTag = "命中本地缓存";
                            TtsDiagnostics.incCacheHit();
                        } else {
                            TtsDiagnostics.incCacheMiss();
                        }
                    }
                    if (readyPcm == null && prefetches[idx] != null) {
                        long pfWaitStart = System.currentTimeMillis();
                        try {
                            PrefetchResult pr = prefetches[idx].future.get(10_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                            prefetchWaitMs = System.currentTimeMillis() - pfWaitStart;
                            if (pr != null && pr.pcm != null && pr.pcm.length > 0) {
                                readyPcm = pr.pcm;
                                readyRate = (pr.sampleRate >= 8000 && pr.sampleRate <= 96000) ? pr.sampleRate : fallbackRate;
                                hitTag = "并发预取命中";
                                if (prep.cacheKey != null) {
                                    if (pr.cacheWrapped != null) {
                                        CloudPcmCache.putWrappedNativeAsync(host.ctx, prep.cacheKey,
                                                pr.cacheWrapped, cacheGenerationAtStart);
                                    } else {
                                        CloudPcmCache.putNativeAsync(host.ctx, prep.cacheKey, readyRate, readyPcm, cacheGenerationAtStart);
                                    }
                                }
                            } else if (pr != null) {
                                prefetchErr = pr.error;
                                if (prefetchErr != null && !"cancelled".equals(prefetchErr)
                                        && !"prefetch capacity reached".equals(prefetchErr)) {
                                    skipForegroundRetry = true;
                                }
                            }
                        } catch (java.util.concurrent.TimeoutException te) {
                            prefetches[idx].cancelAll();
                            prefetchErr = "预取超时 (10s)";
                            skipForegroundRetry = true;
                        } catch (Throwable pt) {
                            prefetchErr = pt.getMessage();
                        }
                    }
                }

                if (callback instanceof AudioPostProcessCallback) {
                    AudioPostProcessCallback apc = (AudioPostProcessCallback) callback;
                    apc.setVolumeScale(resolveVolumeScale(host, plan.speaker));
                    apc.setActiveSpeakerKey(buildSpeakerGainKey(plan.engine, plan.speaker));
                }
                if (readyPcm != null && readyPcm.length > 0) {
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) break;
                    if (started.compareAndSet(false, true)) {
                        int targetStartRate = resolveUpwardTargetRate(readyRate, fallbackRate, total > 1);
                        if (targetStartRate != readyRate) {
                            readyPcm = CloudAudioDecoder.resamplePcm16Mono(readyPcm, readyRate, targetStartRate);
                            readyRate = targetStartRate;
                        }
                        activeRate.set(targetStartRate);
                        int ret = callback.start(targetStartRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                        if (ret != TextToSpeech.SUCCESS) {
                            clientStopped.set(true);
                            break;
                        }
                    } else if (activeRate.get() > 0 && readyRate != activeRate.get()) {
                        readyPcm = CloudAudioDecoder.resamplePcm16Mono(readyPcm, readyRate, activeRate.get());
                    }
                    int playRate = activeRate.get() > 0 ? activeRate.get() : readyRate;
                    writePcmChunked(callback, readyPcm, 0, readyPcm.length, myEpoch, errored, clientStopped, null, null);
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) break;
                    if (extraPauseMs > 0) {
                        writeSilencePause(callback, playRate, extraPauseMs, myEpoch, errored, clientStopped);
                    }
                    if (isLast && started.get() && !errored.get() && !clientStopped.get()) {
                        completeCallbackSafely(callback, clientStopped, errored, null);
                    }
                    long totalMs = System.currentTimeMillis() - segStartMs;
                    long waitMs = "命中本地缓存".equals(hitTag) ? 0L : Math.max(0L, prefetchWaitMs);
                    String note = hitTag + " · 播 " + String.format(java.util.Locale.US, "%.1fs", totalMs / 1000.0)
                            + ("平稳".equals(emo.label) ? "" : (" · 情绪:" + emo.label))
                            + (extraPauseMs > 0 ? (" · 停顿 +" + extraPauseMs + "ms") : "");
                    String hitTransport = "命中本地缓存".equals(hitTag) ? "缓存命中"
                            : (useDirectBuiltIn ? "内置直连" : "云端");
                    TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, roleSpkLabel, engineLabel, waitMs, true, note,
                            waitMs, readyPcm.length, false, "命中本地缓存".equals(hitTag) ? 0L : waitMs, "NONE", "OK", hitTransport);
                    continue;
                }

                // 2. 未命中缓存（通常是第 0 段或预取未开启）：边合成边流式输出，并顺手写入缓存
                final CloudAiTtsEngine ttsEngine = useDirectBuiltIn ? null : new CloudAiTtsEngine(host.ctx, plan.engine, plan.speaker);
                final DirectBuiltInTtsClient directClient = useDirectBuiltIn ? createDirectBuiltInClient(plan.engine, plan.speaker) : null;
                if (ttsEngine != null) {
                    ttsEngine.applyContextEmotionHint(emo.styleHint, emo.instructionHint);
                    ACTIVE_ENGINES.add(ttsEngine);
                }
                if (directClient != null) ACTIVE_DIRECT_CLIENTS.add(directClient);

                final AtomicBoolean segAudioWritten = new AtomicBoolean(false);
                final AtomicBoolean segFailed = new AtomicBoolean(false);
                final AtomicBoolean segTerminal = new AtomicBoolean(false);
                final AtomicReference<String> segErrMsg = new AtomicReference<>(prefetchErr);
                final ByteArrayOutputStream cacheTee = (enablePrefetchCache && prep.cacheKey != null)
                        ? new ByteArrayOutputStream(32768) : null;
                final AtomicBoolean cacheOverflow = new AtomicBoolean(false);

                try {
                    if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get()) {
                        break;
                    }
                    if (skipForegroundRetry) {
                        segFailed.set(true);
                        segErrMsg.compareAndSet(null, prefetchErr != null ? prefetchErr : "预取失败");
                    } else if (prefetches[idx] == null || readyPcm == null) {
                        final int[] segRateRef = { activeRate.get() > 0 ? activeRate.get() : fallbackRate };
                        CloudAiTtsEngine.DirectSink sink = new CloudAiTtsEngine.DirectSink() {
                            @Override
                            public int getTargetSampleRate(int detectedRate) {
                                if (started.get() && activeRate.get() > 0) {
                                    return activeRate.get();
                                }
                                return resolveUpwardTargetRate(detectedRate, fallbackRate, total > 1);
                            }

                            @Override
                            public void onStart(int sampleRate) {
                                if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get() || segTerminal.get()) return;
                                int resolved = (sampleRate >= 8000 && sampleRate <= 96000) ? sampleRate : fallbackRate;
                                segRateRef[0] = resolved;
                                if (started.compareAndSet(false, true)) {
                                    activeRate.set(resolved);
                                    int ret = callback.start(resolved, AudioFormat.ENCODING_PCM_16BIT, 1);
                                    if (ret != TextToSpeech.SUCCESS) {
                                        clientStopped.set(true);
                                        if (ttsEngine != null) ttsEngine.cancelWithoutReset();
                                        if (directClient != null) directClient.cancel();
                                    }
                                }
                            }

                            @Override
                            public void onPcmAvailable(byte[] pcm, int offset, int length) {
                                if (PIPELINE_EPOCH.get() != myEpoch || errored.get() || clientStopped.get() || segTerminal.get()) return;
                                if (!started.get()) {
                                    onStart(segRateRef[0]);
                                    if (clientStopped.get()) return;
                                }
                                if (length > 0) {
                                    segAudioWritten.set(true);
                                    if (cacheTee != null && !cacheOverflow.get()) {
                                        if (cacheTee.size() + length <= MAX_CACHEABLE_PCM_BYTES) {
                                            cacheTee.write(pcm, offset, length);
                                        } else {
                                            cacheOverflow.set(true);
                                        }
                                    }
                                }
                                writePcmChunked(callback, pcm, offset, length, myEpoch, errored, clientStopped, ttsEngine, directClient);
                            }

                            @Override
                            public void onDone() {
                                if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()
                                        || !segTerminal.compareAndSet(false, true)) return;
                                if (!segAudioWritten.get()) {
                                    segFailed.set(true);
                                    segErrMsg.compareAndSet(null, "Cloud TTS returned empty audio");
                                    return;
                                }
                                int playRate = activeRate.get() > 0 ? activeRate.get() : segRateRef[0];
                                if (!cacheOverflow.get() && cacheTee != null && cacheTee.size() > 0 && prep.cacheKey != null) {
                                    CloudPcmCache.putNativeAsync(host.ctx, prep.cacheKey, playRate, cacheTee.toByteArray(), cacheGenerationAtStart);
                                }
                                if (extraPauseMs > 0) {
                                    writeSilencePause(callback, playRate, extraPauseMs, myEpoch, errored, clientStopped);
                                }
                                if (isLast && started.get() && !errored.get() && !clientStopped.get()) {
                                    completeCallbackSafely(callback, clientStopped, segFailed, segErrMsg);
                                }
                            }

                            @Override
                            public void onError(String message) {
                                if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()
                                        || !segTerminal.compareAndSet(false, true)) return;
                                segFailed.set(true);
                                segErrMsg.set(message != null ? message : "Cloud TTS Error");
                            }
                        };
                        if (prep.isBlankSpeak) {
                            int bRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                            sink.onStart(bRate);
                            writeSilencePause(callback, bRate, 120, myEpoch, errored, clientStopped);
                            segAudioWritten.set(true);
                            sink.onDone();
                        } else {
                            final java.util.concurrent.ScheduledFuture<?>[] firstPcmWd = new java.util.concurrent.ScheduledFuture<?>[1];
                            final CloudAiTtsEngine wdEngine = ttsEngine;
                            final DirectBuiltInTtsClient wdClient = directClient;
                            if (AudioPostProcessCallback.isAutoFallbackEnabled(host.ctx)) {
                                firstPcmWd[0] = FIRST_PCM_WATCHDOG.schedule(() -> {
                                    if (PIPELINE_EPOCH.get() == myEpoch
                                            && !clientStopped.get()
                                            && !errored.get()
                                            && !segAudioWritten.get()
                                            && segTerminal.compareAndSet(false, true)) {
                                        segFailed.set(true);
                                        segErrMsg.set("首包超时(>45s)");
                                        try {
                                            if (wdEngine != null) wdEngine.cancelWithoutReset();
                                            if (wdClient != null) wdClient.cancel();
                                        } catch (Throwable ignored) {}
                                    }
                                }, FIRST_PCM_FALLBACK_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
                            }
                            try {
                                if (directClient != null) {
                                    directClient.synthesizeToSink(host.ctx, plan.speaker, prep.cloudSpeed, prep.cloudPitch, prep.clientVolume, plan.text, sink);
                                } else {
                                    ttsEngine.synthesizeToSink(prep.cloudSpeed, prep.cloudPitch, plan.text, sink);
                                }
                            } finally {
                                if (firstPcmWd[0] != null) {
                                    firstPcmWd[0].cancel(false);
                                }
                            }
                        }
                    }
                } finally {
                    if (ttsEngine != null) ACTIVE_ENGINES.remove(ttsEngine);
                    if (directClient != null) ACTIVE_DIRECT_CLIENTS.remove(directClient);
                }

                long elapsed = System.currentTimeMillis() - segStartMs;
                CloudAiTtsEngine.StreamMetrics m = (ttsEngine != null) ? ttsEngine.lastMetrics : null;
                long mFirst = m != null ? m.firstPcmMs : -1L;
                long mBytes = (m != null && m.pcmBytes > 0L) ? m.pcmBytes : (cacheTee != null ? cacheTee.size() : -1L);
                boolean mKeySwitched = m != null && m.keySwitched;
                if (!segFailed.get() && !clientStopped.get() && !errored.get() && segAudioWritten.get()) {
                    String prosodyTag = String.format(java.util.Locale.US, "语速=%.1f→%.2fx 音高=%.1f 音量=%.1f 增益=%.2f sr=%d",
                            host.speed, CloudAiTtsEngine.normalizeHttpSpeed(prep.cloudSpeed), prep.cloudPitch, host.volume,
                            resolveVolumeScale(host, plan.speaker), activeRate.get() > 0 ? activeRate.get() : fallbackRate);
                    String okNote = ("平稳".equals(emo.label) ? "" : ("情绪:" + emo.label + " · "))
                            + (extraPauseMs > 0 ? ("停顿 +" + extraPauseMs + "ms · ") : "")
                            + prosodyTag;
                    TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, roleSpkLabel, engineLabel, elapsed, true,
                            okNote, mFirst, mBytes, mKeySwitched, prefetchWaitMs, "NONE", "OK",
                            useDirectBuiltIn ? "内置直连" : "云端");
                    continue;
                }

                if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) {
                    break;
                }

                // 主引擎失败且尚未写入音频：尝试自动无缝降级到本地离线/备用健康音色
                boolean recovered = false;
                String fallbackNote = "";
                if (!segAudioWritten.get() && AudioPostProcessCallback.isAutoFallbackEnabled(host.ctx)
                        && !AudioPostProcessCallback.isVoiceLockOnFailure(host.ctx)) {
                    List<Speaker> fbList = findFallbackCandidates(host.ctx, plan.speaker, plan.engine, host.narrators, plan.roleName);
                    StringBuilder fbErrAll = new StringBuilder();
                    for (Speaker fbSpeaker : fbList) {
                        if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) break;
                        Engine fbCandEng = resolveEngine(fbSpeaker);
                        long fbTimeoutMs = isOnlineJsEngine(fbCandEng, fbSpeaker) ? resolveHostJsTimeoutMs(fbCandEng, fbSpeaker) : 0L;
                        String fbErr = runFallbackSegment(riObj, host, plan.text, fbSpeaker, effSpeed, effPitch,
                                fallbackRate, activeRate, callback, started, clientStopped, myEpoch, isLast, extraPauseMs, plan.isNarration,
                                null, fbTimeoutMs, cacheGenerationAtStart, null);
                        if (fbErr == null && !clientStopped.get()) {
                            recovered = true;
                            TtsDiagnostics.incFallbackOffline();
                            fallbackNote = "主引擎失败(" + safeMsg(segErrMsg.get()) + ")，已无缝降级至【" + fbSpeaker.name + "】";
                            TtsDiagnostics.record(plan.modeLabel, plan.text, roleSpkLabel,
                                    engineLabel + " ↳ " + fbSpeaker.name,
                                    System.currentTimeMillis() - segStartMs, true, fallbackNote);
                            break;
                        }
                        if (fbErrAll.length() > 0) fbErrAll.append("; ");
                        fbErrAll.append("降级【").append(fbSpeaker.name).append("】亦失败: ").append(safeMsg(fbErr));
                    }
                    if (!recovered && fbErrAll.length() > 0) {
                        fallbackNote = fbErrAll.toString();
                    }
                }

                if (!recovered) {
                    String finalErr = segErrMsg.get() != null ? segErrMsg.get() : "Cloud TTS Error";
                    String fPhase = (m != null && !"NONE".equals(m.failPhase))
                            ? m.failPhase : (segAudioWritten.get() ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM");
                    String eReason = (m != null && !"OK".equals(m.endReason)) ? m.endReason : "ERROR";
                    TtsDiagnostics.recordDetailed(plan.modeLabel, plan.text, roleSpkLabel, engineLabel, elapsed, false,
                            !isEmptyStr(fallbackNote) ? fallbackNote : finalErr,
                            mFirst, mBytes, mKeySwitched, prefetchWaitMs, fPhase, eReason,
                            useDirectBuiltIn ? "内置直连" : "云端");
                    if (errored.compareAndSet(false, true)) {
                        errorMsg.set(finalErr);
                        callback.error(TextToSpeech.ERROR_NETWORK);
                    }
                    break;
                }
            }
        } finally {
            for (int k = 0; k < total; k++) {
                if (prefetches[k] != null && (prefetches[k].future == null || !prefetches[k].future.isDone())) {
                    prefetches[k].cancelAll();
                }
            }
            if (!started.get() && (errored.get() || clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch)) {
                DialogueContextTracker.rollbackIfUnchanged(dctBefore, dctPlanned);
            }
        }

        if (errored.get()) {
            return hostFacingError(errorMsg.get() != null ? errorMsg.get() : "Cloud TTS Error");
        }
        if (!clientStopped.get() && PIPELINE_EPOCH.get() == myEpoch) {
            if (!started.get()) {
                try {
                    int endRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                    int ret = callback.start(endRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                    if (ret == TextToSpeech.SUCCESS) {
                        activeRate.compareAndSet(0, endRate);
                        started.set(true);
                    } else {
                        clientStopped.set(true);
                        errored.set(true);
                        errorMsg.compareAndSet(null, "Host audio callback start rejected");
                    }
                } catch (RuntimeException e) {
                    clientStopped.set(true);
                    errored.set(true);
                    errorMsg.compareAndSet(null, "Host audio callback start exception: " + e.getClass().getSimpleName());
                }
            }
            boolean finished = false;
            try {
                finished = callback.hasFinished();
            } catch (RuntimeException e) {
                clientStopped.set(true);
                errored.set(true);
                errorMsg.compareAndSet(null, "Host audio callback hasFinished exception: " + e.getClass().getSimpleName());
            }
            if (started.get() && !finished && !errored.get()) {
                completeCallbackSafely(callback, clientStopped, errored, errorMsg);
            }
        }
        if (errored.get()) {
            return hostFacingError(errorMsg.get() != null ? errorMsg.get() : "Host audio callback completion failed");
        }
        return null;
    }

    static boolean isFallbackCloudComplete(boolean completed, boolean audioWritten, String error) {
        return completed && audioWritten && error == null;
    }

    /** fix171：宿主离线首次调用未吐任何 PCM 的可重试错误。 */
    static boolean isOfflineNoAudioFailure(String err) {
        return err != null && err.contains("completed without audio");
    }

    static boolean isOfflineFallbackComplete(boolean completed, boolean audioWritten, String error,
                                             boolean clientStopped, boolean epochCurrent) {
        return completed && audioWritten && error == null && !clientStopped && epochCurrent;
    }

    /**
     * fix154：宿主 TTSService 只要收到非 null 错误串就 Toast/通知（O5/v.b）。
     * 离线兜底/降级链路的内部失败已经写入诊断日志，不再把技术细节反复弹给用户。
     */
    static String hostFacingError(String err) {
        return hostFacingError(err, CallerProtocol.isSlaveMode());
    }

    static String hostFacingError(String err, boolean slave) {
        if (slave || isEmptyStr(err)) return null;
        String lower = err.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("offline fallback") || lower.contains("offline bridge")
                || err.contains("离线兜底") || err.contains("离线直通")
                || err.contains("降级【") || err.contains("降级失败")) {
            return null;
        }
        return err;
    }

    private static String safeMsg(String m) {
        if (isEmptyStr(m)) return "error";
        return m.length() > 48 ? m.substring(0, 48) + "…" : m;
    }

    interface Pcm16ChunkConsumer {
        void onPcm(byte[] pcm, int offset, int length);
    }

    static final class Pcm16ChunkAligner {
        private byte pendingByte;
        private boolean hasPendingByte;

        synchronized void push(byte[] pcm, int offset, int length, Pcm16ChunkConsumer consumer) {
            if (pcm == null || length <= 0 || consumer == null) return;
            byte[] input = pcm;
            int inputOffset = offset;
            int inputLength = length;
            if (hasPendingByte) {
                input = new byte[length + 1];
                input[0] = pendingByte;
                System.arraycopy(pcm, offset, input, 1, length);
                inputOffset = 0;
                inputLength = input.length;
                hasPendingByte = false;
            }
            int evenLength = inputLength & ~1;
            if ((inputLength & 1) != 0) {
                pendingByte = input[inputOffset + evenLength];
                hasPendingByte = true;
            }
            if (evenLength > 0) consumer.onPcm(input, inputOffset, evenLength);
        }

        synchronized void finish() {
            // A final unmatched byte is an incomplete PCM16 sample and is discarded.
            hasPendingByte = false;
            pendingByte = 0;
        }
    }

    static final class HostPcmNormalizer {
        private int targetRate;
        private int srcRate;
        private int srcChannels = 1;
        private int srcAudioFormat = AudioFormat.ENCODING_PCM_16BIT;
        private boolean formatSupported = true;
        private Pcm16Framer framer;
        private final Pcm16ChunkAligner monoAligner = new Pcm16ChunkAligner();
        private final byte[] frameCarry = new byte[16];
        private int frameCarryLen = 0;
        private long inputBytesTotal = 0L;
        private int maxAbsSample = 0;
        private long clippedSamples = 0L;

        HostPcmNormalizer(int targetRate) {
            this.targetRate = targetRate > 0 ? Math.max(8000, targetRate) : 0;
            this.srcRate = this.targetRate > 0 ? this.targetRate : 24000;
        }

        synchronized int getSrcRate() {
            return srcRate;
        }

        synchronized int getSrcAudioFormat() {
            return srcAudioFormat;
        }

        synchronized int getSrcChannels() {
            return srcChannels;
        }

        synchronized boolean isFormatSupported() {
            return formatSupported;
        }

        synchronized boolean configure(int sampleRateInHz, int audioFormat, int channelCount) {
            return configureWithTarget(sampleRateInHz, audioFormat, channelCount, targetRate);
        }

        synchronized boolean configureWithTarget(int sampleRateInHz, int audioFormat, int channelCount, int newTargetRate) {
            if (!CloudAudioDecoder.isSupportedPcmEncoding(audioFormat)
                    || (channelCount != 1 && channelCount != 2)) {
                formatSupported = false;
                frameCarryLen = 0;
                TtsDiagnostics.recordAudioFormatIssue("REJECTED", sampleRateInHz, audioFormat, channelCount,
                        "Unsupported PCM encoding or channelCount");
                return false;
            }
            int normalizedFormat = (audioFormat == AudioFormat.ENCODING_DEFAULT)
                    ? AudioFormat.ENCODING_PCM_16BIT : audioFormat;
            int resolvedRate = (sampleRateInHz >= 8000 && sampleRateInHz <= 96000)
                    ? sampleRateInHz : (newTargetRate > 0 ? newTargetRate : srcRate);
            int effTarget = newTargetRate > 0 ? Math.max(8000, newTargetRate) : 0;
            if (resolvedRate != srcRate || channelCount != srcChannels
                    || normalizedFormat != srcAudioFormat || effTarget != targetRate) {
                srcRate = resolvedRate;
                srcChannels = channelCount;
                srcAudioFormat = normalizedFormat;
                targetRate = effTarget;
                frameCarryLen = 0;
                monoAligner.finish();
                framer = (targetRate > 0 && srcRate != targetRate) ? new Pcm16Framer(srcRate, targetRate) : null;
            }
            formatSupported = true;
            if (srcAudioFormat != AudioFormat.ENCODING_PCM_16BIT || srcChannels != 1) {
                TtsDiagnostics.recordAudioFormatConversion(srcRate, srcAudioFormat, srcChannels, "HostPcmNormalizer");
            }
            return true;
        }

        private static boolean needsSoftLimitPcm16(byte[] pcm, int off, int len) {
            int end = off + (len & ~1);
            int hot = 0;
            for (int i = off; i < end; i += 2) {
                int s = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
                if (s > 29500 || s < -29500) {
                    if (++hot >= 4) return true;
                }
            }
            return false;
        }

        private static void applySoftLimitPcm16(byte[] pcm, int off, int len) {
            int end = off + (len & ~1);
            final int knee = 29500;
            final int head = 2300; // maps [29500..32768] smoothly into [29500..31800]
            for (int i = off; i < end; i += 2) {
                int s = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
                int abs = s == Short.MIN_VALUE ? 32768 : Math.abs(s);
                if (abs > knee) {
                    int excess = abs - knee;
                    int limited = knee + (excess * head) / (32768 - knee);
                    if (limited > 31800) limited = 31800;
                    int out = s < 0 ? -limited : limited;
                    pcm[i] = (byte) (out & 0xFF);
                    pcm[i + 1] = (byte) ((out >> 8) & 0xFF);
                }
            }
        }

        private void inspectPcm16(byte[] pcm, int off, int len) {
            int end = off + (len & ~1);
            for (int i = off; i < end; i += 2) {
                int s = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
                int abs = s == Short.MIN_VALUE ? 32768 : Math.abs(s);
                if (abs > maxAbsSample) maxAbsSample = abs;
                if (abs >= 32767) clippedSamples++;
            }
        }

        synchronized void push(byte[] pcm, int offset, int length, final Pcm16ChunkConsumer consumer) {
            if (!formatSupported || pcm == null || length <= 0 || consumer == null) return;
            if (offset < 0 || offset + length > pcm.length) return;
            inputBytesTotal += length;

            int bytesPerSample = CloudAudioDecoder.bytesPerSampleForEncoding(srcAudioFormat);
            int frameBytes = bytesPerSample * srcChannels;
            if (frameBytes <= 0) return;

            byte[] workBuf;
            int workOff;
            int workLen;
            if (frameCarryLen > 0) {
                int total = frameCarryLen + length;
                workBuf = new byte[total];
                System.arraycopy(frameCarry, 0, workBuf, 0, frameCarryLen);
                System.arraycopy(pcm, offset, workBuf, frameCarryLen, length);
                workOff = 0;
                workLen = total;
                frameCarryLen = 0;
            } else {
                workBuf = pcm;
                workOff = offset;
                workLen = length;
            }

            int usable = (workLen / frameBytes) * frameBytes;
            int rem = workLen - usable;
            if (rem > 0) {
                System.arraycopy(workBuf, workOff + usable, frameCarry, 0, rem);
                frameCarryLen = rem;
            }
            if (usable <= 0) return;

            byte[] monoPcm;
            int monoOff;
            int monoLen;
            if (srcAudioFormat == AudioFormat.ENCODING_PCM_16BIT && srcChannels == 1) {
                monoPcm = workBuf;
                monoOff = workOff;
                monoLen = usable;
            } else {
                monoPcm = CloudAudioDecoder.convertPcmToPcm16Mono(workBuf, workOff, usable, srcAudioFormat, srcChannels);
                monoOff = 0;
                monoLen = monoPcm.length;
            }
            if (monoLen <= 0) return;
            if (needsSoftLimitPcm16(monoPcm, monoOff, monoLen)) {
                byte[] safeBuf = new byte[monoLen];
                System.arraycopy(monoPcm, monoOff, safeBuf, 0, monoLen);
                applySoftLimitPcm16(safeBuf, 0, monoLen);
                monoPcm = safeBuf;
                monoOff = 0;
            }
            inspectPcm16(monoPcm, monoOff, monoLen);

            if (framer != null) {
                framer.push(monoPcm, monoOff, monoLen, new Pcm16Framer.Output() {
                    @Override public void onFirstChunk(int rate) {}
                    @Override public void onPcm(byte[] outPcm, int outOff, int outLen) {
                        if (outLen > 0) consumer.onPcm(outPcm, outOff, outLen);
                    }
                });
            } else {
                monoAligner.push(monoPcm, monoOff, monoLen, consumer);
            }
        }

        synchronized void finish(final Pcm16ChunkConsumer consumer) {
            if (framer != null && consumer != null && formatSupported) {
                framer.finish(new Pcm16Framer.Output() {
                    @Override public void onFirstChunk(int rate) {}
                    @Override public void onPcm(byte[] outPcm, int outOff, int outLen) {
                        if (outLen > 0) consumer.onPcm(outPcm, outOff, outLen);
                    }
                }, false);
            }
            if (inputBytesTotal > 0 && clippedSamples > 16) {
                TtsDiagnostics.recordPcmClipAnomaly(maxAbsSample, clippedSamples, srcRate);
            }
            monoAligner.finish();
            frameCarryLen = 0;
        }
    }

    static byte[] prepareHostPcmForCache(byte[] pcm) {
        if (pcm == null) return null;
        int evenLength = pcm.length & ~1;
        if (evenLength <= 0) return new byte[0];
        return evenLength == pcm.length ? pcm : java.util.Arrays.copyOf(pcm, evenLength);
    }

    static int resolveUpwardTargetRate(int detectedRate, int maxKnownPlanRate, boolean multiSegment) {
        int base = (detectedRate >= 8000 && detectedRate <= 96000) ? detectedRate : maxKnownPlanRate;
        if (base < 8000 || base > 96000) base = 24000;
        return (multiSegment && maxKnownPlanRate >= 8000 && maxKnownPlanRate <= 96000 && maxKnownPlanRate > base)
                ? maxKnownPlanRate : base;
    }

    static int alignedPcmChunkSize(int preferredMax, int remaining, int minimum) {
        if (remaining < 2) return 0;
        int max = Math.max(minimum, Math.min(8192, preferredMax));
        max &= ~1;
        if (max < 2) max = 2;
        return Math.min(max, remaining & ~1);
    }

    static boolean completeCallbackSafely(SynthesisCallback callback, AtomicBoolean clientStopped,
                                          AtomicBoolean failedFlag, java.util.concurrent.atomic.AtomicReference<String> errMsg) {
        if (callback == null) {
            if (clientStopped != null) clientStopped.set(true);
            if (failedFlag != null) failedFlag.set(true);
            if (errMsg != null) errMsg.compareAndSet(null, "Host audio callback is null");
            return false;
        }
        try {
            int ret = callback.done();
            if (ret != TextToSpeech.SUCCESS) {
                if (clientStopped != null) clientStopped.set(true);
                if (failedFlag != null) failedFlag.set(true);
                if (errMsg != null) errMsg.compareAndSet(null, "Host audio callback rejected completion");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            if (clientStopped != null) clientStopped.set(true);
            if (failedFlag != null) failedFlag.set(true);
            if (errMsg != null) {
                String msg = e.getMessage();
                errMsg.compareAndSet(null, "Host audio callback done exception: "
                        + (msg != null ? msg : e.getClass().getSimpleName()));
            }
            TtsDiagnostics.recordRuntimeWarning("DirectTtsPipeline",
                    "Host audio callback done threw " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static void writePcmChunked(SynthesisCallback callback, byte[] pcm, int offset, int length,
                                        long myEpoch, AtomicBoolean errored, AtomicBoolean clientStopped,
                                        CloudAiTtsEngine ttsEngine, DirectBuiltInTtsClient directClient) {
        int cbMax = callback.getMaxBufferSize();
        int maxBuf = alignedPcmChunkSize(cbMax > 0 ? cbMax : 4096, 8192, 2);
        int pos = offset;
        int end = offset + length;
        while (pos < end && PIPELINE_EPOCH.get() == myEpoch && !errored.get() && !clientStopped.get()) {
            int n = alignedPcmChunkSize(maxBuf, end - pos, 2);
            if (n <= 0) break;
            int ret = callback.audioAvailable(pcm, pos, n);
            if (ret != TextToSpeech.SUCCESS) {
                clientStopped.set(true);
                if (ttsEngine != null) ttsEngine.cancelWithoutReset();
                if (directClient != null) directClient.cancel();
                break;
            }
            pos += n;
        }
    }

    private static void writeSilencePause(SynthesisCallback callback, int sampleRate, int pauseMs,
                                          long myEpoch, AtomicBoolean errored, AtomicBoolean clientStopped) {
        if (pauseMs <= 0 || sampleRate <= 0) return;
        int totalBytes = ((sampleRate * pauseMs) / 1000) * 2;
        if (totalBytes <= 0) return;
        int maxChunk = alignedPcmChunkSize(callback.getMaxBufferSize(), totalBytes, 1024);
        if (maxChunk <= 0) return;
        byte[] silence = new byte[Math.min(maxChunk, totalBytes) & ~1];
        int rem = totalBytes;
        while (rem > 0 && PIPELINE_EPOCH.get() == myEpoch && !errored.get() && !clientStopped.get()) {
            int n = alignedPcmChunkSize(silence.length, rem, 2);
            if (n <= 0) break;
            int ret = callback.audioAvailable(silence, 0, n);
            if (ret != TextToSpeech.SUCCESS) {
                clientStopped.set(true);
                break;
            }
            rem -= n;
        }
    }

    private static List<Speaker> findFallbackCandidates(Context ctx, Speaker primary, Engine primaryEngine, String[] narrators, String roleName) {
        List<Speaker> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Speaker first = findFallbackSpeaker(ctx, primary, primaryEngine, narrators, roleName);
        if (first != null && !isEmptyStr(first.name)) {
            out.add(first);
            seen.add(first.name);
        }
        if (narrators != null) {
            for (String n : narrators) {
                if (out.size() >= 3) break;
                Speaker cand = resolveSpeakerByName(n);
                if (cand == null || isEmptyStr(cand.name) || seen.contains(cand.name)) continue;
                if (primary != null && cand.name.equals(primary.name)) continue;
                Engine eng = resolveEngine(cand);
                if (sameEngineFamily(primaryEngine, eng)) continue;
                if (!CloudAiTtsEngine.shouldUseCloudEngine(eng) && !isDirectBuiltInEngine(eng, cand) && !isOnlineJsEngine(eng, cand)) {
                    out.add(cand);
                    seen.add(cand.name);
                    continue;
                }
                String hk = isDirectBuiltInEngine(eng, cand) ? builtInHealthKey(eng, cand) : (eng != null ? eng.name : "");
                if (!isEmptyStr(hk) && !EngineHealthMonitor.isCircuitOpen(hk)
                        && (primaryEngine == null || !hk.equals(primaryEngine.name))) {
                    out.add(cand);
                    seen.add(cand.name);
                }
            }
        }
        // 兜底补充内置 EdgeTTS 默认音色（若主引擎不是 EdgeTTS 且未熔断）
        if (out.size() < 3 && !EngineHealthMonitor.isCircuitOpen("EdgeTTS")
                && (primaryEngine == null || !EdgeFreeTtsClient.isBuiltInEdgeEngine(primaryEngine, primary))) {
            short pg = primary != null ? primary.gender : 0;
            Speaker edgeCand = null;
            if (pg == 2) {
                edgeCand = resolveSpeakerByName("女青年-晓晓");
            } else if (pg == 1) {
                edgeCand = resolveSpeakerByName("男青年-云希");
            } else {
                edgeCand = resolveSpeakerByName("女青年-晓晓");
                if (edgeCand == null) edgeCand = resolveSpeakerByName("男青年-云希");
            }
            if (edgeCand != null && !isEmptyStr(edgeCand.name) && !seen.contains(edgeCand.name)
                    && (primary == null || !edgeCand.name.equals(primary.name))) {
                out.add(edgeCand);
                seen.add(edgeCand.name);
            }
        }
        return out;
    }

    private static Speaker findFallbackSpeaker(Context ctx, Speaker primary, Engine primaryEngine, String[] narrators, String roleName) {
        // 1. 优先从 SQLite 查找同性别的已安装离线 .so 音色 (type == 0)，尽量避开当前旁白音色以免对话串成旁白
        if (ctx != null) {
            Set<String> narratorEx = new HashSet<>();
            if (narrators != null) {
                for (String n : narrators) {
                    if (!isEmptyStr(n)) narratorEx.add(n.trim());
                }
            }
            Speaker offlineMatch = findOfflineSpeakerFromDb(ctx, primary != null ? primary.gender : 0,
                    primary != null ? primary.name : "", narratorEx, primaryEngine, roleName);
            if (offlineMatch != null) return offlineMatch;
        }
        // 2. 尝试旁白池中的健康音色
        if (narrators != null) {
            short targetG = primary != null ? primary.gender : 0;
            for (String n : narrators) {
                Speaker cand = resolveSpeakerByName(n);
                if (cand == null || (primary != null && cand.name.equals(primary.name))) continue;
                if (targetG != 0 && cand.gender != 0 && cand.gender != targetG) continue;
                Engine eng = resolveEngine(cand);
                if (sameEngineFamily(primaryEngine, eng)) continue;
                if (!CloudAiTtsEngine.shouldUseCloudEngine(eng) && !isDirectBuiltInEngine(eng, cand) && !isOnlineJsEngine(eng, cand)) {
                    return cand;
                }
                String hk = isDirectBuiltInEngine(eng, cand) ? builtInHealthKey(eng, cand) : (eng != null ? eng.name : "");
                if (!isEmptyStr(hk) && !EngineHealthMonitor.isCircuitOpen(hk)
                        && (primaryEngine == null || !hk.equals(primaryEngine.name))) {
                    return cand;
                }
            }
        }
        return null;
    }

    private static Speaker findOfflineSpeakerFromDb(Context ctx, short targetGender, String excludeName) {
        return findOfflineSpeakerFromDb(ctx, targetGender, excludeName, null, null, null);
    }

    private static Speaker findOfflineSpeakerFromDb(Context ctx, short targetGender, String excludeName, Set<String> narratorEx) {
        return findOfflineSpeakerFromDb(ctx, targetGender, excludeName, narratorEx, null, null);
    }

    private static Speaker findOfflineSpeakerFromDb(Context ctx, short targetGender, String excludeName,
                                                   Set<String> narratorEx, Engine primaryEngine, String roleName) {
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return null;
        String firstNeutralKey = null;
        String firstNarratorKey = null;
        List<String> normalKeys = new ArrayList<>();
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                String tbl = findTableWithColumns(db, "id", "name", "type");
                if (tbl == null) continue;
                try (Cursor c = db.rawQuery("SELECT `id`, `name`, `gender` FROM `" + tbl + "` WHERE `type` = 0", null)) {
                    while (c.moveToNext()) {
                        String id = c.getString(0);
                        String name = c.getString(1);
                        int g = c.getInt(2);
                        String key = !isEmptyStr(id) ? id : name;
                        if (isEmptyStr(key)) continue;
                        if (!isEmptyStr(name) && name.equals(excludeName)) continue;
                        boolean isNarratorVoice = narratorEx != null && !narratorEx.isEmpty()
                                && ((!isEmptyStr(name) && narratorEx.contains(name.trim()))
                                || (!isEmptyStr(id) && narratorEx.contains(id.trim())));
                        if (targetGender == 0) {
                            if (isNarratorVoice) {
                                if (firstNarratorKey == null) firstNarratorKey = key;
                                continue;
                            }
                            Speaker s = resolveSpeakerByName(key);
                            if (s != null && !sameEngineFamily(primaryEngine, resolveEngine(s))) normalKeys.add(key);
                        } else if (g == targetGender) {
                            String nLow = name != null ? name : "";
                            if (nLow.contains("女童") || nLow.contains("男童") || nLow.contains("老年")) {
                                if (firstNeutralKey == null) firstNeutralKey = key;
                                continue;
                            }
                            if (isNarratorVoice) {
                                if (firstNarratorKey == null) firstNarratorKey = key;
                                continue;
                            }
                            Speaker s = resolveSpeakerByName(key);
                            if (s != null && !sameEngineFamily(primaryEngine, resolveEngine(s))) normalKeys.add(key);
                        } else if (g == 0 && firstNeutralKey == null && !isNarratorVoice) {
                            firstNeutralKey = key;
                        }
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }
        // fix145：同一角色降级时固定落到同一个离线音色，不同角色按稳定哈希分散，避免几个男声全撞第一个
        String pickedKey = FallbackVoiceSelector.pick(normalKeys, roleName);
        if (!isEmptyStr(pickedKey)) {
            Speaker s = resolveSpeakerByName(pickedKey);
            if (s != null) return s;
        }
        if (firstNeutralKey != null) {
            Speaker s = resolveSpeakerByName(firstNeutralKey);
            if (s != null && !sameEngineFamily(primaryEngine, resolveEngine(s))) return s;
        }
        if (firstNarratorKey != null) {
            Speaker s = resolveSpeakerByName(firstNarratorKey);
            if (s != null && !sameEngineFamily(primaryEngine, resolveEngine(s))) return s;
        }
        return null;
    }

    private static String findTableWithColumns(SQLiteDatabase db, String... targetCols) {
        if (targetCols == null || targetCols.length == 0) return null;
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String t = c.getString(0);
                if (t == null || t.startsWith("sqlite_") || t.startsWith("android_")) continue;
                boolean[] matched = new boolean[targetCols.length];
                int count = 0;
                try (Cursor cols = db.rawQuery("PRAGMA table_info(`" + t + "`)", null)) {
                    while (cols.moveToNext()) {
                        String col = cols.getString(1);
                        for (int i = 0; i < targetCols.length; i++) {
                            if (!matched[i] && targetCols[i].equals(col)) {
                                matched[i] = true;
                                count++;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                if (count == targetCols.length) return t;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String runFallbackSegment(Object riObj, HostParams host, String text, Speaker fbSpeaker,
                                             float effSpeed, float effPitch, int targetRate,
                                             final SynthesisCallback mainCallback, final AtomicBoolean started,
                                             final AtomicBoolean clientStopped, final long myEpoch,
                                             final boolean isLast, final int extraPauseMs, final boolean isNarration) {
        return runFallbackSegment(riObj, host, text, fbSpeaker, effSpeed, effPitch, targetRate,
                mainCallback, started, clientStopped, myEpoch, isLast, extraPauseMs, isNarration, null);
    }

    private static String runFallbackSegment(final Object riObj, final HostParams host, final String text, final Speaker fbSpeaker,
                                             final float effSpeed, final float effPitch, final int targetRate,
                                             final SynthesisCallback mainCallback, final AtomicBoolean started,
                                             final AtomicBoolean clientStopped, final long myEpoch,
                                             final boolean isLast, final int extraPauseMs, final boolean isNarration,
                                             final String cacheKey) {
        return runFallbackSegment(riObj, host, text, fbSpeaker, effSpeed, effPitch, targetRate,
                new AtomicInteger(0), mainCallback, started, clientStopped, myEpoch, isLast, extraPauseMs, isNarration,
                cacheKey, 0L, CloudPcmCache.cacheGeneration(), null);
    }

    /**
     * fix106：宿主桥反射元数据缓存。原先每个离线直通/在线 JS 段落都要
     * Class.forName("R6.p") + getConstructor + getField("d"/"c") + getMethod("c")，
     * 改成一次解析、全段复用；S6.c 的两个构造器在两个离线引擎逐句切换场景下开销最明显。
     */
    static final class HostBridgeRefs {
        final Class<?> riCls;
        final Class<?> rpCls;
        final Constructor<?> rpCtor;
        final Method cMethod;
        final Constructor<?> scStrCtor;
        final Constructor<?> scBuilderCtor;
        final Field dField;
        final Field cField;

        HostBridgeRefs(Class<?> riCls) throws Exception {
            this.riCls = riCls;
            this.rpCls = Class.forName("R6.p");
            this.rpCtor = rpCls.getConstructor(List.class, SynthesisCallback.class, int.class, Speaker.class, riCls);
            this.cMethod = riCls.getMethod("c", rpCls, SynthesisCallback.class);
            Constructor<?> strCtor = null;
            Constructor<?> builderCtor = null;
            try {
                Class<?> scCls = Class.forName("S6.c");
                try { strCtor = scCls.getConstructor(String.class, String.class); } catch (Throwable ignored) {}
                try { builderCtor = scCls.getConstructor(StringBuilder.class, boolean.class, boolean.class); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            this.scStrCtor = strCtor;
            this.scBuilderCtor = builderCtor;
            Field df = null;
            Field cf = null;
            try { df = riCls.getField("d"); } catch (Throwable ignored) {}
            try { cf = riCls.getField("c"); } catch (Throwable ignored) {}
            this.dField = df;
            this.cField = cf;
        }
    }

    private static volatile HostBridgeRefs cachedHostBridgeRefs;

    static HostBridgeRefs hostBridgeRefsFor(Object riObj) throws Exception {
        Class<?> riCls = riObj.getClass();
        HostBridgeRefs refs = cachedHostBridgeRefs;
        if (refs != null && refs.riCls == riCls) return refs;
        synchronized (DirectTtsPipeline.class) {
            refs = cachedHostBridgeRefs;
            if (refs == null || refs.riCls != riCls) {
                refs = new HostBridgeRefs(riCls);
                cachedHostBridgeRefs = refs;
            }
            return refs;
        }
    }

    private static void invokeHostRpWithWatchdog(final Object riObj, final HostParams host, final String text,
                                                 final Speaker speaker, final float effSpeed, final float effPitch,
                                                 final int targetRate, final boolean isNarration,
                                                 final SynthesisCallback bridge, final long myEpoch,
                                                 final AtomicBoolean clientStopped, final AtomicBoolean aborted,
                                                 final AtomicBoolean ok, final AtomicLong lastAudioMs,
                                                 final AtomicReference<String> err,
                                                 final long firstTimeoutMs, final long stallTimeoutMs,
                                                 final long totalTimeoutMs, final String timeoutLabel) throws Exception {
        final HostBridgeRefs refs = hostBridgeRefsFor(riObj);
        Class<?> rpCls = refs.rpCls;
        Class<?> riCls = refs.riCls;
        Object segItem = text;
        try {
            String spLookupKey = !isEmptyStr(speaker.id) ? speaker.id : speaker.name;
            if (!isEmptyStr(spLookupKey) && refs.scStrCtor != null) {
                segItem = refs.scStrCtor.newInstance(text != null ? text : "", spLookupKey);
            } else if (refs.scBuilderCtor != null) {
                segItem = refs.scBuilderCtor.newInstance(new StringBuilder(text != null ? text : ""), !isNarration, true);
            }
        } catch (Throwable ignored) {}

        try {
            final Object rpInstance = refs.rpCtor.newInstance(Collections.singletonList(segItem), bridge, 1, speaker, riObj);
            final Method cMethod = refs.cMethod;
            final java.util.concurrent.CountDownLatch hostTaskDone = new java.util.concurrent.CountDownLatch(1);
            ACTIVE_HOST_RPS.add(rpInstance);
            try {
                final FutureTask<Void> hostTask = new FutureTask<Void>(new Runnable() {
                    @Override public void run() {
                        runHostInvocationWithSampleRate(riObj, aborted, targetRate, new Runnable() {
                            @Override public void run() {
                            if (aborted.get() || PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) return;
                            float origSpeed = host.speed;
                            float origPitchRaw = host.pitch / 50.0f;
                            boolean restoredProsody = false;
                            try {
                                try {
                                    if (refs.dField != null && refs.cField != null) {
                                        origSpeed = refs.dField.getFloat(riObj);
                                        origPitchRaw = refs.cField.getFloat(riObj);
                                        refs.dField.setFloat(riObj, effSpeed);
                                        refs.cField.setFloat(riObj, effPitch / 50.0f);
                                        restoredProsody = true;
                                    }
                                } catch (Throwable ignored) {}
                                cMethod.invoke(riObj, rpInstance, bridge);
                            } catch (Throwable t) {
                                err.compareAndSet(null, t.getMessage());
                            } finally {
                                if (restoredProsody) {
                                    try {
                                        refs.dField.setFloat(riObj, origSpeed);
                                        refs.cField.setFloat(riObj, origPitchRaw);
                                    } catch (Throwable ignored) {}
                                }
                            }
                            }
                        });
                        }
                }, null) {
                    @Override public void run() {
                        // A cancelled task can be dequeued just before remove() is attempted.
                        // FutureTask will skip its Runnable when cancelled, so clean up here too.
                        if (isCancelled()) {
                            ACTIVE_HOST_RPS.remove(rpInstance);
                            return;
                        }
                        try {
                            super.run();
                        } finally {
                            // Cancellation does not release the active registration until the
                            // underlying host invocation actually returns.
                            ACTIVE_HOST_RPS.remove(rpInstance);
                        }
                    }

                    @Override protected void done() {
                        // fix158：宿主 R6/i.c 完成后立即唤醒等待线程；不再固定 sleep(100)
                        // 轮询，避免每段离线/在线JS合成都白等 0~100ms 再生下一段。
                        hostTaskDone.countDown();
                    }
                };
                try {
                    HOST_JS_EXEC.execute(hostTask);
                } catch (RuntimeException rejected) {
                    ACTIVE_HOST_RPS.remove(rpInstance);
                    hostTaskDone.countDown();
                    throw rejected;
                }
                long waitStart = System.currentTimeMillis();
                boolean timedOut = false;
                while (!hostTask.isDone()) {
                    if (aborted.get() || PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) {
                        aborted.set(true);
                        abortHostRp(rpInstance);
                        cancelHostTask(HOST_JS_EXEC, hostTask, ACTIVE_HOST_RPS, rpInstance);
                        break;
                    }
                    long waited = System.currentTimeMillis() - waitStart;
                    if (!ok.get() && waited >= firstTimeoutMs) {
                        timedOut = true;
                        aborted.set(true);
                        err.compareAndSet(null, timeoutLabel + "超时(>" + (firstTimeoutMs / 1000L) + "s)，已中止重试");
                        abortHostRp(rpInstance);
                        cancelHostTask(HOST_JS_EXEC, hostTask, ACTIVE_HOST_RPS, rpInstance);
                        break;
                    }
                    long lastChunk = lastAudioMs.get();
                    if (ok.get() && lastChunk > 0L && (System.currentTimeMillis() - lastChunk) >= stallTimeoutMs) {
                        timedOut = true;
                        aborted.set(true);
                        err.compareAndSet(null, timeoutLabel + "流式停顿(>" + (stallTimeoutMs / 1000L) + "s)，已中止降级");
                        abortHostRp(rpInstance);
                        cancelHostTask(HOST_JS_EXEC, hostTask, ACTIVE_HOST_RPS, rpInstance);
                        break;
                    }
                    long dynTotalTimeoutMs = Math.max(totalTimeoutMs, Math.max(120_000L, (text != null ? text.length() : 0) * 500L));
                    if (ok.get() && waited >= dynTotalTimeoutMs) {
                        timedOut = true;
                        aborted.set(true);
                        err.compareAndSet(null, timeoutLabel + "总耗时超时，已中止降级");
                        abortHostRp(rpInstance);
                        cancelHostTask(HOST_JS_EXEC, hostTask, ACTIVE_HOST_RPS, rpInstance);
                        break;
                    }
                    try {
                        // 正常完成由 done() 立即唤醒；只有取消/超时巡检需要 50ms 粒度。
                        if (hostTaskDone.await(50L, java.util.concurrent.TimeUnit.MILLISECONDS)) break;
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        err.compareAndSet(null, timeoutLabel + "等待被中断");
                        aborted.set(true);
                        abortHostRp(rpInstance);
                        cancelHostTask(HOST_JS_EXEC, hostTask, ACTIVE_HOST_RPS, rpInstance);
                        break;
                    }
                }
                if (!timedOut && hostTask.isDone() && !hostTask.isCancelled()) {
                    try { hostTask.get(); } catch (Throwable ignored) {}
                }
            } finally {
                // Normal completion removes itself in the worker. A cancelled running
                // FutureTask remains registered until that worker's finally block runs.
            }
            if (!ok.get()) {
                try {
                    Object jField = rpCls.getField("j").get(rpInstance);
                    if (jField instanceof AtomicReference<?>) {
                        Object innerErr = ((AtomicReference<?>) jField).get();
                        if (innerErr != null && !isEmptyStr(String.valueOf(innerErr))) {
                            err.compareAndSet(null, "Offline fallback: " + String.valueOf(innerErr));
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } finally {
            aborted.set(true);
        }
    }

    static void runHostInvocationLocked(Object hostInstance, AtomicBoolean cancelled, Runnable invocation) {
        if (hostInstance == null || invocation == null || (cancelled != null && cancelled.get())) return;
        final ReentrantLock lock;
        synchronized (HOST_RUNTIME_LOCKS) {
            ReentrantLock existing = HOST_RUNTIME_LOCKS.get(hostInstance);
            if (existing == null) {
                existing = new ReentrantLock();
                HOST_RUNTIME_LOCKS.put(hostInstance, existing);
            }
            lock = existing;
        }
        boolean acquired = false;
        try {
            // Unlike monitor entry, lockInterruptibly lets FutureTask.cancel(true)
            // release a worker that is waiting behind a stuck host invocation.
            lock.lockInterruptibly();
            acquired = true;
            if (cancelled != null && cancelled.get()) return;
            invocation.run();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (acquired) lock.unlock();
        }
    }

    static void runHostInvocationWithSampleRate(Object hostInstance, AtomicBoolean cancelled,
                                                int targetRate, Runnable invocation) {
        runHostInvocationLocked(hostInstance, cancelled, new Runnable() {
            @Override public void run() {
                java.lang.reflect.Field rateField = null;
                int originalRate = 0;
                boolean changed = false;
                try {
                    rateField = hostInstance.getClass().getField("f");
                    originalRate = rateField.getInt(hostInstance);
                    rateField.setInt(hostInstance, targetRate);
                    changed = true;
                } catch (Throwable ignored) {}
                try {
                    invocation.run();
                } finally {
                    if (changed && rateField != null) {
                        try { rateField.setInt(hostInstance, originalRate); } catch (Throwable ignored) {}
                    }
                }
            }
        });
    }

    static void cancelHostTask(ThreadPoolExecutor executor, FutureTask<?> task,
                                Set<Object> activeRps, Object rpInstance) {
        if (task == null) return;
        try { task.cancel(true); } catch (Throwable ignored) {}
        // A running task must remain registered until its Runnable actually exits:
        // FutureTask.cancel() marks it done before an interrupt-ignoring host call exits.
        // Only remove it here when it was still queued and has been physically dequeued.
        if (executor != null) {
            try {
                if (executor.remove(task) && activeRps != null) activeRps.remove(rpInstance);
            } catch (Throwable ignored) {}
        }
    }

    private static void abortHostRp(Object rpInstance) {
        if (rpInstance == null) return;
        try { rpInstance.getClass().getField("f").setBoolean(rpInstance, true); } catch (Throwable ignored) {}
        try {
            Object hObj = rpInstance.getClass().getField("h").get(rpInstance);
            if (hObj instanceof AtomicBoolean) {
                ((AtomicBoolean) hObj).set(true);
            }
        } catch (Throwable ignored) {}
    }

    private static String runFallbackSegment(final Object riObj, final HostParams host, final String text, final Speaker fbSpeaker,
                                             final float effSpeed, final float effPitch, final int fallbackRate,
                                             final AtomicInteger activeRate,
                                             final SynthesisCallback mainCallback, final AtomicBoolean started,
                                             final AtomicBoolean clientStopped, final long myEpoch,
                                             final boolean isLast, final int extraPauseMs, final boolean isNarration,
                                             final String cacheKey, final long firstAudioTimeoutMs,
                                             final long expectedCacheGeneration, final long[] timingOut) {
        final long opStartMs = System.currentTimeMillis();
        Engine fbEng = resolveEngine(fbSpeaker);
        if (mainCallback instanceof AudioPostProcessCallback) {
            AudioPostProcessCallback apc = (AudioPostProcessCallback) mainCallback;
            apc.setVolumeScale(resolveVolumeScale(host, fbSpeaker));
            apc.setActiveSpeakerKey(buildSpeakerGainKey(fbEng, fbSpeaker));
        }
        boolean isCloudOrEdge = CloudAiTtsEngine.shouldUseCloudEngine(fbEng)
                || isDirectBuiltInEngine(fbEng, fbSpeaker);

        if (isCloudOrEdge) {
            final AtomicBoolean ok = new AtomicBoolean(false);
            final AtomicBoolean completed = new AtomicBoolean(false);
            final AtomicBoolean completionFailed = new AtomicBoolean(false);
            final AtomicBoolean sinkTerminal = new AtomicBoolean(false);
            final AtomicReference<String> err = new AtomicReference<>(null);
            final boolean useDirect = !CloudAiTtsEngine.shouldUseCloudEngine(fbEng)
                    && isDirectBuiltInEngine(fbEng, fbSpeaker);
            final CloudAiTtsEngine eng = useDirect ? null : new CloudAiTtsEngine(host.ctx, fbEng, fbSpeaker);
            final DirectBuiltInTtsClient dc = useDirect ? createDirectBuiltInClient(fbEng, fbSpeaker) : null;
            if (eng != null) ACTIVE_ENGINES.add(eng);
            if (dc != null) ACTIVE_DIRECT_CLIENTS.add(dc);
            try {
                final int[] fbRateRef = { activeRate.get() > 0 ? activeRate.get() : fallbackRate };
                CloudAiTtsEngine.DirectSink sink = new CloudAiTtsEngine.DirectSink() {
                    @Override public int getTargetSampleRate(int detectedRate) {
                        if (started.get() && activeRate.get() > 0) return activeRate.get();
                        return resolveUpwardTargetRate(detectedRate, fallbackRate, !isLast);
                    }
                    @Override public void onStart(int sampleRate) {
                        if (clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch || sinkTerminal.get()) return;
                        int resolved = (sampleRate >= 8000 && sampleRate <= 96000) ? sampleRate : fallbackRate;
                        fbRateRef[0] = resolved;
                        if (started.compareAndSet(false, true)) {
                            activeRate.set(resolved);
                            if (mainCallback.start(resolved, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                                clientStopped.set(true);
                            }
                        }
                    }
                    @Override public void onPcmAvailable(byte[] pcm, int offset, int length) {
                        if (clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch || sinkTerminal.get()) return;
                        if (!started.get()) onStart(fbRateRef[0]);
                        if (length > 0) ok.set(true);
                        writePcmChunked(mainCallback, pcm, offset, length, myEpoch, new AtomicBoolean(false), clientStopped, eng, dc);
                    }
                    @Override public void onDone() {
                        if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()
                                || !sinkTerminal.compareAndSet(false, true)) return;
                        if (ok.get() && extraPauseMs > 0) {
                            int playRate = activeRate.get() > 0 ? activeRate.get() : fbRateRef[0];
                            writeSilencePause(mainCallback, playRate, extraPauseMs, myEpoch, new AtomicBoolean(false), clientStopped);
                        }
                        if (ok.get() && !clientStopped.get() && PIPELINE_EPOCH.get() == myEpoch) {
                            completed.set(true);
                        }
                        if (isLast && ok.get() && started.get() && !clientStopped.get()) {
                            if (!completeCallbackSafely(mainCallback, clientStopped, completionFailed, err)) {
                                ok.set(false);
                                completed.set(false);
                            }
                        }
                    }
                    @Override public void onError(String message) {
                        if (PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()
                                || !sinkTerminal.compareAndSet(false, true)) return;
                        err.set(message);
                    }
                };
                float fbSpdMul = (fbSpeaker != null && fbSpeaker.speed > 0.0f) ? fbSpeaker.speed : 1.0f;
                float fbPitMul = (fbSpeaker != null && fbSpeaker.pitch > 0.0f) ? fbSpeaker.pitch : 1.0f;
                float fbCloudSpeed = Math.max(5.0f, Math.min(150.0f, effSpeed * fbSpdMul));
                float fbCloudPitch = Math.max(10.0f, Math.min(150.0f, effPitch * fbPitMul));
                float fbVol = resolveClientVolume(host.ctx, fbEng, isNarration);
                if (dc != null) dc.synthesizeToSink(host.ctx, fbSpeaker, fbCloudSpeed, fbCloudPitch, fbVol, text, sink);
                else eng.synthesizeToSink(fbCloudSpeed, fbCloudPitch, text, sink);
            } finally {
                if (eng != null) ACTIVE_ENGINES.remove(eng);
                if (dc != null) ACTIVE_DIRECT_CLIENTS.remove(dc);
            }
            return (isFallbackCloudComplete(completed.get(), ok.get(), err.get())
                    && !clientStopped.get() && !completionFailed.get())
                    ? null : (err.get() != null ? err.get() : "Fallback cloud did not complete successfully");
        }

        // 离线 .so 兜底：同步 riObj.f 为 targetRate 后反射调用宿主 R6/i.c(new R6/p(...), bridge)
        // 注：R6/p 内部已按 riObj.f 重采样输出，桥接回调直接透传 PCM 避免二次重采样变调
        try {
            final AtomicBoolean ok = new AtomicBoolean(false);
            final AtomicBoolean completed = new AtomicBoolean(false);
            final AtomicBoolean bridgeAborted = new AtomicBoolean(false);
            final java.util.concurrent.atomic.AtomicLong lastAudioMs = new java.util.concurrent.atomic.AtomicLong(0L);
            final AtomicReference<String> err = new AtomicReference<>(null);
            final PcmCaptureBuffer offTee = (cacheKey != null) ? new PcmCaptureBuffer(MAX_CACHEABLE_PCM_BYTES) : null;
            final AtomicBoolean offOverflow = new AtomicBoolean(false);
            final int initialBridgeTarget = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
            final HostPcmNormalizer pcmNormalizer = new HostPcmNormalizer(initialBridgeTarget);
            final OfflinePcmOnsetSmoother xiaomiOnsetSmoother = isXiaomiVoiceSpeaker(fbSpeaker)
                    ? new OfflinePcmOnsetSmoother(initialBridgeTarget) : null;
            final Pcm16ChunkConsumer pcmConsumer = new Pcm16ChunkConsumer() {
                @Override public void onPcm(byte[] pcm, int offset, int length) {
                    if (length <= 0) return;
                    if (xiaomiOnsetSmoother != null) {
                        // fix107：先写 10ms 零静音（同时写进缓存），再对首 24ms 做升余弦淡入，消掉起播直流台阶/咔哒
                        byte[] lead = xiaomiOnsetSmoother.takeLeadInBytes();
                        if (lead != null && lead.length > 0) {
                            if (offTee != null && !offOverflow.get()) {
                                if (!offTee.append(lead, 0, lead.length)) offOverflow.set(true);
                            }
                            writePcmChunked(mainCallback, lead, 0, lead.length, myEpoch, bridgeAborted, clientStopped, null, null);
                        }
                        byte[] faded = xiaomiOnsetSmoother.applyFadeIn(pcm, offset, length);
                        if (faded != null) {
                            pcm = faded;
                            offset = 0;
                            length = faded.length;
                        }
                    }
                    if (length > 0 && offTee != null && !offOverflow.get()) {
                        if (!offTee.append(pcm, offset, length)) offOverflow.set(true);
                    }
                    writePcmChunked(mainCallback, pcm, offset, length, myEpoch, bridgeAborted, clientStopped, null, null);
                }
            };
            SynthesisCallback bridge = new SynthesisCallback() {
                @Override public int getMaxBufferSize() { return mainCallback.getMaxBufferSize(); }
                @Override public int start(int sampleRateInHz, int audioFormat, int channelCount) {
                    if (bridgeAborted.get() || clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch) {
                        return TextToSpeech.ERROR;
                    }
                    if (!CloudAudioDecoder.isSupportedPcmEncoding(audioFormat)
                            || (channelCount != 1 && channelCount != 2)) {
                        TtsDiagnostics.recordAudioFormatIssue("REJECTED", sampleRateInHz, audioFormat, channelCount,
                                "Offline bridge rejected unsupported format");
                        err.compareAndSet(null, "Unsupported offline PCM format: "
                                + CloudAudioDecoder.describePcmEncoding(audioFormat) + " ch=" + channelCount);
                        return TextToSpeech.ERROR;
                    }
                    int nativeRate = (sampleRateInHz >= 8000 && sampleRateInHz <= 96000)
                            ? sampleRateInHz : (activeRate.get() > 0 ? activeRate.get() : fallbackRate);
                    if (started.compareAndSet(false, true)) {
                        if (timingOut != null && timingOut[0] < 0L) {
                            timingOut[0] = System.currentTimeMillis() - opStartMs;
                        }
                        int targetStartRate = resolveUpwardTargetRate(nativeRate, fallbackRate, !isLast);
                        activeRate.set(targetStartRate);
                        if (!pcmNormalizer.configureWithTarget(nativeRate, audioFormat, channelCount, targetStartRate)) {
                            err.compareAndSet(null, "Unsupported offline PCM format");
                            return TextToSpeech.ERROR;
                        }
                        int r = mainCallback.start(targetStartRate, AudioFormat.ENCODING_PCM_16BIT, 1);
                        if (r != TextToSpeech.SUCCESS) clientStopped.set(true);
                        return r;
                    }
                    int effTarget = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                    if (!pcmNormalizer.configureWithTarget(nativeRate, audioFormat, channelCount, effTarget)) {
                        err.compareAndSet(null, "Unsupported offline PCM format");
                        return TextToSpeech.ERROR;
                    }
                    return TextToSpeech.SUCCESS;
                }
                @Override public int audioAvailable(byte[] buffer, int offset, int length) {
                    if (bridgeAborted.get() || clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch) {
                        return TextToSpeech.ERROR;
                    }
                    if (!started.get()) {
                        int defRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                        if (start(defRate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                            return TextToSpeech.ERROR;
                        }
                    }
                    if (length > 0) {
                        ok.set(true);
                        lastAudioMs.set(System.currentTimeMillis());
                        pcmNormalizer.push(buffer, offset, length, pcmConsumer);
                    }
                    return (bridgeAborted.get() || clientStopped.get()) ? TextToSpeech.ERROR : TextToSpeech.SUCCESS;
                }
                @Override public int done() {
                    pcmNormalizer.finish(pcmConsumer);
                    if (bridgeAborted.get() || PIPELINE_EPOCH.get() != myEpoch || clientStopped.get()) {
                        return TextToSpeech.SUCCESS;
                    }
                    if (!ok.get()) {
                        err.compareAndSet(null, "Offline fallback completed without audio");
                        return TextToSpeech.ERROR;
                    }
                    if (extraPauseMs > 0) {
                        int playRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                        writeSilencePause(mainCallback, playRate, extraPauseMs, myEpoch, bridgeAborted, clientStopped);
                    }
                    if (bridgeAborted.get() || clientStopped.get() || PIPELINE_EPOCH.get() != myEpoch) {
                        return TextToSpeech.ERROR;
                    }
                    if (isLast && started.get()) {
                        int result = mainCallback.done();
                        if (result != TextToSpeech.SUCCESS) {
                            err.compareAndSet(null, "Host audio callback rejected completion");
                            return result;
                        }
                    }
                    completed.set(true);
                    return TextToSpeech.SUCCESS;
                }
                @Override public void error() {
                    if (!bridgeAborted.get()) err.set("Offline fallback error");
                }
                @Override public void error(int errorCode) {
                    if (!bridgeAborted.get()) err.set("Offline fallback error " + errorCode);
                }
                @Override public boolean hasStarted() { return started.get(); }
                @Override public boolean hasFinished() { return mainCallback.hasFinished(); }
            };

            final long effFirstTimeoutMs = firstAudioTimeoutMs > 0L ? firstAudioTimeoutMs : OFFLINE_HOST_FIRST_AUDIO_TIMEOUT_MS;
            final long effStallTimeoutMs = firstAudioTimeoutMs > 0L ? 8_000L : OFFLINE_HOST_STALL_TIMEOUT_MS;
            final long effTotalTimeoutMs = firstAudioTimeoutMs > 0L ? (firstAudioTimeoutMs + 20_000L) : OFFLINE_HOST_TOTAL_TIMEOUT_MS;
            final String timeoutLabel = firstAudioTimeoutMs > 0L ? "在线JS" : "离线/本地宿主";
            final int hostInvokeRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
            invokeHostRpWithWatchdog(riObj, host, text, fbSpeaker, effSpeed, effPitch, hostInvokeRate, isNarration,
                    bridge, myEpoch, clientStopped, bridgeAborted, ok, lastAudioMs, err,
                    effFirstTimeoutMs, effStallTimeoutMs, effTotalTimeoutMs, timeoutLabel);
            if (isOfflineFallbackComplete(completed.get(), ok.get(), err.get(),
                    clientStopped.get(), PIPELINE_EPOCH.get() == myEpoch)) {
                if (!offOverflow.get() && offTee != null && offTee.size() > 0 && cacheKey != null) {
                    // Publish only a fully completed host synthesis, never partial PCM.
                    // fix159：直接一次拼出 MPC1 头+PCM，去掉 toByteArray + prepare + wrapNative 的多次整段拷贝。
                    int cacheRate = activeRate.get() > 0 ? activeRate.get() : fallbackRate;
                    byte[] wrappedNative = offTee.toNativeWrapped(cacheRate);
                    if (wrappedNative != null) {
                        CloudPcmCache.putWrappedNativeAsync(host.ctx, cacheKey, wrappedNative, expectedCacheGeneration);
                    }
                }
                return null;
            }
            return err.get() != null ? err.get() : "Offline fallback did not complete successfully";
        } catch (Throwable t) {
            return t.getMessage();
        }
    }
}