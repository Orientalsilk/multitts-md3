package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 音色声色特点自动分析器：
 * 1) 固定 10 个标准中文标签，避免同义词碎片；
 * 2) 优先级：Gemini 3.8 Flash 原生音频理解（需配置 Gemini Key） > 本地 PCM 声学特征（F0/起伏/过零率） > 名称/分组关键词；
 * 3) 全部结果一次分析并持久化至 VoiceMetaStore，支持人工勾选覆盖，永不重复消耗 API 配额。
 */
public final class VoiceTimbreAnalyzer {

    /** fix38：全局单飞闸，保证同一时刻只有一轮打标在跑。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sBusy =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public static final String[] STANDARD_TAGS =
            org.nobody.multitts.cloud.core.VoiceTimbrePolicy.STANDARD_TAGS;

    public static final String SRC_MANUAL = "manual";
    public static final String SRC_GEMINI = "gemini";
    public static final String SRC_ACOUSTIC = "acoustic";
    public static final String SRC_KEYWORD = "keyword";
    public static final String SRC_DICT = "dict";

    private static final String DEFAULT_GEMINI_AUDIO_MODEL = "gemini-3.8-flash";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 25_000;

    /** 上一轮批量打标的诊断摘要（如无 Key / HTTP 404 / 采样失败），供 UI 透出。 */
    public static volatile String lastSummaryNote = "";
    private static volatile String lastGeminiError = "";

    public interface ProgressCallback {
        void onProgress(int done, int total, String currentName, String sourceUsed);
        void onFinished(int updated, int geminiHits, int acousticHits, int keywordHits);
    }

    private VoiceTimbreAnalyzer() {}

