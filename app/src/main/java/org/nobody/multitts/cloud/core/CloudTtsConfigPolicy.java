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
}
