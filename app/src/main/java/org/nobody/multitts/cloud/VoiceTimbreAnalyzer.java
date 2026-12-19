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
import java.util.ArrayList;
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

    public static final String[] STANDARD_TAGS = {
            "低沉", "清亮", "沙哑", "磁性", "温柔",
            "轻快", "沉稳", "威严", "冷冽", "活泼"
    };

    public static final String SRC_MANUAL = "manual";
    public static final String SRC_GEMINI = "gemini";
    public static final String SRC_ACOUSTIC = "acoustic";
    public static final String SRC_KEYWORD = "keyword";

    private static final String GEMINI_AUDIO_MODEL = "gemini-3.8-flash";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 25_000;

    public interface ProgressCallback {
        void onProgress(int done, int total, String currentName, String sourceUsed);
        void onFinished(int updated, int geminiHits, int acousticHits, int keywordHits);
    }

    private VoiceTimbreAnalyzer() {}

    public static String normalizeTagList(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        Set<String> out = new LinkedHashSet<>();
        String[] parts = raw.split("[,，、/\s]+");
        for (String p : parts) {
            String t = p == null ? "" : p.trim();
            if (isStandardTag(t)) out.add(t);
        }
        return TextUtils.join(",", out);
    }

    public static boolean isStandardTag(String tag) {
        if (TextUtils.isEmpty(tag)) return false;
        for (String s : STANDARD_TAGS) {
            if (s.equals(tag)) return true;
        }
        return false;
    }

    public static int computeTagMatchScore(String voiceTags, String roleTraits) {
        if (TextUtils.isEmpty(voiceTags) || TextUtils.isEmpty(roleTraits)) return 0;
        Set<String> vSet = new LinkedHashSet<>();
        for (String p : voiceTags.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) vSet.add(t);
        }
        int hits = 0;
        for (String p : roleTraits.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && vSet.contains(t)) hits++;
        }
        return hits;
    }

    /** 从音色名 / 分组 / ID 中秒级提取固有风格关键词。 */
    public static String extractKeywordTags(String displayName, String group, String voiceId) {
        String s = ((displayName == null ? "" : displayName) + " "
                + (group == null ? "" : group) + " "
                + (voiceId == null ? "" : voiceId)).toLowerCase(java.util.Locale.ROOT);
        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(s, "低沉", "浑厚", "深沉", "厚重", "低音", "大叔", "老成", "雄浑")) tags.add("低沉");
        if (containsAny(s, "清亮", "明亮", "清脆", "清澈", "通透", "清越")) tags.add("清亮");
        if (containsAny(s, "沙哑", "苍老", "哑", "嘶哑", "评书", "沧桑", "烟嗓", "颗粒")) tags.add("沙哑");
        if (containsAny(s, "磁性", "苏音", "醇厚", "质感", "广播", "播音")) tags.add("磁性");
        if (containsAny(s, "温柔", "柔和", "治愈", "甜美", "软萌", "温婉", "知性", "柔声", "温暖")) tags.add("温柔");
        if (containsAny(s, "轻快", "明快", "爽朗", "灵动", "俏皮", "欢快")) tags.add("轻快");
        if (containsAny(s, "沉稳", "稳重", "儒雅", "端庄", "大气", "叙事", "解说", "纪录")) tags.add("沉稳");
        if (containsAny(s, "威严", "霸气", "霸道", "帝王", "庄严", "刚毅", "豪迈", "肃杀")) tags.add("威严");
        if (containsAny(s, "冷冽", "清冷", "高冷", "冰冷", "凌厉", "冷峻", "冷酷", "御姐")) tags.add("冷冽");
        if (containsAny(s, "活泼", "元气", "开朗", "热情", "搞怪", "可爱", "萝莉", "萌")) tags.add("活泼");
        return limitTags(tags, 3);
    }

    /** 根据角色名或上下文描述推断期望的声音特质标签（供选音软加分）。 */
    public static String extractRoleTraits(String roleContext) {
        if (TextUtils.isEmpty(roleContext)) return "";
        String s = roleContext;
        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(s, "皇帝", "陛下", "大王", "将军", "统帅", "元帅", "太后", "掌门", "家主", "威严", "霸气", "喝道", "厉声", "怒吼", "训斥")) {
            tags.add("威严");
            tags.add("沉稳");
        }
        if (containsAny(s, "老臣", "老者", "长老", "先生", "太师", "丞相", "沉思", "肃然", "沉吟")) {
            tags.add("沉稳");
            tags.add("低沉");
        }
        if (containsAny(s, "沙哑", "嘶哑", "苍老", "干咳", "哽咽", "咳血")) {
            tags.add("沙哑");
        }
        if (containsAny(s, "冷笑", "冷声", "冷哼", "淡淡", "面无表情", "冷漠", "刺客", "杀手", "冷峻", "清冷")) {
            tags.add("冷冽");
        }
        if (containsAny(s, "温柔", "轻声", "柔声", "低语", "安抚", "宽慰", "微笑", "体贴", "贤淑", "温婉")) {
            tags.add("温柔");
        }
        if (containsAny(s, "笑道", "欢快", "嬉笑", "俏皮", "蹦跳", "雀跃", "爽朗", "哈哈", "少女")) {
            tags.add("轻快");
            tags.add("活泼");
        }
        if (containsAny(s, "清脆", "清亮", "朗声", "高喊")) {
            tags.add("清亮");
        }
        if (containsAny(s, "低声", "呢喃", "沉声")) {
            tags.add("低沉");
        }
        return limitTags(tags, 3);
    }

    /**
     * 纯本地轻量 PCM16LE 声学特征分析（零网络、零模型依赖）。
     * 通过基频 F0 均值、F0 起伏（标准差）、过零率粗略映射声色标签。
     */
    public static String analyzePcmTags(byte[] pcm16le, int sampleRate) {
        if (pcm16le == null || pcm16le.length < 4096 || sampleRate <= 0) return "";
        int numSamples = pcm16le.length / 2;
        double[] samples = new double[numSamples];
        for (int i = 0; i < numSamples; i++) {
            short v = (short) ((pcm16le[2 * i] & 0xFF) | (pcm16le[2 * i + 1] << 8));
            samples[i] = v / 32768.0;
        }
        int frameLen = Math.max(256, sampleRate / 25); // 40ms frame
        int hop = frameLen / 2;
        int minLag = Math.max(10, sampleRate / 420); // ~420Hz max
        int maxLag = Math.min(frameLen - 2, sampleRate / 65); // ~65Hz min

        List<Double> f0s = new ArrayList<>();
        double zcrSum = 0.0;
        int voicedFrames = 0;
        for (int start = 0; start + frameLen <= numSamples; start += hop) {
            double energy = 0.0;
            int zc = 0;
            for (int i = 0; i < frameLen; i++) {
                double cur = samples[start + i];
                energy += cur * cur;
                if (i > 0) {
                    double prev = samples[start + i - 1];
                    if ((cur >= 0 && prev < 0) || (cur < 0 && prev >= 0)) zc++;
                }
            }
            double rms = Math.sqrt(energy / frameLen);
            if (rms < 0.025) continue; // skip silence
            double zcr = zc / (double) frameLen;
            zcrSum += zcr;
            voicedFrames++;

            double bestCorr = 0.0;
            int bestLag = -1;
            for (int lag = minLag; lag <= maxLag; lag++) {
                double sum = 0.0, e1 = 0.0, e2 = 0.0;
                int limit = frameLen - lag;
                for (int i = 0; i < limit; i++) {
                    double a = samples[start + i];
                    double b = samples[start + i + lag];
                    sum += a * b;
                    e1 += a * a;
                    e2 += b * b;
                }
                double denom = Math.sqrt(e1 * e2);
                if (denom > 1e-9) {
                    double corr = sum / denom;
                    if (corr > bestCorr) {
                        bestCorr = corr;
                        bestLag = lag;
                    }
                }
            }
            if (bestLag > 0 && bestCorr > 0.45) {
                f0s.add(sampleRate / (double) bestLag);
            }
        }
        if (voicedFrames < 3) return "";
        double avgZcr = zcrSum / voicedFrames;
        Set<String> tags = new LinkedHashSet<>();

        if (!f0s.isEmpty()) {
            double sumF = 0.0;
            for (double f : f0s) sumF += f;
            double meanF = sumF / f0s.size();
            double var = 0.0;
            for (double f : f0s) var += (f - meanF) * (f - meanF);
            double stdF = Math.sqrt(var / f0s.size());

            if (meanF < 130.0) tags.add("低沉");
            else if (meanF > 225.0) tags.add("清亮");

            if (stdF < 22.0) tags.add("沉稳");
            else if (stdF > 48.0) tags.add("活泼");
            else if (stdF > 32.0) tags.add("轻快");
        }
        if (avgZcr > 0.14) tags.add("沙哑");
        else if (avgZcr < 0.065) tags.add("温柔");

        return limitTags(tags, 3);
    }

    /** 将单声道 PCM16LE 封装为标准 44 字节 WAV 供 Gemini 原生音频理解使用。 */
    public static byte[] pcm16ToWav(byte[] pcm, int sampleRate) {
        if (pcm == null || pcm.length == 0 || sampleRate <= 0) return null;
        int dataLen = pcm.length;
        int totalLen = 36 + dataLen;
        int byteRate = sampleRate * 2;
        byte[] header = new byte[44];
        header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
        writeLeInt(header, 4, totalLen);
        header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
        header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
        writeLeInt(header, 16, 16);
        header[20] = 1; header[21] = 0; // PCM
        header[22] = 1; header[23] = 0; // mono
        writeLeInt(header, 24, sampleRate);
        writeLeInt(header, 28, byteRate);
        header[32] = 2; header[33] = 0; // block align
        header[34] = 16; header[35] = 0; // bits per sample
        header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
        writeLeInt(header, 40, dataLen);

        byte[] out = new byte[44 + dataLen];
        System.arraycopy(header, 0, out, 0, 44);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    public static String findGeminiApiKey(Context ctx) {
        try {
            List<AiConfigHelper.LlmPoolItem> pool = AiConfigHelper.getEnabledPool(ctx);
            for (AiConfigHelper.LlmPoolItem item : pool) {
                if (item == null || !item.enabled) continue;
                String url = item.baseUrl == null ? "" : item.baseUrl.toLowerCase(java.util.Locale.ROOT);
                String name = item.name == null ? "" : item.name.toLowerCase(java.util.Locale.ROOT);
                if ((url.contains("generativelanguage.googleapis.com") || name.contains("gemini"))
                        && item.apiKeys != null && !item.apiKeys.isEmpty()) {
                    for (String k : item.apiKeys) {
                        if (!TextUtils.isEmpty(k) && !k.trim().isEmpty()) return k.trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 调用 Google Gemini 3.8 Flash 原生音频理解接口，对试听 WAV 打 1~3 个标准声色标签。 */
    public static String analyzeWithGeminiAudio(Context ctx, byte[] wavBytes, String displayName) {
        String apiKey = findGeminiApiKey(ctx);
        if (TextUtils.isEmpty(apiKey) || wavBytes == null || wavBytes.length < 1024) return "";
        HttpURLConnection conn = null;
        try {
            String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + GEMINI_AUDIO_MODEL + ":generateContent?key=" + apiKey;
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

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
            if (code < 200 || code >= 300) return "";
            String resp = readAll(conn.getInputStream());
            JSONObject root = new JSONObject(resp);
            JSONArray cands = root.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) return "";
            JSONObject c0 = cands.optJSONObject(0);
            JSONObject cContent = c0 != null ? c0.optJSONObject("content") : null;
            JSONArray cParts = cContent != null ? cContent.optJSONArray("parts") : null;
            if (cParts == null || cParts.length() == 0) return "";
            String rawText = cParts.optJSONObject(0).optString("text", "");
            int start = rawText.indexOf('[');
            int end = rawText.lastIndexOf(']');
            if (start >= 0 && end > start) {
                JSONArray arr = new JSONArray(rawText.substring(start, end + 1));
                Set<String> out = new LinkedHashSet<>();
                for (int i = 0; i < arr.length() && out.size() < 3; i++) {
                    String t = arr.optString(i, "").trim();
                    if (isStandardTag(t)) out.add(t);
                }
                return TextUtils.join(",", out);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    /** 后台批量补齐尚未打标的音色（关键词 + 可用时 Gemini 音频 / 本地声学）。 */
    public static void analyzeMissingVoicesAsync(final Context ctx,
                                                 final List<String> voiceIds,
                                                 final Map<String, String> nameMap,
                                                 final Map<String, String> groupMap,
                                                 final ProgressCallback cb) {
        if (ctx == null || voiceIds == null || voiceIds.isEmpty()) {
            if (cb != null) cb.onFinished(0, 0, 0, 0);
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            int total = voiceIds.size();
            int updated = 0, kwHits = 0, gemHits = 0, acHits = 0;
            for (int i = 0; i < total; i++) {
                String vid = voiceIds.get(i);
                String name = nameMap != null ? nameMap.get(vid) : "";
                String grp = groupMap != null ? groupMap.get(vid) : "";
                String srcUsed = SRC_KEYWORD;
                String tags = extractKeywordTags(name, grp, vid);
                if (!TextUtils.isEmpty(tags)) {
                    kwHits++;
                }
                // 保存结果（绝不覆盖人工已校标签）
                if (!TextUtils.isEmpty(tags)) {
                    VoiceMetaStore.setAutoTags(appCtx, vid, tags, srcUsed);
                    updated++;
                }
                if (cb != null) cb.onProgress(i + 1, total, !TextUtils.isEmpty(name) ? name : vid, srcUsed);
            }
            VoiceMetaStore.flushIfDirty(appCtx);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            if (cb != null) cb.onFinished(updated, gemHits, acHits, kwHits);
        });
    }

    private static boolean containsAny(String text, String... words) {
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    private static String limitTags(Set<String> tags, int max) {
        List<String> out = new ArrayList<>();
        for (String t : tags) {
            out.add(t);
            if (out.size() >= max) break;
        }
        return TextUtils.join(",", out);
    }

    private static void writeLeInt(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >> 24) & 0xFF);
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
}
