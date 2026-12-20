package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;

import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 音色试听采样器：给「自动打标」提供真实音频，代替纯名称猜测。
 *
 * <p>只处理 cloud 系引擎（cloud:&lt;engineCode&gt; 或 url 为 http 的自建引擎）：
 * 宿主 {@code K6.d.c()} 取引擎表，{@code Q6.c.z(code)} 取该引擎下的 Speaker，
 * 再交给 {@link CloudAiTtsEngine} 合成一句 1 秒左右的短句，解码成 PCM16LE 供
 * 声学分析 / Gemini 听音使用。</p>
 *
 * <p>零侵入：不新增宿主 hook，不改宿主表；拿不到 Engine/Speaker 时静默返回 null，
 * 调用方会自动退回关键词打标。</p>
 */
public final class VoiceProbeSampler {

    /** 试听短句：够 3 个浊音帧、够 Gemini 判断音质，又不浪费配额。 */
    public static final String PROBE_TEXT = "你好，我是这个音色。";

    /** 最多取前 1.5 秒，避免长句把分析拖慢。 */
    public static final int MAX_PROBE_MS = 1500;

    public static final class Sample {
        public final byte[] pcm;
        public final int sampleRate;

        Sample(byte[] pcm, int sampleRate) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
        }
    }

    private VoiceProbeSampler() {}

<<<<<<< HEAD
    public static volatile String lastError = "";

    public static boolean isProbeableCloudVoice(String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return false;
        try {
            Engine engine = findEngine(voiceId);
            return engine != null && CloudAiTtsEngine.shouldUseCloudEngine(engine);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 采样失败（非 cloud 引擎 / 引擎不可用 / 合成报错）一律返回 null，并记录原因到 lastError。 */
    public static Sample probe(Context ctx, String voiceId) {
        lastError = "";
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            lastError = "empty_id";
            return null;
        }
        Context appCtx = ctx.getApplicationContext();
        try {
            Engine engine = findEngine(voiceId);
            if (engine == null || !CloudAiTtsEngine.shouldUseCloudEngine(engine)) {
                lastError = "non_cloud";
                return null;
            }
=======
    /** 采样失败（非 cloud 引擎 / 引擎不可用 / 合成报错）一律返回 null。 */
    public static Sample probe(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) return null;
        Context appCtx = ctx.getApplicationContext();
        try {
            Engine engine = findEngine(voiceId);
            if (engine == null || !CloudAiTtsEngine.shouldUseCloudEngine(engine)) return null;
>>>>>>> 092f81ecb8d4430a2a43364eff2d0e63b7bb4dc0
            Speaker speaker = findSpeaker(engine, voiceId);
            if (speaker == null) return null;
            CloudAiTtsEngine tts = new CloudAiTtsEngine(appCtx, engine, speaker);
            byte[] raw;
            try {
                raw = tts.synthesizeProbePcm(1.0f, 1.0f, PROBE_TEXT);
            } finally {
                try { tts.release(); } catch (Throwable ignored) {}
            }
            if (raw == null || raw.length == 0) return null;
            int[] rate = new int[1];
            byte[] pcm = CloudAiTtsEngine.decodeCompressedAudioToPcm(appCtx, raw, rate);
            if (pcm == null || pcm.length < 4096) return null;
            int sr = rate[0] > 0 ? rate[0] : 24000;
            int maxBytes = Math.min(pcm.length, (sr * 2 * MAX_PROBE_MS) / 1000);
            if (maxBytes > 0 && maxBytes < pcm.length) {
                byte[] cut = new byte[maxBytes];
                System.arraycopy(pcm, 0, cut, 0, maxBytes);
                pcm = cut;
            }
            return new Sample(pcm, sr);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 定位 voiceId 所属引擎：优先按 cloud:&lt;code&gt; 直取，否则遍历引擎表找包含该 Speaker 的引擎。
     */
    private static Engine findEngine(String voiceId) {
        List<Object> engines = hostEngines();
        if (engines.isEmpty()) return null;
        String hint = voiceId.startsWith("cloud:") ? voiceId.substring("cloud:".length()) : null;
        if (!TextUtils.isEmpty(hint)) {
            for (Object o : engines) {
                if (o instanceof Engine && hint.equals(((Engine) o).code)) return (Engine) o;
            }
            return null;
        }
        for (Object o : engines) {
            if (!(o instanceof Engine)) continue;
            Engine e = (Engine) o;
            if (findSpeaker(e, voiceId) != null) return e;
        }
        return null;
    }

    private static Speaker findSpeaker(Engine engine, String voiceId) {
        if (engine == null || TextUtils.isEmpty(engine.code)) return null;
        try {
            Class<?> qc = Class.forName("Q6.c");
            Method m = qc.getMethod("z", String.class);
            Object res = m.invoke(null, engine.code);
            if (!(res instanceof List)) return null;
            for (Object item : (List<?>) res) {
                if (!(item instanceof Speaker)) continue;
                Speaker sp = (Speaker) item;
                if (voiceId.equals(sp.id) || voiceId.equals(sp.code)) return sp;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static List<Object> hostEngines() {
        List<Object> out = new ArrayList<>();
        try {
            Class<?> helper = Class.forName("K6.d");
            Object res = helper.getMethod("c").invoke(null);
            if (res instanceof List) {
                for (Object o : (List<?>) res) {
                    if (o != null) out.add(o);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }
}
