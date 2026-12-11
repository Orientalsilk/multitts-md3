package org.nobody.multitts.cloud;

import R6.g;
import R6.h;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.text.TextUtils;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

/**
 * 1:1 移植自 legado-with-MD3 的成熟云端 TTS 方案（纯系统 HttpURLConnection 实现，反射对接 MultiTTS 原生 c2.a 音频管线）。
 */
public class CloudAiTtsEngine implements h {

    public static final class StreamMetrics {
        public volatile long firstPcmMs = -1L;
        public volatile long totalMs = 0L;
        public volatile long pcmBytes = 0L;
        public volatile boolean keySwitched = false;
        public volatile String failPhase = "NONE";
        public volatile String endReason = "OK";
    }

    public volatile StreamMetrics lastMetrics = new StreamMetrics();

    static boolean shouldRetryStreamTimeout(boolean sentAny, boolean cancelled, int timeoutFailures,
                                            long nowMs, long deadlineMs, int offset, int keyCount) {
        if (sentAny || cancelled) return false;
        if (timeoutFailures >= 2 || nowMs >= deadlineMs) return false;
        return offset < keyCount - 1;
    }

    static boolean shouldRetryStreamIoError(boolean sentAny, boolean cancelled, int ioFailures,
                                            long nowMs, long deadlineMs, int offset, int keyCount) {
        if (sentAny || cancelled) return false;
        if (ioFailures >= 2 || nowMs >= deadlineMs) return false;
        return offset < keyCount - 1;
    }

    static boolean shouldRetryStreamHttpStatus(int code) {
        return code == 401 || code == 403 || code == 429 || code == 502 || code == 503 || code == 504;
    }

    static boolean isUsableStreamedFirstChunk(boolean started, long pcmBytes, boolean failed) {
        return started && pcmBytes > 0L && !failed;
    }

    static boolean canFallbackAfterUnsupportedGeminiCodec(boolean sentAnyPcm) {
        return !sentAnyPcm;
    }

    static boolean isUnsupportedGeminiCodec(String mimeType) {
        if (mimeType == null) return false;
        String mime = mimeType.toLowerCase(Locale.US);
        return mime.contains("mpeg") || mime.contains("mp3");
    }

    public interface DirectSink {
        void onStart(int sampleRate);
        void onPcmAvailable(byte[] pcm, int offset, int length);
        void onDone();
        void onError(String message);
        int getTargetSampleRate(int fallbackRate);
    }


    private static final java.util.concurrent.atomic.AtomicLong STAT_REQUESTS = new java.util.concurrent.atomic.AtomicLong(0);
    private static final java.util.concurrent.atomic.AtomicLong STAT_ERRORS = new java.util.concurrent.atomic.AtomicLong(0);
    private static final java.util.concurrent.atomic.AtomicLong STAT_TOTAL_MS = new java.util.concurrent.atomic.AtomicLong(0);
    private static volatile String LAST_ERROR = "";

