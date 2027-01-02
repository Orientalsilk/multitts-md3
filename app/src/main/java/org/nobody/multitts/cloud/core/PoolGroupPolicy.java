package org.nobody.multitts.cloud.core;

/**
 * 声音池分组键的纯归一化与标准年龄桶判定规则。
 *
 * <p>去掉 emoji 前缀、零宽字符与多余空白，统一「男主角/女主角」别名；
 * 不依赖 Android、SharedPreferences 或宿主反射。</p>
 */
public final class PoolGroupPolicy {

    private PoolGroupPolicy() {
    }

    /** 归一化分组键：空输入/全空白/仅符号返回「通用」，兼容历史「男主角/女主角」写法。 */
    public static String normalizePoolGroupKey(String raw) {
        if (raw == null) return "通用";
        String s = raw.replace("\u200B", "")
                .replace("\u200C", "")
                .replace("\u200D", "")
                .replace("\uFE0E", "")
                .replace("\uFE0F", "")
                .replace("\u00A0", " ")
                .trim();
        int idx = 0;
        while (idx < s.length()) {
            int cp = s.codePointAt(idx);
            int type = Character.getType(cp);
            if (Character.isLetterOrDigit(cp) || type == Character.OTHER_LETTER) {
                break;
            }
            idx += Character.charCount(cp);
        }
        s = s.substring(idx).replaceAll("\\s+", " ").trim();
        if ("男主角".equals(s)) return "男性主角";
        if ("女主角".equals(s)) return "女性主角";
        return s.isEmpty() ? "通用" : s;
    }

    /** 性别 + 年龄桶映射到标准声音池分组名；性别缺失或年龄不在标准桶时返回空串。 */
    public static String mapToStandardPoolGroup(String gender, String ageGroup) {
        if (ageGroup == null || ageGroup.isEmpty()) return "";
        if (!"male".equals(gender) && !"female".equals(gender)) return "";
        String lbl = VoiceMetaPolicy.ageGroupKeyToLabel(ageGroup, gender);
        return isStandardAgeBucket(lbl) ? lbl : "";
    }

    /** 是否为性别+年龄拆分的标准声音池分组（不含主角/旁白/通用等普通分组）。 */
    public static boolean isStandardAgeBucket(String group) {
        if (group == null) return false;
        String g = normalizePoolGroupKey(group);
        return "女童".equals(g) || "男童".equals(g)
                || "女性少年".equals(g) || "男性少年".equals(g)
                || "女性青年".equals(g) || "男性青年".equals(g)
                || "女性中年".equals(g) || "男性中年".equals(g)
                || "女性老年".equals(g) || "男性老年".equals(g);
    }

    /** 目标分组不在当前标准桶里时，挑出需要提示冲突的当前标准桶；无冲突返回空串。 */
    public static String pickMismatchCurrentGroup(java.util.Set<String> curGroups, String targetGroup) {
        if (curGroups == null || curGroups.isEmpty() || targetGroup == null || targetGroup.isEmpty()) {
            return "";
        }
        if (curGroups.contains(targetGroup)) return "";
        for (String g : curGroups) {
            if (isStandardAgeBucket(g) && !g.equals(targetGroup)) return g;
        }
        return "";
    }
}