    public static String normalizeTagList(String raw) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.normalizeTagList(raw);
    }

    public static boolean isStandardTag(String tag) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.isStandardTag(tag);
    }

    public static int computeTagMatchScore(String voiceTags, String roleTraits) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.computeTagMatchScore(voiceTags, roleTraits);
    }

    /** 从音色名 / 分组 / ID 中秒级提取固有风格关键词。 */
    /** fix67：优先查自定义/种子 YAML 词典，其次内置名称库；命中时返回标准标签并由调用方记为 SRC_DICT。 */
    static String lookupDictTags(String voiceId, String displayName) {
        Set<String> tags = new LinkedHashSet<>();
        CustomVoiceDictStore.Entry customHit = CustomVoiceDictStore.lookupCached(voiceId, displayName);
        if (customHit != null && !TextUtils.isEmpty(customHit.tags)) {
            for (String t : customHit.tags.split(",")) {
                String v = t == null ? "" : t.trim();
                if (isStandardTag(v)) tags.add(v);
            }
            if (!tags.isEmpty()) return limitTags(tags, 3);
        }
        VoiceNameDict.Entry dictHit = VoiceNameDict.lookup(voiceId);
        if (dictHit == null) dictHit = VoiceNameDict.lookup(displayName);
        if (dictHit != null && !TextUtils.isEmpty(dictHit.tags)) {
            for (String t : dictHit.tags.split(",")) {
                String v = t == null ? "" : t.trim();
                if (isStandardTag(v)) tags.add(v);
            }
            if (!tags.isEmpty()) return limitTags(tags, 3);
        }
        return "";
    }

    public static String extractKeywordTags(String displayName, String group, String voiceId) {
        Set<String> tags = new LinkedHashSet<>();
        // 用户自定义 YAML 词典最高优（按完整 id / engine+code 精确命中，零冲突）
        CustomVoiceDictStore.Entry customHit = CustomVoiceDictStore.lookupCached(voiceId, displayName);
        if (customHit != null && !TextUtils.isEmpty(customHit.tags)) {
            for (String t : customHit.tags.split(",")) {
                String v = t == null ? "" : t.trim();
                if (isStandardTag(v)) tags.add(v);
            }
            if (!tags.isEmpty()) return limitTags(tags, 3);
        }
        // 内置名称库次之：代号能认出「音色」列时直接给标准标签，比子串猜测准
        VoiceNameDict.Entry dictHit = VoiceNameDict.lookup(voiceId);
        if (dictHit == null) dictHit = VoiceNameDict.lookup(displayName);
        if (dictHit != null && !TextUtils.isEmpty(dictHit.tags)) {
            for (String t : dictHit.tags.split(",")) {
                String v = t == null ? "" : t.trim();
                if (isStandardTag(v)) tags.add(v);
            }
        }
        tags.addAll(org.nobody.multitts.cloud.core.VoiceTimbrePolicy.keywordTags(displayName, group, voiceId));
        return limitTags(tags, 3);
    }

    /** 根据角色名或上下文描述推断期望的声音特质标签（供选音软加分）。 */
    public static String extractRoleTraits(String roleContext) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.extractRoleTraits(roleContext);
    }

    /**
     * 纯本地轻量 PCM16LE 声学特征分析（零网络、零模型依赖）。
     * 通过基频 F0 均值、F0 起伏（标准差）、过零率粗略映射声色标签。
     */
    public static String analyzePcmTags(byte[] pcm16le, int sampleRate) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.analyzePcmTags(pcm16le, sampleRate);
    }

    /** 将单声道 PCM16LE 封装为标准 44 字节 WAV 供 Gemini 原生音频理解使用。 */
    public static byte[] pcm16ToWav(byte[] pcm, int sampleRate) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.pcm16ToWav(pcm, sampleRate);
    }


    /** 返回 {apiKey, modelName}，优先使用 AI 池中已配置的 Gemini 模型名。 */
    public static String[] findGeminiConfig(Context ctx) {
        try {
            List<AiConfigHelper.LlmPoolItem> pool = AiConfigHelper.getEnabledPool(ctx);
            for (AiConfigHelper.LlmPoolItem item : pool) {
                if (item == null || !item.enabled) continue;
                String url = item.baseUrl == null ? "" : item.baseUrl.toLowerCase(java.util.Locale.ROOT);
                String name = item.name == null ? "" : item.name.toLowerCase(java.util.Locale.ROOT);
                if ((url.contains("generativelanguage.googleapis.com") || name.contains("gemini"))
                        && item.apiKeys != null && !item.apiKeys.isEmpty()) {
                    for (String k : item.apiKeys) {
                        if (!TextUtils.isEmpty(k) && !k.trim().isEmpty()) {
                            String model = (item.model != null && !item.model.trim().isEmpty())
                                    ? item.model.trim() : DEFAULT_GEMINI_AUDIO_MODEL;
                            return new String[]{k.trim(), model};
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 调用 Google Gemini 原生音频理解接口，对试听 WAV 打 1~3 个标准声色标签。 */
    public static String analyzeWithGeminiAudio(Context ctx, byte[] wavBytes, String displayName) {
        lastGeminiError = "";
        String[] cfg = findGeminiConfig(ctx);
        if (cfg == null || TextUtils.isEmpty(cfg[0])) {
            lastGeminiError = "无Gemini Key";
            return "";
        }
        if (wavBytes == null || wavBytes.length < 1024) {
            lastGeminiError = "采样音频过短";
            return "";
        }
        String apiKey = cfg[0];
        String modelName = cfg[1];
        HttpURLConnection conn = null;
        try {
            String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + modelName + ":generateContent";
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("x-goog-api-key", apiKey);

            String b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP);
            String prompt = "请仔细听这段TTS试听音频（音色名：" + (displayName == null ? "" : displayName)
                    + "），只从以下10个固定标签里选出1到3个最符合真实声线质感的标签：\n"
                    + "低沉, 清亮, 沙哑, 磁性, 温柔, 轻快, 沉稳, 威严, 冷冽, 活泼\n"
                    + "严格只返回一个JSON字符串数组，例如 [\"低沉\",\"沉稳\"]，不要任何解释文字。";

            JSONObject textPart = new JSONObject();
            textPart.put("text", prompt);
            JSONObject inlineData = new JSONObject();
            inlineData.put("mime_type", "audio/wav");
            inlineData.put("data", b64);
            JSONObject audioPart = new JSONObject();
            audioPart.put("inline_data", inlineData);

            JSONArray parts = new JSONArray();
            parts.put(textPart);
            parts.put(audioPart);
            JSONObject content = new JSONObject();
            content.put("parts", parts);
            JSONArray contents = new JSONArray();
            contents.put(content);
            JSONObject body = new JSONObject();
            body.put("contents", contents);
            JSONObject genCfg = new JSONObject();
            genCfg.put("temperature", 0.1);
            genCfg.put("maxOutputTokens", 64);
            body.put("generationConfig", genCfg);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                lastGeminiError = "HTTP " + code;
                return "";
            }
            String resp = readAll(conn.getInputStream());
            return org.nobody.multitts.cloud.core.VoiceTimbreBatchPolicy
                    .extractTagsFromGeminiAudioResponse(resp);
        } catch (Throwable t) {
            lastGeminiError = t.getClass().getSimpleName();
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    /** 试听采样提供者：由调用方决定怎么拿到某条音色的 PCM（见 VoiceProbeSampler）。 */
    public interface ProbeProvider {
        VoiceProbeSampler.Sample probe(String voiceId);
    }

    /** 兼容旧调用：不做试听采样，等价于纯关键词打标。 */
    public static void analyzeMissingVoicesAsync(final Context ctx,
                                                 final List<String> voiceIds,
                                                 final Map<String, String> nameMap,
                                                 final Map<String, String> groupMap,
                                                 final ProgressCallback cb) {
        analyzeMissingVoicesAsync(ctx, voiceIds, nameMap, groupMap, null, 0, 0L, cb);
    }

    /**
     * 后台批量补齐尚未打标的音色。三级降级，越靠前越准也越贵：
     * 1) 名称库 + 名称关键词（零成本，秒级）；
     * 2) 试听 PCM 声学分析（一次合成，零 API 费用）；
     * 3) Gemini 原生音频理解（需 Key，按条计费，可用 maxProbe / budgetMs 卡预算）。
     *
     * @param probeProvider 试听采样器，null 表示不采样
     * @param maxProbe      本次最多试听多少条（Gemini 计费上限也受它约束）
     * @param budgetMs      本次试听总耗时预算，<=0 表示不限
     */
    public static void analyzeMissingVoicesAsync(final Context ctx,
                                                 final List<String> voiceIds,
                                                 final Map<String, String> nameMap,
                                                 final Map<String, String> groupMap,
                                                 final ProbeProvider probeProvider,
                                                 final int maxProbe,
                                                 final long budgetMs,
                                                 final ProgressCallback cb) {
        if (ctx == null || voiceIds == null || voiceIds.isEmpty()) {
            if (cb != null) cb.onFinished(0, 0, 0, 0);
            return;
        }
        // fix38：打标"单飞"。之前连点两下/两个入口各点一次，就会有两轮同时在跑，
        // 两边的 onProgress 抢着写同一行摘要 —— 你看到的"11/12 → 9/12 → 2/12"就是这么来的。
        if (!sBusy.compareAndSet(false, true)) {
            try {
                TtsDiagnostics.record("自动打标", "", "单飞", "VoiceTimbreAnalyzer", 0L, false,
                        "已有一轮在跑，本次请求已忽略");
            } catch (Throwable ignored) {
            }
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
          try {
            final int total = voiceIds.size();
            int updated = 0, kwHits = 0, gemHits = 0, acHits = 0, probes = 0;
            int probeFail = 0, gemFail = 0;
            java.util.LinkedHashMap<String, Integer> probeErrKinds = new java.util.LinkedHashMap<>();
            String gemErrSample = "";
            lastSummaryNote = "";
            final long startMs = System.currentTimeMillis();
            for (int i = 0; i < total; i++) {
                final String vid = voiceIds.get(i);
                final String name = nameMap != null ? nameMap.get(vid) : "";
                final String grp = groupMap != null ? groupMap.get(vid) : "";
                String srcUsed = SRC_KEYWORD;
                String dictTags = lookupDictTags(vid, name);
                boolean hitDict = !TextUtils.isEmpty(dictTags);
                String tags = hitDict ? dictTags : extractKeywordTags(name, grp, vid);
                boolean hitKeyword = !hitDict && !TextUtils.isEmpty(tags);
                if (hitDict) {
                    srcUsed = SRC_DICT;
                }
                boolean hitGemini = false;
                boolean hitAcoustic = false;
                if (!hitDict && !hitKeyword && probeProvider != null && probes < maxProbe
                        && (budgetMs <= 0 || System.currentTimeMillis() - startMs < budgetMs)) {
                    VoiceProbeSampler.Sample sample = null;
                    try {
                        sample = probeProvider.probe(vid);
                    } catch (Throwable ignored) {}
                    if (sample == null && "non_cloud".equals(VoiceProbeSampler.lastError)) {
                        // 非 cloud 音色不消耗试听配额、不计入采样失败
                        if (cb != null) {
                            cb.onProgress(i + 1, total, !TextUtils.isEmpty(name) ? name : vid, srcUsed);
                        }
                        continue;
                    }
                    probes++;
                    boolean geminiErrored = false;
                    if (sample != null && sample.pcm != null) {
                        String aiTags = analyzeWithGeminiAudio(appCtx,
                                pcm16ToWav(sample.pcm, sample.sampleRate),
                                !TextUtils.isEmpty(name) ? name : vid);
                        if (!TextUtils.isEmpty(aiTags)) {
                            tags = aiTags;
                            srcUsed = SRC_GEMINI;
                            hitGemini = true;
                        } else {
                            if (!TextUtils.isEmpty(lastGeminiError)) {
                                geminiErrored = true;
                                gemFail++;
                                gemErrSample = lastGeminiError;
                            }
                            String acoustic = analyzePcmTags(sample.pcm, sample.sampleRate);
                            if (!TextUtils.isEmpty(acoustic)) {
                                tags = acoustic;
                                srcUsed = SRC_ACOUSTIC;
                                hitAcoustic = true;
                            }
                        }
                        if (TextUtils.isEmpty(tags) && !geminiErrored) {
                            VoiceMetaStore.markProbedEmpty(appCtx, vid);
                        } else if (!TextUtils.isEmpty(tags)) {
                            VoiceMetaStore.clearProbedEmpty(appCtx, vid);
                        }
                    } else {
                        probeFail++;
                        // fix42：把 failure 的具体原因计入汇总（engine_null / speaker_null /
                        // synth_empty / pcm_short / ex:xxx），否则汇总只有"采样失败 N"，
                        // 看不出是没 speaker 还是合成失败，只能靠猜。
                        String why = VoiceProbeSampler.lastError;
                        if (TextUtils.isEmpty(why)) {
                            why = "unknown";
                        }
                        Integer c = probeErrKinds.get(why);
                        probeErrKinds.put(why, c == null ? 1 : c + 1);
                        // 确定性失败（找不到引擎/找不到 speaker/空音频）不再每轮重复占配额；
                        // 瞬态失败（timeout / direct:* / ex:*）保留待下轮重试。
                        if (org.nobody.multitts.cloud.core.VoiceTimbreBatchPolicy
                                .isDeterministicProbeFailure(why)) {
                            VoiceMetaStore.markProbedEmpty(appCtx, vid);
                        }
                        try {
                            String engLabel = !TextUtils.isEmpty(grp) ? grp : extractEngineKeyFromVoiceId(vid);
                            TtsDiagnostics.record("打标", "采样失败",
                                    !TextUtils.isEmpty(name) ? name : vid,
                                    !TextUtils.isEmpty(engLabel) ? engLabel : "-",
                                    0L, false, why + " · id=" + vid);
                        } catch (Throwable ignored) {
                        }
                    }
                    VoiceMetaStore.setLastProbeCursor(appCtx, vid);
                }

                // 保存结果（仅在标签或来源实际变化时计入 updated，避免关键词条目每轮虚高）
                if (!TextUtils.isEmpty(tags)) {
                    if (VoiceMetaStore.setAutoTagsIfChanged(appCtx, vid, tags, srcUsed)) {
                        updated++;
                        if (hitGemini) gemHits++;
                        else if (hitAcoustic) acHits++;
                        else if (hitDict || hitKeyword) kwHits++;
                    }
                }
                if (cb != null) {
                    cb.onProgress(i + 1, total, !TextUtils.isEmpty(name) ? name : vid, srcUsed);
                }
            }
            lastSummaryNote = org.nobody.multitts.cloud.core.VoiceTimbreBatchPolicy
                    .buildSummaryNote(probeFail, probeErrKinds, gemFail, gemErrSample);
            VoiceMetaStore.flushIfDirty(appCtx);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            if (cb != null) cb.onFinished(updated, gemHits, acHits, kwHits);
          } catch (Throwable th) {
            try {
                TtsDiagnostics.record("自动打标", "", "异常", "VoiceTimbreAnalyzer", 0L, false, String.valueOf(th));
            } catch (Throwable ignored) {
            }
            if (cb != null) cb.onFinished(0, 0, 0, 0);
          } finally {
            sBusy.set(false);
          }
        });
    }

    private static String limitTags(Set<String> tags, int max) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.limitTags(tags, max);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            bos.write(buf, 0, n);
        }
        in.close();
        return bos.toString("UTF-8");
    }

    /** fix66：从音色 ID 提取引擎键，避免把完整 voiceId 误记到诊断日志的「引擎」列。 */
    static String extractEngineKeyFromVoiceId(String voiceId) {
        return org.nobody.multitts.cloud.core.VoiceTimbrePolicy.extractEngineKeyFromVoiceId(voiceId);
    }
}
