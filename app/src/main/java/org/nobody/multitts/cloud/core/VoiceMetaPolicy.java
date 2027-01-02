package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 音色元数据的标签优先级、别名拼接与年龄分桶纯规则。
 *
 * <p>不依赖 Android TextUtils、SharedPreferences 或宿主类；VoiceMetaStore 只负责
 * 持久化与 UI 编排，规则统一委托这里。</p>
 */
public final class VoiceMetaPolicy {

    private static final String SRC_MANUAL = "manual";
    private static final String SRC_DICT = "dict";
    private static final String SRC_GEMINI = "gemini";
    private static final String SRC_ACOUSTIC = "acoustic";
    private static final String SRC_KEYWORD = "keyword";
    private static final String SRC_NATIVE = "native";

    private VoiceMetaPolicy() {
    }

    public static String tagSourceLabel(String ts) {
        if (SRC_MANUAL.equals(ts)) return "人工";
        if (SRC_DICT.equals(ts)) return "词典";
        if (SRC_GEMINI.equals(ts)) return "Gemini";
        if (SRC_ACOUSTIC.equals(ts)) return "声学";
        if (SRC_KEYWORD.equals(ts)) return "关键词";
        return "待打标";
    }

    public static String genderLabel(String g) {
        if ("female".equals(g)) return "女";
        if ("male".equals(g)) return "男";
        return "未知";
    }

    public static String ageLabel(String a) {
        if ("child".equals(a)) return "儿童";
        if ("teen".equals(a)) return "少年";
        if ("young".equals(a)) return "青年";
        if ("middle".equals(a)) return "中年";
        if ("elder".equals(a)) return "老年";
        return "未标";
    }

    public static String sourceLabel(String s) {
        if (SRC_MANUAL.equals(s)) return "人工已校";
        if (SRC_NATIVE.equals(s)) return "原生字段";
        if (SRC_DICT.equals(s)) return "词典确认";
        return "待确认";
    }

    /**
     * 标签来源优先级：manual(4) > dict(3) > gemini(2) > acoustic(1) > keyword(0)。
     * 低优先级结果不得覆盖高优先级结果：人工 > 用户词典 > Gemini > 声学 > 关键词。
     */
    public static int tagSourceRank(String src) {
        if (SRC_MANUAL.equals(src)) return 4;
        if (SRC_DICT.equals(src)) return 3;
        if (SRC_GEMINI.equals(src)) return 2;
        if (SRC_ACOUSTIC.equals(src)) return 1;
        return 0;
    }

    public static boolean canOverwriteTag(String existingSrc, String incomingSrc) {
        if (existingSrc == null || existingSrc.isEmpty()) return true;
        return tagSourceRank(incomingSrc) >= tagSourceRank(existingSrc);
    }

    /** 构造「原名 · 标签1·标签2」特色别名；自动剥离旧后缀，避免重复叠加。 */
    public static String buildTaggedAlias(String origName, String tags) {
        if (origName == null || origName.isEmpty() || tags == null || tags.isEmpty()) {
            return origName == null ? "" : origName;
        }
        String base = origName.trim();
        int sep = base.indexOf(" · ");
        if (sep > 0) base = base.substring(0, sep).trim();
        // 名称里已经写着的标签不再重复追加（「女老年-沉稳 · 沉稳」→「女老年-沉稳」）
        String flat = base.replace(" ", "");
        List<String> top = new ArrayList<>();
        for (String p : tags.split(",")) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            if (flat.contains(t)) continue;
            if (top.size() < 2) top.add(t);
        }
        if (top.isEmpty()) return base;
        StringBuilder sb = new StringBuilder(base).append(" · ");
        for (int i = 0; i < top.size(); i++) {
            if (i > 0) sb.append('·');
            sb.append(top.get(i));
        }
        return sb.toString();
    }

    public static String ageGroupKeyToLabel(String ageGroup, String gender) {
        if (ageGroup == null || ageGroup.isEmpty()) return "";
        boolean fem = "female".equals(gender);
        boolean male = "male".equals(gender);
        if ("child".equals(ageGroup)) return fem ? "女童" : (male ? "男童" : "儿童");
        if ("teen".equals(ageGroup)) return fem ? "女性少年" : (male ? "男性少年" : "少年");
        if ("young".equals(ageGroup)) return fem ? "女性青年" : (male ? "男性青年" : "青年");
        if ("middle".equals(ageGroup)) return fem ? "女性中年" : (male ? "男性中年" : "中年");
        if ("elder".equals(ageGroup)) return fem ? "女性老年" : (male ? "男性老年" : "老年");
        return "";
    }

    /** 墓碑集合序列化：一行一个去空白 ID，跳过空值。 */
    public static String packDeletedIds(java.util.Set<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (id == null || id.isEmpty()) continue;
            String clean = id.trim();
            if (clean.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(clean);
        }
        return sb.toString();
    }

    /** 幽灵音色候选：不在存活集合中，且没有人工来源/人工标签痕迹（保留 100% 人工校对）。 */
    public static boolean isOrphanCandidate(String voiceId, String source, String tagSource,
                                            java.util.Set<String> liveIds) {
        if (voiceId == null || voiceId.isEmpty() || liveIds == null || liveIds.contains(voiceId)) return false;
        if (SRC_MANUAL.equals(source) || SRC_MANUAL.equals(tagSource)) return false;
        return true;
    }

    /**
     * 词典未填年龄时，只接受唯一且不自相矛盾的标准桶；冲突分组或多个桶一律不猜。
     * groups 以逗号分隔；优先使用调用方传入的 gender，其次词典 gender。
     */
    public static String uniqueStandardAgeBucket(String groups, String gender,
                                                 String dictGender, String dictAgeGroup) {
        if (groups == null || groups.isEmpty()) return "";
        String eff = (gender != null && !gender.isEmpty()) ? gender
                : (dictGender == null ? "" : dictGender);
        java.util.LinkedHashSet<String> buckets = new java.util.LinkedHashSet<>();
        for (String raw : groups.split("[,，]+")) {
            String r = raw == null ? "" : raw.trim();
            if (r.isEmpty()) continue;
            if (!VoiceGroupPolicy.groupAllowedByMeta(r, eff, dictAgeGroup)) continue;
            String norm = PoolGroupPolicy.normalizePoolGroupKey(
                    VoiceGroupPolicy.normalizeSingleGroup(r));
            if ("儿童".equals(norm)) {
                if ("male".equalsIgnoreCase(eff)) norm = "男童";
                else if ("female".equalsIgnoreCase(eff)) norm = "女童";
            }
            if (!PoolGroupPolicy.isStandardAgeBucket(norm)) continue;
            buckets.add(norm);
        }
        return buckets.size() == 1 ? buckets.iterator().next() : "";
    }

    public static String ageLabelToKey(String label) {
        if (label == null || label.isEmpty()) return "";
        if (label.contains("童")) return "child";
        if (label.contains("少年")) return "teen";
        if (label.contains("老年")) return "elder";
        if (label.contains("中年")) return "middle";
        if (label.contains("青年")) return "young";
        return "";
    }
}
