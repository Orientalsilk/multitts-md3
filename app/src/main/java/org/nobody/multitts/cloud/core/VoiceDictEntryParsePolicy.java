package org.nobody.multitts.cloud.core;

import java.util.Map;

/**
 * 自定义音色词典 YAML 块 -> 结构化字段的纯解析策略（不依赖 Android / 存储）。
 */
public final class VoiceDictEntryParsePolicy {

    private VoiceDictEntryParsePolicy() {
    }

    public static class ParsedFields {
        public final String id;
        public final String engine;
        public final String platform;
        public final String code;
        public final String name;
        public final String gender;
        public final String ageGroup;
        public final String tags;
        public final String baseGroup;
        public final String groups;
        public final float confidence;
        public final boolean reviewed;
        public final String hint;
        public final float quality;
        public final String scenes;
        public final float rateCps;
        public final float f0Med;
        public final float f0P10;
        public final float f0P90;
        public final float f0RangeSt;
        public final float hnr;
        public final float jitter;
        public final float shimmer;
        public final float f0Sd;
        public final int sampleRate;
        public final String locale;
        public final String dataSource;
        public final float expressiveness;

        public ParsedFields(String id, String engine, String platform, String code, String name,
                     String gender, String ageGroup, String tags, String baseGroup, String groups,
                     float confidence, boolean reviewed, String hint, float quality, String scenes,
                     float rateCps, float f0Med, float f0P10, float f0P90, float f0RangeSt,
                     float hnr, float jitter, float shimmer, float f0Sd, int sampleRate,
                     String locale, String dataSource, float expressiveness) {
            this.id = id;
            this.engine = engine;
            this.platform = platform;
            this.code = code;
            this.name = name;
            this.gender = gender;
            this.ageGroup = ageGroup;
            this.tags = tags;
            this.baseGroup = baseGroup;
            this.groups = groups;
            this.confidence = confidence;
            this.reviewed = reviewed;
            this.hint = hint;
            this.quality = quality;
            this.scenes = scenes;
            this.rateCps = rateCps;
            this.f0Med = f0Med;
            this.f0P10 = f0P10;
            this.f0P90 = f0P90;
            this.f0RangeSt = f0RangeSt;
            this.hnr = hnr;
            this.jitter = jitter;
            this.shimmer = shimmer;
            this.f0Sd = f0Sd;
            this.sampleRate = sampleRate;
            this.locale = locale;
            this.dataSource = dataSource;
            this.expressiveness = expressiveness;
        }
    }

    /** 把规范 YAML 条目渲染成词典文件文本（纯 Java）。 */
    public static final class Serializer {
        private Serializer() {
        }

        public static String serialize(java.util.List<ParsedFields> entries) {
            StringBuilder sb = new StringBuilder();
            sb.append("# 自定义音色词典（由 MultiTTS 自动生成，可继续手工编辑再导入）\n");
            if (entries != null) {
                for (ParsedFields e : entries) {
                    if (e == null) continue;
                    appendEntry(sb, e);
                }
            }
            return sb.toString();
        }

        private static boolean isEmpty(String s) {
            return s == null || s.isEmpty();
        }

        private static void appendEntry(StringBuilder sb, ParsedFields e) {
            sb.append("-");
            if (!isEmpty(e.id)) sb.append(" id: ").append(VoiceDictYamlScalarPolicy.quote(e.id));
            sb.append("\n");
            if (!isEmpty(e.engine)) sb.append("  engine: ").append(VoiceDictYamlScalarPolicy.quote(e.engine)).append("\n");
            if (!isEmpty(e.platform)) sb.append("  platform: ").append(VoiceDictYamlScalarPolicy.quote(e.platform)).append("\n");
            if (!isEmpty(e.code)) sb.append("  code: ").append(VoiceDictYamlScalarPolicy.quote(e.code)).append("\n");
            if (!isEmpty(e.name)) sb.append("  name: ").append(VoiceDictYamlScalarPolicy.quote(e.name)).append("\n");
            if (!isEmpty(e.gender)) sb.append("  gender: ").append(e.gender).append("\n");
            if (!isEmpty(e.ageGroup)) sb.append("  age: ").append(e.ageGroup).append("\n");
            if (!isEmpty(e.tags)) sb.append("  tags: [").append(e.tags.replace(",", ", ")).append("]\n");
            if (!isEmpty(e.baseGroup)) sb.append("  base_group: ").append(VoiceDictYamlScalarPolicy.quote(e.baseGroup)).append("\n");
            if (!isEmpty(e.groups)) sb.append("  groups: [").append(e.groups).append("]\n");
            if (e.confidence >= 0f) sb.append("  confidence: ").append(e.confidence).append("\n");
            sb.append("  reviewed: ").append(e.reviewed).append("\n");
            if (!isEmpty(e.hint)) sb.append("  hint: ").append(VoiceDictYamlScalarPolicy.quote(e.hint)).append("\n");
            appendAcousticYaml(sb, e, "  ");
        }

