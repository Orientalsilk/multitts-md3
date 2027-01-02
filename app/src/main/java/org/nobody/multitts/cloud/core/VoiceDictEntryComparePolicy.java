package org.nobody.multitts.cloud.core;

import org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields;

/**
 * 自定义音色词典条目的元数据/声学比较与缺失字段合并策略（纯 Java）。
 */
public final class VoiceDictEntryComparePolicy {

    private VoiceDictEntryComparePolicy() {
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    /** 键相同且值也相同（只比会落盘的字段，避免 reviewed/hint 之类抖动被当成冲突）。 */
    public static boolean sameMeta(ParsedFields a, ParsedFields b) {
        if (a == null || b == null) return false;
        return eq(a.gender, b.gender)
                && eq(a.ageGroup, b.ageGroup)
                && eq(a.tags, b.tags)
                && eq(a.groups, b.groups)
                && eq(a.name, b.name)
                && VoiceDictYamlScalarPolicy.sameConfidenceCompat(a.confidence, b.confidence)
                && sameAcousticCompat(a, b);
    }

    /** fix56：声学字段兼容比较——只比较双方都填了的字段；旧格式缺省不算冲突。 */
    public static boolean sameAcousticCompat(ParsedFields a, ParsedFields b) {
        if (a == null || b == null) return true;
        if (a.quality >= 0f && b.quality >= 0f && !sameFloat(a.quality, b.quality)) return false;
        if (nonEmpty(a.scenes) && nonEmpty(b.scenes) && !eq(a.scenes, b.scenes)) return false;
        if (a.rateCps >= 0f && b.rateCps >= 0f && !sameFloat(a.rateCps, b.rateCps)) return false;
        if (a.f0Med >= 0f && b.f0Med >= 0f && !sameFloat(a.f0Med, b.f0Med)) return false;
        if (a.f0P10 >= 0f && b.f0P10 >= 0f && !sameFloat(a.f0P10, b.f0P10)) return false;
        if (a.f0P90 >= 0f && b.f0P90 >= 0f && !sameFloat(a.f0P90, b.f0P90)) return false;
        if (a.f0RangeSt >= 0f && b.f0RangeSt >= 0f && !sameFloat(a.f0RangeSt, b.f0RangeSt)) return false;
        if (a.hnr >= 0f && b.hnr >= 0f && !sameFloat(a.hnr, b.hnr)) return false;
        if (a.jitter >= 0f && b.jitter >= 0f && !sameFloat(a.jitter, b.jitter)) return false;
        if (a.shimmer >= 0f && b.shimmer >= 0f && !sameFloat(a.shimmer, b.shimmer)) return false;
        if (a.f0Sd >= 0f && b.f0Sd >= 0f && !sameFloat(a.f0Sd, b.f0Sd)) return false;
        if (a.sampleRate > 0 && b.sampleRate > 0 && a.sampleRate != b.sampleRate) return false;
        if (nonEmpty(a.locale) && nonEmpty(b.locale) && !eq(a.locale, b.locale)) return false;
        if (a.expressiveness >= 0f && b.expressiveness >= 0f && !sameFloat(a.expressiveness, b.expressiveness)) return false;
        return true;
    }

    /** fix56：声学字段是否一致（导入去重/镜像检测用，避免把新增声学数据当重复丢掉）。 */
    public static boolean sameAcoustic(ParsedFields a, ParsedFields b) {
        if (a == null || b == null) return false;
        return sameFloat(a.quality, b.quality)
                && eq(a.scenes, b.scenes)
                && sameFloat(a.rateCps, b.rateCps)
                && sameFloat(a.f0Med, b.f0Med)
                && sameFloat(a.f0P10, b.f0P10)
                && sameFloat(a.f0P90, b.f0P90)
                && sameFloat(a.f0RangeSt, b.f0RangeSt)
                && sameFloat(a.hnr, b.hnr)
                && sameFloat(a.jitter, b.jitter)
                && sameFloat(a.shimmer, b.shimmer)
                && sameFloat(a.f0Sd, b.f0Sd)
                && a.sampleRate == b.sampleRate
                && eq(a.locale, b.locale)
                && sameFloat(a.expressiveness, b.expressiveness);
    }

    /** fix56：用户层旧条目覆盖 seed 时，把缺省的声学字段从 seed 条目补回来。 */
    public static ParsedFields mergeMissingAcoustic(ParsedFields user, ParsedFields base) {
        if (user == null) return base;
        if (base == null) return user;
        String baseGroup = user.baseGroup.isEmpty() ? base.baseGroup : user.baseGroup;
        String name = user.name.isEmpty() ? base.name : user.name;
        String gender = user.gender.isEmpty() ? base.gender : user.gender;
        String ageGroup = user.ageGroup.isEmpty() ? base.ageGroup : user.ageGroup;
        String tags = user.tags.isEmpty() ? base.tags : user.tags;
        String groups = user.groups.isEmpty() ? base.groups : user.groups;
        String hint = user.hint.isEmpty() ? base.hint : user.hint;
        float confidence = user.confidence >= 0f ? user.confidence : base.confidence;
        float quality = user.quality >= 0f ? user.quality : base.quality;
        String scenes = user.scenes.isEmpty() ? base.scenes : user.scenes;
        float rateCps = user.rateCps >= 0f ? user.rateCps : base.rateCps;
        float f0Med = user.f0Med >= 0f ? user.f0Med : base.f0Med;
        float f0P10 = user.f0P10 >= 0f ? user.f0P10 : base.f0P10;
        float f0P90 = user.f0P90 >= 0f ? user.f0P90 : base.f0P90;
        float f0RangeSt = user.f0RangeSt >= 0f ? user.f0RangeSt : base.f0RangeSt;
        float hnr = user.hnr >= 0f ? user.hnr : base.hnr;
        float jitter = user.jitter >= 0f ? user.jitter : base.jitter;
        float shimmer = user.shimmer >= 0f ? user.shimmer : base.shimmer;
        float f0Sd = user.f0Sd >= 0f ? user.f0Sd : base.f0Sd;
        int sampleRate = user.sampleRate > 0 ? user.sampleRate : base.sampleRate;
        String locale = user.locale.isEmpty() ? base.locale : user.locale;
        String source = user.dataSource.isEmpty() ? base.dataSource : user.dataSource;
        float expressiveness = user.expressiveness >= 0f ? user.expressiveness : base.expressiveness;
        return new ParsedFields(user.id, user.engine, user.platform, user.code, name,
                gender, ageGroup, tags, baseGroup, groups,
                confidence, user.reviewed, hint, quality, scenes, rateCps, f0Med, f0P10,
                f0P90, f0RangeSt, hnr, jitter, shimmer, f0Sd, sampleRate, locale, source, expressiveness);
    }

    private static boolean sameFloat(float a, float b) {
        return VoiceDictYamlScalarPolicy.sameFloat(a, b);
    }

    /** 词典条目稳定键：优先 id，其次 engine_code，最后 platform:code。 */
    public static String keyOf(ParsedFields e) {
        if (e == null) return "";
        if (!e.id.isEmpty()) return "id:" + e.id.toLowerCase(java.util.Locale.ROOT);
        if (!e.engine.isEmpty() && !e.code.isEmpty()) {
            return "ec:" + (e.engine + "_" + e.code).toLowerCase(java.util.Locale.ROOT);
        }
        return "pc:" + (e.platform + ":" + e.code).toLowerCase(java.util.Locale.ROOT);
    }

    /** 与内置 seed 条目是否等价（用于剔除重复、判断整份镜像）。 */
    public static boolean sameSeedDuplicate(ParsedFields base, ParsedFields user) {
        if (base == null || user == null) return false;
        return eq(base.gender, user.gender) && eq(base.ageGroup, user.ageGroup)
                && eq(base.tags, user.tags) && eq(base.groups, user.groups)
                && sameAcousticCompat(base, user);
    }

    /** 这份文件是不是内置表的整份镜像（键值几乎完全一致）。 */
    public static boolean isBuiltinMirror(java.util.List<ParsedFields> user, java.util.List<ParsedFields> base) {
        if (user == null || base == null || base.isEmpty()) return false;
        if (user.size() < base.size() * 0.9) return false;
        java.util.Map<String, ParsedFields> bm = new java.util.HashMap<>();
        for (ParsedFields e : base) {
            if (e == null) continue;
            bm.put(keyOf(e), e);
        }
        int same = 0;
        for (ParsedFields e : user) {
            if (e == null) continue;
            ParsedFields b = bm.get(keyOf(e));
            if (b == null) continue;
            if (eq(b.gender, e.gender) && eq(b.ageGroup, e.ageGroup)
                    && eq(b.tags, e.tags) && sameAcousticCompat(b, e)) same++;
        }
        return same >= (int) (user.size() * 0.9);
    }
}
