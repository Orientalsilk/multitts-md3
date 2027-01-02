package org.nobody.multitts.cloud.core;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 音色批量打标的纯响应解析与诊断汇总策略。
 */
public final class VoiceTimbreBatchPolicy {

    private VoiceTimbreBatchPolicy() {
    }

    public static String parseGeminiAudioTagsFromText(String rawText) {
        if (rawText == null) return "";
        int start = rawText.indexOf('[');
        int end = rawText.lastIndexOf(']');
        if (start < 0 || end <= start) return "";
        try {
            JSONArray arr = new JSONArray(rawText.substring(start, end + 1));
            Set<String> out = new LinkedHashSet<>();
            for (int i = 0; i < arr.length() && out.size() < 3; i++) {
                String t = arr.optString(i, "").trim();
                if (VoiceTimbrePolicy.isStandardTag(t)) out.add(t);
            }
            return VoiceTimbrePolicy.limitTags(out, 3);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String extractTagsFromGeminiAudioResponse(String response) {
        if (response == null || response.isEmpty()) return "";
        try {
            JSONObject root = new JSONObject(response);
            JSONArray cands = root.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) return "";
            JSONObject c0 = cands.optJSONObject(0);
            JSONObject cContent = c0 != null ? c0.optJSONObject("content") : null;
            JSONArray cParts = cContent != null ? cContent.optJSONArray("parts") : null;
            if (cParts == null || cParts.length() == 0) return "";
            JSONObject p0 = cParts.optJSONObject(0);
            String rawText = p0 != null ? p0.optString("text", "") : "";
            return parseGeminiAudioTagsFromText(rawText);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static boolean isDeterministicProbeFailure(String why) {
        return "engine_null".equals(why) || "speaker_null".equals(why) || "synth_empty".equals(why);
    }

    public static String buildSummaryNote(int probeFail, Map<String, Integer> probeErrKinds,
                                          int gemFail, String gemErrSample) {
        StringBuilder note = new StringBuilder();
        if (probeFail > 0) {
            note.append("采样失败 ").append(probeFail);
            if (probeErrKinds != null && !probeErrKinds.isEmpty()) {
                StringBuilder kinds = new StringBuilder("（");
                for (Map.Entry<String, Integer> ke : probeErrKinds.entrySet()) {
                    if (kinds.length() > 1) kinds.append(", ");
                    kinds.append(ke.getKey()).append("×").append(ke.getValue());
                }
                kinds.append("）");
                note.append(kinds);
            }
        }
        if (gemFail > 0 && gemErrSample != null && !gemErrSample.isEmpty()) {
            if (note.length() > 0) note.append("，");
            note.append("Gemini:").append(gemErrSample);
        }
        return note.toString();
    }
}
