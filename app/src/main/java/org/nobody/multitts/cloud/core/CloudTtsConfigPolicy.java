package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 云端 TTS 配置的纯策略：端点清洗、provider 推断、Gemini 退役模型迁移、多 Key 分行。
 */
public final class CloudTtsConfigPolicy {

    private CloudTtsConfigPolicy() {
    }

    public static List<String> apiKeyList(String apiKey) {
        List<String> out = new ArrayList<>();
        if (apiKey == null || apiKey.trim().isEmpty()) return out;
        for (String line : apiKey.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public static String effectiveBaseUrl(String rawBaseUrl, String defaultBaseUrl) {
        String raw = (rawBaseUrl != null && !rawBaseUrl.isEmpty())
                ? rawBaseUrl.trim() : defaultBaseUrl;
        if (raw == null) return "";
        int commaIdx = raw.indexOf(",={");
        if (commaIdx > 0) {
            raw = raw.substring(0, commaIdx).trim();
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    public static String trimEndpoint(String raw) {
        if (raw == null) return "";
        String clean = raw.trim();
        int commaIdx = clean.indexOf(",={");
        if (commaIdx > 0) {
            clean = clean.substring(0, commaIdx).trim();
        }
        return clean;
    }

    /** 根据 URL / 名称推断 provider 的 engineType（如 cloud_fishaudio），无法判断返回 null。 */
    public static String inferEngineType(String url, String name) {
        String combined = ((url != null ? url : "") + " " + (name != null ? name : ""))
                .toLowerCase(Locale.US);
        if (combined.contains("fish.audio") || combined.contains("fish audio") || combined.contains("fishaudio")) {
            return "cloud_fishaudio";
        }
        if (combined.contains("xiaomimimo") || combined.contains("mimo")) {
            return "cloud_mimo";
        }
        if (combined.contains("generativelanguage") || combined.contains("gemini")) {
            return "cloud_gemini";
        }
        if (combined.contains("speech.microsoft.com") || combined.contains("azure")) {
            return "cloud_azure";
        }
        if (combined.contains("dashscope") || combined.contains("aliyuncs") || combined.contains("qwen") || combined.contains("alibaba")) {
            return "cloud_dashscope";
        }
        if (combined.contains("polly") || combined.contains("amazonaws")) {
            return "cloud_polly";
        }
        if (combined.contains("openspeech.bytedance") || combined.contains("volcengine") || combined.contains("volcano")) {
            return "cloud_volcengine";
        }
        if (combined.contains("bigmodel.cn") || combined.contains("zhipu") || combined.contains("glm-tts") || combined.contains("智谱")) {
            return "cloud_zhipu";
        }
        return null;
    }

    public static String migrateRetiredGeminiModel(String model) {
        if (model == null) return "gemini-3.8-flash-tts";
        String m = model.trim();
        if (m.startsWith("models/")) m = m.substring(7);
        if (m.isEmpty()
                || "gemini-2.5-flash-preview-tts".equalsIgnoreCase(m)
                || "gemini-2.5-pro-preview-tts".equalsIgnoreCase(m)
                || "gemini-3.1-flash-tts-preview".equalsIgnoreCase(m)) {
            return "gemini-3.8-flash-tts";
        }
        return model.trim();
    }

    public static String normalizeEndpointForCache(String url) {
        if (url == null) return "";
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    public static boolean isLocalLoopbackUrl(String url) {
        if (url == null) return false;
        String low = url.trim().toLowerCase(Locale.US);
        return low.contains("://127.0.0.1") || low.contains("://localhost") || low.contains("://[::1]");
    }

    public static float normalizeHttpSpeed(float speed) {
        if (speed <= 0f) return 1.0f;
        float ratio = speed >= 5.0f ? (speed / 50.0f) : speed;
        return Math.max(0.25f, Math.min(4.0f, ratio));
    }

    public static float normalizePitchRatio(float pitch) {
        if (pitch <= 0f) return 1.0f;
        float ratio = pitch > 5.0f ? (pitch / 50.0f) : pitch;
        return Math.max(0.25f, Math.min(2.0f, ratio));
    }

    public static boolean isMimoCloneParam(String param) {
        if (param == null) return false;
        String p = param.trim();
        return p.startsWith("cloud_file:") || p.startsWith("data:audio/") || p.length() > 128;
    }

    public static String resolveEnrollTargetModel(String configuredModel) {
        String raw = (configuredModel != null && !configuredModel.trim().isEmpty())
                ? configuredModel.trim() : "qwen-audio-3.1-tts-flash";
        return raw.startsWith("qwen3-tts") ? "qwen-audio-3.1-tts-flash" : raw;
    }

    /** 音色克隆前缀：仅保留字母数字并转小写，最多 10 位；无可用字符返回空串。 */
    public static String normalizeEnrollPrefix(String preferredName) {
        if (preferredName == null || preferredName.trim().isEmpty()) return "";
        String safe = preferredName.replaceAll("[^a-zA-Z0-9]", "").toLowerCase(Locale.US);
        return safe.length() > 10 ? safe.substring(0, 10) : safe;
    }

    public static String resolveMimoEffectiveModel(String configuredModel, String speakerParam,
                                                   String refAudioBase64, String defaultModel) {
        if (isMimoCloneParam(speakerParam)) {
            return "mimo-v2.5-tts-voiceclone";
        }
        if (speakerParam != null && !speakerParam.trim().isEmpty()) {
            String trimmedSp = speakerParam.trim();
            if (trimmedSp.startsWith("design:") || "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(configuredModel)) {
                return "mimo-v2.5-tts-voicedesign";
            }
            return defaultModel;
        }
        if (isMimoCloneParam(refAudioBase64)) {
            return "mimo-v2.5-tts-voiceclone";
        }
        return (configuredModel == null || configuredModel.trim().isEmpty())
                ? defaultModel : configuredModel.trim();
    }
}