    private final Context context;
    private final Engine engine;
    private final Speaker speaker;
    private final CloudTtsConfig config;
    private static final ConcurrentHashMap<String, Integer> ACTIVE_KEY_INDEX = new ConcurrentHashMap<>();
    private final ThreadLocal<String> threadActiveKey = new ThreadLocal<>();
    private final Set<HttpURLConnection> activeConns = ConcurrentHashMap.newKeySet();
    private volatile boolean cancelled = false;
    private final java.util.concurrent.atomic.AtomicLong runEpoch = new java.util.concurrent.atomic.AtomicLong(0);
    private final AtomicInteger activeJobs = new AtomicInteger(0);
    private static final ConcurrentHashMap<String, Long> WARMED_HOSTS = new ConcurrentHashMap<>();
    private static final Object WARMUP_LOCK = new Object();
    private static final java.util.concurrent.ThreadPoolExecutor WARMUP_EXEC =
            new java.util.concurrent.ThreadPoolExecutor(
                    1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(8),
                    r -> {
                        Thread t = new Thread(r, "CloudMD3-Warmup");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    public static void warmupConnectionAsync(final Engine engine) {
        if (!shouldUseCloudEngine(engine)) return;
        String rawUrl = null;
        if (isPlainHttpEngine(engine)) {
            rawUrl = engine.url != null ? engine.url.trim() : null;
        } else {
            CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
            if (cfg != null) rawUrl = cfg.effectiveBaseUrl();
        }
        if (TextUtils.isEmpty(rawUrl)) return;
        final String targetUrl = rawUrl;
        final String origin;
        try {
            URL u = new URL(targetUrl);
            int port = u.getPort();
            origin = u.getProtocol() + "://" + u.getHost() + (port > 0 ? (":" + port) : "");
        } catch (Throwable t) {
            return;
        }
        final long now = System.currentTimeMillis();
        synchronized (WARMUP_LOCK) {
            Long prev = WARMED_HOSTS.get(origin);
            if (prev != null && now - prev < 60_000L) return;
            for (java.util.Map.Entry<String, Long> entry : WARMED_HOSTS.entrySet()) {
                Long warmedAt = entry.getValue();
                if (warmedAt == null || now - warmedAt >= 60_000L) {
                    WARMED_HOSTS.remove(entry.getKey(), warmedAt);
                }
            }
            if (WARMED_HOSTS.size() >= 64) {
                String oldestHost = null;
                long oldestAt = Long.MAX_VALUE;
                for (java.util.Map.Entry<String, Long> entry : WARMED_HOSTS.entrySet()) {
                    Long warmedAt = entry.getValue();
                    if (warmedAt != null && warmedAt < oldestAt) {
                        oldestAt = warmedAt;
                        oldestHost = entry.getKey();
                    }
                }
                if (oldestHost != null) WARMED_HOSTS.remove(oldestHost);
            }
            WARMED_HOSTS.put(origin, now);
        }
        try {
            WARMUP_EXEC.execute(() -> {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(origin).openConnection();
                    conn.setRequestMethod("HEAD");
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(5000);
                    int code = conn.getResponseCode();
                    InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                    if (is != null) {
                        try {
                            byte[] buf = new byte[1024];
                            while (is.read(buf) >= 0) {}
                        } finally {
                            try { is.close(); } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {
                    // Warmup is best-effort; synthesis owns the real request and error reporting.
                } finally {
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            synchronized (WARMUP_LOCK) {
                WARMED_HOSTS.remove(origin, now);
            }
        }
    }

    private boolean isCancelled(long epoch) {
        return cancelled || (epoch >= 0 && runEpoch.get() != epoch);
    }

    boolean registerConnection(HttpURLConnection conn, long epoch) {
        return registerConnection(activeConns, conn, cancelled, runEpoch.get(), epoch);
    }

    static boolean registerConnection(Set<HttpURLConnection> connections, HttpURLConnection conn,
                                      boolean isCancelled, long currentEpoch, long requestEpoch) {
        if (conn == null) return false;
        connections.add(conn);
        if (!isCancelled && currentEpoch == requestEpoch) return true;
        connections.remove(conn);
        try { conn.disconnect(); } catch (Throwable ignored) {}
        return false;
    }

    public CloudAiTtsEngine(Context context, Engine engine, Speaker speaker) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.engine = engine;
        this.speaker = speaker;
        this.config = CloudTtsConfig.fromEngine(engine);
        if (speaker != null) {
            if (this.config.providerType == CloudTtsProviderType.MIMO) {
                String spkParam = !TextUtils.isEmpty(speaker.param) ? speaker.param.trim() : "";
                boolean spkIsClone = isMimoCloneParam(spkParam);
                boolean spkIsDesignPrefix = spkParam.startsWith("design:");
                boolean isVoiceDesign = (spkIsDesignPrefix || "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(this.config.model)) && !spkIsClone;
                if (spkIsClone) {
                    this.config.referenceAudioBase64 = spkParam;
                    this.config.model = "mimo-v2.5-tts-voiceclone";
                } else if (isVoiceDesign) {
                    this.config.model = "mimo-v2.5-tts-voicedesign";
                    this.config.referenceAudioBase64 = "";
                    String designText = spkIsDesignPrefix ? spkParam.substring("design:".length()).trim() : spkParam;
                    if (!designText.isEmpty()) {
                        this.config.instructions = designText;
                    }
                } else if (!spkParam.isEmpty()) {
                    this.config.voice = spkParam;
                    this.config.referenceAudioBase64 = "";
                    this.config.model = CloudTtsProviderType.MIMO.defaultModel;
                } else if (!TextUtils.isEmpty(speaker.code)
                        && !speaker.code.equals(engine.code)
                        && !speaker.code.startsWith(engine.code + "_")) {
                    this.config.voice = speaker.code;
                }
            } else if (!TextUtils.isEmpty(speaker.param)) {
                this.config.voice = speaker.param;
            } else if (!TextUtils.isEmpty(speaker.code)
                    && !speaker.code.equals(engine.code)
                    && !speaker.code.startsWith(engine.code + "_")) {
                this.config.voice = speaker.code;
            }
        }
    }

    @Override
    public void c() {
        cancelled = false;
    }

    public static boolean supportsEmotionProsody(Engine engine) {
        if (!shouldUseCloudEngine(engine) || isPlainHttpEngine(engine)) return false;
        CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
        if (cfg == null || cfg.providerType == null) return false;
        switch (cfg.providerType) {
            case MIMO:
            case AZURE:
            case GEMINI:
            case OPENAI:
            case OPENAI_COMPAT:
            case ALIBABA:
            case VOLCENGINE:
                return true;
            default:
                return false;
        }
    }

    public void applyContextEmotionHint(String styleHint, String instructionHint) {
        if (config == null || config.providerType == null) return;
        String s = styleHint != null ? styleHint.trim().toLowerCase(Locale.US) : "";
        switch (config.providerType) {
            case MIMO:
                if (TextUtils.isEmpty(config.style) && !s.isEmpty()) {
                    config.style = mapEmotionToMimoStyle(s);
                }
                break;
            case AZURE:
                if (TextUtils.isEmpty(config.style) && !s.isEmpty()) {
                    config.style = mapEmotionToAzureStyle(s);
                }
                break;
            case VOLCENGINE:
                if (TextUtils.isEmpty(config.style) && !s.isEmpty()) {
                    config.style = mapEmotionToVolcStyle(s);
                }
                break;
            case OPENAI:
            case OPENAI_COMPAT:
            case GEMINI:
            case ALIBABA:
                if (TextUtils.isEmpty(config.instructions) && !TextUtils.isEmpty(instructionHint)) {
                    config.instructions = instructionHint;
                }
                break;
            default:
                break;
        }
    }

    private static String mapEmotionToMimoStyle(String s) {
        switch (s) {
            case "whisper": return "小声";
            case "cheerful": return "开心";
            case "sad": return "悲伤";
            case "angry": return "愤怒";
            case "fearful": return "恐惧";
            case "surprised": return "惊讶";
            default: return "";
        }
    }

    private static String mapEmotionToAzureStyle(String s) {
        switch (s) {
            case "whisper": return "whispering";
            case "cheerful": return "cheerful";
            case "sad": return "sad";
            case "angry": return "angry";
            case "fearful": return "fearful";
            case "surprised": return "excited";
            default: return "";
        }
    }

    private static String mapEmotionToVolcStyle(String s) {
        switch (s) {
            case "cheerful": return "happy";
            case "sad": return "sad";
            case "angry": return "angry";
            case "fearful": return "scared";
            case "surprised": return "surprised";
            default: return "";
        }
    }

    @Override
    public void cancel() {
        cancelInternal(true);
    }

    void cancelWithoutReset() {
        cancelInternal(false);
    }

    private void cancelInternal(boolean resetDialogueContext) {
        cancelled = true;
        EngineHealthMonitor.releaseProbe(resolveLimiterKey(), this);
        runEpoch.incrementAndGet();
        if (resetDialogueContext) DialogueContextTracker.reset();
        for (HttpURLConnection conn : activeConns) {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
        activeConns.clear();
    }

    @Override
    public void release() {
        if (activeJobs.get() <= 0) {
            cancelWithoutReset();
        }
    }

    private String activeApiKey() {
        String k = threadActiveKey.get();
        if (k != null) return k;
        java.util.List<String> list = config.getApiKeyList();
        if (list.isEmpty()) return "";
        String slotKey = (engine != null && !TextUtils.isEmpty(engine.code)) ? engine.code : config.providerType.engineType;
        Integer idx = ACTIVE_KEY_INDEX.get(slotKey);
        int i = idx != null ? Math.floorMod(idx, list.size()) : 0;
        return list.get(i);
    }

    static boolean isTimeoutException(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 6) {
            if (cur instanceof java.net.SocketTimeoutException) return true;
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.US);
                if (lower.contains("timed out") || lower.contains("timeout")) return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    static boolean isTransientGatewayOrNetError(Throwable t) {
        if (t == null) return false;
        if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException) return true;
        String msg = t.getMessage();
        if (msg == null) return false;
        return msg.contains("HTTP 502") || msg.contains("HTTP 503") || msg.contains("HTTP 504")
                || msg.contains("Connection reset") || msg.contains("unexpected end of stream");
    }

    static boolean hasHttpStatus(Throwable t, int... codes) {
        if (t == null || codes == null || codes.length == 0) return false;
        for (Throwable c = t; c != null; c = c.getCause()) {
            String m = c.getMessage();
            if (m == null || m.isEmpty()) continue;
            String lower = m.toLowerCase(Locale.US);
            for (int code : codes) {
                String s = Integer.toString(code);
                if (lower.contains("http " + s) || lower.contains("status=" + s)
                        || lower.contains("status code " + s) || lower.contains("code=" + s)
                        || lower.contains("\"code\":" + s) || lower.startsWith(s + " ")
                        || lower.contains(" " + s + " ")) {
                    // Avoid matching bare request ids / timestamps that merely contain digits.
                    // Require a status-like token near the code.
                    if (lower.contains("http") || lower.contains("status") || lower.contains("code")
                            || lower.contains("error") || lower.contains("unauthorized")
                            || lower.contains("forbidden") || lower.contains("too many")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean isQuotaOrAuthError(Throwable t) {
        if (t == null) return false;
        if (hasHttpStatus(t, 401, 402, 403, 429)) return true;
        for (Throwable c = t; c != null; c = c.getCause()) {
            String msg = c.getMessage();
            if (msg == null || msg.isEmpty()) continue;
            String m = msg.toLowerCase(Locale.US);
            // Exact-ish phrases only; do NOT match bare "exceeded" (deadline exceeded) or bare "401".
            if (m.contains("quota exceeded") || m.contains("quota_exceeded")
                    || m.contains("rate limit exceeded") || m.contains("rate_limit")
                    || m.contains("too many requests")
                    || m.contains("insufficient_quota") || m.contains("insufficient quota")
                    || m.contains("insufficient balance") || m.contains("out of credit")
                    || m.contains("credit exhausted") || m.contains("quota exhausted")
                    || m.contains("invalid_api_key") || m.contains("invalid api key")
                    || m.contains("unauthorized") || m.contains("authentication failed")
                    || m.contains("permission denied")) {
                return true;
            }
            if (m.contains("quota") && (m.contains("exceed") || m.contains("exhaust")
                    || m.contains("insufficient") || m.contains("limit"))) {
                return true;
            }
        }
        return false;
    }

    private String resolveLimiterKey() {
        String key = activeApiKey();
        if (!TextUtils.isEmpty(key)) {
            return config.providerType.engineType + ":key:" + Integer.toHexString(key.hashCode());
        }
        return engine != null && !TextUtils.isEmpty(engine.code)
                ? engine.code
                : config.providerType.engineType;
    }

    static boolean isRequestCallbackCurrent(boolean cancelled, long currentEpoch, long requestEpoch) {
        return !cancelled && currentEpoch == requestEpoch;
    }

    private static String sanitizeSpeakable(String s) {
        if (s == null) return "";
        String cleaned = s.replaceAll("[\\u200B-\\u200D\\uFEFF\\u00AD]", "").trim();
        for (int i = 0; i < cleaned.length(); i++) {
            if (Character.isLetterOrDigit(cleaned.charAt(i))) {
                return cleaned;
            }
        }
        return "";
    }


    public void synthesizeToSink(float speed, float pitch, String text, final DirectSink rawSink) {
        if (rawSink == null) return;
        this.lastMetrics = new StreamMetrics();
        final String healthKey = resolveLimiterKey();
        // Engine instances are per synthesis request. A cancellation that wins
        // before this queued call starts must remain terminal for this instance.
        if (cancelled) {
            rawSink.onError("Cancelled");
            return;
        }
        if (!EngineHealthMonitor.tryAcquireRequest(healthKey, this)) {
            long cool = EngineHealthMonitor.getRemainingCooldownSeconds(healthKey);
            rawSink.onError("引擎熔断保护中 (" + cool + "s)，已快速跳过");
            return;
        }
        final long myEpoch = runEpoch.incrementAndGet();
        final float[] postRatio = resolvePostSpeedPitch(speed, pitch);
        final float postSpeed = postRatio[0];
        final float postPitch = postRatio[1];
        final boolean needSonic = !SonicPcmProcessor.isIdentity(postSpeed, postPitch);
        final long healthStartMs = System.currentTimeMillis();
        final DirectSink sink = new DirectSink() {
            private SonicPcmProcessor sonic;
            private int activeRate = 24000;
            private final AtomicBoolean terminal = new AtomicBoolean(false);
            private boolean isCurrent() {
                return isRequestCallbackCurrent(cancelled, runEpoch.get(), myEpoch);
            }
            private void cancelForLocalDeliveryFailure() {
                // Host callback and local PCM post-processing failures are not provider
                // failures. Stop this request and release its health lease.
                CloudAiTtsEngine.this.cancelWithoutReset();
            }
            @Override public int getTargetSampleRate(int detectedRate) {
                try {
                    return rawSink.getTargetSampleRate(detectedRate);
                } catch (Throwable callbackError) {
                    cancelForLocalDeliveryFailure();
                    return detectedRate;
                }
            }
            @Override public void onStart(int sampleRate) {
                if (!isCurrent() || terminal.get()) return;
                activeRate = sampleRate > 0 ? sampleRate : 24000;
                if (needSonic && sonic == null) {
                    try {
                        sonic = new SonicPcmProcessor(activeRate, postSpeed, postPitch);
                    } catch (Throwable processingError) {
                        cancelForLocalDeliveryFailure();
                        return;
                    }
                }
                if (isCurrent() && !terminal.get()) {
                    try {
                        rawSink.onStart(sampleRate);
                    } catch (Throwable callbackError) {
                        cancelForLocalDeliveryFailure();
                    }
                }
            }
            @Override public void onPcmAvailable(byte[] pcm, int offset, int length) {
                if (!isCurrent() || terminal.get() || pcm == null || length <= 0) return;
                if (!needSonic) {
                    if (isCurrent() && !terminal.get()) {
                        try {
                            rawSink.onPcmAvailable(pcm, offset, length);
                        } catch (Throwable callbackError) {
                            cancelForLocalDeliveryFailure();
                        }
                    }
                    return;
                }
                byte[] out;
                try {
                    if (sonic == null) {
                        sonic = new SonicPcmProcessor(activeRate, postSpeed, postPitch);
                    }
                    out = sonic.processBytes(pcm, offset, length, false);
                } catch (Throwable processingError) {
                    cancelForLocalDeliveryFailure();
                    return;
                }
                if (out.length > 0 && isCurrent() && !terminal.get()) {
                    try {
                        rawSink.onPcmAvailable(out, 0, out.length);
                    } catch (Throwable callbackError) {
                        cancelForLocalDeliveryFailure();
                    }
                }
            }
            @Override public void onDone() {
                if (!isCurrent() || !terminal.compareAndSet(false, true)) {
                    EngineHealthMonitor.releaseProbe(healthKey, CloudAiTtsEngine.this);
                    return;
                }
                if (isCurrent() && needSonic && sonic != null) {
                    byte[] tail;
                    try {
                        tail = sonic.processBytes(null, 0, 0, true);
                    } catch (Throwable processingError) {
                        cancelForLocalDeliveryFailure();
                        return;
                    }
                    if (tail.length > 0 && isCurrent()) {
                        try {
                            rawSink.onPcmAvailable(tail, 0, tail.length);
                        } catch (Throwable callbackError) {
                            cancelForLocalDeliveryFailure();
                            return;
                        }
                    }
                }
                if (!isCurrent()) {
                    EngineHealthMonitor.releaseProbe(healthKey, CloudAiTtsEngine.this);
                    return;
                }
                EngineHealthMonitor.recordSuccess(healthKey, System.currentTimeMillis() - healthStartMs, CloudAiTtsEngine.this);
                try {
                    rawSink.onDone();
                } catch (Throwable callbackError) {
                    cancelForLocalDeliveryFailure();
                }
            }
            @Override public void onError(String message) {
                if (!terminal.compareAndSet(false, true)) return;
                if (!isCurrent()) {
                    EngineHealthMonitor.releaseProbe(healthKey, CloudAiTtsEngine.this);
                    TtsDiagnostics.incCancelIgnoredFail();
                    return;
                }
                if (!EngineHealthMonitor.isBenignFailure(message)) {
                    EngineHealthMonitor.recordFailure(healthKey, message, CloudAiTtsEngine.this);
                } else {
                    EngineHealthMonitor.releaseProbe(healthKey, CloudAiTtsEngine.this);
                    TtsDiagnostics.incCancelIgnoredFail();
                }
                try {
                    rawSink.onError(message);
                } catch (Throwable ignored) {
                    // The provider error is already recorded; do not let a host
                    // error callback escape into the synthesis error handler.
                }
            }
        };

        if (cancelled || runEpoch.get() != myEpoch) {
            sink.onError("Cancelled");
            return;
        }
        String speakable = sanitizeSpeakable(text);
        if (speakable.isEmpty()) {
            // Pure punctuation: emit 20ms silence cleanly so upstream TextToSpeech does not misread it as an error
            int rate = sink.getTargetSampleRate(24000);
            sink.onStart(rate);
            byte[] tinySilence = new byte[Math.max(64, (rate * 2) / 50) & ~1];
            sink.onPcmAvailable(tinySilence, 0, tinySilence.length);
            sink.onDone();
            return;
        }
        activeJobs.incrementAndGet();
        try {
            String engineKey = resolveLimiterKey();
            final boolean isLocal = isLocalLoopbackEngine(engine, config);
            int effConcurrency = isLocal ? 1 : config.maxConcurrency;
            final boolean canStreamChunk0 = isPlainHttpEngine(engine)
                    || config.providerType == CloudTtsProviderType.FISHAUDIO
                    || config.providerType == CloudTtsProviderType.GEMINI
                    || config.providerType == CloudTtsProviderType.OPENAI
                    || config.providerType == CloudTtsProviderType.OPENAI_COMPAT;
            java.util.List<String> chunks;
            if (isLocal) {
                chunks = splitBySentence(speakable, 250, true, 250);
            } else if (canStreamChunk0) {
                chunks = splitBySentence(speakable, 350, false, 350);
            } else {
                chunks = splitBySentence(speakable, 150, true, 150);
            }
            if (chunks.size() > 1) {
                int winSize = 2;
                java.util.List<java.util.concurrent.Future<byte[]>> futures = new java.util.ArrayList<>(chunks.size());
                int nextSubmit = canStreamChunk0 ? 1 : 0;
                if (canStreamChunk0) {
                    futures.add(null);
                }
                try {
                    while (nextSubmit < chunks.size() && futures.size() < winSize) {
                        final String chunk = chunks.get(nextSubmit++);
                        futures.add(SynthesisLimiter.submitPreSynthesis(engineKey, effConcurrency, () -> {
                            if (isCancelled(myEpoch)) return new byte[0];
                            return synthesizeInternal(speed, pitch, chunk, myEpoch);
                        }));
                    }
                    boolean started = false;
                    int startIdx = 0;
                    if (canStreamChunk0) {
                        final boolean[] c0Started = {false};
                        final long[] c0PcmBytes = {0L};
                        final boolean[] c0Failed = {false};
                        final String[] c0Err = {null};
                        DirectSink c0Sink = new DirectSink() {
                            @Override public int getTargetSampleRate(int detectedRate) {
                                return sink.getTargetSampleRate(detectedRate);
                            }
                            @Override public void onStart(int sampleRate) {
                                if (!isCancelled(myEpoch)) {
                                    c0Started[0] = true;
                                    sink.onStart(sampleRate);
                                }
                            }
                            @Override public void onPcmAvailable(byte[] pcm, int offset, int length) {
                                if (!isCancelled(myEpoch) && pcm != null && length > 0
                                        && offset >= 0 && length <= pcm.length - offset) {
                                    c0PcmBytes[0] += length;
                                    sink.onPcmAvailable(pcm, offset, length);
                                }
                            }
                            @Override public void onDone() {
                            }
                            @Override public void onError(String message) {
                                c0Failed[0] = true;
                                c0Err[0] = message;
                            }
                        };
                        boolean handled = false;
                        SynthesisLimiter.PermitPool pool0 = null;
                        try {
                            pool0 = SynthesisLimiter.acquirePool(engineKey, effConcurrency);
                            if (isCancelled(myEpoch)) {
                                for (int j = 1; j < futures.size(); j++) {
                                    SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                                }
                                return;
                            }
                            String chunk0 = chunks.get(0);
                            if (isPlainHttpEngine(engine)) {
                                handled = tryStreamPlainHttpWav(speed, pitch, chunk0, c0Sink, myEpoch, false);
                            } else if (config.providerType == CloudTtsProviderType.FISHAUDIO) {
                                handled = tryStreamFishAudioPcm(speed, chunk0, c0Sink, myEpoch, false);
                            } else if (config.providerType == CloudTtsProviderType.GEMINI) {
                                handled = tryStreamGeminiPcm(chunk0, c0Sink, myEpoch, false);
                            } else if (config.providerType == CloudTtsProviderType.OPENAI
                                    || config.providerType == CloudTtsProviderType.OPENAI_COMPAT) {
                                handled = tryStreamOpenAiWav(speed, chunk0, c0Sink, myEpoch, false);
                            }
                        } finally {
                            SynthesisLimiter.releasePool(pool0);
                        }
                        if (c0Failed[0] && !isCancelled(myEpoch)) {
                            for (int j = 1; j < futures.size(); j++) {
                                SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                            }
                            sink.onError(c0Err[0] != null ? c0Err[0] : "Cloud TTS Error");
                            return;
                        }
                        if (isCancelled(myEpoch)) {
                            for (int j = 1; j < futures.size(); j++) {
                                SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                            }
                            return;
                        }
                        if (handled) {
                            if (!isUsableStreamedFirstChunk(c0Started[0], c0PcmBytes[0], c0Failed[0])) {
                                for (int j = 1; j < futures.size(); j++) {
                                    SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                                }
                                sink.onError(c0Failed[0] && !TextUtils.isEmpty(c0Err[0])
                                        ? c0Err[0] : "Cloud TTS first streamed chunk completed without PCM audio");
                                return;
                            }
                            started = true;
                            startIdx = 1;
                        } else if (!isCancelled(myEpoch)) {
                            byte[] c0Bytes = synthesizeInternal(speed, pitch, chunks.get(0), myEpoch);
                            if (c0Bytes != null && c0Bytes.length > 0) {
                                boolean ok = deliverAudioChunkToSink(sink, c0Bytes, true, false, myEpoch, false);
                                if (!ok) {
                                    for (int j = 1; j < futures.size(); j++) {
                                        SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                                    }
                                    return;
                                }
                                started = true;
                                startIdx = 1;
                            } else {
                                for (int j = 1; j < futures.size(); j++) {
                                    SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                                }
                                sink.onError("Cloud TTS returned empty audio");
                                return;
                            }
                        }
                    }

                    for (int i = startIdx; i < chunks.size(); i++) {
                        if (isCancelled(myEpoch)) {
                            for (int j = i; j < futures.size(); j++) {
                                SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                            }
                            return;
                        }
                        byte[] audioBytes = futures.get(i).get(45_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (nextSubmit < chunks.size() && !isCancelled(myEpoch)) {
                            final String chunk = chunks.get(nextSubmit++);
                            futures.add(SynthesisLimiter.submitPreSynthesis(engineKey, effConcurrency, () -> {
                                if (isCancelled(myEpoch)) return new byte[0];
                                return synthesizeInternal(speed, pitch, chunk, myEpoch);
                            }));
                        }
                        if (isCancelled(myEpoch)) {
                            for (int j = i + 1; j < futures.size(); j++) {
                                SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                            }
                            return;
                        }
                        if (audioBytes != null && audioBytes.length > 0) {
                            boolean ok = deliverAudioChunkToSink(sink, audioBytes, !started, i == chunks.size() - 1, myEpoch, false);
                            if (!ok && !isCancelled(myEpoch)) {
                                byte[] retryBytes = synthesizeDirect(speed, pitch, chunks.get(i), myEpoch);
                                if (retryBytes != null && retryBytes.length > 0) {
                                    ok = deliverAudioChunkToSink(sink, retryBytes, !started, i == chunks.size() - 1, myEpoch, true);
                                } else {
                                    sink.onError("云端返回全静音无效音频");
                                }
                            }
                            if (!ok) {
                                for (int j = i + 1; j < futures.size(); j++) {
                                    SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                                }
                                return;
                            }
                            started = true;
                        } else {
                            // Every text chunk is required. Skipping an empty middle
                            // chunk would silently produce incomplete speech while the
                            // final chunk could still report a successful completion.
                            for (int j = i + 1; j < futures.size(); j++) {
                                SynthesisLimiter.cancelPreSynthesis(futures.get(j));
                            }
                            sink.onError("Cloud TTS returned empty audio for chunk " + (i + 1));
                            return;
                        }
                    }
                } catch (java.util.concurrent.TimeoutException te) {
                    for (java.util.concurrent.Future<byte[]> fut : futures) {
                        SynthesisLimiter.cancelPreSynthesis(fut);
                    }
                    if (!isCancelled(myEpoch)) {
                        sink.onError("云端分段合成超时 (45s)");
                    }
                } catch (Exception e) {
                    for (java.util.concurrent.Future<byte[]> fut : futures) {
                        SynthesisLimiter.cancelPreSynthesis(fut);
                    }
                    if (!isCancelled(myEpoch)) {
                        Throwable cause = e.getCause() != null ? e.getCause() : e;
                        sink.onError(cause.getMessage() != null ? cause.getMessage() : "Cloud TTS Error");
                    }
                }
                return;
            }

            SynthesisLimiter.PermitPool pool = null;
            try {
                pool = SynthesisLimiter.acquirePool(engineKey, effConcurrency);
                if (isCancelled(myEpoch)) return;
                if (isPlainHttpEngine(engine) && tryStreamPlainHttpWav(speed, pitch, speakable, sink, myEpoch, true)) {
                    return;
                }
                if (config.providerType == CloudTtsProviderType.FISHAUDIO
                        && !isPlainHttpEngine(engine)
                        && tryStreamFishAudioPcm(speed, speakable, sink, myEpoch, true)) {
                    return;
                }
                if (config.providerType == CloudTtsProviderType.GEMINI
                        && !isPlainHttpEngine(engine)
                        && tryStreamGeminiPcm(speakable, sink, myEpoch, true)) {
                    return;
                }
                if ((config.providerType == CloudTtsProviderType.OPENAI
                        || config.providerType == CloudTtsProviderType.OPENAI_COMPAT)
                        && !isPlainHttpEngine(engine)
                        && tryStreamOpenAiWav(speed, speakable, sink, myEpoch, true)) {
                    return;
                }
                byte[] audioBytes = synthesizeInternal(speed, pitch, speakable, myEpoch);
                if (isCancelled(myEpoch)) return;
                if (audioBytes == null || audioBytes.length == 0) {
                    sink.onError("Cloud TTS returned empty audio");
                    return;
                }
                if (!deliverAudioChunkToSink(sink, audioBytes, true, true, myEpoch, false) && !isCancelled(myEpoch)) {
                    byte[] retryBytes = synthesizeDirect(speed, pitch, speakable, myEpoch);
                    if (!isCancelled(myEpoch)) {
                        if (retryBytes != null && retryBytes.length > 0) {
                            deliverAudioChunkToSink(sink, retryBytes, true, true, myEpoch, true);
                        } else {
                            sink.onError("云端返回全静音无效音频");
                        }
                    }
                }
            } catch (Exception e) {
                if (!isCancelled(myEpoch)) {
                    sink.onError(e.getMessage() != null ? e.getMessage() : "Cloud TTS Error");
                }
            } finally {
                SynthesisLimiter.releasePool(pool);
            }
        } finally {
            activeJobs.decrementAndGet();
        }
    }

    private boolean deliverAudioChunkToSink(DirectSink sink, byte[] wavOrPcm, boolean isFirstChunk, boolean finishStream, long epoch, boolean reportError) {
        if (isCancelled(epoch)) return false;
        if (sink == null || wavOrPcm == null || wavOrPcm.length == 0) {
            if (reportError && sink != null) sink.onError("Cloud TTS returned empty audio");
            return false;
        }
        byte[] pcm;
        int sampleRate = 24000;
        WavData wavData = tryParseWavToPcm16Mono(wavOrPcm);
        if (wavData != null) {
            if (wavData.pcm.length == 0) {
                if (reportError) sink.onError("WAV 音频缺少有效 data 块");
                return false;
            }
            pcm = wavData.pcm;
            sampleRate = wavData.sampleRate;
        } else {
            if (context == null) {
                if (reportError) sink.onError("缺少上下文，无法解码压缩音频");
                return false;
            }
            int[] decodedRate = new int[] { sampleRate };
            byte[] decodedPcm = decodeCompressedAudioToPcm(context, wavOrPcm, decodedRate);
            if (decodedPcm == null || decodedPcm.length == 0) {
                if (reportError) sink.onError("云端音频解码失败");
                return false;
            }
            pcm = decodedPcm;
            sampleRate = decodedRate[0];
        }
        if (isCancelled(epoch)) return false;
        int evenLen = pcm.length & ~1;
        if (evenLen <= 0) {
            if (reportError) sink.onError("Cloud TTS returned empty audio");
            return false;
        }
        if (evenLen != pcm.length) pcm = Arrays.copyOf(pcm, evenLen);
        if (isAllZeroPcm16(pcm)) {
            if (reportError) sink.onError("云端返回全静音无效音频");
            return false;
        }
        int targetRate = sink.getTargetSampleRate(sampleRate);
        if (sampleRate != targetRate && pcm.length >= 4) {
            pcm = resamplePcm16Mono(pcm, sampleRate, targetRate);
        }

        applyEdgeFadePcm16Mono(pcm, targetRate, isFirstChunk, finishStream);
        if (isCancelled(epoch)) return false;
        if (isFirstChunk) sink.onStart(targetRate);
        sink.onPcmAvailable(pcm, 0, pcm.length);
        if (finishStream && !isCancelled(epoch)) sink.onDone();
        return true;
    }

    @Override
    public void d(float speed, float pitch, String text, final g callback) {
        if (callback == null) return;
        final Method writeMethod;
        try {
            writeMethod = callback.getClass().getMethod("w", int.class, byte[].class);
        } catch (Throwable t) {
            invokeCallbackError(callback, "Audio delivery failed: " + t.getMessage());
            return;
        }
        synthesizeToSink(speed, pitch, text, new DirectSink() {
            @Override
            public int getTargetSampleRate(int fallbackRate) {
                return resolveTargetSampleRate(callback);
            }

            @Override
            public void onStart(int sampleRate) {
                invokeCallbackStart(callback);
            }

            @Override
            public void onPcmAvailable(byte[] pcm, int offset, int length) {
                try {
                    byte[] slice = (offset == 0 && length == pcm.length)
                            ? pcm : Arrays.copyOfRange(pcm, offset, offset + length);
                    writeMethod.invoke(callback, slice.length, slice);
                } catch (Throwable t) {
                    invokeCallbackError(callback, "Audio delivery failed: " + t.getMessage());
                }
            }

            @Override
            public void onDone() {
                finishAudioCallback(callback);
            }

            @Override
            public void onError(String message) {
                invokeCallbackError(callback, message);
            }
        });
    }
    static java.util.List<String> splitBySentence(String text, int maxChunkLen, boolean splitEverySentence, int commaFallbackLen) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (TextUtils.isEmpty(text)) return out;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return out;
        int hardLimit = maxChunkLen > 0 ? maxChunkLen : 350;
        int softLimit = commaFallbackLen > 0 ? commaFallbackLen : hardLimit;
        if (!splitEverySentence) {
            if (trimmed.length() <= hardLimit) {
                out.add(trimmed);
                return out;
            }
            java.util.List<String> sentences = splitBySentence(trimmed, hardLimit, true, softLimit);
            java.util.List<String> packed = new java.util.ArrayList<>();
            StringBuilder buf = new StringBuilder();
            for (String s : sentences) {
                if (buf.length() == 0) {
                    buf.append(s);
                } else if (buf.length() + s.length() <= hardLimit) {
                    buf.append(s);
                } else {
                    packed.add(buf.toString());
                    buf.setLength(0);
                    buf.append(s);
                }
            }
            if (buf.length() > 0) {
                packed.add(buf.toString());
            }
            if (packed.isEmpty()) packed.add(trimmed);
            return packed;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            cur.append(ch);
            boolean isHardBreak = (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '；' || ch == '!' || ch == '?');
            boolean isSoftBreak = (ch == '，' || ch == ',' || ch == '、');
            boolean shouldCut = (isHardBreak && cur.length() >= 12)
                    || (isSoftBreak && cur.length() >= softLimit)
                    || cur.length() >= softLimit + 50;
            if (shouldCut) {
                while (i + 1 < trimmed.length()) {
                    char nextCh = trimmed.charAt(i + 1);
                    if (nextCh == '”' || nextCh == '」' || nextCh == '』' || nextCh == '"' || nextCh == '’'
                            || nextCh == '…' || nextCh == '。' || nextCh == '！' || nextCh == '？'
                            || nextCh == '!' || nextCh == '?') {
                        cur.append(nextCh);
                        i++;
                    } else {
                        break;
                    }
                }
                String seg = cur.toString().trim();
                if (!seg.isEmpty()) {
                    if (sanitizeSpeakable(seg).isEmpty()) {
                        if (!out.isEmpty()) {
                            int last = out.size() - 1;
                            out.set(last, out.get(last) + seg);
                        }
                    } else {
                        out.add(seg);
                    }
                }
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            String tail = cur.toString().trim();
            if (!tail.isEmpty()) {
                if (!out.isEmpty() && (tail.length() < 12 || sanitizeSpeakable(tail).isEmpty())) {
                    int last = out.size() - 1;
                    out.set(last, out.get(last) + tail);
                } else if (!sanitizeSpeakable(tail).isEmpty()) {
                    out.add(tail);
                }
            }
        }
        if (out.isEmpty()) out.add(trimmed);
        return out;
    }

    static java.util.List<String> splitLongTextForConcurrency(String text, int maxChunkLen) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (TextUtils.isEmpty(text)) return out;
        String trimmed = text.trim();
        if (trimmed.length() <= 36) {
            out.add(trimmed);
            return out;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            cur.append(ch);
            boolean isFirst = out.isEmpty();
            boolean isHardBreak = (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '；' || ch == '!' || ch == '?');
            boolean isSoftBreak = (ch == '，' || ch == ',' || ch == '、');
            boolean shouldCut = isFirst
                    ? ((isHardBreak && cur.length() >= 12) || (isSoftBreak && cur.length() >= 18) || cur.length() >= 34)
                    : ((isHardBreak && cur.length() >= 30) || (isSoftBreak && cur.length() >= maxChunkLen) || cur.length() >= maxChunkLen + 40);
            if (shouldCut) {
                String seg = cur.toString().trim();
                if (!seg.isEmpty()) {
                    if (sanitizeSpeakable(seg).isEmpty()) {
                        if (!out.isEmpty()) {
                            int last = out.size() - 1;
                            out.set(last, out.get(last) + seg);
                        }
                    } else {
                        out.add(seg);
                    }
                }
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            String tail = cur.toString().trim();
            if (!tail.isEmpty()) {
                if (!out.isEmpty() && (tail.length() < 12 || sanitizeSpeakable(tail).isEmpty())) {
                    int last = out.size() - 1;
                    out.set(last, out.get(last) + tail);
                } else if (!sanitizeSpeakable(tail).isEmpty()) {
                    out.add(tail);
                }
            }
        }
        if (out.isEmpty()) out.add(trimmed);
        return out;
    }

    public static String enrollAlibabaVoice(CloudTtsConfig cfg, String dataUrl, String preferredName) throws Exception {
        String base = cleanBaseUrl(cfg.effectiveBaseUrl());
        String url = base.endsWith("/customization") ? base : base + "/services/audio/tts/customization";
        String rawModel = !TextUtils.isEmpty(cfg.model) ? cfg.model.trim() : "qwen-audio-3.1-tts-flash";
        boolean isLegacyQwen3 = rawModel.startsWith("qwen3-tts");
        String targetModel = isLegacyQwen3 ? "qwen-audio-3.1-tts-flash" : rawModel;
        String safeName = !TextUtils.isEmpty(preferredName)
                ? preferredName.replaceAll("[^a-zA-Z0-9]", "").toLowerCase(Locale.US)
                : "";
        if (TextUtils.isEmpty(safeName)) {
            safeName = "mtts" + UUID.randomUUID().toString().substring(0, 6);
        }
        if (safeName.length() > 10) safeName = safeName.substring(0, 10);

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + cfg.apiKey);
        headers.put("Content-Type", "application/json; charset=utf-8");

        JSONObject input = new JSONObject()
                .put("action", "create_voice")
                .put("target_model", targetModel)
                .put("prefix", safeName)
                .put("audio", dataUrl);
        JSONObject body = new JSONObject()
                .put("model", "voice-enrollment")
                .put("input", input);

        CloudAiTtsEngine helper = new CloudAiTtsEngine(null, new Engine(), null);
        String respStr = new String(
                helper.executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        JSONObject resp = new JSONObject(respStr);
        JSONObject output = resp.optJSONObject("output");
        String voiceId = output != null ? output.optString("voice_id", "") : "";
        if (TextUtils.isEmpty(voiceId) && output != null) {
            voiceId = output.optString("voice", "");
        }
        if (TextUtils.isEmpty(voiceId)) {
            throw new IOException("阿里云音色复刻未返回 voice_id：" + respStr);
        }

        for (int i = 0; i < 20; i++) {
            JSONObject qBody = new JSONObject()
                    .put("model", "voice-enrollment")
                    .put("input", new JSONObject().put("action", "query_voice").put("voice_id", voiceId));
            String qStr = new String(
                    helper.executeBytes("POST", url, headers, qBody.toString().getBytes(StandardCharsets.UTF_8)),
                    StandardCharsets.UTF_8);
            JSONObject qOut = new JSONObject(qStr).optJSONObject("output");
            String status = qOut != null ? qOut.optString("status", "") : "";
            if ("OK".equalsIgnoreCase(status)) {
                return voiceId;
            }
            if (!TextUtils.isEmpty(status) && !"DEPLOYING".equalsIgnoreCase(status)) {
                throw new IOException("阿里云音色部署失败，状态：" + status);
            }
            sleepQuietly(1000L);
        }
        return voiceId;
    }

    public static String testConnection(CloudTtsConfig testConfig) {
        return testConnection(null, testConfig);
    }

    public static String testConnection(Context ctx, CloudTtsConfig testConfig) {
        long start = System.currentTimeMillis();
        try {
            Engine dummy = new Engine();
            dummy.type = testConfig.providerType.engineType;
            dummy.url = testConfig.baseUrl;
            dummy.param = testConfig.toParamJson();
            CloudAiTtsEngine engine = new CloudAiTtsEngine(ctx, dummy, null);
            byte[] result = engine.synthesizeInternal(1.0f, 1.0f, "连接测试成功");
            long cost = System.currentTimeMillis() - start;
            if (result != null && result.length > 0) {
                return "连接成功（耗时 " + cost + " ms，音频 " + result.length + " 字节）";
            }
            return "连接失败：返回音频为空";
        } catch (Exception e) {
            return "连接失败：" + e.getMessage();
        }
    }

    private byte[] synthesizeInternal(float speed, float pitch, String text) throws Exception {
        return synthesizeInternal(speed, pitch, text, -1L);
    }

    private byte[] synthesizeInternal(float speed, float pitch, String text, long epoch) throws Exception {
        if (isCancelled(epoch)) throw new IOException("Cancelled");
        long t0 = System.currentTimeMillis();
        STAT_REQUESTS.incrementAndGet();
        try {
            byte[] out = synthesizeDirect(speed, pitch, text, epoch);
            STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
            return out;
        } catch (Exception ex) {
            STAT_ERRORS.incrementAndGet();
            LAST_ERROR = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            throw ex;
        }
    }

    public static boolean shouldUseCloudEngine(Engine engine) {
        if (engine == null) return false;
        if (CloudTtsProviderType.isCloudType(engine.type)) return true;
        return isPlainHttpEngine(engine);
    }

    public static boolean isPlainHttpEngine(Engine engine) {
        if (engine == null || engine.url == null || engine.url.trim().isEmpty()) return false;
        if (CloudTtsProviderType.isCloudType(engine.type)) return false;
        String u = engine.url.trim();
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return false;
        if (u.contains("<js>") || u.contains("@js:")) return false;
        int optIdx = u.indexOf(",{");
        if (optIdx > 0) {
            String optJson = u.substring(optIdx + 1).trim();
            try {
                JSONObject obj = new JSONObject(optJson);
                String method = obj.optString("method", "GET").trim();
                if (!"GET".equalsIgnoreCase(method) && !method.isEmpty()) return false;
                if (obj.has("body") && !obj.isNull("body")) return false;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    static boolean isLocalLoopbackUrl(String url) {
        if (url == null) return false;
        String low = url.trim().toLowerCase(Locale.US);
        return low.contains("://127.0.0.1") || low.contains("://localhost") || low.contains("://[::1]");
    }

    private static boolean isLocalLoopbackEngine(Engine engine, CloudTtsConfig cfg) {
        if (engine != null && isLocalLoopbackUrl(engine.url)) return true;
        return cfg != null && isLocalLoopbackUrl(cfg.baseUrl);
    }

    public static float normalizeHttpSpeed(float speed) {
        if (speed <= 0f) return 1.0f;
        float ratio = speed > 5.0f ? (speed / 50.0f) : speed;
        return Math.max(0.25f, Math.min(4.0f, ratio));
    }

    public static float normalizePitchRatio(float pitch) {
        if (pitch <= 0f) return 1.0f;
        float ratio = pitch > 5.0f ? (pitch / 50.0f) : pitch;
        return Math.max(0.25f, Math.min(2.0f, ratio));
    }

    private byte[] callPlainHttp(float speed, float pitch, String text) throws Exception {
        final long requestEpoch = runEpoch.get();
        String rawTpl = engine != null && engine.url != null ? engine.url.trim() : "";
        int readTimeoutMs = 30000;
        int optIdx = rawTpl.indexOf(",{");
        if (optIdx > 0) {
            String optJson = rawTpl.substring(optIdx + 1).trim();
            rawTpl = rawTpl.substring(0, optIdx).trim();
            try {
                JSONObject obj = new JSONObject(optJson);
                long t = obj.optLong("timeout", 30000L);
                if (t > 0) readTimeoutMs = (int) Math.max(15000L, Math.min(120000L, t));
            } catch (Throwable ignored) {}
        }
        String encodedText = URLEncoder.encode(text, StandardCharsets.UTF_8.name()).replace("+", "%20");
        String voiceCode = "";
        if (speaker != null) {
            if (!TextUtils.isEmpty(speaker.code) && !speaker.code.equals(engine.code) && !speaker.code.endsWith("_default")) {
                voiceCode = speaker.code;
            } else if (!TextUtils.isEmpty(speaker.param)) {
                voiceCode = speaker.param;
            }
        }
        String encodedVoice = URLEncoder.encode(voiceCode, StandardCharsets.UTF_8.name());
        float normSpeed = normalizeHttpSpeed(speed);
        float normPitch = normalizePitchRatio(pitch);
        String speedStr = String.format(Locale.US, "%.2f", normSpeed);
        String pitchStr = String.format(Locale.US, "%.2f", normPitch);
        String finalUrl = rawTpl
                .replace("{{java.encodeURI(speakText)}}", encodedText)
                .replace("{{speakText}}", encodedText)
                .replace("{{(speakSpeed/50).toFixed(2)}}", speedStr)
                .replace("{{speakSpeed}}", speedStr)
                .replace("{{(speakPitch/50).toFixed(2)}}", pitchStr)
                .replace("{{speakPitch}}", pitchStr)
                .replace("{{pitch}}", pitchStr)
                .replace("{{voiceCode}}", encodedVoice)
                .replace("{{voice}}", encodedVoice);
        if (!finalUrl.contains("voice=") && !TextUtils.isEmpty(voiceCode)) {
            finalUrl += (finalUrl.contains("?") ? "&" : "?") + "voice=" + encodedVoice;
        }
        boolean isLocal = isLocalLoopbackUrl(finalUrl);
        HttpURLConnection conn = (HttpURLConnection) new URL(finalUrl).openConnection();
        if (!registerConnection(conn, requestEpoch)) throw new IOException("Cancelled");
        boolean completedCleanly = false;
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(isLocal ? 2000 : 10000);
            conn.setReadTimeout(readTimeoutMs);
            if (engine != null && !TextUtils.isEmpty(engine.header)) {
                try {
                    JSONObject hdrs = new JSONObject(engine.header.trim());
                    java.util.Iterator<String> keys = hdrs.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        conn.setRequestProperty(k, hdrs.optString(k, ""));
                    }
                } catch (Throwable ignored) {}
            }
            int code = conn.getResponseCode();
            byte[] resp;
            try (InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream()) {
                resp = is != null ? readAllBytes(is) : new byte[0];
            }
            completedCleanly = true;
            if (code < 200 || code >= 300) {
                String msg = resp.length > 0 ? new String(resp, StandardCharsets.UTF_8) : ("HTTP " + code);
                throw new IOException("HTTP " + code + ": " + msg);
            }
            return resp;
        } finally {
            activeConns.remove(conn);
            if (!completedCleanly) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static final class PlainHttpSpec {
        final String url;
        final int readTimeoutMs;
        final boolean isLocal;
        PlainHttpSpec(String url, int readTimeoutMs, boolean isLocal) {
            this.url = url;
            this.readTimeoutMs = readTimeoutMs;
            this.isLocal = isLocal;
        }
    }

    private PlainHttpSpec buildPlainHttpSpec(float speed, float pitch, String text) throws Exception {
        String rawTpl = engine != null && engine.url != null ? engine.url.trim() : "";
        int readTimeoutMs = 30000;
        int optIdx = rawTpl.indexOf(",{");
        if (optIdx > 0) {
            String optJson = rawTpl.substring(optIdx + 1).trim();
            rawTpl = rawTpl.substring(0, optIdx).trim();
            try {
                JSONObject obj = new JSONObject(optJson);
                long t = obj.optLong("timeout", 30000L);
                if (t > 0) readTimeoutMs = (int) Math.max(15000L, Math.min(120000L, t));
            } catch (Throwable ignored) {}
        }
        String encodedText = URLEncoder.encode(text, "UTF-8").replace("+", "%20");
        String voiceCode = "";
        if (speaker != null) {
            if (!TextUtils.isEmpty(speaker.code) && !speaker.code.equals(engine.code) && !speaker.code.endsWith("_default")) {
                voiceCode = speaker.code;
            } else if (!TextUtils.isEmpty(speaker.param)) {
                voiceCode = speaker.param;
            }
        }
        String encodedVoice = URLEncoder.encode(voiceCode, "UTF-8");
        float normSpeed = normalizeHttpSpeed(speed);
        float normPitch = normalizePitchRatio(pitch);
        String speedStr = String.format(Locale.US, "%.2f", normSpeed);
        String pitchStr = String.format(Locale.US, "%.2f", normPitch);
        String finalUrl = rawTpl
                .replace("{{java.encodeURI(speakText)}}", encodedText)
                .replace("{{speakText}}", encodedText)
                .replace("{{(speakSpeed/50).toFixed(2)}}", speedStr)
                .replace("{{speakSpeed}}", speedStr)
                .replace("{{(speakPitch/50).toFixed(2)}}", pitchStr)
                .replace("{{speakPitch}}", pitchStr)
                .replace("{{pitch}}", pitchStr)
                .replace("{{voiceCode}}", encodedVoice)
                .replace("{{voice}}", encodedVoice);
        if (!finalUrl.contains("voice=") && !TextUtils.isEmpty(voiceCode)) {
            finalUrl += (finalUrl.contains("?") ? "&" : "?") + "voice=" + encodedVoice;
        }
        return new PlainHttpSpec(finalUrl, readTimeoutMs, isLocalLoopbackUrl(finalUrl));
    }

    private boolean tryStreamPlainHttpWav(float speed, float pitch, String text, final DirectSink sink, final long epoch, boolean fadeOutOnEnd) throws Exception {
        if (isCancelled(epoch)) return true;
        PlainHttpSpec spec = buildPlainHttpSpec(speed, pitch, text);
        long t0 = System.currentTimeMillis();
        STAT_REQUESTS.incrementAndGet();
        HttpURLConnection conn = (HttpURLConnection) new URL(spec.url).openConnection();
        if (!registerConnection(conn, epoch)) return true;
        boolean completedCleanly = false;
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(spec.isLocal ? 2000 : 10000);
            conn.setReadTimeout(spec.readTimeoutMs);
            if (engine != null && !TextUtils.isEmpty(engine.header)) {
                try {
                    JSONObject hdrs = new JSONObject(engine.header.trim());
                    java.util.Iterator<String> keys = hdrs.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        conn.setRequestProperty(k, hdrs.optString(k, ""));
                    }
                } catch (Throwable ignored) {}
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                byte[] resp;
                try (InputStream err = conn.getErrorStream()) {
                    resp = err != null ? readAllBytes(err) : new byte[0];
                }
                completedCleanly = true;
                String msg = resp.length > 0 ? new String(resp, StandardCharsets.UTF_8) : ("HTTP " + code);
                throw new IOException("HTTP " + code + ": " + msg);
            }
            try (InputStream is = conn.getInputStream()) {
                completedCleanly = streamWavInputStream(is, t0, sink, epoch, fadeOutOnEnd);
            }
            return true;
        } catch (java.net.ConnectException | java.net.SocketTimeoutException netEx) {
            STAT_ERRORS.incrementAndGet();
            String msg = spec.isLocal
                    ? ("无法连接本地 TTS 服务，请确认服务已启动（" + netEx.getMessage() + "）")
                    : (netEx.getMessage() != null ? netEx.getMessage() : netEx.getClass().getSimpleName());
            LAST_ERROR = msg;
            throw new IOException(msg, netEx);
        } finally {
            activeConns.remove(conn);
            if (!completedCleanly || isCancelled(epoch)) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    static final int MAX_BUFFERED_STREAM_AUDIO_BYTES = 32 * 1024 * 1024;

    static void writeBoundedStreamAudio(ByteArrayOutputStream out, byte[] data,
                                        int offset, int length) throws IOException {
        if (out == null || data == null || offset < 0 || length < 0
                || offset > data.length - length) {
            throw new IOException("Invalid streamed audio buffer");
        }
        if (length > MAX_BUFFERED_STREAM_AUDIO_BYTES - out.size()) {
            throw new IOException("Streamed audio exceeds 32 MiB safety limit");
        }
        out.write(data, offset, length);
    }

    private boolean streamWavInputStream(InputStream is, long t0, final DirectSink sink,
                                         final long epoch, boolean fadeOutOnEnd) throws Exception {
            byte[] hdr = new byte[512];
            int hdrRead = 0;
            while (hdrRead < 44) {
                if (isCancelled(epoch)) return true;
                int n = is.read(hdr, hdrRead, hdr.length - hdrRead);
                if (n < 0) break;
                hdrRead += n;
            }
            boolean isWav = hdrRead >= 44
                    && hdr[0] == 'R' && hdr[1] == 'I' && hdr[2] == 'F' && hdr[3] == 'F'
                    && hdr[8] == 'W' && hdr[9] == 'A' && hdr[10] == 'V' && hdr[11] == 'E';
            if (!isWav) {
                ByteArrayOutputStream rest = new ByteArrayOutputStream();
                writeBoundedStreamAudio(rest, hdr, 0, hdrRead);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) >= 0) {
                    if (isCancelled(epoch)) return true;
                    if (n > 0) writeBoundedStreamAudio(rest, buf, 0, n);
                }
                byte[] full = rest.toByteArray();
                STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
                deliverAudioChunkToSink(sink, full, true, fadeOutOnEnd, epoch, true);
                return true;
            }

            ByteBuffer hbb = ByteBuffer.wrap(hdr, 0, hdrRead).order(ByteOrder.LITTLE_ENDIAN);
            int audioFormat = 1;
            int channels = Math.max(1, Math.min(2, hbb.getShort(22) & 0xFFFF));
            int sampleRate = hbb.getInt(24);
            if (sampleRate < 8000 || sampleRate > 96000) sampleRate = 24000;
            int bitsPerSample = hbb.getShort(34) & 0xFFFF;
            int dataOffset = -1;
            int pos = 12;
            while (pos + 8 <= hdrRead) {
                int cSize = hbb.getInt(pos + 4);
                if (hdr[pos] == 'd' && hdr[pos + 1] == 'a' && hdr[pos + 2] == 't' && hdr[pos + 3] == 'a') {
                    dataOffset = pos + 8;
                    break;
                }
                if (cSize < 0) break;
                if (hdr[pos] == 'f' && hdr[pos + 1] == 'm' && hdr[pos + 2] == 't' && hdr[pos + 3] == ' ' && pos + 24 <= hdrRead) {
                    audioFormat = hbb.getShort(pos + 8) & 0xFFFF;
                    int ch = hbb.getShort(pos + 10) & 0xFFFF;
                    if (ch == 1 || ch == 2) channels = ch;
                    int r = hbb.getInt(pos + 12);
                    if (r >= 8000 && r <= 96000) sampleRate = r;
                    bitsPerSample = hbb.getShort(pos + 22) & 0xFFFF;
                }
                pos += 8 + cSize + (cSize & 1);
            }
            if (dataOffset < 0 || (audioFormat != 1 && audioFormat != 3) || (audioFormat == 1 && bitsPerSample != 16) || (audioFormat == 3 && bitsPerSample != 32)) {
                ByteArrayOutputStream rest = new ByteArrayOutputStream();
                writeBoundedStreamAudio(rest, hdr, 0, hdrRead);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) >= 0) {
                    if (isCancelled(epoch)) return true;
                    if (n > 0) writeBoundedStreamAudio(rest, buf, 0, n);
                }
                byte[] full = rest.toByteArray();
                STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
                deliverAudioChunkToSink(sink, full, true, fadeOutOnEnd, epoch, true);
                return true;
            }

            final int targetRate = sink.getTargetSampleRate(sampleRate);
            int frameBytes = channels * (bitsPerSample / 8);



            final Pcm16Framer framer = new Pcm16Framer(sampleRate, targetRate);
            final boolean[] sentAnyRef = {false};
            final Pcm16Framer.Output framerOut = new Pcm16Framer.Output() {
                @Override public void onFirstChunk(int rate) {
                    sentAnyRef[0] = true;
                    if (!isCancelled(epoch)) sink.onStart(rate);
                }
                @Override public void onPcm(byte[] pcm, int off, int len) {
                    if (!isCancelled(epoch)) sink.onPcmAvailable(pcm, off, len);
                }
            };

            byte[] readBuf = new byte[8192];
            byte[] carry = new byte[8];
            int carryLen = 0;

            byte[] initSlice = dataOffset < hdrRead ? Arrays.copyOfRange(hdr, dataOffset, hdrRead) : new byte[0];
            int pass = 0;
            while (true) {
                byte[] rawChunk;
                int rawLength;
                if (pass == 0) {
                    pass = 1;
                    rawChunk = initSlice;
                    rawLength = initSlice.length;
                } else {
                    if (isCancelled(epoch)) return true;
                    int n = is.read(readBuf);
                    if (n < 0) break;
                    // combined is built before the next read, so the reusable read buffer
                    // can be consumed directly without allocating a per-read slice.
                    rawChunk = readBuf;
                    rawLength = n;
                }
                if (rawLength == 0 && carryLen == 0) continue;

                byte[] combined = new byte[carryLen + rawLength];
                if (carryLen > 0) System.arraycopy(carry, 0, combined, 0, carryLen);
                if (rawLength > 0) System.arraycopy(rawChunk, 0, combined, carryLen, rawLength);
                int usable = (combined.length / frameBytes) * frameBytes;
                carryLen = combined.length - usable;
                if (carryLen > 0) System.arraycopy(combined, usable, carry, 0, carryLen);
                if (usable <= 0) continue;

                // For the common mono PCM16 path, frame alignment already makes
                // the combined buffer exact; avoid copying the same bytes once more.
                byte[] pcm = (usable == combined.length)
                        ? combined : Arrays.copyOf(combined, usable);
                if (audioFormat == 3 && bitsPerSample == 32) {
                    int count = pcm.length / 4;
                    byte[] pcm16 = new byte[count * 2];
                    ByteBuffer inF = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
                    ByteBuffer out16 = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN);
                    for (int i = 0; i < count; i++) {
                        float f = Math.max(-1.0f, Math.min(1.0f, inF.getFloat(i * 4)));
                        out16.putShort((short) Math.round(f * 32767.0f));
                    }
                    pcm = pcm16;
                }
                if (channels == 2 && pcm.length >= 4) pcm = stereoToMonoPcm16(pcm);
                if (pcm.length > 0) {
                    framer.push(pcm, 0, pcm.length, framerOut);
                }
            }

            if (!isCancelled(epoch)) {
                framer.finish(framerOut, fadeOutOnEnd);
            }
            if (!isCancelled(epoch)) {
                if (!sentAnyRef[0]) {
                    sink.onError("云端返回空音频");
                    return true;
                }
                sink.onDone();
            }
            STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
            return !isCancelled(epoch);
    }

    private boolean tryStreamOpenAiWav(float speed, String text, final DirectSink sink, final long epoch, boolean fadeOutOnEnd) throws Exception {
        boolean isCompat = (config.providerType == CloudTtsProviderType.OPENAI_COMPAT);
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        if (isCompat && TextUtils.isEmpty(base)) {
            return false;
        }
        String url = base.endsWith("/audio/speech") ? base : base + "/audio/speech";
        float clampedSpeed = Math.max(0.25f, Math.min(4.0f, normalizeHttpSpeed(speed)));
        String voice = resolveVoice(config.providerType);
        String model = config.model != null ? config.model.trim() : "";
        if (TextUtils.isEmpty(model) && !isCompat) {
            model = CloudTtsProviderType.OPENAI.defaultModel;
        }

        JSONObject body = new JSONObject();
        body.put("model", !TextUtils.isEmpty(model) ? model : "default");
        body.put("input", text);
        if (voice.startsWith("voice_")) {
            body.put("voice", new JSONObject().put("id", voice));
        } else {
            body.put("voice", voice);
        }
        body.put("response_format", "wav");
        body.put("speed", clampedSpeed);
        if (!model.startsWith("tts-1") && !TextUtils.isEmpty(config.instructions)) {
            body.put("instructions", config.instructions);
        }

        byte[] bodyBytes = body.toString().getBytes(StandardCharsets.UTF_8);
        long deadlineMs = System.currentTimeMillis() + 15_000L;
        int ioFailures = 0;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (isCancelled(epoch)) return true;
            long t0 = System.currentTimeMillis();
            STAT_REQUESTS.incrementAndGet();
            HttpURLConnection conn = openConnection("POST", url);
            if (!registerConnection(conn, epoch)) return true;
            boolean completedCleanly = false;
            boolean sentAny = false;
            try {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bodyBytes.length);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (!TextUtils.isEmpty(activeApiKey())) {
                    conn.setRequestProperty("Authorization", "Bearer " + activeApiKey());
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String msg = readError(conn);
                    completedCleanly = true;
                    throw new IOException("HTTP " + code + (msg.isEmpty() ? "" : ": " + msg));
                }
                final boolean[] startedRef = {false};
                DirectSink proxySink = new DirectSink() {
                    @Override public int getTargetSampleRate(int preferredRate) { return sink.getTargetSampleRate(preferredRate); }
                    @Override public void onStart(int sampleRate) { startedRef[0] = true; sink.onStart(sampleRate); }
                    @Override public void onPcmAvailable(byte[] pcm, int offset, int len) { sink.onPcmAvailable(pcm, offset, len); }
                    @Override public void onDone() { sink.onDone(); }
                    @Override public void onError(String message) { sink.onError(message); }
                };
                try (InputStream is = conn.getInputStream()) {
                    completedCleanly = streamWavInputStream(is, t0, proxySink, epoch, fadeOutOnEnd);
                }
                sentAny = startedRef[0];
                return true;
            } catch (java.net.SocketTimeoutException tex) {
                ioFailures++;
                if (sentAny || attempt >= 1 || !shouldRetryStreamTimeout(sentAny, isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, 0, 1)) {
                    throw tex;
                }
            } catch (IOException ioe) {
                ioFailures++;
                if (sentAny || attempt >= 1 || !shouldRetryStreamIoError(sentAny, isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, 0, 1)) {
                    throw ioe;
                }
            } finally {
                activeConns.remove(conn);
                if (!completedCleanly || isCancelled(epoch)) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        return true;
    }
    private boolean tryStreamFishAudioPcm(float speed, String text, final DirectSink sink, final long epoch, boolean fadeOutOnEnd) throws Exception {
        java.util.List<String> keys = config.getApiKeyList();
        if (keys.isEmpty()) return false;
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        String url = base.endsWith("/tts") ? base : base + "/tts";
        String voice = resolveVoice(CloudTtsProviderType.FISHAUDIO);
        float clampedSpeed = Math.max(0.5f, Math.min(2.0f, normalizeHttpSpeed(speed)));
        String fishModel = !TextUtils.isEmpty(config.model) ? config.model.trim() : CloudTtsProviderType.FISHAUDIO.defaultModel;

        final int fishSampleRate = 24000;
        JSONObject bodyObj = new JSONObject();
        bodyObj.put("text", text);
        bodyObj.put("format", "pcm");
        bodyObj.put("sample_rate", fishSampleRate);
        bodyObj.put("latency", "balanced");
        bodyObj.put("prosody", new JSONObject().put("speed", clampedSpeed).put("volume", 0));
        if (!TextUtils.isEmpty(voice)) {
            bodyObj.put("reference_id", voice);
        }
        byte[] payload = bodyObj.toString().getBytes(StandardCharsets.UTF_8);

        String slotKey = (engine != null && !TextUtils.isEmpty(engine.code)) ? engine.code : config.providerType.engineType;
        Integer stored = ACTIVE_KEY_INDEX.get(slotKey);
        int startIdx = stored != null ? Math.floorMod(stored, keys.size()) : 0;
        long deadlineMs = System.currentTimeMillis() + 12_000L;
        int ioFailures = 0;
        final long reqStartMs = System.currentTimeMillis();

        for (int offset = 0; offset < keys.size(); offset++) {
            if (isCancelled(epoch)) {
                lastMetrics.endReason = "CANCEL";
                return true;
            }
            if (offset > 0) lastMetrics.keySwitched = true;
            int keyIdx = (startIdx + offset) % keys.size();
            String apiKey = keys.get(keyIdx);
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(8_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(payload.length);
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("model", fishModel);
            if (!registerConnection(conn, epoch)) return true;
            final boolean[] sentAnyRef = {false};
            boolean completedCleanly = false;
            try {
                try (java.io.OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String errBody = "";
                    try (java.io.InputStream es = conn.getErrorStream()) {
                        if (es != null) {
                            ByteArrayOutputStream ebos = new ByteArrayOutputStream();
                            byte[] eb = new byte[1024];
                            int en;
                            while ((en = es.read(eb)) > 0 && ebos.size() < 4096) ebos.write(eb, 0, en);
                            errBody = new String(ebos.toByteArray(), StandardCharsets.UTF_8);
                        }
                    } catch (Throwable ignored) {}
                    IOException httpEx = new IOException("HTTP " + code + (TextUtils.isEmpty(errBody) ? "" : ": " + errBody));
                    if ((shouldRetryStreamHttpStatus(code) || isQuotaOrAuthError(httpEx)) && offset < keys.size() - 1) {
                        continue;
                    }
                    if (code == 400 || code == 404 || code == 405 || code == 501) {
                        return false;
                    }
                    throw httpEx;
                }
                long t0 = System.currentTimeMillis();
                final int targetRate = Math.max(8000, sink.getTargetSampleRate(fishSampleRate));
                final Pcm16Framer framer = new Pcm16Framer(fishSampleRate, targetRate);
                final Pcm16Framer.Output framerOut = new Pcm16Framer.Output() {
                    @Override public void onFirstChunk(int rate) {
                        sentAnyRef[0] = true;
                        lastMetrics.firstPcmMs = System.currentTimeMillis() - reqStartMs;
                        if (!isCancelled(epoch)) sink.onStart(rate);
                    }
                    @Override public void onPcm(byte[] pcm, int off, int len) {
                        if (!isCancelled(epoch)) {
                            lastMetrics.pcmBytes += len;
                            sink.onPcmAvailable(pcm, off, len);
                        }
                    }
                };
                byte[] readBuf = new byte[8192];
                try (java.io.InputStream is = conn.getInputStream()) {
                    int n;
                    while ((n = is.read(readBuf)) >= 0) {
                        if (isCancelled(epoch)) {
                            lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                            lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                            lastMetrics.endReason = "CANCEL";
                            return true;
                        }
                        if (n > 0) framer.push(readBuf, 0, n, framerOut);
                    }
                }
                if (!isCancelled(epoch)) {
                    framer.finish(framerOut, fadeOutOnEnd);
                }
                lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                if (isCancelled(epoch)) {
                    lastMetrics.endReason = "CANCEL";
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    return true;
                }
                if (!sentAnyRef[0]) {
                    lastMetrics.failPhase = "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = "ERROR";
                    sink.onError("云端返回空音频");
                    return true;
                }
                ACTIVE_KEY_INDEX.put(slotKey, keyIdx);
                lastMetrics.failPhase = "NONE";
                lastMetrics.endReason = "OK";
                completedCleanly = true;
                sink.onDone();
                STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
                return true;
            } catch (java.net.SocketTimeoutException tex) {
                ioFailures++;
                if (!shouldRetryStreamTimeout(sentAnyRef[0], isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, offset, keys.size())) {
                    lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = isCancelled(epoch) ? "CANCEL" : "TIMEOUT";
                    throw tex;
                }
            } catch (IOException ioe) {
                ioFailures++;
                if (!shouldRetryStreamIoError(sentAnyRef[0], isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, offset, keys.size())) {
                    lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = isCancelled(epoch) ? "CANCEL" : "DISCONNECT";
                    throw ioe;
                }
            } finally {
                activeConns.remove(conn);
                if (!completedCleanly || isCancelled(epoch)) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    private byte[] synthesizeDirect(float speed, float pitch, String text, long epoch) throws Exception {
        if (isPlainHttpEngine(engine)) {
            return callPlainHttp(speed, pitch, text);
        }
        java.util.List<String> keys = config.getApiKeyList();
        if (keys.isEmpty()) {
            if (TextUtils.isEmpty(config.baseUrl)) {
                throw new IOException("请先填写 " + config.providerType.displayName + " 的 API Key");
            }
            return synthesizeOnceWithKey(speed, pitch, text, epoch, "");
        }
        if (keys.size() == 1) {
            return synthesizeOnceWithKey(speed, pitch, text, epoch, keys.get(0));
        }
        String slotKey = (engine != null && !TextUtils.isEmpty(engine.code)) ? engine.code : config.providerType.engineType;
        Integer stored = ACTIVE_KEY_INDEX.get(slotKey);
        int startIdx = stored != null ? Math.floorMod(stored, keys.size()) : 0;
        Exception lastEx = null;
        final long deadlineMs = System.currentTimeMillis() + 14_000L;
        int timeoutFailures = 0;
        for (int offset = 0; offset < keys.size(); offset++) {
            if (isCancelled(epoch)) throw new IOException("Cancelled");
            if (offset > 0 && System.currentTimeMillis() >= deadlineMs) {
                throw lastEx != null ? lastEx : new java.net.SocketTimeoutException("Multi-key timeout budget exceeded");
            }
            int idx = (startIdx + offset) % keys.size();
            try {
                byte[] out = synthesizeOnceWithKey(speed, pitch, text, epoch, keys.get(idx));
                ACTIVE_KEY_INDEX.put(slotKey, idx);
                return out;
            } catch (Exception ex) {
                lastEx = ex;
                if (isTimeoutException(ex)) {
                    timeoutFailures++;
                    if (timeoutFailures >= 2 || System.currentTimeMillis() >= deadlineMs || offset == keys.size() - 1) {
                        throw ex;
                    }
                    continue;
                }
                if ((!isQuotaOrAuthError(ex) && !isTransientGatewayOrNetError(ex)) || offset == keys.size() - 1) {
                    throw ex;
                }
            }
        }
        throw lastEx != null ? lastEx : new IOException("所有 API Key 均已失效或额度耗尽");
    }

    private byte[] synthesizeOnceWithKey(float speed, float pitch, String text, long epoch, String key) throws Exception {
        String prev = threadActiveKey.get();
        threadActiveKey.set(key);
        try {
            switch (config.providerType) {
                case OPENAI:
                case OPENAI_COMPAT:
                    return callOpenAi(speed, text);
                case GEMINI:
                    return callGemini(text);
                case MIMO:
                    return callMimo(text, epoch);
                case FISHAUDIO:
                    return callFishAudio(speed, text);
                case VOLCENGINE:
                    return callVolcengine(speed, pitch, text);
                case AZURE:
                    return callAzure(speed, pitch, text);
                case ALIBABA:
                    return callAlibabaDashScope(speed, pitch, text, epoch);
                case POLLY:
                    return callAwsPolly(text);
                case ZHIPU:
                    return callZhipu(speed, text);
                default:
                    return callOpenAi(speed, text);
            }
        } finally {
            if (prev != null) threadActiveKey.set(prev);
            else threadActiveKey.remove();
        }
    }

    public static String normalizeEndpointForCache(String url) {
        if (url == null) return "";
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    public static String buildAudioIdentity(Engine eng, Speaker spk, CloudTtsConfig cfg) {
        String engName = (eng != null && eng.name != null) ? eng.name.trim() : "";
        String engCode = (eng != null && eng.code != null) ? eng.code.trim() : "";
        String engType = (eng != null && eng.type != null) ? eng.type.trim() : "";
        String engParam = (eng != null && eng.param != null) ? eng.param.trim() : "";
        String engHeader = (eng != null && eng.header != null) ? eng.header.trim() : "";
        String spkParam = (spk != null && spk.param != null) ? spk.param.trim() : "";
        String spkLocale = (spk != null && spk.locale != null) ? spk.locale.trim() : "";
        String spkCode = (spk != null && spk.code != null) ? spk.code.trim() : "";
        String spkName = (spk != null && spk.name != null) ? spk.name.trim() : "";
        String spkType = spk != null ? String.valueOf(spk.type) : "";
        String engineMeta = engCode + "|" + engType + "|" + engParam + "|" + engHeader;
        String speakerMeta = spkCode + "|" + spkName + "|" + spkType;
        if (cfg != null) {
            String prov = cfg.providerType != null ? cfg.providerType.name() : "";
            String endpoint = normalizeEndpointForCache(cfg.effectiveBaseUrl());
            if ((endpoint == null || endpoint.isEmpty()) && eng != null && eng.url != null) {
                endpoint = normalizeEndpointForCache(eng.url);
            }
            String mod = cfg.model != null ? cfg.model.trim() : "";
            String vox = cfg.voice != null ? cfg.voice.trim() : "";
            String sty = cfg.style != null ? cfg.style.trim() : "";
            String inst = cfg.instructions != null ? cfg.instructions.trim() : "";
            String ref = cfg.referenceAudioBase64 != null ? cfg.referenceAudioBase64.trim() : "";
            String region = cfg.region != null ? cfg.region.trim() : "";
            String appId = cfg.appId != null ? cfg.appId.trim() : "";
            return engName + "|" + engineMeta + "|" + prov + "|" + endpoint + "|" + mod + "|" + vox
                    + "|" + spkParam + "|" + spkLocale + "|" + speakerMeta + "|" + sty + "|" + inst
                    + "|" + ref + "|" + region + "|" + appId;
        }
        String engUrl = (eng != null && eng.url != null) ? normalizeEndpointForCache(eng.url) : "";
        return engName + "|" + engineMeta + "|" + engUrl + "|" + spkParam + "|" + spkLocale + "|" + speakerMeta;
    }


    private float[] resolvePostSpeedPitch(float speed, float pitch) {
        float normSpeed = normalizeHttpSpeed(speed);
        float normPitch = normalizePitchRatio(pitch);
        if (isPlainHttpEngine(engine)) {
            String rawTpl = (engine != null && engine.url != null) ? engine.url : "";
            boolean hasSpeed = rawTpl.contains("speakSpeed") || rawTpl.contains("{{speed}}");
            boolean hasPitch = rawTpl.contains("speakPitch") || rawTpl.contains("{{pitch}}");
            return new float[]{hasSpeed ? 1.0f : normSpeed, hasPitch ? 1.0f : normPitch};
        }
        CloudTtsProviderType pt = config != null ? config.providerType : null;
        if (pt == null) return new float[]{1.0f, normPitch};
        switch (pt) {
            case OPENAI:
            case OPENAI_COMPAT: {
                float nativeSpd = Math.max(0.25f, Math.min(4.0f, normSpeed));
                return new float[]{normSpeed / nativeSpd, normPitch};
            }
            case FISHAUDIO:
            case ZHIPU: {
                float nativeSpd = Math.max(0.5f, Math.min(2.0f, normSpeed));
                return new float[]{normSpeed / nativeSpd, normPitch};
            }
            case AZURE: {
                float nativeSpd = Math.max(0.5f, Math.min(2.0f, normSpeed));
                float nativePit = Math.max(0.05f, Math.min(2.0f, normPitch));
                return new float[]{normSpeed / nativeSpd, normPitch / nativePit};
            }
            case VOLCENGINE: {
                float nativeSpd = Math.max(0.2f, Math.min(3.0f, normSpeed));
                float nativePit = Math.max(0.1f, Math.min(3.0f, normPitch));
                return new float[]{normSpeed / nativeSpd, normPitch / nativePit};
            }
            case ALIBABA: {
                String model = config.model != null ? config.model.trim().toLowerCase(Locale.US) : "";
                if (model.startsWith("qwen-audio-") || model.startsWith("cosyvoice-")) {
                    float nativeSpd = Math.max(0.5f, Math.min(2.0f, normSpeed));
                    float nativePit = Math.max(0.5f, Math.min(2.0f, normPitch));
                    return new float[]{normSpeed / nativeSpd, normPitch / nativePit};
                }
                return new float[]{normSpeed, normPitch};
            }
            case GEMINI:
            case MIMO:
            case POLLY:
                return new float[]{normSpeed, normPitch};
            default:
                return new float[]{1.0f, normPitch};
        }
    }

    /** All engines now honor speed (natively or via Sonic post-processing). */
    public static float cacheKeySpeed(Engine engine, CloudTtsConfig cfg, float speed) {
        return speed;
    }

    /** All engines now honor pitch (natively or via Sonic post-processing). */
    public static float cacheKeyPitch(Engine engine, CloudTtsConfig cfg, float pitch) {
        return pitch;
    }

    public static String getStatsSummary(Context ctx) {
        long req = STAT_REQUESTS.get();
        long err = STAT_ERRORS.get();
        long avgMs = req > 0 ? (STAT_TOTAL_MS.get() / req) : 0;
        CloudPcmCache.DiskStats cacheStats = CloudPcmCache.getDiskStats(ctx);
        long hits = TtsDiagnostics.getCacheHits();
        long misses = TtsDiagnostics.getCacheMisses();
        long cacheAttempts = hits + misses;
        String hitRate = cacheAttempts > 0
                ? String.format(Locale.US, "%.0f%% (%d/%d)", (hits * 100.0) / cacheAttempts, hits, cacheAttempts)
                : "0/0";
        String errText = TextUtils.isEmpty(LAST_ERROR) ? "无" : LAST_ERROR;
        return "总云端请求：" + req + " 次\n"
                + "本地缓存命中：" + hitRate + "\n"
                + "失败次数：" + err + " 次\n"
                + "平均网络耗时：" + avgMs + " ms\n"
                + "PCM 磁盘缓存：" + cacheStats.entries + " 条（" + (cacheStats.bytes / 1024) + " KB）\n"
                + "最近错误：" + errText;
    }

    public static int clearAudioCache(Context ctx) {
        int deleted = CloudPcmCache.clear(ctx);
        if (ctx == null) return deleted;
        File legacyDir = new File(ctx.getCacheDir(), "cloud_tts_cache");
        File[] legacyFiles = legacyDir.listFiles();
        if (legacyFiles != null) {
            for (File file : legacyFiles) {
                if (file.isFile() && file.delete()) deleted++;
            }
        }
        return deleted;
    }

    private static String cleanBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        int commaIdx = s.indexOf(",={");
        if (commaIdx < 0) {
            commaIdx = s.indexOf(",{");
        }
        if (commaIdx > 0) {
            s = s.substring(0, commaIdx).trim();
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private String resolveVoice(CloudTtsProviderType type) {
        String v = config.voice != null ? config.voice.trim() : "";
        if (type != CloudTtsProviderType.OPENAI && "alloy".equalsIgnoreCase(v)) {
            return type.defaultVoice;
        }
        if (TextUtils.isEmpty(v)) {
            return type.defaultVoice;
        }
        return v;
    }

    // 1. OpenAiCloudTtsProvider (supports both official OpenAI and OpenAI-compatible 3rd-party endpoints)
    private byte[] callOpenAi(float speed, String text) throws Exception {
        boolean isCompat = (config.providerType == CloudTtsProviderType.OPENAI_COMPAT);
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        if (isCompat && TextUtils.isEmpty(base)) {
            throw new IOException("请先填写 OpenAI 兼容协议的 Base URL（例如 http://192.168.1.9:8080/v1）");
        }
        String url = base.endsWith("/audio/speech") ? base : base + "/audio/speech";
        float clampedSpeed = Math.max(0.25f, Math.min(4.0f, normalizeHttpSpeed(speed)));
        String voice = resolveVoice(config.providerType);
        String model = config.model != null ? config.model.trim() : "";
        if (TextUtils.isEmpty(model) && !isCompat) {
            model = CloudTtsProviderType.OPENAI.defaultModel;
        }

        JSONObject body = new JSONObject();
        body.put("model", !TextUtils.isEmpty(model) ? model : "default");
        body.put("input", text);
        if (voice.startsWith("voice_")) {
            body.put("voice", new JSONObject().put("id", voice));
        } else {
            body.put("voice", voice);
        }
        body.put("response_format", "wav");
        body.put("speed", clampedSpeed);
        if (!model.startsWith("tts-1") && !TextUtils.isEmpty(config.instructions)) {
            body.put("instructions", config.instructions);
        }

        Map<String, String> headers = new HashMap<>();
        if (!TextUtils.isEmpty(activeApiKey())) {
            headers.put("Authorization", "Bearer " + activeApiKey());
        }
        headers.put("Content-Type", "application/json; charset=utf-8");
        return executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // 智谱 GLM-TTS (https://open.bigmodel.cn/api/paas/v4/audio/speech)
    private byte[] callZhipu(float speed, String text) throws Exception {
        String key = activeApiKey();
        if (TextUtils.isEmpty(key)) {
            throw new IOException("请先填写智谱开放平台 API Key");
        }
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        if (TextUtils.isEmpty(base)) {
            base = CloudTtsProviderType.ZHIPU.defaultBaseUrl;
        }
        String url = base.endsWith("/audio/speech") ? base : (base + "/audio/speech");
        float clampedSpeed = Math.max(0.5f, Math.min(2.0f, normalizeHttpSpeed(speed)));
        String voice = resolveVoice(CloudTtsProviderType.ZHIPU);
        String model = config.model != null ? config.model.trim() : "";
        if (TextUtils.isEmpty(model)) {
            model = CloudTtsProviderType.ZHIPU.defaultModel;
        }

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("input", text);
        body.put("voice", !TextUtils.isEmpty(voice) ? voice : CloudTtsProviderType.ZHIPU.defaultVoice);
        body.put("speed", clampedSpeed);
        body.put("volume", 1.0);
        body.put("response_format", "wav");

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + key);
        headers.put("Content-Type", "application/json; charset=utf-8");
        return executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // 2. GeminiCloudTtsProvider
    private byte[] callGemini(String text) throws Exception {
        try {
            return callGeminiOnce(text, false);
        } catch (IOException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "";
            if (msg.contains("finishReason=OTHER")) {
                String stripped = text.replaceAll("^[\\s“”\"'「」『』]+|[\\s“”\"'「」『』]+$", "").trim();
                if (!stripped.isEmpty()) {
                    return callGeminiOnce(stripped, true);
                }
            }
            throw e;
        }
    }

    private JSONObject buildGeminiRequestBody(String text, boolean simplePrompt, String model, String voice) throws Exception {
        JSONObject part = new JSONObject();
        if (model.contains("3.8")) {
            // gemini-3.8-flash-tts treats parts[].text strictly as verbatim transcript;
            // turn-level style belongs in speechMetadata.style.
            part.put("text", text);
            if (!simplePrompt && !TextUtils.isEmpty(config.instructions)) {
                part.put("speechMetadata", new JSONObject().put("style", config.instructions.trim()));
            }
        } else {
            StringBuilder prompt = new StringBuilder();
            if (simplePrompt) {
                prompt.append("Read aloud naturally: ").append(text);
            } else {
                prompt.append("Synthesize the following transcript as speech.\n");
                if (!TextUtils.isEmpty(config.instructions)) {
                    prompt.append("### DIRECTOR'S NOTES\n").append(config.instructions.trim()).append("\n");
                }
                prompt.append("### TRANSCRIPT\n").append(text);
            }
            part.put("text", prompt.toString());
        }

        JSONObject voiceConfig = new JSONObject()
                .put("prebuiltVoiceConfig", new JSONObject().put("voiceName", voice));
        JSONObject genConfig = new JSONObject()
                .put("responseModalities", new JSONArray().put("AUDIO"))
                .put("speechConfig", new JSONObject().put("voiceConfig", voiceConfig));

        return new JSONObject()
                .put("contents", new JSONArray().put(
                        new JSONObject().put("parts", new JSONArray().put(part))))
                .put("generationConfig", genConfig);
    }

    private static int parseGeminiSampleRate(String mimeType) {
        if (TextUtils.isEmpty(mimeType)) return 24000;
        int rateIdx = mimeType.toLowerCase(Locale.US).indexOf("rate=");
        if (rateIdx >= 0) {
            try {
                String tail = mimeType.substring(rateIdx + 5).split("[;\\s]")[0];
                int parsed = Integer.parseInt(tail);
                if (parsed >= 8000 && parsed <= 96000) return parsed;
            } catch (Throwable ignored) {}
        }
        return 24000;
    }

    private static int findWavDataOffset(byte[] buf) {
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

    private static final class GeminiSseState {
        Pcm16Framer framer;
        boolean headerChecked = false;
        boolean unsupportedCodec = false;
        String finishReason = "";
    }

    private void processGeminiSseEvent(String jsonText, DirectSink sink, GeminiSseState st,
                                       Pcm16Framer.Output framerOut) throws Exception {
        if (TextUtils.isEmpty(jsonText) || "[DONE]".equals(jsonText)) return;
        JSONObject chunk = new JSONObject(jsonText);
        JSONArray cands = chunk.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return;
        JSONObject cand = cands.getJSONObject(0);
        String fr = cand.optString("finishReason", "");
        if (!TextUtils.isEmpty(fr)) st.finishReason = fr;
        JSONObject content = cand.optJSONObject("content");
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        if (parts == null) return;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject pObj = parts.optJSONObject(i);
            JSONObject inline = pObj != null ? pObj.optJSONObject("inlineData") : null;
            if (inline == null) continue;
            String b64 = inline.optString("data", "");
            if (TextUtils.isEmpty(b64)) continue;
            String mime = inline.optString("mimeType", "audio/pcm").toLowerCase(Locale.US);
            // A stream cannot safely switch codecs after PCM has already been
            // emitted: decoding MP3 bytes as PCM would corrupt the remaining audio.
            if (isUnsupportedGeminiCodec(mime)) {
                st.unsupportedCodec = true;
                return;
            }
            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
            if (!st.headerChecked) {
                st.headerChecked = true;
                int srcRate = parseGeminiSampleRate(mime);
                int wavSkip = findWavDataOffset(raw);
                if (wavSkip > 0 && wavSkip < raw.length) {
                    raw = Arrays.copyOfRange(raw, wavSkip, raw.length);
                }
                int targetRate = Math.max(8000, sink.getTargetSampleRate(srcRate));
                st.framer = new Pcm16Framer(srcRate, targetRate);
            }
            if (raw.length > 0 && st.framer != null) {
                st.framer.push(raw, 0, raw.length, framerOut);
            }
        }
    }

    private boolean tryStreamGeminiPcm(String text, final DirectSink sink, final long epoch, boolean fadeOutOnEnd) throws Exception {
        java.util.List<String> keys = config.getApiKeyList();
        if (keys.isEmpty()) return false;
        String base = cleanBaseUrl(config.effectiveBaseUrl()).replaceFirst("/openai$", "");
        String rawModel = !TextUtils.isEmpty(config.model) ? config.model.trim() : CloudTtsProviderType.GEMINI.defaultModel;
        String model = rawModel.startsWith("models/") ? rawModel.substring(7) : rawModel;
        String url = base + "/models/" + model + ":streamGenerateContent?alt=sse";
        String voice = resolveVoice(CloudTtsProviderType.GEMINI);
        byte[] payload = buildGeminiRequestBody(text, false, model, voice).toString().getBytes(StandardCharsets.UTF_8);

        String slotKey = (engine != null && !TextUtils.isEmpty(engine.code)) ? engine.code : config.providerType.engineType;
        Integer stored = ACTIVE_KEY_INDEX.get(slotKey);
        int startIdx = stored != null ? Math.floorMod(stored, keys.size()) : 0;
        long deadlineMs = System.currentTimeMillis() + 22_000L;
        int ioFailures = 0;
        final long reqStartMs = System.currentTimeMillis();

        for (int offset = 0; offset < keys.size(); offset++) {
            if (isCancelled(epoch)) {
                lastMetrics.endReason = "CANCEL";
                return true;
            }
            if (offset > 0) lastMetrics.keySwitched = true;
            int keyIdx = (startIdx + offset) % keys.size();
            String apiKey = keys.get(keyIdx);
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(10_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(payload.length);
            conn.setRequestProperty("x-goog-api-key", apiKey);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            if (!registerConnection(conn, epoch)) return true;
            final boolean[] sentAnyRef = {false};
            boolean completedCleanly = false;
            try {
                try (java.io.OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String errBody = "";
                    try (java.io.InputStream es = conn.getErrorStream()) {
                        if (es != null) {
                            ByteArrayOutputStream ebos = new ByteArrayOutputStream();
                            byte[] eb = new byte[1024];
                            int en;
                            while ((en = es.read(eb)) > 0 && ebos.size() < 4096) ebos.write(eb, 0, en);
                            errBody = new String(ebos.toByteArray(), StandardCharsets.UTF_8);
                        }
                    } catch (Throwable ignored) {}
                    IOException httpEx = new IOException("HTTP " + code + (TextUtils.isEmpty(errBody) ? "" : ": " + errBody));
                    if ((shouldRetryStreamHttpStatus(code) || isQuotaOrAuthError(httpEx)) && offset < keys.size() - 1) {
                        continue;
                    }
                    if (code == 404 || code == 405 || code == 501) {
                        return false;
                    }
                    throw httpEx;
                }
                long t0 = System.currentTimeMillis();
                final Pcm16Framer.Output framerOut = new Pcm16Framer.Output() {
                    @Override public void onFirstChunk(int rate) {
                        sentAnyRef[0] = true;
                        lastMetrics.firstPcmMs = System.currentTimeMillis() - reqStartMs;
                        if (!isCancelled(epoch)) sink.onStart(rate);
                    }
                    @Override public void onPcm(byte[] pcm, int off, int len) {
                        if (!isCancelled(epoch)) {
                            lastMetrics.pcmBytes += len;
                            sink.onPcmAvailable(pcm, off, len);
                        }
                    }
                };
                final GeminiSseState st = new GeminiSseState();

                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    StringBuilder eventData = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (isCancelled(epoch)) {
                            lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                            lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                            lastMetrics.endReason = "CANCEL";
                            return true;
                        }
                        if (line.isEmpty()) {
                            if (eventData.length() > 0) {
                                processGeminiSseEvent(eventData.toString().trim(), sink, st, framerOut);
                                eventData.setLength(0);
                                if (st.unsupportedCodec) {
                                    if (!canFallbackAfterUnsupportedGeminiCodec(sentAnyRef[0])) {
                                        sink.onError("Gemini stream changed to an unsupported audio codec after PCM output began");
                                        return true;
                                    }
                                    return false;
                                }
                            }
                            continue;
                        }
                        if (line.startsWith("data:")) {
                            if (eventData.length() > 0) eventData.append('\n');
                            eventData.append(line.substring(5).trim());
                        }
                    }
                    if (eventData.length() > 0 && !isCancelled(epoch)) {
                        processGeminiSseEvent(eventData.toString().trim(), sink, st, framerOut);
                        if (st.unsupportedCodec) {
                            if (!canFallbackAfterUnsupportedGeminiCodec(sentAnyRef[0])) {
                                sink.onError("Gemini stream changed to an unsupported audio codec after PCM output began");
                                return true;
                            }
                            return false;
                        }
                    }
                }

                if (!isCancelled(epoch) && st.framer != null) {
                    st.framer.finish(framerOut, fadeOutOnEnd);
                }
                if (isCancelled(epoch)) {
                    lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = "CANCEL";
                    return true;
                }
                if (!sentAnyRef[0]) {
                    return false;
                }
                ACTIVE_KEY_INDEX.put(slotKey, keyIdx);
                lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                lastMetrics.failPhase = "NONE";
                lastMetrics.endReason = "OK";
                completedCleanly = true;
                sink.onDone();
                STAT_TOTAL_MS.addAndGet(System.currentTimeMillis() - t0);
                return true;
            } catch (java.net.SocketTimeoutException tex) {
                ioFailures++;
                if (!shouldRetryStreamTimeout(sentAnyRef[0], isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, offset, keys.size())) {
                    lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = isCancelled(epoch) ? "CANCEL" : "TIMEOUT";
                    throw tex;
                }
            } catch (IOException ioe) {
                ioFailures++;
                if (!shouldRetryStreamIoError(sentAnyRef[0], isCancelled(epoch), ioFailures,
                        System.currentTimeMillis(), deadlineMs, offset, keys.size())) {
                    lastMetrics.totalMs = System.currentTimeMillis() - reqStartMs;
                    lastMetrics.failPhase = sentAnyRef[0] ? "AFTER_FIRST_PCM" : "BEFORE_FIRST_PCM";
                    lastMetrics.endReason = isCancelled(epoch) ? "CANCEL" : "DISCONNECT";
                    throw ioe;
                }
            } finally {
                activeConns.remove(conn);
                if (!completedCleanly || isCancelled(epoch)) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    private byte[] callGeminiOnce(String text, boolean simplePrompt) throws Exception {
        String base = cleanBaseUrl(config.effectiveBaseUrl()).replaceFirst("/openai$", "");
        String rawModel = !TextUtils.isEmpty(config.model) ? config.model.trim() : CloudTtsProviderType.GEMINI.defaultModel;
        String model = rawModel.startsWith("models/") ? rawModel.substring(7) : rawModel;
        String url = base + "/models/" + model + ":generateContent";
        String voice = resolveVoice(CloudTtsProviderType.GEMINI);
        JSONObject body = buildGeminiRequestBody(text, simplePrompt, model, voice);

        Map<String, String> headers = new HashMap<>();
        headers.put("x-goog-api-key", activeApiKey());
        headers.put("Content-Type", "application/json; charset=utf-8");

        String jsonStr = new String(
                executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        JSONObject resp = new JSONObject(jsonStr);
        JSONArray candidates = resp.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            throw new IOException("Gemini 未返回候选结果：" + jsonStr);
        }
        JSONObject firstCand = candidates.getJSONObject(0);
        JSONObject content = firstCand.optJSONObject("content");
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        JSONObject inlineData = null;
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p != null && p.has("inlineData")) {
                    inlineData = p.optJSONObject("inlineData");
                    break;
                }
            }
        }
        if (inlineData == null || TextUtils.isEmpty(inlineData.optString("data"))) {
            String reason = firstCand.optString("finishReason", "UNKNOWN");
            throw new IOException("Gemini 未返回音频数据 (finishReason=" + reason + ")");
        }
        String mimeType = inlineData.optString("mimeType", "audio/pcm").toLowerCase(Locale.US);
        byte[] raw = Base64.decode(inlineData.getString("data"), Base64.DEFAULT);
        if (mimeType.contains("wav") || mimeType.contains("mpeg") || mimeType.contains("mp3")) {
            return raw;
        }
        int sampleRate = 24000;
        int rateIdx = mimeType.indexOf("rate=");
        if (rateIdx >= 0) {
            try {
                String tail = mimeType.substring(rateIdx + 5).split("[;\\s]")[0];
                int parsed = Integer.parseInt(tail);
                if (parsed >= 8000 && parsed <= 96000) sampleRate = parsed;
            } catch (Throwable ignored) {}
        }
        return pcm16MonoToWav(raw, sampleRate);
    }

    // 3. MimoCloudTtsProvider
    static boolean isMimoCloneParam(String param) {
        if (param == null) return false;
        String p = param.trim();
        return p.startsWith("cloud_file:") || p.startsWith("data:audio/") || p.length() > 128;
    }

    public static String resolveMimoEffectiveModel(String configuredModel, String speakerParam, String refAudioBase64) {
        if (isMimoCloneParam(speakerParam)) {
            return "mimo-v2.5-tts-voiceclone";
        }
        if (speakerParam != null && !speakerParam.trim().isEmpty()) {
            String trimmedSp = speakerParam.trim();
            if (trimmedSp.startsWith("design:") || "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(configuredModel)) {
                return "mimo-v2.5-tts-voicedesign";
            }
            return CloudTtsProviderType.MIMO.defaultModel;
        }
        if (isMimoCloneParam(refAudioBase64)) {
            return "mimo-v2.5-tts-voiceclone";
        }
        return (configuredModel == null || configuredModel.trim().isEmpty())
                ? CloudTtsProviderType.MIMO.defaultModel : configuredModel.trim();
    }

    private byte[] callMimo(String text, long epoch) throws Exception {
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        String url = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        String spkParam = (speaker != null && !TextUtils.isEmpty(speaker.param)) ? speaker.param.trim() : "";
        String model = resolveMimoEffectiveModel(config.model, spkParam, config.referenceAudioBase64);
        boolean isVoiceClone = "mimo-v2.5-tts-voiceclone".equalsIgnoreCase(model);
        boolean isVoiceDesign = "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(model);

        JSONArray messages = new JSONArray();
        if (isVoiceDesign) {
            String spDesign = spkParam.startsWith("design:") ? spkParam.substring("design:".length()).trim() : spkParam;
            String designPrompt = !TextUtils.isEmpty(spDesign)
                    ? spDesign
                    : (!TextUtils.isEmpty(config.instructions)
                            ? config.instructions.trim()
                            : "清晰自然、富有感染力的人声");
            messages.put(new JSONObject().put("role", "user").put("content", designPrompt));
        } else if (!TextUtils.isEmpty(config.instructions)) {
            messages.put(new JSONObject().put("role", "user").put("content", config.instructions.trim()));
        }
        String expression = !TextUtils.isEmpty(config.style) ? "(" + config.style.trim() + ")" : "";
        messages.put(new JSONObject().put("role", "assistant").put("content", expression + text));

        if (isVoiceClone || isVoiceDesign) {
            JSONObject audioObj = new JSONObject().put("format", "wav");
            if (isVoiceClone) {
                String refAudio = isMimoCloneParam(spkParam)
                        ? spkParam
                        : (!TextUtils.isEmpty(config.referenceAudioBase64)
                                ? config.referenceAudioBase64.trim()
                                : resolveVoice(CloudTtsProviderType.MIMO));
                if (!TextUtils.isEmpty(refAudio) && refAudio.startsWith("cloud_file:")) {
                    refAudio = readCloneAudioFile(context, refAudio.substring("cloud_file:".length()));
                }
                if (TextUtils.isEmpty(refAudio)
                        || "mimo_default".equalsIgnoreCase(refAudio)
                        || "alloy".equalsIgnoreCase(refAudio)) {
                    throw new IOException("MiMo 声音克隆请先选择 MP3 / WAV 参考音频");
                }
                if (!refAudio.startsWith("data:audio/mpeg;base64,")
                        && !refAudio.startsWith("data:audio/wav;base64,")) {
                    refAudio = "data:audio/wav;base64," + refAudio;
                }
                audioObj.put("voice", refAudio);
            }
            JSONObject body = new JSONObject()
                    .put("model", model)
                    .put("messages", messages)
                    .put("audio", audioObj)
                    .put("stream", false);

            Map<String, String> headers = new HashMap<>();
            headers.put("api-key", activeApiKey());
            headers.put("Content-Type", "application/json; charset=utf-8");

            String jsonStr = new String(
                    executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8)),
                    StandardCharsets.UTF_8);
            JSONObject resp = new JSONObject(jsonStr);
            JSONObject msg = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
            JSONObject audioRes = msg.optJSONObject("audio");
            if (audioRes == null || TextUtils.isEmpty(audioRes.optString("data"))) {
                String refusal = msg.optString("content", "");
                throw new IOException("MiMo 未返回音频（可能触发内容风控）" + (!TextUtils.isEmpty(refusal) ? "：" + refusal : ""));
            }
            return Base64.decode(audioRes.getString("data"), Base64.DEFAULT);
        }

        JSONObject body = new JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("audio", new JSONObject().put("format", "pcm16").put("voice", resolveVoice(CloudTtsProviderType.MIMO)))
                .put("stream", true);

        ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
        byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
        IOException lastSseErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (isCancelled(epoch)) throw new IOException("Cancelled");
            pcmOut.reset();
            HttpURLConnection conn = openConnection("POST", url);
            conn.setFixedLengthStreamingMode(payloadBytes.length);
            conn.setRequestProperty("api-key", activeApiKey());
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!registerConnection(conn, epoch)) throw new IOException("Cancelled");
            boolean completedCleanly = false;
            try {
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payloadBytes);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    long retryAfterMs = parseRetryAfterMs(conn, code);
                    IOException err = new IOException("HTTP " + code + ": " + readError(conn));
                    boolean hasBackup = config.getApiKeyList().size() > 1;
                boolean retryable = (code == 502 || code == 503 || code == 504 || (code == 429 && !hasBackup));
                    if (!retryable || attempt == 2) throw err;
                    lastSseErr = err;
                    sleepQuietly(retryAfterMs > 0 ? retryAfterMs : (attempt == 0 ? 450L : 1100L));
                    continue;
                }
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null && !isCancelled(epoch)) {
                        if (!line.startsWith("data:")) continue;
                        String payload = line.substring(5).trim();
                        if (payload.isEmpty() || "[DONE]".equals(payload)) {
                            if ("[DONE]".equals(payload)) break;
                            continue;
                        }
                        JSONObject chunk = new JSONObject(payload);
                        JSONArray choices = chunk.optJSONArray("choices");
                        if (choices == null || choices.length() == 0) continue;
                        JSONObject first = choices.getJSONObject(0);
                        JSONObject delta = first.optJSONObject("delta");
                        if (delta == null) delta = first.optJSONObject("message");
                        if (delta == null) continue;
                        JSONObject audioObj = delta.optJSONObject("audio");
                        if (audioObj != null && audioObj.has("data") && !audioObj.isNull("data")) {
                            String b64 = audioObj.optString("data", "");
                            if (!b64.isEmpty()) {
                                pcmOut.write(Base64.decode(b64, Base64.DEFAULT));
                            }
                        }
                    }
                }
                lastSseErr = null;
                completedCleanly = !isCancelled(epoch);
                break;
            } catch (IOException ioe) {
                lastSseErr = ioe;
                boolean canRetry = !isCancelled(epoch) && attempt < 2 && pcmOut.size() == 0
                        && (ioe instanceof java.net.SocketTimeoutException
                            || ioe instanceof java.io.EOFException
                            || ioe instanceof java.net.SocketException);
                if (!canRetry) throw ioe;
                sleepQuietly(attempt == 0 ? 450L : 1100L);
            } finally {
                activeConns.remove(conn);
                if (!completedCleanly || isCancelled(epoch)) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        if (lastSseErr != null && pcmOut.size() == 0) throw lastSseErr;
        if (pcmOut.size() == 0) {
            throw new IOException("MiMo TTS 没有返回音频数据");
        }
        return pcm16MonoToWav(pcmOut.toByteArray(), 24000);
    }

    private static String readCloneAudioFile(Context ctx, String fileName) throws IOException {
        if (ctx == null || TextUtils.isEmpty(fileName)) {
            throw new IOException("无法读取本地参考音频文件（缺少上下文）");
        }
        java.io.File dir = new java.io.File(ctx.getFilesDir(), "cloud_clone_audio");
        String safeName = new java.io.File(fileName).getName();
        java.io.File f = new java.io.File(dir, safeName);
        if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath() + java.io.File.separator)) {
            throw new IOException("非法参考音频路径");
        }
        if (!f.isFile()) {
            throw new IOException("参考音频文件不存在，请重新选择：" + safeName);
        }
        try (java.io.InputStream is = new java.io.FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // 4. Fish Audio (https://docs.fish.audio/api-reference/endpoint/openapi-v1/text-to-speech)
    private byte[] callFishAudio(float speed, String text) throws Exception {
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        String url = base.endsWith("/tts") ? base : base + "/tts";
        String voice = resolveVoice(CloudTtsProviderType.FISHAUDIO);
        float clampedSpeed = Math.max(0.5f, Math.min(2.0f, normalizeHttpSpeed(speed)));

        JSONObject body = new JSONObject();
        body.put("text", text);
        body.put("format", "wav");
        body.put("prosody", new JSONObject().put("speed", clampedSpeed).put("volume", 0));
        if (!TextUtils.isEmpty(voice)) {
            body.put("reference_id", voice);
        }

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + activeApiKey());
        headers.put("Content-Type", "application/json; charset=utf-8");
        String fishModel = !TextUtils.isEmpty(config.model) ? config.model.trim() : CloudTtsProviderType.FISHAUDIO.defaultModel;
        headers.put("model", fishModel);
        return executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // 5. AzureSpeechCloudTtsProvider
    private byte[] callAzure(float speed, float pitch, String text) throws Exception {
        String base = cleanBaseUrl(config.baseUrl);
        if (TextUtils.isEmpty(base)) {
            String region = !TextUtils.isEmpty(config.region) ? config.region.trim() : "eastasia";
            base = "https://" + region + ".tts.speech.microsoft.com";
        }
        String url = base + "/cognitiveservices/v1";
        String voice = resolveVoice(CloudTtsProviderType.AZURE);
        String[] parts = voice.split("-");
        String locale = parts.length >= 2 ? (parts[0] + "-" + parts[1]) : "zh-CN";
        float normSpeed = Math.max(0.5f, Math.min(2.0f, normalizeHttpSpeed(speed)));
        float normPitch = normalizePitchRatio(pitch);
        int pitchPct = Math.max(-100, Math.min(100, Math.round((normPitch - 1.0f) * 100)));
        String pitchStr = (pitchPct >= 0 ? "+" : "") + pitchPct + "%";
        String rateStr = String.format(Locale.US, "%.2f", normSpeed);
        String prosody = "<prosody rate=\"" + rateStr + "\" pitch=\"" + pitchStr + "\" volume=\"0%\">"
                + escapeXml(text) + "</prosody>";
        String inner = !TextUtils.isEmpty(config.style)
                ? "<mstts:express-as style=\"" + escapeXml(config.style) + "\">" + prosody + "</mstts:express-as>"
                : prosody;
        String ssml = "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" "
                + "xmlns:mstts=\"https://www.w3.org/2001/mstts\" xml:lang=\"" + escapeXml(locale) + "\">"
                + "<voice name=\"" + escapeXml(voice) + "\">" + inner + "</voice></speak>";

        Map<String, String> headers = new HashMap<>();
        headers.put("Ocp-Apim-Subscription-Key", activeApiKey());
        headers.put("X-Microsoft-OutputFormat", "riff-24khz-16bit-mono-pcm");
        headers.put("Content-Type", "application/ssml+xml; charset=utf-8");
        headers.put("User-Agent", "MultiTTS");
        return executeBytes("POST", url, headers, ssml.getBytes(StandardCharsets.UTF_8));
    }

    // 6. AlibabaCloudTtsProvider (Qwen-Audio SpeechSynthesizer + Qwen3 SSE fallback)
    private byte[] callAlibabaDashScope(float speed, float pitch, String text, long epoch) throws Exception {
        String base = cleanBaseUrl(config.effectiveBaseUrl());
        String model = TextUtils.isEmpty(config.model) ? CloudTtsProviderType.ALIBABA.defaultModel : config.model.trim();
        String voice = resolveVoice(CloudTtsProviderType.ALIBABA);
        if (model.startsWith("qwen-audio-") || model.startsWith("cosyvoice-")) {
            String synthUrl = base.endsWith("/SpeechSynthesizer") ? base : base + "/services/audio/tts/SpeechSynthesizer";
            String qwenAudioVoice = ("Cherry".equalsIgnoreCase(voice) && model.startsWith("qwen-audio-"))
                    ? "longanhuan_v3.1"
                    : voice;
            JSONObject input = new JSONObject()
                    .put("text", text)
                    .put("voice", qwenAudioVoice)
                    .put("format", "wav")
                    .put("sample_rate", 24000);
            if (!TextUtils.isEmpty(config.instructions)) {
                input.put("instruction", config.instructions.trim());
            }
            float aliRate = Math.max(0.5f, Math.min(2.0f, normalizeHttpSpeed(speed)));
            float aliPitch = Math.max(0.5f, Math.min(2.0f, normalizePitchRatio(pitch)));
            JSONObject parameters = new JSONObject()
                    .put("rate", aliRate)
                    .put("pitch", aliPitch);
            JSONObject body = new JSONObject().put("model", model).put("input", input).put("parameters", parameters);
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer " + activeApiKey());
            headers.put("Content-Type", "application/json; charset=utf-8");
            String respStr = new String(
                    executeBytes("POST", synthUrl, headers, body.toString().getBytes(StandardCharsets.UTF_8)),
                    StandardCharsets.UTF_8);
            JSONObject output = new JSONObject(respStr).optJSONObject("output");
            JSONObject audio = output != null ? output.optJSONObject("audio") : null;
            String audioUrl = audio != null ? audio.optString("url", "") : "";
            if (!TextUtils.isEmpty(audioUrl)) {
                return executeBytes("GET", audioUrl, new HashMap<>(), null);
            }
            String b64 = audio != null ? audio.optString("data", "") : "";
            if (!TextUtils.isEmpty(b64)) {
                return Base64.decode(b64, Base64.DEFAULT);
            }
            throw new IOException("阿里云百炼未返回音频：" + respStr);
        }
        String url = base.endsWith("/generation") ? base : base + "/services/aigc/multimodal-generation/generation";

        JSONObject input = new JSONObject()
                .put("text", text)
                .put("voice", voice)
                .put("language_type", "Auto");
        if (!TextUtils.isEmpty(config.instructions) && model.toLowerCase(Locale.US).contains("instruct")) {
            input.put("instructions", config.instructions.trim());
        }
        JSONObject body = new JSONObject().put("model", model).put("input", input);

        ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
        String fallbackUrl = "";
        byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
        IOException lastAliErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (isCancelled(epoch)) throw new IOException("Cancelled");
            pcmOut.reset();
            fallbackUrl = "";
            HttpURLConnection conn = openConnection("POST", url);
            conn.setFixedLengthStreamingMode(payloadBytes.length);
            conn.setRequestProperty("Authorization", "Bearer " + activeApiKey());
            conn.setRequestProperty("X-DashScope-SSE", "enable");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!registerConnection(conn, epoch)) throw new IOException("Cancelled");
            boolean completedCleanly = false;
            try {
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payloadBytes);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    long retryAfterMs = parseRetryAfterMs(conn, code);
                    IOException err = new IOException("HTTP " + code + ": " + readError(conn));
                    boolean retryable = (code == 429 || code == 502 || code == 503 || code == 504);
                    if (!retryable || attempt == 2) throw err;
                    lastAliErr = err;
                    sleepQuietly(retryAfterMs > 0 ? retryAfterMs : (attempt == 0 ? 450L : 1100L));
                    continue;
                }
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null && !isCancelled(epoch)) {
                        if (!line.startsWith("data:")) continue;
                        String payload = line.substring(5).trim();
                        if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
                        try {
                            JSONObject json = new JSONObject(payload);
                            JSONObject output = json.optJSONObject("output");
                            JSONObject audio = output != null ? output.optJSONObject("audio") : null;
                            if (audio != null) {
                                String b64 = audio.optString("data", "");
                                if (!b64.isEmpty()) {
                                    pcmOut.write(Base64.decode(b64, Base64.DEFAULT));
                                }
                                String u = audio.optString("url", "");
                                if (!u.isEmpty()) fallbackUrl = u;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                lastAliErr = null;
                completedCleanly = !isCancelled(epoch);
                break;
            } catch (IOException ioe) {
                lastAliErr = ioe;
                boolean canRetry = !isCancelled(epoch) && attempt < 2 && pcmOut.size() == 0 && TextUtils.isEmpty(fallbackUrl)
                        && (ioe instanceof java.net.SocketTimeoutException
                            || ioe instanceof java.io.EOFException
                            || ioe instanceof java.net.SocketException);
                if (!canRetry) throw ioe;
                sleepQuietly(attempt == 0 ? 450L : 1100L);
            } finally {
                activeConns.remove(conn);
                if (!completedCleanly || isCancelled(epoch)) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        if (lastAliErr != null && pcmOut.size() == 0 && TextUtils.isEmpty(fallbackUrl)) throw lastAliErr;
        if (pcmOut.size() > 0) {
            return pcm16MonoToWav(pcmOut.toByteArray(), 24000);
        }
        if (!TextUtils.isEmpty(fallbackUrl)) {
            return executeBytes("GET", fallbackUrl, new HashMap<>(), null);
        }
        throw new IOException("阿里云百炼 TTS 没有返回音频数据");
    }

    // 7. AwsPollyCloudTtsProvider (AWS SigV4)
    private byte[] callAwsPolly(String text) throws Exception {
        String region = !TextUtils.isEmpty(config.region) ? config.region.trim() : "us-east-1";
        String base = cleanBaseUrl(config.baseUrl);
        if (TextUtils.isEmpty(base)) {
            base = "https://polly." + region + ".amazonaws.com";
        }
        String url = base + "/v1/speech";
        String engineName = TextUtils.isEmpty(config.model) ? "neural" : config.model.trim();
        String voice = resolveVoice(CloudTtsProviderType.POLLY);

        byte[] bodyBytes = new JSONObject()
                .put("Engine", engineName)
                .put("OutputFormat", "pcm")
                .put("Text", text)
                .put("TextType", "text")
                .put("VoiceId", voice)
                .toString()
                .getBytes(StandardCharsets.UTF_8);

        SimpleDateFormat dfTime = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US);
        dfTime.setTimeZone(TimeZone.getTimeZone("UTC"));
        SimpleDateFormat dfDate = new SimpleDateFormat("yyyyMMdd", Locale.US);
        dfDate.setTimeZone(TimeZone.getTimeZone("UTC"));
        Date now = new Date();
        String amzDate = dfTime.format(now);
        String date = dfDate.format(now);

        URI uri = new URI(url);
        String payloadHash = sha256Hex(bodyBytes);
        String canonicalHeaders = "host:" + uri.getHost() + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
        String canonicalRequest = "POST\n"
                + (TextUtils.isEmpty(uri.getRawPath()) ? "/" : uri.getRawPath()) + "\n"
                + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadHash;
        String scope = date + "/" + region + "/polly/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        byte[] kDate = hmacSha256(("AWS4" + config.secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, "polly");
        byte[] kSigning = hmacSha256(kService, "aws4_request");
        String signature = bytesToHex(hmacSha256(kSigning, stringToSign));

        Map<String, String> headers = new HashMap<>();
        headers.put("Host", uri.getHost());
        headers.put("X-Amz-Date", amzDate);
        headers.put("X-Amz-Content-Sha256", payloadHash);
        headers.put("Content-Type", "application/json; charset=utf-8");
        headers.put("Authorization", "AWS4-HMAC-SHA256 Credential=" + activeApiKey() + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature);

        byte[] pcm = executeBytes("POST", url, headers, bodyBytes);
        return pcm16MonoToWav(pcm, 16000);
    }

    // 8. VolcengineCloudTtsProvider
    private byte[] callVolcengine(float speed, float pitch, String text) throws Exception {
        String url = cleanBaseUrl(config.effectiveBaseUrl());
        float speedRatio = Math.max(0.2f, Math.min(3.0f, normalizeHttpSpeed(speed)));
        float pitchRatio = Math.max(0.1f, Math.min(3.0f, normalizePitchRatio(pitch)));
        String voice = resolveVoice(CloudTtsProviderType.VOLCENGINE);
        String cluster = TextUtils.isEmpty(config.model) ? "volcano_tts" : config.model.trim();

        JSONObject audio = new JSONObject()
                .put("voice_type", voice)
                .put("encoding", "wav")
                .put("speed_ratio", speedRatio)
                .put("pitch_ratio", pitchRatio)
                .put("volume_ratio", 1.0);
        if (!TextUtils.isEmpty(config.style)) {
            audio.put("emotion", config.style);
        }

        JSONObject body = new JSONObject()
                .put("app", new JSONObject().put("appid", config.appId).put("token", activeApiKey()).put("cluster", cluster))
                .put("user", new JSONObject().put("uid", "multitts"))
                .put("audio", audio)
                .put("request", new JSONObject()
                        .put("reqid", UUID.randomUUID().toString())
                        .put("text", text)
                        .put("text_type", "plain")
                        .put("operation", "query"));

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer;" + activeApiKey());
        headers.put("Content-Type", "application/json; charset=utf-8");

        String jsonStr = new String(
                executeBytes("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        JSONObject resp = new JSONObject(jsonStr);
        int code = resp.optInt("code", -1);
        if (code != 0 && code != 3000) {
            throw new IOException("Volcengine error " + code + ": " + resp.optString("message"));
        }
        return Base64.decode(resp.getString("data"), Base64.DEFAULT);
    }

    private static byte[] hmacSha256(byte[] key, String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return bytesToHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private HttpURLConnection openConnection(String method, String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        int readMs = Math.max(10, Math.min(180, config != null ? config.timeoutSeconds : 60)) * 1000;
        conn.setConnectTimeout(isLocalLoopbackUrl(urlStr) ? 2000 : 8000);
        conn.setReadTimeout(readMs);
        if ("POST".equals(method)) {
            conn.setDoOutput(true);
        }
        return conn;
    }

    private static long parseRetryAfterMs(HttpURLConnection conn, int code) {
        if (code != 429 || conn == null) return 0L;
        try {
            String ra = conn.getHeaderField("Retry-After");
            if (!TextUtils.isEmpty(ra)) {
                return Math.min(5000L, Long.parseLong(ra.trim()) * 1000L);
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static void sleepQuietly(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", ie);
        }
    }

    private byte[] executeBytes(String method, String urlStr, Map<String, String> headers, byte[] body) throws IOException {
        final long requestEpoch = runEpoch.get();
        IOException lastErr = null;
        int maxAttempts = 3;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (isCancelled(requestEpoch)) {
                throw new IOException("Cancelled");
            }
            HttpURLConnection conn = openConnection(method, urlStr);
            if (!registerConnection(conn, requestEpoch)) throw new IOException("Cancelled");
            if (body != null) {
                conn.setFixedLengthStreamingMode(body.length);
            }
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            boolean transportOk = false;
            try {
                if (body != null) {
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body);
                    }
                }
                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    try (InputStream is = conn.getInputStream()) {
                        byte[] okBytes = readAllBytes(is);
                        transportOk = true;
                        return okBytes;
                    }
                }
                long retryAfterMs = parseRetryAfterMs(conn, code);
                String errBody = readError(conn);
                transportOk = true;
                lastErr = new IOException("HTTP " + code + ": " + errBody);
                if (code == 429 && config.getApiKeyList().size() > 1) {
                    throw lastErr;
                }
                boolean retryable = (code == 429 || code == 502 || code == 503 || code == 504);
                if (!retryable || attempt == maxAttempts - 1) {
                    throw lastErr;
                }
                if (retryAfterMs > 0L) {
                    sleepQuietly(retryAfterMs);
                    continue;
                }
            } catch (IOException ioe) {
                lastErr = ioe;
                boolean retryableIo = !transportOk && (ioe instanceof java.net.SocketTimeoutException
                        || ioe instanceof java.io.EOFException
                        || ioe instanceof java.net.SocketException);
                if (!retryableIo || cancelled || attempt == maxAttempts - 1) {
                    throw ioe;
                }
            } finally {
                activeConns.remove(conn);
                if (!transportOk || cancelled) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
            sleepQuietly(attempt == 0 ? 450L : 1100L);
        }
        throw lastErr != null ? lastErr : new IOException("Request failed");
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    static byte[] readAllBytesLimited(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[Math.min(4096, Math.max(256, maxBytes))];
        int total = 0;
        int n;
        while (total < maxBytes && (n = is.read(buf, 0, Math.min(buf.length, maxBytes - total))) != -1) {
            bos.write(buf, 0, n);
            total += n;
        }
        return bos.toByteArray();
    }

    private static String readError(HttpURLConnection conn) {
        try (InputStream err = conn.getErrorStream()) {
            if (err == null) {
                String msg = conn.getResponseMessage();
                return msg != null ? msg : "";
            }
            return new String(readAllBytesLimited(err, 8192), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] pcm16MonoToWav(byte[] pcm, int sampleRate) {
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

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private void invokeCallbackStart(g callback) {
        if (callback == null) {
            return;
        }
        try {
            Method m = callback.getClass().getMethod("v");
            m.invoke(callback);
        } catch (Throwable ignored) {
        }
    }

    private void invokeCallbackError(g callback, String errorMsg) {
        if (callback == null || errorMsg == null) {
            return;
        }
        try {
            Method m = callback.getClass().getMethod("u", String.class);
            m.invoke(callback, errorMsg);
        } catch (Throwable ignored) {
        }
    }

    private void finishAudioCallback(g callback) {
        if (callback == null) return;
        try {
            Method finishMethod = callback.getClass().getMethod("t");
            finishMethod.invoke(callback);
        } catch (Throwable ignored) {}
    }

    public static final class WavData {
        public final byte[] pcm;
        public final int sampleRate;
        public WavData(byte[] pcm, int sampleRate) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
        }
    }

    public static WavData tryParseWavToPcm16Mono(byte[] wavOrPcm) {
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
        if (pcm == null) return new WavData(new byte[0], sampleRate);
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
            return new WavData(new byte[0], sampleRate);
        }
        if (wavChannels == 2 && pcm.length >= 4) {
            pcm = stereoToMonoPcm16(pcm);
        }
        return new WavData(pcm, sampleRate);
    }


    private int resolveTargetSampleRate(g callback) {
        if (callback != null) {
            try {
                java.lang.reflect.Field fb = callback.getClass().getField("b");
                Object rp = fb.get(callback);
                if (rp != null) {
                    java.lang.reflect.Field fe = rp.getClass().getField("e");
                    Object ri = fe.get(rp);
                    if (ri != null) {
                        java.lang.reflect.Field ff = ri.getClass().getField("f");
                        int rate = ff.getInt(ri);
                        if (rate >= 8000 && rate <= 96000) {
                            return rate;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (speaker != null && speaker.sampleRate >= 8000 && speaker.sampleRate <= 96000) {
            return speaker.sampleRate;
        }
        return 24000;
    }

    static boolean isAllZeroPcm16(byte[] pcm) {
        return Pcm16Framer.isAllZeroPcm16(pcm);
    }

    static void applyEdgeFadePcm16Mono(byte[] pcm, int sampleRate, boolean fadeIn, boolean fadeOut) {
        Pcm16Framer.applyEdgeFadePcm16Mono(pcm, sampleRate, fadeIn, fadeOut);
    }

    private static byte[] stereoToMonoPcm16(byte[] stereo) {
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

    private static final Object DECODER_LOCK = new Object();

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
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Throwable ignored) {
            }
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }
}