        public static void appendAcousticYaml(StringBuilder sb, ParsedFields e, String indent) {
            if (e.quality >= 0f) sb.append(indent).append("quality: ").append(e.quality).append('\n');
            if (!isEmpty(e.scenes)) {
                sb.append(indent).append("scenes: [").append(e.scenes.replace(",", ", ")).append("]\n");
            }
            if (e.rateCps >= 0f) sb.append(indent).append("rate_cps: ").append(e.rateCps).append('\n');
            if (e.f0Med >= 0f) sb.append(indent).append("f0_med: ").append(e.f0Med).append('\n');
            if (e.f0P10 >= 0f) sb.append(indent).append("f0_p10: ").append(e.f0P10).append('\n');
            if (e.f0P90 >= 0f) sb.append(indent).append("f0_p90: ").append(e.f0P90).append('\n');
            if (e.f0RangeSt >= 0f) sb.append(indent).append("f0_range_st: ").append(e.f0RangeSt).append('\n');
            if (e.hnr >= 0f) sb.append(indent).append("hnr: ").append(e.hnr).append('\n');
            if (e.jitter >= 0f) sb.append(indent).append("jitter: ").append(e.jitter).append('\n');
            if (e.shimmer >= 0f) sb.append(indent).append("shimmer: ").append(e.shimmer).append('\n');
            if (e.f0Sd >= 0f) sb.append(indent).append("f0_sd: ").append(e.f0Sd).append('\n');
            if (e.expressiveness >= 0f) sb.append(indent).append("expressiveness: ").append(e.expressiveness).append('\n');
            if (e.sampleRate > 0) sb.append(indent).append("sample_rate: ").append(e.sampleRate).append('\n');
            if (!isEmpty(e.locale)) sb.append(indent).append("locale: ").append(VoiceDictYamlScalarPolicy.quote(e.locale)).append('\n');
            if (!isEmpty(e.dataSource)) sb.append(indent).append("source: ").append(VoiceDictYamlScalarPolicy.quote(e.dataSource)).append('\n');
        }
    }

    public static String firstNonEmpty(Map<String, String> m, String... keys) {
        if (m == null || keys == null) return "";
        for (String k : keys) {
            String v = m.get(k);
            if (v != null && !v.isEmpty()) return v.trim();
        }
        return "";
    }

    public static ParsedFields parse(Map<String, String> m) {
        if (m == null || m.isEmpty()) return null;
        String id = firstNonEmpty(m, "id", "voice_id", "voiceid");
        String engine = firstNonEmpty(m, "engine", "engine_code", "prefix");
        String platform = firstNonEmpty(m, "platform", "provider");
        String code = firstNonEmpty(m, "code", "speaker", "voice");
        if (id.isEmpty() && !engine.isEmpty() && !code.isEmpty()) {
            id = engine + "_" + code;
        }
        if (id.isEmpty() && (platform.isEmpty() || code.isEmpty())) {
            return null;
        }
        String name = firstNonEmpty(m, "name", "display_name", "label");
        String gender = VoiceDictYamlScalarPolicy.normalizeGender(firstNonEmpty(m, "gender", "sex"));
        String age = VoiceDictYamlScalarPolicy.normalizeAge(firstNonEmpty(m, "age", "age_group", "agegroup"));
        String rawTags = firstNonEmpty(m, "tags", "traits", "style");
        if (rawTags.startsWith("[") && rawTags.endsWith("]")) {
            rawTags = rawTags.substring(1, rawTags.length() - 1);
        }
        String tags = VoiceTimbrePolicy.normalizeTagList(rawTags);
        String baseGroup = firstNonEmpty(m, "base_group", "basegroup", "base", "family", "same_source");
        String rawGroups = firstNonEmpty(m, "groups", "group", "role_group", "role", "bucket", "buckets");
        if (rawGroups.startsWith("[") && rawGroups.endsWith("]")) {
            rawGroups = rawGroups.substring(1, rawGroups.length() - 1);
        }
        String groups = VoiceGroupPolicy.normalizeGroups(rawGroups);
        float conf = VoiceDictYamlScalarPolicy.parseConfidence(firstNonEmpty(m, "confidence", "conf", "score"));
        boolean reviewed = VoiceDictYamlScalarPolicy.parseBool(firstNonEmpty(m, "reviewed", "verified", "manual"));
        String hint = firstNonEmpty(m, "hint", "note", "focus");
        float quality = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "quality", "quality_score",
                "acoustic_quality", "声学质量分"), -1f);
        String scenes = VoiceDictYamlScalarPolicy.normalizeScenes(firstNonEmpty(m, "scenes", "scene",
                "recommend_scenes", "推荐场景"));
        float rateCps = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "rate_cps", "rate",
                "syllable_rate", "实际字/秒"), -1f);
        float f0Med = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "f0_med", "f0_median", "f0"), -1f);
        float f0P10 = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "f0_p10", "f0_low"), -1f);
        float f0P90 = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "f0_p90", "f0_high"), -1f);
        float f0RangeSt = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "f0_range_st", "f0_range",
                "音域跨度"), -1f);
        float hnr = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "hnr", "hnr_db"), -1f);
        float jitter = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "jitter", "jitter_pct"), -1f);
        float shimmer = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "shimmer", "shimmer_pct"), -1f);
        float f0Sd = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "f0_sd", "f0_sd_hz"), -1f);
        int sampleRate = VoiceDictYamlScalarPolicy.parseIntLoose(firstNonEmpty(m, "sample_rate", "samplerate",
                "sr", "采样率"), 0);
        String locale = firstNonEmpty(m, "locale", "language", "lang");
        String source = firstNonEmpty(m, "source", "data_source");
        float expressiveness = VoiceDictYamlScalarPolicy.parseFloatLoose(firstNonEmpty(m, "expressiveness", "起伏度"), -1f);
        return new ParsedFields(id, engine, platform, code, name, gender, age, tags, baseGroup, groups,
                conf, reviewed, hint, quality, scenes, rateCps, f0Med, f0P10, f0P90, f0RangeSt,
                hnr, jitter, shimmer, f0Sd, sampleRate, locale, source, expressiveness);
    }
}
